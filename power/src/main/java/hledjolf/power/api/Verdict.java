package hledjolf.power.api;

import java.util.List;

/**
 * Whether a bundle fits a budget.
 *
 * @param within true when every item is placed, the bundle's points are at or under the budget's ceiling, no item
 *     comes from a zone the band doesn't allow, and no effect item's delta is over one grade step (effect items aren't
 *     held to the ceiling). A cosmetic item is within any budget
 * @param overBy how many points the bundle is over the ceiling; 0 when it isn't
 * @param needsOperator true when the bundle isn't within its budget and the granting mod's operator hasn't opted in;
 *     true whatever the opt-in for an item with neither points nor zone
 * @param reasons why it isn't within, for logs and operators, then every effect item with its delta; empty when it's
 *     within and has no effect items
 * @param rating the bundle's rating, with the scale's version
 */
public record Verdict(boolean within, double overBy, boolean needsOperator, List<String> reasons, Rating rating) {
    public Verdict {
        reasons = List.copyOf(reasons);
    }
}
