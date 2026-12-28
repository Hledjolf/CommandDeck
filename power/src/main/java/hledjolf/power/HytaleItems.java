package hledjolf.power;

import hledjolf.power.api.EffectDescription;
import hledjolf.power.api.Rating;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Rates every installed Hytale item at run time, by the scale's method (its reward-power generator, ported):
 * <ol>
 * <li>a declared rating: a mod's own item whose zone or points its mod declares ({@code commanddeck.power} 1.1), flagged
 * {@link Rating#DECLARED}. With a zone alone it's placed like a vanilla material of that zone; with points alone its
 * zone is the one they fall in. What the method would say instead is kept as the fresh rating;</li>
 * <li>armor by effective health against the iron piece of its slot, scaled to a full set; weapons by their total
 * damage against the iron weapon of their family. Grades are rounded to 2 places, as the scale publishes them;</li>
 * <li>consumables and anything else that applies effects: the sum of their effects' deltas, flagged
 * {@link Rating#EFFECT}, with no zone (a delta isn't a level);</li>
 * <li>cosmetic (1.1): the game shows it has no stats and no recipe takes it ({@link ItemStats.Worth}). 0 points, flagged
 * {@link Rating#COSMETIC}, for a mod's item and for a vanilla one the table doesn't place;</li>
 * <li>materials and tools: a vanilla one keeps the table's zone; a mod's has none until it can declare one (placing
 * them by recipes alone was tried and dropped, CD-115);</li>
 * <li>anything else: unrated, with the reason.</li>
 * </ol>
 * A vanilla item is then held to the scale's table: when its rating differs, the difference is recorded, and where the
 * table has points they're used. Where it has none, the run-time rating stands. A vanilla item keeps the table's zone
 * (the scale places items by where they're found, which the game can't tell at run time) and its anomaly flag. Other
 * items get their zone from their points.
 */
public final class HytaleItems {
    private HytaleItems() {}

    /** Hytale's armor slots, for the iron set. */
    static final List<String> SLOTS = List.of("Head", "Chest", "Hands", "Legs");
    /** A grade the method gives a set whose resistance reaches 100%, as the scale's generator does. */
    static final double CLIFF_GRADE = 999;
    /** Armor that leaves its wearer weaker than bare. */
    static final double WEAKER = -999;
    /** How the reason of an item the method can't grade begins: its stats give no finite grade, or reading them failed. */
    public static final String UNGRADABLE = "the method can't grade it: ";
    /** Since 1.4.6: the start of a partial armor rating's reason, before the stats it doesn't count. */
    public static final String PARTIAL = "partial:";
    /** How a partial rating names Projectile resistance above what iron's piece in the same slot has. */
    public static final String PROJECTILE = "Projectile resistance";

    /**
     * One rated item.
     *
     * @param kind armor, weapon, consumable, tool, material or other
     * @param rating the rating {@code rateItem} answers
     * @param fresh the method's own rating, before the table's safety net
     * @param grade an armor piece's or a weapon's grade, as rated, or null
     */
    public record Rated(ItemStats stats, String kind, Rating rating, Rating fresh, Double grade) {}

    /**
     * A vanilla item whose run-time rating differs from the scale's table.
     *
     * @param tableUsed true when the table's points replaced the run-time rating; false when the table has none, so
     *     the run-time rating stands
     */
    public record Mismatch(String id, String kind, Double runTime, Double table, String why, boolean tableUsed) {}

    /**
     * A rating pass.
     *
     * @param vanillaNotInTable vanilla items the table doesn't have (the game is newer than the table)
     */
    public record Pass(Map<String, Rated> items, List<Mismatch> mismatches, int vanilla, int mod, int vanillaNotInTable, long nanos,
            List<String> overruled) {
        /**
         * The declared items rated by the scale instead: their mods declare them lower than the scale rates them, and
         * caps are on. Their ratings are the scale's own, so they're in neither {@link #declared} nor
         * {@link #declaredDiffering}.
         */
        public List<String> overruled() {
            return overruled;
        }

        /** How many items are rated cosmetic: the game's, or the mods'. */
        public long cosmetic(boolean vanillaOnes) {
            return items.values().stream().filter(r -> r.stats().vanilla() == vanillaOnes && r.rating().has(Rating.COSMETIC)).count();
        }

        /** The mods' items rated as their mods declare. */
        public List<Rated> declared() {
            return items.values().stream().filter(r -> r.rating().has(Rating.DECLARED)).toList();
        }

        /**
         * Declared items the method rates too, and differently: its points aren't the declared ones (none declared
         * counts as different). The declaration stands; the difference is for the log.
         */
        public List<Rated> declaredDiffering() {
            return declared().stream().filter(r -> {
                Double method = r.fresh() == null ? null : r.fresh().points(), said = r.rating().points();
                return method != null && (said == null || Math.abs(method - said) > 1e-6);
            }).toList();
        }
    }

    /** The scale generator's kinds, in its order. */
    public static String kind(ItemStats s) {
        if (s.armor() != null) return "armor";
        if (s.weapon() && s.damage() != null && s.damage() > 0) return "weapon";
        List<String> c = s.categories();
        if (c.contains("Items.Potions") || c.contains("Items.Foods") || s.consumable()) return "consumable";
        if (s.tool() || c.contains("Items.Tools")) return "tool";
        String prefix = s.id().split("_", 2)[0];
        boolean block = false;
        for (String x : c) block |= x.startsWith("Blocks.") || x.equals("Items.Ingredients");
        if (block || Set.of("Ingredient", "Ore", "Rock", "Wood", "Soil", "Plant", "Rubble").contains(prefix) || !s.resourceTypes().isEmpty()) {
            return "material";
        }
        return "other";
    }

    /** A weapon's family from its id ({@code Weapon_Sword_Iron} is a Sword), or null. */
    static String family(String id) {
        String[] parts = id.split("_");
        return parts.length > 2 ? parts[1] : null;
    }

    /** The iron references the method grades against, from the game's own iron items. */
    static final class References {
        final Map<String, ItemStats.Armor> ironArmor = new HashMap<>();
        final Map<String, Double> ironWeapon = new HashMap<>();
        double ironPhysical;
        double ironHealth;

        References(Map<String, ItemStats> byId, HytaleTable table) {
            for (String slot : SLOTS) {
                ItemStats s = byId.get("Armor_Iron_" + slot);
                ItemStats.Armor a = s != null && s.vanilla() && s.armor() != null ? s.armor() : null;
                if (a == null) { // the game lost its iron piece: the table's. The table has no Projectile column, and the
                    // game's iron pieces have as much Projectile resistance as Physical in every slot (Hytale 0.8.3).
                    HytaleTable.Item t = table.item("Armor_Iron_" + slot);
                    if (t != null) a = new ItemStats.Armor(slot, t.physical(), t.health(), List.of(), t.physical());
                }
                if (a == null) continue;
                ironArmor.put(slot, a);
                ironPhysical += a.physical();
                ironHealth += a.health();
            }
            for (ItemStats s : byId.values()) {
                String f = family(s.id());
                if (s.vanilla() && f != null && s.id().equals("Weapon_" + f + "_Iron") && s.weapon() && s.damage() != null && s.damage() > 0) {
                    ironWeapon.put(f, s.damage());
                }
            }
        }
    }

    /**
     * A piece's grade: the set it stands for (each slot scaled like it, penalties as bonuses are) against the iron set;
     * null without an iron piece in its slot. {@link #CLIFF_GRADE} when the set takes no damage at all, and {@link #WEAKER}
     * when it leaves its wearer weaker than bare.
     */
    static Double armorGrade(ItemStats.Armor a, References r, HytaleTable table) {
        ItemStats.Armor iron = a.slot() == null ? null : r.ironArmor.get(a.slot());
        if (iron == null || iron.physical() <= 0 || iron.health() <= 0) return null;
        double physical = r.ironPhysical * (a.physical() / iron.physical());
        double health = r.ironHealth * (a.health() / iron.health());
        if (physical >= 1.0) return CLIFF_GRADE;
        // Effective health, floored at 1: a set that would leave no health reads as 1, so the grade is always a number.
        double ehp = Math.max(1.0, (table.baseHp() + health) / (1.0 - physical));
        if (ehp < table.baseHp()) return WEAKER;
        double ironEhp = (table.baseHp() + r.ironHealth) / Math.max(1e-9, 1.0 - r.ironPhysical);
        return Method.round(Method.steps(ehp / ironEhp), 2);
    }

    /** The method's own rating of one item, with its zone from its points. */
    static Rated fresh(ItemStats s, References r, HytaleTable table, EffectRater effects, String version) {
        String kind = kind(s);
        Double grade = null;
        Double points = null;
        Set<String> flags = new HashSet<>();
        String reason = null, partial = null;
        switch (kind) {
            case "armor":
                grade = armorGrade(s.armor(), r, table);
                if (grade == null) reason = "no iron armor in its slot (" + s.armor().slot() + ") to compare with";
                else if (grade == CLIFF_GRADE) {
                    reason = UNGRADABLE + "no damage taken";
                    grade = null;
                } else if (grade == WEAKER) {
                    // It can't make anyone stronger: the bottom of the scale, so it passes every budget.
                    grade = null;
                    points = 0.0;
                    flags.add(Rating.PENALTY);
                }
                if (reason == null) {
                    Set<String> other = new java.util.TreeSet<>(s.armor().uncounted());
                    if (s.armor().projectile() > r.ironArmor.get(s.armor().slot()).projectile() + 1e-9) other.add(PROJECTILE);
                    if (!other.isEmpty()) {
                        flags.add(Rating.PARTIAL);
                        partial = PARTIAL + String.join(",", other);
                    }
                }
                break;
            case "weapon": {
                String f = family(s.id());
                Double iron = f == null ? null : r.ironWeapon.get(f);
                if (iron == null) reason = "no iron " + (f == null ? "weapon of its family" : f) + " to compare with";
                else grade = Method.round(Method.steps(s.damage() / iron), 2);
                break;
            }
            default:
                if (!s.effects().isEmpty()) {
                    double sum = 0;
                    for (EffectDescription e : s.effects()) {
                        Rating er = effects.rate(e);
                        if (er.has(Rating.CLIFF)) {
                            flags.add(Rating.CLIFF);
                            reason = "an effect is " + er.reason();
                        } else if (er.points() == null) {
                            reason = "an effect is unrated: " + er.reason();
                        } else {
                            sum += er.points();
                        }
                    }
                    if (reason == null) {
                        points = sum;
                        flags.add(Rating.EFFECT);
                    }
                } else {
                    reason = kind.equals("consumable") ? "a consumable with no effects the method rates"
                            : "a material, tool or other: no points";
                }
        }
        if (grade != null && Double.isFinite(grade)) points = Scale.hytaleItemPoints(grade, table.prOffset());
        if (grade != null && !Double.isFinite(grade) || points != null && !Double.isFinite(points)) {
            // Stats the method can't grade: an armor set that leaves a fresh player no health, a hit infinitely hard.
            // Unrated, like any item with no points; the rest of the pass goes on.
            reason = UNGRADABLE + "its stats give a grade of " + (grade != null ? grade : points);
            grade = null;
            points = null;
        }
        // An effect item's points are a delta, not a level: no zone from them.
        Integer zone = points == null || flags.contains(Rating.EFFECT) ? null : flags.contains(Rating.PENALTY) ? Integer.valueOf(1) : table.zoneForPoints(points);
        return new Rated(s, kind, new Rating(points, zone, flags, points == null ? reason : partial, version), null, grade);
    }

    /**
     * What a mod declares of its own item's power: a zone, points, or both (at least one).
     *
     * @param zone one of the scale's zones, or null
     * @param points a level, 0 or more, or null
     */
    public record Declared(Integer zone, Double points) {
        public Declared {
            if (zone == null && points == null) throw new IllegalArgumentException("a declaration has a zone or points");
            if (points != null && (!Double.isFinite(points) || points < 0)) throw new IllegalArgumentException("points are 0 or more: " + points);
        }
    }

    /** Rates every item: the method, then the table's safety net for vanilla items. */
    public static Pass rate(Collection<ItemStats> items, HytaleTable table, EffectRater effects) {
        return rate(items, table, effects, Set.of());
    }

    /**
     * The same, where {@code notForShow} are the items their mods say aren't for show: never cosmetic, so a mod's
     * such item with no points of its own is unrated and goes to the operator.
     */
    public static Pass rate(Collection<ItemStats> items, HytaleTable table, EffectRater effects, Set<String> notForShow) {
        return rate(items, table, effects, notForShow, Map.of());
    }

    /**
     * The same, where {@code declared} are the mods' items whose power their mods declare (rule 1): rated as declared,
     * before every other rule, with caps on. A vanilla item can't be declared, and its entry is passed over.
     */
    public static Pass rate(Collection<ItemStats> items, HytaleTable table, EffectRater effects, Set<String> notForShow,
            Map<String, Declared> declared) {
        return rate(items, table, effects, notForShow, declared, true);
    }

    /**
     * The same, where {@code caps} says whether caps are on. While they are, a declaration can't rate an item lower than
     * the scale's own rating of it: the higher counts, so a mod can't declare a strong item weak to get it past a check.
     * With caps off, the declaration counts as written.
     */
    public static Pass rate(Collection<ItemStats> items, HytaleTable table, EffectRater effects, Set<String> notForShow,
            Map<String, Declared> declared, boolean caps) {
        long start = System.nanoTime();
        Map<String, ItemStats> byId = new LinkedHashMap<>();
        for (ItemStats s : items) byId.put(s.id(), s);
        References refs = new References(byId, table);
        Map<String, Rated> out = new LinkedHashMap<>();
        List<Mismatch> mismatches = new ArrayList<>();
        List<String> overruled = new ArrayList<>();
        int vanilla = 0, mod = 0, notInTable = 0;
        String version = table.scaleVersion();
        for (ItemStats s : byId.values()) {
            Rated f;
            try {
                f = fresh(s, refs, table, effects, version);
            } catch (RuntimeException e) {
                // One item the method fails on never fails the pass: it's unrated, and the rest are rated.
                f = new Rated(s, "other", new Rating(null, null, Set.of(), UNGRADABLE + e, version), null, null);
            }
            HytaleTable.Item t = s.vanilla() ? table.item(s.id()) : null;
            if (s.vanilla()) vanilla++;
            else mod++;
            // Rule 1: as its mod declares. The method's own answer stays as the fresh rating, so a difference can be told.
            // With caps on, a declaration lower than the method's own rating gives way to it: the item is rated below as
            // if nothing were declared.
            Declared d = s.vanilla() ? null : declared.get(s.id());
            if (d != null) {
                Integer zone = d.zone() != null ? d.zone() : table.zoneForPoints(d.points());
                Rating said = new Rating(d.points(), zone, Set.of(Rating.DECLARED), null, version);
                if (!caps || !lower(said, f.rating(), table)) {
                    out.put(s.id(), new Rated(s, f.kind(), said, f.rating(), f.grade()));
                    continue;
                }
                overruled.add(s.id());
            }
            // Cosmetic: for what the table doesn't place. Where it does, its zone stands.
            boolean forShow = !notForShow.contains(s.id());
            if (forShow && s.worth().none() && (t == null || t.zone() == null && table.itemPoints(s.id()) == null)) {
                if (s.vanilla() && t == null) notInTable++;
                out.put(s.id(), new Rated(s, f.kind(), new Rating(0.0, null, Set.of(Rating.COSMETIC), null, version), f.rating(), null));
                continue;
            }
            if (t == null) {
                if (s.vanilla()) notInTable++;
                Rating r = f.rating();
                if (r.points() == null) {
                    Set<String> flags = new HashSet<>(r.flags());
                    flags.add(Rating.UNRATED);
                    String reason = r.reason();
                    if (reason != null && reason.startsWith("a material")) reason += ", and no zone until its mod declares one";
                    if (!forShow) reason += "; its mod says it isn't for show";
                    else if (s.worth().unread() != null) reason += "; the game doesn't show " + s.worth().unread() + ", so it isn't counted as cosmetic";
                    r = new Rating(null, null, flags, reason, version);
                }
                out.put(s.id(), new Rated(s, f.kind(), r, f.rating(), f.grade()));
                continue;
            }
            Double runTime = f.rating().points();
            Double tablePoints = table.itemPoints(s.id());
            Double points = runTime;
            Double grade = f.grade();
            boolean same = runTime == null ? tablePoints == null : tablePoints != null && Math.abs(runTime - tablePoints) < 1e-6;
            // The safety net holds only where the table has points: where it has none (0.1 doesn't rate effects, and
            // some of its data lags the game), the run-time rating stands.
            boolean useTable = !same && tablePoints != null;
            if (!same) mismatches.add(new Mismatch(s.id(), f.kind(), runTime, tablePoints, why(f, t, table), useTable));
            if (useTable) {
                points = tablePoints;
                grade = t.grade();
            }
            Set<String> flags = new HashSet<>();
            if (table.anomaly(s.id()) != null) flags.add(Rating.ANOMALY);
            if (!useTable && f.rating().has(Rating.EFFECT)) {
                flags.add(Rating.EFFECT);
                out.put(s.id(), new Rated(s, f.kind(), new Rating(points, null, flags, null, version), f.rating(), grade));
                continue;
            }
            String reason = null;
            if (points == null) {
                reason = t.zone() == null ? "not in the vanilla world: neither points nor zone" : f.rating().reason() + ": placed by zone only";
                if (t.zone() == null) flags.add(Rating.UNRATED);
            }
            out.put(s.id(), new Rated(s, f.kind(), new Rating(points, t.zone(), flags, reason, version), f.rating(), grade));
        }
        return new Pass(out, mismatches, vanilla, mod, notInTable, System.nanoTime() - start, List.copyOf(overruled));
    }

    /**
     * Whether a declared rating is lower than the method's own: its points, or with a zone alone that zone's reference,
     * below the method's points. Never when the method can't rate the item.
     */
    static boolean lower(Rating said, Rating method, HytaleTable table) {
        Double rated = method.points();
        if (rated == null) return false;
        Double declared = said.points();
        if (declared == null && said.zone() != null && table.zone(said.zone()) != null) declared = table.zone(said.zone()).reference();
        return declared != null && declared < rated - 1e-6;
    }

    /** Why a vanilla item's rating differs from the table, in a few words. */
    private static String why(Rated f, HytaleTable.Item t, HytaleTable table) {
        Double rp = f.rating().points();
        if (!f.kind().equals(t.kind())) return "kind " + f.kind() + ", the table's " + t.kind();
        if (rp != null && t.grade() == null) return "the table has no points; the run-time rating stands";
        if (rp == null) return "no points at run time: " + f.rating().reason();
        return String.format(java.util.Locale.ROOT, "grade %+.2f, the table's %+.2f", f.grade(), t.grade());
    }
}
