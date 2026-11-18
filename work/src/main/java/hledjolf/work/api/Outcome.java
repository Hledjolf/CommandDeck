package hledjolf.work.api;

/**
 * How a job ended.
 *
 * @param state {@code DONE}, {@code FAILED} or {@code CANCELLED}
 * @param result the job's result when {@code DONE}, else null
 * @param reason why it failed or was cancelled, else null
 * @param microsUsed the job's time over all its steps
 */
public record Outcome(JobState state, Object result, String reason, long microsUsed) {}
