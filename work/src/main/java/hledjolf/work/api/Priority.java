package hledjolf.work.api;

/** Served in this order: {@code INTERACTIVE} first, then what it leaves split 3 to 1 between the other two. */
public enum Priority {
    /** Someone is waiting on it now: a player's command, an open window. */
    INTERACTIVE,
    /** Work a player asked for, but isn't waiting on. */
    NORMAL,
    /** Housekeeping: caches, whole-world inventories. */
    BACKGROUND
}
