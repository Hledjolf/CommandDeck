package hledjolf.work;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * The shared worker threads for computation off the game thread ({@code work.md}, "Computing off the game thread").
 * Daemon threads at the lowest priority, as many as {@code work_worker_threads}, taking computations in priority
 * class order, then in the order they came. At most {@code work_worker_queue} wait or are reserved by a step that
 * asked {@code workerRoom()}; a full queue reserves no more. A finished computation goes back through
 * {@link Deliver}, which hands it to the job's world's thread.
 *
 * <p>What happens when a computation fails, runs too long or its thread dies is {@link WorkerPool}'s; this class
 * only gives it threads. Everything is under this object's lock.
 */
final class Workers implements Scheduler.Offload {
    /** How long a shutdown waits for running computations before abandoning them. */
    static final long SHUTDOWN_MILLIS = 1000;

    interface Deliver {
        /** {@code failure}: the job fails with this reason; null, and the job gets {@code result}. */
        void deliver(Entry e, Object result, String failure, Throwable error, long micros);
    }

    /** Starts and interrupts the thread behind a slot. The test harness gives fake ones. */
    interface Threads {
        void start(int slot);

        void interrupt(int slot);
    }

    private final LongSupplier clock;
    private final Map<Integer, Thread> threads = new HashMap<>();
    final WorkerPool pool;

    Workers(LongSupplier microsClock, Deliver deliver, Scheduler.Log log) {
        this(microsClock, deliver, log, null);
    }

    /** {@code fake}: threads that aren't real; the caller drives {@link #pool} itself, holding this object's lock. */
    Workers(LongSupplier microsClock, Deliver deliver, Scheduler.Log log, Threads fake) {
        this.clock = microsClock;
        this.pool = new WorkerPool(new WorkerPool.Port() {
            @Override
            public void start(int slot) {
                if (fake != null) {
                    fake.start(slot);
                    return;
                }
                Thread t = new Thread(() -> run(slot), "CommandDeck work " + slot);
                t.setDaemon(true);
                t.setPriority(Thread.MIN_PRIORITY);
                threads.put(slot, t);
                t.start();
            }

            @Override
            public void interrupt(int slot) {
                if (fake != null) {
                    fake.interrupt(slot);
                    return;
                }
                Thread t = threads.get(slot);
                if (t != null) t.interrupt();
            }

            @Override
            public void deliver(Entry e, Object result, String failure, Throwable error, long micros) {
                deliver.deliver(e, result, failure, error, micros);
            }

            @Override
            public void warn(String message) {
                log.warn(message);
            }

            @Override
            public void severe(String message, Throwable error) {
                log.severe(message, error);
            }
        });
    }

    /** The operator's settings: how many threads, how many computations may wait, and the time limit. */
    synchronized void limits(int threadCount, int queueCap, long computeLimitMicros) {
        pool.limits(threadCount, queueCap, computeLimitMicros);
        notifyAll();
    }

    @Override
    public synchronized boolean available() {
        return pool.available();
    }

    @Override
    public synchronized String unavailableReason() {
        return pool.unavailableReason();
    }

    @Override
    public synchronized boolean reserve() {
        return pool.reserve();
    }

    @Override
    public synchronized void release() {
        pool.release();
    }

    @Override
    public synchronized void offer(Entry e, Supplier<?> work) {
        pool.offer(e, work, clock.getAsLong());
        notify();
    }

    /** Computations waiting for a worker. */
    synchronized int waiting() {
        return pool.waiting();
    }

    /** Workers started in place of dead or abandoned ones, since start. */
    synchronized int replaced() {
        return pool.replaced();
    }

    /** The time limit: a computation past it fails its job, is interrupted, and later abandoned. */
    synchronized void check() {
        pool.check(clock.getAsLong());
        notifyAll();
    }

    /**
     * Stops the workers: what's queued is returned (its jobs are the caller's to cancel), and running computations
     * get {@link #SHUTDOWN_MILLIS} to finish before they're abandoned.
     */
    List<Entry> shutdown() {
        List<Entry> dropped;
        List<Thread> running;
        synchronized (this) {
            dropped = pool.shutdown();
            running = List.copyOf(threads.values());
            notifyAll();
        }
        long until = System.nanoTime() + SHUTDOWN_MILLIS * 1_000_000;
        for (Thread t : running) {
            long ms = (until - System.nanoTime()) / 1_000_000;
            if (ms <= 0) break;
            try {
                t.join(ms);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        return dropped;
    }

    private void run(int slot) {
        Throwable escaped = null;
        try {
            while (true) {
                WorkerPool.Task task;
                Supplier<?> work;
                synchronized (this) {
                    while (true) {
                        if (pool.shouldExit(slot)) {
                            pool.exited(slot);
                            threads.remove(slot);
                            notifyAll();
                            return;
                        }
                        task = pool.take(slot, clock.getAsLong());
                        if (task != null) break;
                        try {
                            wait();
                        } catch (InterruptedException e) {
                            // Interrupted while idle (a time limit that just missed): nothing to stop.
                        }
                    }
                    work = task.work;
                }
                Thread.interrupted();
                Object result = null;
                Throwable error = null;
                try {
                    result = work.get();
                } catch (Throwable t) {
                    error = t;
                }
                work = null;
                synchronized (this) {
                    pool.done(slot, task, result, error, clock.getAsLong());
                    if (!threads.containsKey(slot) || !pool.isSlot(slot)) {
                        threads.remove(slot);
                        notifyAll();
                        return;
                    }
                }
            }
        } catch (Throwable t) {
            escaped = t;
        } finally {
            if (escaped != null) {
                synchronized (this) {
                    threads.remove(slot);
                    pool.died(slot, escaped, clock.getAsLong());
                    notifyAll();
                }
            }
        }
    }
}
