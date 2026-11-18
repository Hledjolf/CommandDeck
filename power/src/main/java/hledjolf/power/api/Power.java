package hledjolf.power.api;

import java.util.List;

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

    /** {@code "1.0"}. */
    String apiVersion();

    /** The scale's {@code format_version}. */
    String scaleVersion();

    /**
     * An item's rating, vanilla or a mod's, rated from the game's registry at server start: armor and weapons from
     * their stats, consumables and other items that apply effects from those effects, anything else unrated (a vanilla
     * item keeps the scale's zone). A stack counts by the scale's count rule; until the scale has one, a stack
     * counts once.
     */
    Rating rateItem(String itemId, long count);

    /** An effect's rating, as a delta in points, with the flags {@code mobility}, {@code escape} and {@code cosmetic}. */
    Rating rateEffect(EffectDescription effect);

    /**
     * A bundle's rating. The scale doesn't define bundles of different items yet: until it does, a bundle rates as
     * the highest of its parts, an item without points at its zone's reference points, and says {@code provisional}.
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
