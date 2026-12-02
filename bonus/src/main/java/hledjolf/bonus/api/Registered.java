package hledjolf.bonus.api;

/**
 * The result of a registration: accepted, or refused with a reason that starts with its code ({@code invalid},
 * {@code too_many}, {@code reserved}, {@code namespace_taken}).
 */
public record Registered(boolean ok, String reason) {
    public static Registered accepted() {
        return new Registered(true, null);
    }

    public static Registered refused(String reason) {
        return new Registered(false, reason);
    }
}
