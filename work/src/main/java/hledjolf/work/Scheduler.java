package hledjolf.work;

import hledjolf.work.api.JobState;
import hledjolf.work.api.Priority;
import hledjolf.work.api.Slice;
import hledjolf.work.api.Step;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.function.LongSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * One world's scheduler: runs its jobs a step at a time inside the tick's budget, exactly as the design's
 * "Scheduling a tick" says. Single-threaded: everything here runs on the world's thread, and it keeps to the
 * portable subset. Times are whole microseconds from the clock port; every division rounds down.
 */
public final class Scheduler {
    /** The least slice a job is given, and the least of the budget worth starting a step with. */
    public static final long MIN_SLICE = 200;
    /** Ticks a job may be eligible without a step before it's served first. */
    public static final int STARVED_AFTER = 20;
    /** What an on-time tick adds back to the budget. */
    public static final long RAISE = 250;

    public interface Log {
        void warn(String message);

        /** A serious failure (a computation's heap ran out, workers stopped), with its stack trace if any. */
        default void severe(String message, Throwable error) {
            if (error == null) {
                warn(message);
                return;
            }
            java.io.StringWriter w = new java.io.StringWriter();
            error.printStackTrace(new java.io.PrintWriter(w));
            warn(message + System.lineSeparator() + w);
        }
    }

    /** Told when a job ends, after its listeners. */
    public interface Ended {
        void ended(Entry entry);
    }

    /** The worker threads, a port the adapter provides; the scheduler itself stays single-threaded. */
    public interface Offload {
        /** Whether there are any workers at all. */
        boolean available();

        /** Why {@link #available()} is false: {@code no workers}, or {@code workers stopped} after too many deaths. */
        default String unavailableReason() {
            return "no workers";
        }

        /** Reserves a place in the queue for one computation; false if it's full or there are no workers. */
        boolean reserve();

        /** Gives back an unused reservation. */
        void release();

        /** Queues a computation in a place {@link #reserve()} gave. */
        void offer(Entry e, Supplier<?> work);

        Offload NONE = new Offload() {
            @Override
            public boolean available() {
                return false;
            }

            @Override
            public boolean reserve() {
                return false;
            }

            @Override
            public void release() {}

            @Override
            public void offer(Entry e, Supplier<?> work) {}
        };
    }

    /** In strict mode, a job fails on this many overruns of 200 µs or more within its last {@link #STRICT_WINDOW} steps. */
    public static final int STRICT_OVERRUNS = 3;
    public static final int STRICT_WINDOW = 100;

    private final LongSupplier clock;
    private final Log log;
    private final Ended ended;
    private Offload offload = Offload.NONE;
    /** Recognises the game's own error for a call from the wrong thread, if it has one. */
    private Predicate<Throwable> offThread = t -> false;
    private final Map<Priority, List<Entry>> order = new EnumMap<>(Priority.class);
    private long maxBudget;
    private long minBudget;
    private long budget;
    private long tick;
    /** This tick's budget not yet used; negative after an overrun. */
    private long left;
    /** {@code work_strict}: an overrun of {@link #MIN_SLICE} or more fails the job. */
    private boolean strict;

    public Scheduler(LongSupplier microsClock, Log log, Ended ended, long maxBudget, long minBudget) {
        this.clock = microsClock;
        this.log = log;
        this.ended = ended;
        for (Priority p : Priority.values()) order.put(p, new ArrayList<>());
        limits(maxBudget, minBudget);
        budget = this.maxBudget;
    }

    /** The operator's budget settings; the current budget is kept inside them. */
    public void limits(long maxMicros, long minMicros) {
        maxBudget = Math.max(MIN_SLICE, maxMicros);
        minBudget = Math.min(maxBudget, Math.max(MIN_SLICE, minMicros));
        budget = Math.min(maxBudget, Math.max(minBudget, budget));
    }

    public void offload(Offload workers, Predicate<Throwable> gameThreadError) {
        offload = workers;
        offThread = gameThreadError;
    }

    /**
     * A computation came back, on this thread. The job is eligible again, and its next step reads the result; a
     * job that ended meanwhile drops it. {@code failure}: the computation failed (it threw, ran too long, or workers
     * stopped), so the job fails with that reason and its next step isn't called (since 1.1). In strict mode, a
     * computation that touched the game fails its job with {@code touched the game off-thread}.
     */
    void deliver(Entry e, Object result, String failure, Throwable error, long micros) {
        e.workerMicros += micros;
        if (e.state.finished() || e.state != JobState.COMPUTING) return;
        if (error != null && strict && offThread.test(error)) {
            log.warn("[Work] " + e.spec.owner() + "'s job " + e.id + " (" + e.spec.name() + ") touched the game from a worker: " + error);
            end(e, JobState.FAILED, null, "touched the game off-thread");
            return;
        }
        if (failure != null) {
            end(e, JobState.FAILED, null, failure);
            return;
        }
        e.computed = result;
        e.state = JobState.RUNNING;
    }

    /** {@code work_strict}, for testing: an overrun of {@link #MIN_SLICE} or more fails its job with {@code overran}. */
    public void strict(boolean on) {
        strict = on;
    }

    /** The budget the next tick gets. */
    public long budget() {
        return budget;
    }

    /** After each tick, whether the world's tick was late: halves the budget, or adds {@link #RAISE} back. */
    public void report(boolean late) {
        budget = late ? Math.max(minBudget, budget / 2) : Math.min(maxBudget, budget + RAISE);
    }

    void add(Entry e) {
        order.get(e.spec.priority()).add(e);
    }

    /** Every job not yet ended, by class then round-robin order. */
    List<Entry> entries() {
        List<Entry> all = new ArrayList<>();
        for (List<Entry> l : order.values()) all.addAll(l);
        return all;
    }

    /** Ends every job, from this thread (the world is closing). */
    void cancelAll(String reason) {
        for (Entry e : entries()) end(e, JobState.CANCELLED, null, reason);
    }

    /** One tick of the world. */
    public void tick() {
        tick++;
        left = budget;
        applyRequests();
        List<Entry> eligible = new ArrayList<>();
        List<Entry> debtors = new ArrayList<>();
        Map<Priority, Integer> counts = new EnumMap<>(Priority.class);
        for (Entry e : entries()) {
            if (e.eligible()) {
                eligible.add(e);
                counts.merge(e.spec.priority(), 1, Integer::sum);
            } else if (e.debt > 0 && (e.state == JobState.WAITING || e.state == JobState.RUNNING)) {
                debtors.add(e);
            }
        }

        // Starved jobs first, oldest first, each with the minimum slice.
        List<Entry> starved = new ArrayList<>();
        for (Entry e : eligible) {
            if (e.starved >= STARVED_AFTER) starved.add(e);
        }
        starved.sort((a, b) -> a.starved != b.starved ? Integer.compare(b.starved, a.starved) : Long.compare(a.seq, b.seq));
        for (Entry e : starved) {
            if (left < MIN_SLICE) break;
            step(e, MIN_SLICE);
        }

        // interactive, with whatever is left, but only three quarters of it while other jobs wait.
        long interactiveShare = Math.max(0, left);
        if (waitingIn(Priority.NORMAL) + waitingIn(Priority.BACKGROUND) > 0) interactiveShare = interactiveShare * 3 / 4;
        runClass(Priority.INTERACTIVE, interactiveShare);
        payDebts(debtors, Priority.INTERACTIVE, interactiveShare, counts.getOrDefault(Priority.INTERACTIVE, 0));

        // normal and background split what interactive left, 3 to 1, each at least the minimum slice.
        long rest = Math.max(0, left);
        int normal = waitingIn(Priority.NORMAL);
        int background = waitingIn(Priority.BACKGROUND);
        long[] shares = split(rest, normal > 0, background > 0);
        long normalLeft = runClass(Priority.NORMAL, shares[0]);
        runClass(Priority.BACKGROUND, shares[1] + Math.max(0, normalLeft));
        boolean debtorN = false;
        boolean debtorB = false;
        for (Entry e : debtors) {
            debtorN |= e.spec.priority() == Priority.NORMAL;
            debtorB |= e.spec.priority() == Priority.BACKGROUND;
        }
        // A debtor repays the slice it would have had: its class counts as present for the split.
        long[] would = split(rest, normal > 0 || debtorN, background > 0 || debtorB);
        payDebts(debtors, Priority.NORMAL, would[0], counts.getOrDefault(Priority.NORMAL, 0));
        payDebts(debtors, Priority.BACKGROUND, would[1], counts.getOrDefault(Priority.BACKGROUND, 0));

        for (Entry e : eligible) {
            if (e.steppedAt == tick) {
                e.starved = 0;
            } else if (!e.state.finished()) {
                e.starved++;
            }
        }
        for (Entry e : entries()) e.endTick(tick);
    }

    /**
     * Splits what interactive left between normal and background: 3 to 1 (the remainder to background), then a
     * share under the minimum slice is raised to it from the other class, when that much is left.
     */
    static long[] split(long rest, boolean normal, boolean background) {
        if (!normal) return new long[] {0, background ? rest : 0};
        if (!background) return new long[] {rest, 0};
        long n = rest * 3 / 4;
        long b = rest - n;
        if (rest >= MIN_SLICE) {
            if (b < MIN_SLICE) {
                b = MIN_SLICE;
                n = rest - b;
            } else if (n < MIN_SLICE) {
                n = MIN_SLICE;
                b = rest - n;
            }
        }
        return new long[] {n, b};
    }

    /** Eligible jobs of a class that haven't had their step this tick. */
    private int waitingIn(Priority p) {
        int n = 0;
        for (Entry e : order.get(p)) {
            if (e.eligible() && e.steppedAt != tick) n++;
        }
        return n;
    }

    /** Round-robin through a class with its share. Returns the share it didn't use (negative after an overrun). */
    private long runClass(Priority p, long share) {
        List<Entry> todo = new ArrayList<>();
        for (Entry e : order.get(p)) {
            if (e.eligible() && e.steppedAt != tick) todo.add(e);
        }
        long classLeft = share;
        for (int i = 0; i < todo.size(); i++) {
            long can = Math.min(classLeft, left);
            if (can < MIN_SLICE) break;
            long used = step(todo.get(i), Math.max(MIN_SLICE, can / (todo.size() - i)));
            classLeft -= used;
        }
        return classLeft;
    }

    /** Each debtor of the class repays the slice it would have had: the share over the class's eligible jobs and itself. */
    private void payDebts(List<Entry> debtors, Priority p, long share, int eligibleInClass) {
        long slice = Math.max(MIN_SLICE, share / (eligibleInClass + 1));
        for (Entry e : debtors) {
            if (e.spec.priority() == p) e.debt = Math.max(0, e.debt - slice);
        }
    }

    /**
     * Calls the job's step once with the slice, less what its last step overran by (under {@link #MIN_SLICE}).
     * Returns the microseconds it used.
     */
    private long step(Entry e, long given) {
        List<Entry> list = order.get(e.spec.priority());
        list.remove(e);
        list.add(e);
        e.steppedAt = tick;
        if (e.cancelReason != null) {
            end(e, JobState.CANCELLED, null, e.cancelReason);
            return 0;
        }
        if (e.state == JobState.WAITING) e.state = JobState.RUNNING;
        long slice = given - e.carry;
        e.carry = 0;
        long start = clock.getAsLong();
        StepSlice s = new StepSlice(e, start, slice);
        Step r;
        try {
            r = e.job.step(s);
            if (r == null) r = Step.failed("its step returned nothing");
        } catch (VirtualMachineError fatal) {
            throw fatal;
        } catch (Throwable t) {
            String m = t.getMessage();
            r = Step.failed(m == null || m.isBlank() ? t.getClass().getSimpleName() : m);
        }
        long used = Math.max(0, clock.getAsLong() - start);
        left -= used;
        r = handOff(e, r, s.reserved);
        e.used += used;
        e.thisTick += used;
        if (used > e.longest) e.longest = used;
        e.steps++;
        long over = used - slice;
        if (over > 0 && over < MIN_SLICE) {
            // A step that checks its slice still ends a little past it: that comes off its next slice.
            e.carry = over;
        } else if (over >= MIN_SLICE) {
            e.overruns++;
            // Strict mode: a coarse step overruns on most steps; a one-off pause (garbage collection, the OS) doesn't.
            // The first step is never counted: the runtime compiles the job's code then.
            if (e.steps > 1) e.bigOverrunsAt.addLast(e.steps);
            while (!e.bigOverrunsAt.isEmpty() && e.bigOverrunsAt.peekFirst() <= e.steps - STRICT_WINDOW) e.bigOverrunsAt.removeFirst();
            if (strict && e.bigOverrunsAt.size() >= STRICT_OVERRUNS && !(r instanceof Step.Failed)) {
                log.warn("[Work] " + e.spec.owner() + "'s job " + e.id + " (" + e.spec.name() + ") overran its " + slice
                    + " µs slice by " + over + " µs, its " + e.bigOverrunsAt.size() + " in its last " + STRICT_WINDOW
                    + " steps; strict mode fails it");
                end(e, JobState.FAILED, null, "overran");
                return used;
            }
            e.debt += over;
            if (used > 10 * slice && !e.overrunLogged) {
                e.overrunLogged = true;
                log.warn("[Work] " + e.spec.owner() + "'s job " + e.id + " (" + e.spec.name() + ") ran " + used
                    + " µs on a " + slice + " µs slice; it sits out ticks to make up for it");
            }
        }
        if (r instanceof Step.Compute) {
            e.state = JobState.COMPUTING;
        } else if (r instanceof Step.Done d) {
            end(e, JobState.DONE, d.result(), null);
        } else if (r instanceof Step.Failed f) {
            log.warn("[Work] " + e.spec.owner() + "'s job " + e.id + " (" + e.spec.name() + ") failed: " + f.reason());
            end(e, JobState.FAILED, null, f.reason());
        }
        return used;
    }

    /**
     * A {@code compute} goes to the place its step reserved; one without a reservation fails the job, so nothing
     * queues past the cap and nothing big runs on the game thread (CD-D066). An unused reservation is given back.
     */
    private Step handOff(Entry e, Step r, boolean reserved) {
        if (!(r instanceof Step.Compute c)) {
            if (reserved) offload.release();
            return r;
        }
        if (c.work() == null) {
            if (reserved) offload.release();
            return Step.failed("its compute had no work");
        }
        if (reserved) {
            offload.offer(e, c.work());
            return r;
        }
        return Step.failed(offload.available() ? "no worker room" : offload.unavailableReason());
    }

    /** Cancels, pauses and resumes what was asked for since the last tick. */
    private void applyRequests() {
        for (Entry e : entries()) {
            if (e.cancelReason != null) {
                end(e, JobState.CANCELLED, null, e.cancelReason);
            } else if (e.state == JobState.COMPUTING) {
                // Paused or not, a computing job waits for its result first.
            } else if (e.wantPaused && (e.state == JobState.WAITING || e.state == JobState.RUNNING)) {
                e.state = JobState.PAUSED;
            } else if (!e.wantPaused && e.state == JobState.PAUSED) {
                e.state = e.steppedAt < 0 ? JobState.WAITING : JobState.RUNNING;
            }
        }
    }

    private void end(Entry e, JobState how, Object result, String reason) {
        order.get(e.spec.priority()).remove(e);
        if (e.finish(how, result, reason, log)) ended.ended(e);
    }

    private final class StepSlice implements Slice {
        private final Entry entry;
        private final long start;
        private final long slice;
        boolean reserved;

        StepSlice(Entry entry, long start, long slice) {
            this.entry = entry;
            this.start = start;
            this.slice = slice;
        }

        @Override
        public long microsLeft() {
            return slice - (clock.getAsLong() - start);
        }

        @Override
        public boolean expired() {
            return microsLeft() <= 0;
        }

        @Override
        public void progress(long done, long total) {
            entry.progressDone = done;
            entry.progressTotal = total < 0 ? -1 : total;
        }

        @Override
        public Object result() {
            return entry.computed;
        }

        @Override
        public boolean workerRoom() {
            if (!reserved) reserved = offload.reserve();
            return reserved;
        }

        @Override
        public boolean workersAvailable() {
            return offload.available();
        }
    }
}
