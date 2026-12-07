package hledjolf.loader.api;

import java.util.List;

/**
 * The shared content loader. An engine registers the format of its content and never reads a file itself: the loader finds
 * the files in every installed mod and in the server's {@code default} folder, makes their ids full, applies the server's
 * overrides, checks references between mods, asks the engine to check each entry, holds what they grant to the power curve,
 * and hands the engine what passed. One per game process, installed by the hosting mod. Every method is safe from any thread.
 */
public interface Loader {
    /** The loader, or null without CommandDeck 1.4.2 (or before it has started). */
    static Loader lookup() {
        return Installed.current();
    }

    /** {@code "1.0"}. */
    String apiVersion();

    /**
     * Registers a format, in the engine's setup. The same owner again replaces it (the engine was reloaded); another
     * mod's is refused ({@code format_taken}). Registered later, its content is loaded a moment after.
     */
    Registered registerFormat(FormatSpec spec);

    /**
     * Says which ids a mod defines in code (items it registers, conditions, NPC roles), so references to them resolve.
     * Each is full, {@code <mod id>/<id>}. The same owner and kind again replaces the last list.
     */
    Registered declareIds(String owner, String kind, List<String> fullIds);

    /** What a typed id means among the loaded entries and declared ids of a kind. */
    Resolution resolve(String text, String kind);

    /**
     * Writes an edited entry where it belongs: the mod's own source when it's open from there, the server's {@code default}
     * folder for a new id with no mod, or the server's overrides for an id of an installed mod. Live after {@link #reload}.
     */
    Written write(String format, String entryJson, WriteIntent intent);

    /** What loaded and what didn't, and why, as of the last load. */
    Report report();

    /** Reads everything again, away from the game's thread, then hands every engine its entries. Returns at once. */
    void reload();
}
