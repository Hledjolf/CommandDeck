package hledjolf.work.api;

public enum JobState {
    /** Submitted, not yet run. */
    WAITING,
    RUNNING,
    /** Its {@code compute} work is on a worker thread: not stepped, not eligible, not starving. */
    COMPUTING,
    /** By the owner or an operator. */
    PAUSED,
    DONE,
    FAILED,
    CANCELLED;

    public boolean finished() {
        return this == DONE || this == FAILED || this == CANCELLED;
    }
}
