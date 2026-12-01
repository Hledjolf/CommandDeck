package hledjolf.conditions.api;

import java.util.List;

/**
 * What {@code find} gives through its job's handle (since 1.2): the matching positions, nearest first when the
 * region has a centre, and how many sections were skipped because they weren't loaded (the list may be short).
 */
public record Found(String world, List<BlockPos> positions, int skippedSections) {
    public Found {
        positions = List.copyOf(positions);
    }
}
