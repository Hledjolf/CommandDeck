package hledjolf.loader.api;

/**
 * An entry the loader asks the engine about: after overrides, with every reference in its full form.
 *
 * @param id the full id, {@code <mod id>/<id>}
 * @param kind its kind
 * @param mod the mod it belongs to ({@code default} for the server's own)
 * @param file the file it's in
 * @param json the entry
 */
public record Candidate(String id, String kind, String mod, String file, String json) {}
