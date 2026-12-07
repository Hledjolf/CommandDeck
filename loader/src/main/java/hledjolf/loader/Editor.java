package hledjolf.loader;

import hledjolf.conditions.Jv;
import hledjolf.loader.api.Entries;
import hledjolf.loader.api.FormatSpec;
import hledjolf.loader.api.FormatSpec.Place;
import hledjolf.loader.api.Report;
import hledjolf.loader.api.WriteIntent;
import hledjolf.loader.api.Written;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Where an editor's change goes ({@code loader.md}, "Writing content"): into the mod's own source when it's open from there; into
 * the server's {@code default} folder for a new id; into the server's overrides for an installed mod's. An entry that's already in
 * a file of that place is changed there; a new one gets a file of its own, or the overrides' {@code editor.json}.
 */
final class Editor {
    /** Names Windows keeps for itself, whatever the extension. */
    private static final Pattern RESERVED = Pattern.compile("(?i)^(con|prn|aux|nul|com[0-9]|lpt[0-9])(\\..*)?$");
    private final LoaderService loader;

    Editor(LoaderService loader) {
        this.loader = loader;
    }

    private static final class No extends Exception {
        private static final long serialVersionUID = 1L;

        No(String reason) {
            super(reason);
        }
    }

    synchronized Written write(String format, String entryJson, WriteIntent intent) {
        try {
            FormatSpec f = loader.format(format);
            if (f == null) throw new No("unknown_format: no engine registered " + format);
            if (intent == null || intent.id() == null) throw new No("invalid: an edit needs the id it's about");
            String id = intent.id();
            boolean full = id.indexOf('/') >= 0;
            if (full ? !Ids.isFull(id) : !Ids.isShort(id)) throw new No("invalid: " + Jv.write(id) + " isn't an id");
            String local = full ? Ids.localOf(id) : id;
            Map<String, Object> given = intent.disable() ? null : object(entryJson);
            if (intent.source() != null) {
                return inFile(f, Trees.folder(intent.source()), "", local, full ? id : null, given, intent.place(), Written.Where.SOURCE, full ? id : local);
            }
            if (!full || Ids.modOf(id).equals(Ids.DEFAULT)) {
                return inFile(f, loader.host().ecosystem(), Ids.DEFAULT + "/", local, full ? id : null, given, intent.place(), Written.Where.DEFAULT, Ids.DEFAULT + "/" + local);
            }
            return override(f, id, given);
        } catch (No e) {
            return Written.refused(e.getMessage());
        } catch (IOException e) {
            return Written.refused("io: " + e.getMessage());
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> object(String json) throws No {
        Object v;
        try {
            v = Jv.parse(json == null ? "" : json);
        } catch (Jv.ParseException | StackOverflowError e) {
            throw new No("invalid: the entry isn't JSON (" + e.getMessage() + ")");
        }
        if (!(v instanceof Map<?, ?>)) throw new No("invalid: an entry is an object");
        return (Map<String, Object>) v;
    }

    /** An entry as its place writes it: with its id in it where the place keeps it there. Null stays null. */
    private static Map<String, Object> content(FormatSpec f, Place p, Map<String, Object> m, String local, String full) throws No {
        if (m == null) return null;
        String wrong = Places.wrongId(p, m, local, full);
        if (wrong != null) throw new No("invalid: " + wrong);
        if (p.where() instanceof Entries.InList e) {
            // An id made of what the entry is about is written by writing that.
            if (e.id().size() > 1) {
                if (Places.ownId(e, m).id() == null) throw new No("invalid: the content has no " + String.join(" or ", e.id()) + ", which its id is made of");
                return m;
            }
            String field = e.id().get(0);
            Map<String, Object> first = new LinkedHashMap<>();
            first.put(field, local);
            m.forEach(first::putIfAbsent);
            first.put(field, local);
            return first;
        }
        if (p.where() instanceof Entries.Whole e) {
            if (Pointers.get(m, e.idPointer()) == null) throw new No("invalid: the document has no id at " + e.idPointer());
            Map<String, Object> first = new LinkedHashMap<>();
            first.put("format", m.getOrDefault("format", f.format()));
            first.put("format_version", m.getOrDefault("format_version", newest(f)));
            m.forEach(first::putIfAbsent);
            return first;
        }
        return m;
    }

    private static String newest(FormatSpec f) {
        return f.versions().get(f.versions().size() - 1).replace("*", "0");
    }

    private static String fileName(String local) {
        String n = Ids.folder(local);
        return (RESERVED.matcher(n).matches() ? "_" + n : n) + ".json";
    }

    // ---- a mod's source, and the default folder ------------------------------------------------------------------

    /** Changes the entry in the file it's in, adds it in a file of its own, or takes it out ({@code content} null). */
    @SuppressWarnings("unchecked")
    private static Written inFile(FormatSpec f, Tree t, String under, String local, String full, Map<String, Object> given, String at, Written.Where where, String id)
        throws IOException, No {
        List<String> folders = new ArrayList<>(List.of("sidecars/" + f.format()));
        folders.addAll(f.folders());
        for (String folder : folders) {
            for (String path : t.list(under + folder)) {
                if (!path.endsWith(".json")) continue;
                Object doc;
                try {
                    doc = Jv.parse(t.read(path));
                } catch (Jv.ParseException | StackOverflowError e) {
                    continue; // the loader tells of it; it has no entry to change
                }
                if (!(doc instanceof Map<?, ?>)) continue;
                for (Place p : f.places()) {
                    int n = Places.find(p.where(), (Map<String, Object>) doc, local);
                    if (n < 0) continue;
                    Map<String, Object> content = content(f, p, given, local, full);
                    if (p.where() instanceof Entries.Whole) doc = content;
                    else change(p.where(), (Map<String, Object>) doc, local, n, content);
                    if (doc == null) throw new No("invalid: " + t.show(path) + " is this one entry; delete the file");
                    t.write(path, PrettyJson.write(doc));
                    return new Written(true, where, id, t.show(path), null);
                }
            }
        }
        if (given == null) throw new No("unknown_id: no file of " + f.format() + " there has " + local);
        Place p = newPlace(f, at, given, local);
        Map<String, Object> content = content(f, p, given, local, full);
        Map<String, Object> doc = content;
        if (!(p.where() instanceof Entries.Whole)) {
            doc = new LinkedHashMap<>();
            doc.put("format", f.format());
            doc.put("format_version", newest(f));
            container(p.where(), doc, local, content);
        }
        String path = under + "sidecars/" + f.format() + "/" + fileName(local);
        // A file of that name that isn't this entry's stays as it is.
        for (int n = 2; !t.list(path).isEmpty(); n++) path = under + "sidecars/" + f.format() + "/" + fileName(local).replace(".json", "_" + n + ".json");
        t.write(path, PrettyJson.write(doc));
        return new Written(true, where, id, t.show(path), null);
    }

    /** Where a new entry goes: the format's one place, the one the editor named, or the one whose ids are made as this one is. */
    private static Place newPlace(FormatSpec f, String at, Map<String, Object> given, String local) throws No {
        if (at != null) {
            for (Place p : f.places()) if (Places.pointer(p.where()).equals(at)) return p;
            throw new No("invalid: " + f.format() + " keeps no entries at " + at);
        }
        if (f.places().size() == 1) return f.places().get(0);
        for (Place p : f.places()) {
            if (p.where() instanceof Entries.InList l && l.id().size() > 1 && local.equals(Places.ownId(l, given).id())) return p;
        }
        throw new No("invalid: " + f.format() + " keeps entries in several places (" + String.join(", ", f.places().stream().map(p -> Places.pointer(p.where())).toList())
            + "), and the edit doesn't say where a new one goes");
    }

    /** Changes or removes the entry a document has at {@code n}. */
    @SuppressWarnings("unchecked")
    private static void change(Entries e, Map<String, Object> doc, String local, int n, Map<String, Object> content) {
        Object in = Pointers.get(doc, Places.pointer(e));
        if (in instanceof Map<?, ?> m) {
            if (content == null) m.remove(local);
            else ((Map<String, Object>) m).put(local, content);
        } else if (in instanceof List<?> l) {
            if (content == null) l.remove(n);
            else ((List<Object>) l).set(n, content);
        }
    }

    /** Puts a first entry where the format keeps them. */
    @SuppressWarnings("unchecked")
    private static void container(Entries e, Map<String, Object> doc, String local, Map<String, Object> content) {
        boolean map = e instanceof Entries.InMap;
        String pointer = Places.pointer(e);
        Object entries = map ? new LinkedHashMap<>(Map.of(local, content)) : new ArrayList<Object>(List.of(content));
        List<String> parts = Pointers.parts(pointer);
        Map<String, Object> at = doc;
        for (int i = 0; i < parts.size() - 1; i++) at = (Map<String, Object>) at.computeIfAbsent(parts.get(i), k -> new LinkedHashMap<String, Object>());
        if (parts.isEmpty()) doc.putAll((Map<String, Object>) entries);
        else at.put(parts.get(parts.size() - 1), entries);
    }

    // ---- overrides ------------------------------------------------------------------------------------------------

    @SuppressWarnings("unchecked")
    private Written override(FormatSpec f, String id, Map<String, Object> given) throws IOException, No {
        String mod = Ids.modOf(id);
        LoaderService.Mod installed = null;
        for (LoaderService.Mod m : loader.host().mods()) if (m.id().equals(mod)) installed = m;
        if (installed == null) throw new No("unknown_id: " + mod + " isn't installed");
        Report.Entry known = null;
        for (Report.Entry e : loader.report().entries()) if (known == null && e.format().equals(f.format()) && e.id().equals(id)) known = e;
        if (known == null) throw new No("unknown_id: " + mod + " has no " + id + ". A new id goes in default: write it as " + Ids.localOf(id));
        Place place = f.places().get(0);
        for (Place p : f.places()) {
            if (known.kind() == null || !p.kinds().contains(known.kind())) continue;
            place = p;
            break;
        }
        Map<String, Object> content = content(f, place, given, Ids.localOf(id), id);
        Map<String, Object> mine = new LinkedHashMap<>();
        mine.put("of", f.format());
        mine.put("id", id);
        mine.put("based_on", installed.version());
        if (content == null) mine.put("disabled", true);
        else mine.put("content", content);
        Tree t = loader.host().ecosystem();
        String folder = "overrides/" + Ids.folder(mod) + "/";
        // The one that applies now is the last: change it, so this edit is what applies.
        String path = null;
        Map<String, Object> doc = null;
        int at = -1;
        for (String p : t.list(folder)) {
            if (!p.endsWith(".json")) continue;
            Object d;
            try {
                d = Jv.parse(t.read(p));
            } catch (Jv.ParseException | StackOverflowError e) {
                if (p.equals(folder + "editor.json")) throw new No("io: " + t.show(p) + " isn't JSON, so it's left alone (" + e.getMessage() + ")");
                continue;
            }
            if (!(d instanceof Map<?, ?> m) || !(m.get("overrides") instanceof List<?> l)) continue;
            for (int i = 0; i < l.size(); i++) {
                if (!(l.get(i) instanceof Map<?, ?> o) || !id.equals(o.get("id")) || !f.format().equals(o.get("of"))) continue;
                path = p;
                doc = (Map<String, Object>) d;
                at = i;
            }
            if (path == null && p.equals(folder + "editor.json")) doc = (Map<String, Object>) d;
        }
        if (path != null) {
            ((List<Object>) doc.get("overrides")).set(at, mine);
        } else {
            path = folder + "editor.json";
            if (doc == null) {
                doc = new LinkedHashMap<>();
                doc.put("format", Pass.OVERRIDES);
                doc.put("format_version", Pass.OVERRIDES_VERSION);
                doc.put("overrides", new ArrayList<Object>());
            }
            ((List<Object>) doc.get("overrides")).add(mine);
        }
        t.write(path, PrettyJson.write(doc));
        return new Written(true, Written.Where.OVERRIDE, id, t.show(path), null);
    }
}
