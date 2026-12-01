package hledjolf.events.api;

/** Gets events, on the game's thread, with the evaluator's budget. It must not assume it sees an event once. */
@FunctionalInterface
public interface Listener {
    void onEvent(EventView event);
}
