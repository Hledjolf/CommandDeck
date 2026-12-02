package hledjolf.loot;

import hledjolf.conditions.Jv;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * The fingerprint of the rules behind a drop ({@code loot.md}, "The fingerprint"): for every rule that touched it, its
 * owner, name, kind, canonical rule JSON and, for a gate, whether it was open; sorted by owner, then name; written as
 * one canonical JSON array; the first 16 hex characters of its SHA-256. {@code ""} when no rule touched the drop.
 */
final class Fingerprint {
    private Fingerprint() {}

    /** A rule that touched a drop, and for a gate whether it was open (null for other kinds). */
    record Touch(Rule rule, Boolean open) {}

    static final Comparator<Touch> ORDER = Comparator.comparing((Touch t) -> t.rule().owner).thenComparing(t -> t.rule().name);

    static String of(List<Touch> touched) {
        return of(touched, List.of());
    }

    /** An entry, with what it's sorted by: owner, then name, then the entry's own text (for two with the same name). */
    private record Entry(String owner, String name, String text) {}

    /**
     * With the outside bonus contributions to the drop kinds as {@code bonus} entries in the same array (bonus.md, "How
     * the loot rules use it"). Loot's own entries don't change, so a drop with no outside bonus keeps its fingerprint.
     */
    static String of(List<Touch> touched, List<hledjolf.bonus.BonusService.Part> bonus) {
        List<Entry> entries = new ArrayList<>();
        for (Touch t : touched) {
            Rule r = t.rule();
            // Keys in sorted order: kind, name, open (a gate's), owner, rule.
            StringBuilder b = new StringBuilder();
            b.append("{\"kind\":").append(Jv.write(kind(r))).append(",\"name\":").append(Jv.write(r.name));
            if (t.open() != null) b.append(",\"open\":").append(t.open());
            b.append(",\"owner\":").append(Jv.write(r.owner)).append(",\"rule\":").append(r.canonical).append('}');
            entries.add(new Entry(r.owner, r.name, b.toString()));
        }
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (hledjolf.bonus.BonusService.Part p : bonus) {
            String text = hledjolf.bonus.BonusService.lootEntry(p);
            if (seen.add(text)) entries.add(new Entry(p.owner(), p.name(), text));
        }
        if (entries.isEmpty()) return "";
        entries.sort(Comparator.comparing(Entry::owner).thenComparing(Entry::name).thenComparing(Entry::text));
        StringBuilder b = new StringBuilder("[");
        for (int i = 0; i < entries.size(); i++) b.append(i > 0 ? "," : "").append(entries.get(i).text());
        b.append(']');
        return sha256(b.toString()).substring(0, 16);
    }

    private static String kind(Rule r) {
        return switch (r.kind) {
            case GATE -> "gate";
            case SCALE -> "scale";
            case ADD -> "add";
            case SWAP -> "swap";
        };
    }

    /** Canonical JSON: keys sorted, no spaces, numbers by value (1, 1.0 and 1.00 all write {@code 1}). */
    static String canonical(Object v) {
        return Jv.write(normal(v));
    }

    private static Object normal(Object v) {
        if (v instanceof Map<?, ?> m) {
            Map<String, Object> out = new TreeMap<>();
            m.forEach((k, x) -> out.put(String.valueOf(k), normal(x)));
            return out;
        }
        if (v instanceof List<?> l) {
            List<Object> out = new ArrayList<>(l.size());
            for (Object x : l) out.add(normal(x));
            return out;
        }
        if (v instanceof BigDecimal d) {
            BigDecimal s = d.signum() == 0 ? BigDecimal.ZERO : d.stripTrailingZeros();
            if (s.scale() <= 0) {
                try {
                    return s.longValueExact();
                } catch (ArithmeticException e) {
                    return s;
                }
            }
            return s;
        }
        return v;
    }

    static String sha256(String text) {
        try {
            byte[] h = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder b = new StringBuilder(h.length * 2);
            for (byte x : h) b.append(Character.forDigit((x >> 4) & 0xf, 16)).append(Character.forDigit(x & 0xf, 16));
            return b.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("no SHA-256", e);
        }
    }
}
