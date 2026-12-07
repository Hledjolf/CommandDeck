package hledjolf.events;

import hledjolf.conditions.Jv;
import hledjolf.conditions.Library;
import hledjolf.conditions.Registries;
import hledjolf.conditions.JsonCheck;
import hledjolf.conditions.api.JsonObjectView;
import hledjolf.conditions.api.Registered;
import hledjolf.events.api.Emitted;
import hledjolf.events.api.EventFilter;
import hledjolf.events.api.EventTypeInfo;
import hledjolf.events.api.EventTypeRegistration;
import hledjolf.events.api.EventView;
import hledjolf.events.api.Events;
import hledjolf.events.api.Listener;
import hledjolf.events.api.Subscription;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;

/**
 * The event bus ({@code events.md}). Emits may come from any game thread and go to their world's queue; the
 * adapter calls {@link #deliver(String)} at the end of each world's tick, on its thread, and for server-wide events
 * once a tick on the thread it chooses. An event goes to the subscriptions there were when it was emitted, less those
 * cancelled since. Delivery has a budget per call ({@code event_budget_ms}); what's left waits
 * for the next tick, in order. Subscribers run with the evaluator's budget; one over it on
 * {@link #SUSPEND_OVER} of its last {@link #SUSPEND_WINDOW} calls is suspended until an operator resumes it.
 */
public final class EventBus implements Events {
    public static final String API_VERSION = "1.1";
    public static final int MAX_PAYLOAD_BYTES = 4096;
    public static final int MAX_SUBSCRIPTIONS_PER_MOD = 256;
    public static final int MAX_SUBSCRIPTIONS = 4096;
    public static final int SUSPEND_OVER = 10;
    public static final int SUSPEND_WINDOW = 20;
    public static final String DEED = "core.deed";
    /** A drop made final by the loot applier (since 1.4.1, {@code loot.md}). */
    public static final String LOOT_DROPPED = "core.loot_dropped";
    /** CommandDeck's own events, which only the library emits. */
    public static final Set<String> LIBRARY_ONLY = Set.of("core.near_enter", "core.near_leave", "core.block_changed", LOOT_DROPPED);

    private static final Pattern TYPE = Pattern.compile("^[a-z][a-z0-9_]*\\.[a-z][a-z0-9_]*$");
    private static final Pattern SUBSCRIBE = Pattern.compile("^[a-z][a-z0-9_]*\\.(\\*|[a-z][a-z0-9_]*)$");
    private static final long LOG_EVERY_MICROS = 60_000_000L;

    /** What the adapter knows about the game. */
    public interface Host {
        /** Whether the caller is on one of the game's own threads (not a worker). */
        boolean onGameThread();

        /** The calling mod's id, as the game reports it, for {@link #emit}. */
        String callerMod();

        /** The world's tick now; null world: the server's. */
        long tick(String world);

        /** Players and NPCs within the radius, alive and loaded (on the game's thread). */
        List<String> witnesses(String world, double x, double y, double z, double radius);
    }

    public interface Log {
        void warn(String message);

        void severe(String message, Throwable error);
    }

    /**
     * The operator's settings: {@code event_queue_max} per world, {@code event_budget_ms} per world per tick, and a
     * subscriber's budget ({@code condition_budget_ms}), in microseconds.
     */
    public record Limits(int queueMax, long budgetMicros, long subscriberBudgetMicros) {
        public static final Limits DEFAULTS = new Limits(4096, 2000, 2000);
    }

    /** One subscription, for {@code /deck events}. */
    public record SubscriptionInfo(String owner, String pattern, long calls, long slowestMicros, boolean suspended,
                                   boolean waitingForType) {}

    private record TypeEntry(EventTypeRegistration reg, Map<String, Object> schema, AtomicLong delivered) {}

    /** {@code to}: the subscriptions to this type at the emit, in the order they were made. */
    private record Event(String type, long id, long tick, String world, String emitter, String owner,
                         Map<String, Object> map, String json, List<Sub> to) implements EventView {
        @Override
        public JsonObjectView payload() {
            return Jv.view(map);
        }

        @Override
        public String payloadJson() {
            return json;
        }
    }

    private final class Sub implements Subscription {
        final String owner;
        final String pattern;
        /** A namespace's pattern ({@code mymod.*}) as its types start ({@code mymod.}); else null. */
        final String starts;
        final EventFilter filter;
        final Listener listener;
        /** An operator's {@code /deck events watch}: may be {@code *}, isn't counted or suspended. */
        final boolean tap;
        final boolean[] recent = new boolean[SUSPEND_WINDOW];
        int next;
        int overs;
        volatile long calls;
        volatile long slowest;
        volatile boolean cancelled;
        volatile boolean suspended;

        Sub(String owner, String pattern, EventFilter filter, Listener listener, boolean tap) {
            this.owner = owner;
            this.pattern = pattern;
            this.starts = pattern.endsWith(".*") ? pattern.substring(0, pattern.length() - 1) : null;
            this.filter = filter == null ? EventFilter.any() : filter;
            this.listener = listener;
            this.tap = tap;
        }

        @Override
        public boolean ok() {
            return true;
        }

        @Override
        public String code() {
            return null;
        }

        @Override
        public String message() {
            return null;
        }

        @Override
        public void cancel() {
            cancelled = true;
            // Out of the list first: while it might still get an event, its type counts as heard.
            if (subs.remove(this)) listening.computeIfPresent(pattern, (p, n) -> n == 1 ? null : n - 1);
        }

        boolean hears(String type) {
            return starts != null ? type.startsWith(starts) : pattern.equals(type) || pattern.equals("*");
        }

        /** Records one call; true when this one tipped it into suspension. */
        synchronized boolean record(boolean over) {
            if (recent[next]) overs--;
            recent[next] = over;
            if (over) overs++;
            next = (next + 1) % SUSPEND_WINDOW;
            if (!tap && !suspended && overs >= SUSPEND_OVER) {
                suspended = true;
                return true;
            }
            return false;
        }

        synchronized void resume() {
            java.util.Arrays.fill(recent, false);
            overs = 0;
            next = 0;
            suspended = false;
        }
    }

    private record Refused(String code, String message) implements Subscription {
        @Override
        public boolean ok() {
            return false;
        }

        @Override
        public void cancel() {}
    }

    private final Host host;
    private final LongSupplier clock;
    private final Log log;
    private final Registries registries;
    private final String library;
    private final Map<String, TypeEntry> types = new ConcurrentHashMap<>();
    private final Map<String, String> namespaces = new ConcurrentHashMap<>();
    private final CopyOnWriteArrayList<Sub> subs = new CopyOnWriteArrayList<>();
    /** How many subscriptions each pattern has, so {@link #heard} is a lookup. */
    private final Map<String, Integer> listening = new ConcurrentHashMap<>();
    private final Map<String, Queue<Event>> queues = new ConcurrentHashMap<>();
    private final Map<String, AtomicInteger> queued = new ConcurrentHashMap<>();
    private final Map<String, Long> fullLogged = new ConcurrentHashMap<>();
    private final AtomicLong nextId = new AtomicLong();
    private volatile Limits limits = Limits.DEFAULTS;

    /**
     * {@code library}: the hosting mod's id, which owns the {@code core} types and emits CommandDeck's own events.
     * {@code registries}: the condition library's, for {@code deed_kind}.
     */
    public EventBus(Host host, LongSupplier microsClock, Log log, Registries registries, String library) {
        this.host = host;
        this.clock = microsClock;
        this.log = log;
        this.registries = registries;
        this.library = library;
        registerCore();
    }

    public void limits(Limits l) {
        limits = l;
    }

    @Override
    public String apiVersion() {
        return API_VERSION;
    }

    @Override
    public Registered registerEventType(EventTypeRegistration r) {
        return register(r, false);
    }

    private Registered register(EventTypeRegistration r, boolean own) {
        if (r == null || r.type() == null || !TYPE.matcher(r.type()).matches()) {
            return Registered.refused("invalid: a type is <namespace>.<name>, lower case, e.g. mymod.found_thing");
        }
        if (r.owner() == null || r.owner().isBlank()) return Registered.refused("invalid: a type needs its owner, the registering mod's id");
        String ns = r.type().substring(0, r.type().indexOf('.'));
        if (!own && (ns.equals("core") || Library.GAMES.contains(ns))) return Registered.refused("reserved: the namespace " + ns + " is the library's own");
        if (!own && ns.equals("test") && !r.owner().equals("test")) return Registered.refused("reserved: the namespace test is for shared test cases");
        Object schema;
        try {
            schema = r.schema() == null ? null : Jv.parse(r.schema());
        } catch (RuntimeException e) {
            return Registered.refused("invalid: the schema isn't JSON: " + e.getMessage());
        }
        String bad = JsonCheck.unusable(schema);
        if (bad != null) return Registered.refused("invalid: " + bad);
        synchronized (this) {
            String holder = namespaces.get(ns);
            if (holder != null && !holder.equals(r.owner())) return Registered.refused("namespace_taken: " + ns + " belongs to " + holder);
            TypeEntry old = types.get(r.type());
            if (old != null && !old.reg().owner().equals(r.owner())) return Registered.refused("duplicate: " + r.type() + " is " + old.reg().owner() + "'s");
            namespaces.put(ns, r.owner());
            @SuppressWarnings("unchecked")
            Map<String, Object> map = (Map<String, Object>) schema;
            types.put(r.type(), new TypeEntry(r, map, old == null ? new AtomicLong() : old.delivered()));
        }
        return Registered.accepted();
    }

    @Override
    public Emitted emit(String type, String payloadJson, String world, String owner) {
        String emitter = host.callerMod();
        if (emitter == null || emitter.isBlank()) return Emitted.refused("invalid", null, "The bus can't tell which mod is emitting.");
        if (emitter.equals(library)) return emitAs(library, type, payloadJson, world, owner, true);
        return emitAs(emitter, type, payloadJson, world, owner, false);
    }

    /** CommandDeck's own events (near and block watches): emitted as the library. */
    public Emitted emitOwn(String type, Map<String, Object> payload, String world, String owner) {
        return emitAs(library, type, Jv.write(payload), world, owner, true);
    }

    /**
     * An emit whose emitter is already known: the adapter's {@link #emit}, and the test harness. From any thread
     * (since 1.4.1, {@code events.md}; 1.4.0 already took a plain thread's): the event goes to the named world's
     * queue and is delivered on that world's thread, in order.
     */
    @SuppressWarnings("unchecked")
    public Emitted emitAs(String emitter, String type, String payloadJson, String world, String owner, boolean asLibrary) {
        TypeEntry t = type == null ? null : types.get(type);
        if (t == null) return Emitted.refused("unknown_type", null, "No event type " + type + " is registered.");
        if (LIBRARY_ONLY.contains(type) && !asLibrary) return Emitted.refused("reserved", null, type + " is emitted only by CommandDeck.");
        Object parsed;
        try {
            parsed = Jv.parse(payloadJson == null ? "" : payloadJson);
        } catch (RuntimeException e) {
            return Emitted.refused("invalid", "", "The payload isn't JSON: " + e.getMessage());
        }
        if (!(parsed instanceof Map<?, ?>)) return Emitted.refused("invalid", "", "A payload is a JSON object.");
        Map<String, Object> map = (Map<String, Object>) parsed;
        String json = Jv.write(map);
        if (json.getBytes(StandardCharsets.UTF_8).length > MAX_PAYLOAD_BYTES) {
            return Emitted.refused("too_large", null, "A payload is at most " + MAX_PAYLOAD_BYTES + " bytes as JSON text.");
        }
        JsonCheck.Failure f = JsonCheck.check(t.schema(), map);
        if (f != null) return Emitted.refused("invalid", f.pointer(), (f.pointer().isEmpty() ? "The payload " : f.pointer() + " ") + f.message());
        if (type.equals(DEED)) {
            Emitted d = checkDeed(emitter, map);
            if (d != null) return d;
        }
        String key = key(world);
        AtomicInteger n = queued.computeIfAbsent(key, k -> new AtomicInteger());
        if (n.get() >= limits.queueMax()) {
            long now = clock.getAsLong();
            Long last = fullLogged.get(emitter);
            if (last == null || now - last >= LOG_EVERY_MICROS) {
                fullLogged.put(emitter, now);
                log.warn("[Events] " + emitter + " filled the event queue of " + (world == null ? "the server" : "world " + world)
                    + " (" + limits.queueMax() + " waiting); its events are refused. An emitter that hits this is looping");
            }
            return Emitted.refused("queue_full", null, "The event queue is full.");
        }
        // Who gets it is decided here, by one look at the list: a subscription made later, even in this tick, doesn't.
        List<Sub> to = new ArrayList<>();
        for (Sub s : subs) if (s.hears(type)) to.add(s);
        long id = nextId.incrementAndGet();
        n.incrementAndGet();
        queues.computeIfAbsent(key, k -> new ConcurrentLinkedQueue<>())
            .add(new Event(type, id, host.tick(world), world, emitter, owner, map, json, to));
        return Emitted.accepted(id);
    }

    /** A deed's {@code detail} keys must be the emitter's own namespaces ({@code deed.md}, "The payload"). */
    @SuppressWarnings("unchecked")
    private Emitted checkDeed(String emitter, Map<String, Object> deed) {
        if (!(deed.get("detail") instanceof Map<?, ?> detail)) return null;
        Set<String> own = namespacesOf(emitter);
        for (String k : ((Map<String, Object>) detail).keySet()) {
            if (!own.contains(k)) {
                return Emitted.refused("invalid", "/detail/" + k, "A deed's detail holds only the emitter's own namespace ("
                    + String.join(", ", own) + "), not " + k + ".");
            }
        }
        return null;
    }

    /** The namespaces a mod may write under: its name in lower case, and the event namespaces it registered. */
    private Set<String> namespacesOf(String emitter) {
        Set<String> out = new TreeSet<>();
        String name = emitter.substring(emitter.indexOf(':') + 1).toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_]", "");
        if (!name.isEmpty()) out.add(name);
        namespaces.forEach((ns, holder) -> {
            if (holder.equals(emitter)) out.add(ns);
        });
        return out;
    }

    @Override
    public Subscription subscribe(String owner, String pattern, EventFilter filter, Listener listener) {
        if (owner == null || owner.isBlank() || listener == null) return new Refused("invalid", "A subscription needs an owner and a listener.");
        if ("*".equals(pattern)) return new Refused("invalid", "Listening to every event is for operators: /deck events watch *.");
        if (pattern == null || !SUBSCRIBE.matcher(pattern).matches()) {
            return new Refused("invalid", "A pattern is a type (core.deed) or a namespace with a star (mymod.*).");
        }
        String mod = modOf(owner);
        int mine = 0;
        int all = 0;
        for (Sub s : subs) {
            if (s.tap) continue;
            all++;
            if (modOf(s.owner).equals(mod)) mine++;
        }
        if (mine >= MAX_SUBSCRIPTIONS_PER_MOD) return new Refused("too_many", mod + " already has " + mine + " subscriptions, its most.");
        if (all >= MAX_SUBSCRIPTIONS) return new Refused("too_many", "The server already has " + all + " subscriptions, its most.");
        return add(new Sub(owner, pattern, filter, listener, false));
    }

    /** Counted before it's in the list: from the moment it could get an event, its type is heard. */
    private Sub add(Sub s) {
        listening.merge(s.pattern, 1, Integer::sum);
        subs.add(s);
        return s;
    }

    @Override
    public boolean heard(String type) {
        if (type == null || listening.isEmpty()) return false;
        if (listening.containsKey(type) || listening.containsKey("*")) return true;
        int dot = type.indexOf('.');
        return dot > 0 && listening.containsKey(type.substring(0, dot) + ".*");
    }

    /** An operator's {@code /deck events watch <pattern>}: {@code *} allowed, not counted, never suspended. */
    public Subscription tap(String owner, String pattern, Listener listener) {
        if (pattern == null || !("*".equals(pattern) || SUBSCRIBE.matcher(pattern).matches())) {
            return new Refused("invalid", "A pattern is *, a type (core.deed) or a namespace with a star (mymod.*).");
        }
        return add(new Sub(owner, pattern, null, listener, true));
    }

    @Override
    public int removeAll(String owner) {
        if (owner == null) return 0;
        int n = 0;
        for (Sub s : subs) {
            if (!s.tap && (s.owner.equals(owner) || s.owner.startsWith(owner + "/"))) {
                s.cancel();
                n++;
            }
        }
        return n;
    }

    /** Brings back suspended subscribers of this owner and its scoped owners. Returns how many. */
    public int resume(String owner) {
        int n = 0;
        for (Sub s : subs) {
            if (s.suspended && (owner == null || s.owner.equalsIgnoreCase(owner) || s.owner.startsWith(owner + "/"))) {
                s.resume();
                n++;
            }
        }
        return n;
    }

    @Override
    public List<EventTypeInfo> types() {
        List<EventTypeInfo> out = new ArrayList<>();
        for (TypeEntry t : types.values()) {
            EventTypeRegistration r = t.reg();
            out.add(new EventTypeInfo(r.type(), r.owner(), r.description(), r.since(), t.delivered().get()));
        }
        out.sort(Comparator.comparing(EventTypeInfo::type));
        return out;
    }

    /** Every subscription but operators' taps, slowest first. */
    public List<SubscriptionInfo> subscriptions() {
        List<SubscriptionInfo> out = new ArrayList<>();
        for (Sub s : subs) {
            if (s.tap) continue;
            boolean waiting = s.pattern.endsWith(".*")
                ? types.keySet().stream().noneMatch(t -> t.startsWith(s.pattern.substring(0, s.pattern.length() - 1)))
                : !types.containsKey(s.pattern);
            out.add(new SubscriptionInfo(s.owner, s.pattern, s.calls, s.slowest, s.suspended, waiting));
        }
        out.sort(Comparator.comparingLong(SubscriptionInfo::slowestMicros).reversed());
        return out;
    }

    @Override
    public List<String> witnesses(String world, double x, double y, double z, double radius) {
        double r = radius <= 0 ? 16 : Math.min(64, radius);
        return host.witnesses(world, x, y, z, r);
    }

    @Override
    public List<String> deedCategories(String kind) {
        List<String> out = new ArrayList<>();
        if (kind == null) return out;
        out.add(kind);
        Set<String> cats = registries == null ? null : registries.categories("deed_kind", kind);
        if (cats != null) {
            for (String c : new TreeSet<>(cats)) {
                if (!c.equals(kind)) out.add(c);
            }
        }
        return out;
    }

    /** Events waiting in a world's queue (null: server-wide). */
    public int waiting(String world) {
        AtomicInteger n = queued.get(key(world));
        return n == null ? 0 : n.get();
    }

    /**
     * Delivers a world's waiting events (null: the server-wide ones), on that world's thread, at the end of its
     * tick, within {@code event_budget_ms}: at least one, then while the budget lasts. Events emitted meanwhile join
     * the end of the queue. Returns how many were delivered.
     */
    public int deliver(String world) {
        String key = key(world);
        Queue<Event> q = queues.get(key);
        if (q == null) return 0;
        AtomicInteger count = queued.get(key);
        long start = clock.getAsLong();
        long budget = limits.budgetMicros();
        int n = 0;
        while (n == 0 || clock.getAsLong() - start < budget) {
            Event e = q.poll();
            if (e == null) break;
            count.decrementAndGet();
            n++;
            dispatch(e);
        }
        return n;
    }

    /** A world closed: its waiting events go nowhere. */
    public void worldClosed(String world) {
        Queue<Event> q = queues.remove(key(world));
        queued.remove(key(world));
        if (q != null && !q.isEmpty()) log.warn("[Events] World " + world + " closed with " + q.size() + " events undelivered");
    }

    private void dispatch(Event e) {
        TypeEntry t = types.get(e.type());
        if (t != null) t.delivered().incrementAndGet();
        long budget = limits.subscriberBudgetMicros();
        for (Sub s : e.to()) {
            if (s.cancelled || s.suspended || !passes(s.filter, e)) continue;
            long t0 = clock.getAsLong();
            try {
                s.listener.onEvent(e);
            } catch (Throwable x) {
                log.warn("[Events] " + s.owner + "'s subscriber to " + s.pattern + " threw on " + e.type() + " #" + e.id() + ": " + x);
            }
            long used = Math.max(0, clock.getAsLong() - t0);
            s.calls++;
            if (used > s.slowest) s.slowest = used;
            boolean over = used > budget;
            if (over && !s.tap) {
                log.warn("[Events] " + s.owner + "'s subscriber to " + s.pattern + " took " + used / 1000.0 + " ms on " + e.type()
                    + ", over its " + budget / 1000.0 + " ms");
            }
            if (s.record(over)) {
                log.severe("[Events] " + s.owner + "'s subscriber to " + s.pattern + " was over its budget on " + SUSPEND_OVER + " of its last "
                    + SUSPEND_WINDOW + " events, so it's suspended. /deck events resume " + s.owner + " brings it back", null);
            }
        }
    }

    private boolean passes(EventFilter f, Event e) {
        if (f.world() != null && !f.world().equals(e.world())) return false;
        for (Map.Entry<String, String> x : f.fields().entrySet()) {
            Object v = at(e.map(), x.getKey());
            if (v == null || !x.getValue().equals(v instanceof String str ? str : Jv.write(v))) return false;
        }
        if (f.kind() != null) {
            if (!(e.map().get("kind") instanceof String kind) || !deedCategories(kind).contains(f.kind())) return false;
        }
        return true;
    }

    /** The value at a JSON Pointer, or null. */
    private static Object at(Object v, String pointer) {
        if (pointer.isEmpty()) return v;
        for (String part : pointer.substring(1).split("/", -1)) {
            String k = part.replace("~1", "/").replace("~0", "~");
            if (v instanceof Map<?, ?> m) {
                v = m.get(k);
            } else if (v instanceof List<?> l && k.matches("\\d+") && Integer.parseInt(k) < l.size()) {
                v = l.get(Integer.parseInt(k));
            } else {
                return null;
            }
        }
        return v;
    }

    private static String modOf(String owner) {
        int slash = owner.indexOf('/');
        return (slash < 0 ? owner : owner.substring(0, slash)).toLowerCase(Locale.ROOT);
    }

    private static String key(String world) {
        return world == null ? "" : "w:" + world;
    }

    // ---- The core types.

    private static final String WATCH = "{\"type\": \"object\", \"required\": [\"owner\", \"name\"], \"properties\": {\"owner\": {\"type\": \"string\"}, \"name\": {\"type\": \"string\"}}}";
    private static final String POSITION = "{\"type\": \"array\", \"items\": {\"type\": \"number\"}, \"minItems\": 2, \"maxItems\": 3}";
    private static final String BLOCK = "{\"type\": \"object\", \"required\": [\"id\"], \"properties\": {\"id\": {\"type\": \"string\"}}}";

    private static String near(boolean leave) {
        return "{\"type\": \"object\", \"required\": [\"watch\", \"subject\", \"is_player\", \"position\", \"to\", \"distance\"" + (leave ? ", \"reason\"" : "")
            + "], \"properties\": {\"watch\": " + WATCH + ", \"subject\": {\"type\": \"string\"}, \"is_player\": {\"type\": \"boolean\"}, \"position\": "
            + POSITION + ", \"distance\": {\"type\": \"number\"}"
            + (leave ? ", \"reason\": {\"enum\": [\"moved\", \"left_world\", \"disconnected\", \"gone\"]}" : "") + "}}";
    }

    private void registerCore() {
        own("core.near_enter", near(false), "A subject came within a near watch's radius (blocks.md)");
        own("core.near_leave", near(true), "A subject went beyond a near watch's radius and margin, or left the world (blocks.md)");
        own("core.block_changed", "{\"type\": \"object\", \"required\": [\"watch\", \"position\", \"before\", \"after\"], \"properties\": {\"watch\": "
            + WATCH + ", \"position\": " + POSITION + ", \"before\": " + BLOCK + ", \"after\": " + BLOCK + "}}", "A watched block changed (blocks.md)");
        own(DEED, deedSchema(), "A character did something meaningful (deed.md)");
        own(LOOT_DROPPED, LOOT_DROPPED_SCHEMA, "A drop is final, before its items land (loot.md)", "1.4.1");
    }

    /** {@code core.loot_dropped}'s payload ({@code loot.md}, "The {@code core.loot_dropped} event"). */
    public static final String LOOT_DROPPED_SCHEMA = "{\"type\": \"object\", \"required\": [\"source\", \"list_swapped\", \"stacks\", \"fingerprint\"],"
        + " \"properties\": {\"source\": {\"type\": \"object\", \"required\": [\"kind\", \"id\"], \"properties\": {\"kind\": {\"enum\": [\"block\", \"mob\","
        + " \"container\", \"list\"]}, \"id\": {\"type\": \"string\"}, \"route\": {\"enum\": [\"breaking\", \"soft\", \"harvest\", \"physics\", \"tool\"]},"
        + " \"state\": {\"type\": \"string\"}}}, \"list\": {\"type\": \"string\"}, \"list_swapped\": {\"type\": \"boolean\"},"
        + " \"position\": " + POSITION + ", \"world\": {\"type\": \"string\"}, \"actor\": {\"type\": \"string\"},"
        + " \"stacks\": {\"type\": \"array\", \"items\": {\"type\": \"array\", \"minItems\": 2, \"maxItems\": 2}},"
        + " \"fingerprint\": {\"type\": \"string\"}, \"owner\": {\"type\": \"string\"}}}";

    private void own(String type, String schema, String description) {
        own(type, schema, description, "1.4");
    }

    private void own(String type, String schema, String description, String since) {
        Registered r = register(new EventTypeRegistration(type, library, schema, description, since), true);
        if (!r.ok()) throw new IllegalStateException("Can't register " + type + ": " + r.reason());
    }

    /** The jar's copy of the deed schema ({@code tools/gen-deed-schema.py}). */
    public static String deedSchema() {
        try (InputStream in = EventBus.class.getResourceAsStream("deed.schema.json")) {
            if (in == null) throw new IllegalStateException("deed.schema.json is missing from the jar");
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("Can't read deed.schema.json", e);
        }
    }
}
