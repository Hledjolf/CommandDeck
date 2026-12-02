package hledjolf.loot.api;

import hledjolf.conditions.api.BlockPos;
import java.util.Set;

/**
 * Where a drop comes from: a block (broken or harvested), a mob (killed), a container block (filled), or a drop list
 * rolled by a mod. Rules choose drops by their source.
 *
 * @param kind which of the four
 * @param id the block's, the NPC role's or the container block's game id; for {@link Kind#LIST}, the list's id
 * @param state the block's state (a game id), or null
 * @param route for a block: {@code breaking}, {@code soft}, {@code harvest}, {@code physics} or {@code tool}; else null
 * @param list the drop list the source rolls, or null when the game drops something that isn't a list (a block's own
 *     item). For {@link Kind#LIST}, the same as {@code id}
 * @param tags for a mob: the {@code entity_tag} entries the game itself knows it belongs to ({@code core:hostile});
 *     empty otherwise. Registry entries count too, without being listed here
 * @param world where it is, or null (block selectors that ask about the place are then UNKNOWN)
 * @param pos the block's position, or null
 */
public record Source(Kind kind, String id, String state, String route, String list, Set<String> tags, String world, BlockPos pos) {
    public enum Kind { BLOCK, MOB, CONTAINER, LIST }

    /** The routes a block's drop comes by. */
    public static final Set<String> ROUTES = Set.of("breaking", "soft", "harvest", "physics", "tool");

    public Source {
        if (kind == null || id == null) throw new IllegalArgumentException("a source needs its kind and id");
        if (route != null && !ROUTES.contains(route)) throw new IllegalArgumentException("not a route: " + route);
        tags = tags == null ? Set.of() : Set.copyOf(tags);
        if (kind == Kind.LIST) list = id;
    }

    public static Source block(String blockId, String route, String list) {
        return new Source(Kind.BLOCK, blockId, null, route, list, null, null, null);
    }

    public static Source mob(String roleId, String list) {
        return new Source(Kind.MOB, roleId, null, null, list, null, null, null);
    }

    public static Source container(String blockId, String list) {
        return new Source(Kind.CONTAINER, blockId, null, null, list, null, null, null);
    }

    public static Source list(String listId) {
        return new Source(Kind.LIST, listId, null, null, listId, null, null, null);
    }

    /** The same source at a place. */
    public Source at(String world, BlockPos pos) {
        return new Source(kind, id, state, route, list, tags, world, pos);
    }

    /** The same source with a block state. */
    public Source withState(String state) {
        return new Source(kind, id, state, route, list, tags, world, pos);
    }

    /** The same source with the entity tags the game knows. */
    public Source withTags(Set<String> tags) {
        return new Source(kind, id, state, route, list, tags, world, pos);
    }
}
