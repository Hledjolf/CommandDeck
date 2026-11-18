package hledjolf.power.api;

/**
 * What a reward may be worth: a zone and a reward band, as Game Tactics Analysis's reward bands define them, or a
 * ceiling in points. Exactly one of the two forms is set.
 *
 * @param zone the quest's zone (for a band), or null
 * @param band the reward band (for a zone), or null
 * @param ceiling the highest points allowed, or null for a zone and band
 */
public record Budget(Integer zone, Band band, Double ceiling) {
    /** The reward bands, from the easiest quest to a capstone fight. */
    public enum Band {
        /** Winnable on auto-attack, or no combat: one item grade step below the zone's reference. */
        ERRAND,
        /** Winnable by knowing the character: the zone's reference. */
        STANDARD,
        /** Needs tactics or a matched build: one item grade step above, and items from the next zone. */
        HARD,
        /** A capstone fight: the next zone's reference, and items from the next zone. */
        BOSS
    }

    public Budget {
        boolean banded = zone != null && band != null;
        if (banded == (ceiling != null) || (!banded && (zone != null || band != null))) {
            throw new IllegalArgumentException("a budget is a zone and a band, or a ceiling in points");
        }
        if (ceiling != null && !Double.isFinite(ceiling)) throw new IllegalArgumentException("a ceiling is finite: " + ceiling);
    }

    public static Budget of(int zone, Band band) {
        return new Budget(zone, band, null);
    }

    public static Budget points(double ceiling) {
        return new Budget(null, null, ceiling);
    }
}
