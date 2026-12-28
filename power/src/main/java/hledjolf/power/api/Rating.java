package hledjolf.power.api;

import java.util.Set;

/**
 * A rating on the power scale. For an item or a bundle, {@code points} is a level (0 is the game's fresh player);
 * for an effect, or an item flagged {@link #EFFECT}, it's a delta, added to its bearer's points. Points are floats: round them only for display.
 *
 * @param points the points, or null when there are none (a material, a cliff, unrated)
 * @param zone the zone the item belongs to, or null (an effect or effect item, a mod's own material, an item the vanilla
 *     world doesn't give)
 * @param flags what else is known: {@link #DECLARED}, {@link #EFFECT}, {@link #COSMETIC}, {@link #ANOMALY}, {@link #UNRATED}, {@link #CLIFF},
 *     {@link #PROVISIONAL}, {@link #MOBILITY}, {@link #ESCAPE}
 * @param reason why it's unrated, or {@code cliff:<part>} for a cliff, or (since 1.4.6) {@code partial:<stat>,<stat>} for
 *     armor rated without some of its stats; null when there's nothing to say
 * @param scaleVersion the {@code format_version} of the scale that rated it
 */
public record Rating(Double points, Integer zone, Set<String> flags, String reason, String scaleVersion) {
    /** Rated as its mod declares (its sidecar), not by the method. */
    public static final String DECLARED = "declared";
    /** Rated from the effects it applies (a potion, food with a buff): its points are a delta, and it has no zone. */
    public static final String EFFECT = "effect";
    /** Worth nothing in a fight: an effect that's only looks and messages, or an item the game shows has no stats (since 1.1). */
    public static final String COSMETIC = "cosmetic";
    /** On the scale's generated list of items more than a step outside their zone. Its points are its stats' all the same. */
    public static final String ANOMALY = "anomaly";
    /** Neither points nor zone; the reason says why. */
    public static final String UNRATED = "unrated";
    /** Infinite over the whole fight (invulnerable for ever): no finite points. */
    public static final String CLIFF = "cliff";
    /** Rated by a rule the scale doesn't define yet (bundles of different items). */
    public static final String PROVISIONAL = "provisional";
    /** Changes movement (speed, a movement lock, knockback); adds no points. */
    public static final String MOBILITY = "mobility";
    /** Lets its bearer leave a fight. */
    public static final String ESCAPE = "escape";
    /** Since 1.4.6: armor that leaves its wearer weaker than bare, rated at the bottom of the scale (0 points, zone 1). */
    public static final String PENALTY = "penalty";
    /** Since 1.4.6: armor rated from Health and Physical alone; the reason names the stats it also changes. */
    public static final String PARTIAL = "partial";

    public Rating {
        flags = Set.copyOf(flags);
        if (points != null && !Double.isFinite(points)) throw new IllegalArgumentException("points are finite: " + points);
    }

    /** Unrated, with the reason. */
    public static Rating unrated(String reason, String scaleVersion) {
        return new Rating(null, null, Set.of(UNRATED), reason, scaleVersion);
    }

    public boolean has(String flag) {
        return flags.contains(flag);
    }

    /** The points in steps (×1.25 each), the unit effects are rated in; null without points. */
    public Double steps() {
        return points == null ? null : points / (1000.0 * Math.log10(1.25));
    }

    /** What players see: whole points, never below 0; null without points. */
    public Long display() {
        return points == null ? null : Math.max(0, (long) Math.rint(points));
    }
}
