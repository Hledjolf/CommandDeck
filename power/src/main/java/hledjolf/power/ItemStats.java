package hledjolf.power;

import hledjolf.power.api.EffectDescription;
import java.util.List;

/**
 * What a game adapter reads about one installed item, for the ratings: the port between a game's item registry and
 * the rating method. Game-neutral; the adapter fills in what its game has.
 *
 * @param id the game's item id
 * @param vanilla true for the game's own items (Hytale: the {@code Hytale:Hytale} pack)
 * @param categories the game's item categories (Hytale: {@code Items.Weapons}, {@code Items.Potions}, ...)
 * @param consumable the game says it's consumed on use
 * @param tool the item has tool stats
 * @param weapon the item has weapon stats
 * @param armor its armor stats, or null
 * @param damage a weapon's total damage over all its attacks (each attack's base damage, all causes), or null
 * @param effects the effects the item applies to its user, at their duration, or empty
 * @param resourceTypes the resource types it can stand in for in recipes, or empty
 */
public record ItemStats(String id, boolean vanilla, List<String> categories, boolean consumable, boolean tool, boolean weapon,
                        Armor armor, Double damage, List<EffectDescription> effects, List<String> resourceTypes) {
    public ItemStats {
        categories = List.copyOf(categories);
        effects = List.copyOf(effects);
        resourceTypes = List.copyOf(resourceTypes);
    }

    /**
     * An armor piece.
     *
     * @param slot Head, Chest, Hands or Legs (Hytale's names), or null
     * @param physical its Physical resistance, the sum of its percent modifiers (0 to 1)
     * @param health its Health bonus, the sum of its modifiers
     */
    public record Armor(String slot, double physical, double health) {}
}
