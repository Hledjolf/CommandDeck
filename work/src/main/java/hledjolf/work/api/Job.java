package hledjolf.work.api;

/**
 * A resumable job. Each call works until the slice says time's up, then returns; the job keeps its own state
 * between calls. Called on the job's world's thread, never two at once.
 */
@FunctionalInterface
public interface Job {
    Step step(Slice slice);
}
