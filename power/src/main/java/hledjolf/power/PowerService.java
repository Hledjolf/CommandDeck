package hledjolf.power;

import hledjolf.power.api.Budget;
import hledjolf.power.api.EffectDescription;
import hledjolf.power.api.ItemCount;
import hledjolf.power.api.Power;
import hledjolf.power.api.Rating;
import hledjolf.power.api.Verdict;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.OptionalLong;
import java.util.Set;

/**
 * The power ratings: Game Tactics Analysis's scale over one game's table. Every installed item is rated at server
 * start and on reload ({@link #rateRegistry}, {@link HytaleItems}), vanilla and modded alike, and the ratings are kept
 * until the next pass; before the first, the vanilla table alone answers. Any thread.
 */
public final class PowerService implements Power {
    /** What the game adapter answers. Any thread. */
    public interface Host {
        /** True when the game has this item, vanilla or a mod's. */
        boolean itemExists(String itemId);

        /** The armor a player wears and the item they hold, or null when there's no such player. */
        Gear gear(String playerId);
    }

    /**
     * A player's gear.
     *
     * @param armor the item ids of the armor they wear, empty slots left out
     * @param held the item they hold, or null
     */
    public record Gear(List<String> armor, String held) {
        public Gear {
            armor = List.copyOf(armor);
        }
    }

    /** One item grade step: two halves of a step, because item points count the item as a whole kit. */
    static final double GRADE_STEP = 2.0 * Scale.POINTS_PER_STEP;
    /** Reward bands compare grades with a tolerance of a quarter grade, as their table says. */
    static final double BAND_TOLERANCE = 0.25 * GRADE_STEP;
    /**
     * What an errand allows its materials on top of that. One unit of a material counts at the errand's ceiling and the curve
     * is steepest there, so the tolerance alone would stop at one copper bar; with this it's three.
     */
    static final double ERRAND_MATERIAL_SLACK = 0.25 * GRADE_STEP;
    /**
     * Under a trivializing amount this small, the stack's curve ends at the item's own zone's reference instead of one tier
     * up (rather than no curve at all, as before). Only a few are ever needed for anything, so having them doesn't move a
     * player up a tier. Ours until Game Tactics Analysis sets a threshold of its own.
     */
    static final long SMALL_AMOUNT_UNDER = 20;

    private final HytaleTable table;
    private final Host host;
    private final EffectRater effects;
    private final String scaleVersion;
    /** The last rating pass over the game's registry, or null before the first. */
    private volatile HytaleItems.Pass pass;
    /** The items their mods say aren't for show, from the format {@link #FORMAT}. */
    private volatile Set<String> notForShow = Set.of();
    /** The items whose power their mods declare (rule 1), from the format {@link #FORMAT} 1.1. */
    private volatile Map<String, HytaleItems.Declared> declared = Map.of();
    /** Whether caps are on: then a declaration can't rate an item lower than the scale's own rating of it. */
    private volatile boolean caps = true;

    /**
     * The content format in which a mod says its items aren't for show ({@code power.md}, "A mod can say an item isn't
     * for show"), and from 1.1 declares their zone or points (rule 1).
     */
    public static final String FORMAT = "commanddeck.power";
    public static final String FORMAT_VERSION = "1.1";
    /** The versions read: 1.0 (for_show) and 1.1 (for_show, zone, points). */
    public static final List<String> FORMAT_VERSIONS = List.of("1.0", "1.1");

    /**
     * @param table the game's table, or null for a game the scale has no anchor and zones for yet
     * @param host the game adapter
     */
    public PowerService(HytaleTable table, Host host) {
        this.table = table;
        this.host = host;
        this.scaleVersion = table == null ? Scale.FORMAT_VERSION : table.scaleVersion();
        this.effects = new EffectRater(Method.ZONE1, scaleVersion);
    }

    @Override
    public String apiVersion() {
        return "1.1";
    }

    @Override
    public OptionalDouble zoneReference(int zone) {
        HytaleTable.Zone z = table == null ? null : table.zone(zone);
        return z == null ? OptionalDouble.empty() : OptionalDouble.of(z.reference());
    }

    @Override
    public OptionalLong trivializingAmount(String itemId) {
        Long n = table == null || itemId == null ? null : table.amount(itemId);
        return n == null ? OptionalLong.empty() : OptionalLong.of(n);
    }

    @Override
    public String scaleVersion() {
        return scaleVersion;
    }

    /**
     * Rates every installed item (at server start and on reload) and keeps the ratings until the next pass. Without
     * a table (a game with no scale), nothing is rated and null comes back.
     */
    public synchronized HytaleItems.Pass rateRegistry(java.util.Collection<ItemStats> items) {
        if (table == null) return null;
        HytaleItems.Pass p = HytaleItems.rate(items, table, effects, notForShow, declared, caps);
        pass = p;
        return p;
    }

    /**
     * Turns caps on or off (on until told). While they're on, an item its mod declares lower than the scale rates it is
     * rated by the scale; off, as declared. When that changes, the last pass is rated again from what it read.
     *
     * @return whether the ratings were made again (false before the first pass, or when nothing changed)
     */
    public synchronized boolean caps(boolean on) {
        if (on == caps) return false;
        caps = on;
        return rateAgain();
    }

    /** Whether caps are on. */
    public boolean caps() {
        return caps;
    }

    /** The declared items the last pass rated by the scale instead, because caps are on (empty before the first). */
    public List<String> overruled() {
        HytaleItems.Pass p = pass;
        return p == null ? List.of() : p.overruled();
    }

    /** The last pass, rated again from the items it read, with what's known now. False when there's none to redo. */
    private boolean rateAgain() {
        HytaleItems.Pass p = pass;
        if (p == null || table == null) return false;
        List<ItemStats> read = new ArrayList<>();
        for (HytaleItems.Rated r : p.items().values()) read.add(r.stats());
        pass = HytaleItems.rate(read, table, effects, notForShow, declared, caps);
        return true;
    }

    /**
     * The items their mods say aren't for show, all of them, as the content loader last handed them over. When they
     * change, the last pass is rated again from what it read, so every check from now on has them.
     *
     * @return whether they changed
     */
    public synchronized boolean notForShow(Set<String> itemIds) {
        return sidecars(itemIds, declared);
    }

    /**
     * Everything the format {@link #FORMAT} says, as the content loader last handed it over: the items not for show,
     * and the items whose power their mods declare. When either changes, the last pass is rated again from what it
     * read, so every check from now on has them.
     *
     * @return whether anything changed
     */
    public synchronized boolean sidecars(Set<String> notForShowIds, Map<String, HytaleItems.Declared> declaredItems) {
        Set<String> now = Set.copyOf(notForShowIds);
        Map<String, HytaleItems.Declared> said = Map.copyOf(declaredItems);
        if (now.equals(notForShow) && said.equals(declared)) return false;
        notForShow = now;
        declared = said;
        rateAgain();
        return true;
    }

    /** The items their mods say aren't for show. */
    public Set<String> notForShow() {
        return notForShow;
    }

    /** The items whose power their mods declare, by item id. */
    public Map<String, HytaleItems.Declared> declared() {
        return declared;
    }

    /** Whether the scale has this zone, for checking a declaration. False with no scale. */
    public boolean hasZone(int zone) {
        return table != null && table.zone(zone) != null;
    }

    /** The scale's zones, lowest first, for a message; empty with no scale. */
    public List<Integer> zoneIds() {
        if (table == null) return List.of();
        List<Integer> out = new ArrayList<>();
        for (HytaleTable.Zone z : table.zones()) out.add(z.id());
        java.util.Collections.sort(out);
        return out;
    }

    /** The last rating pass, or null. */
    public HytaleItems.Pass lastPass() {
        return pass;
    }

    private Rating noScale() {
        return Rating.unrated("no scale for this game", scaleVersion);
    }

    @Override
    public Rating rateItem(String itemId, long count) {
        if (count < 1) throw new IllegalArgumentException("a count is at least 1: " + count);
        if (table == null) return noScale();
        // An item's own rating is one unit's, whatever the count. What a stack is worth shows in rateBundle and check.
        HytaleItems.Pass p = pass;
        if (p != null) {
            HytaleItems.Rated r = p.items().get(itemId);
            return r != null ? r.rating() : Rating.unrated("no such item", scaleVersion);
        }
        // Before the first pass: the vanilla table alone.
        HytaleTable.Item it = table.item(itemId);
        if (it == null) {
            return Rating.unrated(host != null && host.itemExists(itemId) ? "a mod's item: the scale places vanilla items only" : "no such item", scaleVersion);
        }
        Set<String> flags = new HashSet<>();
        if (table.anomaly(itemId) != null) flags.add(Rating.ANOMALY);
        Double points = table.itemPoints(itemId);
        String reason = null;
        if (points == null) {
            reason = it.kind().equals("armor") || it.kind().equals("weapon") || it.kind().equals("consumable")
                    ? "stats not covered yet: placed by zone only" : "a material, tool or cosmetic: placed by zone only";
        }
        if (points == null && it.zone() == null) {
            flags.add(Rating.UNRATED);
            reason = "not in the vanilla world: neither points nor zone";
        }
        return new Rating(points, it.zone(), flags, reason, scaleVersion);
    }

    @Override
    public Rating rateEffect(EffectDescription effect) {
        return effects.rate(effect);
    }

    /**
     * What a stack counts for in a bundle; null when the scale can't place it. An item with points counts those, and a
     * material (a zone and no points) its zone's Errand ceiling for one unit. Either rises with the count along the log
     * curve to one tier up at its trivializing amount, or, for an amount under {@link #SMALL_AMOUNT_UNDER}, to its own
     * zone's reference; an item already at or above that end keeps its own points. An item without an amount counts once.
     */
    private Double placed(Rating r, String itemId, long count, boolean forCheck) {
        Double p = r.points();
        HytaleTable.Zone z = r.zone() == null ? null : table.zone(r.zone());
        if (z != null) {
            Long amount = table.amount(itemId);
            double end = amount != null && amount < SMALL_AMOUNT_UNDER ? z.reference() : table.tierUpPoints(z.id());
            if (p == null) return Scale.stackPoints(z.reference() - GRADE_STEP, end, count, amount, Scale.StackShape.LOG);
            if (amount != null) p = Math.max(p, Scale.stackPoints(p, end, count, amount, Scale.StackShape.LOG));
        }
        if (p == null) return null;
        // The anomalies list isn't complete yet, so an item on it never refuses a kit on its own: in a check, one
        // over its zone counts at its zone's reference.
        if (forCheck && r.has(Rating.ANOMALY) && z != null) return Math.min(p, z.reference());
        return p;
    }

    /** What one item of a bundle counts for, all of it together; {@code material}: it has a zone and no points of its own. */
    private record Part(double points, boolean material) {}

    /** The bundle's rating and, for a check, what each placed part counts for and why the others couldn't be placed. */
    private Rating bundle(List<ItemCount> items, boolean forCheck, List<Part> parts, List<String> unplaced) {
        Set<String> flags = new HashSet<>();
        // Two stacks of one item are one amount of it.
        Map<String, Long> counts = new LinkedHashMap<>();
        for (ItemCount ic : items) counts.merge(ic.itemId(), ic.count(), Long::sum);
        Double best = null;
        Integer zone = null;
        boolean cosmetic = false;
        for (Map.Entry<String, Long> e : counts.entrySet()) {
            Rating r = rateItem(e.getKey(), e.getValue());
            // An effect item's points are a delta, not a level: it doesn't stand for the bundle (check judges it apart).
            if (r.has(Rating.EFFECT)) continue;
            // A cosmetic item is worth nothing, so it stands for the bundle only when there's nothing else.
            if (r.has(Rating.COSMETIC)) {
                cosmetic = true;
                continue;
            }
            if (r.has(Rating.ANOMALY)) flags.add(Rating.ANOMALY);
            // Since 1.4.6: a bundle says it holds armor weaker than bare, or armor rated without some of its stats.
            if (r.has(Rating.PENALTY)) flags.add(Rating.PENALTY);
            if (r.has(Rating.PARTIAL)) flags.add(Rating.PARTIAL);
            Double p = placed(r, e.getKey(), e.getValue(), forCheck);
            if (p == null) {
                unplaced.add(e.getKey() + ": " + (r.reason() == null ? "no points or zone reference" : r.reason()));
                continue;
            }
            parts.add(new Part(p, r.points() == null));
            if (best == null || p > best) best = p;
            if (r.zone() != null && (zone == null || r.zone() > zone)) zone = r.zone();
        }
        // The scale doesn't define bundles of different items yet: the highest part stands for the whole.
        if (counts.size() > 1) flags.add(Rating.PROVISIONAL);
        if (cosmetic && best == null && unplaced.isEmpty()) {
            best = 0.0;
            flags.add(Rating.COSMETIC);
        }
        String reason = null;
        if (!unplaced.isEmpty()) {
            flags.add(Rating.UNRATED);
            reason = String.join("; ", unplaced);
        }
        return new Rating(best, zone, flags, reason, scaleVersion);
    }

    @Override
    public Rating rateBundle(List<ItemCount> items) {
        if (table == null) return noScale();
        return bundle(items, false, new ArrayList<>(), new ArrayList<>());
    }

    @Override
    public Verdict check(List<ItemCount> items, Budget budget, boolean optedIn) {
        if (table == null) return new Verdict(false, 0.0, true, List.of("no scale for this game"), noScale());
        List<String> reasons = new ArrayList<>();
        double ceiling;
        double materialSlack = 0.0;
        Integer maxZone = null;
        if (budget.ceiling() != null) {
            ceiling = budget.ceiling();
        } else {
            HytaleTable.Zone z = table.zone(budget.zone());
            if (z == null) {
                return new Verdict(false, 0.0, true, List.of("no zone " + budget.zone() + " on this game's scale"), rateBundle(items));
            }
            HytaleTable.Zone next = table.zone(budget.zone() + 1);
            switch (budget.band()) {
                case ERRAND:
                    ceiling = z.reference() - GRADE_STEP;
                    materialSlack = ERRAND_MATERIAL_SLACK;
                    maxZone = z.id();
                    break;
                case STANDARD:
                    ceiling = z.reference();
                    maxZone = z.id();
                    break;
                case HARD:
                    ceiling = z.reference() + GRADE_STEP;
                    maxZone = next == null ? z.id() : next.id();
                    break;
                default: // BOSS: the next zone's reference; in the top zone, one grade step over its own
                    ceiling = next == null ? z.reference() + GRADE_STEP : next.reference();
                    maxZone = next == null ? z.id() : next.id();
                    break;
            }
            ceiling += BAND_TOLERANCE;
        }
        List<String> unplaced = new ArrayList<>();
        List<Part> parts = new ArrayList<>();
        Rating rating = bundle(items, true, parts, unplaced);
        reasons.addAll(unplaced);
        if (maxZone != null) {
            for (ItemCount ic : items) {
                Rating r = rateItem(ic.itemId(), ic.count());
                if (r.zone() != null && r.zone() > maxZone) reasons.add(ic.itemId() + ": from zone " + r.zone() + ", over the band's zone " + maxZone);
            }
        }
        // Cosmetic items are no parts: alone, they're within any budget, even one with a ceiling under 0.
        double over = 0.0, limit = ceiling;
        for (Part part : parts) {
            double l = part.material() ? ceiling + materialSlack : ceiling;
            if (part.points() - l > over) {
                over = part.points() - l;
                limit = l;
            }
        }
        if (over > 0) reasons.add(String.format(Locale.ROOT, "%.0f points over the budget's %.0f", over, limit));
        // Effect items are temporary, so they're not held to the ceiling: one up to a grade step passes, a larger one
        // goes to the operator unless the player opted in. Every one is listed, with its delta.
        boolean bigEffect = false;
        List<String> effectNotes = new ArrayList<>();
        for (ItemCount ic : items) {
            Rating r = rateItem(ic.itemId(), ic.count());
            if (!r.has(Rating.EFFECT) || r.points() == null) continue;
            boolean big = r.points() > GRADE_STEP;
            bigEffect |= big;
            effectNotes.add(String.format(Locale.ROOT, "%s: effect item, %+.0f points%s", ic.itemId(), r.points(),
                big ? String.format(Locale.ROOT, ", over one grade step (%.2f)", GRADE_STEP) : ""));
        }
        boolean within = reasons.isEmpty() && !bigEffect;
        boolean needsOperator = !unplaced.isEmpty() || (!within && !optedIn);
        reasons.addAll(effectNotes);
        return new Verdict(within, over, needsOperator, reasons, rating);
    }

    @Override
    public Rating playerPoints(String playerId) {
        if (table == null) return noScale();
        Gear gear = host == null ? null : host.gear(playerId);
        if (gear == null) return Rating.unrated("no such player", scaleVersion);
        double physical = 0, health = 0;
        List<String> notes = new ArrayList<>();
        HytaleItems.Pass p = pass;
        for (String id : gear.armor()) {
            // The registry's stats once rated (a mod's armor too); before that, the vanilla table's.
            HytaleItems.Rated r = p == null ? null : p.items().get(id);
            if (r != null && r.stats().armor() != null) {
                physical += r.stats().armor().physical();
                health += r.stats().armor().health();
                continue;
            }
            HytaleTable.Item it = p == null ? table.item(id) : null;
            if (it == null || !it.kind().equals("armor")) {
                notes.add(id + " isn't armor on the scale: not counted");
                continue;
            }
            physical += it.physical();
            health += it.health();
        }
        // Rounded like the published grades, so a full vanilla set reads as its pieces do; no armor is the anchor's.
        double armor = gear.armor().isEmpty() ? table.freshArmorGrade() : Method.round(table.armorGrade(physical, health), 2);
        if (Double.isInfinite(armor)) return Rating.unrated("armor resists 100%", scaleVersion);
        Double heldGrade = null;
        if (gear.held() != null && p != null) {
            HytaleItems.Rated r = p.items().get(gear.held());
            if (r != null && r.kind().equals("weapon")) heldGrade = r.grade();
        } else if (gear.held() != null) {
            HytaleTable.Item held = table.item(gear.held());
            if (held != null && held.kind().equals("weapon")) heldGrade = held.grade();
        }
        double weapon;
        if (heldGrade != null) {
            weapon = heldGrade;
        } else {
            weapon = table.freshWeaponGrade();
            notes.add("no graded weapon held: counted as the fresh player's crude sword");
        }
        double points = Scale.hytalePlayerPoints(armor, weapon, table.prOffset());
        notes.add("effects not counted");
        return new Rating(points, table.zoneForPoints(points), Set.of(), String.join("; ", notes), scaleVersion);
    }
}
