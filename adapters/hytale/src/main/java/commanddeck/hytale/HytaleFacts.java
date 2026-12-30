package commanddeck.hytale;

import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.component.spatial.SpatialStructure;
import com.hypixel.hytale.server.core.NameMatching;
import com.hypixel.hytale.server.core.asset.type.attitude.Attitude;
import com.hypixel.hytale.server.core.asset.type.environment.config.Environment;
import com.hypixel.hytale.server.core.asset.type.fluid.Fluid;
import com.hypixel.hytale.server.core.asset.type.weather.config.Weather;
import com.hypixel.hytale.server.core.entity.UUIDComponent;
import com.hypixel.hytale.server.core.entity.damage.DamageDataComponent;
import com.hypixel.hytale.server.core.entity.entities.Player;
import com.hypixel.hytale.server.core.entity.movement.MovementStatesComponent;
import com.hypixel.hytale.server.core.modules.entity.damage.DeathComponent;
import com.hypixel.hytale.server.core.modules.time.TimeResource;
import com.hypixel.hytale.server.core.permissions.PermissionsModule;
import com.hypixel.hytale.server.core.universe.world.chunk.section.BlockSection;
import com.hypixel.hytale.server.core.universe.world.chunk.section.ChunkLightData;
import com.hypixel.hytale.server.core.universe.world.chunk.section.EnvironmentSection;
import com.hypixel.hytale.server.core.universe.world.storage.ChunkStore;
import com.hypixel.hytale.server.spawning.util.LightRangePredicate;
import com.hypixel.hytale.protocol.MovementStates;
import com.hypixel.hytale.server.core.inventory.InventoryComponent;
import com.hypixel.hytale.server.core.inventory.ItemStack;
import com.hypixel.hytale.server.core.inventory.container.ItemContainer;
import com.hypixel.hytale.server.core.modules.collision.WorldUtil;
import com.hypixel.hytale.server.core.modules.entity.EntityModule;
import com.hypixel.hytale.server.core.modules.entity.component.Invulnerable;
import com.hypixel.hytale.server.core.modules.entity.component.TransformComponent;
import com.hypixel.hytale.server.core.modules.entitystats.EntityStatMap;
import com.hypixel.hytale.server.core.modules.entitystats.EntityStatValue;
import com.hypixel.hytale.server.core.modules.entitystats.asset.EntityStatType;
import com.hypixel.hytale.server.core.modules.time.WorldTimeResource;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.Universe;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import com.hypixel.hytale.server.npc.components.NPCComponent;
import com.hypixel.hytale.server.npc.role.support.WorldSupport;
import com.hypixel.hytale.builtin.weather.components.WeatherTracker;
import hledjolf.conditions.GameFacts;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

/**
 * What Hytale tells the condition library. Subjects are players, by UUID or name, and (since conditions 1.1) any
 * entity, by UUID. Every fact is read on the subject's world thread; asked from any other thread, it gives null
 * (UNKNOWN). {@link HytaleConditions} moves a whole check onto that thread first.
 */
final class HytaleFacts implements GameFacts {
    /** The day's light part: sunrise at 0.2 of the day (04:48), sunset at 0.8 (19:12), as {@code WorldTimeResource} has it. */
    static final double SUNRISE = 0.2;
    static final double SUNSET = 0.8;

    private static final Set<String> ANSWERS = Set.of("item_count", "stat", "health", "time_of_day", "distance", "in_area",
        "player_online", "is_night", "weather", "zone", "in_fluid", "near_fluid", "near_entity", "wielding", "wearing",
        "game_mode", "movement", "out_of_combat", "alive", "is_player", "players_online", "has_permission", "light_level",
        "near", "block");

    /** The movement states Hytale reports: the shared ones, then its own, from {@link MovementStates}'s flags. */
    static final Set<String> MOVEMENT = Set.of("sprinting", "gliding", "swimming", "crouching", "in_air", "on_ground",
        "hytale:Idle", "hytale:Walking", "hytale:Running", "hytale:Jumping", "hytale:Flying", "hytale:Falling",
        "hytale:Climbing", "hytale:Mantling", "hytale:Sliding", "hytale:Rolling", "hytale:Mounting", "hytale:Sitting",
        "hytale:Sleeping", "hytale:InFluid");

    @Override public String game() { return "hytale"; }
    @Override public int dimensions() { return 3; }
    @Override public Set<String> answers() { return ANSWERS; }
    @Override public String healthStat() { return "Health"; }

    /** An online player, by UUID or by name. */
    static PlayerRef player(String nameOrId) {
        Universe u = Universe.get();
        if (u == null || nameOrId == null) return null;
        try {
            return u.getPlayer(UUID.fromString(nameOrId));
        } catch (IllegalArgumentException notUuid) {
            return u.getPlayerByUsername(nameOrId, NameMatching.EXACT_IGNORE_CASE);
        }
    }

    static World worldOf(PlayerRef p) {
        Universe u = Universe.get();
        UUID w = p == null ? null : p.getWorldUuid();
        return u == null || w == null ? null : u.getWorld(w);
    }

    @Override
    public String subject(String nameOrId) {
        PlayerRef p = player(nameOrId);
        if (p != null) return p.getUuid().toString();
        Located e = locate(nameOrId);
        return e == null ? null : nameOrId.toLowerCase(java.util.Locale.ROOT);
    }

    /** Where a subject is: its world and entity, and its player when it is one. */
    record Located(World world, Ref<EntityStore> ref, PlayerRef player) {}

    /**
     * A player by UUID or name, or any entity by UUID, in whichever world holds it. The entity lookup reads each
     * world's UUID table, which is safe enough off its thread for finding the world; the facts are read on it.
     */
    static Located locate(String subject) {
        PlayerRef p = player(subject);
        if (p != null) {
            World w = worldOf(p);
            Ref<EntityStore> ref = p.getReference();
            return w == null || ref == null ? null : new Located(w, ref, p);
        }
        UUID id;
        try {
            id = UUID.fromString(subject);
        } catch (IllegalArgumentException | NullPointerException notUuid) {
            return null;
        }
        Universe u = Universe.get();
        if (u == null) return null;
        for (World w : u.getWorlds().values()) {
            Ref<EntityStore> ref = w.getEntityStore().getRefFromUUID(id);
            if (ref != null) return new Located(w, ref, null);
        }
        return null;
    }

    @Override
    public Boolean online(String nameOrId) {
        return Universe.get() == null ? null : player(nameOrId) != null;
    }

    /** Reads from a subject's entity on its world thread; null when it can't. */
    static <T> T read(String subject, Function<Here, T> f) {
        Located at = locate(subject);
        if (at == null || !at.world().isInThread()) return null;
        Ref<EntityStore> ref = at.ref();
        if (!ref.isValid()) return null;
        try {
            return f.apply(new Here(at.player(), at.world(), ref, ref.getStore()));
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** A subject on its world thread; {@code player} is null for an entity that isn't one. */
    record Here(PlayerRef player, World world, Ref<EntityStore> ref, Store<EntityStore> store) {
        org.joml.Vector3d position() {
            TransformComponent t = store.getComponent(ref, TransformComponent.getComponentType());
            return t == null ? null : t.getPosition();
        }
    }

    // ---- since conditions 1.1 -----------------------------------------------------------------------------------

    @Override
    public Boolean isPlayer(String subject) {
        return read(subject, h -> h.store().getComponent(h.ref(), Player.getComponentType()) != null);
    }

    @Override
    public String gameMode(String subject) {
        return read(subject, h -> {
            Player p = h.store().getComponent(h.ref(), Player.getComponentType());
            return p == null || p.getGameMode() == null ? null : p.getGameMode().name();
        });
    }

    @Override
    public Set<String> movementStates() {
        return MOVEMENT;
    }

    @Override
    public Set<String> movement(String subject) {
        return read(subject, h -> {
            MovementStatesComponent c = h.store().getComponent(h.ref(), MovementStatesComponent.getComponentType());
            MovementStates m = c == null ? null : c.getMovementStates();
            if (m == null) return null;
            Set<String> out = new LinkedHashSet<>();
            if (m.sprinting) out.add("sprinting");
            if (m.gliding) out.add("gliding");
            if (m.swimming) out.add("swimming");
            if (m.crouching || m.forcedCrouching) out.add("crouching");
            out.add(m.onGround ? "on_ground" : "in_air");
            if (m.idle) out.add("hytale:Idle");
            if (m.walking) out.add("hytale:Walking");
            if (m.running) out.add("hytale:Running");
            if (m.jumping) out.add("hytale:Jumping");
            if (m.flying) out.add("hytale:Flying");
            if (m.falling) out.add("hytale:Falling");
            if (m.climbing) out.add("hytale:Climbing");
            if (m.mantling) out.add("hytale:Mantling");
            if (m.sliding) out.add("hytale:Sliding");
            if (m.rolling) out.add("hytale:Rolling");
            if (m.mounting) out.add("hytale:Mounting");
            if (m.sitting) out.add("hytale:Sitting");
            if (m.sleeping) out.add("hytale:Sleeping");
            if (m.inFluid) out.add("hytale:InFluid");
            return out;
        });
    }

    /** As {@code OutOfCombatCondition}: the time since {@code DamageDataComponent}'s last combat action, by the world's clock. */
    @Override
    public Double secondsSinceCombat(String subject) {
        return read(subject, h -> {
            TimeResource t = h.store().getResource(TimeResource.getResourceType());
            if (t == null) return null;
            // An entity that has never fought has no damage record yet (measured on a fresh NPC).
            DamageDataComponent d = h.store().getComponent(h.ref(), DamageDataComponent.getComponentType());
            java.time.Instant last = d == null ? null : d.getLastCombatAction();
            // Never in combat is Instant.MIN (measured), too far back for a Duration.
            if (last == null || last.equals(java.time.Instant.MIN)) return Double.POSITIVE_INFINITY;
            java.time.Instant now = t.getNow();
            return (double) (now.getEpochSecond() - last.getEpochSecond()) + (now.getNano() - last.getNano()) / 1e9;
        });
    }

    @Override
    public Double combatDelaySeconds(String subject) {
        return read(subject, h -> h.world().getGameplayConfig().getCombatConfig().getOutOfCombatDelay().toMillis() / 1000.0);
    }

    /** As {@code AliveCondition}: alive unless the entity carries a {@code DeathComponent}. */
    @Override
    public Boolean alive(String subject) {
        return read(subject, h -> !h.store().getArchetype(h.ref()).contains(DeathComponent.getComponentType()));
    }

    // ---- since conditions 1.4: allies, enemies and noncombatants --------------------------------------------------

    /** The game's own mark: an entity with an {@code Invulnerable} component takes no damage. */
    @Override
    public Boolean invulnerable(String subject) {
        return read(subject, h -> h.store().getComponent(h.ref(), Invulnerable.getComponentType()) != null);
    }

    /**
     * The NPC's attitude toward the other, as its role's {@code WorldSupport} gives it to the game's own attitude
     * filters (attitude groups, reputation and overrides). A role that keeps no attitude cache can't be asked that way,
     * so its default attitude toward players or NPCs answers instead. Null for anything that isn't an NPC, or an
     * entity in another world.
     */
    @Override
    public Boolean hostileToward(String npc, String other) {
        Located o = locate(other);
        return read(npc, h -> {
            if (o == null || o.world() != h.world() || !o.ref().isValid()) return null;
            WorldSupport ws = h.store().getComponent(h.ref(), WorldSupport.getComponentType());
            if (ws == null || h.store().getComponent(h.ref(), NPCComponent.getComponentType()) == null) return null;
            Attitude a;
            try {
                a = ws.getAttitude(h.ref(), o.ref(), h.store());
            } catch (NullPointerException noCache) {
                a = h.store().getComponent(o.ref(), Player.getComponentType()) != null ? ws.getDefaultPlayerAttitude() : ws.getDefaultNPCAttitude();
            }
            return a == null ? null : a == Attitude.HOSTILE;
        });
    }

    @Override
    public Boolean pvp(String world) {
        Universe u = Universe.get();
        World w = u == null || world == null ? null : u.getWorld(world);
        return w == null || w.getWorldConfig() == null ? null : w.getWorldConfig().isPvpEnabled();
    }

    @Override
    public Long playersOnline(String world) {
        Universe u = Universe.get();
        if (u == null) return null;
        if (world == null) return (long) u.getPlayers().size();
        World w = u.getWorld(world);
        return w == null ? null : (long) w.getPlayerRefs().size();
    }

    @Override
    public Boolean hasPermission(String subject, String permission) {
        return read(subject, h -> {
            if (h.player() == null) return null;
            PermissionsModule perms = PermissionsModule.get();
            return perms == null ? null : perms.hasPermission(h.player().getUuid(), permission);
        });
    }

    /**
     * The light at the subject's feet, as the NPC light sensor reads it (0 to 15, shown as percent): {@code block}
     * from torches and the like, {@code sky} the daylight reaching the spot (sky light times the sun's strength), and
     * {@code any} the brighter, the game's own combination.
     */
    @Override
    public Double light(String subject, String kind) {
        return read(subject, h -> {
            org.joml.Vector3d p = h.position();
            if (p == null) return null;
            int x = (int) Math.floor(p.x), y = (int) Math.floor(p.y), z = (int) Math.floor(p.z);
            ChunkStore cs = h.world().getChunkStore();
            Ref<ChunkStore> section = cs.getChunkSectionReferenceAtBlock(x, y, z);
            if (section == null || !section.isValid()) return null;
            BlockSection b = cs.getStore().getComponent(section, BlockSection.getComponentType());
            ChunkLightData light = b == null ? null : b.getGlobalLight();
            WorldTimeResource t = h.store().getResource(WorldTimeResource.getResourceType());
            if (light == null || t == null) return null;
            double sun = t.getSunlightFactor();
            byte level = switch (kind) {
                case "block" -> light.getBlockLightIntensity(x, y, z);
                case "sky" -> (byte) (light.getSkyLight(x, y, z) * sun);
                default -> LightRangePredicate.calculateLightValue(b, x, y, z, sun);
            };
            return level * 100.0 / 15.0;
        });
    }

    @Override
    public Map<String, Long> inventory(String subject) {
        return read(subject, h -> {
            // Everything the player carries: hotbar, storage, backpack, armor, utility, tools and the rest.
            ItemContainer c = InventoryComponent.getCombined(h.store(), h.ref(), InventoryComponent.EVERYTHING);
            if (c == null) return null;
            Map<String, Long> out = new HashMap<>();
            for (short i = 0; i < c.getCapacity(); i++) {
                ItemStack s = c.getItemStack(i);
                if (!ItemStack.isEmpty(s)) out.merge(s.getItemId(), (long) s.getQuantity(), Long::sum);
            }
            return out;
        });
    }

    @Override
    public Double stat(String subject, String stat, boolean percent) {
        return read(subject, h -> {
            int index = EntityStatType.getAssetMap().getIndex(stat);
            EntityStatMap m = h.store().getComponent(h.ref(), EntityStatMap.getComponentType());
            // An unknown id gives a negative index, which the map doesn't check.
            EntityStatValue v = m == null || index < 0 ? null : m.get(index);
            if (v == null) return null;
            return percent ? (double) v.asPercentage() * 100.0 : (double) v.get();
        });
    }

    private static Double dayProgress(String subject) {
        return read(subject, h -> {
            WorldTimeResource t = h.store().getResource(WorldTimeResource.getResourceType());
            return t == null ? null : (double) t.getDayProgress();
        });
    }

    @Override
    public Double hour(String subject) {
        Double d = dayProgress(subject);
        return d == null ? null : Math.round(d * 24_000.0) / 1000.0;
    }

    @Override
    public Boolean night(String subject) {
        Double d = dayProgress(subject);
        return d == null ? null : d < SUNRISE || d >= SUNSET;
    }

    @Override
    public double[] position(String subject) {
        return read(subject, h -> {
            org.joml.Vector3d p = h.position();
            return p == null ? null : new double[] {p.x, p.y, p.z};
        });
    }

    @Override
    public String world(String subject) {
        return read(subject, h -> h.world().getName());
    }

    @Override
    public String weather(String subject) {
        return read(subject, h -> {
            WeatherTracker wt = h.store().getComponent(h.ref(), WeatherTracker.getComponentType());
            Weather w = wt == null ? null : Weather.getAssetMap().getAsset(wt.getWeatherIndex());
            return w == null ? null : w.getId();
        });
    }

    /**
     * A player's environment from its weather tracker; any other entity's (conditions 1.1) from the chunk at its feet,
     * as {@code EnvironmentCondition} reads it.
     */
    @Override
    public String zone(String subject) {
        return read(subject, h -> {
            WeatherTracker wt = h.store().getComponent(h.ref(), WeatherTracker.getComponentType());
            int index;
            if (wt != null) {
                index = wt.getEnvironmentId();
            } else {
                org.joml.Vector3d p = h.position();
                if (p == null) return null;
                int x = (int) Math.floor(p.x), y = (int) Math.floor(p.y), z = (int) Math.floor(p.z);
                ChunkStore cs = h.world().getChunkStore();
                Ref<ChunkStore> section = cs.getChunkSectionReferenceAtBlock(x, y, z);
                if (section == null || !section.isValid()) return null;
                EnvironmentSection es = cs.getStore().getComponent(section, EnvironmentSection.getComponentType());
                if (es == null) return null;
                index = es.get(x, y, z);
            }
            Environment e = Environment.getAssetMap().getAsset(index);
            return e == null ? null : e.getId();
        });
    }

    /** The fluid at a block, or the empty string for none. */
    private static String fluidAt(World w, int x, int y, int z) {
        int id = WorldUtil.getFluidIdAtPosition(w.getChunkStore(), x, y, z);
        if (id == 0) return "";
        Fluid f = Fluid.getAssetMap().getAsset(id);
        return f == null ? null : f.getId();
    }

    /** The fluid at the subject's feet, or else at its head. */
    @Override
    public String fluidAt(String subject) {
        return read(subject, h -> {
            org.joml.Vector3d p = h.position();
            if (p == null) return null;
            int x = (int) Math.floor(p.x), y = (int) Math.floor(p.y), z = (int) Math.floor(p.z);
            String feet = fluidAt(h.world(), x, y, z);
            return feet == null || !feet.isEmpty() ? feet : fluidAt(h.world(), x, y + 1, z);
        });
    }

    @Override
    public Set<String> fluidsNear(String subject, double radius) {
        return read(subject, h -> {
            org.joml.Vector3d p = h.position();
            if (p == null) return null;
            int r = (int) Math.ceil(radius);
            int cx = (int) Math.floor(p.x), cy = (int) Math.floor(p.y), cz = (int) Math.floor(p.z);
            Set<String> out = new LinkedHashSet<>();
            for (int dx = -r; dx <= r; dx++) {
                for (int dy = -r; dy <= r; dy++) {
                    for (int dz = -r; dz <= r; dz++) {
                        if (dx * dx + dy * dy + dz * dz > radius * radius) continue;
                        String f = fluidAt(h.world(), cx + dx, cy + dy, cz + dz);
                        if (f != null && !f.isEmpty()) out.add(f);
                    }
                }
            }
            return out;
        });
    }

    @Override
    public List<Entity> entitiesNear(String subject, double radius) {
        return read(subject, h -> {
            org.joml.Vector3d p = h.position();
            return p == null ? null : entitiesAround(h.store(), p, radius, h.ref());
        });
    }

    /**
     * The players and NPCs within {@code radius} of a point, {@code leaveOut} left out (or null). The game keeps them in
     * two indexes: its entity index leaves players out, and they have one of their own.
     */
    static List<Entity> entitiesAround(Store<EntityStore> store, org.joml.Vector3d p, double radius, Ref<EntityStore> leaveOut) {
        EntityModule em = EntityModule.get();
        Set<Ref<EntityStore>> found = within(p, radius, List.of(
            store.getResource(em.getPlayerSpatialResourceType()).getSpatialStructure(),
            store.getResource(em.getEntitySpatialResourceType()).getSpatialStructure()));
        List<Entity> out = new ArrayList<>();
        {
            for (Ref<EntityStore> r : found) {
                if (r == null || !r.isValid() || r.equals(leaveOut)) continue;
                UUIDComponent u = store.getComponent(r, UUIDComponent.getComponentType());
                String id = u == null ? null : u.getUuid().toString();
                if (store.getComponent(r, Player.getComponentType()) != null) {
                    out.add(new Entity(id, "Player", Set.of("core:player")));
                    continue;
                }
                NPCComponent npc = store.getComponent(r, NPCComponent.getComponentType());
                if (npc == null) continue;
                WorldSupport ws = store.getComponent(r, WorldSupport.getComponentType());
                Attitude a = ws == null ? null : ws.getDefaultPlayerAttitude();
                Set<String> tags = new LinkedHashSet<>();
                if (a == Attitude.HOSTILE) tags.add("core:hostile");
                else if (a == Attitude.NEUTRAL || a == Attitude.FRIENDLY || a == Attitude.REVERED) tags.add("core:passive");
                // So the game's own answer is final for the core: tags even when the attitude is IGNORE.
                if (a != null) tags.add("hytale:Attitude=" + a.name());
                out.add(new Entity(id, npc.getRoleName(), tags));
            }
        }
        return out;
    }

    /** What every one of the indexes holds within {@code radius} of a point, each thing once. */
    static <T> Set<T> within(org.joml.Vector3d p, double radius, List<SpatialStructure<T>> indexes) {
        Set<T> out = new LinkedHashSet<>();
        for (SpatialStructure<T> index : indexes) {
            List<T> found = new ArrayList<>();
            index.collect(p, radius, found);
            out.addAll(found);
        }
        return out;
    }

    // ---- since conditions 1.2: blocks and positions (HytaleBlocks) ------------------------------------------------

    @Override
    public Block blockAt(String world, int x, int y, int z) {
        return HytaleBlocks.blockAt(world, x, y, z);
    }

    @Override
    public Boolean onWorldThread(String world) {
        World w = HytaleBlocks.world(world);
        return w == null ? null : w.isInThread();
    }

    @Override public Set<String> rotationAxes() { return Set.of("yaw", "pitch", "roll"); }

    /** Measured 2026-11-27: yaw 90 turns +x toward -z. */
    @Override public int yawSense() { return -1; }

    @Override public int sectionSize() { return HytaleBlocks.SIDE; }

    @Override public int minY() { return HytaleBlocks.MIN_Y; }

    @Override public int maxY() { return HytaleBlocks.MAX_Y; }

    @Override
    public Long sectionCounter(String world, int sx, int sy, int sz) {
        return HytaleBlocks.counter(world, sx, sy, sz);
    }

    @Override
    public Set<String> sectionTypes(String world, int sx, int sy, int sz) {
        return HytaleBlocks.types(world, sx, sy, sz);
    }

    @Override
    public List<String> playersIn(String world) {
        World w = HytaleBlocks.world(world);
        if (w == null) return null;
        List<String> out = new ArrayList<>();
        for (PlayerRef p : w.getPlayerRefs()) out.add(p.getUuid().toString());
        return out;
    }

    @Override
    public List<String> worlds() {
        Universe u = Universe.get();
        if (u == null) return List.of();
        List<String> out = new ArrayList<>();
        World d = u.getDefaultWorld();
        if (d != null) out.add(d.getName());
        for (World w : u.getWorlds().values()) if (!out.contains(w.getName())) out.add(w.getName());
        return out;
    }

    @Override
    public List<Entity> entitiesNearPoint(String world, double x, double y, double z, double radius) {
        World w = HytaleBlocks.world(world);
        if (w == null || !w.isInThread()) return null;
        try {
            return entitiesAround(w.getEntityStore().getStore(), new org.joml.Vector3d(x, y, z), radius, null);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static Double dayProgressIn(String world) {
        World w = HytaleBlocks.world(world);
        if (w == null || !w.isInThread()) return null;
        try {
            WorldTimeResource t = w.getEntityStore().getStore().getResource(WorldTimeResource.getResourceType());
            return t == null ? null : (double) t.getDayProgress();
        } catch (RuntimeException e) {
            return null;
        }
    }

    @Override
    public Double hourIn(String world) {
        Double d = dayProgressIn(world);
        return d == null ? null : Math.round(d * 24_000.0) / 1000.0;
    }

    @Override
    public Boolean nightIn(String world) {
        Double d = dayProgressIn(world);
        return d == null ? null : d < SUNRISE || d >= SUNSET;
    }

    @Override
    public String zoneAt(String world, double x, double y, double z) {
        World w = HytaleBlocks.world(world);
        if (w == null || !w.isInThread()) return null;
        try {
            int bx = (int) Math.floor(x), by = (int) Math.floor(y), bz = (int) Math.floor(z);
            ChunkStore cs = w.getChunkStore();
            Ref<ChunkStore> section = cs.getChunkSectionReferenceAtBlock(bx, by, bz);
            if (section == null || !section.isValid()) return null;
            EnvironmentSection es = cs.getStore().getComponent(section, EnvironmentSection.getComponentType());
            if (es == null) return null;
            Environment e = Environment.getAssetMap().getAsset(es.get(bx, by, bz));
            return e == null ? null : e.getId();
        } catch (RuntimeException e) {
            return null;
        }
    }

    @Override
    public String fluidAtPoint(String world, double x, double y, double z) {
        World w = HytaleBlocks.world(world);
        if (w == null || !w.isInThread()) return null;
        try {
            return fluidAt(w, (int) Math.floor(x), (int) Math.floor(y), (int) Math.floor(z));
        } catch (RuntimeException e) {
            return null;
        }
    }

    @Override
    public String held(String subject) {
        return read(subject, h -> {
            ItemStack s = InventoryComponent.getItemInHand(h.store(), h.ref());
            return ItemStack.isEmpty(s) ? "" : s.getItemId();
        });
    }

    @Override
    public List<String> worn(String subject) {
        return read(subject, h -> {
            InventoryComponent.Armor armor = h.store().getComponent(h.ref(), InventoryComponent.Armor.getComponentType());
            InventoryComponent.Utility utility = h.store().getComponent(h.ref(), InventoryComponent.Utility.getComponentType());
            if (armor == null && utility == null) return null;
            List<String> out = new ArrayList<>();
            ItemContainer c = armor == null ? null : armor.getInventory();
            if (c != null) {
                for (short i = 0; i < c.getCapacity(); i++) {
                    ItemStack s = c.getItemStack(i);
                    if (!ItemStack.isEmpty(s)) out.add(s.getItemId());
                }
            }
            ItemStack u = utility == null ? null : utility.getActiveItem();
            if (!ItemStack.isEmpty(u)) out.add(u.getItemId());
            return out;
        });
    }
}
