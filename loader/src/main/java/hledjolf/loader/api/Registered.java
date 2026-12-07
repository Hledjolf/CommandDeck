package hledjolf.loader.api;

/**
 * The result of a registration: accepted, or refused with a reason that starts with its code ({@code invalid},
 * {@code format_taken}, {@code wrong_owner}).
 */
public record Registered(boolean ok, String reason) {
    public static Registered accepted() {
        return new Registered(true, null);
    }

    public static Registered refused(String reason) {
        return new Registered(false, reason);
    }
}
