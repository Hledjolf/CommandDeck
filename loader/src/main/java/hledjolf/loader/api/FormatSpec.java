package hledjolf.loader.api;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * An engine's format: which files are its, where their entries are, and what to ask the engine. Built with {@link #of}.
 *
 * <pre>{@code
 * Loader.lookup().registerFormat(FormatSpec.of("Hledjolf:GenerousOperator", "generousoperator.catalog", "1.0", "1.1")
 *     .entries(Entries.map("/kits")).kind("kit")
 *     .reference("/includes/*", "kit")
 *     .validate(c -> Kits.check(c.json()))
 *     .onLoaded((format, kits) -> catalog.replace(kits))
 *     .build());
 * }</pre>
 */
public final class FormatSpec {
    /** Where an entry names other content: a pointer into the entry, {@code *} for any key or place in a list, and the kind. */
    public record Reference(String at, String kind) {}

    /**
     * One place a file keeps entries, and what kind they are: {@code kind}, or what the field at {@code kindAt} says, one of
     * {@code kinds}.
     */
    public record Place(Entries where, String kind, String kindAt, List<String> kinds) {
        public Place {
            kinds = List.copyOf(kinds);
        }
    }

    private final String owner;
    private final String format;
    private final List<String> versions;
    private final List<String> alsoNamed;
    private final List<String> folders;
    private final List<Place> places;
    private final List<String> kinds;
    private final List<Reference> references;
    private final Function<Candidate, List<Problem>> validate;
    private final Function<Candidate, Grant> power;
    private final Predicate<String> optedIn;
    private final OnLoaded onLoaded;
    private final boolean beforeAssets;

    private FormatSpec(Builder b) {
        owner = b.owner;
        format = b.format;
        versions = List.copyOf(b.versions);
        alsoNamed = List.copyOf(b.alsoNamed);
        folders = List.copyOf(b.folders);
        List<Place> all = new ArrayList<>();
        if (b.entries != null || b.kind != null || b.kindAt != null) all.add(new Place(b.entries, b.kind, b.kindAt, b.kinds));
        all.addAll(b.places);
        places = List.copyOf(all);
        List<String> every = new ArrayList<>();
        for (Place p : places) for (String k : p.kinds()) if (!every.contains(k)) every.add(k);
        kinds = List.copyOf(every);
        references = List.copyOf(b.references);
        validate = b.validate;
        power = b.power;
        optedIn = b.optedIn;
        onLoaded = b.onLoaded;
        beforeAssets = b.beforeAssets;
    }

    /**
     * @param owner the engine's mod id
     * @param format the contract id: {@code generousoperator.catalog}. Its files are under {@code sidecars/<format>/} in a mod,
     *     and say it in their {@code format} field
     * @param versions the {@code format_version}s the engine reads: {@code 1.0}, or {@code 1.*} for any minor version of 1
     */
    public static Builder of(String owner, String format, String... versions) {
        return new Builder(owner, format, List.of(versions));
    }

    public String owner() {
        return owner;
    }

    public String format() {
        return format;
    }

    public List<String> versions() {
        return versions;
    }

    public List<String> alsoNamed() {
        return alsoNamed;
    }

    public List<String> folders() {
        return folders;
    }

    /** Where a file keeps its entries: one place, or several, any of which a file may leave out. */
    public List<Place> places() {
        return places;
    }

    /** Every kind an entry can be, in any place. */
    public List<String> kinds() {
        return kinds;
    }

    public List<Reference> references() {
        return references;
    }

    public Function<Candidate, List<Problem>> validate() {
        return validate;
    }

    public Function<Candidate, Grant> power() {
        return power;
    }

    public Predicate<String> optedIn() {
        return optedIn;
    }

    public OnLoaded onLoaded() {
        return onLoaded;
    }

    public boolean beforeAssets() {
        return beforeAssets;
    }

    /** Collects a format's parts. {@code entries}, a kind and {@code onLoaded} are required. */
    public static final class Builder {
        private final String owner;
        private final String format;
        private final List<String> versions;
        private final List<String> alsoNamed = new ArrayList<>();
        private final List<String> folders = new ArrayList<>();
        private final List<Place> places = new ArrayList<>();
        private Entries entries;
        private String kind;
        private String kindAt;
        private final List<String> kinds = new ArrayList<>();
        private final List<Reference> references = new ArrayList<>();
        private Function<Candidate, List<Problem>> validate;
        private Function<Candidate, Grant> power;
        private Predicate<String> optedIn;
        private OnLoaded onLoaded;
        private boolean beforeAssets;

        private Builder(String owner, String format, List<String> versions) {
            this.owner = owner;
            this.format = format;
            this.versions = versions;
        }

        /** Another name its files may have in their {@code format} field, from before the loader. */
        public Builder alsoNamed(String name) {
            alsoNamed.add(name);
            return this;
        }

        /** An older folder, or one file, to read as well: {@code commanddeck/commands.json}. */
        public Builder folder(String path) {
            folders.add(path);
            return this;
        }

        /** The one place a file keeps its entries; {@link #kind} or {@link #kindAt} says what they are. */
        public Builder entries(Entries where) {
            entries = where;
            return this;
        }

        /**
         * One of several places a file keeps entries, each with its own kind. A file may leave any of them out, but not all. An id
         * is the mod's once, whichever place it's in.
         */
        public Builder entries(Entries where, String kindThere) {
            places.add(new Place(where, kindThere, null, List.of(kindThere)));
            return this;
        }

        /** One of several places, where each entry says its kind, one of {@code allowed}, in the field at {@code pointer}. */
        public Builder entriesKindAt(Entries where, String pointer, String... allowed) {
            places.add(new Place(where, null, pointer, List.of(allowed)));
            return this;
        }

        /** Every entry is of this kind. */
        public Builder kind(String k) {
            kind = k;
            if (!kinds.contains(k)) kinds.add(k);
            return this;
        }

        /** Each entry says its kind, one of {@code allowed}, in the field at this pointer. */
        public Builder kindAt(String pointer, String... allowed) {
            kindAt = pointer;
            for (String k : allowed) if (!kinds.contains(k)) kinds.add(k);
            return this;
        }

        /**
         * Where an entry names other content. {@code at} is a pointer into the entry ({@code /includes/*}); one that starts
         * with where the entries are ({@code /kits/*}{@code /includes/*}) means the same. With several places, that form is for
         * the entries of that place alone, and the other for all of them.
         */
        public Builder reference(String at, String kindNamed) {
            references.add(new Reference(at, kindNamed));
            return this;
        }

        /**
         * The engine's own check of an entry. Any problem refuses it. On a reload it's called away from the game's threads,
         * so it may read the game's assets but not a world.
         */
        public Builder validate(Function<Candidate, List<Problem>> check) {
            validate = check;
            return this;
        }

        /**
         * What an entry grants, or null for nothing to check. {@code optedIn} says whether the operator lets an id, or everything
         * of a mod, be over its budget: it's asked with the full id, then with the mod's.
         */
        public Builder power(Function<Candidate, Grant> grants, Predicate<String> optedInTo) {
            power = grants;
            optedIn = optedInTo;
            return this;
        }

        public Builder onLoaded(OnLoaded callback) {
            onLoaded = callback;
            return this;
        }

        /**
         * At start, hand the entries over before the game loads its assets, for an engine that makes assets from them (Hytale:
         * a generated asset pack). {@code validate} and {@code power} then can't ask about the game's items yet.
         */
        public Builder beforeAssets() {
            beforeAssets = true;
            return this;
        }

        public FormatSpec build() {
            return new FormatSpec(this);
        }
    }
}
