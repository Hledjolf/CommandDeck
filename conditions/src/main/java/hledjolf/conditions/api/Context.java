package hledjolf.conditions.api;

import java.util.Map;

/**
 * What a condition is evaluated for. {@code actor} is {@code {self}} and {@code target} is {@code {target}}: each
 * a player's or an entity's id, or null. {@code placeholders} are the consumer's own (names without braces), and
 * {@code counters} feed {@code counter}. Since 1.2, {@code here} is {@code {here}}: a position, or null.
 */
public record Context(String actor, String target, Map<String, String> placeholders, Map<String, Long> counters, long tick,
                      Position here) {
    public Context {
        placeholders = placeholders == null ? Map.of() : Map.copyOf(placeholders);
        counters = counters == null ? Map.of() : Map.copyOf(counters);
    }

    /** A context with no {@code {here}}, as in 1.0 and 1.1. */
    public Context(String actor, String target, Map<String, String> placeholders, Map<String, Long> counters, long tick) {
        this(actor, target, placeholders, counters, tick, null);
    }

    public static Context of(String actor) {
        return new Context(actor, null, null, null, 0);
    }

    /** The same context with {@code {here}} set. */
    public Context at(Position p) {
        return new Context(actor, target, placeholders, counters, tick, p);
    }
}
