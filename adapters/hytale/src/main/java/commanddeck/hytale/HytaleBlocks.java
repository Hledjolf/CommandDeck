package commanddeck.hytale;

import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.server.core.asset.type.blocktype.config.BlockType;
import com.hypixel.hytale.server.core.asset.type.blocktype.config.RotationTuple;
import com.hypixel.hytale.server.core.asset.type.item.config.Item;
import com.hypixel.hytale.server.core.universe.Universe;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hypixel.hytale.server.core.universe.world.chunk.section.BlockSection;
import com.hypixel.hytale.server.core.universe.world.storage.ChunkStore;
import hledjolf.conditions.GameFacts;
import hledjolf.conditions.api.RegistryEntry;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Blocks on Hytale (measured 2026-11-27, Hytale 0.7.7; profile "Blocks and events"). A block's type is its section's
 * numeric id; each state is a type of its own ({@code *<Base>_State_Definitions_<State>}), so a selector's id is the
 * base type ({@link BlockType#getDefaultStateKey()}) and its state the type's interaction state ({@code default} for
 * the base). Rotation is the section's {@link RotationTuple}: yaw, pitch and roll, quarter turns. Yaw 90 turns +x
 * toward -z. Sections are 32 blocks a side, and {@link BlockSection#values()} is an exact palette. Looking a section
 * up never loads it. Everything here runs on the world's thread.
 */
final class HytaleBlocks {
    static final int SIDE = 32;
    static final int MIN_Y = 0;
    static final int MAX_Y = 319;

    private HytaleBlocks() {}

    /** Base id and state by the type's numeric index, filled as types are met (assets don't change while running). */
    private static final Map<Integer, String[]> NAMES = new ConcurrentHashMap<>();

    /** The type's base id ({@code hytale:<base>}) and state ({@code hytale:<state>}, {@code hytale:default} for the base). */
    static String[] names(int index) {
        return NAMES.computeIfAbsent(index, i -> {
            BlockType t = BlockType.getAssetMap().getAsset(i);
            if (t == null) return new String[] {"hytale:Unknown_" + i, null};
            String base = t.getDefaultStateKey();
            String state = t.getCurrentInteractionState();
            return new String[] {"hytale:" + (base == null ? t.getId() : base), "hytale:" + (state == null ? "default" : state)};
        });
    }

    static World world(String name) {
        Universe u = Universe.get();
        return u == null || name == null ? null : u.getWorld(name);
    }

    /** A loaded section, or null: never loads one. On the world's thread only. */
    private static BlockSection section(World w, int x, int y, int z) {
        if (w == null || !w.isInThread() || y < MIN_Y || y > MAX_Y) return null;
        ChunkStore cs = w.getChunkStore();
        Ref<ChunkStore> ref = cs.getChunkSectionReferenceAtBlock(x, y, z);
        if (ref == null || !ref.isValid()) return null;
        return cs.getStore().getComponent(ref, BlockSection.getComponentType());
    }

    static GameFacts.Block blockAt(String worldName, int x, int y, int z) {
        try {
            BlockSection s = section(world(worldName), x, y, z);
            if (s == null) return null;
            String[] n = names(s.get(x, y, z));
            RotationTuple r = s.getRotation(x, y, z);
            int yaw = r == null ? 0 : r.yaw().getDegrees(), pitch = r == null ? 0 : r.pitch().getDegrees(), roll = r == null ? 0 : r.roll().getDegrees();
            return new GameFacts.Block(n[0], n[1], yaw, pitch, roll, s.getFiller(x, y, z) != 0);
        } catch (RuntimeException e) {
            return null;
        }
    }

    static Long counter(String worldName, int sx, int sy, int sz) {
        try {
            BlockSection s = section(world(worldName), sx * SIDE, sy * SIDE, sz * SIDE);
            return s == null ? null : (long) s.getGlobalChangeCounter();
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** The section's palette, as base ids. */
    static Set<String> types(String worldName, int sx, int sy, int sz) {
        try {
            BlockSection s = section(world(worldName), sx * SIDE, sy * SIDE, sz * SIDE);
            if (s == null) return null;
            Set<String> out = new LinkedHashSet<>();
            for (int id : s.values()) out.add(names(id)[0]);
            return out;
        } catch (RuntimeException e) {
            return null;
        }
    }

    /**
     * The {@code block_tag} entries for Hytale's own groups: each base type in {@code hytale:<group>} (its
     * {@code BlockType} group: Stone, Wood, Roof, ...) and in {@code hytale:<item category>} (Furniture.Shelves,
     * Furniture.Doors, ...). States aren't listed: a selector matches the base.
     */
    static List<RegistryEntry> tags() {
        Map<String, Set<String>> byId = new TreeMap<>();
        var map = BlockType.getAssetMap().getAssetMap();
        for (BlockType t : map.values()) {
            if (t == null || t.getDefaultStateKey() != null) continue;
            Set<String> in = new LinkedHashSet<>();
            String g = t.getGroup();
            if (g != null && !g.isBlank()) in.add("hytale:" + g);
            Item item = t.getItem();
            String[] cats = item == null ? null : item.getCategories();
            if (cats != null) for (String c : cats) if (c != null && !c.isBlank()) in.add("hytale:" + c);
            if (!in.isEmpty()) byId.put("hytale:" + t.getId(), in);
        }
        List<RegistryEntry> out = new ArrayList<>();
        byId.forEach((id, in) -> out.add(new RegistryEntry(id, List.copyOf(in))));
        return out;
    }
}
