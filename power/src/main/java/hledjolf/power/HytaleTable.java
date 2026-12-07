package hledjolf.power;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.TreeMap;

/**
 * Hytale on the power scale: the anchor, the zone table, the generated anomalies, and every vanilla item's kind,
 * zone and grade, as Game Tactics Analysis publishes them for one game version. Carried in the jar as
 * {@code hledjolf/power/hytale.txt}, regenerated when the game updates. Immutable once read.
 * <p>
 * An item's points are computed from its grade, as the scale's reference implementation does; a player's armor
 * grade from the pieces they wear, by the scale's armor method (effective health against the iron set).
 */
public final class HytaleTable {
    /** A zone's reference points and its range: from the previous zone's reference, exclusive, to its own. */
    public record Zone(int id, double reference, double low, double high) {}

    /**
     * One vanilla item.
     *
     * @param kind armor, weapon, consumable, tool, material or other
     * @param zone the earliest zone the vanilla world gives it in (0 is the oceans between zones), or null
     * @param grade steps against iron, for graded armor and weapons; null otherwise
     * @param slot an armor piece's slot, or null
     * @param physical an armor piece's Physical resistance (0 to 1), or 0
     * @param health an armor piece's Health bonus, or 0
     */
    public record Item(String id, String kind, Integer zone, Double grade, String slot, double physical, double health) {}

    private final String scaleVersion;
    private final String itemsFrom;
    private final double prOffset;
    private final double baseHp;
    private final double ironPhysical;
    private final double ironHealth;
    private final double freshArmorGrade;
    private final double freshWeaponGrade;
    private final double freshPoints;
    private final TreeMap<Integer, Zone> zones;
    private final Map<String, String> anomalies;
    private final Map<String, Item> items;
    private final Map<String, Long> amounts;

    private HytaleTable(Map<String, String[]> singles, TreeMap<Integer, Zone> zones, Map<String, String> anomalies, Map<String, Item> items,
                        Map<String, Long> amounts) {
        this.scaleVersion = field(singles, "scale")[1];
        this.itemsFrom = field(singles, "items_from")[1];
        this.prOffset = Double.parseDouble(field(singles, "pr_offset")[1]);
        this.baseHp = Double.parseDouble(field(singles, "base_hp")[1]);
        String[] iron = field(singles, "iron_set");
        this.ironPhysical = Double.parseDouble(iron[1]);
        this.ironHealth = Double.parseDouble(iron[2]);
        String[] fresh = field(singles, "fresh");
        this.freshArmorGrade = Double.parseDouble(fresh[1]);
        this.freshWeaponGrade = Double.parseDouble(fresh[2]);
        this.freshPoints = Double.parseDouble(fresh[3]);
        this.zones = zones;
        this.anomalies = Collections.unmodifiableMap(anomalies);
        this.items = Collections.unmodifiableMap(items);
        this.amounts = Collections.unmodifiableMap(amounts);
    }

    private static String[] field(Map<String, String[]> singles, String name) {
        String[] f = singles.get(name);
        if (f == null) throw new IllegalArgumentException("the power table has no " + name + " line");
        return f;
    }

    /** The table carried in the jar. */
    public static HytaleTable load() {
        try (InputStream in = HytaleTable.class.getResourceAsStream("hytale.txt")) {
            if (in == null) throw new IllegalStateException("hledjolf/power/hytale.txt is missing from the jar");
            return read(in);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Reads a table: tab-separated lines, {@code #} comments. */
    public static HytaleTable read(InputStream in) throws IOException {
        Map<String, String[]> singles = new HashMap<>();
        TreeMap<Integer, Zone> zones = new TreeMap<>();
        Map<String, String> anomalies = new HashMap<>();
        Map<String, Item> items = new HashMap<>();
        Map<String, Long> amounts = new HashMap<>();
        BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
        for (String line = r.readLine(); line != null; line = r.readLine()) {
            if (line.isEmpty() || line.startsWith("#")) continue;
            String[] f = line.split("\t", -1);
            switch (f[0]) {
                case "zone": {
                    int id = Integer.parseInt(f[1]);
                    zones.put(id, new Zone(id, Double.parseDouble(f[2]), Double.parseDouble(f[3]), Double.parseDouble(f[4])));
                    break;
                }
                case "anomaly":
                    anomalies.put(f[1], f[2]);
                    break;
                case "amount":
                    amounts.put(f[1], Long.valueOf(f[2]));
                    break;
                case "item":
                    items.put(f[1], new Item(f[1], f[2], f[3].equals("-") ? null : Integer.valueOf(f[3]), num(f[4]),
                            f[5].equals("-") ? null : f[5], orZero(num(f[6])), orZero(num(f[7]))));
                    break;
                default:
                    singles.put(f[0], f);
            }
        }
        return new HytaleTable(singles, zones, anomalies, items, amounts);
    }

    private static Double num(String s) {
        return s.equals("-") ? null : Double.valueOf(s);
    }

    private static double orZero(Double d) {
        return d == null ? 0.0 : d;
    }

    /** The scale's {@code format_version} the table was generated for. */
    public String scaleVersion() {
        return scaleVersion;
    }

    /** The game version the item stats were read from. */
    public String itemsFrom() {
        return itemsFrom;
    }

    public double prOffset() {
        return prOffset;
    }

    /** The base health the armor method assumes. */
    public double baseHp() {
        return baseHp;
    }

    /** The fresh player's points, the anchor: just under 0, shown as 0. */
    public double freshPoints() {
        return freshPoints;
    }

    /** The fresh player's weapon grade (a crude sword), for a player holding no graded weapon. */
    public double freshWeaponGrade() {
        return freshWeaponGrade;
    }

    public double freshArmorGrade() {
        return freshArmorGrade;
    }

    public Collection<Zone> zones() {
        return Collections.unmodifiableCollection(zones.values());
    }

    public Zone zone(int id) {
        return zones.get(id);
    }

    public Item item(String id) {
        return items.get(id);
    }

    public Collection<Item> items() {
        return items.values();
    }

    /** How many of a material would craft all the gear of the lowest zone whose gear takes it, or null (1.1). */
    public Long amount(String id) {
        return amounts.get(id);
    }

    /** {@code over} or {@code under} for an item on the generated anomalies list, else null. */
    public String anomaly(String id) {
        return anomalies.get(id);
    }

    /** The lowest zone whose range reaches these points; null above the top zone (beyond vanilla). */
    public Integer zoneForPoints(double points) {
        for (Zone z : zones.values()) if (points <= z.high() + 1e-9) return z.id();
        return null;
    }

    /**
     * Reference points of the next zone with a higher reference than this one (zones 2 and 3 share theirs, so zone 2
     * goes up to zone 4); above the top zone, the top reference plus one item grade step. Null for a zone not in
     * the table.
     */
    public Double tierUpPoints(int zone) {
        Zone own = zones.get(zone);
        if (own == null) return null;
        for (Zone z : zones.tailMap(zone, false).values()) if (z.reference() > own.reference() + 1e-9) return z.reference();
        return own.reference() + 2.0 * Scale.POINTS_PER_STEP;
    }

    /** An item's points from its grade, or null for an item without one. */
    public Double itemPoints(String id) {
        Item it = items.get(id);
        return it == null || it.grade() == null ? null : Scale.hytaleItemPoints(it.grade(), prOffset);
    }

    /**
     * The grade of a worn set: its effective health against the iron set's, effective health being
     * (base health + Health bonuses) / (1 − Physical resistance). No armor at all is the fresh player's. Infinite when
     * the resistances reach 100%.
     */
    public double armorGrade(double physical, double health) {
        if (physical >= 1.0) return Double.POSITIVE_INFINITY;
        double ehp = (baseHp + health) / Math.max(1e-9, 1.0 - physical);
        double iron = (baseHp + ironHealth) / Math.max(1e-9, 1.0 - ironPhysical);
        return Math.log(ehp / iron) / Math.log(Scale.STEP);
    }
}
