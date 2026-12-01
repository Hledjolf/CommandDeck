package hledjolf.work;

import hledjolf.work.api.Job;
import hledjolf.work.api.JobHandle;
import hledjolf.work.api.JobInfo;
import hledjolf.work.api.JobSpec;
import hledjolf.work.api.Submitted;
import hledjolf.work.api.Work;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.LongSupplier;

/**
 * The slicer for a whole game process: one {@link Scheduler} per world, each ticked by the adapter on that world's
 * thread, with the job limits counted across them all. Submits, the handles and {@link #jobs()} may come from any
 * thread; a new job reaches its world's scheduler at that world's next tick.
 */
public final class WorkService implements Work {
    public static final String API_VERSION = "1.1";

    /** What the adapter knows about the game. */
    public interface Host {
        /** Whether a world of that name is loaded. */
        boolean worldExists(String world);

        /** The world jobs bound to no world run with. */
        String defaultWorld();

        /** Whether a loaded mod has this id, in the game's form ({@code Group:Name} on Hytale). */
        boolean isMod(String owner);

        /** Runs this on the world's thread: at once if this is it, else at its next chance. */
        void onWorldThread(String world, Runnable r);

        /** Whether this is the game's own error for a call from the wrong thread (strict mode fails such a job). */
        default boolean gameThreadError(Throwable t) {
            return false;
        }
    }

    /**
     * The operator's settings, in microseconds; {@code strict} is {@code work_strict}, for testing;
     * {@code workerThreads} and {@code workerQueue} are {@code work_worker_threads} and {@code work_worker_queue};
     * {@code computeLimitSeconds} is {@code work_compute_limit_s} (since 1.1).
     */
    public record Limits(long budgetMicros, long budgetMinMicros, int maxJobs, int maxJobsPerOwner, boolean strict,
                         int workerThreads, int workerQueue, int computeLimitSeconds) {
        public static final int COMPUTE_LIMIT_DEFAULT = 60;
        public static final Limits DEFAULTS = new Limits(4000, 500, 64, 16, false, 1, 8, COMPUTE_LIMIT_DEFAULT);

        /** The 1.0 settings, with the default time limit. */
        public Limits(long budgetMicros, long budgetMinMicros, int maxJobs, int maxJobsPerOwner, boolean strict,
                      int workerThreads, int workerQueue) {
            this(budgetMicros, budgetMinMicros, maxJobs, maxJobsPerOwner, strict, workerThreads, workerQueue, COMPUTE_LIMIT_DEFAULT);
        }
    }

    private record Computed(Entry entry, Object result, String failure, Throwable error, long micros) {}

    private final Host host;
    private final LongSupplier clock;
    private final Scheduler.Log log;
    private final Map<String, Scheduler> schedulers = new ConcurrentHashMap<>();
    private final Map<String, Queue<Entry>> incoming = new ConcurrentHashMap<>();
    /** Every job not yet ended, by id. */
    private final Map<String, Entry> live = new ConcurrentHashMap<>();
    /** Finished computations, by world, for that world's next tick. */
    private final Map<String, Queue<Computed>> computed = new ConcurrentHashMap<>();
    private final Workers workers;
    private volatile Limits limits = Limits.DEFAULTS;
    private long nextSeq;

    public WorkService(Host host, LongSupplier microsClock, Scheduler.Log log) {
        this(host, microsClock, log, null);
    }

    /** With fake worker threads, for the test harness ({@link Workers.Threads}). */
    WorkService(Host host, LongSupplier microsClock, Scheduler.Log log, Workers.Threads fakeThreads) {
        this.host = host;
        this.clock = microsClock;
        this.log = log;
        this.workers = new Workers(microsClock, (e, result, failure, error, micros) ->
            computed.computeIfAbsent(e.world, w -> new ConcurrentLinkedQueue<>()).add(new Computed(e, result, failure, error, micros)), log,
            fakeThreads);
        workers.limits(limits.workerThreads(), limits.workerQueue(), limits.computeLimitSeconds() * 1_000_000L);
    }

    public void limits(Limits l) {
        limits = l;
        workers.limits(l.workerThreads(), l.workerQueue(), l.computeLimitSeconds() * 1_000_000L);
        for (String world : schedulers.keySet()) host.onWorldThread(world, () -> {
            Scheduler s = schedulers.get(world);
            if (s != null) {
                s.limits(l.budgetMicros(), l.budgetMinMicros());
                s.strict(l.strict());
            }
        });
    }

    @Override
    public String apiVersion() {
        return API_VERSION;
    }

    @Override
    public Submitted submit(JobSpec spec, Job job) {
        if (spec == null || job == null || spec.priority() == null || blank(spec.owner()) || blank(spec.name())) {
            return Submitted.refused(Submitted.INVALID, "A job needs an owner, a name, a priority and the job itself.");
        }
        if (!host.isMod(spec.owner())) {
            return Submitted.refused(Submitted.INVALID, spec.owner() + " isn't a loaded mod's id.");
        }
        String world = spec.world() == null ? host.defaultWorld() : spec.world();
        if (world == null || !host.worldExists(world)) {
            return Submitted.refused(Submitted.UNKNOWN_WORLD, spec.world() == null ? "There's no default world." : "There's no world " + spec.world() + ".");
        }
        Entry e;
        synchronized (this) {
            Limits l = limits;
            if (live.size() >= l.maxJobs()) {
                return Submitted.refused(Submitted.TOO_MANY_JOBS, "The server already has " + live.size() + " jobs, its most.");
            }
            int mine = 0;
            for (Entry o : live.values()) {
                if (o.spec.owner().equals(spec.owner())) mine++;
            }
            if (mine >= l.maxJobsPerOwner()) {
                return Submitted.refused(Submitted.TOO_MANY_JOBS, spec.owner() + " already has " + mine + " jobs, its most.");
            }
            long seq = ++nextSeq;
            e = new Entry(Long.toString(seq), seq, spec, job, world, r -> host.onWorldThread(world, r));
            live.put(e.id, e);
        }
        incoming.computeIfAbsent(world, w -> new ConcurrentLinkedQueue<>()).add(e);
        return Submitted.accepted(e);
    }

    @Override
    public List<JobInfo> jobs() {
        List<Entry> all = new ArrayList<>(live.values());
        all.sort(Comparator.comparingLong(e -> e.seq));
        List<JobInfo> out = new ArrayList<>();
        for (Entry e : all) out.add(e.info());
        return out;
    }

    /** A live job's handle by id, for operators; null if there's none. */
    public JobHandle find(String id) {
        return id == null ? null : live.get(id);
    }

    /** Stops a live job before its next step, with the reason its listeners get. Returns false if there's none. */
    public boolean stop(String id, String reason) {
        Entry e = id == null ? null : live.get(id);
        if (e == null) return false;
        e.cancel(reason);
        return true;
    }

    /** Asks every job of an owner to stop. Returns how many. */
    public int stopAll(String owner, String reason) {
        int n = 0;
        for (Entry e : live.values()) {
            if (e.spec.owner().equalsIgnoreCase(owner)) {
                e.cancel(reason);
                n++;
            }
        }
        return n;
    }

    /** One tick of a world, on its thread. {@code lastLate}: whether its previous tick ran over its length. */
    public void tick(String world, boolean lastLate) {
        Scheduler s = schedulers.get(world);
        if (s == null) {
            Limits l = limits;
            s = new Scheduler(clock, log, this::ended, l.budgetMicros(), l.budgetMinMicros());
            s.strict(l.strict());
            s.offload(workers, host::gameThreadError);
            schedulers.put(world, s);
        } else {
            s.report(lastLate);
        }
        Queue<Entry> q = incoming.get(world);
        if (q != null) {
            for (Entry e; (e = q.poll()) != null;) s.add(e);
        }
        workers.check();
        Queue<Computed> done = computed.get(world);
        if (done != null) {
            for (Computed c; (c = done.poll()) != null;) s.deliver(c.entry, c.result, c.failure, c.error, c.micros);
        }
        s.tick();
    }

    /** The budget a world's next tick gets, or -1 before its first tick. */
    public long budget(String world) {
        Scheduler s = schedulers.get(world);
        return s == null ? -1 : s.budget();
    }

    /** A world closed: its jobs are cancelled, telling their listeners on this thread. */
    public void worldClosed(String world) {
        Scheduler s = schedulers.remove(world);
        Queue<Entry> q = incoming.remove(world);
        computed.remove(world);
        String reason = "the world closed";
        if (s != null) s.cancelAll(reason);
        if (q != null) {
            for (Entry e; (e = q.poll()) != null;) {
                if (e.finish(hledjolf.work.api.JobState.CANCELLED, null, reason, log)) ended(e);
            }
        }
    }

    /** The worker threads, for the test harness. */
    Workers workers() {
        return workers;
    }

    /** Computations waiting for a worker. */
    public int workersWaiting() {
        return workers.waiting();
    }

    /** Worker threads started in place of dead or abandoned ones since start (since 1.1, for {@code /deck work}). */
    public int workersReplaced() {
        return workers.replaced();
    }

    /** Whether worker threads are available: false with none set, or after they stopped (since 1.1). */
    public boolean workersAvailable() {
        return workers.available();
    }

    /**
     * The server is stopping: the workers stop, queued computations are dropped and their jobs cancelled, and
     * running ones get a second to finish before they're abandoned (the threads are daemons).
     */
    public void shutdown() {
        String reason = "the server is stopping";
        for (Entry e : workers.shutdown()) {
            e.cancel(reason);
            if (e.finish(hledjolf.work.api.JobState.CANCELLED, null, reason, log)) ended(e);
        }
    }

    /** A player left: the jobs done for them are cancelled before their next step. */
    public void playerLeft(String player) {
        for (Entry e : live.values()) {
            if (player != null && player.equals(e.spec.player())) e.cancel("the player left");
        }
    }

    private void ended(Entry e) {
        live.remove(e.id);
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
