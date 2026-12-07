package hledjolf.loader.api;

import java.util.List;

/**
 * Takes a format's entries, on the server's thread: every one that passed, in a fixed order (mods by id, files by path, entries
 * as written). Called once per load, also with none. It replaces whatever the engine had.
 */
@FunctionalInterface
public interface OnLoaded {
    void accept(String format, List<LoadedEntry> entries);
}
