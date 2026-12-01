package hledjolf.events.api;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Narrows a subscription: a world; payload fields, by JSON Pointer, that must hold this text ({@code /watch/owner},
 * {@code /watch/name}); and for {@code core.deed}, a {@link #kind(String) kind} that matches the deed's kind or one
 * of its {@code deed_kind} categories. Filters only spare a subscriber calls; it still checks what it gets.
 */
public final class EventFilter {
    private final String world;
    private final Map<String, String> fields;
    private final String kind;

    private EventFilter(String world, Map<String, String> fields, String kind) {
        this.world = world;
        this.fields = Map.copyOf(fields);
        this.kind = kind;
    }

    public static EventFilter any() {
        return new EventFilter(null, Map.of(), null);
    }

    public EventFilter world(String w) {
        return new EventFilter(w, fields, kind);
    }

    /** A payload field ({@code /watch/name}) whose text must equal {@code value}. */
    public EventFilter field(String pointer, String value) {
        Map<String, String> f = new LinkedHashMap<>(fields);
        f.put(pointer, value);
        return new EventFilter(world, f, kind);
    }

    /** For {@code core.deed}: the deed's kind, or one of its categories ({@code core:mercy}). */
    public EventFilter kind(String kindOrCategory) {
        return new EventFilter(world, fields, kindOrCategory);
    }

    public String world() {
        return world;
    }

    public Map<String, String> fields() {
        return fields;
    }

    public String kind() {
        return kind;
    }
}
