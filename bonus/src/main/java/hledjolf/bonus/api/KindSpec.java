package hledjolf.bonus.api;

import java.util.Map;

/**
 * A bonus kind, as the mod that reads it defines it.
 *
 * @param description for people: what a +0.10 means ("10% more likely to find something")
 * @param cap the most the curved bonus can reach (default 1.0); the operator can change it per kind
 * @param floor the lowest a sum can go (default -1.0)
 * @param curve {@link #DIMINISHING} (the default) or {@link #LINEAR} (the sum is clamped to the cap)
 * @param scopeKeys the facts the reading mod passes with each question, each with a description
 */
public record KindSpec(String description, double cap, double floor, String curve, Map<String, String> scopeKeys) {
    public static final String DIMINISHING = "diminishing";
    public static final String LINEAR = "linear";

    public KindSpec {
        description = description == null ? "" : description;
        curve = curve == null ? DIMINISHING : curve;
        scopeKeys = scopeKeys == null ? Map.of() : Map.copyOf(scopeKeys);
    }

    /** A diminishing kind with cap 1.0 and floor -1.0. */
    public static KindSpec of(String description, Map<String, String> scopeKeys) {
        return new KindSpec(description, 1.0, -1.0, DIMINISHING, scopeKeys);
    }
}
