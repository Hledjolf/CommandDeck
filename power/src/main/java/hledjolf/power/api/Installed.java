package hledjolf.power.api;

/** Where the hosting mod installs the power ratings, once per game process. Consumers use {@link Power#lookup()}. */
public final class Installed {
    private static volatile Power current;

    private Installed() {}

    static Power current() {
        return current;
    }

    /** Installs the ratings. Only the first call counts, so no other mod can replace them. */
    public static synchronized boolean install(Power power) {
        if (current != null || power == null) return false;
        current = power;
        return true;
    }
}
