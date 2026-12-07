package hledjolf.loader.api;

import java.util.List;

/** What the last load made of every file. Lists are in the load's fixed order. */
public record Report(List<Entry> entries, List<FileProblem> files, List<OverrideProblem> overrides, List<Overruled> overruled,
                     List<Warning> warnings, List<Waiting> waiting) {
    public static final Report EMPTY = new Report(List.of(), List.of(), List.of(), List.of(), List.of(), List.of());

    public Report {
        entries = List.copyOf(entries);
        files = List.copyOf(files);
        overrides = List.copyOf(overrides);
        overruled = List.copyOf(overruled);
        warnings = List.copyOf(warnings);
        waiting = List.copyOf(waiting);
    }

    /** What became of an entry. */
    public enum Status {
        LOADED("loaded"),
        /** Loaded, as the server's override has it. */
        OVERRIDDEN("overridden"),
        /** Taken away by the server. */
        DISABLED("disabled"),
        /** Loaded, with references to content that isn't there now. */
        DORMANT_REFERENCES("dormant references"),
        REFUSED("refused"),
        /** More than its budget, and the operator hasn't opted in. Not handed over. */
        OVER_THE_CURVE("over the curve");

        private final String text;

        Status(String text) {
            this.text = text;
        }

        /** Whether the engine was handed it. */
        public boolean handed() {
            return this == LOADED || this == OVERRIDDEN || this == DORMANT_REFERENCES;
        }

        @Override
        public String toString() {
            return text;
        }
    }

    /**
     * @param file the file it's in, inside its mod ({@code default}: inside the server's default folder; overridden: in the
     *     overrides)
     * @param overridden whether the server replaced what the mod ships
     * @param code why it was refused ({@code bad_id}, {@code duplicate}, {@code unknown_reference}, {@code invalid}, ...), or null
     * @param pointer where in the entry, or null
     * @param message in words, or null
     * @param dormant its references to content that isn't there
     */
    public record Entry(String format, String id, String kind, String mod, String file, Status status, boolean overridden, String code,
                        String pointer, String message, List<Dormant> dormant) {
        public Entry {
            dormant = List.copyOf(dormant);
        }
    }

    /** A file nothing was read from. */
    public record FileProblem(String format, String mod, String file, String code, String message) {}

    /** An override that had no effect. {@code index}: its place in the file, or -1 for the whole file. */
    public record OverrideProblem(String file, int index, String id, String code, String message) {}

    /** An override that lost to a later one of the same id. */
    public record Overruled(String file, int index, String id, String by) {}

    /** An override that works but may be out of date. */
    public record Warning(String code, String id, String basedOn, String installed, String message) {}

    /** Files for a format no installed engine registered: never read. */
    public record Waiting(String format, String mod, int files) {}
}
