package hledjolf.loader.api;

/**
 * A reference of a loaded entry to content that isn't there now: its mod isn't installed, or the server disabled it, or it
 * was refused. The engine decides whether the entry still works without it.
 *
 * @param pointer where in the entry
 * @param id the full id it names
 * @param kind the kind it names
 */
public record Dormant(String pointer, String id, String kind) {}
