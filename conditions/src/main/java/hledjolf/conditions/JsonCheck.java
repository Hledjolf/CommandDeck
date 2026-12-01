package hledjolf.conditions;

import java.util.Map;

/**
 * The library's JSON Schema subset ({@link Schema}), for the other libraries CommandDeck hosts beside it (the event
 * bus checks payloads with it). Only local references ({@code #/$defs/...}).
 */
public final class JsonCheck {
    private JsonCheck() {}

    /** Where a value fails, and why. A missing required field is reported at the object that lacks it. */
    public record Failure(String pointer, String message) {}

    /** The first place {@code value} fails {@code schema}, or null when it passes. */
    public static Failure check(Map<String, Object> schema, Object value) {
        Schema.Fail f = Schema.check(schema, value, "", schema, null);
        if (f == null) return null;
        String at = f.pointer();
        String message = f.message();
        if (message.equals("is required")) {
            int cut = at.lastIndexOf('/');
            message = "needs " + at.substring(cut + 1);
            at = at.substring(0, cut);
        }
        return new Failure(at, message);
    }

    /** Why a schema can't be used: it isn't an object, uses keywords outside the subset, or a pattern won't compile. */
    @SuppressWarnings("unchecked")
    public static String unusable(Object schema) {
        if (!(schema instanceof Map<?, ?> m)) return "the schema isn't a JSON object";
        return Schema.keywordsOf((Map<String, Object>) m);
    }
}
