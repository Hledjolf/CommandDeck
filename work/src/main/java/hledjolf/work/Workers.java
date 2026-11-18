package hledjolf.work;

import java.util.ArrayList;
import java.util.List;
import java.util.PriorityQueue;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * The shared worker threads for computation off the game thread ({@code work.md}, "Computing off the game thread").
 * Daemon threads at the lowest priority, as many as {@code work_worker_threads}, taking computations in priority
 * class order, then in the order they came. At most {@code work_worker_queue} wait or are reserved by a step that
 * asked {@code workerRoom()}; a full queue reserves no more. A
 * finished computation goes back through {@link Deliver}, which hands it to the job's world's thread.
 */
final class Workers implements Scheduler.Offload {
    /** How long a shutdown waits for running computations before abandoning them. */
    static final long SHUTDOWN_MILLIS = 1000;

    interface Deliver {
        void deliver(Entry e, Object result, Throwable error, long micros);
    }

    private record Task(Entry entry, Supplier<?> work, long order) {}

    private final LongSupplier clock;
    private final Deliver deliver;
    private final PriorityQueue<Task> queue = new PriorityQueue<>((a, b) -> {
        int c = a.entry.spec.priority().compareTo(b.entry.spec.priority());
        return c != 0 ? c : Long.compare(a.order, b.order);
    });
    private final List<Thread> threads = new ArrayList<>();
    private int wanted;
    private int cap;
    /** Places held for steps that asked {@code workerRoom()} and haven't returned yet. */
    private int reserved;
    private long nextOrder;
    private int nextName;
    private boolean stopping;

    Workers(LongSupplier microsClock, Deliver deliver) {
        this.clock = microsClock;
        this.deliver = deliver;
    }

    /** The operator's settings: how many threads, and how many computations may wait. */
    synchronized void limits(int threadCount, int queueCap) {
        wanted = Math.max(0, threadCount);
        cap = Math.max(1, queueCap);
        startThreads();
        notifyAll();
    }

    @Override
    public synchronized boolean available() {
        return !stopping && wanted > 0;
    }

    @Override
    public synchronized boolean reserve() {
        if (!available() || queue.size() + reserved >= cap) return false;
        reserved++;
        return true;
    }

    @Override
    public synchronized void release() {
        if (reserved > 0) reserved--;
    }

    @Override
    public synchronized void offer(Entry e, Supplier<?> work) {
        release();
        if (stopping) return;
        queue.add(new Task(e, work, nextOrder++));
        notify();
    }

    /** Computations waiting for a worker. */
    synchronized int waiting() {
        return queue.size();
    }

    /**
     * Stops the workers: what's queued is returned (its jobs are the caller's to cancel), and running computations
     * get {@link #SHUTDOWN_MILLIS} to finish before they're abandoned.
     */
    List<Entry> shutdown() {
        List<Entry> dropped = new ArrayList<>();
        List<Thread> running;
        synchronized (this) {
            stopping = true;
            for (Task t; (t = queue.poll()) != null;) dropped.add(t.entry);
            running = new ArrayList<>(threads);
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

    private void startThreads() {
        while (!stopping && threads.size() < wanted) {
            Thread t = new Thread(this::run, "CommandDeck work " + ++nextName);
            t.setDaemon(true);
            t.setPriority(Thread.MIN_PRIORITY);
            threads.add(t);
            t.start();
        }
    }

    private void run() {
        while (true) {
            Task task;
            synchronized (this) {
                while (!stopping && threads.size() <= wanted && queue.isEmpty()) {
                    try {
                        wait();
                    } catch (InterruptedException e) {
                        threads.remove(Thread.currentThread());
                        return;
                    }
                }
                if (stopping || threads.size() > wanted) {
                    // Shutting down, or one thread too many after the setting went down.
                    threads.remove(Thread.currentThread());
                    return;
                }
                task = queue.poll();
            }
            // A job cancelled or ended while it waited has no use for the result.
            if (task.entry.cancelReason != null || task.entry.state.finished()) continue;
            long start = clock.getAsLong();
            Object result = null;
            Throwable error = null;
            try {
                result = task.work.get();
            } catch (VirtualMachineError fatal) {
                throw fatal;
            } catch (Throwable t) {
                error = t;
            }
            deliver.deliver(task.entry, result, error, Math.max(0, clock.getAsLong() - start));
        }
    }
}
