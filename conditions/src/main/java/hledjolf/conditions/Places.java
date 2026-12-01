package hledjolf.conditions;

import hledjolf.conditions.api.Place;
import hledjolf.conditions.api.PlaceSource;
import hledjolf.conditions.api.Registered;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * Place sources, one per namespace ({@code blocks.md}, "Places"; {@code conditions-api.md}, "Place sources"). A
 * reference is {@code place:<namespace>:<id>}; the library never interprets the id, and never keeps an answer past
 * the evaluation that asked (watches re-resolve on their own schedule).
 */
final class Places {
    static final Pattern REFERENCE = Pattern.compile("^place:([a-z][a-z0-9_]*):(.+)$");
    private static final Pattern NAMESPACE = Pattern.compile("^[a-z][a-z0-9_]*$");

    private record Source(String owner, PlaceSource source) {}

    private final Map<String, Source> sources = new ConcurrentHashMap<>();
    private final Library lib;

    Places(Library lib) {
        this.lib = lib;
    }

    synchronized Registered register(String namespace, String owner, PlaceSource source) {
        if (namespace == null || !NAMESPACE.matcher(namespace).matches()) return Registered.refused("invalid: a namespace is lower case, e.g. proscenium");
        if (owner == null || owner.isBlank() || source == null) return Registered.refused("invalid: a place source needs an owner and the source itself");
        if (!owner.equals(Library.OWN) && (namespace.equals("core") || namespace.equals("test") || Library.GAMES.contains(namespace))) {
            return Registered.refused("reserved: the namespace " + namespace + " is the library's own");
        }
        Source old = sources.get(namespace);
        if (old != null && !old.owner().equals(owner)) return Registered.refused("namespace_taken: " + namespace + " belongs to " + old.owner());
        sources.put(namespace, new Source(owner, source));
        return Registered.accepted();
    }

    /** For the test harness: a source for the reserved {@code test} namespace. */
    void registerForTest(String namespace, PlaceSource source) {
        sources.put(namespace, new Source("test", source));
    }

    static boolean isReference(Object v) {
        return v instanceof String s && REFERENCE.matcher(s).matches();
    }

    /** Whether a source is registered for this reference's namespace. */
    boolean hasSource(String reference) {
        java.util.regex.Matcher m = REFERENCE.matcher(reference);
        return m.matches() && sources.containsKey(m.group(1));
    }

    /** The place, or null: no source for the namespace, it doesn't know the id, or it threw or ran late. */
    Place resolve(String reference) {
        java.util.regex.Matcher m = REFERENCE.matcher(reference);
        if (!m.matches()) return null;
        Source s = sources.get(m.group(1));
        if (s == null) return null;
        String id = m.group(2);
        return lib.timed(s.owner(), "the place source for " + m.group(1), () -> s.source().resolve(id));
    }
}
