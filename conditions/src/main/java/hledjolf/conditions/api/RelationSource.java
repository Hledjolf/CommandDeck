package hledjolf.conditions.api;

/**
 * Since API 1.3: a mod's knowledge of who is on whose side, for the shared types {@code allied}, {@code hostile} and
 * {@code noncombatant}. Given entity ids (on Hytale the entity's UUID as text), each answers TRUE, FALSE, or UNKNOWN
 * when it doesn't know them; null counts as UNKNOWN. Same rules as an {@link OwnerSource}: on the game's thread, without
 * changing the game, within the evaluator's budget. One that throws or runs late answers UNKNOWN. A source can't make a
 * noncombatant hostile: the library answers that before it asks.
 */
public interface RelationSource {
    /** Whether {@code a} is an ally of {@code b}. */
    default Answer allied(String a, String b) {
        return Answer.UNKNOWN;
    }

    /** Whether {@code a} is hostile to {@code b}. */
    default Answer hostile(String a, String b) {
        return Answer.UNKNOWN;
    }

    /** Whether the entity is essential, such as a questgiver, and so a noncombatant. */
    default Answer essential(String entityId) {
        return Answer.UNKNOWN;
    }
}
