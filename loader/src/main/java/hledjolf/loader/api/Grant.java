package hledjolf.loader.api;

import hledjolf.power.api.Budget;
import hledjolf.power.api.EffectDescription;
import hledjolf.power.api.ItemCount;
import java.util.List;

/**
 * What an entry gives its user, for the power check, and what it may be worth. An item the
 * game shows has no stats is cosmetic and passes; one the scale can't rate goes to the operator ({@code power.md}, rules 4 to 6).
 * Effects are temporary: one up to a grade step passes, as in {@code Power.check}.
 *
 * @param items what it gives, as one bundle
 * @param effects the effects it applies
 * @param budget what the items may be worth; null when there are none
 * @param points the engine's own rating, instead of items and effects, or null
 * @param ceiling what {@code points} may be
 */
public record Grant(List<ItemCount> items, List<EffectDescription> effects, Budget budget, Double points, Double ceiling) {
    public Grant {
        items = items == null ? List.of() : List.copyOf(items);
        effects = effects == null ? List.of() : List.copyOf(effects);
        if (!items.isEmpty() && budget == null) throw new IllegalArgumentException("items need a budget");
        if ((points == null) != (ceiling == null)) throw new IllegalArgumentException("points need their ceiling");
    }

    public static Grant items(List<ItemCount> items, Budget budget) {
        return new Grant(items, List.of(), budget, null, null);
    }

    public static Grant effects(List<EffectDescription> effects) {
        return new Grant(List.of(), effects, null, null, null);
    }

    /** Rated by the engine itself. */
    public static Grant points(double points, double ceiling) {
        return new Grant(List.of(), List.of(), null, points, ceiling);
    }
}
