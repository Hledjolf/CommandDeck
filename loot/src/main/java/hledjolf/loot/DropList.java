package hledjolf.loot;

import hledjolf.loot.api.ItemCount;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.DoubleSupplier;
import java.util.function.Function;

/**
 * Drop lists in the core's neutral shape, and the game's rules for rolling them:
 * <ul>
 *   <li>{@code single}: one stack of {@code item}, its count uniform in {@code min..max} (default 1 and 1);</li>
 *   <li>{@code multiple}: {@code round_half_up(uniform(min_count, max_count))} passes; on each pass every child is
 *       included when its {@code weight} (a percent, default 100) is at least {@code r x 100};</li>
 *   <li>{@code choice}: a uniform count of rolls in {@code rolls_min..rolls_max}; each picks one child by relative
 *       {@code weight};</li>
 *   <li>{@code list}: rolls the list {@code list}. Within one roll a list is expanded at most once (as the game does: a
 *       second reference in the same roll gives nothing, so a cycle ends);</li>
 *   <li>{@code empty}: nothing.</li>
 * </ul>
 * The random numbers ({@code r}, uniform in [0, 1)) are taken depth first, and a choice that can only be one thing
 * (a count range of one value, a weight of 100 or more in a {@code multiple}, a {@code choice} with one child that can
 * be picked) takes none.
 */
public final class DropList {
    private DropList() {}

    static final String ID = "^[a-z][a-z0-9_]*:.+$";
    private static final int MAX_DEPTH = 32;
    private static final int MAX_COUNT = 10_000;

    /** One container of a list. {@code weight}: its weight as a child (100 when not given). */
    public sealed interface Node permits Single, Multiple, Choice, Ref, Empty {
        double weight();
    }

    public record Single(String item, int min, int max, double weight) implements Node {}

    public record Multiple(List<Node> children, int minCount, int maxCount, double weight) implements Node {}

    public record Choice(List<Node> children, int rollsMin, int rollsMax, double weight) implements Node {}

    public record Ref(String list, double weight) implements Node {}

    public record Empty(double weight) implements Node {}

    /** A list that isn't in the neutral shape: where, and why. */
    public static final class Invalid extends Exception {
        private static final long serialVersionUID = 1L;
        final String pointer;

        Invalid(String pointer, String message) {
            super(message);
            this.pointer = pointer;
        }

        public String pointer() {
            return pointer;
        }

        @Override
        public String toString() {
            return (pointer.isEmpty() ? "" : pointer + ": ") + getMessage();
        }
    }

    // ---- reading ------------------------------------------------------------------------------------------------

    /** Reads a parsed list document. */
    public static Node read(Object v) throws Invalid {
        return read(v, "", 0);
    }

    @SuppressWarnings("unchecked")
    private static Node read(Object v, String at, int depth) throws Invalid {
        if (depth > MAX_DEPTH) throw new Invalid(at, "nested more than " + MAX_DEPTH + " deep");
        if (!(v instanceof Map<?, ?> raw)) throw new Invalid(at, "should be an object");
        Map<String, Object> m = (Map<String, Object>) raw;
        if (!(m.get("type") instanceof String type)) throw new Invalid(at + "/type", "is required: single, multiple, choice, list or empty");
        double weight = 100;
        if (m.containsKey("weight")) {
            if (!(m.get("weight") instanceof Number n) || n.doubleValue() < 0 || !Double.isFinite(n.doubleValue())) {
                throw new Invalid(at + "/weight", "should be a number, 0 or more");
            }
            weight = n.doubleValue();
        }
        switch (type) {
            case "single": {
                only(m, at, "type", "weight", "item", "min", "max");
                if (!(m.get("item") instanceof String item) || !item.matches(ID)) throw new Invalid(at + "/item", "should be a namespaced item id");
                int min = count(m, "min", 1, at), max = count(m, "max", 1, at);
                if (min > max) throw new Invalid(at + "/max", "should be at least min");
                return new Single(item, min, max, weight);
            }
            case "multiple":
            case "choice": {
                boolean multiple = type.equals("multiple");
                String lo = multiple ? "min_count" : "rolls_min", hi = multiple ? "max_count" : "rolls_max";
                only(m, at, "type", "weight", "children", lo, hi);
                if (!(m.get("children") instanceof List<?> kids)) throw new Invalid(at + "/children", "is required: a list of containers");
                List<Node> children = new ArrayList<>();
                for (int i = 0; i < kids.size(); i++) children.add(read(kids.get(i), at + "/children/" + i, depth + 1));
                int a = count(m, lo, 1, at), b = count(m, hi, 1, at);
                if (a > b) throw new Invalid(at + "/" + hi, "should be at least " + lo);
                return multiple ? new Multiple(List.copyOf(children), a, b, weight) : new Choice(List.copyOf(children), a, b, weight);
            }
            case "list": {
                only(m, at, "type", "weight", "list");
                if (!(m.get("list") instanceof String id) || !id.matches(ID)) throw new Invalid(at + "/list", "should be a namespaced drop list id");
                return new Ref(id, weight);
            }
            case "empty":
                only(m, at, "type", "weight");
                return new Empty(weight);
            default:
                throw new Invalid(at + "/type", "should be single, multiple, choice, list or empty");
        }
    }

    private static void only(Map<String, Object> m, String at, String... fields) throws Invalid {
        Set<String> ok = Set.of(fields);
        for (String k : m.keySet()) if (!ok.contains(k)) throw new Invalid(at + "/" + k, "isn't a field of this container");
    }

    private static int count(Map<String, Object> m, String field, int dflt, String at) throws Invalid {
        if (!m.containsKey(field)) return dflt;
        if (!(m.get(field) instanceof Long n) || n < 0 || n > MAX_COUNT) throw new Invalid(at + "/" + field, "should be a whole number from 0 to " + MAX_COUNT);
        return n.intValue();
    }

    // ---- rolling ------------------------------------------------------------------------------------------------

    /**
     * Rolls a list, as the game rolls its own, appending the stacks to {@code out}. {@code lists} finds a list by id
     * (null for none). Each call is one roll: a list is expanded at most once in it.
     */
    public static void roll(Node n, Function<String, Node> lists, DoubleSupplier random, List<ItemCount> out) {
        roll(n, lists, random, new HashSet<>(), out);
    }

    /** Rolls the list with this id (nothing when there's no such list). */
    public static void roll(String listId, Function<String, Node> lists, DoubleSupplier random, List<ItemCount> out) {
        roll(new Ref(listId, 100), lists, random, new HashSet<>(), out);
    }

    private static void roll(Node n, Function<String, Node> lists, DoubleSupplier random, Set<String> expanded, List<ItemCount> out) {
        if (n instanceof Single s) {
            long c = uniform(s.min(), s.max(), random);
            if (c > 0) out.add(new ItemCount(s.item(), c));
        } else if (n instanceof Multiple m) {
            long passes = m.minCount() == m.maxCount() ? m.minCount()
                : Curve.roundHalfUp(random.getAsDouble() * (m.maxCount() - m.minCount()) + m.minCount());
            for (long p = 0; p < passes; p++) {
                for (Node k : m.children()) {
                    if (k.weight() <= 0) continue;
                    if (k.weight() >= 100 || k.weight() >= random.getAsDouble() * 100) roll(k, lists, random, expanded, out);
                }
            }
        } else if (n instanceof Choice c) {
            long rolls = uniform(c.rollsMin(), c.rollsMax(), random);
            List<Node> can = new ArrayList<>();
            double total = 0;
            for (Node k : c.children()) {
                if (k.weight() > 0) {
                    can.add(k);
                    total += k.weight();
                }
            }
            for (long i = 0; i < rolls && !can.isEmpty(); i++) {
                Node pick = can.get(can.size() - 1);
                if (can.size() > 1) {
                    double target = random.getAsDouble() * total, sum = 0;
                    for (Node k : can) {
                        sum += k.weight();
                        if (target < sum) {
                            pick = k;
                            break;
                        }
                    }
                }
                roll(pick, lists, random, expanded, out);
            }
        } else if (n instanceof Ref r) {
            if (!expanded.add(r.list())) return;
            Node target = lists.apply(r.list());
            if (target != null) roll(target, lists, random, expanded, out);
        }
    }

    /** Every item a list names itself, in order (not those of the lists it rolls). */
    static Set<String> items(Node n) {
        Set<String> out = new java.util.LinkedHashSet<>();
        items(n, out);
        return out;
    }

    private static void items(Node n, Set<String> out) {
        if (n instanceof Single s) out.add(s.item());
        else if (n instanceof Multiple m) m.children().forEach(c -> items(c, out));
        else if (n instanceof Choice c) c.children().forEach(k -> items(k, out));
    }

    /** A whole number uniform in {@code min..max}; no number taken when there's one value. */
    static long uniform(int min, int max, DoubleSupplier random) {
        if (min >= max) return min;
        long v = min + (long) Math.floor(random.getAsDouble() * (max - min + 1));
        return Math.min(v, max);
    }

    // ---- odds ---------------------------------------------------------------------------------------------------

    /**
     * One item's odds for one roll of a container: {@code q} the chance of none, the mean count, and the fewest and
     * most.
     */
    public record Stat(double q, double mean, long lo, long hi) {
        static final Stat NONE = new Stat(1, 0, 0, 0);

        double chance() {
            return 1 - q;
        }
    }

    /**
     * Exact per-item odds of one roll, as the reference's offline drop tables compute them. A list referred to again
     * below itself gives nothing (a cycle). A list referred to twice side by side is counted for both, so such lists
     * read a little high: the game expands it only once.
     */
    public static Map<String, Stat> odds(Node n, Function<String, Node> lists) {
        return odds(n, lists, new HashSet<>());
    }

    public static Map<String, Stat> odds(String listId, Function<String, Node> lists) {
        return odds(new Ref(listId, 100), lists, new HashSet<>());
    }

    private static Map<String, Stat> odds(Node n, Function<String, Node> lists, Set<String> path) {
        if (n instanceof Single s) {
            Map<String, Stat> out = new LinkedHashMap<>();
            out.put(s.item(), uniformStat(s.min(), s.max()));
            return out;
        }
        if (n instanceof Ref r) {
            Node target = lists.apply(r.list());
            if (path.contains(r.list()) || target == null) return new LinkedHashMap<>();
            Set<String> deeper = new HashSet<>(path);
            deeper.add(r.list());
            return odds(target, lists, deeper);
        }
        Map<Long, Double> counts;
        Map<String, Stat> per;
        if (n instanceof Multiple m) {
            List<Map.Entry<Double, Map<String, Stat>>> parts = new ArrayList<>();
            for (Node k : m.children()) parts.add(Map.entry(Math.min(Math.max(k.weight() / 100, 0.0), 1.0), odds(k, lists, path)));
            per = combine(parts, true);
            counts = passes(m.minCount(), m.maxCount());
        } else if (n instanceof Choice c) {
            double total = 0;
            for (Node k : c.children()) total += Math.max(k.weight(), 0);
            List<Map.Entry<Double, Map<String, Stat>>> parts = new ArrayList<>();
            if (total > 0) for (Node k : c.children()) parts.add(Map.entry(Math.max(k.weight(), 0) / total, odds(k, lists, path)));
            per = combine(parts, false);
            counts = new LinkedHashMap<>();
            int lo = c.rollsMin(), hi = Math.max(c.rollsMax(), lo);
            for (long k = lo; k <= hi; k++) counts.put(k, 1.0 / (hi - lo + 1));
        } else {
            return new LinkedHashMap<>();
        }
        long fewest = Long.MAX_VALUE, most = 0;
        double meanCount = 0;
        for (Map.Entry<Long, Double> e : counts.entrySet()) {
            fewest = Math.min(fewest, e.getKey());
            most = Math.max(most, e.getKey());
            meanCount += e.getKey() * e.getValue();
        }
        Map<String, Stat> out = new LinkedHashMap<>();
        for (Map.Entry<String, Stat> e : per.entrySet()) {
            Stat s = e.getValue();
            double q = 0;
            for (Map.Entry<Long, Double> c : counts.entrySet()) q += c.getValue() * Math.pow(s.q(), c.getKey());
            out.put(e.getKey(), new Stat(q, meanCount * s.mean(), fewest * s.lo(), most * s.hi()));
        }
        return out;
    }

    static Stat uniformStat(int min, int max) {
        int n = Math.max(max - min + 1, 1);
        return new Stat(min <= 0 ? 1.0 / n : 0.0, min + (n - 1) / 2.0, Math.max(min, 0), min + n - 1L);
    }

    /** round_half_up of a uniform draw in [lo, hi): the chance of each number of passes. */
    static Map<Long, Double> passes(int lo, int hi) {
        Map<Long, Double> out = new LinkedHashMap<>();
        if (hi <= lo) {
            out.put((long) lo, 1.0);
            return out;
        }
        double span = hi - lo;
        out.put((long) lo, 0.5 / span);
        for (long k = lo + 1; k < hi; k++) out.put(k, 1.0 / span);
        out.merge((long) hi, 0.5 / span, Double::sum);
        return out;
    }

    /** The children of one pass ({@code multiple}: each included with its chance) or of one pick ({@code choice}). */
    private static Map<String, Stat> combine(List<Map.Entry<Double, Map<String, Stat>>> parts, boolean independent) {
        Set<String> items = new java.util.LinkedHashSet<>();
        for (Map.Entry<Double, Map<String, Stat>> p : parts) items.addAll(p.getValue().keySet());
        Map<String, Stat> out = new LinkedHashMap<>();
        for (String item : items) {
            double q = independent ? 1 : 0, mean = 0;
            long lo = 0, hi = 0;
            Long pickLo = null;
            for (Map.Entry<Double, Map<String, Stat>> part : parts) {
                double p = part.getKey();
                Stat s = part.getValue().getOrDefault(item, Stat.NONE);
                mean += p * s.mean();
                if (independent) {
                    q *= 1 - p + p * s.q();
                    lo += p >= 1 ? s.lo() : 0;
                    hi += p > 0 ? s.hi() : 0;
                } else {
                    q += p * s.q();
                    if (p > 0) {
                        pickLo = pickLo == null ? s.lo() : Math.min(pickLo, s.lo());
                        hi = Math.max(hi, s.hi());
                    }
                }
            }
            if (!independent) lo = pickLo == null ? 0 : pickLo;
            out.put(item, new Stat(q, mean, lo, hi));
        }
        return out;
    }
}
