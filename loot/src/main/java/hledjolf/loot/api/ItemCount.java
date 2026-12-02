package hledjolf.loot.api;

/**
 * One stack of a drop: a game item id ({@code hytale:Ingredient_Bone_Fragment}) and how many.
 *
 * @param item the full game id, with its namespace
 * @param count at least 1
 */
public record ItemCount(String item, long count) {
    public ItemCount {
        if (item == null) throw new IllegalArgumentException("an item id is required");
        if (count < 1) throw new IllegalArgumentException("a count is at least 1: " + count);
    }
}
