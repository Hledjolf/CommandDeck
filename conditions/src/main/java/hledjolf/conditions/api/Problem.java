package hledjolf.conditions.api;

/** Why a condition document can't be used here: where (a JSON Pointer), what kind, and a message for people. */
public record Problem(String pointer, Code code, String message) {
    public enum Code {
        /** The document fails its schema or the number rules. */
        INVALID,
        /** No type of that name is registered. */
        UNKNOWN_TYPE,
        /** The type exists but this game can't answer it, or this consumer refuses it. */
        UNSUPPORTED_HERE,
        /** A game id names another game. */
        WRONG_GAME,
        /** Since 1.2: a block selector names neither {@code id} nor {@code tag}, so it would match every block. */
        SELECTOR_TOO_WIDE,
        /** Since 1.2: no named selector has that name. */
        UNKNOWN_SELECTOR,
        /** Since 1.2: a radius over the limit ({@code near} with a selector: 32). */
        RADIUS_TOO_LARGE,
        /** Since 1.2: a near watch's radius under 2. */
        RADIUS_TOO_SMALL,
        /** Since 1.2: past a cap on watches or named selectors. */
        TOO_MANY,
        /** Since 1.2: a region or position list past its cap. */
        TOO_LARGE,
        /** Since 1.2: named selectors that refer to each other in a circle. */
        CYCLE;

        /** The name documents and logs use: {@code invalid}, {@code unknown_type}, ... */
        public String wire() {
            return name().toLowerCase(java.util.Locale.ROOT);
        }
    }
}
