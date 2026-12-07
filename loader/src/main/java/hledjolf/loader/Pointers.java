package hledjolf.loader;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** JSON Pointers into parsed JSON (maps and lists), and patterns of them, where {@code *} is any key or index. */
final class Pointers {
    private Pointers() {}

    /** A place found: the object or list it's in, the key or index there, its pointer, and what's there. */
    record Spot(Object parent, Object key, String pointer, Object value) {
        @SuppressWarnings("unchecked")
        void set(Object v) {
            if (parent instanceof Map<?, ?> m) ((Map<String, Object>) m).put((String) key, v);
            else if (parent instanceof List<?> l) ((List<Object>) l).set((Integer) key, v);
        }
    }

    /** Whether it's a pointer: empty, or starting with a slash. */
    static boolean valid(String p) {
        return p != null && (p.isEmpty() || p.charAt(0) == '/');
    }

    static List<String> parts(String pointer) {
        List<String> out = new ArrayList<>();
        if (pointer.isEmpty()) return out;
        for (String s : pointer.substring(1).split("/", -1)) out.add(s.replace("~1", "/").replace("~0", "~"));
        return out;
    }

    static String escape(String key) {
        return key.replace("~", "~0").replace("/", "~1");
    }

    /** What's at a pointer, or null. */
    static Object get(Object doc, String pointer) {
        Object at = doc;
        for (String p : parts(pointer)) {
            if (at instanceof Map<?, ?> m) at = m.get(p);
            else if (at instanceof List<?> l) {
                Integer i = index(p, l.size());
                at = i == null ? null : l.get(i);
            } else {
                return null;
            }
        }
        return at;
    }

    /** Every place a pattern matches, in the document's order. */
    static List<Spot> find(Object doc, String pattern) {
        List<Spot> out = new ArrayList<>();
        find(doc, null, null, "", parts(pattern), 0, out);
        return out;
    }

    private static void find(Object at, Object parent, Object key, String pointer, List<String> parts, int i, List<Spot> out) {
        if (i == parts.size()) {
            out.add(new Spot(parent, key, pointer, at));
            return;
        }
        String p = parts.get(i);
        if (at instanceof Map<?, ?> m) {
            if (p.equals("*")) m.forEach((k, v) -> find(v, at, k, pointer + "/" + escape((String) k), parts, i + 1, out));
            else if (m.containsKey(p)) find(m.get(p), at, p, pointer + "/" + escape(p), parts, i + 1, out);
        } else if (at instanceof List<?> l) {
            if (p.equals("*")) {
                for (int n = 0; n < l.size(); n++) find(l.get(n), at, n, pointer + "/" + n, parts, i + 1, out);
            } else {
                Integer n = index(p, l.size());
                if (n != null) find(l.get(n), at, n, pointer + "/" + n, parts, i + 1, out);
            }
        }
    }

    private static Integer index(String p, int size) {
        if (!p.matches("0|[1-9][0-9]{0,8}")) return null;
        int i = Integer.parseInt(p);
        return i < size ? i : null;
    }
}
