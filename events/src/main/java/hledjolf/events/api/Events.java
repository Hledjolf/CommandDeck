package hledjolf.events.api;

import hledjolf.conditions.api.Registered;
import java.util.List;

/**
 * The shared event bus ({@code events.md}): one per game process, hosted in CommandDeck. Mods register event types,
 * emit events of them, and subscribe. Events are delivered on the game's thread, after the emitting call returns,
 * at the end of the tick.
 */
public interface Events {
    /** The bus, or null without CommandDeck (or before it has started). */
    static Events lookup() {
        return Installed.current();
    }

    /** {@code "1.1"} ({@code "1.0"} before CommandDeck 1.4.2, without {@link #heard}). */
    String apiVersion();

    Registered registerEventType(EventTypeRegistration registration);

    /**
     * Queues an event for delivery at the end of the tick. The emitting mod is the caller, as the game reports it;
     * {@code world} null for a server-wide event; {@code owner} the scoped owner it's emitted for, or null. From any
     * thread (since 1.4.1): the event is delivered on the world's thread, in order. A computation on a worker should
     * still hand its result to its job, and the job emits, so the event follows the job's own order.
     */
    Emitted emit(String type, String payloadJson, String world, String owner);

    /**
     * Whether any subscription, or an operator's watch, is there for this type now: for the type itself or its namespace,
     * whatever its filter, and also while it's suspended (since 1.1). An emitter that would have to gather data or build a large
     * payload asks first, and skips an event nobody would get. An event goes to the subscriptions there are when it's
     * emitted, so skipping one nobody hears never costs a subscriber anything.
     * <p>
     * <b>Ask at every emit, and never keep the answer:</b> a mod can subscribe at any time, and an emitter that remembered
     * {@code false} would never tell it anything. It costs a lookup. Any thread.
     */
    boolean heard(String type);

    /**
     * {@code pattern}: a type ({@code core.deed}) or a namespace with a star ({@code customaffordances.*}). It gets the events
     * emitted from now on, not those already waiting for the end of the tick (since 1.1).
     */
    Subscription subscribe(String owner, String pattern, EventFilter filter, Listener listener);

    /** Cancels every subscription of this owner and its scoped owners ({@code owner/...}). Returns how many. */
    int removeAll(String owner);

    /** Every registered type, sorted by name. */
    List<EventTypeInfo> types();

    /**
     * The entity ids of players and NPCs within {@code radius} (16 when 0 or less; at most 64) of a position,
     * alive and loaded ({@code deed.md}, "Witnesses"). No line of sight in 1.0. On the game's thread.
     */
    List<String> witnesses(String world, double x, double y, double z, double radius);

    /**
     * A deed kind's categories in the {@code deed_kind} registry, the kind itself first. A kind with no entry has
     * only itself ({@code deed.md}).
     */
    List<String> deedCategories(String kind);
}
