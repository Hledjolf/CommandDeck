package hledjolf.conditions.api;

/**
 * Resolves the place references of one namespace (since 1.2). On the game's thread, within the evaluator's budget;
 * it must not change the game. Answers are never cached past one evaluation, since places move when quests stage
 * them: a source that's slow to answer keeps its own cache.
 */
@FunctionalInterface
public interface PlaceSource {
    /** The place for an id (the part after {@code place:<namespace>:}), or null for UNKNOWN. */
    Place resolve(String id);
}
