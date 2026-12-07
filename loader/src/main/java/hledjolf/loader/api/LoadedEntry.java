package hledjolf.loader.api;

import java.util.List;

/**
 * An entry that passed.
 *
 * @param id the full id, {@code <mod id>/<id>}
 * @param kind its kind
 * @param mod the mod it belongs to ({@code default} for the server's own)
 * @param file the file it came from (the override's, when it's overridden)
 * @param json the entry, with every reference in its full form. An id inside the entry stays as its file has it
 * @param overridden whether the server replaced what the mod ships
 * @param dormant its references to content that isn't there now
 */
public record LoadedEntry(String id, String kind, String mod, String file, String json, boolean overridden, List<Dormant> dormant) {
    public LoadedEntry {
        dormant = List.copyOf(dormant);
    }

    /** The id without its mod. */
    public String localId() {
        return id.substring(id.lastIndexOf('/') + 1);
    }
}
