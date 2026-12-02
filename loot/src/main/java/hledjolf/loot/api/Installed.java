package hledjolf.loot.api;

/** Where the hosting mod installs the loot rules, once per game process. Consumers use {@link Loot#lookup()}. */
public final class Installed {
    private static volatile Loot current;

    private Installed() {}

    static Loot current() {
        return current;
    }

    /** Installs the rules. Only the first call counts, so no other mod can replace them. */
    public static synchronized boolean install(Loot loot) {
        if (current != null || loot == null) return false;
        current = loot;
        return true;
    }
}
