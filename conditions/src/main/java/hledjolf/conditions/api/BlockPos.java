package hledjolf.conditions.api;

/** A block's position: whole numbers. Since 1.2. Its centre is half a block in from each corner. */
public record BlockPos(int x, int y, int z) {
    public Position centre(String world) {
        return new Position(world, x + 0.5, y + 0.5, z + 0.5);
    }
}
