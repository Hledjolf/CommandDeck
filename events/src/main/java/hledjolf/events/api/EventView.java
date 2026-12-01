package hledjolf.events.api;

import hledjolf.conditions.api.JsonObjectView;

/** A delivered event, read-only: the envelope ({@code events.md}, "The envelope") and the payload. */
public interface EventView {
    String type();

    /** Unique and rising within the process; not kept across restarts. */
    long id();

    /** The world's tick when it was emitted (the server's, for a server-wide event). */
    long tick();

    /** The world's name, or null for a server-wide event. */
    String world();

    /** The emitting mod's id, as the game reports it. Set by the bus, never from the payload. */
    String emitter();

    /** The scoped owner it was emitted for, or null. */
    String owner();

    JsonObjectView payload();

    String payloadJson();
}
