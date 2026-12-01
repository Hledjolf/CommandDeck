package hledjolf.conditions.api;

/**
 * A mod's own condition type. {@code type} is namespaced ({@code buffeffects.has_effect}); {@code schema} is
 * JSON Schema text for the condition object, {@code type} included; {@code owner} is the registering mod's id.
 * Since 1.2, {@code answersForPositions}: whether the evaluator answers for a position subject ({@code {here}},
 * through {@link Context#here()}); when false, the library answers UNKNOWN for one without calling it.
 */
public record TypeRegistration(String type, String owner, String schema, Evaluator evaluator, String description,
                               boolean answersForPositions) {
    /** A type that answers only for entities, as in 1.0 and 1.1. */
    public TypeRegistration(String type, String owner, String schema, Evaluator evaluator, String description) {
        this(type, owner, schema, evaluator, description, false);
    }
}
