package hledjolf.bonus;

import hledjolf.conditions.Jv;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Canonical JSON for fingerprints, as the loot rules write it (CD-C031): keys sorted at every level, no spaces, numbers
 * written by value ({@code 1}, {@code 1.0} and {@code 1.00} all write {@code 1}; {@code 0.50} writes {@code 0.5}).
 */
public final class Canonical {
    private Canonical() {}

    public static String json(Object v) {
        return Jv.write(normal(v));
    }

    /** A number by value: a whole number without a fraction, else its shortest decimal. */
    public static String number(double v) {
        return Jv.write(normal(BigDecimal.valueOf(v)));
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
}
