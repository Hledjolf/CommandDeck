package hledjolf.conditions.api;

/**
 * What a place source answers for one of its ids (since 1.2; {@code blocks.md}, "Places"): its world and position,
 * optionally its yaw (0, 90, 180 or 270: the turn of the prefab it belongs to; null for none) and its bounds
 * (inclusive corners, or both null).
 */
public record Place(String world, double x, double y, double z, Integer yaw, BlockPos boundsMin, BlockPos boundsMax) {
    public Place(String world, double x, double y, double z, Integer yaw) {
        this(world, x, y, z, yaw, null, null);
    }
}
