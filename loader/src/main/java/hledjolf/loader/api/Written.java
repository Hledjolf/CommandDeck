package hledjolf.loader.api;

/**
 * Where an edit went.
 *
 * @param ok whether it was written
 * @param where which of the three places
 * @param id the entry's full id
 * @param file the file, as a path to show a person
 * @param reason why not, starting with its code ({@code invalid}, {@code unknown_format}, {@code unknown_id}, {@code io})
 */
public record Written(boolean ok, Where where, String id, String file, String reason) {
    public enum Where { SOURCE, DEFAULT, OVERRIDE }

    public static Written refused(String reason) {
        return new Written(false, null, null, null, reason);
    }
}
