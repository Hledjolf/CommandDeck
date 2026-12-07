package hledjolf.loader.api;

import java.nio.file.Path;

/**
 * What an editor means to do with an entry.
 *
 * @param id the id as the editor has it: full, or short for a new one that belongs to no mod
 * @param source the folder the mod is open from (its {@code sidecars} folder is in it), or null. The loader never writes into an
 *     installed mod
 * @param disable take the entry away instead of writing one
 * @param place for a new entry of a format that keeps entries in several places: the pointer of its place ({@code /reactions}).
 *     Null when the format has one, or the entry is there already
 */
public record WriteIntent(String id, Path source, boolean disable, String place) {
    public WriteIntent(String id, Path source, boolean disable) {
        this(id, source, disable, null);
    }

    /** The same, with a new entry going in this place. */
    public WriteIntent in(String pointer) {
        return new WriteIntent(id, source, disable, pointer);
    }

    /** Write it for this server: into {@code default} for a new id, into the overrides for an installed mod's. */
    public static WriteIntent forServer(String id) {
        return new WriteIntent(id, null, false);
    }

    /** Write it into the source of the mod it belongs to. */
    public static WriteIntent intoSource(String id, Path modFolder) {
        return new WriteIntent(id, modFolder, false);
    }

    /** Take an entry away on this server: an installed mod's by an override, the server's own from its file. */
    public static WriteIntent disabled(String id) {
        return new WriteIntent(id, null, true);
    }
}
