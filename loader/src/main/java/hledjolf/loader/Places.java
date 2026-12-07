package hledjolf.loader;

import hledjolf.conditions.Jv;
import hledjolf.loader.api.Entries;
import hledjolf.loader.api.FormatSpec.Place;
import java.util.List;
import java.util.Map;

/** What the places of a format's entries mean for one document or one entry. */
final class Places {
    private Places() {}

    /** Where the entries are, as a pointer into a file; for a file that's one entry, where its id is. */
    static String pointer(Entries e) {
        return e instanceof Entries.InMap m ? m.pointer() : e instanceof Entries.InList l ? l.pointer() : ((Entries.Whole) e).idPointer();
    }

    /** What every entry's pointer starts with ({@code /kits/*}), or null for a file that's one entry. */
    static String prefix(Entries e) {
        return e instanceof Entries.Whole ? null : pointer(e) + "/*";
    }

    /** An id an entry gives itself. {@code problem}: why it has none, and {@code code} for that. */
    record Own(String id, String code, String problem) {}

    /** The id in an entry of a list. */
    static Own ownId(Entries.InList e, Object entry) {
        if (!(entry instanceof Map<?, ?> m)) return new Own(null, "no_id", "isn't an object, so it has no " + String.join(" or ", e.id()));
        for (String field : e.id()) {
            Object v = m.get(field);
            if (v == null) continue;
            if (!(v instanceof String s)) return new Own(null, "bad_id", "has a " + field + " that isn't text: " + Jv.write(v));
            return new Own(e.id().size() == 1 ? s : field + ":" + s.replace('/', ':'), null, null);
        }
        return new Own(null, "no_id", "has no " + String.join(" or ", e.id()));
    }

    /** Where a place keeps an entry's id inside it, the id there, if any, must be the entry's. Null when it is. */
    static String wrongId(Place p, Map<?, ?> content, String local, String full) {
        if (p.where() instanceof Entries.InList l) {
            Own own = ownId(l, content);
            if (own.id() == null) return own.code().equals("no_id") ? null : "the content " + own.problem();
            return own.id().equals(local) || own.id().equals(full) ? null : "the content's id is " + Jv.write(own.id()) + ", not " + local;
        }
        Object in = p.where() instanceof Entries.Whole w ? Pointers.get(content, w.idPointer()) : null;
        return in == null || in.equals(local) || in.equals(full) ? null : "the content's id at " + pointer(p.where()) + " is " + Jv.write(in) + ", not " + local;
    }

    /** Where in a document an entry is: 0 or its place in the list; -1 when the document hasn't got it. */
    static int find(Entries e, Map<String, Object> doc, String local) {
        if (e instanceof Entries.InMap m) return Pointers.get(doc, m.pointer()) instanceof Map<?, ?> in && in.containsKey(local) ? 0 : -1;
        if (e instanceof Entries.InList l) {
            if (!(Pointers.get(doc, l.pointer()) instanceof List<?> in)) return -1;
            for (int i = 0; i < in.size(); i++) if (local.equals(ownId(l, in.get(i)).id())) return i;
            return -1;
        }
        return local.equals(Pointers.get(doc, ((Entries.Whole) e).idPointer())) ? 0 : -1;
    }
}
