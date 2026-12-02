package hledjolf.bonus.api;

/** Where the hosting mod installs the bonuses, once per game process. Consumers use {@link Bonuses#lookup()}. */
public final class Installed {
    private static volatile Bonuses current;

    private Installed() {}

    static Bonuses current() {
        return current;
    }

    /** Installs the bonuses. Only the first call counts, so no other mod can replace them. */
    public static synchronized boolean install(Bonuses bonuses) {
        if (current != null || bonuses == null) return false;
        current = bonuses;
        return true;
    }
}
