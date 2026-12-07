package hledjolf.power.api;

import java.util.List;
import java.util.OptionalDouble;
import java.util.OptionalLong;

/**
 * Power ratings on Game Tactics Analysis's power scale ({@code gametacticsanalysis.power}): rate items, effects and
 * bundles, and check a reward against a budget. One per game process, installed by the hosting mod. Every answer
 * carries the scale's {@code format_version}. Any thread.
 */
public interface Power {
    /** The ratings, or null when they aren't installed (no host mod, or it hasn't started yet). */
    static Power lookup() {
        return Installed.current();
    }

    /** {@code "1.1"} ({@code "1.0"} before CommandDeck 1.4.2, without {@link #zoneReference} and {@link #trivializingAmount}). */
    String apiVersion();

    /** The scale's {@code format_version}. */
    String scaleVersion();

    /** A zone's reference points: what its best common gear is worth. Empty for zone 0 and a zone the scale doesn't have (since 1.1). */
    OptionalDouble zoneReference(int zone);

    /**
     * How many of a material would craft all the gear of the lowest zone whose gear takes it: a stack of that many counts one
     * tier up. Empty for an item no gear takes (since 1.1). It's the table's amount, even under 20, where
     * {@link #rateBundle}'s curve ends at the item's own zone's reference.
     */
    OptionalLong trivializingAmount(String itemId);

    /**
     * An item's rating, vanilla or a mod's, rated from the game's registry at server start: armor and weapons from
     * their stats, consumables and other items that apply effects from those effects, 0 and {@link Rating#COSMETIC} for one
     * the game shows has no stats and no recipe takes (since 1.1), anything else unrated (a vanilla item keeps the scale's
     * zone). It's one unit's rating, whatever the count: {@link #rateBundle} says what a stack is worth.
     */
    Rating rateItem(String itemId, long count);

    /** An effect's rating, as a delta in points, with the flags {@code mobility}, {@code escape} and {@code cosmetic}. */
    Rating rateEffect(EffectDescription effect);

    /**
     * A bundle's rating. The scale doesn't define bundles of different items yet: until it does, a bundle rates as
     * the highest of its parts, and says {@code provisional}. A material (a zone and no points) counts as its zone's
     * reference less one item grade step for one unit, and rises with the amount, on a log curve, to one tier up at its
     * trivializing amount (since 1.1; before, any amount counted as the zone's reference). Under an amount of 20 the curve
     * ends at the item's own zone's reference instead, and an item already at or above it keeps its own points.
     */
    Rating rateBundle(List<ItemCount> items);

    /** Whether a bundle fits a budget; {@code optedIn} is the granting mod's operator allowing excessive rewards. */
    Verdict check(List<ItemCount> items, Budget budget, boolean optedIn);

    /**
     * A player's points: those of their worn armor and held weapon, as one player (the mean of the two halves' item
     * points). Unrated when the player isn't known, or the game has no scale. Hytale reads a player only on their
     * world's thread: asked from another, the player isn't found.
     *
     * @param playerId the game's player id (Hytale: their UUID)
     */
    Rating playerPoints(String playerId);
}
