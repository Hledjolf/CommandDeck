package hledjolf.loot.api;

/**
 * A stack the power check held back from a roll (since 1.2): what it was, how many, why, and what made it.
 *
 * @param item the full game id, with its namespace
 * @param count at least 1
 * @param reason why the power check held it back
 * @param by the rule that made it ({@code owner/name}), or the id of the list that gave it, as the server log names it
 */
public record Withheld(String item, long count, Reason reason, String by) {
    public Withheld {
        if (item == null) throw new IllegalArgumentException("an item id is required");
        if (count < 1) throw new IllegalArgumentException("a count is at least 1: " + count);
        if (reason == null) throw new IllegalArgumentException("a reason is required");
    }

    /** Why the power check held a stack back. */
    public enum Reason {
        /** Over the zone's Hard band. */
        OVER_BUDGET,
        /** The scale can't rate it, and the operator hasn't approved it. */
        UNRATABLE,
        /** No position was given, or nobody can tell the zone there, so its strength can't be checked. */
        UNKNOWN_ZONE
    }
}
