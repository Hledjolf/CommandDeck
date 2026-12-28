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
 * @param worth what the game's definition says it's good for: an item good for nothing is cosmetic
 */
public record ItemStats(String id, boolean vanilla, List<String> categories, boolean consumable, boolean tool, boolean weapon,
                        Armor armor, Double damage, List<EffectDescription> effects, List<String> resourceTypes, Worth worth) {
    public ItemStats {
        categories = List.copyOf(categories);
        effects = List.copyOf(effects);
        resourceTypes = List.copyOf(resourceTypes);
        worth = worth == null ? Worth.UNREAD : worth;
    }

    /** An item nobody asked what it's good for: never cosmetic. */
    public ItemStats(String id, boolean vanilla, List<String> categories, boolean consumable, boolean tool, boolean weapon,
                     Armor armor, Double damage, List<EffectDescription> effects, List<String> resourceTypes) {
        this(id, vanilla, categories, consumable, tool, weapon, armor, damage, effects, resourceTypes, Worth.UNREAD);
    }

    /**
     * What the game's definition of an item shows it's good for ({@code power.md}, "Cosmetic, exactly"; 1.1): each true,
     * false, or null when the adapter can't read it from the game.
     *
     * @param damage it deals damage
     * @param stats it has armor or stat modifiers
     * @param effects it applies effects, or changes a stat
     * @param tool it's a tool, or helps gathering, moving or carrying
     * @param recipe a recipe takes it, or something else is made from it
     */
    public record Worth(Boolean damage, Boolean stats, Boolean effects, Boolean tool, Boolean recipe) {
        /** Nothing was read. */
        public static final Worth UNREAD = new Worth(null, null, null, null, null);

        /** True only when the game shows it's good for none of them. Unknown is never none. */
        public boolean none() {
            return Boolean.FALSE.equals(damage) && Boolean.FALSE.equals(stats) && Boolean.FALSE.equals(effects) && Boolean.FALSE.equals(tool)
                    && Boolean.FALSE.equals(recipe);
        }

        /** What couldn't be read, in words, when everything that could be read shows nothing; else null. */
        public String unread() {
            java.util.List<String> out = new java.util.ArrayList<>();
            Boolean[] v = {damage, stats, effects, tool, recipe};
            String[] name = {"its damage", "its stats", "what it does when used", "whether it's a tool", "what's made from it"};
            for (int i = 0; i < v.length; i++) {
                if (Boolean.TRUE.equals(v[i])) return null;
                if (v[i] == null) out.add(name[i]);
            }
            return out.isEmpty() || out.size() == v.length ? null : String.join(" and ", out);
        }
    }

    /**
     * An armor piece.
     *
     * @param slot Head, Chest, Hands or Legs (Hytale's names), or null
     * @param physical its Physical resistance, the sum of its percent modifiers (0 to 1)
     * @param health its Health bonus, the sum of its modifiers
     * @param uncounted (since 1.4.6) the other stats it changes, which the method doesn't count: stamina, speed, mana,
     *     another kind of resistance
     * @param projectile (since 1.4.6) its Projectile resistance, the sum of its percent modifiers (0 to 1). It isn't
     *     graded: up to what iron's piece in the same slot has, it isn't counted as uncounted either, because iron, the
     *     scale's anchor, carries it too; more than iron's is
     */
    public record Armor(String slot, double physical, double health, List<String> uncounted, double projectile) {
        public Armor {
            uncounted = List.copyOf(uncounted);
        }

        public Armor(String slot, double physical, double health, List<String> uncounted) {
            this(slot, physical, health, uncounted, 0);
        }

        public Armor(String slot, double physical, double health) {
            this(slot, physical, health, List.of());
        }
    }
}
