package hledjolf.loader.api;

/** Where the hosting mod installs the loader, once per game process. Consumers use {@link Loader#lookup()}. */
public final class Installed {
    private static volatile Loader current;

    private Installed() {}

    static Loader current() {
        return current;
    }

    /** Installs the loader. Only the first call counts, so no other mod can replace it. */
    public static synchronized boolean install(Loader loader) {
        if (current != null || loader == null) return false;
        current = loader;
        return true;
    }
}
