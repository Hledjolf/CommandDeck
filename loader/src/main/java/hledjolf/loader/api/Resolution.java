package hledjolf.loader.api;

import java.util.List;

/**
 * What a typed id means.
 *
 * @param state found, several could be meant, or none
 * @param id the full id, when found
 * @param candidates the full ids it could be, sorted, when there are several
 */
public record Resolution(State state, String id, List<String> candidates) {
    public enum State { FOUND, AMBIGUOUS, NONE }

    public Resolution {
        candidates = List.copyOf(candidates);
    }

    public static Resolution found(String id) {
        return new Resolution(State.FOUND, id, List.of());
    }

    public static Resolution ambiguous(List<String> candidates) {
        return new Resolution(State.AMBIGUOUS, null, candidates);
    }

    public static final Resolution NONE = new Resolution(State.NONE, null, List.of());
}
