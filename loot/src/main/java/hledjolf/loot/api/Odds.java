package hledjolf.loot.api;

import java.util.List;

/**
 * What a source can drop for one actor, with every rule applied.
 *
 * @param items each item that can drop, and each gated-off item (chance 0, {@code gated}), in the order they first
 *     appear
 * @param list the drop list the source rolls after any list swap, or null
 * @param partial true when not every rule could be weighed in the time allowed
 * @param fingerprint the fingerprint the same drop would have now ({@code loot.md}, "The fingerprint"); {@code ""}
 *     when no rule touches it
 */
public record Odds(List<Item> items, String list, boolean partial, String fingerprint) {
    public Odds {
        items = List.copyOf(items);
    }

    /**
     * One item's odds per drop.
     *
     * @param item the game id
     * @param chance the chance of at least one, 0 to 1
     * @param mean the mean count
     * @param min the fewest that can drop (0 when it may not drop)
     * @param max the most that can drop
     * @param gated true when a gate keeps it from dropping for this actor now
     * @param rules the rules that touched it, as {@code owner/name}, in the order they did
     */
    public record Item(String item, double chance, double mean, long min, long max, boolean gated, List<String> rules) {
        public Item {
            rules = List.copyOf(rules);
        }
    }

    /** One item's odds, or null when it can't drop and no rule gated it. */
    public Item item(String id) {
        for (Item i : items) if (i.item().equals(id)) return i;
        return null;
    }
}
