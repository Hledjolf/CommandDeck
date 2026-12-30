package hledjolf.conditions;

import hledjolf.conditions.api.Answer;
import hledjolf.conditions.api.BlockPos;
import hledjolf.conditions.api.Context;
import hledjolf.conditions.api.Evaluation;
import hledjolf.conditions.api.Found;
import hledjolf.conditions.api.Place;
import hledjolf.conditions.api.Position;
import hledjolf.conditions.api.Problem;
import hledjolf.conditions.api.Region;
import hledjolf.conditions.api.Registered;
import hledjolf.work.api.JobHandle;
import hledjolf.work.api.JobSpec;
import hledjolf.work.api.Priority;
import hledjolf.work.api.Slice;
import hledjolf.work.api.Step;
import hledjolf.work.api.Submitted;
import hledjolf.work.api.Work;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Near watches and block watches ({@code blocks.md}, "Watches"), and {@code find}. Each world's watches are checked
 * every {@code near_check_ticks} by one interactive work-slicer job, and the block index is built by a normal one.
 * Near watches sit in a grid of {@link #CELL}-block cells by where they reach, so a subject is tested only against
 * the watches its cell holds, plus the wide ones; and a subject that can't have crossed an edge since its last check
 * is skipped. Events go out through the {@link Emitter}.
 */
public final class Watches {
    public static final int CELL = 32;
    public static final int WIDE_RADIUS = 64;
    public static final int MAX_WIDE = 256;
    public static final int RESOLVE_EVERY = 100;
    public static final int MAX_POSITIONS = 1024;
    public static final int MAX_SECTIONS = 64;
    public static final int ENTITY_RADIUS = 32;
    public static final double MIN_RADIUS = 2;

    /** Where watch events go: the event bus, in the hosting mod. */
    public interface Emitter {
        void emit(String type, Map<String, Object> payload, String world, String owner);
    }

    /**
     * The operator's settings: {@code near_check_ticks}, {@code near_max_watches}, {@code near_max_watches_per_mod},
     * {@code block_index_kb} and {@code block_index_rebuild_ticks}.
     */
    public record Limits(int checkTicks, int maxWatches, int maxPerMod, int indexKb, int rebuildTicks) {
        public static final Limits DEFAULTS = new Limits(5, 20_000, 10_000, 16_384, 20);
    }

    /** One watch, for {@code /deck events}: its owner, name, kind, world, and how many subjects are inside. */
    public record WatchInfo(String owner, String name, String kind, String world, int inside, long ageMicros) {}

    private static final class NearWatch {
        String owner;
        String name;
        String who;
        Set<String> ids;
        Object filter;
        Object to;
        boolean selector;
        double radius;
        long min;
        double margin;
        String world;
        Position point;
        Integer yaw;
        int checksSinceResolve;
        boolean wide;
        Object regionBox;
        long installedAt;
        final Map<String, Position> inside = new LinkedHashMap<>();
        final Set<String> cells = new HashSet<>();
    }

    private static final class BlockWatch {
        String owner;
        String name;
        String world;
        List<BlockPos> positions;
        BlockPos min;
        BlockPos max;
        long installedAt;
        final Map<BlockPos, GameFacts.Block> seen = new HashMap<>();
        final Map<Long, Long> counters = new HashMap<>();
    }

    /**
     * What the last check found for a subject: where, how far it may move before anything can change, and when. Standing still
     * isn't enough for a watch of blocks, which change around it, nor inside a watch with a filter, which may stop being met:
     * those are looked at again at {@code until} (on {@link #clock}); the others never, unless it moves.
     */
    private record Note(Position at, double slack, long generation, long until) {}

    /** How often at the least a subject standing still is tested again, where that matters: 20 ticks. */
    private static final long LOOK_AGAIN_MICROS = 20 * 1_000_000L / 30;

    private final Library lib;
    private final GameFacts facts;
    private final Work work;
    private final String workOwner;
    private final Emitter emitter;
    private final Consumer<String> warn;
    private volatile Limits limits;
    private final BlockIndex index;
    private final Map<String, NearWatch> near = new LinkedHashMap<>();
    private final Map<String, BlockWatch> blocks = new LinkedHashMap<>();
    /** world|cx|cy|cz to the watches reaching that cell. */
    private final Map<String, Set<NearWatch>> grid = new HashMap<>();
    private final Set<NearWatch> wide = new HashSet<>();
    private final Map<String, Note> notes = new HashMap<>();
    private final Map<String, Long> generation = new HashMap<>();
    private final Map<String, JobHandle> watchJobs = new HashMap<>();
    private final Map<String, JobHandle> indexJobs = new HashMap<>();
    private final Map<String, Integer> sinceCheck = new HashMap<>();
    private long lastPassMicros;
    /** Microseconds; tests set their own. */
    volatile java.util.function.LongSupplier clock = Watches::micros;

    Watches(Library lib, GameFacts facts, Work work, String workOwner, Emitter emitter, Limits limits, Consumer<String> warn) {
        this.lib = lib;
        this.facts = facts;
        this.work = work;
        this.workOwner = workOwner;
        this.emitter = emitter;
        this.limits = limits == null ? Limits.DEFAULTS : limits;
        this.warn = warn;
        this.index = new BlockIndex(lib, facts, () -> clock.getAsLong(), this.limits.indexKb(), this.limits.rebuildTicks(), this::indexWanted);
    }

    private static long micros() {
        return System.nanoTime() / 1000;
    }

    public void limits(Limits l) {
        limits = l;
        index.limits(l.indexKb(), l.rebuildTicks());
    }

    BlockIndex index() {
        return index;
    }

    /** The block index's size, for {@code /deck work}: bytes and entries. */
    public long[] indexSize() {
        return new long[] {index.bytes(), index.size()};
    }

    /** How long the last full check of a world took, in microseconds, for {@code /deck work}. */
    public long lastPassMicros() {
        return lastPassMicros;
    }

    // ---- installing ---------------------------------------------------------------------------------------

    private static String key(String owner, String name) {
        return owner + "\n" + name;
    }

    /** {@code watchNear}: validates the spec, replaces a watch of the same owner and name, and files it in the grid. */
    @SuppressWarnings("unchecked")
    synchronized Registered watchNear(String owner, String name, String specJson) {
        if (owner == null || owner.isBlank() || name == null || name.isBlank()) return Registered.refused("invalid: a watch needs an owner and a name");
        Object parsed;
        try {
            parsed = Jv.parse(specJson == null ? "" : specJson);
        } catch (Jv.ParseException e) {
            return Registered.refused("invalid: not JSON (" + e.getMessage() + ")");
        }
        if (!(parsed instanceof Map<?, ?> raw)) return Registered.refused("invalid: a near watch's spec is a JSON object");
        Map<String, Object> spec = (Map<String, Object>) raw;
        NearWatch w = new NearWatch();
        w.owner = owner;
        w.name = name;
        w.installedAt = micros();
        Object who = spec.getOrDefault("who", "players");
        if (who instanceof List<?> l) {
            w.who = "ids";
            w.ids = new HashSet<>();
            for (Object o : l) w.ids.add(String.valueOf(o));
        } else if ("players".equals(who) || "entities".equals(who)) {
            w.who = (String) who;
        } else {
            return Registered.refused("invalid: /who is players, entities, or a list of entity ids");
        }
        java.math.BigDecimal r = Jv.decimal(spec.get("radius"));
        if (r == null) return Registered.refused("invalid: /radius is required");
        w.radius = r.doubleValue();
        if (w.radius < MIN_RADIUS) return Registered.refused("radius_too_small: /radius under 2 can be crossed between checks; stepping on a block is a block interaction");
        w.min = spec.get("min") == null ? 1 : Jv.decimal(spec.get("min")).longValue();
        w.margin = spec.get("leave_margin") == null ? 1 : Jv.decimal(spec.get("leave_margin")).doubleValue();
        if (spec.containsKey("filter")) {
            List<Problem> p = lib.validateParsed(spec.get("filter"), "/filter");
            if (!p.isEmpty()) return Registered.refused(p.get(0).code().wire() + ": " + Library.reason(p.get(0)));
            w.filter = spec.get("filter");
        }
        w.to = spec.get("to");
        if (w.to == null) return Registered.refused("invalid: /to is required");
        w.world = spec.get("world") instanceof String sw ? sw : null;
        if (w.to instanceof Map<?, ?> tm && tm.containsKey("selector")) {
            Object sel = ((Map<String, Object>) tm).get("selector");
            List<Problem> p = lib.selectorProblems(sel, "/to/selector");
            if (!p.isEmpty()) return Registered.refused(p.get(0).code().wire() + ": " + Library.reason(p.get(0)));
            if (w.radius > facts.maxSelectorRadius()) return Registered.refused("radius_too_large: /radius with a selector is at most " + facts.maxSelectorRadius());
            if (!"players".equals(w.who) && !"ids".equals(w.who)) return Registered.refused("invalid: an entities watch needs a point or a place, not a selector");
            w.selector = true;
            w.to = sel;
            if (sel instanceof Map<?, ?> sm && sm.containsKey("region")) w.regionBox = sm.get("region");
            w.wide = w.regionBox == null;
        } else {
            if ("entities".equals(w.who) && w.radius > ENTITY_RADIUS) return Registered.refused("radius_too_large: an entities watch has a radius of at most " + ENTITY_RADIUS);
            w.wide = w.radius > WIDE_RADIUS;
        }
        String k = key(owner, name);
        NearWatch old = near.get(k);
        BlockWatch oldBlock = blocks.get(k);
        if (old == null && oldBlock == null) {
            Registered cap = cap(owner);
            if (cap != null) return cap;
        }
        if (w.wide && (old == null || !old.wide) && wide.size() >= MAX_WIDE) {
            return Registered.refused("too_many: there are already " + MAX_WIDE + " wide watches (radius over " + WIDE_RADIUS + ", or a selector with no region)");
        }
        if (old != null) unfile(old);
        resolve(w);
        near.put(k, w);
        file(w);
        if (w.world != null) ensureJob(w.world);
        return Registered.accepted();
    }

    /** {@code watchBlocks}: reads the blocks now and reports nothing until they change. */
    synchronized Registered watchBlocks(String owner, String name, Region r) {
        if (owner == null || owner.isBlank() || name == null || name.isBlank() || r == null) return Registered.refused("invalid: a watch needs an owner, a name and blocks");
        BlockWatch w = new BlockWatch();
        w.owner = owner;
        w.name = name;
        w.installedAt = micros();
        int side = facts.sectionSize();
        switch (r.kind()) {
            case POSITIONS -> {
                if (r.positions().size() > MAX_POSITIONS) return Registered.refused("too_large: at most " + MAX_POSITIONS + " positions in a block watch");
                w.positions = new ArrayList<>(r.positions());
                w.world = r.world();
            }
            case BOX -> {
                w.min = new BlockPos(Math.min(r.min().x(), r.max().x()), Math.min(r.min().y(), r.max().y()), Math.min(r.min().z(), r.max().z()));
                w.max = new BlockPos(Math.max(r.min().x(), r.max().x()), Math.max(r.min().y(), r.max().y()), Math.max(r.min().z(), r.max().z()));
                w.world = r.world();
            }
            case AROUND -> {
                Position c = r.around();
                int rad = (int) Math.ceil(r.radius());
                w.min = new BlockPos((int) Math.floor(c.x()) - rad, (int) Math.floor(c.y()) - rad, (int) Math.floor(c.z()) - rad);
                w.max = new BlockPos((int) Math.floor(c.x()) + rad, (int) Math.floor(c.y()) + rad, (int) Math.floor(c.z()) + rad);
                w.world = c.world();
            }
            default -> {
                Place p = lib.places().resolve(r.place());
                if (p == null || p.boundsMin() == null || p.boundsMax() == null) return Registered.refused("invalid: " + r.place() + " has no bounds (or no source knows it)");
                w.min = p.boundsMin();
                w.max = p.boundsMax();
                w.world = p.world();
            }
        }
        if (w.world == null) w.world = defaultWorld();
        if (w.world == null) return Registered.refused("invalid: there's no world to watch");
        if (w.min != null) {
            long sections = (long) (Math.floorDiv(w.max.x(), side) - Math.floorDiv(w.min.x(), side) + 1)
                * (Math.floorDiv(w.max.y(), side) - Math.floorDiv(w.min.y(), side) + 1) * (Math.floorDiv(w.max.z(), side) - Math.floorDiv(w.min.z(), side) + 1);
            if (sections > MAX_SECTIONS) return Registered.refused("too_large: a block watch's region is at most " + MAX_SECTIONS + " sections");
            w.positions = new ArrayList<>();
            for (int x = w.min.x(); x <= w.max.x(); x++) for (int y = w.min.y(); y <= w.max.y(); y++) for (int z = w.min.z(); z <= w.max.z(); z++) {
                w.positions.add(new BlockPos(x, y, z));
            }
        }
        String k = key(owner, name);
        if (!near.containsKey(k) && !blocks.containsKey(k)) {
            Registered cap = cap(owner);
            if (cap != null) return cap;
        }
        near.remove(k);
        for (BlockPos p : w.positions) {
            GameFacts.Block b = facts.blockAt(w.world, p.x(), p.y(), p.z());
            if (b != null) w.seen.put(p, b);
            long s = section(p, side);
            if (!w.counters.containsKey(s)) {
                Long c = facts.sectionCounter(w.world, Math.floorDiv(p.x(), side), Math.floorDiv(p.y(), side), Math.floorDiv(p.z(), side));
                w.counters.put(s, c == null ? Long.MIN_VALUE : c);
            }
        }
        blocks.put(k, w);
        ensureJob(w.world);
        return Registered.accepted();
    }

    private Registered cap(String owner) {
        int all = near.size() + blocks.size();
        if (all >= limits.maxWatches()) return Registered.refused("too_many: the server already has " + all + " watches (near_max_watches)");
        String mod = Selectors.modOf(owner);
        int mine = 0;
        for (NearWatch w : near.values()) if (Selectors.modOf(w.owner).equals(mod)) mine++;
        for (BlockWatch w : blocks.values()) if (Selectors.modOf(w.owner).equals(mod)) mine++;
        if (mine >= limits.maxPerMod()) return Registered.refused("too_many: " + mod + " already has " + mine + " watches (near_max_watches_per_mod)");
        return null;
    }

    /** Removes an owner's watches and its scoped owners'. */
    synchronized int removeAll(String owner) {
        int n = 0;
        for (var it = near.values().iterator(); it.hasNext();) {
            NearWatch w = it.next();
            if (w.owner.equals(owner) || w.owner.startsWith(owner + "/")) {
                unfile(w);
                it.remove();
                n++;
            }
        }
        for (var it = blocks.values().iterator(); it.hasNext();) {
            BlockWatch w = it.next();
            if (w.owner.equals(owner) || w.owner.startsWith(owner + "/")) {
                it.remove();
                n++;
            }
        }
        return n;
    }

    /** Every watch, for {@code /deck events}, by owner. */
    public synchronized List<WatchInfo> list() {
        List<WatchInfo> out = new ArrayList<>();
        long now = micros();
        for (NearWatch w : near.values()) out.add(new WatchInfo(w.owner, w.name, "near", w.world, w.inside.size(), now - w.installedAt));
        for (BlockWatch w : blocks.values()) out.add(new WatchInfo(w.owner, w.name, "blocks", w.world, 0, now - w.installedAt));
        out.sort((a, b) -> a.owner().equals(b.owner()) ? a.name().compareTo(b.name()) : a.owner().compareTo(b.owner()));
        return out;
    }

    // ---- the grid -----------------------------------------------------------------------------------------

    /** Resolves a watch's point: a place (with its world and yaw), numbers, or a marker. */
    private void resolve(NearWatch w) {
        w.checksSinceResolve = 0;
        if (w.selector) {
            if (w.world == null) w.world = defaultWorld();
            return;
        }
        String world = w.world != null ? w.world : defaultWorld();
        Spatial.Point p = lib.spatial().point(w.to, Context.of(null), world, "/to");
        if (p.at() == null) {
            w.point = null;
            if (w.world == null) w.world = world;
            return;
        }
        w.point = p.at();
        w.yaw = p.yaw();
        w.world = p.at().world() != null ? p.at().world() : world;
    }

    private void file(NearWatch w) {
        bump(w.world);
        if (w.wide) {
            wide.add(w);
            return;
        }
        double reach = w.radius + w.margin;
        double[] lo, hi;
        if (w.selector) {
            Map<String, Object> box = boxOf(w.regionBox);
            if (box == null) {
                wide.add(w);
                return;
            }
            lo = (double[]) box.get("min");
            hi = (double[]) box.get("max");
        } else {
            if (w.point == null) return;
            lo = new double[] {w.point.x(), w.point.y(), w.point.z()};
            hi = lo.clone();
        }
        for (int cx = cell(lo[0] - reach); cx <= cell(hi[0] + reach); cx++)
            for (int cy = cell(lo[1] - reach); cy <= cell(hi[1] + reach); cy++)
                for (int cz = cell(lo[2] - reach); cz <= cell(hi[2] + reach); cz++) {
                    String c = w.world + "|" + cx + "|" + cy + "|" + cz;
                    grid.computeIfAbsent(c, x -> new HashSet<>()).add(w);
                    w.cells.add(c);
                }
    }

    /** A selector region's bounding box: a box, or a sphere around numbers; null when it can't be told ahead. */
    @SuppressWarnings("unchecked")
    private Map<String, Object> boxOf(Object region) {
        if (!(region instanceof Map<?, ?> raw)) return null;
        Map<String, Object> r = (Map<String, Object>) raw;
        if (r.containsKey("min")) {
            double[] a = Spatial.numbers((List<?>) r.get("min")), b = Spatial.numbers((List<?>) r.get("max"));
            return Map.of("min", new double[] {Math.min(a[0], b[0]), Math.min(a[1], b[1]), Math.min(a[2], b[2])},
                "max", new double[] {Math.max(a[0], b[0]) + 1, Math.max(a[1], b[1]) + 1, Math.max(a[2], b[2]) + 1});
        }
        if (r.get("around") instanceof List<?> c) {
            double[] p = Spatial.numbers(c);
            double rad = Jv.decimal(r.get("radius")).doubleValue();
            return Map.of("min", new double[] {p[0] - rad, p[1] - rad, p[2] - rad}, "max", new double[] {p[0] + rad, p[1] + rad, p[2] + rad});
        }
        return null;
    }

    private void unfile(NearWatch w) {
        bump(w.world);
        wide.remove(w);
        for (String c : w.cells) {
            Set<NearWatch> s = grid.get(c);
            if (s != null) {
                s.remove(w);
                if (s.isEmpty()) grid.remove(c);
            }
        }
        w.cells.clear();
    }

    private void bump(String world) {
        if (world != null) generation.merge(world, 1L, Long::sum);
    }

    private static int cell(double v) {
        return (int) Math.floor(v / CELL);
    }

    private String defaultWorld() {
        List<String> ws = facts.worlds();
        return ws == null || ws.isEmpty() ? null : ws.get(0);
    }

    // ---- checking -----------------------------------------------------------------------------------------

    /**
     * One full check of a world's watches, now (the test harness, and the watch job when it isn't sliced).
     * On the world's thread.
     */
    public void checkNow(String world) {
        check(world, () -> false);
    }

    /** A check of a world, until {@code expired}: each subject is checked whole, so a check can stop between them. */
    synchronized void check(String world, BooleanSupplier expired) {
        long start = micros();
        long gen = generation.getOrDefault(world, 0L) + index.generation();
        for (NearWatch w : near.values()) {
            if (!world.equals(w.world)) continue;
            if (w.selector) continue;
            if (w.point == null || ++w.checksSinceResolve >= RESOLVE_EVERY) {
                Position was = w.point;
                unfile(w);
                resolve(w);
                file(w);
                if (was == null || !was.equals(w.point)) gen = generation.getOrDefault(world, 0L) + index.generation();
            }
        }
        List<String> players = facts.playersIn(world);
        Set<String> present = new HashSet<>();
        if (players != null) {
            for (String s : players) {
                present.add(s);
                checkSubject(world, s, true, gen);
            }
        }
        // Entities watches, and watches of a list of ids: their subjects come from around their point. Each watch keeps
        // its own list of who it tested, so watches that overlap all see the same entity. An entities watch takes
        // players too; the players in a list of ids were tested above. A watch of blocks has no point, so the others in
        // its list are looked up one by one.
        Map<NearWatch, Map<String, Position>> nearby = new java.util.LinkedHashMap<>();
        for (NearWatch w : new ArrayList<>(near.values())) {
            if (!world.equals(w.world) || "players".equals(w.who)) continue;
            if (w.selector) {
                Map<String, Position> mine = nearby.computeIfAbsent(w, k -> new java.util.LinkedHashMap<>());
                for (String id : w.ids) {
                    Position p = present.contains(id) ? null : positionOf(id, world);
                    if (p != null) mine.put(id, p);
                }
                continue;
            }
            if (w.point == null) continue;
            List<GameFacts.Entity> around = facts.entitiesNearPoint(world, w.point.x(), w.point.y(), w.point.z(), w.radius + w.margin);
            if (around == null) continue;
            Map<String, Position> mine = nearby.computeIfAbsent(w, k -> new java.util.LinkedHashMap<>());
            for (GameFacts.Entity e : around) {
                if (e.id() == null) continue;
                if ("ids".equals(w.who) && (!w.ids.contains(e.id()) || present.contains(e.id()))) continue;
                Position p = positionOf(e.id(), world);
                if (p != null) mine.putIfAbsent(e.id(), p);
            }
        }
        // Whoever was inside and isn't here now: gone, logged off, or moved to another world. Before anyone enters, so an
        // entity leaves one watch before it enters the next.
        for (NearWatch w : new ArrayList<>(near.values())) {
            if (!world.equals(w.world)) continue;
            for (String s : new ArrayList<>(w.inside.keySet())) {
                if (!"entities".equals(w.who) && present.contains(s)) continue;
                if (nearby.getOrDefault(w, Map.of()).containsKey(s)) continue;
                Position p = positionOf(s, world);
                if (p != null && !"players".equals(w.who)) {
                    test(w, s, p, true);
                    continue;
                }
                leave(w, s, w.inside.get(s), Double.NaN, reasonGone(s, world));
            }
        }
        nearby.forEach((w, mine) -> mine.forEach((s, p) -> test(w, s, p, false)));
        checkBlocks(world);
        lastPassMicros = micros() - start;
    }

    private String reasonGone(String s, String world) {
        if (Boolean.FALSE.equals(facts.online(s))) return "disconnected";
        String id = facts.subject(s);
        String w = id == null ? null : facts.world(id);
        return w != null && !w.equals(world) ? "left_world" : "gone";
    }

    private Position positionOf(String s, String world) {
        String id = facts.subject(s);
        if (id == null) return null;
        String w = facts.world(id);
        double[] p = facts.position(id);
        if (w == null || p == null || !w.equals(world)) return null;
        return new Position(w, p[0], p[1], p.length > 2 ? p[2] : 0);
    }

    /** A player: skipped when it can't have crossed anything since its last check; else tested against its cell. */
    private void checkSubject(String world, String s, boolean player, long gen) {
        Position p = positionOf(s, world);
        if (p == null) return;
        Note n = notes.get(s);
        if (n != null && n.generation() == gen && n.at().world().equals(world) && Spatial.distance(n.at(), p) < n.slack()
            && clock.getAsLong() < n.until()) return;
        // Watches it's inside are always tested, so leaving one is seen wherever it went; and first, so it leaves one
        // before it enters the next.
        Set<NearWatch> candidates = new java.util.LinkedHashSet<>();
        for (NearWatch w : near.values()) if (w.inside.containsKey(s)) candidates.add(w);
        candidates.addAll(wide);
        Set<NearWatch> inCell = grid.get(world + "|" + cell(p.x()) + "|" + cell(p.y()) + "|" + cell(p.z()));
        if (inCell != null) candidates.addAll(inCell);
        double slack = edgeOfCell(p);
        boolean lookAgain = false;
        for (NearWatch w : candidates) {
            if (!world.equals(w.world) || !"players".equals(w.who) && !("ids".equals(w.who) && w.ids.contains(s))) continue;
            double edge = test(w, s, p, true);
            slack = Math.min(slack, edge);
            lookAgain |= w.selector || w.filter != null && w.inside.containsKey(s);
        }
        long until = lookAgain ? clock.getAsLong() + Math.min(LOOK_AGAIN_MICROS, index.rebuildMicros()) : Long.MAX_VALUE;
        notes.put(s, new Note(p, Math.max(0, slack), gen, until));
    }

    private static double edgeOfCell(Position p) {
        double best = Double.MAX_VALUE;
        for (double v : new double[] {p.x(), p.y(), p.z()}) {
            double in = v - Math.floor(v / CELL) * CELL;
            best = Math.min(best, Math.min(in, CELL - in));
        }
        return best;
    }

    /**
     * Tests one subject against one watch: enter at the radius, leave past radius and margin. Returns how far it
     * may move before this watch can change for it (0 when it can't tell).
     */
    private double test(NearWatch w, String s, Position p, boolean player) {
        boolean wasInside = w.inside.containsKey(s);
        if (w.filter != null) {
            Evaluation f = lib.evaluateParsed(w.filter, "/filter", Context.of(s));
            if (f.answer() == Answer.UNKNOWN) return 0;
            if (f.answer() == Answer.FALSE) {
                if (wasInside) leave(w, s, p, Double.NaN, "moved");
                return 0;
            }
        }
        double d;
        Object to;
        if (w.selector) {
            List<BlockPos> sure = new ArrayList<>();
            BlockIndex.Nearby nb = index.nearby(w.to, p, w.radius + w.margin, Context.of(s), "/to", sure, (int) Math.min(Integer.MAX_VALUE, w.min));
            if (sure.size() < w.min) {
                if (nb.unknown() != null || nb.maybe() > 0) return 0;
                d = Double.MAX_VALUE;
                to = null;
            } else {
                BlockPos b = sure.get((int) w.min - 1);
                d = Spatial.distance(b.centre(p.world()), p);
                to = List.of((long) b.x(), (long) b.y(), (long) b.z());
            }
        } else {
            if (w.point == null) return 0;
            d = Spatial.distance(p, w.point);
            to = Places.isReference(w.to) || w.to instanceof Map<?, ?> ? w.to : List.of(w.point.x(), w.point.y(), w.point.z());
        }
        if (!wasInside && d <= w.radius) {
            w.inside.put(s, p);
            emit(w, "core.near_enter", s, p, to, d, null);
            return (w.radius + w.margin) - d;
        }
        if (wasInside && d > w.radius + w.margin) {
            leave(w, s, p, d, "moved");
            return d == Double.MAX_VALUE ? w.margin : d - w.radius;
        }
        if (wasInside) {
            w.inside.put(s, p);
            return (w.radius + w.margin) - d;
        }
        // No such block within radius and margin: the nearest may be just past that, so only the margin is free.
        return d == Double.MAX_VALUE ? w.margin : d - w.radius;
    }

    private void leave(NearWatch w, String s, Position p, double d, String reason) {
        w.inside.remove(s);
        Object to = w.point == null ? w.to : Places.isReference(w.to) ? w.to : List.of(w.point.x(), w.point.y(), w.point.z());
        emit(w, "core.near_leave", s, p, to, d, reason);
        notes.remove(s);
    }

    private void emit(NearWatch w, String type, String s, Position p, Object to, double d, String reason) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("watch", Map.of("owner", w.owner, "name", w.name));
        payload.put("subject", s);
        payload.put("is_player", !Boolean.FALSE.equals(facts.isPlayer(s)));
        payload.put("position", p == null ? List.of() : List.of(p.x(), p.y(), p.z()));
        payload.put("to", to == null ? "" : to);
        payload.put("distance", Double.isNaN(d) || d == Double.MAX_VALUE ? -1 : Math.round(d * 1000) / 1000.0);
        if (reason != null) payload.put("reason", reason);
        if (emitter != null) emitter.emit(type, payload, w.world, w.owner);
    }

    private static long section(BlockPos p, int side) {
        long sx = Math.floorDiv(p.x(), side), sy = Math.floorDiv(p.y(), side), sz = Math.floorDiv(p.z(), side);
        return (sx & 0x1FFFFF) << 42 | (sy & 0x1FFFFF) << 21 | (sz & 0x1FFFFF);
    }

    /** Block watches: only sections whose change counter moved are read again. */
    private void checkBlocks(String world) {
        int side = facts.sectionSize();
        for (BlockWatch w : blocks.values()) {
            if (!world.equals(w.world)) continue;
            Map<Long, Long> now = new HashMap<>();
            for (BlockPos p : w.positions) {
                long s = section(p, side);
                Long c = now.get(s);
                if (c == null) {
                    Long got = facts.sectionCounter(world, Math.floorDiv(p.x(), side), Math.floorDiv(p.y(), side), Math.floorDiv(p.z(), side));
                    c = got == null ? Long.MIN_VALUE : got;
                    now.put(s, c);
                }
                if (c == Long.MIN_VALUE || c.equals(w.counters.get(s))) continue;
                GameFacts.Block after = facts.blockAt(world, p.x(), p.y(), p.z());
                if (after == null) continue;
                GameFacts.Block before = w.seen.put(p, after);
                if (before != null && !before.equals(after)) {
                    Map<String, Object> payload = new LinkedHashMap<>();
                    payload.put("watch", Map.of("owner", w.owner, "name", w.name));
                    payload.put("position", List.of((long) p.x(), (long) p.y(), (long) p.z()));
                    payload.put("before", describe(before));
                    payload.put("after", describe(after));
                    if (emitter != null) emitter.emit("core.block_changed", payload, world, w.owner);
                }
            }
            for (Map.Entry<Long, Long> e : now.entrySet()) {
                if (e.getValue() != Long.MIN_VALUE) w.counters.put(e.getKey(), e.getValue());
            }
        }
    }

    private Map<String, Object> describe(GameFacts.Block b) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", b.id());
        m.put("state", b.state());
        Map<String, Object> rot = new TreeMap<>();
        for (String axis : facts.rotationAxes()) {
            rot.put(axis, (long) (axis.equals("pitch") ? b.pitch() : axis.equals("roll") ? b.roll() : b.yaw()));
        }
        m.put("rotation", rot);
        return m;
    }

    /** A player left: if it was inside any watch, it gets {@code core.near_leave} at once, with the reason. */
    public synchronized void subjectLeft(String subject, String reason) {
        for (NearWatch w : near.values()) {
            if (w.inside.containsKey(subject)) leave(w, subject, w.inside.get(subject), Double.NaN, reason);
        }
        notes.remove(subject);
    }

    // ---- jobs ---------------------------------------------------------------------------------------------

    /** Makes sure a world's watch job runs: one interactive job, a check every {@code near_check_ticks}. */
    private void ensureJob(String world) {
        if (work == null || world == null) return;
        JobHandle h = watchJobs.get(world);
        if (h != null && !h.state().finished()) return;
        Submitted s = work.submit(new JobSpec(workOwner, "near and block watches (" + world + ")", Priority.INTERACTIVE, world, null), slice -> watchStep(world, slice));
        if (s.ok()) watchJobs.put(world, s.handle());
        else warn.accept("[Blocks] Can't start the watch job for " + world + ": " + s.message());
    }

    private Step watchStep(String world, Slice slice) {
        int every = Math.max(1, Math.min(30, limits.checkTicks()));
        int n = sinceCheck.merge(world, 1, Integer::sum);
        if (n < every) return Step.CONTINUE;
        sinceCheck.put(world, 0);
        check(world, slice::expired);
        synchronized (this) {
            boolean any = false;
            for (NearWatch w : near.values()) any |= world.equals(w.world);
            for (BlockWatch w : blocks.values()) any |= world.equals(w.world);
            if (!any) {
                watchJobs.remove(world);
                return Step.done(null);
            }
        }
        return Step.CONTINUE;
    }

    /** The index has sections to build: make sure each such world's normal-class job runs. */
    private void indexWanted() {
        if (work == null) return;
        for (String world : facts.worlds()) {
            if (!index.hasWork(world)) continue;
            JobHandle h = indexJobs.get(world);
            if (h != null && !h.state().finished()) continue;
            Submitted s = work.submit(new JobSpec(workOwner, "block index (" + world + ")", Priority.NORMAL, world, null),
                slice -> index.pump(world, slice::expired) ? Step.CONTINUE : Step.done(null));
            if (s.ok()) indexJobs.put(world, s.handle());
        }
    }

    /** Builds a world's index now, to the end (the test harness). */
    public void indexNow(String world) {
        while (index.pump(world, () -> false)) {
            // keep going
        }
    }

    // ---- find ---------------------------------------------------------------------------------------------

    @SuppressWarnings("unchecked")
    JobHandle find(String owner, String selector, Region region, int limit, Priority priority) {
        if (work == null || region == null || selector == null || limit < 1) return null;
        Object sel = Selectors.NAME.matcher(selector).matches() ? selector : Jv.parse(selector);
        int side = facts.sectionSize();
        BlockPos lo, hi;
        String world;
        Position centre = null;
        switch (region.kind()) {
            case BOX -> {
                lo = region.min();
                hi = region.max();
                world = region.world();
            }
            case AROUND -> {
                centre = region.around();
                int r = (int) Math.ceil(region.radius());
                lo = new BlockPos((int) Math.floor(centre.x()) - r, (int) Math.floor(centre.y()) - r, (int) Math.floor(centre.z()) - r);
                hi = new BlockPos((int) Math.floor(centre.x()) + r, (int) Math.floor(centre.y()) + r, (int) Math.floor(centre.z()) + r);
                world = centre.world();
            }
            case PLACE -> {
                Place p = lib.places().resolve(region.place());
                if (p == null || p.boundsMin() == null) return null;
                lo = p.boundsMin();
                hi = p.boundsMax();
                world = p.world();
                centre = new Position(world, p.x(), p.y(), p.z());
            }
            default -> {
                return null;
            }
        }
        BlockPos min = new BlockPos(Math.min(lo.x(), hi.x()), Math.max(facts.minY(), Math.min(lo.y(), hi.y())), Math.min(lo.z(), hi.z()));
        BlockPos max = new BlockPos(Math.max(lo.x(), hi.x()), Math.min(facts.maxY(), Math.max(lo.y(), hi.y())), Math.max(lo.z(), hi.z()));
        List<int[]> sections = new ArrayList<>();
        for (int sx = Math.floorDiv(min.x(), side); sx <= Math.floorDiv(max.x(), side); sx++)
            for (int sy = Math.floorDiv(min.y(), side); sy <= Math.floorDiv(max.y(), side); sy++)
                for (int sz = Math.floorDiv(min.z(), side); sz <= Math.floorDiv(max.z(), side); sz++) sections.add(new int[] {sx, sy, sz});
        if (sections.size() > MAX_SECTIONS) {
            warn.accept(owner + ": find refused: a region of " + sections.size() + " sections, over " + MAX_SECTIONS);
            return null;
        }
        Position c = centre;
        String w = world == null ? defaultWorld() : world;
        double radius = region.kind() == Region.Kind.AROUND ? region.radius() : Double.MAX_VALUE;
        int[] at = {0, 0};
        int[] skipped = {0};
        List<BlockPos> found = new ArrayList<>();
        Priority pr = priority == Priority.NORMAL ? Priority.NORMAL : Priority.BACKGROUND;
        Submitted s = work.submit(new JobSpec(owner, "find blocks", pr, w, null), slice -> {
            while (at[0] < sections.size() && !slice.expired()) {
                int[] sec = sections.get(at[0]);
                if (at[1] == 0 && facts.sectionCounter(w, sec[0], sec[1], sec[2]) == null) {
                    skipped[0]++;
                    at[0]++;
                    continue;
                }
                int total = side * side * side;
                while (at[1] < total && !slice.expired()) {
                    int local = at[1]++;
                    BlockPos p = new BlockPos(sec[0] * side + local % side, sec[1] * side + (local / side) % side, sec[2] * side + local / (side * side));
                    if (p.x() < min.x() || p.x() > max.x() || p.y() < min.y() || p.y() > max.y() || p.z() < min.z() || p.z() > max.z()) continue;
                    if (c != null && radius != Double.MAX_VALUE && Spatial.distance(p.centre(w), c) > radius) continue;
                    if (lib.spatial().matches(sel, w, p, null, Context.of(null), "").answer() == Answer.TRUE) found.add(p);
                }
                if (at[1] >= total) {
                    at[0]++;
                    at[1] = 0;
                }
            }
            if (at[0] < sections.size()) return Step.CONTINUE;
            if (c != null) found.sort((a, b) -> Double.compare(Spatial.distance(a.centre(w), c), Spatial.distance(b.centre(w), c)));
            return Step.done(new Found(w, found.subList(0, Math.min(limit, found.size())), skipped[0]));
        });
        if (!s.ok()) {
            warn.accept(owner + ": find refused by the work slicer: " + s.message());
            return null;
        }
        return s.handle();
    }
}
