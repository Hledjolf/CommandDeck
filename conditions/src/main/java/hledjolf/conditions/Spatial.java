package hledjolf.conditions;

import hledjolf.conditions.api.Answer;
import hledjolf.conditions.api.BlockPos;
import hledjolf.conditions.api.Context;
import hledjolf.conditions.api.Evaluation;
import hledjolf.conditions.api.Place;
import hledjolf.conditions.api.Position;
import hledjolf.conditions.api.Problem;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/**
 * Positions, places and blocks for the shared types (since 1.2; {@code blocks.md}): resolving what a position
 * field names, block selectors, regions, and the types {@code near} and {@code block}.
 */
final class Spatial {
    /** How deep named selectors may refer to each other while matching (cycles are refused at registration). */
    private static final int MAX_DEPTH = 16;

    private final Library lib;
    private final GameFacts facts;

    Spatial(Library lib, GameFacts facts) {
        this.lib = lib;
        this.facts = facts;
    }

    /** A resolved point, or why it couldn't be: {@code reason} is the UNKNOWN's text, with its pointer. */
    record Point(Position at, Integer yaw, String reason) {
        static Point unknown(String reason) {
            return new Point(null, null, reason);
        }
    }

    // ---- points -----------------------------------------------------------------------------------------------

    /**
     * What a position field names: numbers (in {@code world}), {@code marker:<name>}, a place reference, a place
     * with an offset, {@code {here}}, or an entity by name or placeholder.
     */
    @SuppressWarnings("unchecked")
    Point point(Object v, Context ctx, String world, String at) {
        if (v instanceof List<?> l) {
            if (l.size() != facts.dimensions()) return Point.unknown(at + ": a position on " + facts.game() + " has " + facts.dimensions() + " numbers");
            double[] p = numbers(l);
            return new Point(new Position(world, p[0], p[1], p.length > 2 ? p[2] : 0), null, null);
        }
        if (v instanceof Map<?, ?> m) return offset((Map<String, Object>) m, at);
        if (!(v instanceof String s)) return Point.unknown(at + ": not a position");
        if (s.equals("{here}")) {
            return ctx.here() == null ? Point.unknown(at + ": there's no {here} in this evaluation") : new Point(ctx.here(), null, null);
        }
        if (s.startsWith("marker:")) {
            double[] p = facts.marker(s.substring(7));
            return p == null ? Point.unknown(at + ": no marker " + s.substring(7)) : new Point(new Position(world, p[0], p[1], p.length > 2 ? p[2] : 0), null, null);
        }
        if (Places.isReference(s)) return place(s, at);
        String id = facts.subject(SharedTypes.nameOf(s, ctx));
        if (id == null) return Point.unknown(at + ": " + s + " isn't online or loaded");
        double[] p = facts.position(id);
        String w = facts.world(id);
        if (p == null || w == null) return Point.unknown(at + ": can't tell where " + s + " is");
        return new Point(new Position(w, p[0], p[1], p.length > 2 ? p[2] : 0), null, null);
    }

    Point place(String reference, String at) {
        if (!lib.places().hasSource(reference)) return Point.unknown(at + ": no mod resolves the places in " + reference + " (unknown_place_namespace)");
        Place p = lib.places().resolve(reference);
        if (p == null) return Point.unknown(at + ": " + reference + " isn't known to its place source");
        return new Point(new Position(p.world(), p.x(), p.y(), p.z()), p.yaw(), null);
    }

    /** {@code { "place", "offset" }}: the offset turns with the place's yaw. */
    private Point offset(Map<String, Object> m, String at) {
        Point base = place((String) m.get("place"), at + "/place");
        if (base.at() == null) return base;
        double[] o = m.get("offset") instanceof List<?> l ? numbers(l) : new double[3];
        double dx = o[0], dy = o.length > 2 ? o[1] : 0, dz = o.length > 2 ? o[2] : o.length > 1 ? o[1] : 0;
        if (facts.dimensions() == 2) {
            dy = 0;
            dz = o.length > 1 ? o[1] : 0;
        }
        double[] t = turn(dx, dz, base.yaw() == null ? 0 : base.yaw());
        Position b = base.at();
        return new Point(new Position(b.world(), b.x() + t[0], b.y() + dy, b.z() + t[1]), base.yaw(), null);
    }

    /** An (x, z) offset turned by a yaw, in the game's sense ({@link GameFacts#yawSense()}). */
    double[] turn(double dx, double dz, int yaw) {
        int q = Math.floorMod(yaw, 360) / 90;
        if (facts.yawSense() < 0) q = (4 - q) % 4;
        return switch (q) {
            case 1 -> new double[] {-dz, dx};
            case 2 -> new double[] {-dx, -dz};
            case 3 -> new double[] {dz, -dx};
            default -> new double[] {dx, dz};
        };
    }

    // ---- selectors --------------------------------------------------------------------------------------------

    /**
     * Whether the block at a position matches a selector. {@code block}: what's there, if the caller already read
     * it (the block index), else null to read it here. A block that isn't loaded is UNKNOWN.
     */
    Evaluation matches(Object sel, String world, BlockPos p, GameFacts.Block block, Context ctx, String at) {
        GameFacts.Block b = block != null ? block : facts.blockAt(world, p.x(), p.y(), p.z());
        if (b == null) {
            String where = at + ": the block at " + p.x() + " " + p.y() + " " + p.z();
            if (Boolean.FALSE.equals(facts.onWorldThread(world))) return Evaluation.unknown(where + " can't be read: not on the world thread");
            return Evaluation.unknown(where + " isn't loaded");
        }
        return match(sel, world, p, b, ctx, at, 0);
    }

    @SuppressWarnings("unchecked")
    private Evaluation match(Object sel, String world, BlockPos p, GameFacts.Block b, Context ctx, String at, int depth) {
        if (sel instanceof String name) {
            Selectors.Named n = lib.selectors().get(name);
            if (n == null) return Evaluation.unknown(at + ": no selector is named " + name);
            if (depth >= MAX_DEPTH) return Evaluation.unknown(at + ": " + name + " refers to names too deeply");
            return match(n.selector(), world, p, b, ctx, at, depth + 1);
        }
        if (sel instanceof List<?> l) {
            Evaluation unknown = null;
            for (int i = 0; i < l.size(); i++) {
                Evaluation e = match(l.get(i), world, p, b, ctx, at + "/" + i, depth);
                if (e.answer() == Answer.TRUE) return e;
                if (e.answer() == Answer.UNKNOWN && unknown == null) unknown = e;
            }
            return unknown != null ? unknown : Evaluation.of(false);
        }
        if (!(sel instanceof Map<?, ?> raw)) return Evaluation.unknown(at + ": not a selector");
        Map<String, Object> m = (Map<String, Object>) raw;
        Evaluation unknown = null;
        for (String field : List.of("id", "state", "rotation", "region", "not", "where")) {
            if (field.equals("id") && !m.containsKey("id") && !m.containsKey("tag")) continue;
            if (!field.equals("id") && !m.containsKey(field)) continue;
            Evaluation e = switch (field) {
                case "id" -> type(m, b, at);
                case "state" -> Evaluation.of(strings(m.get("state")).contains(b.state()));
                case "rotation" -> rotation(m, b, at);
                case "region" -> inRegion(m.get("region"), world, p, ctx, at + "/region");
                case "not" -> {
                    Evaluation inner = match(m.get("not"), world, p, b, ctx, at + "/not", depth);
                    yield new Evaluation(inner.answer().not(), inner.reason());
                }
                default -> lib.evaluateParsed(m.get("where"), at + "/where", ctx.at(p.centre(world)), true);
            };
            if (e.answer() == Answer.FALSE) return e;
            if (e.answer() == Answer.UNKNOWN && unknown == null) unknown = e;
        }
        return unknown != null ? unknown : Evaluation.of(true);
    }

    /** {@code id} and {@code tag}: the block's type is one of the ids, or belongs to one of the tags. */
    private Evaluation type(Map<String, Object> m, GameFacts.Block b, String at) {
        if (strings(m.get("id")).contains(b.id())) return Evaluation.of(true);
        boolean unknown = false;
        for (String tag : strings(m.get("tag"))) {
            Boolean in = lib.registries().matches("block_tag", b.id(), tag);
            if (Boolean.TRUE.equals(in)) return Evaluation.of(true);
            unknown |= in == null;
        }
        return unknown ? Evaluation.unknown(at + "/tag: " + b.id() + " has no block_tag entry") : Evaluation.of(false);
    }

    @SuppressWarnings("unchecked")
    private Evaluation rotation(Map<String, Object> m, GameFacts.Block b, String at) {
        Map<String, Object> r = (Map<String, Object>) m.get("rotation");
        Integer turn = 0;
        if (m.get("relative_to") instanceof String ref) {
            Point pl = place(ref, at + "/relative_to");
            if (pl.at() == null) return Evaluation.unknown(pl.reason());
            turn = pl.yaw() == null ? 0 : pl.yaw();
        }
        for (Map.Entry<String, Object> e : r.entrySet()) {
            String axis = e.getKey();
            if (!facts.rotationAxes().contains(axis)) return Evaluation.unknown(at + "/rotation/" + axis + ": " + facts.game() + " doesn't store " + axis);
            int have = switch (axis) {
                case "pitch" -> b.pitch();
                case "roll" -> b.roll();
                default -> Math.floorMod(b.yaw() - turn, 360);
            };
            if (have != Jv.decimal(e.getValue()).intValue()) return Evaluation.of(false);
        }
        return Evaluation.of(true);
    }

    /** Whether a block is in a region: a box (inclusive), a sphere between block centres, or a place's bounds. */
    @SuppressWarnings("unchecked")
    Evaluation inRegion(Object region, String world, BlockPos p, Context ctx, String at) {
        Map<String, Object> r = (Map<String, Object>) region;
        if (r.containsKey("min")) {
            if (r.get("world") instanceof String w && !w.equals(world)) return Evaluation.of(false);
            double[] a = numbers((List<?>) r.get("min")), z = numbers((List<?>) r.get("max"));
            int[] q = {p.x(), p.y(), p.z()};
            for (int i = 0; i < a.length; i++) {
                if (q[i] < Math.min(a[i], z[i]) || q[i] > Math.max(a[i], z[i])) return Evaluation.of(false);
            }
            return Evaluation.of(true);
        }
        if (r.containsKey("around")) {
            String w = r.get("world") instanceof String x ? x : world;
            Point c = point(r.get("around"), ctx, w, at + "/around");
            if (c.at() == null) return Evaluation.unknown(c.reason());
            if (!c.at().world().equals(world)) return Evaluation.of(false);
            Position centre = r.get("around") instanceof List<?> ? c.at() : c.at();
            Position b = p.centre(world);
            return Evaluation.of(distance(b, centre) <= Jv.decimal(r.get("radius")).doubleValue());
        }
        String ref = (String) r.get("place");
        if (!lib.places().hasSource(ref)) return Evaluation.unknown(at + "/place: no mod resolves the places in " + ref);
        Place pl = lib.places().resolve(ref);
        if (pl == null) return Evaluation.unknown(at + "/place: " + ref + " isn't known to its place source");
        if (pl.boundsMin() == null || pl.boundsMax() == null) return Evaluation.unknown(at + "/place: " + ref + " has no bounds");
        if (!pl.world().equals(world)) return Evaluation.of(false);
        BlockPos a = pl.boundsMin(), z = pl.boundsMax();
        return Evaluation.of(p.x() >= Math.min(a.x(), z.x()) && p.x() <= Math.max(a.x(), z.x())
            && p.y() >= Math.min(a.y(), z.y()) && p.y() <= Math.max(a.y(), z.y())
            && p.z() >= Math.min(a.z(), z.z()) && p.z() <= Math.max(a.z(), z.z()));
    }

    // ---- the types --------------------------------------------------------------------------------------------

    /** {@code block}: the block at {@code at} matches. */
    @SuppressWarnings("unchecked")
    Evaluation block(Map<String, Object> m, String at, Context ctx) {
        String world = m.get("world") instanceof String w ? w : defaultWorld(ctx);
        Point pt = point(m.get("at"), ctx, world, at + "/at");
        if (pt.at() == null) return Evaluation.unknown(pt.reason());
        if (pt.at().world() == null) return Evaluation.unknown(at + "/world: can't tell which world");
        String w = m.get("world") instanceof String given ? given : pt.at().world();
        return matches(m.get("match"), w, pt.at().block(), null, ctx, at + "/match");
    }

    /**
     * {@code near}: the subject (an entity's feet, or a position) is within {@code radius} of the point, or of at
     * least {@code min} blocks the selector matches (through the block index).
     */
    @SuppressWarnings("unchecked")
    Evaluation near(Map<String, Object> m, String at, Context ctx, Position from) {
        double radius = Jv.decimal(m.get("radius")).doubleValue();
        Object to = m.get("to");
        if (to instanceof Map<?, ?> tm && tm.containsKey("selector")) {
            long min = m.get("min") == null ? 1 : Jv.decimal(m.get("min")).longValue();
            BlockIndex index = lib.index();
            if (index == null) return Evaluation.unknown(at + "/to: still indexing (no block index here)");
            return index.near(((Map<String, Object>) to).get("selector"), from, radius, min, ctx, at + "/to/selector");
        }
        Point pt = point(to, ctx, from.world(), at + "/to");
        if (pt.at() == null) return Evaluation.unknown(pt.reason());
        if (pt.at().world() != null && !pt.at().world().equals(from.world())) return Evaluation.of(false);
        return Evaluation.of(distance(from, pt.at()) <= radius);
    }

    /** The world of whatever the evaluation is about: {@code {here}}, else the one acting. */
    String defaultWorld(Context ctx) {
        if (ctx.here() != null) return ctx.here().world();
        String id = ctx.actor() == null ? null : facts.subject(ctx.actor());
        return id == null ? null : facts.world(id);
    }

    // ---- validation -------------------------------------------------------------------------------------------

    /** Problems beyond the schema for {@code near} and {@code block}: selector limits, names, nested conditions. */
    @SuppressWarnings("unchecked")
    void problems(String type, Map<String, Object> m, String at, List<Problem> out) {
        if (type.equals("near") && m.get("to") instanceof Map<?, ?> to && to.containsKey("selector")) {
            BigDecimal r = Jv.decimal(m.get("radius"));
            int cap = facts == null ? 32 : facts.maxSelectorRadius();
            if (r != null && r.compareTo(BigDecimal.valueOf(cap)) > 0) {
                out.add(new Problem(at + "/radius", Problem.Code.RADIUS_TOO_LARGE, "with a selector, the radius is at most " + cap));
            }
            selectorProblems(((Map<String, Object>) to).get("selector"), at + "/to/selector", true, out);
        }
        if (type.equals("block")) {
            selectorProblems(m.get("match"), at + "/match", true, out);
            if (m.get("match") instanceof Map<?, ?> sel && sel.containsKey("region")) {
                out.add(new Problem(at + "/match/region", Problem.Code.INVALID, "a block condition's selector names one block, so it has no region"));
            }
        }
    }

    /** A selector's own problems: too wide, an unknown name, a nested condition's. */
    @SuppressWarnings("unchecked")
    void selectorProblems(Object sel, String at, boolean top, List<Problem> out) {
        if (sel instanceof String name) {
            if (!lib.selectors().has(name)) out.add(new Problem(at, Problem.Code.UNKNOWN_SELECTOR, "no selector is named " + name));
            return;
        }
        if (sel instanceof List<?> l) {
            for (int i = 0; i < l.size(); i++) selectorProblems(l.get(i), at + "/" + i, top, out);
            return;
        }
        if (!(sel instanceof Map<?, ?> raw)) return;
        Map<String, Object> m = (Map<String, Object>) raw;
        if (top && !m.containsKey("id") && !m.containsKey("tag")) {
            out.add(new Problem(at, Problem.Code.SELECTOR_TOO_WIDE, "a selector names its blocks with id or tag; without them it would match every block"));
        }
        if (m.containsKey("where")) out.addAll(lib.validateParsed(m.get("where"), at + "/where"));
        if (m.containsKey("not")) selectorProblems(m.get("not"), at + "/not", false, out);
    }

    // ---- helpers ----------------------------------------------------------------------------------------------

    static double distance(Position a, Position b) {
        double dx = a.x() - b.x(), dy = a.y() - b.y(), dz = a.z() - b.z();
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    static double[] numbers(List<?> l) {
        double[] p = new double[l.size()];
        for (int i = 0; i < p.length; i++) p[i] = Jv.decimal(l.get(i)).doubleValue();
        return p;
    }

    static List<String> strings(Object v) {
        return v instanceof List<?> l ? l.stream().map(String::valueOf).toList() : List.of();
    }
}
