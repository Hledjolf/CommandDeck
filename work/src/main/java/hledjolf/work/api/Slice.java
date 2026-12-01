package hledjolf.work.api;

/** One step's share of the tick. Check it often: nothing interrupts a step, and an overrun is charged as debt. */
public interface Slice {
    /** Microseconds left; negative once overrun. */
    long microsLeft();

    /** {@code microsLeft() <= 0}. */
    boolean expired();

    /** Progress in the job's own units, for {@code /deck work} and the owner's window; {@code total} -1 when unknown. */
    void progress(long done, long total);

    /**
     * The last {@code compute}'s result. Null before any. Since 1.1, a computation that throws fails its job
     * ({@code compute error: <class>}) and the next step isn't called, so this never throws.
     */
    Object result();

    /**
     * Whether a {@code compute} from this step will get a worker. True reserves a place in the queue for this step
     * (released if the step doesn't use it); false: don't copy yet. A {@code compute} without a reservation fails
     * the job ({@code no worker room}).
     */
    boolean workerRoom();

    /**
     * False when there are no workers at all (none set, or a game without threads): {@link #workerRoom()} will never
     * be true, and a {@code compute} fails the job ({@code no workers}, or {@code workers stopped} once worker threads
     * died too often; since 1.1). Use a sliced path, or tell the user.
     */
    boolean workersAvailable();
}
