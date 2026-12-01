package hledjolf.conditions.api;

/** A world and a point in it, in the profile's units (blocks). Since 1.2. On a game with two coordinates, z is 0. */
public record Position(String world, double x, double y, double z) {
    /** The block this point is in. */
    public BlockPos block() {
        return new BlockPos((int) Math.floor(x), (int) Math.floor(y), (int) Math.floor(z));
    }
}
