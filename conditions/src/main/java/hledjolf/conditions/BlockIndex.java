package hledjolf.conditions;

import hledjolf.conditions.api.Answer;
import hledjolf.conditions.api.BlockPos;
import hledjolf.conditions.api.Context;
import hledjolf.conditions.api.Evaluation;
import hledjolf.conditions.api.Position;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

/**
 * The block index ({@code blocks.md}, "The block index"): for each selector a {@code near} or a near watch uses,
 * the positions in each section of blocks whose type and state fit it. Only sections someone asks about are
 * indexed; an entry nobody reads for {@link #DROP_AFTER_MICROS} goes. An entry is rebuilt when its section's change
 * counter moves, but at most once every {@code block_index_rebuild_ticks}; meanwhile answers come from the last
 * one. Memory is capped in bytes: a list of positions while it holds {@link #LIST_MAX} or fewer, a bitset of the
 * section past that; past the cap, the least recently read entries go first. Building happens in {@link #pump},
 * a slice at a time, on the world's thread.
 */
final class BlockIndex {
    static final int LIST_MAX = 512;
    static final long DROP_AFTER_MICROS = 60_000_000L;
    private static final int ENTRY_OVERHEAD = 64;

    /** A section and the indexable part of one selector (its id, tag and state), as canonical JSON. */
    record Key(String world, int sx, int sy, int sz, String sel) {}

    private static final class Entry {
        long counter = Long.MIN_VALUE;
        long builtTick = Long.MIN_VALUE;
        long readAt;
        boolean ready;
        int[] list = new int[0];
        int size;
        long[] bits;

        int bytes(int side) {
            return ENTRY_OVERHEAD + (bits != null ? side * side * side / 8 : 4 * list.length);
        }

        void add(int local, int side) {
            if (bits != null) {
                bits[local >>> 6] |= 1L << (local & 63);
                size++;
                return;
            }
            if (size == LIST_MAX) {
                bits = new long[(side * side * side + 63) / 64];
                for (int i = 0; i < size; i++) bits[list[i] >>> 6] |= 1L << (list[i] & 63);
                list = new int[0];
                bits[local >>> 6] |= 1L << (local & 63);
                size++;
                return;
            }
            if (size == list.length) list = java.util.Arrays.copyOf(list, Math.max(8, list.length * 2));
            list[size++] = local;
        }

        void positions(List<Integer> out, int side) {
            if (bits == null) {
                for (int i = 0; i < size; i++) out.add(list[i]);
                return;
            }
            for (int w = 0; w < bits.length; w++) {
                long b = bits[w];
                while (b != 0) {
                    int t = Long.numberOfTrailingZeros(b);
                    out.add(w * 64 + t);
                    b &= b - 1;
                }
            }
        }
    }

    /** A build in progress: the next block to read in its section. */
    private static final class Build {
        final Key key;
        final Entry fresh = new Entry();
        int cursor;
        long counter;

        Build(Key key) {
            this.key = key;
        }
    }

    private final Library lib;
    private final GameFacts facts;
    private final LongSupplier micros;
    private final LinkedHashMap<Key, Entry> entries = new LinkedHashMap<>(64, 0.75f, true);
    private final Map<String, Deque<Key>> queues = new LinkedHashMap<>();
    private final Set<Key> queued = new LinkedHashSet<>();
    private final Map<String, Build> building = new LinkedHashMap<>();
    private final Map<String, Long> ticks = new LinkedHashMap<>();
    private final Map<String, Object> parsed = new java.util.HashMap<>();
    private long bytes;
    private volatile long capBytes;
    private volatile int rebuildTicks;
    /** Moves whenever an entry is rebuilt, so near watches know their notes may be stale. */
    private long generation;
    private final Runnable wanted;

    /** {@code wanted}: called when a world has sections to index, so the caller can make sure a job is running. */
    BlockIndex(Library lib, GameFacts facts, LongSupplier micros, int capKb, int rebuildTicks, Runnable wanted) {
        this.lib = lib;
        this.facts = facts;
        this.micros = micros;
        this.capBytes = capKb * 1024L;
        this.rebuildTicks = Math.max(1, rebuildTicks);
        this.wanted = wanted;
    }

    synchronized void limits(int capKb, int rebuild) {
        capBytes = capKb * 1024L;
        rebuildTicks = Math.max(1, rebuild);
        evict();
    }

    synchronized long bytes() {
        return bytes;
    }

    synchronized int size() {
        return entries.size();
    }

    synchronized long generation() {
        return generation;
    }

    /** A world's tick moved (the index job's step). */
    synchronized void tick(String world) {
        ticks.merge(world, 1L, Long::sum);
    }

    synchronized boolean hasWork(String world) {
        Deque<Key> q = queues.get(world);
        return building.containsKey(world) || (q != null && !q.isEmpty());
    }

    // ---- answering ----------------------------------------------------------------------------------------

    /** A selector's top-level items, names resolved: each must name its blocks with id or tag to be indexed. */
    @SuppressWarnings("unchecked")
    List<Map<String, Object>> items(Object sel, int depth) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (depth > 16) return out;
        if (sel instanceof String name) {
            Selectors.Named n = lib.selectors().get(name);
            if (n != null) out.addAll(items(n.selector(), depth + 1));
        } else if (sel instanceof List<?> l) {
            for (Object o : l) out.addAll(items(o, depth + 1));
        } else if (sel instanceof Map<?, ?> m) {
            out.add((Map<String, Object>) m);
        }
        return out;
    }

    /** The part of a selector the index keeps: id, tag and state. */
    static String indexable(Map<String, Object> item) {
        Map<String, Object> k = new java.util.TreeMap<>();
        for (String f : List.of("id", "tag", "state")) {
            if (item.containsKey(f)) k.put(f, item.get(f));
        }
        return Jv.write(k);
    }

    /**
     * {@code near} with a selector: at least {@code min} matching blocks within {@code radius} of {@code from}.
     * UNKNOWN while the sections around aren't indexed yet ("still indexing"), or aren't loaded.
     */
    Evaluation near(Object sel, Position from, double radius, long min, Context ctx, String at) {
        List<BlockPos> sure = new ArrayList<>();
        Nearby n = nearby(sel, from, radius, ctx, at, sure, (int) Math.min(Integer.MAX_VALUE, min));
        if (sure.size() >= min) return Evaluation.of(true);
        if (n.unknown != null) return n.unknown;
        if (n.maybe > 0 && sure.size() + n.maybe >= min) return Evaluation.unknown(at + ": " + n.maybe + " blocks nearby might or might not match");
        return Evaluation.of(false);
    }

    /** What {@link #nearby} found besides the sure matches: blocks that might match, and why it couldn't finish. */
    record Nearby(int maybe, Evaluation unknown) {}

    /**
     * The blocks within {@code radius} of {@code from} the selector matches, nearest first, into {@code sure}
     * (stopping at {@code enough}, 0 for all).
     */
    Nearby nearby(Object sel, Position from, double radius, Context ctx, String at, List<BlockPos> sure, int enough) {
        List<Map<String, Object>> items = items(sel, 0);
        if (items.isEmpty()) return new Nearby(0, Evaluation.unknown(at + ": no selector to look for"));
        int side = facts.sectionSize();
        String world = from.world();
        int x0 = (int) Math.floor((from.x() - radius) / side), x1 = (int) Math.floor((from.x() + radius) / side);
        int y0 = (int) Math.floor((Math.max(facts.minY(), from.y() - radius)) / side), y1 = (int) Math.floor((Math.min(facts.maxY(), from.y() + radius)) / side);
        int z0 = (int) Math.floor((from.z() - radius) / side), z1 = (int) Math.floor((from.z() + radius) / side);
        Evaluation unknown = null;
        int maybe = 0;
        List<BlockPos> candidates = new ArrayList<>();
        for (Map<String, Object> item : items) {
            String key = indexable(item);
            for (int sx = x0; sx <= x1; sx++) for (int sy = y0; sy <= y1; sy++) for (int sz = z0; sz <= z1; sz++) {
                if (!sectionTouches(sx, sy, sz, side, from, radius)) continue;
                List<Integer> locals = read(new Key(world, sx, sy, sz, key));
                if (locals == null) {
                    if (unknown == null) {
                        unknown = Evaluation.unknown(at + ": still indexing"
                            + (facts.sectionCounter(world, sx, sy, sz) == null ? " (a section nearby isn't loaded)" : ""));
                    }
                    continue;
                }
                for (int local : locals) {
                    BlockPos p = new BlockPos(sx * side + local % side, sy * side + (local / side) % side, sz * side + local / (side * side));
                    if (Spatial.distance(p.centre(world), from) <= radius) candidates.add(p);
                }
            }
        }
        candidates.sort((a, b) -> Double.compare(Spatial.distance(a.centre(world), from), Spatial.distance(b.centre(world), from)));
        Set<BlockPos> seen = new java.util.HashSet<>();
        for (BlockPos p : candidates) {
            if (!seen.add(p)) continue;
            Evaluation e = lib.spatial().matches(sel, world, p, null, ctx, at);
            if (e.answer() == Answer.TRUE) {
                sure.add(p);
                if (enough > 0 && sure.size() >= enough) break;
            } else if (e.answer() == Answer.UNKNOWN) {
                maybe++;
            }
        }
        return new Nearby(maybe, unknown);
    }

    private static boolean sectionTouches(int sx, int sy, int sz, int side, Position c, double r) {
        double dx = Math.max(0, Math.max(sx * side - c.x(), c.x() - (sx + 1) * side));
        double dy = Math.max(0, Math.max(sy * side - c.y(), c.y() - (sy + 1) * side));
        double dz = Math.max(0, Math.max(sz * side - c.z(), c.z() - (sz + 1) * side));
        return dx * dx + dy * dy + dz * dz <= r * r;
    }

    /**
     * An entry's positions (local indices), or null when it isn't built yet: it's queued. A built entry whose
     * section changed is queued for a rebuild (no sooner than {@code block_index_rebuild_ticks} after the last),
     * and answers meanwhile.
     */
    private synchronized List<Integer> read(Key k) {
        Entry e = entries.get(k);
        long now = micros.getAsLong();
        if (e == null || !e.ready) {
            request(k);
            return null;
        }
        e.readAt = now;
        Long c = facts.sectionCounter(k.world(), k.sx(), k.sy(), k.sz());
        long tick = ticks.getOrDefault(k.world(), 0L);
        if (c != null && c != e.counter && tick - e.builtTick >= rebuildTicks) request(k);
        List<Integer> out = new ArrayList<>(e.size);
        e.positions(out, facts.sectionSize());
        return out;
    }

    private void request(Key k) {
        if (!queued.add(k)) return;
        queues.computeIfAbsent(k.world(), w -> new ArrayDeque<>()).add(k);
        if (wanted != null) wanted.run();
    }

    // ---- building -----------------------------------------------------------------------------------------

    /** Builds a world's queued entries until {@code expired}; returns whether any remain. On the world's thread. */
    boolean pump(String world, BooleanSupplier expired) {
        int side = facts.sectionSize();
        int total = side * side * side;
        while (!expired.getAsBoolean()) {
            Build b;
            synchronized (this) {
                b = building.get(world);
                if (b == null) {
                    Deque<Key> q = queues.get(world);
                    Key k = q == null ? null : q.poll();
                    if (k == null) {
                        sweep();
                        return false;
                    }
                    queued.remove(k);
                    b = new Build(k);
                    Long c = facts.sectionCounter(world, k.sx(), k.sy(), k.sz());
                    if (c == null) continue;
                    b.counter = c;
                    Set<String> palette = facts.sectionTypes(world, k.sx(), k.sy(), k.sz());
                    if (palette != null && !anyFits(palette, k.sel())) {
                        finish(b);
                        continue;
                    }
                    building.put(world, b);
                }
            }
            Map<String, Object> item = item(b.key.sel());
            int x0 = b.key.sx() * side, y0 = b.key.sy() * side, z0 = b.key.sz() * side;
            int n = 0;
            while (b.cursor < total) {
                int local = b.cursor++;
                int y = y0 + (local / side) % side;
                if (y >= facts.minY() && y <= facts.maxY()) {
                    GameFacts.Block blk = facts.blockAt(world, x0 + local % side, y, z0 + local / (side * side));
                    if (blk == null) {
                        // Unloaded meanwhile: give up on this one; it's asked for again when wanted.
                        b.cursor = Integer.MAX_VALUE;
                        break;
                    }
                    if (fits(item, blk)) b.fresh.add(local, side);
                }
                if (++n % 256 == 0 && expired.getAsBoolean()) break;
            }
            if (b.cursor >= total) {
                synchronized (this) {
                    building.remove(world);
                    if (b.cursor != Integer.MAX_VALUE) finish(b);
                }
            }
        }
        synchronized (this) {
            return hasWork(world);
        }
    }

    private void finish(Build b) {
        Entry old = entries.remove(b.key);
        if (old != null) bytes -= old.bytes(facts.sectionSize());
        Entry e = b.fresh;
        e.counter = b.counter;
        e.builtTick = ticks.getOrDefault(b.key.world(), 0L);
        e.readAt = old != null ? old.readAt : micros.getAsLong();
        e.ready = true;
        entries.put(b.key, e);
        bytes += e.bytes(facts.sectionSize());
        generation++;
        evict();
    }

    /** Least recently read first, past the cap; and entries nobody read for a minute. */
    private void evict() {
        Iterator<Map.Entry<Key, Entry>> it = entries.entrySet().iterator();
        while (bytes > capBytes && it.hasNext()) {
            Map.Entry<Key, Entry> x = it.next();
            bytes -= x.getValue().bytes(facts.sectionSize());
            it.remove();
        }
    }

    private void sweep() {
        long now = micros.getAsLong();
        Iterator<Map.Entry<Key, Entry>> it = entries.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Key, Entry> x = it.next();
            if (now - x.getValue().readAt >= DROP_AFTER_MICROS) {
                bytes -= x.getValue().bytes(facts.sectionSize());
                it.remove();
            }
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> item(String key) {
        return (Map<String, Object>) parsed.computeIfAbsent(key, Jv::parse);
    }

    /** Whether a block's type and state fit an item's id, tag and state. A tag with no entry for the type counts, so the full match decides. */
    private boolean fits(Map<String, Object> item, GameFacts.Block b) {
        // A block bigger than one is counted once, at its origin.
        if (b.filler()) return false;
        if (item.containsKey("state") && !Spatial.strings(item.get("state")).contains(b.state())) return false;
        return typeFits(item, b.id());
    }

    private boolean typeFits(Map<String, Object> item, String id) {
        if (!item.containsKey("id") && !item.containsKey("tag")) return true;
        if (Spatial.strings(item.get("id")).contains(id)) return true;
        for (String tag : Spatial.strings(item.get("tag"))) {
            if (!Boolean.FALSE.equals(lib.registries().matches("block_tag", id, tag))) return true;
        }
        return false;
    }

    private boolean anyFits(Set<String> palette, String key) {
        Map<String, Object> item = item(key);
        for (String id : palette) {
            if (typeFits(item, id)) return true;
        }
        return false;
    }
}
