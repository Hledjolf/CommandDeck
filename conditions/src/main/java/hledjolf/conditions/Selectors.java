package hledjolf.conditions;

import hledjolf.conditions.api.Problem;
import hledjolf.conditions.api.Registered;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * Named block selectors ({@code blocks.md}, "Named selectors"): registered by mods, or read from the server's
 * {@code selectors} folder under the {@code server} namespace. A namespace belongs to the first mod that registers
 * in it. A name may refer to other names, but never in a circle.
 */
final class Selectors {
    static final Pattern NAME = Pattern.compile("^([a-z][a-z0-9_]*):[a-z0-9_./-]+$");
    static final String SERVER = "server";
    /** Named selectors one mod may hold (CD-D075). */
    static final int MAX_PER_MOD = 1024;

    record Named(String name, String owner, Object selector) {}

    private final Map<String, Named> byName = new ConcurrentHashMap<>();
    private final Map<String, String> namespaces = new ConcurrentHashMap<>();

    Named get(String name) {
        return byName.get(name);
    }

    boolean has(String name) {
        return byName.containsKey(name);
    }

    /**
     * Registers (or replaces) a name. {@code problems}: the selector's own, from the library's validator (already
     * worked out, so this class needs no game).
     */
    synchronized Registered register(String name, String owner, Object selector, List<Problem> problems, boolean serverFile) {
        if (name == null || !NAME.matcher(name).matches()) return Registered.refused("invalid: a selector's name is <namespace>:<name>, lower case");
        if (owner == null || owner.isBlank()) return Registered.refused("invalid: a named selector needs its owner");
        String ns = name.substring(0, name.indexOf(':'));
        if (serverFile != ns.equals(SERVER)) {
            return Registered.refused(serverFile ? "invalid: a server file may name selectors only server:<name>" : "reserved: the namespace server is for the server's own files");
        }
        if (ns.equals("core") || Library.GAMES.contains(ns)) return Registered.refused("reserved: the namespace " + ns + " is the library's own");
        String holder = namespaces.get(ns);
        if (holder != null && !holder.equals(owner)) return Registered.refused("namespace_taken: " + ns + " belongs to " + holder);
        Named old = byName.get(name);
        if (old != null && !old.owner().equals(owner)) return Registered.refused("namespace_taken: " + name + " is " + old.owner() + "'s");
        for (Problem p : problems) {
            if (p.code() != Problem.Code.UNKNOWN_SELECTOR) return Registered.refused(p.code().wire() + ": " + p.pointer() + ": " + p.message());
        }
        if (old == null && count(owner) >= MAX_PER_MOD) return Registered.refused("too_many: " + owner + " already has " + MAX_PER_MOD + " named selectors");
        if (reaches(selector, name, new HashSet<>())) return Registered.refused("cycle: " + name + " would refer to itself through other names");
        namespaces.put(ns, owner);
        byName.put(name, new Named(name, owner, selector));
        return Registered.accepted();
    }

    /** Replaces every server-file selector (start and reload). Returns the problems, by name. */
    synchronized void removeServerFiles() {
        byName.values().removeIf(n -> n.name().startsWith(SERVER + ":"));
    }

    /** Removes an owner's names and its scoped owners'. */
    synchronized int removeAll(String owner) {
        List<String> gone = new ArrayList<>();
        for (Named n : byName.values()) {
            if (n.owner().equals(owner) || n.owner().startsWith(owner + "/")) gone.add(n.name());
        }
        gone.forEach(byName::remove);
        return gone.size();
    }

    private int count(String owner) {
        String mod = modOf(owner);
        int n = 0;
        for (Named x : byName.values()) {
            if (modOf(x.owner()).equals(mod)) n++;
        }
        return n;
    }

    static String modOf(String owner) {
        int slash = owner.indexOf('/');
        return (slash < 0 ? owner : owner.substring(0, slash)).toLowerCase(Locale.ROOT);
    }

    /** Whether a selector refers, directly or through other names, to {@code target}. */
    @SuppressWarnings("unchecked")
    private boolean reaches(Object sel, String target, Set<String> seen) {
        if (sel instanceof String s) {
            if (s.equals(target)) return true;
            if (!seen.add(s)) return false;
            Named n = byName.get(s);
            return n != null && reaches(n.selector(), target, seen);
        }
        if (sel instanceof List<?> l) {
            for (Object o : l) if (reaches(o, target, seen)) return true;
            return false;
        }
        if (sel instanceof Map<?, ?> m) return m.get("not") != null && reaches(((Map<String, Object>) m).get("not"), target, seen);
        return false;
    }

    /** Every name, for listings. */
    Map<String, String> owners() {
        Map<String, String> out = new LinkedHashMap<>();
        byName.values().stream().sorted((a, b) -> a.name().compareTo(b.name())).forEach(n -> out.put(n.name(), n.owner()));
        return out;
    }
}
