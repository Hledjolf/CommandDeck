package hledjolf.conditions.api;

import java.util.List;

/**
 * Blocks to look at (since 1.2; {@code blocks.md}, "Regions"): a box (inclusive), a sphere around a point, a place's
 * bounds, or a list of positions (for {@code watchBlocks}). Build one with the static methods.
 */
public record Region(Kind kind, String world, BlockPos min, BlockPos max, Position around, double radius, String place,
                     List<BlockPos> positions) {
    public enum Kind { BOX, AROUND, PLACE, POSITIONS }

    public Region {
        positions = positions == null ? List.of() : List.copyOf(positions);
    }

    public static Region box(String world, BlockPos min, BlockPos max) {
        return new Region(Kind.BOX, world, min, max, null, 0, null, null);
    }

    public static Region around(Position centre, double radius) {
        return new Region(Kind.AROUND, centre.world(), null, null, centre, radius, null, null);
    }

    /** A place's bounds, from its place source ({@code place:<namespace>:<id>}). */
    public static Region place(String reference) {
        return new Region(Kind.PLACE, null, null, null, null, 0, reference, null);
    }

    public static Region positions(String world, List<BlockPos> positions) {
        return new Region(Kind.POSITIONS, world, null, null, null, 0, null, positions);
    }
}
