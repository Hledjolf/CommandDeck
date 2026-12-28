package hledjolf.loot;

import hledjolf.conditions.Jv;
import hledjolf.conditions.Library;
import hledjolf.conditions.api.BlockPos;
import hledjolf.conditions.api.Context;
import hledjolf.loot.api.ItemCount;
import hledjolf.loot.api.Loot;
import hledjolf.loot.api.Odds;
import hledjolf.loot.api.Registered;
import hledjolf.loot.api.Roll;
import hledjolf.loot.api.Source;
import hledjolf.power.api.Power;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.DoubleSupplier;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * The loot rules: what mods and the server's files registered, the drop lists (the game's, read in by the adapter,
 * and the mods'), and the engine that applies the rules to a drop in the fixed order. Registering is safe from any
 * thread; a drop is applied on the thread the game drops it on, and each drop works on its own copy of the rules.
 */
public final class LootService implements Loot {
    public static final String API_VERSION = "1.2";
    /** The owner of the rules in the server's {@code loot} folder. */
    public static final String SERVER = "server";
    /** The server files' format and version. */
    public static final String FORMAT = "hledjolf.loot.rules";
    public static final String FORMAT_VERSION = "1.0";
    static final int MAX_PER_MOD = 1024;
    static final int MAX_TOTAL = 8192;
    private static final String NAME = "^[a-z0-9_./-]+$";

    /**
     * The operator's settings, read for every drop so a change applies at once.
     *
     * @param quantityCap {@code loot_quantity_cap}: the most a quantity bonus approaches (1.0: at most twice as many)
     * @param extraRollCap {@code loot_extra_roll_cap}: the most an extra-roll bonus approaches (1.0: one more roll)
     * @param powerOptIn {@code loot_power_opt_in}: extras over the zone's Hard band, and extras the scale can't rate,
     *     are kept
     * @param approvedItems {@code loot_approved_items} (since 1.4.1): item ids that pass the power check whatever it
     *     says, as the game names them or as the power ratings do
     */
    public record Settings(double quantityCap, double extraRollCap, boolean powerOptIn, Set<String> approvedItems) {
        public static final Settings DEFAULTS = new Settings(1.0, 1.0, false, Set.of());

        public Settings {
            approvedItems = approvedItems == null ? Set.of() : Set.copyOf(approvedItems);
        }

        public Settings(double quantityCap, double extraRollCap, boolean powerOptIn) {
            this(quantityCap, extraRollCap, powerOptIn, Set.of());
        }
    }

    /** What the game adapter answers. */
    public interface Host {
        /** The zone at a place, for the power check; null when it isn't known (what the rules added is then held back). */
        Integer zoneAt(String world, BlockPos pos);

        /** Whether the game has an item; null while it can't tell. What isn't an item never drops (since 1.4.2). */
        default Boolean itemExists(String itemId) {
            return null;
        }

        /**
         * What a source gives besides its {@code list} (a block's own item), for the odds: nothing when it isn't known
         * (since 1.4.2).
         */
        default List<ItemCount> ownDrop(Source source) {
            return List.of();
        }

        /** The power ratings' id for a game item id (Hytale's vanilla items are rated without {@code hytale:}). */
        default String powerItemId(String itemId) {
            return itemId;
        }

        /** The context a rule's {@code when} is evaluated in: the actor as {@code {self}}, the mob as {@code {target}}. */
        default Context context(String actor, String target, String world, BlockPos pos) {
            Context c = new Context(actor, target, null, null, 0);
            return world != null && pos != null ? c.at(pos.centre(world)) : c;
        }

        /** A setting's name as the operator writes it ({@code loot_approved_items} on Hytale is {@code LootApprovedItems}). */
        default String settingName(String key) {
            return key;
        }
    }

    /** Told of every drop {@link #roll} makes, for {@code core.loot_dropped}. */
    public interface Rolled {
        void rolled(String owner, Drop drop, Outcome outcome);
    }

    /**
     * A drop as the adapter sees it before it lands.
     *
     * @param source where it comes from (its {@code list} is the list the source rolls)
     * @param actor whoever broke, killed or opened, or null (a block that lost its support, a pet's kill)
     * @param target the mob killed ({@code {target}}), or null
     * @param world where, or null
     * @param pos where, or null
     * @param rolled what the game rolled, or null for the core to roll the source's list
     */
    public record Drop(Source source, String actor, String target, String world, BlockPos pos, List<ItemCount> rolled) {
        public Drop {
            if (source == null) throw new IllegalArgumentException("a drop needs its source");
            rolled = rolled == null ? null : List.copyOf(rolled);
        }
    }

    /** Why an extra was held back. */
    public enum Why {
        /** Over the zone's Hard band. */
        OVER_BUDGET,
        /** The scale can't rate it: neither points nor zone, or an effect over the small allowance. */
        UNRATABLE,
        /** Nobody can tell the zone where it dropped, so there's nothing to check it against (since 1.4.2; CD-D101). */
        UNKNOWN_ZONE,
        /** It isn't an item in this game (since 1.4.2): a misspelt id, or an item of a mod that isn't installed. */
        NO_SUCH_ITEM
    }

    /**
     * An extra that was held back.
     *
     * @param rule the rule that added it, as {@code owner/name}; for what a mod's own list gave when it was rolled
     *     ({@link #roll}), the list's id
     * @param overBy how far over the zone's Hard band the item alone is, in points (0 when it can't be placed)
     * @param why why
     */
    public record Withheld(String rule, String item, long count, double overBy, Why why) {
        public boolean unratable() {
            return why == Why.UNRATABLE;
        }
    }

    /**
     * A drop after the rules: the stacks to drop (the rolled stacks first, then additions), the extras withheld, and the
     * list swaps that lost to another.
     *
     * @param list the list that was rolled (after a list swap), or null when none was
     * @param listSwapped true when a list swap replaced the source's own list
     * @param fingerprint the rules behind the drop ({@code ""}: none touched it); null when it wasn't asked for
     *     ({@link #fingerprints})
     */
    public record Outcome(List<ItemCount> stacks, List<Withheld> withheld, List<String> overruled, String list, boolean listSwapped,
                          String fingerprint) {
        public Outcome {
            stacks = List.copyOf(stacks);
            withheld = List.copyOf(withheld);
            overruled = List.copyOf(overruled);
        }
    }

    final Library lib;
    final Power power;
    /** The shared bonus engine the scale runs on ({@code bonus.md}), or null: loot's own scale rules alone. */
    volatile hledjolf.bonus.BonusService bonuses;
    final Host host;
    private final Supplier<Settings> settings;
    final Consumer<String> log;
    private final DoubleSupplier random;
    /** Messages logged once each (an overruled list swap, a rule's withheld item), by what makes them the same message. */
    private final Set<String> logged = ConcurrentHashMap.newKeySet();
    /** From the first {@link #unknownNames}: the game's items and lists are in, so a rule's names are checked as it registers. */
    private volatile boolean namesKnown;

    private record ListEntry(String owner, DropList.Node node) {}

    /** The rules by kind and step, each in its order, every list, and whose the mods' lists are: what a drop reads, never changed. */
    record Snapshot(List<Rule> listSwaps, List<Rule> adds, List<Rule> itemSwaps, List<Rule> gates, List<Rule> quantity,
                    List<Rule> extraRolls, Map<String, DropList.Node> lists, Map<String, String> listOwners) {
        static final Snapshot EMPTY = new Snapshot(List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), Map.of(), Map.of());
    }

    private final Map<String, Rule> rules = new LinkedHashMap<>();
    private final Map<String, ListEntry> modLists = new LinkedHashMap<>();
    private final Map<String, String> namespaces = new HashMap<>();
    private Map<String, DropList.Node> gameLists = Map.of();
    /** Rules per mod, for the limit. */
    private final Map<String, Integer> perMod = new HashMap<>();
    /** What drops read; null after a change until the next drop builds it again. */
    private volatile Snapshot snapshot = Snapshot.EMPTY;
    /** Whether a drop's outcome carries its fingerprint (the adapter: only while {@code core.loot_dropped} is heard). */
    private volatile BooleanSupplier fingerprints = () -> true;
    private volatile Rolled rolled;

    /**
     * @param lib the condition library ({@code when}, block selectors, the registries)
     * @param power the power ratings, or null (no power check)
     * @param host the game adapter
     * @param settings the operator's settings, or null for the defaults
     * @param log where problems and once-only notes go
     * @param random the random port for the game's drops ({@code null}: a thread-local random)
     */
    public LootService(Library lib, Power power, Host host, Supplier<Settings> settings, Consumer<String> log, DoubleSupplier random) {
        this.lib = lib;
        this.power = power;
        this.host = host;
        this.settings = settings == null ? () -> Settings.DEFAULTS : settings;
        this.log = log == null ? m -> {} : log;
        this.random = random == null ? () -> ThreadLocalRandom.current().nextDouble() : random;
    }

    @Override
    public String apiVersion() {
        return API_VERSION;
    }

    Settings settings() {
        Settings s = settings.get();
        return s == null ? Settings.DEFAULTS : s;
    }

    /**
     * Whether drops compute their fingerprint ({@link Outcome#fingerprint} is null when not). Default: always. The odds
     * always carry it.
     */
    public void fingerprints(BooleanSupplier wanted) {
        this.fingerprints = wanted == null ? () -> true : wanted;
    }

    boolean fingerprintsWanted() {
        return fingerprints.getAsBoolean();
    }

    /** Who hears of {@link #roll}'s drops, or null. */
    public void onRolled(Rolled listener) {
        this.rolled = listener;
    }

    // ---- rules --------------------------------------------------------------------------------------------------

    @Override
    public Registered registerRule(String owner, String name, String ruleJson) {
        Object doc;
        try {
            doc = Jv.parse(ruleJson == null ? "" : ruleJson);
        } catch (Jv.ParseException e) {
            return Registered.refused("invalid: not JSON (" + e.getMessage() + ")");
        }
        Registered r = registerParsed(owner, name, doc);
        if (r.ok()) {
            synchronized (this) {
                fromContent.remove(owner + "/" + name);
            }
        }
        if (r.ok() && namesKnown) {
            Rule rule;
            synchronized (this) {
                rule = rules.get(owner + "/" + name);
            }
            if (rule != null) for (String p : unknownNames(rule, snapshot())) logOnce("loot: " + p);
        }
        return r;
    }

    /**
     * Every item and drop list the rules and the mods' lists name that isn't there, one line each, in the rules' order
     * (since 1.4.2). They're only told: the item or list may come with a mod that isn't installed, and a list may register
     * later. The adapter calls it once the game's items and lists are read in, at start and on reload; from then on a rule
     * is checked as it registers, and what it names is logged once.
     */
    public List<String> unknownNames() {
        namesKnown = true;
        Snapshot s = snapshot();
        List<Rule> all;
        Map<String, ListEntry> mine;
        synchronized (this) {
            all = new ArrayList<>(rules.values());
            mine = new LinkedHashMap<>(modLists);
        }
        all.sort(java.util.Comparator.comparing(r -> r.key));
        List<String> out = new ArrayList<>();
        for (Rule r : all) out.addAll(unknownNames(r, s));
        mine.forEach((id, e) -> {
            for (String item : DropList.items(e.node())) {
                if (noSuchItem(item)) out.add("the drop list " + id + " (owner " + e.owner() + ") names " + item + ", which isn't an item here: it drops nothing");
            }
        });
        return out;
    }

    private List<String> unknownNames(Rule r, Snapshot s) {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < r.itemIds.size(); i++) {
            if (noSuchItem(r.itemIds.get(i))) out.add(r.key + ": /items/id/" + i + ": " + r.itemIds.get(i) + " isn't an item here, so it never matches");
        }
        if (r.item != null && noSuchItem(r.item)) out.add(r.key + ": /item: " + r.item + " isn't an item here, so the rule adds nothing");
        if (r.toItem != null && noSuchItem(r.toItem)) out.add(r.key + ": /to/item: " + r.toItem + " isn't an item here, so the rule swaps nothing");
        if (r.list != null && !s.lists().containsKey(r.list)) out.add(r.key + ": /list: " + r.list + " isn't a drop list here (until a mod registers it)");
        if (r.toList != null && !s.lists().containsKey(r.toList)) out.add(r.key + ": /to/list: " + r.toList + " isn't a drop list here (until a mod registers it)");
        for (int i = 0; i < r.lists.size(); i++) {
            if (!s.lists().containsKey(r.lists.get(i))) out.add(r.key + ": /sources/lists/" + i + ": " + r.lists.get(i) + " isn't a drop list here (until a mod registers it)");
        }
        return out;
    }

    /** Whether the game is sure it has no such item. */
    boolean noSuchItem(String item) {
        return host != null && Boolean.FALSE.equals(host.itemExists(item));
    }

    private Registered registerParsed(String owner, String name, Object doc) {
        if (owner == null || owner.isBlank()) return Registered.refused("invalid: a rule needs its owner");
        if (name == null || !name.matches(NAME)) return Registered.refused("invalid: a rule's name is lower case: letters, digits and _ . / -");
        Rule rule;
        try {
            rule = Rule.read(owner, name, doc, lib, log);
        } catch (Rule.Invalid e) {
            return Registered.refused(e.getMessage());
        }
        synchronized (this) {
            String key = rule.key;
            if (!rules.containsKey(key)) {
                if (rules.size() >= MAX_TOTAL) return Registered.refused("too_many: there are already " + MAX_TOTAL + " loot rules");
                String mod = modOf(owner);
                if (perMod.getOrDefault(mod, 0) >= MAX_PER_MOD) return Registered.refused("too_many: " + mod + " already has " + MAX_PER_MOD + " loot rules");
                perMod.merge(mod, 1, Integer::sum);
            }
            rules.put(key, rule);
            snapshot = null;
        }
        return Registered.accepted();
    }

    /** A rule from a mod's own files. */
    public record ContentRule(String owner, String name, String json) {}

    /** The rules {@link #replaceContent} put in, by key. */
    private final Set<String> fromContent = new java.util.HashSet<>();

    /** Why a rule isn't in the format, or null. Registers nothing (since 1.4.2). */
    public String check(String owner, String name, String ruleJson) {
        if (name == null || !name.matches(NAME)) return "invalid: a rule's name is lower case: letters, digits and _ . / -";
        try {
            Rule.read(owner, name, Jv.parse(ruleJson == null ? "" : ruleJson), lib, w -> { });
            return null;
        } catch (Jv.ParseException e) {
            return "invalid: not JSON (" + e.getMessage() + ")";
        } catch (Rule.Invalid e) {
            return e.getMessage();
        }
    }

    /**
     * The rules mods ship in files, replacing every one given before (since 1.4.2). Each is its mod's, as if the mod had registered
     * it, and counts toward its limit; one a mod registers in code under the same name stays the mod's. Returns the problems.
     */
    public List<String> replaceContent(List<ContentRule> given) {
        synchronized (this) {
            for (String key : fromContent) {
                Rule r = rules.remove(key);
                if (r != null) perMod.merge(modOf(r.owner), -1, Integer::sum);
            }
            fromContent.clear();
            snapshot = null;
        }
        List<String> problems = new ArrayList<>();
        for (ContentRule c : given) {
            String key = c.owner() + "/" + c.name();
            synchronized (this) {
                if (rules.containsKey(key)) {
                    problems.add(key + ": the mod registers a rule of that name itself; the one in its files is left out");
                    continue;
                }
            }
            Registered r = registerParsed(c.owner(), c.name(), Jv.parse(c.json()));
            if (!r.ok()) {
                problems.add(key + ": " + r.reason());
                continue;
            }
            synchronized (this) {
                fromContent.add(key);
            }
        }
        return problems;
    }

    @Override
    public Registered registerList(String owner, String listId, String dropListJson) {
        if (owner == null || owner.isBlank()) return Registered.refused("invalid: a list needs its owner");
        if (listId == null || !listId.matches(DropList.ID)) return Registered.refused("invalid: a list's id is <namespace>:<name>");
        DropList.Node node;
        try {
            node = DropList.read(Jv.parse(dropListJson == null ? "" : dropListJson));
        } catch (Jv.ParseException e) {
            return Registered.refused("invalid: not JSON (" + e.getMessage() + ")");
        } catch (DropList.Invalid e) {
            return Registered.refused("invalid: " + e);
        }
        String ns = listId.substring(0, listId.indexOf(':'));
        String mod = modOf(owner);
        synchronized (this) {
            if (ns.equals("core") || ns.equals(SERVER) || Library.GAMES.contains(ns) || gameNamespaces().contains(ns)) {
                return Registered.refused("reserved: the namespace " + ns + " is the game's or the library's");
            }
            String holder = namespaces.get(ns);
            if (holder != null && !holder.equals(mod)) return Registered.refused("namespace_taken: " + ns + " belongs to " + holder);
            if (!modLists.containsKey(listId)) {
                long mine = modLists.values().stream().filter(l -> modOf(l.owner()).equals(mod)).count();
                if (mine >= MAX_PER_MOD) return Registered.refused("too_many: " + mod + " already has " + MAX_PER_MOD + " drop lists");
            }
            namespaces.put(ns, mod);
            modLists.put(listId, new ListEntry(owner, node));
            revision++;
            snapshot = null;
        }
        return Registered.accepted();
    }

    private Set<String> gameNamespaces() {
        Set<String> out = new java.util.HashSet<>();
        for (String id : gameLists.keySet()) out.add(id.substring(0, id.indexOf(':')));
        return out;
    }

    @Override
    public synchronized int removeAll(String owner) {
        if (owner == null || owner.isBlank()) return 0;
        int before = rules.size() + modLists.size();
        rules.values().removeIf(r -> {
            boolean gone = r.owner.equals(owner) || r.owner.startsWith(owner + "/");
            if (gone) perMod.merge(modOf(r.owner), -1, Integer::sum);
            return gone;
        });
        if (modLists.values().removeIf(l -> l.owner().equals(owner) || l.owner().startsWith(owner + "/"))) revision++;
        int gone = before - rules.size() - modLists.size();
        if (gone > 0) snapshot = null;
        return gone;
    }

    /**
     * The game's own drop lists, in the neutral shape (the adapter reads them at start and on reload). Replaces the
     * previous set. Returns the lists that weren't in the shape, by id, with why; those are left out.
     */
    public Map<String, String> replaceGameLists(Map<String, String> listsJson) {
        Map<String, DropList.Node> nodes = new LinkedHashMap<>();
        Map<String, String> problems = new TreeMap<>();
        listsJson.forEach((id, json) -> {
            try {
                if (id == null || !id.matches(DropList.ID)) throw new DropList.Invalid("", "a list's id is <namespace>:<name>");
                nodes.put(id, DropList.read(Jv.parse(json)));
            } catch (Jv.ParseException e) {
                problems.put(id, "not JSON (" + e.getMessage() + ")");
            } catch (DropList.Invalid e) {
                problems.put(id, e.toString());
            }
        });
        synchronized (this) {
            gameLists = Map.copyOf(nodes);
            revision++;
            snapshot = null;
        }
        return problems;
    }

    /**
     * Reads the server's rule files (the {@code loot} folder; format {@code hledjolf.loot.rules} 1.0), replacing every
     * rule they gave before. Rules are owned by {@code server} and named as in their file; a name given by an earlier
     * file (in name order) is kept. Returns the problems, one line each, naming the file and the rule.
     */
    @SuppressWarnings("unchecked")
    public List<String> replaceServerFiles(Map<String, String> filesByName) {
        removeAll(SERVER);
        List<String> problems = new ArrayList<>();
        Set<String> seen = new java.util.HashSet<>();
        for (Map.Entry<String, String> f : new TreeMap<>(filesByName).entrySet()) {
            String file = f.getKey();
            Object doc;
            try {
                doc = Jv.parse(f.getValue());
            } catch (Jv.ParseException e) {
                problems.add(file + ": not JSON (" + e.getMessage() + ")");
                continue;
            }
            if (!(doc instanceof Map<?, ?> raw)) {
                problems.add(file + ": not a rules file (an object with format, format_version and rules)");
                continue;
            }
            Map<String, Object> m = (Map<String, Object>) raw;
            String why = null;
            for (String k : m.keySet()) if (!Set.of("format", "format_version", "rules").contains(k)) why = "/" + k + " isn't a field of a rules file";
            if (!FORMAT.equals(m.get("format"))) why = "/format should be " + FORMAT;
            else if (!FORMAT_VERSION.equals(m.get("format_version"))) why = "/format_version should be " + FORMAT_VERSION;
            else if (!(m.get("rules") instanceof Map<?, ?>)) why = "/rules should be an object: rule name to rule";
            if (why != null) {
                problems.add(file + ": " + why);
                continue;
            }
            ((Map<String, Object>) m.get("rules")).forEach((name, rule) -> {
                if (!seen.add(name)) {
                    problems.add(file + ": " + name + ": an earlier file already names a rule " + name + "; this one is left out");
                    return;
                }
                Registered r = registerParsed(SERVER, name, rule);
                if (!r.ok()) problems.add(file + ": " + name + ": " + r.reason());
            });
        }
        return problems;
    }

    // ---- has anything changed? (loot API 1.1) ---------------------------------------------------------------------

    /** The registries a rule's {@code items} and {@code sources} ask. */
    private static final String[] TAGS = {"item_tag", "entity_tag", "block_tag"};
    private long revision = 1;
    /** The caps and the registries' changes as the last answer knew them, or null before the first. */
    private List<Object> known;

    /**
     * Nothing tells this service of a changed setting or registry, so both are looked at when someone asks: what matters is
     * only whether an answer differs from the one before.
     */
    @Override
    public synchronized long revision() {
        Settings s = settings();
        List<Object> now = List.of(s.quantityCap(), s.extraRollCap(), lib.registries().changes(TAGS));
        if (known != null && !known.equals(now)) revision++;
        known = now;
        return revision;
    }

    /** Every rule, as {@code owner/name}, sorted. */
    public synchronized List<String> ruleNames() {
        List<String> out = new ArrayList<>(rules.keySet());
        out.sort(null);
        return out;
    }

    /** What a drop reads: built again after a change, once, by the first drop that needs it. */
    Snapshot snapshot() {
        Snapshot s = snapshot;
        if (s != null) return s;
        synchronized (this) {
            if (snapshot == null) snapshot = build();
            return snapshot;
        }
    }

    private Snapshot build() {
        List<Rule> all = new ArrayList<>(rules.values());
        all.sort(Rule.ORDER);
        List<Rule> listSwaps = new ArrayList<>(), adds = new ArrayList<>(), itemSwaps = new ArrayList<>(), gates = new ArrayList<>(),
            quantity = new ArrayList<>(), extra = new ArrayList<>();
        for (Rule r : all) {
            switch (r.kind) {
                case GATE -> gates.add(r);
                case ADD -> adds.add(r);
                case SWAP -> (r.isListSwap() ? listSwaps : itemSwaps).add(r);
                case SCALE -> (r.axis == Rule.Axis.QUANTITY ? quantity : extra).add(r);
            }
        }
        Map<String, DropList.Node> lists = new HashMap<>(gameLists);
        Map<String, String> owners = new HashMap<>();
        modLists.forEach((id, e) -> {
            lists.put(id, e.node());
            owners.put(id, e.owner());
        });
        return new Snapshot(List.copyOf(listSwaps), List.copyOf(adds), List.copyOf(itemSwaps), List.copyOf(gates), List.copyOf(quantity),
            List.copyOf(extra), Map.copyOf(lists), Map.copyOf(owners));
    }

    static String modOf(String owner) {
        int slash = owner.indexOf('/');
        return (slash < 0 ? owner : owner.substring(0, slash)).toLowerCase(Locale.ROOT);
    }

    // ---- drops --------------------------------------------------------------------------------------------------

    /** Applies every rule to a drop, with the game's random numbers. */
    public Outcome apply(Drop drop) {
        return apply(drop, random);
    }

    /** Applies every rule to a drop, taking random numbers from {@code random} in the documented order. */
    public Outcome apply(Drop drop, DoubleSupplier random) {
        return new Applier(this, snapshot(), drop, settings(), random).run();
    }

    /**
     * The adapter's cheap pre-check: whether any rule's {@code sources} take in a drop from this source, whatever its
     * {@code when}. With none, the adapter leaves the game's drop alone.
     */
    public boolean mayApply(Source source) {
        if (source == null) return false;
        // Another mod's bonus on the drop kinds may raise any drop, with no loot rule about it.
        if (bonusesGiven()) return true;
        Snapshot s = snapshot();
        if (s.listSwaps().isEmpty() && s.adds().isEmpty() && s.itemSwaps().isEmpty() && s.gates().isEmpty() && s.quantity().isEmpty()
            && s.extraRolls().isEmpty()) return false;
        return new Applier(this, s, new Drop(source, null, null, source.world(), source.pos(), List.of()), settings(), () -> 0).anySource();
    }

    /** Whether a drop list is known: the game's, read in by the adapter, or one a mod registered. */
    public boolean hasList(String listId) {
        return listId != null && snapshot().lists().containsKey(listId);
    }

    /** Whether there are any rules at all, or any outside bonus on the drop kinds. */
    public boolean hasRules() {
        synchronized (this) {
            if (!rules.isEmpty()) return true;
        }
        return bonusesGiven();
    }

    /** The two kinds the scale reads ({@code bonus.md}, "How the loot rules use it"). */
    public static final String QUANTITY = hledjolf.bonus.BonusService.LOOT_QUANTITY;
    public static final String EXTRA_ROLL = hledjolf.bonus.BonusService.LOOT_EXTRA_ROLL;

    /**
     * Runs the scale on the shared bonus engine: registers its two kinds there (owned by {@code owner}, CommandDeck),
     * and from then on adds every outside contribution to them to loot's own scale rules. The kinds' caps are the loot
     * settings, which the engine's caps should give for these two ids.
     */
    public void useBonuses(hledjolf.bonus.BonusService engine, String owner) {
        engine.registerLootKinds(owner);
        this.bonuses = engine;
    }

    /**
     * Loot's own scale rules that apply to a question about one of the two drop kinds, as {@code owner/name} to value,
     * for an operator's breakdown ({@code /deck bonus}). The drop is made from the question's facts ({@code source_kind},
     * {@code source}, {@code list}, {@code route}, {@code source_tags}; and {@code item} for quantity), so a rule that
     * asks about the block's state or place is judged as for a block with no state at that place. Empty without
     * {@code source_kind}.
     */
    public Map<String, Double> scaleRulesFor(String kind, String actor, Map<String, List<String>> facts, String world, BlockPos pos) {
        boolean quantity = QUANTITY.equals(kind);
        if (!quantity && !EXTRA_ROLL.equals(kind)) return Map.of();
        String sk = first(facts, "source_kind"), id = first(facts, "source"), list = first(facts, "list"), route = first(facts, "route");
        if (sk == null) return Map.of();
        Source src;
        switch (sk) {
            case "block": src = Source.block(id, route, list); break;
            case "mob": src = Source.mob(id, list).withTags(new java.util.LinkedHashSet<>(facts.getOrDefault("source_tags", List.of()))); break;
            case "container": src = Source.container(id, list); break;
            case "list": src = Source.list(list != null ? list : id); break;
            default: return Map.of();
        }
        if (world != null && pos != null) src = src.at(world, pos);
        Applier a = new Applier(this, snapshot(), new Drop(src, actor, null, world, pos, List.of()), settings(), () -> 0);
        Map<String, Double> out = new LinkedHashMap<>();
        for (Rule r : a.scaleRules(quantity, quantity ? first(facts, "item") : null)) out.put(r.key, r.value);
        return out;
    }

    private static String first(Map<String, List<String>> facts, String key) {
        List<String> v = facts.get(key);
        return v == null || v.isEmpty() ? null : v.get(0);
    }

    /** Whether any rule or provider outside the loot rules adds to the drop kinds. */
    boolean bonusesGiven() {
        hledjolf.bonus.BonusService b = bonuses;
        return b != null && (b.hasContributions(QUANTITY) || b.hasContributions(EXTRA_ROLL));
    }

    /**
     * A list swap the adapter makes before the game rolls (a container's list, swapped before it fills).
     *
     * @param rule the winning rule, as {@code owner/name}
     * @param list the list it swaps in
     */
    public record ListSwap(String rule, String list) {}

    /** The list swap that wins for a drop (step 1 alone), or null for none. Overruled ones are logged once each. */
    public ListSwap listSwap(Drop drop) {
        Rule r = new Applier(this, snapshot(), drop, settings(), () -> 0).decideListSwap();
        return r == null ? null : new ListSwap(r.key, r.list);
    }

    /**
     * Steps 3 to 7 on what the game rolled after the adapter made the list swap {@code swap} (or none) itself:
     * {@code drop.rolled()} is the game's roll of the swapped-in list, and its stacks count as the swap's.
     */
    public Outcome applyAfterListSwap(Drop drop, ListSwap swap) {
        Snapshot s = snapshot();
        Rule rule = null;
        if (swap != null) {
            for (Rule r : s.listSwaps()) if (r.key.equals(swap.rule())) rule = r;
        }
        return new Applier(this, s, drop, settings(), random, true, rule).run();
    }

    @Override
    public Odds odds(Source source, String actor) {
        if (source == null) return new Odds(List.of(), null, false, "");
        Drop drop = new Drop(source, actor, null, source.world(), source.pos(), null);
        return new Applier(this, snapshot(), drop, settings(), () -> 0).odds();
    }

    @Override
    public List<ItemCount> roll(String owner, String listId, String actor, String world, BlockPos pos) {
        Outcome out = rollList(owner, listId, actor, world, pos);
        return out == null ? List.of() : out.stacks();
    }

    @Override
    public Roll rollWithheld(String owner, String listId, String actor, String world, BlockPos pos) {
        Outcome out = rollList(owner, listId, actor, world, pos);
        if (out == null) return new Roll(List.of(), List.of());
        List<hledjolf.loot.api.Withheld> held = new ArrayList<>();
        for (Withheld w : out.withheld()) {
            // Only the power check withholds: an item that isn't in this game is the list's own mistake, and logged as such.
            hledjolf.loot.api.Withheld.Reason why = switch (w.why()) {
                case OVER_BUDGET -> hledjolf.loot.api.Withheld.Reason.OVER_BUDGET;
                case UNRATABLE -> hledjolf.loot.api.Withheld.Reason.UNRATABLE;
                case UNKNOWN_ZONE -> hledjolf.loot.api.Withheld.Reason.UNKNOWN_ZONE;
                case NO_SUCH_ITEM -> null;
            };
            if (why != null && w.count() > 0) held.add(new hledjolf.loot.api.Withheld(w.item(), w.count(), why, w.rule()));
        }
        return new Roll(out.stacks(), held);
    }

    /** A list rolled for a mod, with every rule on it applied, and told of; null when the call names no owner or list. */
    private Outcome rollList(String owner, String listId, String actor, String world, BlockPos pos) {
        if (owner == null || owner.isBlank() || listId == null) return null;
        Drop drop = new Drop(Source.list(listId).at(world, pos), actor, null, world, pos, null);
        Outcome out = apply(drop);
        Rolled r = rolled;
        if (r != null) {
            try {
                r.rolled(owner, drop, out);
            } catch (RuntimeException e) {
                logOnce("loot: telling of a roll failed: " + e);
            }
        }
        return out;
    }

    /** Logs a message the first time it's seen. */
    void logOnce(String message) {
        logOnce(message, message);
    }

    /** Logs a message the first time its {@code key} is seen: the rest of it may differ from drop to drop. */
    void logOnce(String key, String message) {
        if (logged.add(key)) log.accept(message);
    }

    Function<String, DropList.Node> lists(Snapshot s) {
        return s.lists()::get;
    }
}
