package commanddeck.hytale;

import com.hypixel.hytale.server.core.asset.type.blocktype.config.BlockGathering;
import com.hypixel.hytale.server.core.asset.type.blocktype.config.BlockType;
import com.hypixel.hytale.server.core.asset.type.blocktype.config.StateData;
import com.hypixel.hytale.server.core.asset.type.blocktype.config.bench.Bench;
import com.hypixel.hytale.server.core.asset.type.blocktype.config.bench.BenchTierLevel;
import com.hypixel.hytale.server.core.asset.type.blocktype.config.bench.ProcessingBench;
import com.hypixel.hytale.server.core.asset.type.item.config.CraftingRecipe;
import com.hypixel.hytale.server.core.asset.type.item.config.Item;
import com.hypixel.hytale.server.core.asset.type.item.config.ItemArmor;
import com.hypixel.hytale.server.core.asset.type.item.config.ItemUtility;
import com.hypixel.hytale.server.core.inventory.MaterialQuantity;
import com.hypixel.hytale.server.core.modules.interaction.interaction.UnarmedInteractions;
import com.hypixel.hytale.server.core.modules.interaction.interaction.config.InteractionConfiguration;
import com.hypixel.hytale.server.core.modules.interaction.interaction.config.Interaction;
import com.hypixel.hytale.server.core.modules.interaction.interaction.config.RootInteraction;
import com.hypixel.hytale.server.core.modules.interaction.interaction.config.client.ApplyForceInteraction;
import com.hypixel.hytale.server.core.modules.interaction.interaction.config.client.BreakBlockInteraction;
import com.hypixel.hytale.server.core.modules.interaction.interaction.config.client.ExplodeInteraction;
import com.hypixel.hytale.server.core.modules.interaction.interaction.config.client.PlaceBlockInteraction;
import com.hypixel.hytale.server.core.modules.interaction.interaction.config.client.WieldingInteraction;
import com.hypixel.hytale.server.core.modules.interaction.interaction.config.none.simple.ApplyEffectInteraction;
import com.hypixel.hytale.server.core.modules.interaction.interaction.config.server.ChangeStatBaseInteraction;
import com.hypixel.hytale.server.core.modules.interaction.interaction.config.server.ClearEntityEffectInteraction;
import com.hypixel.hytale.server.core.modules.interaction.interaction.config.server.DamageEntityInteraction;
import com.hypixel.hytale.server.core.modules.interaction.interaction.config.server.ModifyInventoryInteraction;
import com.hypixel.hytale.server.core.modules.projectile.interaction.ProjectileInteraction;
import hledjolf.power.ItemStats;
import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * What Hytale's own definition of an item shows it's good for ({@code power.md}, "Cosmetic, exactly"): damage, stats, effects, tools
 * and recipes. Cosmetic means the game shows there's nothing, so this says "nothing" only of what it knows:
 * <ul>
 * <li><b>what using it does:</b> every interaction its buttons, its variables and its block lead to. The game's own kinds that only
 * place, choose, wait, show or tell are known to do nothing; those that hurt, push, heal or change a stat are known to do
 * something; any other kind, the game's or a mod's, can't be read;</li>
 * <li><b>what it is:</b> armor with nothing in it but its slot is a costume. A weapon, a tool, a glider, a bag, a portal key, an ability, a
 * longer reach or a crafting bench is something;</li>
 * <li><b>what it's for:</b> a recipe, a bench's upgrade or its fuel takes it, by its id, resource type or tag; its block grows, or gives
 * something else when it's broken.</li>
 * </ul>
 * One of these per reading of the registry: it holds what recipes take, and each interaction's answer.
 */
final class HytaleWorth {
    private static final String INTERACTIONS = "com.hypixel.hytale.server.core.modules.interaction.interaction.config.";
    /** The game means to remove this one, so it's known by its name. */
    private static final String LAUNCH = INTERACTIONS + "server.LaunchProjectileInteraction";
    /** Kinds of interaction that by themselves only place, choose, wait, show or tell. What they lead to is followed. */
    private static final Set<String> HARMLESS = new HashSet<>();

    static {
        for (String n : ("SimpleInteraction none.CameraInteraction none.CancelChainInteraction none.ChainFlagInteraction none.ChangeActiveSlotInteraction none.ConditionInteraction"
            + " none.DurabilityConditionInteraction none.EffectConditionInteraction none.GroundedConditionInteraction none.ParallelInteraction none.PlaceModeSelectInteraction"
            + " none.RepeatInteraction none.ReplaceInteraction none.RunRootInteraction none.SelectInteraction none.SerialInteraction none.StatsConditionInteraction"
            + " none.StatsConditionWithModifierInteraction none.simple.SendMessageInteraction client.BlockConditionInteraction client.BreakBlockInteraction client.ChainingInteraction"
            + " client.ChangeStateInteraction client.ChargingInteraction client.CooldownConditionInteraction client.DragPlaceBlockInteraction client.ExtrudePlaceBlockInteraction"
            + " client.FirstClickInteraction client.IncrementCooldownInteraction client.MovementConditionInteraction client.PickBlockInteraction client.PlaceBlockInteraction"
            + " client.ResetCooldownInteraction client.SurfaceDrawPlaceBlockInteraction client.TriggerCooldownInteraction client.UseBlockInteraction client.UseEntityInteraction"
            + " server.CheckUniqueItemUsageInteraction server.DoorInteraction server.EquipItemInteraction server.InterruptInteraction server.ModifyInventoryInteraction"
            + " server.PlacementCountConditionInteraction server.RunOnBlockTypesInteraction server.ShowEventTitleInteraction").split(" ")) {
            HARMLESS.add(INTERACTIONS + n);
        }
    }

    /** Fields of an interaction that are its looks, its timing or the asset's own bookkeeping, never another interaction. */
    private static final Set<String> NO_LINKS = Set.of("id", "data", "effects", "camera", "rules", "settings", "cachedPacket");

    /** What's known of one or several things: something, nothing (both false), or that it can't be read. */
    private static final class Found {
        boolean damage;
        boolean effects;
        boolean tool;
        boolean recipe;
        boolean unread;

        void add(Found o) {
            damage |= o.damage;
            effects |= o.effects;
            tool |= o.tool;
            recipe |= o.recipe;
            unread |= o.unread;
        }
    }

    private final Set<String> takenItems = new HashSet<>();
    private final Set<String> takenTypes = new HashSet<>();
    private final Set<Integer> takenTags = new HashSet<>();
    /**
     * What the game has any hand do, empty or holding any block or thing: the punch is the player's, not the item's. The game puts these
     * on every item that says nothing of its own.
     */
    private final Set<String> hands = new HashSet<>();
    private final Map<String, Found> roots = new HashMap<>();
    private final Map<Class<?>, List<Field>> fields = new HashMap<>();

    HytaleWorth() {
        for (UnarmedInteractions u : UnarmedInteractions.getAssetMap().getAssetMap().values()) {
            // Only the game's own: a mod's would be a way round all this.
            if (u == null || u.getInteractions() == null || !HytaleItemStats.VANILLA_PACK.equals(UnarmedInteractions.getAssetMap().getAssetPack(u.getId()))) continue;
            hands.addAll(u.getInteractions().values());
        }
        for (CraftingRecipe r : CraftingRecipe.getAssetMap().getAssetMap().values()) if (r != null) taken(r.getInput());
        for (BlockType b : BlockType.getAssetMap().getAssetMap().values()) {
            Bench bench = b == null ? null : b.getBench();
            if (bench == null) continue;
            if (read(bench, Bench.class, "tierLevels") instanceof BenchTierLevel[] tiers) {
                for (BenchTierLevel t : tiers) if (t != null && t.getUpgradeRequirement() != null) taken(t.getUpgradeRequirement().getInput());
            }
            if (bench instanceof ProcessingBench p && p.getFuel() != null) {
                for (ProcessingBench.ProcessingSlot s : p.getFuel()) if (s != null && s.getResourceTypeId() != null) takenTypes.add(s.getResourceTypeId());
            }
        }
    }

    private void taken(MaterialQuantity[] all) {
        if (all == null) return;
        for (MaterialQuantity m : all) {
            if (m == null) continue;
            if (m.getItemId() != null) takenItems.add(m.getItemId());
            if (m.getResourceTypeId() != null) takenTypes.add(m.getResourceTypeId());
            if (read(m, MaterialQuantity.class, "tag") != null) takenTags.add(m.getTagIndex());
        }
    }

    /** @param damage whether the rating's own walk found damage; {@code effects}: effects */
    ItemStats.Worth of(Item it, boolean damage, boolean effects) {
        Found f = new Found();
        f.damage = damage;
        f.effects = effects;
        used(it.getInteractions(), f);
        used(it.getCarryInteractions(), f);
        used(it.getInteractionVars(), f);
        f.tool |= it.getTool() != null || it.getBlockSelectorToolData() != null || it.getBuilderTool() != null || it.getGlider() != null || it.getAbility() != null
            || it.getItemStackContainerConfig() != null && it.getItemStackContainerConfig().getCapacity() > 0 || it.getPortalKey() != null
            || it.getInteractionConfig() != InteractionConfiguration.DEFAULT && it.getInteractionConfig() != null; // a longer reach
        f.recipe |= takenItems.contains(it.getId());
        if (it.getResourceTypes() != null) for (var r : it.getResourceTypes()) f.recipe |= r != null && takenTypes.contains(r.id);
        if (it.getData() != null && !takenTags.isEmpty()) for (int tag : it.getData().getExpandedTagIndexes()) f.recipe |= takenTags.contains(tag);
        BlockType block = it.getBlockId() == null ? null : BlockType.getAssetMap().getAsset(it.getBlockId());
        if (block != null) {
            block(block, it.getId(), f);
            StateData states = block.getState();
            if (states != null) {
                for (String s : states.getStateNames()) {
                    BlockType b = block.getBlockForState(s);
                    if (b != null && b != block) block(b, it.getId(), f);
                }
            }
        }
        Boolean use = f.unread ? null : Boolean.FALSE;
        return new ItemStats.Worth(f.damage ? Boolean.TRUE : use, it.getWeapon() != null || worn(it.getArmor()) || carried(it.getUtility()),
            f.effects ? Boolean.TRUE : use, f.tool, f.recipe);
    }

    /** Whether armor has anything in it but its slot and which of the wearer's own looks it hides. */
    private static boolean worn(ItemArmor a) {
        if (a == null) return false;
        for (Field f : ItemArmor.class.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers()) || f.getName().equals("armorSlot") || f.getName().equals("cosmeticsToHide")) continue;
            if (something(read(a, ItemArmor.class, f.getName()))) return true;
        }
        return false;
    }

    private static boolean carried(ItemUtility u) {
        return u != null && (something(read(u, ItemUtility.class, "rawStatModifiers")) || something(u.getStatModifiers()));
    }

    private static boolean something(Object v) {
        if (v == null) return false;
        if (v instanceof Map<?, ?> m) return !m.isEmpty();
        if (v instanceof Collection<?> c) return !c.isEmpty();
        if (v.getClass().isArray()) return Array.getLength(v) > 0;
        if (v instanceof Number n) return n.doubleValue() != 0;
        return !Boolean.FALSE.equals(v);
    }

    private void block(BlockType b, String item, Found f) {
        f.damage |= b.getDamageToEntities() != 0 || b.getExplosionConfig() != null;
        f.tool |= b.getBench() != null;
        f.recipe |= b.getFarming() != null;
        // What's in a block's own data or its tick is code: a spawner, a chest, a machine.
        f.unread |= b.getBlockEntity() != null || b.getTickProcedure() != null || b.getRandomTickProcedure() != null;
        BlockGathering g = b.getGathering();
        if (g != null) {
            if (g.getBreaking() != null) f.recipe |= other(g.getBreaking().getDropListId(), g.getBreaking().getItemId(), item);
            if (g.getHarvest() != null) f.recipe |= other(g.getHarvest().getDropListId(), g.getHarvest().getItemId(), item);
            if (g.getSoft() != null) f.recipe |= other(g.getSoft().getDropListId(), g.getSoft().getItemId(), item);
            if (g.getPhysics() != null) f.recipe |= other(g.getPhysics().getDropListId(), g.getPhysics().getItemId(), item);
            if (g.getToolData() != null) for (var t : g.getToolData().values()) if (t != null) f.recipe |= other(t.getDropListId(), t.getItemId(), item);
        }
        used(b.getInteractions(), f);
    }

    private void used(Map<?, String> roots, Found f) {
        if (roots != null) for (String r : roots.values()) if (!hands.contains(r)) f.add(root(r));
    }

    /** Whether a block gives anything but itself. */
    private static boolean other(String list, String id, String item) {
        return list != null && !list.isEmpty() || id != null && !id.isEmpty() && !id.equals(item);
    }

    // ---- what using it does -----------------------------------------------------------------------------------------

    private Found root(String rootId) {
        Found known = roots.get(rootId);
        if (known != null) return known;
        Found f = new Found();
        Set<String> seen = new HashSet<>();
        Deque<String> next = new ArrayDeque<>();
        follow(rootId, next);
        if (next.isEmpty()) f.unread = true; // named, and not there
        while (!next.isEmpty()) {
            String id = next.poll();
            if (!seen.add(id)) continue;
            Interaction i = Interaction.getAssetMap().getAsset(id);
            if (i == null) {
                f.unread = true; // one the game couldn't load: what it would have done isn't known
                continue;
            }
            kind(i, f);
            for (Field field : links(i.getClass())) {
                try {
                    collect(field.get(i), next, 0);
                } catch (IllegalAccessException e) {
                    f.unread = true;
                }
            }
        }
        roots.put(rootId, f);
        return f;
    }

    /** What one interaction does by itself. */
    private static void kind(Interaction i, Found f) {
        if (i instanceof DamageEntityInteraction || i instanceof ExplodeInteraction || i instanceof ProjectileInteraction || i.getClass().getName().equals(LAUNCH)) {
            f.damage = true;
        } else if (i instanceof ApplyEffectInteraction || i instanceof ChangeStatBaseInteraction || i instanceof ClearEntityEffectInteraction
            || i instanceof ApplyForceInteraction || i instanceof WieldingInteraction) {
            f.effects = true;
        } else if (!HARMLESS.contains(i.getClass().getName())) {
            f.unread = true;
        } else if (i instanceof BreakBlockInteraction) {
            f.tool |= read(i, BreakBlockInteraction.class, "toolId") != null;
        } else if (i instanceof PlaceBlockInteraction) {
            f.recipe |= read(i, PlaceBlockInteraction.class, "blockTypeKey") != null; // a block that isn't its own
        } else if (i instanceof ModifyInventoryInteraction) {
            f.recipe |= read(i, ModifyInventoryInteraction.class, "itemToAdd") != null || read(i, ModifyInventoryInteraction.class, "brokenItem") != null;
        }
        // Running faster while it's used.
        if (read(i, Interaction.class, "horizontalSpeedMultiplier") instanceof Number n && n.doubleValue() > 1) f.effects = true;
    }

    private static void follow(String id, Deque<String> next) {
        if (id == null) return;
        if (Interaction.getAssetMap().getAsset(id) != null) next.add(id);
        RootInteraction r = RootInteraction.getAssetMap().getAsset(id);
        if (r != null && r.getInteractionIds() != null) next.addAll(List.of(r.getInteractionIds()));
    }

    /** Every interaction a field's value names, in lists and in the game's own small objects (who a swing hits, which block is meant). */
    private void collect(Object v, Deque<String> next, int depth) throws IllegalAccessException {
        if (v == null || depth > 6) return;
        if (v instanceof String s) {
            follow(s, next);
        } else if (v instanceof Object[] a) {
            for (Object x : a) collect(x, next, depth + 1);
        } else if (v instanceof Map<?, ?> m) {
            for (Object x : m.values()) collect(x, next, depth + 1);
        } else if (v instanceof Collection<?> c) {
            for (Object x : c) collect(x, next, depth + 1);
        } else if (!(v instanceof Enum<?>) && v.getClass().getName().startsWith(INTERACTIONS)) {
            for (Field f : links(v.getClass())) collect(f.get(v), next, depth + 1);
        }
    }

    private List<Field> links(Class<?> type) {
        return fields.computeIfAbsent(type, t -> {
            List<Field> out = new ArrayList<>();
            for (Class<?> c = t; c != null && c != Object.class; c = c.getSuperclass()) {
                for (Field f : c.getDeclaredFields()) {
                    if (Modifier.isStatic(f.getModifiers()) || f.getType().isPrimitive() || NO_LINKS.contains(f.getName())) continue;
                    f.setAccessible(true);
                    out.add(f);
                }
            }
            return out;
        });
    }

    /** A field of the game's. One that isn't there any more throws: then nothing is known of the item, and it isn't cosmetic. */
    private static Object read(Object o, Class<?> c, String field) {
        try {
            Field f = c.getDeclaredField(field);
            f.setAccessible(true);
            return f.get(o);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Hytale's " + c.getSimpleName() + " has no " + field + " any more", e);
        }
    }
}
