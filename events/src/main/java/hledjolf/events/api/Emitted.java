package hledjolf.events.api;

/**
 * The result of an emit: ok with the event's id, or refused with a code ({@code invalid}, {@code unknown_type},
 * {@code wrong_thread} (no longer given since 1.4.1), {@code queue_full}, {@code too_large}, {@code reserved}), the payload's JSON Pointer for
 * {@code invalid} ({@code ""} is its root), and a message.
 */
public record Emitted(boolean ok, long id, String code, String pointer, String message) {
    public static Emitted accepted(long id) {
        return new Emitted(true, id, null, null, null);
    }

    public static Emitted refused(String code, String pointer, String message) {
        return new Emitted(false, -1, code, pointer, message);
    }
}
