package hledjolf.events.api;

/** A subscription, or a refusal: {@code code} is {@code invalid} or {@code too_many} when {@link #ok()} is false. */
public interface Subscription {
    boolean ok();

    String code();

    String message();

    /** Stops it. Harmless when already cancelled, or refused. */
    void cancel();
}
