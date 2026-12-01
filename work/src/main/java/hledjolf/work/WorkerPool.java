package hledjolf.work;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.function.Supplier;

/**
 * The rules for the shared worker threads ({@code work.md}, "Computing off the game thread" and, since 1.1, "When a
 * computation fails or a worker dies"), with no threads of its own. Its callers hold one lock around every call:
 * {@link Workers} with real threads, and the test harness with fake ones on a fake clock. Workers are slots,
 * numbered from 1; the {@link Port} starts and interrupts the thread behind a slot.
 *
 * <ul>
 *   <li>A computation's error, whatever it is, fails only its own job ({@code compute error: <class>}).</li>
 *   <li>A slot whose thread dies outside a computation is replaced, at most {@link #MAX_DEATHS} times in
 *       {@link #DEATH_WINDOW_MICROS}; one more, and workers stop for the run ({@code workers stopped}).</li>
 *   <li>A computation running past {@code work_compute_limit_s} fails its job ({@code compute too long}) and is
 *       interrupted; {@link #ABANDON_AFTER_MICROS} later, a slot still in it is abandoned and replaced, with no more
 *       than {@code work_worker_threads} abandoned at once.</li>
 * </ul>
 */
final class WorkerPool {
    static final int MAX_DEATHS = 3;
    static final long DEATH_WINDOW_MICROS = 10 * 60 * 1_000_000L;
    static final long ABANDON_AFTER_MICROS = 1_000_000L;
    static final String STOPPED = "workers stopped";
    static final String TOO_LONG = "compute too long";

    /** What the pool asks of whoever runs it. Called with the caller's lock held. */
    interface Port {
        /** Starts a thread for this slot; it calls {@link #take} until told to exit. */
        void start(int slot);

        /** Interrupts the computation running in this slot. */
        void interrupt(int slot);

        /** A computation finished, or its job failed: {@code failure} is the reason, or null with the result. */
        void deliver(Entry e, Object result, String failure, Throwable error, long micros);

        void warn(String message);

        void severe(String message, Throwable error);
    }

    static final class Task {
        final Entry entry;
        Supplier<?> work;
        final long order;

        Task(Entry entry, Supplier<?> work, long order) {
            this.entry = entry;
            this.work = work;
            this.order = order;
        }
    }

    private static final class Slot {
        Task running;
        long startedAt;
        long interruptedAt = -1;
        /** Its job already failed (too long, or the pool stopped); a result that comes back is dropped. */
        boolean failed;
    }

    private final Port port;
    private final PriorityQueue<Task> queue = new PriorityQueue<>((a, b) -> {
        int c = a.entry.spec.priority().compareTo(b.entry.spec.priority());
        return c != 0 ? c : Long.compare(a.order, b.order);
    });
    private final Map<Integer, Slot> slots = new LinkedHashMap<>();
    /** Slots given up on while still in a computation; their threads haven't ended yet. */
    private final Set<Integer> abandoned = new LinkedHashSet<>();
    private final Deque<Long> deaths = new ArrayDeque<>();
    private int wanted;
    private int cap = 1;
    private long limitMicros = 60_000_000L;
    private int reserved;
    private long nextOrder;
    private int nextSlot;
    private int replaced;
    private boolean stopping;
    private boolean stopped;

    WorkerPool(Port port) {
        this.port = port;
    }

    /** The operator's settings: threads, queue places, and {@code work_compute_limit_s} in microseconds. */
    void limits(int threadCount, int queueCap, long computeLimitMicros) {
        wanted = Math.max(0, threadCount);
        cap = Math.max(1, queueCap);
        limitMicros = Math.max(1, computeLimitMicros);
        fill(false);
    }

    boolean available() {
        return !stopping && !stopped && wanted > 0;
    }

    /** Why there's no worker: {@code workers stopped} after too many deaths, else {@code no workers}. */
    String unavailableReason() {
        return stopped ? STOPPED : "no workers";
    }

    boolean reserve() {
        if (!available() || queue.size() + reserved >= cap) return false;
        reserved++;
        return true;
    }

    void release() {
        if (reserved > 0) reserved--;
    }

    void offer(Entry e, Supplier<?> work, long now) {
        release();
        if (stopping) return;
        if (stopped) {
            port.deliver(e, null, STOPPED, null, 0);
            return;
        }
        queue.add(new Task(e, work, nextOrder++));
    }

    int waiting() {
        return queue.size();
    }

    /** Workers started in place of dead or abandoned ones, since start. */
    int replaced() {
        return replaced;
    }

    /** Whether this slot's thread should end now: shutting down, stopped, abandoned, or one too many. */
    boolean shouldExit(int slot) {
        if (stopping || stopped || !slots.containsKey(slot)) return true;
        return live() > wanted && slots.get(slot).running == null;
    }

    /**
     * The next computation for an idle slot, or null to wait. A cancelled or finished job's computation is skipped,
     * since nothing wants its result.
     */
    Task take(int slot, long now) {
        Slot s = slots.get(slot);
        if (s == null || shouldExit(slot)) return null;
        for (Task t; (t = queue.poll()) != null;) {
            if (t.entry.cancelReason != null || t.entry.state.finished()) continue;
            s.running = t;
            s.startedAt = now;
            s.interruptedAt = -1;
            s.failed = false;
            return t;
        }
        return null;
    }

    /**
     * A slot's computation returned or threw. Its job gets the result, or fails with {@code compute error}; a job
     * that already failed (too long) gets nothing. The task drops its work and result, so a heap that ran out can
     * be collected before the next. An abandoned slot's thread ends here.
     */
    void done(int slot, Task t, Object result, Throwable error, long now) {
        t.work = null;
        if (abandoned.remove(slot)) {
            fill(true);
            return;
        }
        Slot s = slots.get(slot);
        long micros = s == null ? 0 : Math.max(0, now - s.startedAt);
        boolean failedAlready = s != null && s.failed;
        if (s != null) {
            s.running = null;
            s.interruptedAt = -1;
            s.failed = false;
        }
        if (failedAlready) return;
        if (error != null) {
            failCompute(t.entry, error, micros);
        } else {
            port.deliver(t.entry, result, null, null, micros);
        }
    }

    /** The computation's error fails its job, logged with its owner; after the heap ran out, as SEVERE. */
    private void failCompute(Entry e, Throwable error, long micros) {
        String name = error.getClass().getSimpleName();
        String who = e.spec.owner() + "'s job " + e.id + " (" + e.spec.name() + ")";
        if (error instanceof OutOfMemoryError) {
            port.severe("[Work] The heap ran out inside " + who + "'s computation; look at that job first", error);
        } else {
            port.severe("[Work] " + who + "'s computation threw " + name, error);
        }
        port.deliver(e, null, "compute error: " + name, error, micros);
    }

    /**
     * A slot's thread ended outside {@link #shouldExit} (an error escaped it). Its computation, if it had one,
     * fails; the slot is replaced, unless that's the fourth death in ten minutes, which stops workers for the run.
     */
    void died(int slot, Throwable error, long now) {
        if (abandoned.remove(slot)) {
            fill(true);
            return;
        }
        Slot s = slots.remove(slot);
        if (s == null) return;
        if (s.running != null && !s.failed) failCompute(s.running.entry, error == null ? new Error("worker died") : error, 0);
        if (stopping) return;
        deaths.addLast(now);
        while (!deaths.isEmpty() && now - deaths.peekFirst() >= DEATH_WINDOW_MICROS) deaths.removeFirst();
        if (deaths.size() > MAX_DEATHS) {
            stop();
            return;
        }
        port.warn("[Work] Worker thread " + slot + " died" + (error == null ? "" : " (" + error + ")") + "; starting another");
        fill(true);
    }

    /** Workers stop for the rest of the run: queued computations fail, and the log says so once. */
    private void stop() {
        stopped = true;
        port.severe("[Work] Worker threads died " + deaths.size() + " times in ten minutes; workers are stopped until"
            + " the server restarts. Something is wrong with the process", null);
        for (Task t; (t = queue.poll()) != null;) port.deliver(t.entry, null, STOPPED, null, 0);
        for (Slot s : slots.values()) {
            if (s.running != null && !s.failed) {
                s.failed = true;
                port.deliver(s.running.entry, null, STOPPED, null, 0);
            }
        }
    }

    /** The time limit, at the caller's convenience (each world tick): fail, interrupt, abandon. */
    void check(long now) {
        List<Integer> abandon = new ArrayList<>();
        for (Map.Entry<Integer, Slot> me : slots.entrySet()) {
            Slot s = me.getValue();
            if (s.running == null) continue;
            if (s.interruptedAt < 0 && now - s.startedAt > limitMicros) {
                Entry e = s.running.entry;
                s.failed = true;
                s.interruptedAt = now;
                port.warn("[Work] " + e.spec.owner() + "'s job " + e.id + " (" + e.spec.name() + ") computed for more than "
                    + limitMicros / 1_000_000 + " s; it fails, and its worker is interrupted");
                port.deliver(e, null, TOO_LONG, null, now - s.startedAt);
                port.interrupt(me.getKey());
            } else if (s.interruptedAt >= 0 && now - s.interruptedAt >= ABANDON_AFTER_MICROS) {
                abandon.add(me.getKey());
            }
        }
        for (int slot : abandon) {
            Slot s = slots.remove(slot);
            abandoned.add(slot);
            s.running.work = null;
            port.warn("[Work] Worker thread " + slot + " didn't stop when interrupted; it's abandoned, and another starts");
        }
        if (!abandon.isEmpty()) fill(true);
    }

    /** Stops for shutdown; what's queued is returned, for the caller to cancel. */
    List<Entry> shutdown() {
        stopping = true;
        List<Entry> dropped = new ArrayList<>();
        for (Task t; (t = queue.poll()) != null;) dropped.add(t.entry);
        return dropped;
    }

    /** A slot's thread ended because {@link #shouldExit} said so. */
    void exited(int slot) {
        slots.remove(slot);
        abandoned.remove(slot);
    }

    /** Whether the slot is a live worker (not abandoned, not ended). */
    boolean isSlot(int slot) {
        return slots.containsKey(slot);
    }

    /** Slots with a live thread, abandoned ones not counted. */
    int live() {
        return slots.size();
    }

    /**
     * Starts slots up to {@code wanted}, with live and abandoned threads together never more than twice that.
     * {@code replacing}: these take the place of dead or abandoned ones, and count in {@link #replaced()}.
     */
    private void fill(boolean replacing) {
        while (!stopping && !stopped && slots.size() < wanted && slots.size() + abandoned.size() < 2 * wanted) {
            int slot = ++nextSlot;
            slots.put(slot, new Slot());
            if (replacing) replaced++;
            port.start(slot);
        }
    }
}
