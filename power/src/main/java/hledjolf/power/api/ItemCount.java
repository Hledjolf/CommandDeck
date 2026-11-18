package hledjolf.power.api;

/**
 * One line of a bundle: an item and how many of it.
 *
 * @param itemId the game's item id (Hytale: {@code Weapon_Sword_Iron})
 * @param count at least 1
 */
public record ItemCount(String itemId, long count) {
    public ItemCount {
        if (itemId == null) throw new IllegalArgumentException("an item id is required");
        if (count < 1) throw new IllegalArgumentException("a count is at least 1: " + count);
    }
}
