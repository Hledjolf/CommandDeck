package hledjolf.loader;

import hledjolf.loader.api.FormatSpec;
import hledjolf.loader.api.LoadedEntry;
import hledjolf.loader.api.Loader;
import hledjolf.loader.api.Registered;
import hledjolf.loader.api.Report;
import hledjolf.loader.api.Resolution;
import hledjolf.loader.api.WriteIntent;
import hledjolf.loader.api.Written;
import hledjolf.power.api.Power;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * The loader: the registered formats and declared ids, the loads at start, on a reload and after a late registration, and what
 * came of the last one. {@link Pass} is the load itself. The game adapter says when ({@link #beforeAssets}, {@link #ready}),
 * lists the mods and runs things on the right thread.
 */
public final class LoaderService implements Loader {
    public static final String API_VERSION = "1.0";
    private static final Pattern FORMAT = Pattern.compile("^[a-z][a-z0-9_]*\\.[a-z][a-z0-9_.-]*$");
    private static final Pattern KIND = Pattern.compile("^[a-z][a-z0-9_]*$");

    /** An installed mod: its id, its version and its files. */
    public record Mod(String id, String version, Tree files) {}

    /** A server's file from before the loader that replaces a whole document of a format. {@code file}: to name it by. */
    public record Extra(String file, String text) {}

    /** What the game adapter does. */
    public interface Host {
        /** Every installed mod, in any order. */
        List<Mod> mods();

        /** The server's ecosystem folder, with {@code default} and {@code overrides} in it. It needn't exist. */
        Tree ecosystem();

        /** Older override files of a format, in the order they apply. */
        default List<Extra> extras(String format) {
            return List.of();
        }

        /** Whether the mod that registered a format still runs; one that doesn't isn't handed anything. */
        default boolean active(String owner) {
            return true;
        }

        /** Runs something away from the game's threads. */
        void onWorker(Runnable r);

        /** Runs something on the server's thread. */
        void onServer(Runnable r);

        /** Runs something on the server's thread and waits for it, from a thread that isn't a world's. */
        default void onServerNow(Runnable r) {
            r.run();
        }

        /** Told when the ids people can type changed. */
        default void idsChanged() {}

        /** Runs something on a worker in a moment, so several late registrations make one load. */
        default void soon(Runnable r) {
            onWorker(r);
        }

        void info(String message);

        void warn(String message);
    }

    private final Host host;
    private final PowerCheck power;
    private final Editor editor = new Editor(this);

    private final Map<String, FormatSpec> formats = new TreeMap<>();
    /** Declared ids by kind and owner. */
    private final Map<String, Map<String, Set<String>>> declared = new TreeMap<>();
    /** What each engine was last handed. */
    private final Map<String, List<LoadedEntry>> handed = new HashMap<>();
    /** The entries handed over before the assets loaded, until {@link #ready}. */
    private Map<String, List<Pass.Item>> early = Map.of();
    private boolean started;
    private boolean lateWaiting;
    private boolean loading;
    private boolean again;

    /** What the last load left: never changed, read from any thread. */
    private record State(Report report, Map<String, Set<String>> ids) {}

    private volatile State state = new State(Report.EMPTY, Map.of());

    public LoaderService(Host host, Power power) {
        this(host, PowerCheck.by(power));
    }

    LoaderService(Host host, PowerCheck power) {
        this.host = host;
        this.power = power;
    }

    @Override
    public String apiVersion() {
        return API_VERSION;
    }

    Host host() {
        return host;
    }

    // ---- registering ----------------------------------------------------------------------------------------------

    @Override
    public Registered registerFormat(FormatSpec s) {
        String why = wrong(s);
        if (why != null) return Registered.refused("invalid: " + why);
        synchronized (this) {
            FormatSpec had = formats.get(s.format());
            if (had != null && !had.owner().equals(s.owner())) return Registered.refused("format_taken: " + s.format() + " is " + had.owner() + "'s");
            formats.put(s.format(), s);
            handed.remove(s.format());
            later();
        }
        return Registered.accepted();
    }

    private static String wrong(FormatSpec s) {
        if (s == null) return "there's no format";
        if (s.owner() == null || s.owner().isBlank()) return "a format needs its owner, the engine's mod id";
        if (s.format() == null || !FORMAT.matcher(s.format()).matches()) return "a format's id is like generousoperator.catalog, not " + s.format();
        if (s.versions().isEmpty()) return "a format says which versions the engine reads";
        if (s.places().isEmpty()) return "a format says where its entries are";
        Set<String> at = new TreeSet<>();
        for (FormatSpec.Place p : s.places()) {
            if (p.where() == null) return "a format says where its entries are";
            String there = Places.pointer(p.where());
            if (!Pointers.valid(there)) return "where the entries are is a JSON Pointer, not " + there;
            if (s.places().size() > 1 && p.where() instanceof hledjolf.loader.api.Entries.Whole) return "a file that's one entry has no other places for entries";
            if (!at.add(there)) return "two places for entries are both at " + there;
            if (p.where() instanceof hledjolf.loader.api.Entries.InList l) {
                for (String f : l.id()) if (f == null || f.isEmpty()) return "the field of an entry's id has a name";
            }
            if ((p.kind() == null) == (p.kindAt() == null)) return "a format has one kind, or says where each entry's is";
            if (p.kindAt() != null && !Pointers.valid(p.kindAt())) return "where an entry's kind is, is a JSON Pointer, not " + p.kindAt();
            if (p.kinds().isEmpty()) return "a format says which kinds its entries can be";
        }
        for (String k : s.kinds()) if (!KIND.matcher(k).matches()) return "a kind is lower case, like kit, not " + k;
        for (FormatSpec.Reference r : s.references()) {
            if (!Pointers.valid(r.at()) || r.at().isEmpty() || r.kind() == null || !KIND.matcher(r.kind()).matches()) return "a reference is a pointer into an entry and a kind, not " + r;
        }
        for (String f : s.folders()) if (f == null || f.isBlank() || f.startsWith("/") || f.contains("..") || f.contains("\\")) return "an older folder is a path in the mod, not " + f;
        return s.onLoaded() == null ? "a format needs onLoaded, to be handed its entries" : null;
    }

    @Override
    public Registered declareIds(String owner, String kind, List<String> fullIds) {
        if (owner == null || owner.isBlank()) return Registered.refused("invalid: declared ids need their owner");
        if (kind == null || !KIND.matcher(kind).matches()) return Registered.refused("invalid: a kind is lower case, like kit, not " + kind);
        Set<String> ids = new TreeSet<>();
        for (String id : fullIds == null ? List.<String>of() : fullIds) {
            if (!Ids.isFull(id)) return Registered.refused("invalid: a declared id is full, <mod id>/<id>, not " + id);
            ids.add(id);
        }
        synchronized (this) {
            Set<String> had = declared.computeIfAbsent(kind, k -> new TreeMap<>()).put(owner, ids);
            if (!ids.equals(had)) later();
        }
        return Registered.accepted();
    }

    /** After the start, a registration is followed by a load in a moment. Holding the lock. */
    private void later() {
        if (!started || lateWaiting) return;
        lateWaiting = true;
        host.soon(() -> {
            synchronized (this) {
                lateWaiting = false;
            }
            load("a mod registered content later", false);
        });
    }

    // ---- loads ----------------------------------------------------------------------------------------------------

    private Pass pass(Map<String, List<Pass.Item>> done) {
        List<FormatSpec> all;
        Map<String, Set<String>> ids = new TreeMap<>();
        synchronized (this) {
            all = new ArrayList<>(formats.values());
            declared.forEach((k, by) -> by.values().forEach(v -> ids.computeIfAbsent(k, x -> new TreeSet<>()).addAll(v)));
        }
        all.removeIf(f -> !host.active(f.owner()));
        Pass p = new Pass(all, ids, host, power, done);
        p.first();
        return p;
    }

    /**
     * At start, once every mod has registered and before the game's assets load: the formats that make assets of their content
     * get it. Every format's files are read, so references between them work; the others' entries are judged in {@link #ready}.
     */
    public void beforeAssets() {
        synchronized (this) {
            if (formats.values().stream().noneMatch(f -> f.beforeAssets())) return;
        }
        long t = System.nanoTime();
        Pass p = pass(Map.of());
        p.second(f -> f.beforeAssets());
        Map<String, List<Pass.Item>> mine = new TreeMap<>();
        List<String> names = new ArrayList<>();
        for (FormatSpec f : specs(f -> f.beforeAssets())) {
            if (!p.items.containsKey(f.format())) continue;
            mine.put(f.format(), p.items.get(f.format()));
            names.add(f.format());
            hand(f, p.handed(f.format()));
        }
        early = mine;
        host.info("handed over before the assets load, in " + (System.nanoTime() - t) / 1_000_000 + " ms: " + String.join(", ", names));
    }

    /** At start, with the assets loaded and before any world is: every other format. */
    public void ready() {
        long t = System.nanoTime();
        Pass p = pass(early);
        early = Map.of();
        p.second(f -> true);
        keep(p);
        for (FormatSpec f : specs(x -> !x.beforeAssets())) if (p.items.containsKey(f.format())) hand(f, p.handed(f.format()));
        synchronized (this) {
            started = true;
        }
        say(state.report(), (System.nanoTime() - t) / 1_000_000, true);
    }

    @Override
    public void reload() {
        synchronized (this) {
            if (!started) return;
        }
        host.onWorker(() -> load("reload", true));
    }

    /**
     * Reads everything again now, on this thread, and waits until it's handed over: to every engine, or only to those whose
     * content changed.
     */
    public void loadNow(boolean everyone) {
        synchronized (this) {
            if (!started) return;
        }
        long t = System.nanoTime();
        Pass p = pass(Map.of());
        p.second(f -> true);
        long ms = (System.nanoTime() - t) / 1_000_000;
        host.onServerNow(() -> handOver(p, everyone));
        say(state.report(), ms, false);
    }

    private void load(String why, boolean everyone) {
        synchronized (this) {
            if (loading) {
                again = true;
                return;
            }
            loading = true;
        }
        boolean more;
        do {
            try {
                long t = System.nanoTime();
                Pass p = pass(Map.of());
                p.second(f -> true);
                long ms = (System.nanoTime() - t) / 1_000_000;
                host.onServer(() -> {
                    handOver(p, everyone);
                    say(state.report(), ms, false);
                });
            } catch (RuntimeException | LinkageError e) {
                host.warn("the load after " + why + " failed, and everyone keeps what they had: " + e);
            }
            synchronized (this) {
                more = again;
                again = false;
                if (!more) loading = false;
            }
        } while (more);
    }

    private void handOver(Pass p, boolean everyone) {
        keep(p);
        for (FormatSpec f : specs(x -> true)) {
            if (!p.items.containsKey(f.format())) continue;
            List<LoadedEntry> now = p.handed(f.format());
            boolean same;
            synchronized (this) {
                same = now.equals(handed.get(f.format()));
            }
            if (everyone || !same) hand(f, now);
        }
    }

    private void keep(Pass p) {
        Map<String, Set<String>> had = state.ids();
        state = new State(p.report(), p.ids());
        if (!had.equals(state.ids())) host.idsChanged();
    }

    private synchronized Collection<FormatSpec> specs(Predicate<FormatSpec> which) {
        return formats.values().stream().filter(which).toList();
    }

    private void hand(FormatSpec f, List<LoadedEntry> entries) {
        synchronized (this) {
            handed.put(f.format(), entries);
        }
        try {
            f.onLoaded().accept(f.format(), entries);
        } catch (RuntimeException | LinkageError | StackOverflowError e) {
            host.warn(f.owner() + " couldn't take its " + entries.size() + " entries of " + f.format() + ": " + e);
        }
    }

    // ---- asking ---------------------------------------------------------------------------------------------------

    @Override
    public Report report() {
        return state.report();
    }

    @Override
    public Resolution resolve(String text, String kind) {
        Set<String> ids = text == null || kind == null ? null : state.ids().get(kind);
        if (ids == null) return Resolution.NONE;
        if (text.indexOf('/') >= 0) return ids.contains(text) ? Resolution.found(text) : Resolution.NONE;
        List<String> hits = new ArrayList<>();
        for (String id : ids) if (Ids.localOf(id).equals(text)) hits.add(id);
        return hits.isEmpty() ? Resolution.NONE : hits.size() == 1 ? Resolution.found(hits.get(0)) : Resolution.ambiguous(hits);
    }

    /** The full ids of a kind that what's typed so far could be: by their start, or their short id's, in any case. */
    public List<String> suggest(String typed, String kind) {
        String t = typed == null ? "" : typed.toLowerCase(Locale.ROOT);
        List<String> out = new ArrayList<>();
        for (String id : state.ids().getOrDefault(kind, Set.of())) {
            if (id.toLowerCase(Locale.ROOT).startsWith(t) || Ids.localOf(id).toLowerCase(Locale.ROOT).startsWith(t)) out.add(id);
        }
        return out;
    }

    /** The registered formats, with their owners. */
    public synchronized Map<String, String> formats() {
        Map<String, String> out = new TreeMap<>();
        formats.forEach((f, s) -> out.put(f, s.owner()));
        return out;
    }

    synchronized FormatSpec format(String id) {
        return formats.get(id);
    }

    @Override
    public Written write(String format, String entryJson, WriteIntent intent) {
        return editor.write(format, entryJson, intent);
    }

    // ---- telling --------------------------------------------------------------------------------------------------

    /** What was told last, so a reload that finds the same problems doesn't say them again. */
    private List<String> told = List.of();

    /** One line per format with how many came to what, and one per refusal or warning that's new. */
    private synchronized void say(Report r, long ms, boolean start) {
        Map<String, String> all = formats();
        for (Map.Entry<String, String> f : all.entrySet()) {
            Map<Report.Status, Integer> n = new EnumMap<>(Report.Status.class);
            for (Report.Entry e : r.entries()) if (e.format().equals(f.getKey())) n.merge(e.status(), 1, Integer::sum);
            // A format nobody has content for is worth a line only at start.
            if (!n.isEmpty() || start) host.info(f.getKey() + " (" + f.getValue() + "): " + counts(n));
        }
        List<String> now = lines(r);
        for (String line : now) if (!told.contains(line)) host.warn(line);
        told = now;
        for (Report.Waiting w : r.waiting()) {
            host.info(waiting(w));
        }
        host.info("content read in " + ms + " ms");
    }

    /** Files nobody registered a format for. They may still be read: by a mod that does it by itself. */
    public static String waiting(Report.Waiting w) {
        return w.format() + ": " + w.files() + (w.files() == 1 ? " file" : " files") + " of " + w.mod() + " left alone, because no installed mod has CommandDeck read that format";
    }

    /** {@code 12 loaded, 1 refused}, or {@code no content}. */
    public static String counts(Map<Report.Status, Integer> n) {
        Map<String, Integer> by = new LinkedHashMap<>();
        n.forEach((s, c) -> by.put(s.toString(), c));
        StringBuilder b = new StringBuilder();
        by.forEach((s, c) -> b.append(b.length() == 0 ? "" : ", ").append(c).append(' ').append(s));
        return b.length() == 0 ? "no content" : b.toString();
    }

    /** Everything that went wrong, or may be out of date, one line each. */
    public static List<String> lines(Report r) {
        List<String> out = new ArrayList<>();
        for (Report.FileProblem p : r.files()) out.add(p.mod() + ", " + p.file() + ": " + p.message());
        for (Report.Entry e : r.entries()) {
            if (e.status() == Report.Status.REFUSED || e.status() == Report.Status.OVER_THE_CURVE) {
                out.add(e.id() + " (" + e.file() + ") " + (e.status() == Report.Status.REFUSED ? "refused: " : "is over the curve: ")
                    + (e.pointer() == null || e.pointer().isEmpty() || e.message().startsWith(e.pointer()) ? "" : e.pointer() + ": ") + e.message());
            }
        }
        for (Report.OverrideProblem p : r.overrides()) {
            out.add("the override " + p.file() + (p.index() < 0 ? "" : ", number " + (p.index() + 1)) + (p.id() == null ? "" : " (" + p.id() + ")") + " has no effect: " + p.message());
        }
        for (Report.Overruled o : r.overruled()) out.add("the override of " + o.id() + " in " + o.file() + " is overruled by the one in " + o.by());
        for (Report.Warning w : r.warnings()) out.add(w.message());
        return out;
    }
}
