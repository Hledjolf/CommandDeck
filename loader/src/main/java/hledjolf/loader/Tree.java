package hledjolf.loader;

import java.io.IOException;
import java.util.List;

/** Files under one root: a mod's, the server's ecosystem folder's, a source folder's. Paths are relative, with {@code /}. */
public interface Tree {
    /** Every file at or under a path, or none when there's nothing there. */
    List<String> list(String path) throws IOException;

    /** A file's text (UTF-8). */
    String read(String path) throws IOException;

    /** Writes a file whole, so a reader sees the old one or the new one. Installed mods' trees refuse. */
    default void write(String path, String text) throws IOException {
        throw new IOException("read only");
    }

    /** The file as a path to show a person. */
    default String show(String path) {
        return path;
    }
}
