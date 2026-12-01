package hledjolf.events.api;

/** Where the hosting mod installs the bus, once per game process. Consumers use {@link Events#lookup()}. */
public final class Installed {
    private static volatile Events current;

    private Installed() {}

    static Events current() {
        return current;
    }

    /** Installs the bus. Only the first call counts, so no other mod can replace it. */
    public static synchronized boolean install(Events bus) {
        if (current != null || bus == null) return false;
        current = bus;
        return true;
    }
}
