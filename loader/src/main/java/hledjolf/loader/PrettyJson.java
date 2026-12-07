package hledjolf.loader;

import hledjolf.conditions.Jv;
import java.util.List;
import java.util.Map;

/** JSON for people to read and edit: two spaces a level, and a short list or object of plain values on one line. */
final class PrettyJson {
    private static final int LINE = 100;

    private PrettyJson() {}

    static String write(Object v) {
        StringBuilder b = new StringBuilder();
        write(v, 0, b);
        return b.append('\n').toString();
    }

    private static void write(Object v, int depth, StringBuilder b) {
        boolean map = v instanceof Map<?, ?>;
        if (!map && !(v instanceof List<?>)) {
            b.append(Jv.write(v));
            return;
        }
        String one = Jv.write(v);
        boolean plain = (map ? ((Map<?, ?>) v).values() : (List<?>) v).stream().noneMatch(x -> x instanceof Map<?, ?> || x instanceof List<?>);
        if ((plain && one.length() + 2 * depth <= LINE) || one.length() == 2) {
            b.append(map && one.length() > 2 ? spaced((Map<?, ?>) v) : !map && one.length() > 2 ? spaced((List<?>) v) : one);
            return;
        }
        String in = "  ".repeat(depth + 1);
        b.append(map ? "{" : "[");
        boolean first = true;
        if (map) {
            for (Map.Entry<?, ?> e : ((Map<?, ?>) v).entrySet()) {
                b.append(first ? "\n" : ",\n").append(in).append(Jv.write(e.getKey())).append(": ");
                first = false;
                write(e.getValue(), depth + 1, b);
            }
        } else {
            for (Object x : (List<?>) v) {
                b.append(first ? "\n" : ",\n").append(in);
                first = false;
                write(x, depth + 1, b);
            }
        }
        b.append('\n').append("  ".repeat(depth)).append(map ? "}" : "]");
    }

    private static String spaced(Map<?, ?> m) {
        StringBuilder b = new StringBuilder("{ ");
        boolean first = true;
        for (Map.Entry<?, ?> e : m.entrySet()) {
            if (!first) b.append(", ");
            first = false;
            b.append(Jv.write(e.getKey())).append(": ").append(Jv.write(e.getValue()));
        }
        return b.append(" }").toString();
    }

    private static String spaced(List<?> l) {
        StringBuilder b = new StringBuilder("[");
        boolean first = true;
        for (Object x : l) {
            if (!first) b.append(", ");
            first = false;
            b.append(Jv.write(x));
        }
        return b.append("]").toString();
    }
}
