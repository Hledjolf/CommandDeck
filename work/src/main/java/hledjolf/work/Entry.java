package hledjolf.work;

import hledjolf.work.api.Job;
import hledjolf.work.api.JobHandle;
import hledjolf.work.api.JobInfo;
import hledjolf.work.api.JobSpec;
import hledjolf.work.api.JobState;
import hledjolf.work.api.Outcome;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * One submitted job, as its world's {@link Scheduler} keeps it. The handle's methods may be called from any thread:
 * they only leave requests (paused, cancelled) that the scheduler applies on its own thread before the next step.
 * Everything else changes on the world's thread; what {@link #info()} shows is published through volatile fields.
 */
final class Entry implements JobHandle {
    /** How many ticks {@link JobInfo#microsRecent()} covers. */
    static final int RECENT_TICKS = 100;

    final String id;
    final long seq;
    final JobSpec spec;
    final Job job;
    /** The scheduler's world: the spec's, or the default world's for a job bound to none. */
    final String world;
    private final Consumer<Runnable> onWorldThread;

    volatile JobState state = JobState.WAITING;
    volatile boolean wantPaused;
    volatile String cancelReason;
    volatile long progressDone;
    volatile long progressTotal = -1;
    volatile long used;
    volatile long recent;
    volatile long debt;
    volatile long longest;
    volatile long overruns;
    volatile long workerMicros;

    // The world's thread only.
    int starved;
    long steppedAt = -1;
    long thisTick;
    /** A small overrun of the last step, taken off the next slice. */
    long carry;
    long steps;
    /** For strict mode: the step numbers of its recent overruns of 200 µs or more, its first step not counted. */
    final ArrayDeque<Long> bigOverrunsAt = new ArrayDeque<>();
    /** The last computation's result or error, for {@link hledjolf.work.api.Slice#result()}. */
    Object computed;
    Throwable computeError;
    boolean overrunLogged;
    private final long[] window = new long[RECENT_TICKS];

    private final List<Consumer<Outcome>> listeners = new ArrayList<>();
    private Outcome outcome;

    Entry(String id, long seq, JobSpec spec, Job job, String world, Consumer<Runnable> onWorldThread) {
        this.id = id;
        this.seq = seq;
        this.spec = spec;
        this.job = job;
        this.world = world;
        this.onWorldThread = onWorldThread;
    }

    @Override
    public String id() {
        return id;
    }

    @Override
    public JobState state() {
        return state;
    }

    @Override
    public void pause() {
        wantPaused = true;
    }

    @Override
    public void resume() {
        wantPaused = false;
    }

    @Override
    public void cancel() {
        cancel("cancelled by its owner");
    }

    void cancel(String reason) {
        if (cancelReason == null) cancelReason = reason;
    }

    @Override
    public void onFinish(Consumer<Outcome> listener) {
        if (listener == null) return;
        Outcome o;
        synchronized (this) {
            if (outcome == null) {
                listeners.add(listener);
                return;
            }
            o = outcome;
        }
        onWorldThread.accept(() -> listener.accept(o));
    }

    /** Ends the job once and tells its listeners, on this thread. Returns false if it had already ended. */
    boolean finish(JobState how, Object result, String reason, Scheduler.Log log) {
        List<Consumer<Outcome>> call;
        Outcome o;
        synchronized (this) {
            if (outcome != null) return false;
            o = new Outcome(how, result, reason, used);
            outcome = o;
            state = how;
            call = new ArrayList<>(listeners);
            listeners.clear();
        }
        for (Consumer<Outcome> l : call) {
            try {
                l.accept(o);
            } catch (RuntimeException e) {
                log.warn("[Work] " + spec.owner() + "'s listener for job " + id + " (" + spec.name() + ") failed: " + e);
            }
        }
        return true;
    }

    boolean eligible() {
        JobState s = state;
        return (s == JobState.WAITING || s == JobState.RUNNING) && debt == 0;
    }

    /** At the end of each of its world's ticks: this tick's time goes into the last-100-ticks total. */
    void endTick(long tick) {
        int i = (int) (tick % RECENT_TICKS);
        recent = recent - window[i] + thisTick;
        window[i] = thisTick;
        thisTick = 0;
    }

    JobInfo info() {
        return new JobInfo(id, spec.owner(), spec.name(), spec.priority(), world, spec.player(), state, progressDone,
            progressTotal, used, recent, longest, overruns, workerMicros, debt);
    }
}
