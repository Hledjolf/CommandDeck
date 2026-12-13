package commanddeck.hytale;

import com.hypixel.hytale.component.AddReason;
import com.hypixel.hytale.component.ArchetypeChunk;
import com.hypixel.hytale.component.CommandBuffer;
import com.hypixel.hytale.component.Holder;
import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.component.RemoveReason;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.component.dependency.Dependency;
import com.hypixel.hytale.component.dependency.Order;
import com.hypixel.hytale.component.dependency.SystemDependency;
import com.hypixel.hytale.component.query.Query;
import com.hypixel.hytale.component.system.EntityEventSystem;
import com.hypixel.hytale.component.system.ISystem;
import com.hypixel.hytale.component.system.RefSystem;
import com.hypixel.hytale.component.system.tick.EntityTickingSystem;
import com.hypixel.hytale.logger.HytaleLogger;
import com.hypixel.hytale.math.vector.Rotation3f;
import com.hypixel.hytale.protocol.BlockPosition;
import com.hypixel.hytale.server.core.blocktype.component.BlockPhysics;
import com.hypixel.hytale.server.core.asset.type.attitude.Attitude;
import com.hypixel.hytale.server.core.asset.type.blocktype.config.BlockGathering;
import com.hypixel.hytale.server.core.asset.type.blocktype.config.BlockType;
import com.hypixel.hytale.server.core.asset.type.item.config.Item;
import com.hypixel.hytale.server.core.asset.type.item.config.ItemDrop;
import com.hypixel.hytale.server.core.asset.type.item.config.ItemDropList;
import com.hypixel.hytale.server.core.asset.type.item.config.container.ChoiceItemDropContainer;
import com.hypixel.hytale.server.core.asset.type.item.config.container.DroplistItemDropContainer;
import com.hypixel.hytale.server.core.asset.type.item.config.container.ItemDropContainer;
import com.hypixel.hytale.server.core.asset.type.item.config.container.MultipleItemDropContainer;
import com.hypixel.hytale.server.core.asset.type.item.config.container.SingleItemDropContainer;
import com.hypixel.hytale.server.core.entity.InteractionChain;
import com.hypixel.hytale.server.core.entity.InteractionManager;
import com.hypixel.hytale.server.core.entity.ItemUtils;
import com.hypixel.hytale.server.core.entity.UUIDComponent;
import com.hypixel.hytale.server.core.entity.entities.Player;
import com.hypixel.hytale.server.core.event.events.ecs.BreakBlockEvent;
import com.hypixel.hytale.server.core.event.events.ecs.DamageBlockEvent;
import com.hypixel.hytale.server.core.modules.interaction.event.InteractionChainStartEvent;
import com.hypixel.hytale.server.core.event.events.ecs.InteractivelyPickupItemEvent;
import com.hypixel.hytale.server.core.inventory.InventoryComponent;
import com.hypixel.hytale.server.core.inventory.ItemStack;
import com.hypixel.hytale.server.core.inventory.container.ItemContainer;
import com.hypixel.hytale.server.core.modules.block.BlockModule;
import com.hypixel.hytale.server.core.modules.block.components.ItemContainerBlock;
import com.hypixel.hytale.server.core.modules.entity.component.TransformComponent;
import com.hypixel.hytale.server.core.modules.entity.damage.Damage;
import com.hypixel.hytale.server.core.modules.entity.damage.DeathComponent;
import com.hypixel.hytale.server.core.modules.entity.damage.DeathSystems;
import com.hypixel.hytale.server.core.modules.entity.item.ItemComponent;
import com.hypixel.hytale.server.core.modules.interaction.BlockHarvestUtils;
import com.hypixel.hytale.server.core.modules.interaction.InteractionModule;
import com.hypixel.hytale.server.core.modules.interaction.interaction.config.RootInteraction;
import com.hypixel.hytale.server.core.modules.interaction.interaction.config.client.BreakBlockInteraction;
import com.hypixel.hytale.server.core.modules.interaction.interaction.operation.Operation;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hypixel.hytale.server.core.universe.world.chunk.section.BlockSection;
import com.hypixel.hytale.server.core.universe.world.storage.ChunkStore;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import com.hypixel.hytale.server.npc.components.NPCComponent;
import com.hypixel.hytale.server.npc.role.Role;
import com.hypixel.hytale.server.npc.role.support.WorldSupport;
import hledjolf.conditions.GameFacts;
import hledjolf.conditions.Jv;
import hledjolf.conditions.Library;
import hledjolf.conditions.api.BlockPos;
import hledjolf.events.EventBus;
import hledjolf.loot.LootService;
import hledjolf.loot.api.ItemCount;
import hledjolf.loot.api.Source;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.joml.Vector3d;
import org.joml.Vector3i;

/**
 * The loot rules on Hytale (measured 2026-12-01, Hytale 0.7.7; CD-141, the profile's "Loot"). The game rolls and
 * spawns every drop as always; CommandDeck changes the result in the same tick, before anyone can see or pick it up:
 * <ul>
 *   <li><b>Blocks:</b> {@link BreakBlockEvent} and {@link DamageBlockEvent} note what broke, where, by whom and with
 *       what. The item entities {@code BlockHarvestUtils.spawnDrops} adds at that block in that tick are the drop. For a
 *       player the game queues them in a command buffer, so they're added after the mining code has returned
 *       ({@link #minedDrop}).
 *       Harvests to the hand come one stack at a time through {@link InteractivelyPickupItemEvent}: each is held
 *       back, and the result is given at the world's next task run. Physics drops and farming harvests can't name
 *       their block (CD-141): they stay vanilla.</li>
 *   <li><b>A roll that gave nothing</b> adds no item entity to start from (KIA-009). By the world's next task run a break's
 *       stacks are out: one that gave none, with its block gone, goes through the rules as an empty roll
 *       ({@link #cameUpEmpty}). A mob's is told by the game's own "has dropped" mark ({@link MobDrops}).</li>
 *   <li><b>Mobs:</b> a system before the game's {@code NPCDamageSystems$DropDeathItems} notes each dead NPC (killer,
 *       role, list, carried items). The game spawns its drop in one batch at the corpse, one block up; those stacks,
 *       less what the NPC carried, are the drop. A dead player's own items are never touched (that system's query
 *       leaves players out, and so does ours).</li>
 *   <li><b>Containers:</b> before {@code StashPlugin$StashSystem} fills a generated container, a list swap is made
 *       with {@code setDroplist}; after it, the other steps apply to the contents. Never an actor.</li>
 * </ul>
 * Every drop's stacks are grouped by the game's own {@code addEntities} batch: they're all added before the batch's
 * command buffer runs, and {@link CommandBuffer#run} is the moment after the last. A drop no rule is about is never
 * touched; a drop the rules leave as it was keeps the game's own entities.
 * <p>From the same hooks: {@code core.deed} kind {@code hytale:kill} for every kill by a player (loot.md, "Vanilla
 * deeds"), at the moment of death.
 */
final class HytaleLoot {
    static final String KILL = "hytale:kill";
    private static final String NS = "hytale:";
    private static final StackWalker WALKER = StackWalker.getInstance();
    private static final Pattern ZONE_TAG = Pattern.compile("^hytale:Zone([0-9]+)(=.*)?$");
    private static final Pattern ZONE_ID = Pattern.compile("Zone([0-9]+)");
    private static final int MAX_COUNT = 10_000;
    private static final String COMMAND_BUFFER = CommandBuffer.class.getName();

    final LootService service;
    private final Library lib;
    private final HytaleFacts facts;
    private final HytaleEvents events;
    private final BooleanSupplier deedsVanilla;
    private final HytaleLogger log;
    /** Zone numbers by environment id (empty: not a numbered zone). */
    private final Map<String, Optional<Integer>> zones = new ConcurrentHashMap<>();
    /** Messages logged once each. */
    private final Set<String> logged = ConcurrentHashMap.newKeySet();
    /** The last drops the rules changed, for {@code /deck} and the scenarios. */
    private final Deque<String> recent = new ArrayDeque<>();

    /** True while CommandDeck spawns or gives a drop itself (on the world's thread), so its own stacks pass through. */
    private final ThreadLocal<Boolean> ours = ThreadLocal.withInitial(() -> false);
    /** True once the game's items are loaded, so one that isn't there doesn't exist. */
    private volatile boolean itemsIn;

    HytaleLoot(Library lib, hledjolf.power.api.Power power, Supplier<LootService.Settings> settings, BooleanSupplier deedsVanilla,
               HytaleEvents events, HytaleLogger log) {
        this.lib = lib;
        this.facts = new HytaleFacts();
        this.events = events;
        this.deedsVanilla = deedsVanilla;
        this.log = log;
        this.service = new LootService(lib, power, new LootService.Host() {
            @Override
            public Integer zoneAt(String world, BlockPos pos) {
                return zone(world, pos);
            }

            @Override
            public String powerItemId(String itemId) {
                return itemId.startsWith(NS) ? itemId.substring(NS.length()) : itemId;
            }

            @Override
            public Boolean itemExists(String itemId) {
                if (!itemsIn) return null;
                String game = gameItem(itemId);
                return game != null && Item.getAssetMap().getAsset(game) != null;
            }

            @Override
            public List<ItemCount> ownDrop(Source source) {
                return HytaleLoot.ownDrop(source);
            }

            @Override
            public String settingName(String key) {
                StringBuilder b = new StringBuilder();
                for (String part : key.split("_")) if (!part.isEmpty()) b.append(Character.toUpperCase(part.charAt(0))).append(part.substring(1));
                return b + " in CommandDeck's config.json";
            }
        }, settings, m -> log.atInfo().log("[Loot] %s", m), null);
        service.fingerprints(this::watched);
        service.onRolled((owner, drop, out) -> dropped(drop.source(), drop.actor(), drop.world(), drop.pos(), out, owner));
    }

    // ---- core.loot_dropped ------------------------------------------------------------------------------------------

    /** Whether anything hears {@code core.loot_dropped}, asked for every drop: without, none builds the event or its fingerprint. */
    boolean watched() {
        return events != null && events.bus.heard(EventBus.LOOT_DROPPED);
    }

    /** Emits {@code core.loot_dropped} for a final drop, if anything hears it. Before its items land. */
    private void dropped(Source source, String actor, String world, BlockPos pos, LootService.Outcome out, String owner) {
        if (out == null || !watched()) return;
        Map<String, Object> p = new LinkedHashMap<>();
        Map<String, Object> src = new LinkedHashMap<>();
        src.put("kind", source.kind().name().toLowerCase(java.util.Locale.ROOT));
        src.put("id", source.id());
        if (source.kind() == Source.Kind.BLOCK) {
            if (source.route() != null) src.put("route", source.route());
            if (source.state() != null) src.put("state", source.state());
        }
        p.put("source", src);
        if (out.list() != null) p.put("list", out.list());
        p.put("list_swapped", out.listSwapped());
        if (pos != null) p.put("position", List.of((long) pos.x(), (long) pos.y(), (long) pos.z()));
        if (world != null) p.put("world", world);
        if (actor != null) p.put("actor", actor);
        List<Object> stacks = new ArrayList<>();
        for (ItemCount ic : out.stacks()) stacks.add(List.of(ic.item(), ic.count()));
        p.put("stacks", stacks);
        p.put("fingerprint", out.fingerprint() == null ? "" : out.fingerprint());
        if (owner != null) p.put("owner", owner);
        var e = events.bus.emitOwn(EventBus.LOOT_DROPPED, p, world, null);
        if (!e.ok()) logOnce("core.loot_dropped wasn't emitted for a drop from " + source.id() + ": " + e.code() + " (" + e.message() + ")");
    }

    // ---- start and reload ---------------------------------------------------------------------------------------

    /** The game's drop lists into the core's shape, and the server's rule files. Returns a line for the log. */
    String load(Path lootDir) {
        int lists = 0;
        try {
            Map<String, String> json = gameLists();
            lists = json.size();
            Map<String, String> problems = service.replaceGameLists(json);
            problems.forEach((id, why) -> log.atWarning().log("[Loot] the game's drop list %s isn't in the core's shape: %s", id, why));
            lists -= problems.size();
        } catch (RuntimeException e) {
            log.atWarning().withCause(e).log("[Loot] Couldn't read the game's drop lists");
        }
        Map<String, String> files = new TreeMap<>();
        if (Files.isDirectory(lootDir)) {
            try (var stream = Files.list(lootDir)) {
                for (Path f : stream.filter(x -> x.toString().endsWith(".json")).sorted().toList()) {
                    try {
                        files.put(f.getFileName().toString(), Files.readString(f, StandardCharsets.UTF_8));
                    } catch (IOException e) {
                        log.atWarning().log("[Loot] loot/%s can't be read: %s", f.getFileName(), e.getMessage());
                    }
                }
            } catch (IOException e) {
                log.atWarning().log("[Loot] loot/ can't be listed: %s", e.getMessage());
            }
        }
        List<String> problems = service.replaceServerFiles(files);
        for (String p : problems) log.atWarning().log("[Loot] loot/%s", p);
        itemsIn = true;
        tellNames(true);
        zones.clear();
        long serverRules = service.ruleNames().stream().filter(n -> n.startsWith(LootService.SERVER + "/")).count();
        return lists + " drop lists, " + serverRules + " server loot rules from " + files.size() + " files";
    }

    private List<String> namesTold = List.of();

    /** Logs what the rules name that isn't there: all of it, or only what wasn't told last time. */
    synchronized void tellNames(boolean all) {
        if (!itemsIn) return;
        List<String> now = service.unknownNames();
        for (String p : now) if (all || !namesTold.contains(p)) log.atWarning().log("[Loot] %s", p);
        namesTold = now;
    }

    /** The server's bonus files ({@code bonus.md}: the {@code bonus} folder beside {@code loot}). Returns a line for the log. */
    String loadBonuses(hledjolf.bonus.BonusService bonuses, Path dir) {
        Map<String, String> files = new TreeMap<>();
        if (Files.isDirectory(dir)) {
            try (var stream = Files.list(dir)) {
                for (Path f : stream.filter(x -> x.toString().endsWith(".json")).sorted().toList()) {
                    try {
                        files.put(f.getFileName().toString(), Files.readString(f, StandardCharsets.UTF_8));
                    } catch (IOException e) {
                        log.atWarning().log("[Bonus] bonus/%s can't be read: %s", f.getFileName(), e.getMessage());
                    }
                }
            } catch (IOException e) {
                log.atWarning().log("[Bonus] bonus/ can't be listed: %s", e.getMessage());
            }
        }
        for (String p : bonuses.replaceServerFiles(files)) log.atWarning().log("[Bonus] bonus/%s", p);
        long serverRules = bonuses.names().stream().filter(n -> n.startsWith(hledjolf.bonus.BonusService.SERVER + "/")).count();
        return serverRules + " server bonus rules from " + files.size() + " files";
    }

    /** Every {@code ItemDropList} asset, as the core's neutral JSON, by {@code hytale:<id>}. */
    static Map<String, String> gameLists() {
        Map<String, String> out = new LinkedHashMap<>();
        for (ItemDropList l : ItemDropList.getAssetMap().getAssetMap().values()) {
            if (l == null || l.getId() == null) continue;
            out.put(NS + l.getId(), Jv.write(node(l.getContainer(), 0)));
        }
        return out;
    }

    /** One container in the neutral shape (loot.md, "Drop lists, in the core's shape"). */
    static Map<String, Object> node(ItemDropContainer c, int depth) {
        Map<String, Object> m = new LinkedHashMap<>();
        if (c == null || depth > 30) {
            m.put("type", "empty");
            return m;
        }
        double w = c.getWeight();
        if (c instanceof SingleItemDropContainer s) {
            ItemDrop d = s.getDrop();
            if (d == null || d.getItemId() == null || d.getItemId().isBlank()) {
                m.put("type", "empty");
            } else {
                int lo = clamp(d.getQuantityMin()), hi = clamp(d.getQuantityMax());
                m.put("type", "single");
                m.put("item", NS + d.getItemId());
                m.put("min", (long) Math.min(lo, hi));
                m.put("max", (long) Math.max(lo, hi));
            }
        } else if (c instanceof MultipleItemDropContainer mu) {
            m.put("type", "multiple");
            m.put("children", children((ItemDropContainer[]) field(mu, MultipleItemDropContainer.class, "containers"), depth));
            int lo = clamp(intField(mu, MultipleItemDropContainer.class, "minCount", 1)), hi = clamp(intField(mu, MultipleItemDropContainer.class, "maxCount", 1));
            m.put("min_count", (long) Math.min(lo, hi));
            m.put("max_count", (long) Math.max(lo, hi));
        } else if (c instanceof ChoiceItemDropContainer ch) {
            m.put("type", "choice");
            Object map = field(ch, ChoiceItemDropContainer.class, "containers");
            List<ItemDropContainer> kids = new ArrayList<>();
            if (map instanceof com.hypixel.hytale.common.map.IWeightedMap<?> wm) {
                wm.forEach(k -> {
                    if (k instanceof ItemDropContainer i) kids.add(i);
                });
            }
            m.put("children", children(kids.toArray(new ItemDropContainer[0]), depth));
            int lo = clamp(intField(ch, ChoiceItemDropContainer.class, "rollsMin", 1)), hi = clamp(intField(ch, ChoiceItemDropContainer.class, "rollsMax", 1));
            m.put("rolls_min", (long) Math.min(lo, hi));
            m.put("rolls_max", (long) Math.max(lo, hi));
        } else if (c instanceof DroplistItemDropContainer dl) {
            Object id = field(dl, DroplistItemDropContainer.class, "droplistId");
            if (id instanceof String s && !s.isBlank()) {
                m.put("type", "list");
                m.put("list", NS + s);
            } else {
                m.put("type", "empty");
            }
        } else {
            // EmptyItemDropContainer, and any container a later game adds: nothing.
            m.put("type", "empty");
        }
        if (Double.isFinite(w) && w >= 0 && w != 100) m.put("weight", w);
        return m;
    }

    private static List<Object> children(ItemDropContainer[] kids, int depth) {
        List<Object> out = new ArrayList<>();
        if (kids != null) for (ItemDropContainer k : kids) out.add(node(k, depth + 1));
        return out;
    }

    private static int clamp(int n) {
        return Math.max(0, Math.min(MAX_COUNT, n));
    }

    private static Object field(Object o, Class<?> c, String name) {
        try {
            Field f = c.getDeclaredField(name);
            f.setAccessible(true);
            return f.get(o);
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null;
        }
    }

    private static int intField(Object o, Class<?> c, String name, int dflt) {
        return field(o, c, name) instanceof Integer i ? i : dflt;
    }

    // ---- the zone, for the power check ----------------------------------------------------------------------------

    /**
     * The zone number at a block: from its environment's {@code zone_tag} entries ({@code hytale:Zone2=Caves}), else
     * from a {@code ZoneN} in its id. Null when neither says (what the rules added is then held back; CD-D101).
     */
    Integer zone(String world, BlockPos pos) {
        if (world == null || pos == null) return null;
        String env = facts.zoneAt(world, pos.x() + 0.5, pos.y() + 0.5, pos.z() + 0.5);
        if (env == null) return null;
        return zones.computeIfAbsent(env, e -> {
            Set<String> cats = lib.registries().categories("zone_tag", NS + e);
            if (cats != null) {
                for (String c : cats) {
                    Matcher m = ZONE_TAG.matcher(c);
                    if (m.matches()) return Optional.of(Integer.parseInt(m.group(1)));
                }
            }
            Matcher m = ZONE_ID.matcher(e);
            return m.find() ? Optional.of(Integer.parseInt(m.group(1))) : Optional.empty();
        }).orElse(null);
    }

    // ---- shared helpers -------------------------------------------------------------------------------------------

    private void logOnce(String message) {
        if (logged.add(message)) log.atInfo().log("[Loot] %s", message);
    }

    private void note(String line) {
        synchronized (recent) {
            recent.addLast(line);
            while (recent.size() > 64) recent.removeFirst();
        }
    }

    /** The last drops the rules changed, oldest first. */
    List<String> recent() {
        synchronized (recent) {
            return new ArrayList<>(recent);
        }
    }

    static String uuid(Store<EntityStore> store, Ref<EntityStore> ref) {
        if (ref == null || !ref.isValid()) return null;
        UUIDComponent u = store.getComponent(ref, UUIDComponent.getComponentType());
        return u == null ? null : u.getUuid().toString();
    }

    /** A player's UUID, or null when the entity isn't a player. */
    static String playerId(Store<EntityStore> store, Ref<EntityStore> ref) {
        if (ref == null || !ref.isValid() || ref.getStore() != store) return null;
        if (store.getComponent(ref, Player.getComponentType()) == null) return null;
        return uuid(store, ref);
    }

    /** The killer behind a death: the entity, or the shooter of a projectile; null for every other source. */
    static Ref<EntityStore> killer(DeathComponent dc) {
        Damage d = dc == null ? null : dc.getDeathInfo();
        Damage.Source s = d == null ? null : d.getSource();
        return s instanceof Damage.EntitySource e ? e.getRef() : null;
    }

    private static String world(Store<EntityStore> store) {
        return store.getExternalData().getWorld().getName();
    }

    /** A drop's stacks, same item merged, in first-seen order. */
    private static Map<String, Long> merged(List<ItemCount> stacks) {
        Map<String, Long> out = new LinkedHashMap<>();
        for (ItemCount ic : stacks) out.merge(ic.item(), ic.count(), Long::sum);
        return out;
    }

    private static String gameItem(String id) {
        return id != null && id.startsWith(NS) ? id.substring(NS.length()) : null;
    }

    /**
     * The game's item stacks for a result: same item merged, split at the item's stack size, with the metadata of a
     * stack of that item the game made (durability and the like) where there was one. Items Hytale doesn't have are
     * left out, logged once.
     */
    private List<ItemStack> itemStacks(List<ItemCount> stacks, Map<String, ItemStack> templates) {
        List<ItemStack> out = new ArrayList<>();
        merged(stacks).forEach((id, n) -> {
            String game = gameItem(id);
            Item item = game == null ? null : Item.getAssetMap().getAsset(game);
            if (item == null) {
                logOnce("a rule's result names " + id + ", which isn't a Hytale item; it's left out");
                return;
            }
            int max = Math.max(1, item.getMaxStack());
            long left = n;
            while (left > 0) {
                int q = (int) Math.min(left, max);
                ItemStack t = templates.get(game);
                out.add(t != null ? t.withQuantity(q) : new ItemStack(game, q));
                left -= q;
            }
        });
        return out;
    }

    private static String describe(List<ItemCount> stacks) {
        StringBuilder b = new StringBuilder();
        merged(stacks).forEach((id, n) -> b.append(b.length() == 0 ? "" : ", ").append(id).append(" x").append(n));
        return b.length() == 0 ? "nothing" : b.toString();
    }

    /** Spawns a result where the game's drop was, as the game spawns drops. On the world's thread. */
    private void spawn(Store<EntityStore> store, List<ItemStack> stacks, Vector3d at) {
        if (stacks.isEmpty()) return;
        Holder<EntityStore>[] holders = ItemComponent.generateItemDrops(store, stacks, at, new Rotation3f());
        ours.set(true);
        try {
            store.addEntities(holders, AddReason.SPAWN);
        } finally {
            ours.set(false);
        }
    }

    // ---- block breaks ---------------------------------------------------------------------------------------------

    /** A route's own answer: the list it rolls, the item it names, and how many. */
    private record Gather(String list, String item, int count) {
        static Gather of(BlockGathering g, String route) {
            if (g == null || route == null) return null;
            switch (route) {
                case "breaking": return g.getBreaking() == null ? null : new Gather(g.getBreaking().getDropListId(), g.getBreaking().getItemId(), g.getBreaking().getQuantity());
                case "soft": return g.getSoft() == null ? null : new Gather(g.getSoft().getDropListId(), g.getSoft().getItemId(), 1);
                case "harvest": return g.getHarvest() == null ? null : new Gather(g.getHarvest().getDropListId(), g.getHarvest().getItemId(), 1);
                case "physics":
                    if (g.getPhysics() != null) return new Gather(g.getPhysics().getDropListId(), g.getPhysics().getItemId(), 1);
                    for (String r : List.of("breaking", "soft", "harvest")) {
                        Gather x = of(g, r);
                        if (x != null) return x;
                    }
                    return null;
                default: return null;
            }
        }

        String listId() {
            return list == null || list.isBlank() ? null : NS + list;
        }
    }

    /**
     * What a block gives by a route besides a drop list, as {@code BlockHarvestUtils.getDrops} does it: with neither a list
     * nor an item named, the block's own item (a placed block that drops itself is asked about the same way, with no list).
     */
    static List<ItemCount> ownDrop(Source source) {
        if (source.kind() != Source.Kind.BLOCK || gameItem(source.id()) == null) return List.of();
        BlockType type = BlockType.getAssetMap().getAsset(gameItem(source.id()));
        String state = source.state() == null ? null : gameItem(source.state());
        if (type != null && state != null && !state.equals("default")) {
            BlockType s = type.getBlockForState(state);
            if (s != null) type = s;
        }
        if (type == null) return List.of();
        BlockGathering g = type.getGathering();
        if (g == null) return List.of();
        String list = source.list();
        if (list != null && g.getToolData() != null) {
            for (BlockGathering.BlockToolData t : g.getToolData().values()) {
                if (t != null && t.getItemId() != null && list.equals(NS + t.getDropListId())) return List.of(new ItemCount(NS + t.getItemId(), 1));
            }
        }
        Gather own = Gather.of(g, source.route() != null ? source.route() : g.isSoft() ? "soft" : "breaking");
        if (own == null || own.count() <= 0) return List.of();
        if (list != null) return own.item() != null && list.equals(own.listId()) ? List.of(new ItemCount(NS + own.item(), own.count())) : List.of();
        String item = own.listId() == null ? own.item() : null;
        if (item == null) item = type.getItem() == null ? null : type.getItem().getId();
        return item == null ? List.of() : List.of(new ItemCount(NS + item, own.count()));
    }

    /** Who's breaking a block, read from the call the event came out of. */
    private enum By {
        /** Picked with F. */
        HARVEST,
        /** Hit until it broke: the game rolls its drop, or the tool's own. */
        MINING,
        /** Something was placed where it stood: the game drops its soft drop. */
        REPLACED,
        /** Anything else: removed in Creative, carried away (nothing is rolled), or broken by a mod. */
        OTHER;

        static By now() {
            return WALKER.walk(s -> s.map(f -> switch (f.getMethodName()) {
                case "performPickupByInteraction" -> HARVEST;
                case "damageSingleBlock" -> MINING;
                case "breakAndDropReplacedBlock" -> REPLACED;
                default -> null;
            }).filter(java.util.Objects::nonNull).findFirst().orElse(OTHER));
        }
    }

    // A block can have a drop of its own for a tool (gravel for a pickaxe). Which tool is meant is named in the running
    // interaction ("Tool" in its file), not in the item, and neither event carries it.
    private static final Field TOOL_ID = declared(BreakBlockInteraction.class, "toolId");
    private static final Field FORKS = declared(InteractionChain.class, "forkedChains");
    private static final Field NEW_FORKS = declared(InteractionChain.class, "newForks");

    /** An interaction that just started. The game runs its first step before it lists it with the entity's others. */
    private record Started(Ref<EntityStore> by, InteractionChain chain) {}

    /** The last one started on this thread, which is the thread its first step runs on. */
    private static final ThreadLocal<Started> STARTED = new ThreadLocal<>();

    final class Chains extends EntityEventSystem<EntityStore, InteractionChainStartEvent> {
        Chains() {
            super(InteractionChainStartEvent.class);
        }

        @Override
        public Query<EntityStore> getQuery() {
            return Query.any();
        }

        @Override
        public void handle(int i, ArchetypeChunk<EntityStore> c, Store<EntityStore> s, CommandBuffer<EntityStore> b, InteractionChainStartEvent e) {
            if (service.hasRules() || watched()) STARTED.set(new Started(c.getReferenceTo(i), e.getChain()));
        }
    }

    private static Field declared(Class<?> c, String name) {
        try {
            Field f = c.getDeclaredField(name);
            f.setAccessible(true);
            return f;
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null;
        }
    }

    /** The block's own entry for the tool it's hit with: {@code known}, with no data for a tool it has none for; or not known. */
    private record Tool(boolean known, BlockGathering.BlockToolData data) {
        static final Tool NONE = new Tool(true, null);
        static final Tool UNKNOWN = new Tool(false, null);
    }

    private static Tool tool(Store<EntityStore> store, Ref<EntityStore> ref, BlockGathering g, Vector3i pos, ItemStack held) {
        Map<String, BlockGathering.BlockToolData> tools = g == null ? null : g.getToolData();
        if (tools == null || tools.isEmpty()) return Tool.NONE;
        if (WALKER.walk(s -> s.anyMatch(f -> f.getClassName().endsWith(".BreakBlockInteraction")))) {
            Set<String> running = runningTools(store, ref, pos);
            if (running.size() == 1) return new Tool(true, tools.get(running.iterator().next()));
        }
        // A mod's own call, or an interaction that can't be told: the game's tools are named for what they are.
        if (ItemStack.isEmpty(held)) return Tool.NONE;
        String id = held.getItemId().toLowerCase(java.util.Locale.ROOT);
        for (String t : new TreeSet<>(tools.keySet())) {
            if (!t.isBlank() && id.contains(t.toLowerCase(java.util.Locale.ROOT))) return new Tool(true, tools.get(t));
        }
        return Tool.UNKNOWN;
    }

    /** The tools the entity's running break interactions name ({@code ""}: none), those on this block alone when there are any. */
    private static Set<String> runningTools(Store<EntityStore> store, Ref<EntityStore> ref, Vector3i pos) {
        Set<String> here = new HashSet<>(), any = new HashSet<>();
        InteractionManager m = store.getComponent(ref, InteractionModule.get().getInteractionManagerComponent());
        if (m == null || TOOL_ID == null) return any;
        Deque<InteractionChain> todo = new ArrayDeque<>(m.getChains().values());
        Started now = STARTED.get();
        if (now != null && now.by().equals(ref) && !todo.contains(now.chain())) todo.add(now.chain());
        try {
            while (!todo.isEmpty()) {
                InteractionChain c = todo.pop();
                if (FORKS != null && FORKS.get(c) instanceof Map<?, ?> forks) {
                    for (Object f : forks.values()) if (f instanceof InteractionChain x) todo.add(x);
                }
                if (NEW_FORKS != null && NEW_FORKS.get(c) instanceof List<?> forks) {
                    for (Object f : forks) if (f instanceof InteractionChain x) todo.add(x);
                }
                RootInteraction root = c.getRootInteraction();
                int at = c.getOperationCounter();
                if (root == null || at < 0 || at >= root.getOperationMax()) continue;
                Operation op = root.getOperation(at);
                for (int i = 0; i < 8 && op != null && op.getInnerOperation() != op; i++) op = op.getInnerOperation();
                if (!(op instanceof BreakBlockInteraction)) continue;
                String id = (String) TOOL_ID.get(op);
                any.add(id == null ? "" : id);
                BlockPosition t = c.getContext() == null ? null : c.getContext().getTargetBlock();
                if (t != null && t.x == pos.x() && t.y == pos.y() && t.z == pos.z()) here.add(id == null ? "" : id);
            }
        } catch (IllegalAccessException e) {
            return Set.of();
        }
        return here.isEmpty() ? any : here;
    }

    private static final Method SPEC_POWER = specPower();

    private static Method specPower() {
        try {
            for (Method m : BlockHarvestUtils.class.getDeclaredMethods()) {
                if (m.getName().equals("getSpecPowerDamageBlock") && m.getParameterCount() == 3) {
                    m.setAccessible(true);
                    return m;
                }
            }
        } catch (RuntimeException e) {
            return null;
        }
        return null;
    }

    /** For a block with both drops (7 in 0.7.7): the game takes the breaking one when what's held can mine it, else the soft one. */
    private static boolean mines(BlockType type, ItemStack held) {
        BlockGathering g = type.getGathering();
        if (g.getBreaking() == null) return false;
        if (!g.isSoft()) return true;
        Item item = ItemStack.isEmpty(held) ? null : held.getItem();
        try {
            return SPEC_POWER != null && SPEC_POWER.invoke(null, item, type, item == null ? null : item.getTool()) != null;
        } catch (ReflectiveOperationException | RuntimeException e) {
            return false;
        }
    }

    /** Whether a player placed the block: the game marks it ("deco"), and some blocks then drop themselves. */
    private static boolean placed(World w, Vector3i p) {
        Ref<ChunkStore> sec = w.getChunkStore().getChunkSectionReferenceAtBlock(p.x(), p.y(), p.z());
        BlockPhysics bp = sec == null || !sec.isValid() ? null : w.getChunkStore().getStore().getComponent(sec, BlockPhysics.getComponentType());
        return bp != null && bp.isDeco(p.x(), p.y(), p.z());
    }

    /** A block about to drop: noted from its event, for the stacks added at it in the same tick. */
    private static final class BlockBreak {
        final Store<EntityStore> store;
        final long tick;
        final Vector3i pos;
        final Ref<EntityStore> actorRef;
        final String actor;
        final Source source;
        final boolean harvest;
        /** Set once the game gave something for it. */
        boolean dropped;

        BlockBreak(Store<EntityStore> store, long tick, Vector3i pos, Ref<EntityStore> actorRef, String actor, Source source, boolean harvest) {
            this.store = store;
            this.tick = tick;
            this.pos = pos;
            this.actorRef = actorRef;
            this.actor = actor;
            this.source = source;
            this.harvest = harvest;
        }
    }

    /** Each world's breaks of this tick, newest last. Touched on that world's thread only. */
    private final Map<Store<EntityStore>, List<BlockBreak>> breaks = new ConcurrentHashMap<>();

    /** A block is breaking ({@code BreakBlockEvent}): what it's about to drop, by which route, from which list. */
    private void noteBreak(int index, ArchetypeChunk<EntityStore> chunk, Store<EntityStore> store, Vector3i target, BlockType type, ItemStack held) {
        if (target == null || type == null || !(service.hasRules() || watched())) return;
        Ref<EntityStore> ref = chunk.getReferenceTo(index);
        World w = store.getExternalData().getWorld();
        BlockGathering g = type.getGathering();
        By by = By.now();
        String route = switch (by) {
            case HARVEST -> "harvest";
            case REPLACED -> g != null && g.getSoft() != null ? "soft" : "breaking";
            default -> g != null && g.isSoft() && !mines(type, held) ? "soft" : "breaking";
        };
        Gather own = by == By.REPLACED && route.equals("breaking") ? null : Gather.of(g, route);
        String list = own == null ? null : own.listId();
        if (g != null && (by == By.MINING || by == By.OTHER)) {
            if (g.shouldUseDefaultDropWhenPlaced() && placed(w, target)) list = null;
            Tool t = by == By.MINING ? tool(store, ref, g, target, held) : Tool.NONE;
            if (t.data() != null) list = t.data().getDropListId() == null || t.data().getDropListId().isBlank() ? null : NS + t.data().getDropListId();
        }
        BlockBreak b = note(store, ref, target, type, route, list, by == By.HARVEST);
        if (b != null && by != By.OTHER) w.execute(() -> cameUpEmpty(b, null));
    }

    /**
     * A block is hit ({@code DamageBlockEvent}): noted only when the tool may change its state instead of breaking it (a
     * scraper on a log), which has no other event. The break itself is noted from its own.
     */
    private void noteTool(int index, ArchetypeChunk<EntityStore> chunk, Store<EntityStore> store, Vector3i target, BlockType type, ItemStack held) {
        BlockGathering g = type == null ? null : type.getGathering();
        if (target == null || g == null || g.getToolData() == null || g.getToolData().isEmpty() || !(service.hasRules() || watched())) return;
        Ref<EntityStore> ref = chunk.getReferenceTo(index);
        Tool t = tool(store, ref, g, target, held);
        String list = null;
        BlockType into = null;
        if (t.known()) {
            into = t.data() == null || t.data().getStateId() == null ? null : type.getBlockForState(t.data().getStateId());
            if (into == null || into.getId().equals(type.getId())) return;
            if (t.data().getDropListId() != null && !t.data().getDropListId().isBlank()) list = NS + t.data().getDropListId();
        } else if (g.getToolData().values().stream().noneMatch(d -> d != null && d.getStateId() != null)) {
            return;
        }
        BlockBreak b = note(store, ref, target, type, "tool", list, false);
        if (b == null || into == null) return;
        String[] changed = HytaleBlocks.names(BlockType.getAssetMap().getIndex(into.getId()));
        store.getExternalData().getWorld().execute(() -> cameUpEmpty(b, changed));
    }

    /** Notes a break for this tick, or null when nothing is about it. */
    private BlockBreak note(Store<EntityStore> store, Ref<EntityStore> ref, Vector3i target, BlockType type, String route, String list, boolean harvest) {
        String[] names = HytaleBlocks.names(BlockType.getAssetMap().getIndex(type.getId()));
        Source source = Source.block(names[0], route, list).withState(names[1]).at(world(store), new BlockPos(target.x(), target.y(), target.z()));
        if (!service.mayApply(source) && !watched()) return null;
        long tick = store.getExternalData().getWorld().getTick();
        List<BlockBreak> mine = breaks.computeIfAbsent(store, k -> new ArrayList<>());
        mine.removeIf(b -> b.tick != tick);
        BlockBreak b = new BlockBreak(store, tick, new Vector3i(target), ref, playerId(store, ref), source, harvest);
        mine.add(b);
        return b;
    }

    /**
     * At the world's next task run after a break: the game's stacks are out, whichever way they came. A break that gave none,
     * and did happen (nothing cancelled it after we heard of it: the block is gone, or changed {@code into} what the tool
     * makes of it), is a roll that came up empty. It goes through the rules like any other, so adds apply, and
     * {@code core.loot_dropped} tells of it.
     */
    private void cameUpEmpty(BlockBreak b, String[] into) {
        if (b.dropped) return;
        try {
            GameFacts.Block now = HytaleBlocks.blockAt(b.source.world(), b.pos.x(), b.pos.y(), b.pos.z());
            if (now == null) return;
            String id = into == null ? b.source.id() : into[0], state = into == null ? b.source.state() : into[1];
            boolean is = now.id().equals(id) && java.util.Objects.equals(now.state(), state);
            if (is == (into == null)) return;
            b.dropped = true;
            if (b.harvest) finishHarvest(new Harvest(b));
            else finishGroup(b.store, new Group(b.source, b.actor, null, List.of(), new Vector3d(b.pos.x() + 0.5, b.pos.y(), b.pos.z() + 0.5)));
        } catch (RuntimeException x) {
            log.atWarning().withCause(x).log("[Loot] the rules failed on an empty drop from %s", b.source.id());
        }
    }

    /**
     * The newest break of this tick whose drop lands where a stack was spawned, or null. The game drops at the block's
     * corner plus half a block sideways, exactly; a block that falls by itself next to it drops at its own place.
     */
    private BlockBreak breakAt(Store<EntityStore> store, Vector3d p) {
        List<BlockBreak> mine = breaks.get(store);
        if (mine == null || mine.isEmpty()) return null;
        long tick = store.getExternalData().getWorld().getTick();
        mine.removeIf(b -> b.tick != tick);
        for (int i = mine.size() - 1; i >= 0; i--) {
            BlockBreak b = mine.get(i);
            if (b.harvest) continue;
            double dx = p.x - (b.pos.x() + 0.5), dy = p.y - b.pos.y(), dz = p.z - (b.pos.z() + 0.5);
            if (Math.abs(dx) < 1e-3 && Math.abs(dy) < 1e-3 && Math.abs(dz) < 1e-3) return b;
        }
        return null;
    }

    /**
     * Whether the stack being added now is a broken block's own drop, not something else at the same spot (a chest's or a
     * bench's contents spill there too, from a task of the world's). Either the mining code is adding it directly, or it
     * comes out of the command buffer the mining code queued it in, which is what happens for every player: a system's
     * buffer adds after the system has run, when {@code BlockHarvestUtils} is no longer on the stack (found by the first
     * playtest, 2026-12-02: until then no block a player mined was heard).
     */
    private static boolean minedDrop() {
        boolean[] seen = new boolean[4];
        WALKER.forEach(f -> {
            if (f.getClassName().endsWith(".BlockHarvestUtils")) {
                seen[0] = true;
                if (f.getMethodName().equals("spawnDrops")) seen[1] = true;
                if (f.getMethodName().equals("naturallyRemoveBlockByPhysics")) seen[2] = true;
            } else if (f.getClassName().equals(COMMAND_BUFFER)) {
                seen[3] = true;
            }
        });
        return seen[0] ? seen[1] && !seen[2] : seen[3];
    }

    final class Breaks extends EntityEventSystem<EntityStore, BreakBlockEvent> {
        Breaks() {
            super(BreakBlockEvent.class);
        }

        @Override
        public Query<EntityStore> getQuery() {
            return Query.any();
        }

        @Override
        public void handle(int i, ArchetypeChunk<EntityStore> c, Store<EntityStore> s, CommandBuffer<EntityStore> b, BreakBlockEvent e) {
            try {
                if (!e.isCancelled()) noteBreak(i, c, s, e.getTargetBlock(), e.getBlockType(), e.getItemInHand());
            } catch (RuntimeException x) {
                logOnce("a block break couldn't be noted: " + x);
            }
        }
    }

    final class ToolUses extends EntityEventSystem<EntityStore, DamageBlockEvent> {
        ToolUses() {
            super(DamageBlockEvent.class);
        }

        @Override
        public Query<EntityStore> getQuery() {
            return Query.any();
        }

        @Override
        public void handle(int i, ArchetypeChunk<EntityStore> c, Store<EntityStore> s, CommandBuffer<EntityStore> b, DamageBlockEvent e) {
            try {
                if (!e.isCancelled()) noteTool(i, c, s, e.getTargetBlock(), e.getBlockType(), e.getItemInHand());
            } catch (RuntimeException x) {
                logOnce("a tool use on a block couldn't be noted: " + x);
            }
        }
    }

    // ---- harvests to the hand -------------------------------------------------------------------------------------

    /** A harvest's stacks, held back as the game hands them over one at a time. */
    private static final class Harvest {
        final BlockBreak at;
        final List<ItemStack> stacks = new ArrayList<>();

        Harvest(BlockBreak at) {
            this.at = at;
        }
    }

    private final Map<BlockBreak, Harvest> harvests = new ConcurrentHashMap<>();

    final class Pickups extends EntityEventSystem<EntityStore, InteractivelyPickupItemEvent> {
        Pickups() {
            super(InteractivelyPickupItemEvent.class);
        }

        @Override
        public Query<EntityStore> getQuery() {
            return Query.any();
        }

        @Override
        public void handle(int i, ArchetypeChunk<EntityStore> c, Store<EntityStore> s, CommandBuffer<EntityStore> b, InteractivelyPickupItemEvent e) {
            if (ours.get()) return;
            List<BlockBreak> mine = breaks.get(s);
            if (mine == null || mine.isEmpty()) return;
            try {
                Ref<EntityStore> ref = c.getReferenceTo(i);
                long tick = s.getExternalData().getWorld().getTick();
                BlockBreak found = null;
                for (int k = mine.size() - 1; k >= 0 && found == null; k--) {
                    BlockBreak br = mine.get(k);
                    if (br.harvest && br.tick == tick && ref.equals(br.actorRef)) found = br;
                }
                if (found == null) return;
                // Only the F-harvest of a block: a farming harvest has no event of its own and stays vanilla.
                boolean harvestPath = WALKER.walk(st -> st.anyMatch(f -> f.getMethodName().equals("performPickupByInteraction")));
                boolean farming = WALKER.walk(st -> st.anyMatch(f -> f.getClassName().endsWith(".FarmingUtil")));
                if (!harvestPath || farming) return;
                found.dropped = true;
                ItemStack stack = e.getItemStack();
                // Cancelled by another mod: the game rolled it, and they kept it from the player.
                if (e.isCancelled() || ItemStack.isEmpty(stack)) return;
                e.setCancelled(true);
                BlockBreak br = found;
                Harvest h = harvests.computeIfAbsent(br, k -> {
                    Harvest n = new Harvest(br);
                    World w = s.getExternalData().getWorld();
                    w.execute(() -> finishHarvest(n));
                    return n;
                });
                h.stacks.add(stack);
            } catch (RuntimeException x) {
                logOnce("a harvest pickup couldn't be read: " + x);
            }
        }
    }

    private void finishHarvest(Harvest h) {
        harvests.remove(h.at);
        Store<EntityStore> store = h.at.store;
        List<ItemCount> rolled = new ArrayList<>();
        Map<String, ItemStack> templates = new LinkedHashMap<>();
        for (ItemStack st : h.stacks) {
            if (st.getQuantity() > 0) rolled.add(new ItemCount(NS + st.getItemId(), st.getQuantity()));
            templates.putIfAbsent(st.getItemId(), st);
        }
        List<ItemStack> give;
        try {
            LootService.Outcome out = service.apply(new LootService.Drop(h.at.source, h.at.actor, null, h.at.source.world(), h.at.source.pos(), rolled));
            give = merged(out.stacks()).equals(merged(rolled)) ? h.stacks : itemStacks(out.stacks(), templates);
            dropped(h.at.source, h.at.actor, h.at.source.world(), h.at.source.pos(), out, null);
            if (give != h.stacks) note("harvest " + h.at.source.id() + " at " + h.at.source.pos() + ": " + describe(rolled) + " -> " + describe(out.stacks()));
        } catch (RuntimeException x) {
            log.atWarning().withCause(x).log("[Loot] the rules failed on a harvest of %s; the game's drop is given", h.at.source.id());
            give = h.stacks;
        }
        Ref<EntityStore> ref = h.at.actorRef;
        if (ref == null || !ref.isValid()) return;
        Vector3d at = new Vector3d(h.at.pos.x() + 0.5, h.at.pos.y() + 0.5, h.at.pos.z() + 0.5);
        ours.set(true);
        try {
            for (ItemStack st : give) ItemUtils.interactivelyPickupItem(ref, st, at, store);
        } finally {
            ours.set(false);
        }
    }

    // ---- mob deaths -----------------------------------------------------------------------------------------------

    /** A dead NPC whose drop isn't out yet: what the rules need, and what it carried (never touched). */
    private static final class MobDeath {
        final Store<EntityStore> store;
        final boolean skip;
        final Source source;
        final String actor;
        final String target;
        final List<ItemCount> carried;
        volatile Vector3d corpse;
        /** Set once its drop's stacks were taken into a batch: later stacks at the spot aren't its. */
        volatile boolean claimed;

        MobDeath(Store<EntityStore> store, boolean skip, Source source, String actor, String target, List<ItemCount> carried, Vector3d corpse) {
            this.store = store;
            this.skip = skip;
            this.source = source;
            this.actor = actor;
            this.target = target;
            this.carried = carried;
            this.corpse = corpse;
        }
    }

    private final Map<Ref<EntityStore>, MobDeath> deaths = new ConcurrentHashMap<>();

    static Set<String> mobTags(Store<EntityStore> store, Ref<EntityStore> ref) {
        WorldSupport ws = store.getComponent(ref, WorldSupport.getComponentType());
        Attitude a = ws == null ? null : ws.getDefaultPlayerAttitude();
        Set<String> tags = new LinkedHashSet<>();
        if (a == Attitude.HOSTILE) tags.add("core:hostile");
        else if (a == Attitude.NEUTRAL || a == Attitude.FRIENDLY || a == Attitude.REVERED) tags.add("core:passive");
        if (a != null) tags.add("hytale:Attitude=" + a.name());
        return tags;
    }

    /** Dead NPCs, noted before the game's drop system rolls their drop. */
    final class MobDeaths extends EntityTickingSystem<EntityStore> {
        private final Query<EntityStore> query = Query.and(NPCComponent.getComponentType(), DeathComponent.getComponentType(),
            TransformComponent.getComponentType(), Query.not(Player.getComponentType()));
        private final Set<Dependency<EntityStore>> deps = new HashSet<>();

        @SuppressWarnings({"unchecked", "rawtypes"})
        MobDeaths(Class<? extends ISystem<EntityStore>> dropDeathItems) {
            if (dropDeathItems != null) deps.add(new SystemDependency(Order.BEFORE, dropDeathItems));
        }

        @Override
        public Query<EntityStore> getQuery() {
            return query;
        }

        @Override
        public Set<Dependency<EntityStore>> getDependencies() {
            return deps;
        }

        @Override
        public boolean isParallel(int a, int b) {
            return false;
        }

        @Override
        public void tick(float dt, int i, ArchetypeChunk<EntityStore> chunk, Store<EntityStore> store, CommandBuffer<EntityStore> cb) {
            try {
                Ref<EntityStore> ref = chunk.getReferenceTo(i);
                NPCComponent npc = chunk.getComponent(i, NPCComponent.getComponentType());
                Role role = npc == null ? null : npc.getRole();
                if (role == null) return;
                if (role.hasDroppedDeathItems()) {
                    deaths.remove(ref);
                    return;
                }
                TransformComponent tc = chunk.getComponent(i, TransformComponent.getComponentType());
                Vector3d corpse = tc == null || tc.getPosition() == null ? null : new Vector3d(tc.getPosition());
                MobDeath known = deaths.get(ref);
                if (known != null) {
                    known.corpse = corpse;
                    return;
                }
                if (!(service.hasRules() || watched()) || corpse == null) return;
                // NPCs that died without dropping (removed some other way) are let go of here.
                if (deaths.size() > 256) deaths.keySet().removeIf(r -> !r.isValid());
                String list = role.getDropListId();
                String w = world(store);
                BlockPos at = new BlockPos((int) Math.floor(corpse.x), (int) Math.floor(corpse.y), (int) Math.floor(corpse.z));
                Source source = Source.mob(NS + role.getRoleName(), list == null || list.isBlank() ? null : NS + list)
                    .withTags(mobTags(store, ref)).at(w, at);
                if (!service.mayApply(source) && !watched()) {
                    deaths.put(ref, new MobDeath(store, true, null, null, null, List.of(), corpse));
                    return;
                }
                DeathComponent dc = chunk.getComponent(i, DeathComponent.getComponentType());
                String actor = playerId(store, killer(dc));
                List<ItemCount> carried = new ArrayList<>();
                if (role.isPickupDropOnDeath()) {
                    InventoryComponent.Storage inv = chunk.getComponent(i, InventoryComponent.Storage.getComponentType());
                    ItemContainer c = inv == null ? null : inv.getInventory();
                    if (c != null) {
                        for (short k = 0; k < c.getCapacity(); k++) {
                            ItemStack st = c.getItemStack(k);
                            if (!ItemStack.isEmpty(st) && st.getQuantity() > 0) carried.add(new ItemCount(NS + st.getItemId(), st.getQuantity()));
                        }
                    }
                }
                deaths.put(ref, new MobDeath(store, false, source, actor, uuid(store, ref), carried, corpse));
            } catch (RuntimeException x) {
                logOnce("a dead NPC couldn't be read: " + x);
            }
        }
    }

    /** After the game dropped a dead NPC's items, before its corpse goes: one that gave nothing is a roll that came up empty. */
    final class MobDrops extends EntityTickingSystem<EntityStore> {
        private final Query<EntityStore> query = Query.and(NPCComponent.getComponentType(), DeathComponent.getComponentType(),
            TransformComponent.getComponentType(), Query.not(Player.getComponentType()));
        private final Set<Dependency<EntityStore>> deps = new HashSet<>();

        @SuppressWarnings({"unchecked", "rawtypes"})
        MobDrops(Class<? extends ISystem<EntityStore>> dropDeathItems, Class<? extends ISystem<EntityStore>> corpseRemoval) {
            if (dropDeathItems != null) deps.add(new SystemDependency(Order.AFTER, dropDeathItems));
            if (corpseRemoval != null) deps.add(new SystemDependency(Order.BEFORE, corpseRemoval));
        }

        @Override
        public Query<EntityStore> getQuery() {
            return query;
        }

        @Override
        public Set<Dependency<EntityStore>> getDependencies() {
            return deps;
        }

        @Override
        public boolean isParallel(int a, int b) {
            return false;
        }

        @Override
        public void tick(float dt, int i, ArchetypeChunk<EntityStore> chunk, Store<EntityStore> store, CommandBuffer<EntityStore> cb) {
            if (deaths.isEmpty()) return;
            Ref<EntityStore> ref = chunk.getReferenceTo(i);
            MobDeath d = deaths.get(ref);
            NPCComponent npc = d == null ? null : chunk.getComponent(i, NPCComponent.getComponentType());
            if (npc == null || npc.getRole() == null || !npc.getRole().hasDroppedDeathItems()) return;
            deaths.remove(ref);
            if (d.skip || d.claimed || d.corpse == null) return;
            Group g = new Group(d.source, d.actor, d.target, List.of(), new Vector3d(d.corpse.x, d.corpse.y + 1, d.corpse.z));
            cb.run(s -> {
                try {
                    finishGroup(s, g);
                } catch (RuntimeException x) {
                    log.atWarning().withCause(x).log("[Loot] the rules failed on an empty drop from %s", g.source.id());
                }
            });
        }
    }

    /** The dead NPC whose drop lands where a stack was spawned (the game drops one block above the corpse), or null. */
    private MobDeath deathAt(Store<EntityStore> store, Vector3d p) {
        if (deaths.isEmpty()) return null;
        for (Map.Entry<Ref<EntityStore>, MobDeath> e : deaths.entrySet()) {
            MobDeath d = e.getValue();
            if (!e.getKey().isValid()) {
                deaths.remove(e.getKey());
                continue;
            }
            if (d.store != store || d.corpse == null) continue;
            if (Math.abs(p.x - d.corpse.x) < 1e-3 && Math.abs(p.y - (d.corpse.y + 1)) < 1e-3 && Math.abs(p.z - d.corpse.z) < 1e-3) return d;
        }
        return null;
    }

    // ---- the drops' item entities ---------------------------------------------------------------------------------

    /** One drop's stacks from one batch of the game's: their entities, and what the rules need. */
    private static final class Group {
        final Source source;
        final String actor;
        final String target;
        final List<ItemCount> carried;
        final Vector3d at;
        final List<Ref<EntityStore>> refs = new ArrayList<>();
        final List<ItemStack> stacks = new ArrayList<>();

        Group(Source source, String actor, String target, List<ItemCount> carried, Vector3d at) {
            this.source = source;
            this.actor = actor;
            this.target = target;
            this.carried = carried;
            this.at = at;
        }
    }

    /** Groups by the batch's command buffer and the drop they belong to. */
    private final Map<CommandBuffer<EntityStore>, Map<Object, Group>> batches = new ConcurrentHashMap<>();

    final class Items extends RefSystem<EntityStore> {
        @Override
        public Query<EntityStore> getQuery() {
            return ItemComponent.getComponentType();
        }

        @Override
        public void onEntityAdded(Ref<EntityStore> ref, AddReason reason, Store<EntityStore> store, CommandBuffer<EntityStore> cb) {
            if (ours.get() || reason != AddReason.SPAWN) return;
            if (deaths.isEmpty() && breaks.getOrDefault(store, List.of()).isEmpty()) return;
            try {
                ItemComponent ic = store.getComponent(ref, ItemComponent.getComponentType());
                TransformComponent tc = store.getComponent(ref, TransformComponent.getComponentType());
                ItemStack stack = ic == null ? null : ic.getItemStack();
                if (ItemStack.isEmpty(stack) || tc == null || tc.getPosition() == null) return;
                Vector3d p = tc.getPosition();
                Object key;
                Group g;
                MobDeath d = deathAt(store, p);
                Map<Object, Group> mine = batches.get(cb);
                if (d != null) {
                    if (d.skip) return;
                    key = d;
                    g = mine == null ? null : mine.get(key);
                    if (g == null) {
                        // A stack at the spot after the drop was taken (another batch): not the drop's.
                        if (d.claimed) return;
                        d.claimed = true;
                        g = new Group(d.source, d.actor, d.target, d.carried, new Vector3d(p));
                    }
                } else {
                    BlockBreak b = breakAt(store, p);
                    if (b == null) return;
                    // Only what the break itself drops: physics drops can't name their block and stay vanilla.
                    if (!minedDrop()) return;
                    b.dropped = true;
                    key = b;
                    g = mine == null ? null : mine.get(key);
                    if (g == null) g = new Group(b.source, b.actor, null, List.of(), new Vector3d(p));
                }
                if (mine == null) {
                    mine = new LinkedHashMap<>();
                    batches.put(cb, mine);
                    Map<Object, Group> batch = mine;
                    cb.run(s -> finish(s, cb, batch));
                }
                mine.putIfAbsent(key, g);
                g.refs.add(ref);
                g.stacks.add(stack);
            } catch (RuntimeException x) {
                logOnce("a dropped item couldn't be read: " + x);
            }
        }

        @Override
        public void onEntityRemove(Ref<EntityStore> ref, RemoveReason reason, Store<EntityStore> store, CommandBuffer<EntityStore> cb) {}
    }

    /** After the game's batch: each drop through the rules, its entities replaced when the result differs. */
    private void finish(Store<EntityStore> store, CommandBuffer<EntityStore> cb, Map<Object, Group> batch) {
        batches.remove(cb);
        for (Group g : batch.values()) {
            try {
                finishGroup(store, g);
            } catch (RuntimeException x) {
                log.atWarning().withCause(x).log("[Loot] the rules failed on a drop from %s; the game's drop stands", g.source.id());
            }
        }
    }

    private void finishGroup(Store<EntityStore> store, Group g) {
        // What the NPC carried is the game's business, never the rules': take it out, untouched.
        Map<String, Long> carried = new LinkedHashMap<>();
        for (ItemCount ic : g.carried) carried.merge(ic.item(), ic.count(), Long::sum);
        List<ItemCount> rolled = new ArrayList<>();
        List<Ref<EntityStore>> rolledRefs = new ArrayList<>();
        Map<String, ItemStack> templates = new LinkedHashMap<>();
        for (int i = 0; i < g.stacks.size(); i++) {
            ItemStack st = g.stacks.get(i);
            String id = NS + st.getItemId();
            Long c = carried.get(id);
            if (c != null && c >= st.getQuantity()) {
                carried.put(id, c - st.getQuantity());
                continue;
            }
            if (st.getQuantity() <= 0) continue;
            rolled.add(new ItemCount(id, st.getQuantity()));
            rolledRefs.add(g.refs.get(i));
            templates.putIfAbsent(st.getItemId(), st);
        }
        BlockPos pos = g.source.pos();
        LootService.Outcome out = service.apply(new LootService.Drop(g.source, g.actor, g.target, g.source.world(), pos, rolled));
        dropped(g.source, g.actor, g.source.world(), pos, out, null);
        if (merged(out.stacks()).equals(merged(rolled))) return;
        for (Ref<EntityStore> r : rolledRefs) if (r.isValid()) store.removeEntity(r, RemoveReason.REMOVE);
        spawn(store, itemStacks(out.stacks(), templates), g.at);
        note(g.source.kind().name().toLowerCase(java.util.Locale.ROOT) + " " + g.source.id() + (g.source.route() == null ? "" : " (" + g.source.route() + ")")
            + " at " + pos + (g.actor == null ? "" : " by " + g.actor) + ": " + describe(rolled) + " -> " + describe(out.stacks())
            + (out.withheld().isEmpty() ? "" : "; withheld " + out.withheld().size()));
    }

    // ---- containers -----------------------------------------------------------------------------------------------

    /**
     * A container about to be filled: its source and the list swap made. {@code coreRolls}: the swap names a mod's
     * list, so the game was given none and the core rolls it after the fill.
     */
    private record Chest(Source source, LootService.ListSwap swap, boolean coreRolls) {}

    private final Map<Ref<ChunkStore>, Chest> chests = new ConcurrentHashMap<>();

    /** The container block's position and its id and state, or null. */
    private static Object[] containerAt(Ref<ChunkStore> ref, Store<ChunkStore> store) {
        BlockModule.BlockStateInfo info = store.getComponent(ref, BlockModule.BlockStateInfo.getComponentType());
        if (info == null) return null;
        Vector3i p = new Vector3i();
        if (!info.fillWorldPos(store, p)) return null;
        String[] names = null;
        Ref<ChunkStore> sec = info.getSectionRef();
        BlockSection s = sec == null || !sec.isValid() ? null : store.getComponent(sec, BlockSection.getComponentType());
        if (s != null) names = HytaleBlocks.names(s.get(p.x(), p.y(), p.z()));
        if (names == null) {
            GameFacts.Block b = HytaleBlocks.blockAt(store.getExternalData().getWorld().getName(), p.x(), p.y(), p.z());
            if (b != null) names = new String[] {b.id(), b.state()};
        }
        return names == null ? null : new Object[] {new BlockPos(p.x(), p.y(), p.z()), names};
    }

    /** Before the stash system rolls a generated container's list: the list swap. */
    final class ChestBefore extends RefSystem<ChunkStore> {
        private final Set<Dependency<ChunkStore>> deps = new HashSet<>();

        @SuppressWarnings({"unchecked", "rawtypes"})
        ChestBefore(Class<? extends ISystem<ChunkStore>> stash) {
            if (stash != null) deps.add(new SystemDependency(Order.BEFORE, stash));
        }

        @Override
        public Query<ChunkStore> getQuery() {
            return ItemContainerBlock.getComponentType();
        }

        @Override
        public Set<Dependency<ChunkStore>> getDependencies() {
            return deps;
        }

        @Override
        public void onEntityAdded(Ref<ChunkStore> ref, AddReason reason, Store<ChunkStore> store, CommandBuffer<ChunkStore> cb) {
            if (reason != AddReason.SPAWN || !(service.hasRules() || watched())) return;
            try {
                ItemContainerBlock icb = store.getComponent(ref, ItemContainerBlock.getComponentType());
                String list = icb == null ? null : icb.getDroplist();
                if (list == null || list.isBlank()) return;
                Object[] at = containerAt(ref, store);
                if (at == null) return;
                String[] names = (String[]) at[1];
                BlockPos pos = (BlockPos) at[0];
                String w = store.getExternalData().getWorld().getName();
                Source source = Source.container(names[0], NS + list).withState(names[1]).at(w, pos);
                if (!service.mayApply(source) && !watched()) return;
                LootService.ListSwap swap = service.listSwap(new LootService.Drop(source, null, null, w, pos, List.of()));
                boolean coreRolls = false;
                if (swap != null) {
                    String game = gameItem(swap.list());
                    if (game != null && ItemDropList.getAssetMap().getAsset(game) != null) {
                        icb.setDroplist(game);
                    } else if (service.hasList(swap.list())) {
                        // A mod's list (loot.md, "Swap"): the game gets no list, so its stash system fills
                        // nothing, and the core rolls the mod's list into the container after the fill.
                        icb.setDroplist(null);
                        coreRolls = true;
                    } else {
                        logOnce("the list swap " + swap.rule() + " names " + swap.list() + ", which no mod registered and the game doesn't have; the container keeps its own");
                        swap = null;
                    }
                }
                chests.put(ref, new Chest(source, swap, coreRolls));
            } catch (RuntimeException x) {
                logOnce("a container couldn't be read before it filled: " + x);
            }
        }

        @Override
        public void onEntityRemove(Ref<ChunkStore> ref, RemoveReason reason, Store<ChunkStore> store, CommandBuffer<ChunkStore> cb) {
            chests.remove(ref);
        }
    }

    /** After the stash system filled it: the other steps on the contents. */
    final class ChestAfter extends RefSystem<ChunkStore> {
        private final Set<Dependency<ChunkStore>> deps = new HashSet<>();

        @SuppressWarnings({"unchecked", "rawtypes"})
        ChestAfter(Class<? extends ISystem<ChunkStore>> stash) {
            if (stash != null) deps.add(new SystemDependency(Order.AFTER, stash));
        }

        @Override
        public Query<ChunkStore> getQuery() {
            return ItemContainerBlock.getComponentType();
        }

        @Override
        public Set<Dependency<ChunkStore>> getDependencies() {
            return deps;
        }

        @Override
        public void onEntityAdded(Ref<ChunkStore> ref, AddReason reason, Store<ChunkStore> store, CommandBuffer<ChunkStore> cb) {
            Chest chest = chests.remove(ref);
            if (chest == null) return;
            try {
                ItemContainerBlock icb = store.getComponent(ref, ItemContainerBlock.getComponentType());
                ItemContainer inv = icb == null ? null : icb.getItemContainer();
                if (inv == null) return;
                List<ItemCount> rolled = new ArrayList<>();
                Map<String, ItemStack> templates = new LinkedHashMap<>();
                for (short k = 0; k < inv.getCapacity(); k++) {
                    ItemStack st = inv.getItemStack(k);
                    if (ItemStack.isEmpty(st) || st.getQuantity() <= 0) continue;
                    rolled.add(new ItemCount(NS + st.getItemId(), st.getQuantity()));
                    templates.putIfAbsent(st.getItemId(), st);
                }
                // The stash system didn't fill it (a world whose spawners are resolved): nothing was rolled.
                if (!chest.coreRolls() && rolled.isEmpty() && icb.getDroplist() != null) return;
                Source s = chest.source();
                // A mod's list: the game rolled nothing, so the core rolls it (rolled null) and the rest follows.
                LootService.Outcome out = service.applyAfterListSwap(new LootService.Drop(s, null, null, s.world(), s.pos(),
                    chest.coreRolls() ? null : rolled), chest.swap());
                dropped(s, null, s.world(), s.pos(), out, null);
                if (chest.swap() == null && merged(out.stacks()).equals(merged(rolled))) return;
                if (!merged(out.stacks()).equals(merged(rolled))) {
                    inv.clear();
                    int lost = 0;
                    for (ItemStack st : itemStacks(out.stacks(), templates)) {
                        var t = inv.addItemStack(st);
                        if (t != null && !ItemStack.isEmpty(t.getRemainder())) lost += t.getRemainder().getQuantity();
                    }
                    if (lost > 0) logOnce("a container at " + s.pos() + " was too small for its whole result; " + lost + " items left out");
                    // As the game does after its own fill, so the contents are saved with the chunk.
                    BlockModule.BlockStateInfo info = store.getComponent(ref, BlockModule.BlockStateInfo.getComponentType());
                    if (info != null) info.markNeedsSaving();
                }
                note("container " + s.id() + " at " + s.pos() + (chest.swap() == null ? "" : " (list " + s.list() + " -> " + chest.swap().list() + ")")
                    + ": " + describe(rolled) + " -> " + describe(out.stacks()));
            } catch (RuntimeException x) {
                logOnce("a container's contents couldn't be changed: " + x);
            }
        }

        @Override
        public void onEntityRemove(Ref<ChunkStore> ref, RemoveReason reason, Store<ChunkStore> store, CommandBuffer<ChunkStore> cb) {}
    }

    // ---- vanilla deeds --------------------------------------------------------------------------------------------

    /** {@code core.deed} kind {@code hytale:kill} when a player kills an NPC or a player, at the moment of death. */
    final class KillDeeds extends DeathSystems.OnDeathSystem {
        @Override
        public Query<EntityStore> getQuery() {
            return Query.any();
        }

        @Override
        public void onComponentAdded(Ref<EntityStore> ref, DeathComponent death, Store<EntityStore> store, CommandBuffer<EntityStore> cb) {
            if (!deedsVanilla.getAsBoolean()) return;
            try {
                Ref<EntityStore> by = killer(death);
                String actor = playerId(store, by);
                if (actor == null || by.equals(ref)) return;
                String victim = uuid(store, ref);
                if (victim == null) return;
                String role = null;
                if (store.getComponent(ref, Player.getComponentType()) == null) {
                    NPCComponent npc = store.getComponent(ref, NPCComponent.getComponentType());
                    if (npc == null) return; // neither an NPC nor a player: not a kill
                    role = npc.getRoleName() == null ? null : NS + npc.getRoleName();
                }
                TransformComponent tc = store.getComponent(ref, TransformComponent.getComponentType());
                if (tc == null || tc.getPosition() == null) return;
                Vector3d p = new Vector3d(tc.getPosition());
                ItemStack held = InventoryComponent.getItemInHand(store, by);
                String instrument = ItemStack.isEmpty(held) ? null : NS + held.getItemId();
                List<String> seen = new ArrayList<>();
                for (GameFacts.Entity e : HytaleFacts.entitiesAround(store, p, 16, by)) {
                    if (e.id() != null && !e.id().equals(victim) && !e.id().equals(actor)) seen.add(e.id());
                }
                String w = world(store);
                Map<String, Object> deed = killDeed(actor, victim, role, instrument, w, p.x, p.y, p.z, seen);
                var r = events.bus.emitOwn(EventBus.DEED, deed, w, null);
                if (!r.ok()) logOnce("a kill deed was refused: " + r.code() + " " + r.pointer() + " " + r.message());
            } catch (RuntimeException x) {
                logOnce("a kill deed couldn't be made: " + x);
            }
        }
    }

    /** A kill's deed payload (deed.md, "The payload"). */
    static Map<String, Object> killDeed(String actor, String victim, String role, String instrument, String world, double x, double y, double z,
                                        List<String> witnesses) {
        Map<String, Object> deed = new LinkedHashMap<>();
        deed.put("actor", actor);
        deed.put("actor_is_player", true);
        deed.put("kind", KILL);
        Map<String, Object> target = new LinkedHashMap<>();
        target.put("entity", victim);
        if (role != null) target.put("role", role);
        deed.put("target", target);
        if (instrument != null) deed.put("instrument", Map.of("item", instrument));
        Map<String, Object> place = new LinkedHashMap<>();
        place.put("world", world);
        place.put("position", List.of(round(x), round(y), round(z)));
        deed.put("place", place);
        deed.put("witnesses", new ArrayList<>(witnesses));
        return deed;
    }

    private static double round(double v) {
        return Math.round(v * 1000) / 1000.0;
    }

    // ---- registration ---------------------------------------------------------------------------------------------

    /** The hooks, in the game's systems. Each system class is registered once (Hytale refuses a second). */
    void register(com.hypixel.hytale.server.core.plugin.JavaPlugin plugin) {
        var es = plugin.getEntityStoreRegistry();
        es.registerSystem(new Items());
        es.registerSystem(new Breaks());
        es.registerSystem(new ToolUses());
        es.registerSystem(new Chains());
        es.registerSystem(new Pickups());
        Class<? extends ISystem<EntityStore>> drops = systemClass("com.hypixel.hytale.server.npc.systems.NPCDamageSystems$DropDeathItems");
        es.registerSystem(new MobDeaths(drops));
        if (drops != null) es.registerSystem(new MobDrops(drops, systemClass("com.hypixel.hytale.server.core.modules.entity.damage.DeathSystems$CorpseRemoval")));
        es.registerSystem(new KillDeeds());
        Class<? extends ISystem<ChunkStore>> stash = systemClass("com.hypixel.hytale.builtin.adventure.stash.StashPlugin$StashSystem");
        if (stash == null) log.atWarning().log("[Loot] The stash system isn't there; containers are filled without the rules");
        else {
            var cs = plugin.getChunkStoreRegistry();
            cs.registerSystem(new ChestBefore(stash));
            cs.registerSystem(new ChestAfter(stash));
        }
    }

    @SuppressWarnings("unchecked")
    private <T> Class<? extends ISystem<T>> systemClass(String name) {
        try {
            return (Class<? extends ISystem<T>>) Class.forName(name);
        } catch (ClassNotFoundException | LinkageError e) {
            log.atWarning().log("[Loot] No class %s in this game version: %s", name, e);
            return null;
        }
    }
}
