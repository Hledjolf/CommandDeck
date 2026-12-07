package hledjolf.loader.api;

import java.util.List;

/** Where a file's entries are, and how each is named. Pointers are JSON Pointers into the file. */
public sealed interface Entries permits Entries.InMap, Entries.InList, Entries.Whole {
    /** The object at {@code pointer} maps each id to its entry. */
    record InMap(String pointer) implements Entries {}

    /**
     * The array at {@code pointer} holds entries.
     *
     * @param id the field each entry's id is in. With several, an entry's id is made of the first of them it has, as
     *     {@code <field>:<value>} with each {@code /} in the value written as {@code :}
     */
    record InList(String pointer, List<String> id) implements Entries {
        public InList {
            id = List.copyOf(id);
        }
    }

    /** The whole document is one entry, with its id at {@code idPointer}. */
    record Whole(String idPointer) implements Entries {}

    static Entries map(String pointer) {
        return new InMap(pointer);
    }

    /**
     * A list whose entries have their id in the field {@code idField}. For entries an author keys by what they're about, name
     * every field that can be that: with {@code "rule", "verb"}, the entry <code>{"verb": "search"}</code> is {@code verb:search}, and
     * <code>{"rule": "Some:Mod/browse"}</code> is {@code rule:Some:Mod:browse}.
     */
    static Entries list(String pointer, String idField, String... orFields) {
        List<String> all = new java.util.ArrayList<>(List.of(idField));
        all.addAll(List.of(orFields));
        return new InList(pointer, all);
    }

    static Entries whole(String idPointer) {
        return new Whole(idPointer);
    }
}
