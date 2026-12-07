package hledjolf.loader;

import hledjolf.loader.api.Grant;
import hledjolf.power.api.EffectDescription;
import hledjolf.power.api.Power;
import hledjolf.power.api.Rating;
import hledjolf.power.api.Verdict;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Holds what an entry grants to its budget. */
interface PowerCheck {
    /** Why a grant is over its budget, or null when it's within. */
    String over(Grant g);

    /** One item grade step, the largest effect that passes, in the steps effects are rated in. */
    double GRADE_STEPS = 2.0;

    /** By the power ratings; without them only the engine's own points are checked. */
    static PowerCheck by(Power power) {
        return g -> {
            List<String> why = new ArrayList<>();
            if (g.points() != null && g.points() > g.ceiling()) why.add(String.format(Locale.ROOT, "%.0f points over its budget's %.0f", g.points() - g.ceiling(), g.ceiling()));
            if (power != null && !g.items().isEmpty()) {
                // The ratings' own answer, as for loot and kits: a cosmetic item passes, and one the scale can't rate doesn't.
                Verdict v = power.check(g.items(), g.budget(), false);
                if (!v.within()) why.add(v.reasons().isEmpty() ? "over its budget" : String.join("; ", v.reasons()));
            }
            if (power != null) {
                for (EffectDescription e : g.effects()) {
                    Rating r = power.rateEffect(e);
                    if (r == null) continue;
                    if (r.has(Rating.CLIFF)) why.add("an effect without a finite worth (" + r.reason() + ")");
                    else if (r.steps() != null && r.steps() > GRADE_STEPS + 1e-9) why.add(String.format(Locale.ROOT, "an effect worth %+.0f points, over one grade step", r.points()));
                }
            }
            return why.isEmpty() ? null : String.join("; ", why);
        };
    }
}
