package hledjolf.loader;

import hledjolf.conditions.Jv;
import hledjolf.loader.api.Candidate;
import hledjolf.loader.api.Dormant;
import hledjolf.loader.api.Entries;
import hledjolf.loader.api.FormatSpec;
import hledjolf.loader.api.Grant;
import hledjolf.loader.api.LoadedEntry;
import hledjolf.loader.api.Problem;
import hledjolf.loader.api.Report;
import hledjolf.loader.api.Report.Status;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * One load of every format, in the two passes of {@code loader.md}, "The steps, in order". The first finds and reads every
 * file, splits it into entries with full ids, and applies the server's overrides. The second resolves references against all
 * of that, asks each engine to check its entries, and holds them to the power curve. Nothing a file or an engine does stops
 * another's: each failure is kept, with the file, the id and the reason. Used once, on one thread; it changes nothing outside.
 */
final class Pass {
    static final String OVERRIDES = "hledjolf.loader.overrides";
    static final String OVERRIDES_VERSION = "1.0";
    private static final Pattern FORMAT_ID = Pattern.compile("^[a-z][a-z0-9_]*\\.[a-z][a-z0-9_.-]*$");
    private static final Pattern VERSION = Pattern.compile("^[0-9]+(\\.[0-9]+){1,2}([-+].+)?$");

    /** An entry on its way through. */
    static final class Item {
        final FormatSpec spec;
        /** Where its file keeps it: what kind it can be, and which references are its. */
        final FormatSpec.Place place;
        final String id;
        final String mod;
        String file;
        String kind;
        Object content;
        boolean overridden;
        Status status;
        String code;
        String pointer;
        String message;
        final List<Dormant> dormant = new ArrayList<>();
        /** References that name something known, to see at the end whether it loaded. */
        private final List<Ref> found = new ArrayList<>();
        /** True once its second pass is done: what it came to stands. */
        boolean judged;

        Item(FormatSpec spec, FormatSpec.Place place, String id, String mod, String file) {
            this.spec = spec;
            this.place = place;
            this.id = id;
            this.mod = mod;
            this.file = file;
        }

        void refuse(String why, String at, String text) {
            status = Status.REFUSED;
            code = why;
            pointer = at;
            message = text;
        }
    }

    private record Ref(String pointer, Item target, String kind) {}

    private final List<FormatSpec> formats;
    private final Map<String, Set<String>> declared;
    private final LoaderService.Host host;
    private final PowerCheck power;
    private final List<LoaderService.Mod> mods = new ArrayList<>();
    private final Map<String, LoaderService.Mod> installed = new TreeMap<>();

    /** Every entry, by format, in order. */
    final Map<String, List<Item>> items = new TreeMap<>();
    private final Map<String, Map<String, Item>> byId = new TreeMap<>();
    /** Entries by kind and id, of every format. */
    private final Map<String, Map<String, Item>> byKind = new TreeMap<>();
    private final Set<String> kinds = new HashSet<>();

    final List<Report.FileProblem> files = new ArrayList<>();
    final List<Report.OverrideProblem> overrides = new ArrayList<>();
    final List<Report.Overruled> overruled = new ArrayList<>();
    final List<Report.Warning> warnings = new ArrayList<>();
    final List<Report.Waiting> waiting = new ArrayList<>();

    /** {@code done}: entries an earlier load of this start already handed over, by format; they stay as they are. */
    Pass(Collection<FormatSpec> formats, Map<String, Set<String>> declared, LoaderService.Host host, PowerCheck power, Map<String, List<Item>> done) {
        this.formats = new ArrayList<>(formats);
        this.formats.sort(java.util.Comparator.comparing(f -> f.format()));
        this.declared = declared;
        this.host = host;
        this.power = power;
        done.forEach((f, l) -> items.put(f, new ArrayList<>(l)));
    }

    // ---- pass 1 ---------------------------------------------------------------------------------------------------

    void first() {
        for (LoaderService.Mod m : host.mods()) {
            if (m.id() == null || m.id().equals(Ids.DEFAULT)) continue;
            // The same mod twice can't be: the game refuses it. The first stands.
            installed.putIfAbsent(m.id(), m);
        }
        LoaderService.Mod own = new LoaderService.Mod(Ids.DEFAULT, "", Trees.under(host.ecosystem(), Ids.DEFAULT + "/"));
        installed.put(Ids.DEFAULT, own);
        mods.addAll(installed.values());
        for (FormatSpec f : formats) {
            kinds.addAll(f.kinds());
            boolean done = items.containsKey(f.format());
            List<Item> mine = items.computeIfAbsent(f.format(), k -> new ArrayList<>());
            if (done) continue;
            for (LoaderService.Mod m : mods) read(f, m, mine);
        }
        kinds.addAll(declared.keySet());
        waiting();
        for (FormatSpec f : formats) {
            Map<String, Item> ids = byId.computeIfAbsent(f.format(), k -> new LinkedHashMap<>());
            for (Item i : items.get(f.format())) {
                Item before = ids.putIfAbsent(i.id, i);
                if (before != null && i.status == null) i.refuse("duplicate", "", "the id is already taken by " + before.file + " of " + before.mod);
            }
        }
        overrides();
        for (FormatSpec f : formats) extras(f);
        for (Map<String, Item> ids : byId.values()) {
            for (Item i : ids.values()) if (i.kind != null) byKind.computeIfAbsent(i.kind, k -> new LinkedHashMap<>()).putIfAbsent(i.id, i);
        }
    }

    private void read(FormatSpec f, LoaderService.Mod m, List<Item> out) {
        Set<String> paths = new TreeSet<>();
        List<String> places = new ArrayList<>(List.of("sidecars/" + f.format()));
        places.addAll(f.folders());
        for (String place : places) {
            try {
                for (String p : m.files().list(place)) if (p.endsWith(".json")) paths.add(p);
            } catch (IOException | RuntimeException e) {
                files.add(new Report.FileProblem(f.format(), m.id(), place, "unreadable", "can't be listed: " + e.getMessage()));
            }
        }
        for (String path : paths) {
            Map<String, Object> doc = document(f, m.id(), path, m.files());
            if (doc != null) split(f, m.id(), path, doc, out);
        }
    }

    /** A file as a document of a format, or null, with why in {@link #files}. */
    private Map<String, Object> document(FormatSpec f, String mod, String path, Tree tree) {
        Object doc;
        try {
            doc = Jv.parse(tree.read(path));
        } catch (Jv.ParseException e) {
            return bad(f, mod, path, "bad_json", "not JSON (" + e.getMessage() + ")");
        } catch (StackOverflowError e) {
            return bad(f, mod, path, "bad_json", "nested too deep");
        } catch (IOException | RuntimeException e) {
            return bad(f, mod, path, "unreadable", "can't be read: " + e.getMessage());
        }
        return document(f, mod, path, doc);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> document(FormatSpec f, String mod, String path, Object doc) {
        if (!(doc instanceof Map<?, ?> m)) return bad(f, mod, path, "not_an_object", "should be a JSON object with format " + f.format());
        Object name = m.get("format"), version = m.get("format_version");
        if (!f.format().equals(name) && !(name instanceof String s && f.alsoNamed().contains(s))) {
            return bad(f, mod, path, "wrong_format", "/format should be " + f.format() + (name == null ? ", and there is none" : ", not " + Jv.write(name)));
        }
        if (!(version instanceof String v) || !reads(f, v)) {
            return bad(f, mod, path, "unknown_version", "/format_version " + (version == null ? "is missing" : Jv.write(version) + " isn't one this server reads")
                + " (" + String.join(", ", f.versions()) + ")");
        }
        return (Map<String, Object>) doc;
    }

    private static boolean reads(FormatSpec f, String version) {
        for (String v : f.versions()) {
            if (v.equals(version) || (v.endsWith(".*") && version.matches("[0-9]+\\.[0-9]+") && version.startsWith(v.substring(0, v.length() - 1)))) return true;
        }
        return false;
    }

    private Map<String, Object> bad(FormatSpec f, String mod, String path, String code, String message) {
        files.add(new Report.FileProblem(f.format(), mod, path, code, message));
        return null;
    }

    private void split(FormatSpec f, String mod, String path, Map<String, Object> doc, List<Item> out) {
        boolean several = f.places().size() > 1, any = false;
        for (FormatSpec.Place p : f.places()) {
            // Of several places, a file has those it needs.
            if (several && Pointers.get(doc, Places.pointer(p.where())) == null) continue;
            any = true;
            split(f, p, mod, path, doc, out);
        }
        if (!any) bad(f, mod, path, "no_entries", "there's nothing at any of " + String.join(", ", f.places().stream().map(p -> Places.pointer(p.where())).toList()));
    }

    private void split(FormatSpec f, FormatSpec.Place p, String mod, String path, Map<String, Object> doc, List<Item> out) {
        if (p.where() instanceof Entries.InMap e) {
            if (!(Pointers.get(doc, e.pointer()) instanceof Map<?, ?> m)) {
                bad(f, mod, path, "no_entries", "there's no object at " + e.pointer());
                return;
            }
            m.forEach((k, v) -> out.add(item(f, p, mod, path, (String) k, v)));
        } else if (p.where() instanceof Entries.InList e) {
            if (!(Pointers.get(doc, e.pointer()) instanceof List<?> l)) {
                bad(f, mod, path, "no_entries", "there's no list at " + e.pointer());
                return;
            }
            int n = 0;
            for (Object v : l) {
                String at = e.pointer() + "/" + n++;
                Places.Own own = Places.ownId(e, v);
                if (own.id() != null) out.add(item(f, p, mod, path, own.id(), v));
                else bad(f, mod, path, own.code(), at + " " + own.problem());
            }
        } else if (p.where() instanceof Entries.Whole e) {
            Object id = Pointers.get(doc, e.idPointer());
            if (id instanceof String s) out.add(item(f, p, mod, path, s, doc));
            else if (id == null) bad(f, mod, path, "no_id", "there's no id at " + e.idPointer());
            else bad(f, mod, path, "bad_id", "the id at " + e.idPointer() + " isn't text: " + Jv.write(id));
        }
    }

    private Item item(FormatSpec f, FormatSpec.Place p, String mod, String path, String id, Object content) {
        Item i = new Item(f, p, mod + "/" + id, mod, path);
        if (p.kindAt() == null) i.kind = p.kind();
        if (!Ids.isShort(id)) i.refuse("bad_id", "", "an id in a file is short, without / or spaces: " + Jv.write(id));
        else if (!(content instanceof Map<?, ?>)) i.refuse("invalid", "", "should be an object");
        else kind(i, content);
        i.content = content;
        return i;
    }

    private void kind(Item i, Object content) {
        FormatSpec.Place p = i.place;
        if (p.kindAt() == null) {
            i.kind = p.kind();
            return;
        }
        Object k = Pointers.get(content, p.kindAt());
        if (k instanceof String s && p.kinds().contains(s)) i.kind = s;
        else i.refuse("unknown_kind", p.kindAt(), "should be one of " + String.join(", ", p.kinds()) + (k == null ? ", and there is none" : ", not " + Jv.write(k)));
    }

    /** Files for a format nobody registered are never read: one line per format and mod. */
    private void waiting() {
        for (LoaderService.Mod m : mods) {
            Map<String, Integer> by = new TreeMap<>();
            List<String> all;
            try {
                all = m.files().list("sidecars");
            } catch (IOException | RuntimeException e) {
                files.add(new Report.FileProblem(null, m.id(), "sidecars", "unreadable", "can't be listed: " + e.getMessage()));
                continue;
            }
            for (String p : all) {
                if (!p.endsWith(".json")) continue;
                String[] parts = p.split("/", 3);
                if (parts.length < 3 || formats.stream().anyMatch(f -> p.startsWith("sidecars/" + f.format() + "/")
                    || f.folders().stream().anyMatch(d -> p.equals(d) || p.startsWith(d + "/")))) continue;
                by.merge(parts[1], 1, Integer::sum);
            }
            by.forEach((format, n) -> waiting.add(new Report.Waiting(format, m.id(), n)));
        }
        waiting.sort(java.util.Comparator.comparing(Report.Waiting::format).thenComparing(Report.Waiting::mod));
    }

    // ---- overrides ------------------------------------------------------------------------------------------------

    /** An override that applies, unless a later one of the same id does. {@code content} is null to disable. */
    private record Change(String file, int index, Item of, String basedOn, Object content) {}

    private void overrides() {
        Map<String, String> folders = new TreeMap<>();
        for (String id : installed.keySet()) if (!id.equals(Ids.DEFAULT)) folders.put(Ids.folder(id), id);
        List<String> paths;
        try {
            paths = new ArrayList<>(host.ecosystem().list("overrides"));
        } catch (IOException | RuntimeException e) {
            overrides.add(new Report.OverrideProblem("overrides", -1, null, "unreadable", "can't be listed: " + e.getMessage()));
            return;
        }
        paths.sort(null);
        Map<Item, Change> wins = new LinkedHashMap<>();
        for (String path : paths) {
            if (!path.endsWith(".json")) continue;
            String file = path.substring("overrides/".length());
            String[] parts = file.split("/", 2);
            if (parts.length < 2) {
                overrides.add(new Report.OverrideProblem(file, -1, null, "wrong_mod", "an override file goes in a folder named for the mod it's about"));
                continue;
            }
            for (Change o : overrideFile(path, file, parts[0], folders.get(parts[0]))) {
                Change before = wins.remove(o.of);
                if (before != null) overruled.add(new Report.Overruled(before.file, before.index, o.of.id, file));
                wins.put(o.of, o);
            }
        }
        for (Change o : wins.values()) {
            Item i = o.of;
            String now = installed.get(i.mod).version();
            if (!Ids.release(o.basedOn).equals(Ids.release(now))) {
                Boolean older = Ids.older(o.basedOn, now);
                warnings.add(new Report.Warning(Boolean.FALSE.equals(older) ? "based_on_newer" : "based_on_older", i.id, o.basedOn, now,
                    "your override of " + i.id + " is based on version " + o.basedOn + "; it's now " + now));
            }
            // An entry handed over before the assets loaded keeps what it was handed with.
            if (i.judged) continue;
            i.overridden = true;
            i.file = o.file;
            i.status = null;
            i.code = i.pointer = i.message = null;
            if (o.content == null) {
                i.status = Status.DISABLED;
            } else {
                i.content = o.content;
                i.kind = null;
                kind(i, o.content);
            }
        }
    }

    private List<Change> overrideFile(String path, String file, String folder, String mod) {
        List<Change> out = new ArrayList<>();
        Object doc;
        try {
            doc = Jv.parse(host.ecosystem().read(path));
        } catch (Jv.ParseException | StackOverflowError e) {
            overrides.add(new Report.OverrideProblem(file, -1, null, "bad_json", "not JSON (" + e.getMessage() + ")"));
            return out;
        } catch (IOException | RuntimeException e) {
            overrides.add(new Report.OverrideProblem(file, -1, null, "unreadable", "can't be read: " + e.getMessage()));
            return out;
        }
        String why = !(doc instanceof Map<?, ?> m) ? "should be a JSON object"
            : !OVERRIDES.equals(m.get("format")) ? "/format should be " + OVERRIDES
            : !OVERRIDES_VERSION.equals(m.get("format_version")) ? "/format_version should be " + OVERRIDES_VERSION
            : !(m.get("overrides") instanceof List<?>) ? "/overrides should be a list" : null;
        if (why != null) {
            overrides.add(new Report.OverrideProblem(file, -1, null, "invalid", why));
            return out;
        }
        int n = 0;
        for (Object o : (List<?>) ((Map<?, ?>) doc).get("overrides")) {
            Change ok = change(file, folder, mod, n, o);
            if (ok != null) out.add(ok);
            n++;
        }
        return out;
    }

    private Change change(String file, String folder, String mod, int n, Object raw) {
        if (!(raw instanceof Map<?, ?> o)) return no(file, n, null, "invalid", "should be an object");
        Object of = o.get("of"), id = o.get("id"), based = o.get("based_on"), content = o.get("content"), disabled = o.get("disabled");
        String name = id instanceof String s ? s : null;
        for (Object k : o.keySet()) if (!Set.of("of", "id", "based_on", "content", "disabled").contains(k)) return no(file, n, name, "invalid", "/" + k + " isn't a field of an override");
        if (!(of instanceof String f) || !FORMAT_ID.matcher(f).matches()) return no(file, n, name, "invalid", "/of should be a format's id");
        if (!Ids.isFull(name)) return no(file, n, name, "invalid", "/id should be a full id, <mod id>/<id>");
        if (!(based instanceof String b) || !VERSION.matcher(b).matches()) return no(file, n, name, "invalid", "/based_on should be the version of the mod you changed it from");
        if (disabled != null && !Boolean.TRUE.equals(disabled)) return no(file, n, name, "invalid", "/disabled should be true, or left out");
        if ((content == null) == (disabled == null)) return no(file, n, name, "invalid", "an override has content, or disabled: true");
        if (content != null && !(content instanceof Map<?, ?>)) return no(file, n, name, "invalid", "/content should be the whole entry, an object");
        if (!Ids.folder(Ids.modOf(name)).equals(folder)) return no(file, n, name, "wrong_mod", "this folder is for " + (mod == null ? folder : mod) + ", and the id belongs to " + Ids.modOf(name));
        if (mod == null) return no(file, n, name, "mod_missing", Ids.modOf(name) + " isn't installed");
        Map<String, Item> ids = byId.get(f);
        if (ids == null) return no(file, n, name, "unknown_format", "no installed engine registered the format " + f);
        Item i = ids.get(name);
        if (i == null) return no(file, n, name, "not_in_mod", mod + " has no " + name + " to override. New content goes in the folder ecosystem/default/sidecars/" + f);
        String wrong = content == null ? null : Places.wrongId(i.place, (Map<?, ?>) content, Ids.localOf(name), name);
        if (wrong != null) return no(file, n, name, "invalid", wrong);
        return new Change(file, n, i, b, content);
    }

    private Change no(String file, int n, String id, String code, String message) {
        overrides.add(new Report.OverrideProblem(file, n, id, code, message));
        return null;
    }

    /**
     * Whole files of a format's own, from before the loader, that replace the entries of the same short id, whichever mod they're
     * in, or stand by themselves (CommandDeck's {@code sidecars} folder). The last file wins.
     */
    private void extras(FormatSpec f) {
        Map<String, Item> last = new LinkedHashMap<>();
        for (LoaderService.Extra x : host.extras(f.format())) {
            Object doc;
            try {
                doc = Jv.parse(x.text());
            } catch (Jv.ParseException | StackOverflowError e) {
                overrides.add(new Report.OverrideProblem(x.file(), -1, null, "bad_json", "not JSON (" + e.getMessage() + ")"));
                continue;
            }
            int before = files.size();
            Map<String, Object> d = document(f, null, x.file(), doc);
            List<Item> mine = new ArrayList<>();
            if (d != null) split(f, "", x.file(), d, mine);
            while (files.size() > before) {
                Report.FileProblem p = files.remove(files.size() - 1);
                overrides.add(new Report.OverrideProblem(x.file(), -1, null, p.code(), p.message()));
            }
            for (Item i : mine) {
                String local = i.id.substring(1);
                if (i.status != null) {
                    overrides.add(new Report.OverrideProblem(x.file(), -1, local, i.code, i.message));
                    continue;
                }
                Item own = new Item(f, i.place, local + "/" + local, local, x.file());
                own.content = i.content;
                own.kind = i.kind;
                own.overridden = true;
                Item was = last.put(local, own);
                if (was != null) overruled.add(new Report.Overruled(was.file, 0, was.id, x.file()));
            }
        }
        List<Item> list = items.get(f.format());
        Map<String, Item> ids = byId.get(f.format());
        last.forEach((local, own) -> {
            boolean placed = false;
            for (Item i : list) {
                if (!Ids.localOf(i.id).equals(local) || "duplicate".equals(i.code)) continue;
                i.overridden = true;
                i.code = i.pointer = i.message = null;
                if (placed) {
                    i.status = Status.DISABLED;
                } else {
                    i.status = null;
                    i.file = own.file;
                    i.content = own.content;
                    i.kind = own.kind;
                    placed = true;
                }
            }
            if (!placed) {
                list.add(own);
                ids.put(own.id, own);
            }
        });
    }

    // ---- pass 2 ---------------------------------------------------------------------------------------------------

    /** Judges the entries of the formats {@code now} takes; the others stay as the first pass left them. */
    void second(Predicate<FormatSpec> now) {
        List<Item> mine = new ArrayList<>();
        for (FormatSpec f : formats) {
            if (!now.test(f)) continue;
            for (Item i : items.get(f.format())) if (!i.judged) mine.add(i);
        }
        for (Item i : mine) if (i.status == null) references(i);
        for (Item i : mine) if (i.status == null) validate(i);
        for (Item i : mine) if (i.status == null) curve(i);
        for (Item i : mine) {
            if (i.status == null) {
                // What it names was found; but the server may have disabled it, or it was refused itself.
                for (Ref r : i.found) {
                    if (r.target != null && r.target.status != null && !r.target.status.handed()) i.dormant.add(new Dormant(r.pointer, r.target.id, r.kind));
                }
                i.status = !i.dormant.isEmpty() ? Status.DORMANT_REFERENCES : i.overridden ? Status.OVERRIDDEN : Status.LOADED;
            }
            i.judged = true;
        }
    }

    /** A reference's pointer as it is inside an entry, or null when it's for the entries of another place. */
    private static String within(Item i, String at) {
        String own = Places.prefix(i.place.where());
        if (own != null && at.startsWith(own + "/")) return at.substring(own.length());
        for (FormatSpec.Place p : i.spec.places()) {
            String other = Places.prefix(p.where());
            if (other != null && at.startsWith(other + "/")) return null;
        }
        return at;
    }

    private void references(Item i) {
        for (FormatSpec.Reference r : i.spec.references()) {
            String at = within(i, r.at());
            if (at == null) continue;
            for (Pointers.Spot s : Pointers.find(i.content, at)) {
                // Not text: the engine's own check says so.
                if (!(s.value() instanceof String text) || s.parent() == null) continue;
                String full = text;
                if (text.indexOf('/') < 0) {
                    if (text.indexOf(':') >= 0) continue; // the game's own id, or another registry's: the engine's business
                    full = i.mod + "/" + text;
                }
                if (!Ids.isFull(full)) {
                    i.refuse("bad_reference", s.pointer(), Jv.write(text) + " isn't an id");
                    return;
                }
                if (!full.equals(text)) s.set(full);
                Item target = byKind.getOrDefault(r.kind(), Map.of()).get(full);
                if (target != null || declared.getOrDefault(r.kind(), Set.of()).contains(full)) {
                    i.found.add(new Ref(s.pointer(), target, r.kind()));
                } else if (!installed.containsKey(Ids.modOf(full)) || !kinds.contains(r.kind())) {
                    // Its mod isn't here, or the engine that reads that kind isn't, so nobody knows what the mod has.
                    i.dormant.add(new Dormant(s.pointer(), full, r.kind()));
                } else {
                    String mod = Ids.modOf(full);
                    i.refuse("unknown_reference", s.pointer(), (mod.equals(Ids.DEFAULT) ? "the server's default folder" : mod + " is installed, and") + " has no " + r.kind() + " called "
                        + Ids.localOf(full) + others(full, r.kind()));
                    return;
                }
            }
        }
    }

    /** The same short id in another mod, for a reference that forgot its mod. */
    private String others(String full, String kind) {
        Set<String> out = new TreeSet<>();
        for (String id : byKind.getOrDefault(kind, Map.of()).keySet()) if (Ids.localOf(id).equals(Ids.localOf(full))) out.add(id);
        for (String id : declared.getOrDefault(kind, Set.of())) if (Ids.localOf(id).equals(Ids.localOf(full))) out.add(id);
        return out.isEmpty() ? "" : " (there is " + String.join(", ", out) + ")";
    }

    private static Candidate candidate(Item i) {
        return new Candidate(i.id, i.kind, i.mod, i.file, Jv.write(i.content));
    }

    private void validate(Item i) {
        if (i.spec.validate() == null) return;
        List<Problem> problems;
        try {
            problems = i.spec.validate().apply(candidate(i));
        } catch (RuntimeException | LinkageError | StackOverflowError e) {
            i.refuse("check_failed", "", i.spec.owner() + "'s check failed on it: " + e);
            return;
        }
        if (problems == null || problems.isEmpty()) return;
        StringBuilder b = new StringBuilder();
        for (Problem p : problems) b.append(b.length() == 0 ? "" : "; ").append(p.pointer() == null || p.pointer().isEmpty() ? "" : p.pointer() + ": ").append(p.message());
        i.refuse("invalid", problems.get(0).pointer(), b.toString());
    }

    private void curve(Item i) {
        if (i.spec.power() == null) return;
        try {
            Grant g = i.spec.power().apply(candidate(i));
            if (g == null) return;
            if (i.spec.optedIn() != null && (i.spec.optedIn().test(i.id) || i.spec.optedIn().test(i.mod))) return;
            String over = power.over(g);
            if (over == null) return;
            i.status = Status.OVER_THE_CURVE;
            i.code = "over_the_curve";
            i.pointer = "";
            i.message = over + ". To let it in, opt in to " + i.id + ", or to all of " + i.mod + ", in " + i.spec.owner() + "'s settings";
        } catch (RuntimeException | LinkageError | StackOverflowError e) {
            i.refuse("check_failed", "", i.spec.owner() + "'s power check failed on it: " + e);
        }
    }

    // ---- what came of it ------------------------------------------------------------------------------------------

    List<LoadedEntry> handed(String format) {
        List<LoadedEntry> out = new ArrayList<>();
        for (Item i : items.getOrDefault(format, List.of())) {
            if (i.judged && i.status.handed()) out.add(new LoadedEntry(i.id, i.kind, i.mod, i.file, Jv.write(i.content), i.overridden, i.dormant));
        }
        return out;
    }

    /** The ids that can be named, by kind: what's loaded, and what mods declared. */
    Map<String, Set<String>> ids() {
        Map<String, Set<String>> out = new TreeMap<>();
        declared.forEach((k, v) -> out.computeIfAbsent(k, x -> new TreeSet<>()).addAll(v));
        for (List<Item> l : items.values()) {
            for (Item i : l) if (i.judged && i.status.handed()) out.computeIfAbsent(i.kind, x -> new TreeSet<>()).add(i.id);
        }
        return out;
    }

    Report report() {
        List<Report.Entry> all = new ArrayList<>();
        items.forEach((f, l) -> {
            for (Item i : l) {
                if (i.judged) all.add(new Report.Entry(f, i.id, i.kind, i.mod, i.file, i.status, i.overridden, i.code, i.pointer, i.message, i.dormant));
            }
        });
        return new Report(all, files, overrides, overruled, warnings, waiting);
    }
}
