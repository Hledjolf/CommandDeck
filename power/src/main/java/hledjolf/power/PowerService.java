package hledjolf.power;

import hledjolf.power.api.Budget;
import hledjolf.power.api.EffectDescription;
import hledjolf.power.api.ItemCount;
import hledjolf.power.api.Power;
import hledjolf.power.api.Rating;
import hledjolf.power.api.Verdict;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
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

    private final HytaleTable table;
    private final Host host;
    private final EffectRater effects;
    private final String scaleVersion;
    /** The last rating pass over the game's registry, or null before the first. */
    private volatile HytaleItems.Pass pass;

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
        return "1.0";
    }

    @Override
    public String scaleVersion() {
        return scaleVersion;
    }

    /**
     * Rates every installed item (at server start and on reload) and keeps the ratings until the next pass. Without
     * a table (a game with no scale), nothing is rated and null comes back.
     */
    public HytaleItems.Pass rateRegistry(java.util.Collection<ItemStats> items) {
        if (table == null) return null;
        HytaleItems.Pass p = HytaleItems.rate(items, table, effects);
        pass = p;
        return p;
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
        // Scale 0.1 has no count rule (its section 5): a stack counts once, whatever its size.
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

    /** An item's points for a bundle: its own, or its zone's reference; null when it has neither. */
    private Double placed(Rating r, boolean forCheck) {
        Double p = r.points();
        HytaleTable.Zone z = r.zone() == null ? null : table.zone(r.zone());
        if (p == null) return z == null ? null : z.reference();
        // The anomalies list isn't complete yet, so an item on it never refuses a kit on its own: in a check, one
        // over its zone counts at its zone's reference.
        if (forCheck && r.has(Rating.ANOMALY) && z != null) return Math.min(p, z.reference());
        return p;
    }

    /** The bundle's rating and, for a check, why parts couldn't be placed. */
    private Rating bundle(List<ItemCount> items, boolean forCheck, List<String> unplaced) {
        Set<String> flags = new HashSet<>();
        Set<String> distinct = new LinkedHashSet<>();
        Double best = null;
        Integer zone = null;
        for (ItemCount ic : items) {
            distinct.add(ic.itemId());
            Rating r = rateItem(ic.itemId(), ic.count());
            // An effect item's points are a delta, not a level: it doesn't stand for the bundle (check judges it apart).
            if (r.has(Rating.EFFECT)) continue;
            if (r.has(Rating.ANOMALY)) flags.add(Rating.ANOMALY);
            Double p = placed(r, forCheck);
            if (p == null) {
                unplaced.add(ic.itemId() + ": " + (r.reason() == null ? "no points or zone reference" : r.reason()));
                continue;
            }
            if (best == null || p > best) best = p;
            if (r.zone() != null && (zone == null || r.zone() > zone)) zone = r.zone();
        }
        // The scale doesn't define bundles of different items yet: the highest part stands for the whole.
        if (distinct.size() > 1) flags.add(Rating.PROVISIONAL);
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
        return bundle(items, false, new ArrayList<>());
    }

    @Override
    public Verdict check(List<ItemCount> items, Budget budget, boolean optedIn) {
        if (table == null) return new Verdict(false, 0.0, true, List.of("no scale for this game"), noScale());
        List<String> reasons = new ArrayList<>();
        double ceiling;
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
        Rating rating = bundle(items, true, unplaced);
        reasons.addAll(unplaced);
        if (maxZone != null) {
            for (ItemCount ic : items) {
                Rating r = rateItem(ic.itemId(), ic.count());
                if (r.zone() != null && r.zone() > maxZone) reasons.add(ic.itemId() + ": from zone " + r.zone() + ", over the band's zone " + maxZone);
            }
        }
        double over = rating.points() == null ? 0.0 : Math.max(0.0, rating.points() - ceiling);
        if (over > 0) reasons.add(String.format(Locale.ROOT, "%.0f points over the budget's %.0f", over, ceiling));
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
