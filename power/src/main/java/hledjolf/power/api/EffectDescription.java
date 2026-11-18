package hledjolf.power.api;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * An effect to rate, in BuffEffects' neutral terms: its parts, its duration and its maximum strength.
 *
 * @param parts the effect's parts, at strength 1
 * @param durationSeconds how long it lasts; null for the whole fight (infinite, or a clock the fight can't see)
 * @param maxStrength the strongest a caller may apply it at; amounts scale by it (1 for none)
 * @param harmful true for an effect put on an enemy: its rating is then what it's worth to the side applying it
 */
public record EffectDescription(List<Part> parts, Double durationSeconds, double maxStrength, boolean harmful) {
    public EffectDescription {
        parts = List.copyOf(parts);
        if (!(maxStrength > 0) || !Double.isFinite(maxStrength)) throw new IllegalArgumentException("a strength is above 0: " + maxStrength);
    }

    /**
     * One part: its type ({@code outgoing}, {@code resist}, {@code stat}, {@code regen}, {@code instant}, {@code hit},
     * {@code damage_over_time}, {@code invulnerable}, {@code disable_actions}, {@code speed}, ...) and its fields as
     * BuffEffects reads them (numbers, strings, lists of strings).
     */
    public record Part(String type, Map<String, Object> fields) {
        public Part {
            fields = Collections.unmodifiableMap(new LinkedHashMap<>(fields));
        }

        /** A part from alternating field names and values. */
        public static Part of(String type, Object... kv) {
            Map<String, Object> m = new LinkedHashMap<>();
            for (int k = 0; k + 1 < kv.length; k += 2) m.put((String) kv[k], kv[k + 1]);
            return new Part(type, m);
        }

        public String str(String name) {
            Object v = fields.get(name);
            return v instanceof String ? (String) v : null;
        }

        public double num(String name, double fallback) {
            Object v = fields.get(name);
            return v instanceof Number ? ((Number) v).doubleValue() : fallback;
        }

        public List<String> strings(String name) {
            Object v = fields.get(name);
            List<String> out = new ArrayList<>();
            if (v instanceof List) for (Object o : (List<?>) v) if (o instanceof String) out.add((String) o);
            return out;
        }
    }
}
