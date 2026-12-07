package hledjolf.bonus;

import hledjolf.bonus.api.Answer;
import hledjolf.bonus.api.BonusQuestion;
import hledjolf.bonus.api.Bonuses;
import hledjolf.bonus.api.KindSpec;
import hledjolf.bonus.api.Provider;
import hledjolf.bonus.api.Registered;
import hledjolf.conditions.Jv;
import hledjolf.conditions.Library;
import hledjolf.conditions.api.BlockPos;
import hledjolf.conditions.api.Context;
import hledjolf.conditions.api.Problem;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * The bonus engine ({@code commanddeck.bonus} 1.0): kinds, rules and providers, and one way of adding them up. Plain
 * Java on the condition library; the game adapter gives the context a rule's {@code when} is judged in, the clock and
 * the operator's caps. Registering is safe from any thread; a question works on its own copy of the contributions.
 */
public final class BonusService implements Bonuses {
    public static final String API_VERSION = "1.0";
    /** The owner of the rules in the server's {@code bonus} folder. */
    public static final String SERVER = "server";
    public static final String FORMAT = "hledjolf.bonus.rules";
    public static final String FORMAT_VERSION = "1.0";
    /** CommandDeck's own namespace for kinds. */
    public static final String CORE = "core";
    /** The two kinds the loot rules' scale reads (bonus.md, "Kinds"). */
    public static final String LOOT_QUANTITY = "core:loot_quantity";
    public static final String LOOT_EXTRA_ROLL = "core:loot_extra_roll";
    /** Namespaces no mod may register a kind in. */
    static final Set<String> RESERVED = Set.of(CORE, SERVER, "test");
    static final int MAX_PER_MOD = 1024;
    static final int MAX_TOTAL = 8192;
    static final int MAX_PROVIDERS_PER_MOD = 64;
    static final String KIND_ID = "^[a-z][a-z0-9_]*:[a-z0-9_./-]+$";
    private static final String NAME = "^[a-z0-9_./-]+$";
    private static final String SCOPE_KEY = "^[a-z][a-z0-9_]*$";

    /** What the game adapter gives. */
    public interface Host {
        /** The context a rule's {@code when} is judged in: the actor as {@code {self}}, at the question's place. */
        default Context context(String actor, String world, BlockPos pos) {
            Context c = new Context(actor, null, null, null, 0);
            return world != null && pos != null ? c.at(pos.centre(world)) : c;
        }

        /** Whether the caller is on the named world's thread; null when the game can't tell (the question is answered). */
        default Boolean onWorldThread(String world) {
            return null;
        }

        /** The asking mod, for the log; null when it can't be told. */
        default String caller() {
            return null;
        }
    }

    /**
     * One contribution that took part in a question, with what the fingerprint needs.
     *
     * @param rule the rule's canonical JSON, or null for a provider
     */
    public record Part(String owner, String name, String kind, boolean provider, String group, double value, boolean counted, String rule) {
        public String key() {
            return owner + "/" + name;
        }
    }

    /**
     * The contributions to one question, before the curve: what took part (sorted by owner, then name), their sum after
     * groups (not floored), and whether the budget ran out.
     */
    public record Tally(List<Part> parts, double sum, boolean partial) {
        public static final Tally EMPTY = new Tally(List.of(), 0, false);
    }

    private record KindEntry(String owner, String id, KindSpec spec) {}

    /** A rule, read and checked. */
    record Rule(String owner, String name, String kind, double value, Object when, Map<String, List<String>> scope, String group, String canonical) {
        String key() {
            return owner + "/" + name;
        }
    }

    private record ProviderEntry(String owner, String name, String kind, String group, Provider provider) {
        String key() {
            return owner + "/" + name;
        }
    }

    /** Contributions by kind: what a question reads, never changed. */
    private record Snapshot(Map<String, List<Rule>> rules, Map<String, List<ProviderEntry>> providers) {
        static final Snapshot EMPTY = new Snapshot(Map.of(), Map.of());
    }

    private final Library lib;
    private final Host host;
    private final Supplier<Map<String, Double>> caps;
    private final Consumer<String> log;
    private final LongSupplier nanos;
    private final long questionBudgetNanos;
    private final long providerBudgetNanos;
    private final Set<String> logged = ConcurrentHashMap.newKeySet();

    private final Map<String, KindEntry> kinds = new LinkedHashMap<>();
    private final Map<String, String> namespaces = new HashMap<>();
    private final Map<String, Rule> rules = new LinkedHashMap<>();
    private final Map<String, ProviderEntry> providers = new LinkedHashMap<>();
    private final Map<String, Integer> perMod = new HashMap<>();
    private volatile Snapshot snapshot = Snapshot.EMPTY;

    /**
     * @param lib the condition library ({@code when})
     * @param host the game adapter, or null for the defaults
     * @param caps the operator's caps by kind ({@code bonus_caps}, and the loot settings for CommandDeck's own kinds), or
     *     null for none
     * @param log where problems and once-only notes go
     * @param nanos the clock for the budgets ({@code null}: {@link System#nanoTime})
     * @param questionBudgetMicros a question's budget (1 ms by the spec)
     * @param providerBudgetMicros a provider's budget (the condition evaluator's)
     */
    public BonusService(Library lib, Host host, Supplier<Map<String, Double>> caps, Consumer<String> log, LongSupplier nanos,
                        long questionBudgetMicros, long providerBudgetMicros) {
        this.lib = lib;
        this.host = host == null ? new Host() {} : host;
        this.caps = caps == null ? Map::of : caps;
        this.log = log == null ? m -> {} : log;
        this.nanos = nanos == null ? System::nanoTime : nanos;
        this.questionBudgetNanos = questionBudgetMicros * 1000;
        this.providerBudgetNanos = providerBudgetMicros * 1000;
    }

    @Override
    public String apiVersion() {
        return API_VERSION;
    }

    static String modOf(String owner) {
        int slash = owner.indexOf('/');
        return (slash < 0 ? owner : owner.substring(0, slash)).toLowerCase(Locale.ROOT);
    }

    private void logOnce(String message) {
        if (logged.add(message)) log.accept(message);
    }

    // ---- kinds --------------------------------------------------------------------------------------------------

    @Override
    public Registered registerKind(String owner, String id, KindSpec spec) {
        return kind(owner, id, spec, false);
    }

    /** CommandDeck's own kinds, in the {@code core} namespace. */
    public Registered registerOwnKind(String owner, String id, KindSpec spec) {
        return kind(owner, id, spec, true);
    }

    private Registered kind(String owner, String id, KindSpec spec, boolean own) {
        if (owner == null || owner.isBlank()) return Registered.refused("invalid: a kind needs its owner");
        if (id == null || !id.matches(KIND_ID)) return Registered.refused("invalid: a kind's id is <namespace>:<name>, lower case");
        if (spec == null) return Registered.refused("invalid: a kind needs its spec");
        if (!Double.isFinite(spec.cap()) || spec.cap() < 0 || spec.cap() > 10) return Registered.refused("invalid: /cap should be from 0 to 10");
        if (!Double.isFinite(spec.floor()) || spec.floor() > 0 || spec.floor() < -10) return Registered.refused("invalid: /floor should be from -10 to 0");
        if (!KindSpec.DIMINISHING.equals(spec.curve()) && !KindSpec.LINEAR.equals(spec.curve())) {
            return Registered.refused("invalid: /curve should be diminishing or linear");
        }
        for (String k : spec.scopeKeys().keySet()) if (k == null || !k.matches(SCOPE_KEY)) return Registered.refused("invalid: /scope_keys/" + k + " isn't a key name");
        String ns = id.substring(0, id.indexOf(':'));
        String mod = modOf(owner);
        synchronized (this) {
            if (!own && (RESERVED.contains(ns) || Library.GAMES.contains(ns))) return Registered.refused("reserved: the namespace " + ns + " is CommandDeck's");
            String holder = namespaces.get(ns);
            if (holder != null && !holder.equals(mod)) return Registered.refused("namespace_taken: " + ns + " belongs to " + holder);
            KindEntry old = kinds.get(id);
            if (old != null && !old.owner().equals(owner)) return Registered.refused("duplicate: " + id + " is " + old.owner() + "'s");
            namespaces.put(ns, mod);
            kinds.put(id, new KindEntry(owner, id, spec));
            for (Rule r : rules.values()) if (r.kind().equals(id)) warnScope(r, spec);
        }
        return Registered.accepted();
    }

    /** CommandDeck's own two loot kinds (bonus.md, "Kinds"): both diminishing; quantity floored at -1, extra rolls at 0. */
    public void registerLootKinds(String owner) {
        Map<String, String> drop = new java.util.LinkedHashMap<>();
        drop.put("source_kind", "block, mob, container or list");
        drop.put("source", "the block's, role's or list's id");
        drop.put("list", "the drop list rolled (after a list swap)");
        drop.put("route", "breaking, soft, harvest, physics or tool");
        drop.put("source_tags", "the source's block_tag or entity_tag memberships");
        Map<String, String> perItem = new java.util.LinkedHashMap<>(drop);
        perItem.put("item", "the item, asked per item");
        perItem.put("item_tags", "the item's item_tag memberships");
        registerOwnKind(owner, LOOT_QUANTITY, new KindSpec("Drop quantity: +0.10 is 10% more of each item that drops", 1.0, -1.0, KindSpec.DIMINISHING, perItem));
        registerOwnKind(owner, LOOT_EXTRA_ROLL, new KindSpec("Extra rolls of a drop's list: +0.5 is half a roll on average", 1.0, 0.0, KindSpec.DIMINISHING, drop));
    }

    /** A scope key the kind doesn't list can never match: almost always a typo (bonus.md, "Checking a rule"). */
    private void warnScope(Rule r, KindSpec spec) {
        for (String k : r.scope().keySet()) {
            if (!spec.scopeKeys().containsKey(k)) {
                logOnce("bonus: " + r.key() + ": the scope key " + k + " isn't one of " + r.kind() + "'s facts (" + String.join(", ", spec.scopeKeys().keySet())
                    + "), so the rule can never match; is it a typo?");
            }
        }
    }

    /** The registered kinds, by id: their owner and spec. */
    public synchronized Map<String, Map.Entry<String, KindSpec>> kinds() {
        Map<String, Map.Entry<String, KindSpec>> out = new TreeMap<>();
        kinds.forEach((id, k) -> out.put(id, Map.entry(k.owner(), k.spec())));
        return out;
    }

    /** A kind's spec, or null when nobody registered it. */
    public synchronized KindSpec kind(String id) {
        KindEntry k = kinds.get(id);
        return k == null ? null : k.spec();
    }

    /** The cap in force for a kind: the operator's, else its spec's. */
    public double capOf(String kind, KindSpec spec) {
        Map<String, Double> c = caps.get();
        Double v = c == null ? null : c.get(kind);
        return v != null ? v : spec.cap();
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
        return r;
    }

    /** A rule from a mod's own files. */
    public record ContentRule(String owner, String name, String json) {}

    /** The rules {@link #replaceContent} put in, by key. */
    private final Set<String> fromContent = new java.util.HashSet<>();

    /** Why a rule isn't in the format, or null. Registers nothing (since 1.4.2). */
    public String check(String owner, String name, String ruleJson) {
        if (name == null || !name.matches(NAME)) return "invalid: a rule's name is lower case: letters, digits and _ . / -";
        try {
            read(owner, name, Jv.parse(ruleJson == null ? "" : ruleJson));
            return null;
        } catch (Jv.ParseException e) {
            return "invalid: not JSON (" + e.getMessage() + ")";
        } catch (Invalid e) {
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
                if (r != null) perMod.merge(modOf(r.owner()), -1, Integer::sum);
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

    private Registered registerParsed(String owner, String name, Object doc) {
        if (owner == null || owner.isBlank()) return Registered.refused("invalid: a rule needs its owner");
        if (name == null || !name.matches(NAME)) return Registered.refused("invalid: a rule's name is lower case: letters, digits and _ . / -");
        Rule rule;
        try {
            rule = read(owner, name, doc);
        } catch (Invalid e) {
            return Registered.refused(e.getMessage());
        }
        synchronized (this) {
            String key = rule.key();
            if (!rules.containsKey(key)) {
                if (rules.size() >= MAX_TOTAL) return Registered.refused("too_many: there are already " + MAX_TOTAL + " bonus rules");
                String mod = modOf(owner);
                if (perMod.getOrDefault(mod, 0) >= MAX_PER_MOD) return Registered.refused("too_many: " + mod + " already has " + MAX_PER_MOD + " bonus rules");
                perMod.merge(mod, 1, Integer::sum);
            }
            rules.put(key, rule);
            snapshot = null;
            KindEntry k = kinds.get(rule.kind());
            if (k != null) warnScope(rule, k.spec());
        }
        return Registered.accepted();
    }

    static final class Invalid extends Exception {
        private static final long serialVersionUID = 1L;

        Invalid(String pointer, String message) {
            super("invalid: " + (pointer.isEmpty() ? "" : pointer + ": ") + message);
        }

        Invalid(String message) {
            super(message);
        }
    }

    @SuppressWarnings("unchecked")
    private Rule read(String owner, String name, Object doc) throws Invalid {
        if (!(doc instanceof Map<?, ?> raw)) throw new Invalid("", "a rule is a JSON object");
        Map<String, Object> m = (Map<String, Object>) raw;
        for (String f : m.keySet()) if (!Set.of("kind", "value", "when", "scope", "group").contains(f)) throw new Invalid("/" + f, "isn't a field of a bonus rule");
        if (!(m.get("kind") instanceof String kind) || !kind.matches(KIND_ID)) throw new Invalid("/kind", "is required: a kind id, <namespace>:<name>");
        if (!m.containsKey("value")) throw new Invalid("/value", "is required");
        double value = number(m.get("value"), "/value");
        Object when = m.get("when");
        if (m.containsKey("when")) {
            for (Problem p : lib.validateParsed(when, "/when")) {
                // A type may register later: until then it's UNKNOWN, so the rule doesn't count.
                if (p.code() == Problem.Code.UNKNOWN_TYPE || p.code() == Problem.Code.UNKNOWN_SELECTOR) {
                    logOnce("bonus: " + owner + "/" + name + ": " + p.pointer() + ": " + p.message() + " (UNKNOWN until it's registered)");
                    continue;
                }
                throw new Invalid(p.code().wire() + ": " + p.pointer() + ": " + p.message());
            }
        }
        Map<String, List<String>> scope = new TreeMap<>();
        if (m.containsKey("scope")) {
            if (!(m.get("scope") instanceof Map<?, ?> s)) throw new Invalid("/scope", "should be an object: key to a list of values");
            for (Map.Entry<?, ?> e : s.entrySet()) {
                String k = String.valueOf(e.getKey());
                if (!k.matches(SCOPE_KEY)) throw new Invalid("/scope/" + k, "isn't a key name (lower case letters, digits and _)");
                if (!(e.getValue() instanceof List<?> l) || l.isEmpty()) throw new Invalid("/scope/" + k, "should be a list of at least one value");
                List<String> vals = new ArrayList<>();
                for (int i = 0; i < l.size(); i++) {
                    if (!(l.get(i) instanceof String v) || v.isEmpty()) throw new Invalid("/scope/" + k + "/" + i, "should be text");
                    vals.add(v);
                }
                scope.put(k, List.copyOf(vals));
            }
        }
        String group = null;
        if (m.containsKey("group")) {
            if (!(m.get("group") instanceof String g) || !g.matches(KIND_ID)) throw new Invalid("/group", "should be <namespace>:<name>, lower case");
            group = g;
        }
        return new Rule(owner, name, kind, value, when, Map.copyOf(scope), group, Canonical.json(m));
    }

    private static double number(Object v, String at) throws Invalid {
        BigDecimal d = v instanceof Long l ? BigDecimal.valueOf(l) : v instanceof BigDecimal b ? b : null;
        if (d == null) throw new Invalid(at, "should be a number");
        if (d.doubleValue() < -10 || d.doubleValue() > 10) throw new Invalid(at, "should be from -10 to 10");
        if (Math.max(0, d.stripTrailingZeros().scale()) > 3) throw new Invalid(at, "has more than 3 decimal places");
        return d.doubleValue();
    }

    @Override
    public Registered registerProvider(String owner, String name, String kind, String group, Provider provider) {
        if (owner == null || owner.isBlank()) return Registered.refused("invalid: a provider needs its owner");
        if (name == null || !name.matches(NAME)) return Registered.refused("invalid: a provider's name is lower case: letters, digits and _ . / -");
        if (kind == null || !kind.matches(KIND_ID)) return Registered.refused("invalid: a provider's kind is <namespace>:<name>");
        if (group != null && !group.matches(KIND_ID)) return Registered.refused("invalid: a group is <namespace>:<name>, lower case");
        if (provider == null) return Registered.refused("invalid: a provider needs its callback");
        String mod = modOf(owner);
        synchronized (this) {
            String key = owner + "/" + name;
            if (!providers.containsKey(key)) {
                long mine = providers.values().stream().filter(p -> modOf(p.owner()).equals(mod)).count();
                if (mine >= MAX_PROVIDERS_PER_MOD) return Registered.refused("too_many: " + mod + " already has " + MAX_PROVIDERS_PER_MOD + " providers");
            }
            providers.put(key, new ProviderEntry(owner, name, kind, group, provider));
            snapshot = null;
        }
        return Registered.accepted();
    }

    @Override
    public synchronized int removeAll(String owner) {
        if (owner == null || owner.isBlank()) return 0;
        int before = rules.size() + providers.size() + kinds.size();
        rules.values().removeIf(r -> {
            boolean gone = mine(r.owner(), owner);
            if (gone) perMod.merge(modOf(r.owner()), -1, Integer::sum);
            return gone;
        });
        providers.values().removeIf(p -> mine(p.owner(), owner));
        kinds.values().removeIf(k -> mine(k.owner(), owner));
        int gone = before - rules.size() - providers.size() - kinds.size();
        if (gone > 0) snapshot = null;
        return gone;
    }

    private static boolean mine(String of, String owner) {
        return of.equals(owner) || of.startsWith(owner + "/");
    }

    /**
     * Reads the server's rule files (the {@code bonus} folder; format {@code hledjolf.bonus.rules} 1.0), replacing every
     * rule they gave before, as the loot folder is read. Returns the problems, one line each, naming the file and rule.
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

    /** Every rule and provider, as {@code owner/name}, sorted. */
    public synchronized List<String> names() {
        List<String> out = new ArrayList<>(rules.keySet());
        out.addAll(providers.keySet());
        out.sort(null);
        return out;
    }

    /** Whether any rule or provider adds to a kind: a reader's cheap check before asking. */
    public boolean hasContributions(String kind) {
        Snapshot s = snapshot();
        return s.rules().containsKey(kind) || s.providers().containsKey(kind);
    }

    private Snapshot snapshot() {
        Snapshot s = snapshot;
        if (s != null) return s;
        synchronized (this) {
            if (snapshot == null) {
                Map<String, List<Rule>> r = new HashMap<>();
                for (Rule x : rules.values()) r.computeIfAbsent(x.kind(), k -> new ArrayList<>()).add(x);
                Map<String, List<ProviderEntry>> p = new HashMap<>();
                for (ProviderEntry x : providers.values()) p.computeIfAbsent(x.kind(), k -> new ArrayList<>()).add(x);
                Comparator<Rule> byRule = Comparator.comparing(Rule::owner).thenComparing(Rule::name);
                Comparator<ProviderEntry> byProvider = Comparator.comparing(ProviderEntry::owner).thenComparing(ProviderEntry::name);
                r.replaceAll((k, l) -> l.stream().sorted(byRule).toList());
                p.replaceAll((k, l) -> l.stream().sorted(byProvider).toList());
                snapshot = new Snapshot(Map.copyOf(r), Map.copyOf(p));
            }
            return snapshot;
        }
    }

    // ---- asking -------------------------------------------------------------------------------------------------

    @Override
    public Answer bonus(String kind, String actor, Map<String, List<String>> scope, String world, BlockPos pos) {
        if (Boolean.FALSE.equals(host.onWorldThread(world))) {
            String who = host.caller();
            logOnce("bonus: " + (who == null ? "a mod" : who) + " asked about " + kind + " off the world thread; questions are answered on the world's"
                + " own thread, so it got 0 (reason \"wrong thread\")");
            return new Answer(0, 0, List.of(), "", false, "wrong thread");
        }
        KindSpec spec = kind == null ? null : kind(kind);
        if (spec == null) return new Answer(0, 0, List.of(), "", false, "unknown kind");
        Tally t = tally(kind, actor, scope, world, pos, null);
        double sum = Math.max(spec.floor(), t.sum());
        double value = curve(sum, capOf(kind, spec), spec.curve());
        List<Answer.Contribution> cs = new ArrayList<>();
        for (Part p : t.parts()) cs.add(new Answer.Contribution(p.owner(), p.name(), p.provider(), p.group(), p.value(), p.counted()));
        String reason = value == 0 && actor == null ? "no actor" : null;
        return new Answer(value, sum, cs, fingerprint(t.parts()), t.partial(), reason);
    }

    /** The curve: a positive sum diminishing toward the cap, or clamped to it ({@code linear}); a cap of 0 is off; a negative sum isn't curved. */
    public static double curve(double sum, double cap, String curve) {
        if (cap <= 0) return 0;
        if (sum <= 0) return sum;
        return KindSpec.LINEAR.equals(curve) ? Math.min(sum, cap) : cap * (1 - Math.exp(-sum / cap));
    }

    /**
     * The contributions to one question, with groups applied, before the floor and the curve. For readers inside
     * CommandDeck that add their own contributions (the loot rules' scale): {@code ctx}, when given, is the context a
     * rule's {@code when} is judged in, else the host's.
     */
    public Tally tally(String kind, String actor, Map<String, List<String>> scope, String world, BlockPos pos, Context ctx) {
        Snapshot s = snapshot();
        List<Rule> rs = s.rules().getOrDefault(kind, List.of());
        List<ProviderEntry> ps = s.providers().getOrDefault(kind, List.of());
        if (rs.isEmpty() && ps.isEmpty()) return Tally.EMPTY;
        Map<String, List<String>> facts = scope == null ? Map.of() : scope;
        Context c = ctx != null ? ctx : host.context(actor, world, pos);
        long start = nanos.getAsLong();
        boolean partial = false;
        List<Part> took = new ArrayList<>();
        for (Rule r : rs) {
            if (over(start)) {
                partial = true;
                break;
            }
            if (!matches(r.scope(), facts)) continue;
            if (r.when() != null && lib.evaluateParsed(r.when(), "/when", c).answer() != hledjolf.conditions.api.Answer.TRUE) continue;
            took.add(new Part(r.owner(), r.name(), kind, false, r.group(), r.value(), true, r.canonical()));
        }
        if (!partial) {
            BonusQuestion q = new BonusQuestion(kind, actor, facts, world, pos);
            for (ProviderEntry p : ps) {
                if (over(start)) {
                    partial = true;
                    break;
                }
                Double v;
                long t0 = nanos.getAsLong();
                try {
                    v = p.provider().value(q);
                } catch (RuntimeException e) {
                    logOnce("bonus: the provider " + p.key() + " (owner " + p.owner() + ") threw: " + e);
                    continue;
                }
                if (providerBudgetNanos > 0 && nanos.getAsLong() - t0 > providerBudgetNanos) {
                    logOnce("bonus: the provider " + p.key() + " (owner " + p.owner() + ") ran over its budget; its value is left out");
                    continue;
                }
                if (v == null) continue;
                if (!Double.isFinite(v) || v < -10 || v > 10) {
                    logOnce("bonus: the provider " + p.key() + " (owner " + p.owner() + ") returned " + v + ", outside -10 to 10; left out");
                    continue;
                }
                took.add(new Part(p.owner(), p.name(), kind, true, p.group(), v, true, null));
            }
        }
        if (partial) logOnce("bonus: a question about " + kind + " ran out of its budget; the rest of its contributions were skipped");
        took.sort(Comparator.comparing(Part::owner).thenComparing(Part::name));
        List<Part> parts = groups(took);
        double sum = 0;
        for (Part p : parts) if (p.counted()) sum += p.value();
        return new Tally(List.copyOf(parts), sum, partial);
    }

    private boolean over(long start) {
        return questionBudgetNanos > 0 && nanos.getAsLong() - start > questionBudgetNanos;
    }

    /** Every key the rule gives must be in the question, with at least one matching value. */
    static boolean matches(Map<String, List<String>> scope, Map<String, List<String>> facts) {
        for (Map.Entry<String, List<String>> e : scope.entrySet()) {
            List<String> have = facts.get(e.getKey());
            if (have == null || have.isEmpty()) return false;
            boolean any = false;
            for (String v : e.getValue()) {
                if (have.contains(v)) {
                    any = true;
                    break;
                }
            }
            if (!any) return false;
        }
        return true;
    }

    /** Within a group, only the largest positive value and the most negative one count (ties: the first in owner/name order). */
    private static List<Part> groups(List<Part> took) {
        Map<String, Integer> best = new HashMap<>(), worst = new HashMap<>();
        for (int i = 0; i < took.size(); i++) {
            Part p = took.get(i);
            if (p.group() == null) continue;
            if (p.value() > 0) {
                Integer b = best.get(p.group());
                if (b == null || p.value() > took.get(b).value()) best.put(p.group(), i);
            } else if (p.value() < 0) {
                Integer w = worst.get(p.group());
                if (w == null || p.value() < took.get(w).value()) worst.put(p.group(), i);
            }
        }
        List<Part> out = new ArrayList<>(took.size());
        for (int i = 0; i < took.size(); i++) {
            Part p = took.get(i);
            boolean counted = p.group() == null || Integer.valueOf(i).equals(best.get(p.group())) || Integer.valueOf(i).equals(worst.get(p.group()));
            out.add(counted == p.counted() ? p : new Part(p.owner(), p.name(), p.kind(), p.provider(), p.group(), p.value(), counted, p.rule()));
        }
        return out;
    }

    // ---- the fingerprint ----------------------------------------------------------------------------------------

    /** {@code bonus.md}, "The fingerprint": what took part, sorted by owner and then name; {@code ""} when nothing did. */
    public static String fingerprint(List<Part> parts) {
        if (parts.isEmpty()) return "";
        List<String> entries = new ArrayList<>();
        for (Part p : parts) entries.add(entry(p));
        return hash(entries);
    }

    /** A question's entry: keys sorted (counted, group, kind, name, owner, then rule or value). */
    static String entry(Part p) {
        StringBuilder b = new StringBuilder("{\"counted\":").append(p.counted());
        if (p.group() != null) b.append(",\"group\":").append(Jv.write(p.group()));
        b.append(",\"kind\":").append(p.provider() ? "\"provider\"" : "\"rule\"").append(",\"name\":").append(Jv.write(p.name()))
            .append(",\"owner\":").append(Jv.write(p.owner()));
        if (p.provider()) b.append(",\"value\":").append(Canonical.number(p.value()));
        else b.append(",\"rule\":").append(p.rule());
        return b.append('}').toString();
    }

    /**
     * The entry a drop's fingerprint gets for an outside contribution ({@code loot.md}, "The fingerprint"): keys sorted
     * ({@code bonus_kind}, counted, group, {@code kind: "bonus"}, name, owner, value).
     */
    public static String lootEntry(Part p) {
        StringBuilder b = new StringBuilder("{\"bonus_kind\":").append(Jv.write(p.kind())).append(",\"counted\":").append(p.counted());
        if (p.group() != null) b.append(",\"group\":").append(Jv.write(p.group()));
        return b.append(",\"kind\":\"bonus\",\"name\":").append(Jv.write(p.name())).append(",\"owner\":").append(Jv.write(p.owner()))
            .append(",\"value\":").append(Canonical.number(p.value())).append('}').toString();
    }

    /** The first 16 hex characters of the SHA-256 of the entries as one JSON array, in the order given. */
    public static String hash(List<String> entries) {
        String text = "[" + String.join(",", entries) + "]";
        try {
            byte[] h = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder b = new StringBuilder(32);
            for (int i = 0; i < 8; i++) b.append(Character.forDigit((h[i] >> 4) & 0xf, 16)).append(Character.forDigit(h[i] & 0xf, 16));
            return b.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("no SHA-256", e);
        }
    }
}
