package hledjolf.loot;

import hledjolf.conditions.Library;
import hledjolf.conditions.api.Problem;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * One loot rule, read and checked against the rule format: its kind, sources, items, {@code when}, priority,
 * {@code unique}, and the kind's own fields.
 */
public final class Rule {
    public enum Kind { GATE, SCALE, ADD, SWAP }

    public enum Axis { QUANTITY, EXTRA_ROLL }

    final String owner;
    final String name;
    final String key;
    final Kind kind;
    final int priority;
    final boolean unique;
    final Object when;
    // sources
    final Object blockSelector;
    final Set<String> blockRoutes;
    final boolean hasBlocks;
    final Object containerSelector;
    final boolean hasContainers;
    final List<String> mobIds;
    final List<String> mobTags;
    final boolean hasMobs;
    final List<String> lists;
    // items
    final List<String> itemIds;
    final List<String> itemTags;
    final boolean hasItems;
    // scale
    final Axis axis;
    final double value;
    // add, and swap's list
    final String list;
    final String item;
    final int countMin;
    final int countMax;
    final boolean hasCount;
    final double chance;
    // swap's "to"
    final String toItem;
    final String toList;
    /** The rule's JSON, canonical (keys sorted, no spaces), for the fingerprint. */
    final String canonical;

    /** Within a step: priority, highest first, then owner id, then rule name. */
    static final Comparator<Rule> ORDER = Comparator.comparingInt((Rule r) -> -r.priority).thenComparing(r -> r.owner).thenComparing(r -> r.name);

    /** A list swap: swap with {@code list} and no {@code items}. */
    boolean isListSwap() {
        return kind == Kind.SWAP && list != null;
    }

    boolean isItemSwap() {
        return kind == Kind.SWAP && list == null;
    }

    /** A rule that isn't in the format: why, beginning with its code and the pointer. */
    public static final class Invalid extends Exception {
        private static final long serialVersionUID = 1L;

        Invalid(String message) {
            super(message);
        }
    }

    static final String ID = DropList.ID;
    private static final Set<String> COMMON = Set.of("kind", "sources", "items", "when", "priority", "unique");

    @SuppressWarnings("unchecked")
    private Rule(String owner, String name, Map<String, Object> m, Library lib, Consumer<String> warn) throws Invalid {
        this.owner = owner;
        this.name = name;
        this.key = owner + "/" + name;
        this.canonical = Fingerprint.canonical(m);
        if (!(m.get("kind") instanceof String k)) throw invalid("/kind", "is required: gate, scale, add or swap");
        switch (k) {
            case "gate": kind = Kind.GATE; break;
            case "scale": kind = Kind.SCALE; break;
            case "add": kind = Kind.ADD; break;
            case "swap": kind = Kind.SWAP; break;
            default: throw invalid("/kind", "should be gate, scale, add or swap");
        }
        Set<String> own = switch (kind) {
            case GATE -> Set.of();
            case SCALE -> Set.of("axis", "value");
            case ADD -> Set.of("list", "item", "count", "chance");
            case SWAP -> Set.of("to", "list");
        };
        for (String f : m.keySet()) if (!COMMON.contains(f) && !own.contains(f)) throw invalid("/" + f, "isn't a field of a " + k + " rule");

        // sources
        if (!(m.get("sources") instanceof Map<?, ?> rawSources)) throw invalid("/sources", "is required: an object with blocks, mobs, containers or lists");
        Map<String, Object> sources = (Map<String, Object>) rawSources;
        if (sources.isEmpty()) throw invalid("/sources", "needs at least one source kind");
        for (String f : sources.keySet()) {
            if (!Set.of("blocks", "mobs", "containers", "lists").contains(f)) throw invalid("/sources/" + f, "isn't a source kind (blocks, mobs, containers, lists)");
        }
        hasBlocks = sources.containsKey("blocks");
        Object bs = null;
        Set<String> routes = null;
        if (hasBlocks) {
            Map<String, Object> b = object(sources.get("blocks"), "/sources/blocks");
            for (String f : b.keySet()) if (!Set.of("selector", "route").contains(f)) throw invalid("/sources/blocks/" + f, "isn't a field of blocks");
            bs = selector(b, "/sources/blocks", lib);
            if (b.containsKey("route")) {
                List<String> r = strings(b.get("route"), "/sources/blocks/route", null);
                for (int i = 0; i < r.size(); i++) {
                    if (!hledjolf.loot.api.Source.ROUTES.contains(r.get(i))) throw invalid("/sources/blocks/route/" + i, "should be breaking, soft, harvest, physics or tool");
                }
                routes = Set.copyOf(r);
            }
        }
        blockSelector = bs;
        blockRoutes = routes;
        hasContainers = sources.containsKey("containers");
        Object cs = null;
        if (hasContainers) {
            Map<String, Object> c = object(sources.get("containers"), "/sources/containers");
            for (String f : c.keySet()) if (!f.equals("selector")) throw invalid("/sources/containers/" + f, "isn't a field of containers");
            cs = selector(c, "/sources/containers", lib);
        }
        containerSelector = cs;
        hasMobs = sources.containsKey("mobs");
        List<String> mi = List.of(), mt = List.of();
        if (hasMobs) {
            Map<String, Object> mobs = object(sources.get("mobs"), "/sources/mobs");
            if (mobs.isEmpty()) throw invalid("/sources/mobs", "needs id or tag");
            for (String f : mobs.keySet()) if (!Set.of("id", "tag").contains(f)) throw invalid("/sources/mobs/" + f, "isn't a field of mobs");
            if (mobs.containsKey("id")) mi = strings(mobs.get("id"), "/sources/mobs/id", ID);
            if (mobs.containsKey("tag")) mt = strings(mobs.get("tag"), "/sources/mobs/tag", ID);
        }
        mobIds = mi;
        mobTags = mt;
        lists = sources.containsKey("lists") ? strings(sources.get("lists"), "/sources/lists", ID) : List.of();

        // items
        hasItems = m.containsKey("items");
        List<String> ii = List.of(), it = List.of();
        if (hasItems) {
            Map<String, Object> items = object(m.get("items"), "/items");
            if (items.isEmpty()) throw invalid("/items", "needs id or tag");
            for (String f : items.keySet()) if (!Set.of("id", "tag").contains(f)) throw invalid("/items/" + f, "isn't a field of items");
            if (items.containsKey("id")) ii = strings(items.get("id"), "/items/id", ID);
            if (items.containsKey("tag")) it = strings(items.get("tag"), "/items/tag", ID);
        }
        itemIds = ii;
        itemTags = it;
        if (kind == Kind.GATE && !hasItems) throw invalid("/items", "is required for a gate");

        // when
        when = m.get("when");
        if (m.containsKey("when")) {
            for (Problem p : lib.validateParsed(when, "/when")) {
                // A type or a named selector may be registered after the rule (by a mod that starts later): until then
                // the condition answers UNKNOWN, so a gate stays closed and other rules don't apply.
                if (p.code() == Problem.Code.UNKNOWN_TYPE || p.code() == Problem.Code.UNKNOWN_SELECTOR) {
                    warn.accept(key + ": " + p.pointer() + ": " + p.message() + " (UNKNOWN until it's registered)");
                    continue;
                }
                throw new Invalid(p.code().wire() + ": " + p.pointer() + ": " + p.message());
            }
        }

        priority = m.containsKey("priority") ? (int) whole(m.get("priority"), "/priority", -1000, 1000) : 0;
        if (m.containsKey("unique") && !(m.get("unique") instanceof Boolean)) throw invalid("/unique", "should be true or false");
        unique = Boolean.TRUE.equals(m.get("unique"));

        // scale
        if (kind == Kind.SCALE) {
            if (!(m.get("axis") instanceof String a)) throw invalid("/axis", "is required: quantity or extra_roll");
            axis = switch (a) {
                case "quantity" -> Axis.QUANTITY;
                case "extra_roll" -> Axis.EXTRA_ROLL;
                default -> throw invalid("/axis", "is an unknown axis: quantity or extra_roll");
            };
            if (!m.containsKey("value")) throw invalid("/value", "is required");
            value = number(m.get("value"), "/value", -10, 10, 3);
        } else {
            axis = null;
            value = 0;
        }

        // add, swap
        String l = null, i = null, ti = null, tl = null;
        int cmin = 1, cmax = 1;
        boolean counted = false;
        double ch = 1;
        if (kind == Kind.ADD) {
            boolean hasList = m.containsKey("list"), hasItem = m.containsKey("item");
            if (hasList == hasItem) throw invalid("", "an add rule needs list or item, not both");
            if (hasList) l = id(m.get("list"), "/list");
            else i = id(m.get("item"), "/item");
            if (m.containsKey("count")) {
                int[] c = count(m.get("count"), "/count");
                cmin = c[0];
                cmax = c[1];
                counted = true;
            }
            if (m.containsKey("chance")) ch = number(m.get("chance"), "/chance", 0, 1, 4);
        } else if (kind == Kind.SWAP) {
            boolean hasList = m.containsKey("list"), hasTo = m.containsKey("to");
            if (hasList) {
                if (hasItems || hasTo) throw invalid("", "a list swap gives list alone, without items or to");
                l = id(m.get("list"), "/list");
            } else {
                if (!hasItems || !hasTo) throw invalid("", "a swap needs items and to (swap an item), or list alone (swap the list)");
                Map<String, Object> to = object(m.get("to"), "/to");
                if (to.containsKey("list")) {
                    if (to.size() != 1) throw invalid("/to", "a list to roll in the item's place is list alone");
                    tl = id(to.get("list"), "/to/list");
                } else {
                    if (!to.containsKey("item")) throw invalid("/to", "needs item (with an optional count) or list");
                    for (String f : to.keySet()) if (!Set.of("item", "count").contains(f)) throw invalid("/to/" + f, "isn't a field of to");
                    ti = id(to.get("item"), "/to/item");
                    if (to.containsKey("count")) {
                        int[] c = count(to.get("count"), "/to/count");
                        cmin = c[0];
                        cmax = c[1];
                        counted = true;
                    }
                }
            }
        }
        list = l;
        item = i;
        toItem = ti;
        toList = tl;
        countMin = cmin;
        countMax = cmax;
        hasCount = counted;
        chance = ch;
    }

    /** Reads and checks a parsed rule. */
    @SuppressWarnings("unchecked")
    static Rule read(String owner, String name, Object doc, Library lib, Consumer<String> warn) throws Invalid {
        if (!(doc instanceof Map<?, ?> m)) throw invalid("", "a rule is a JSON object");
        return new Rule(owner, name, (Map<String, Object>) m, lib, warn);
    }

    // ---- reading helpers ----------------------------------------------------------------------------------------

    static Invalid invalid(String pointer, String message) {
        return new Invalid("invalid: " + (pointer.isEmpty() ? "" : pointer + ": ") + message);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> object(Object v, String at) throws Invalid {
        if (!(v instanceof Map<?, ?> m)) throw invalid(at, "should be an object");
        return (Map<String, Object>) m;
    }

    private static Object selector(Map<String, Object> m, String at, Library lib) throws Invalid {
        if (!m.containsKey("selector")) throw invalid(at + "/selector", "is required: a block selector");
        Object sel = m.get("selector");
        for (Problem p : lib.validateSelector(sel, at + "/selector")) {
            if (p.code() == Problem.Code.UNKNOWN_SELECTOR) continue;
            throw new Invalid(p.code().wire() + ": " + p.pointer() + ": " + p.message());
        }
        return sel;
    }

    private static List<String> strings(Object v, String at, String pattern) throws Invalid {
        if (!(v instanceof List<?> l) || l.isEmpty()) throw invalid(at, "should be a list of at least one");
        List<String> out = new ArrayList<>();
        for (int i = 0; i < l.size(); i++) {
            if (!(l.get(i) instanceof String s) || (pattern != null && !s.matches(pattern))) {
                throw invalid(at + "/" + i, pattern == null ? "should be text" : "should be a namespaced id");
            }
            out.add(s);
        }
        return List.copyOf(out);
    }

    private static String id(Object v, String at) throws Invalid {
        if (!(v instanceof String s) || !s.matches(ID)) throw invalid(at, "should be a namespaced id");
        return s;
    }

    private static long whole(Object v, String at, long min, long max) throws Invalid {
        if (!(v instanceof Long n)) throw invalid(at, "should be a whole number");
        if (n < min || n > max) throw invalid(at, "should be from " + min + " to " + max);
        return n;
    }

    private static double number(Object v, String at, double min, double max, int decimals) throws Invalid {
        BigDecimal d = v instanceof Long l ? BigDecimal.valueOf(l) : v instanceof BigDecimal b ? b : null;
        if (d == null) throw invalid(at, "should be a number");
        if (d.doubleValue() < min || d.doubleValue() > max) throw invalid(at, "should be from " + fmt(min) + " to " + fmt(max));
        if (Math.max(0, d.stripTrailingZeros().scale()) > decimals) throw invalid(at, "has more than " + decimals + " decimal places");
        return d.doubleValue();
    }

    private static String fmt(double d) {
        return d == Math.rint(d) ? Long.toString((long) d) : Double.toString(d);
    }

    /** {@code [min, max]}, each a whole number 0 to 10,000; a pair given high first is read low first. */
    private static int[] count(Object v, String at) throws Invalid {
        if (!(v instanceof List<?> l) || l.size() != 2) throw invalid(at, "should be [min, max]");
        int a = (int) whole(l.get(0), at + "/0", 0, 10_000), b = (int) whole(l.get(1), at + "/1", 0, 10_000);
        return new int[] {Math.min(a, b), Math.max(a, b)};
    }

    @Override
    public String toString() {
        return key;
    }
}
