package hledjolf.bonus.api;

import hledjolf.conditions.api.BlockPos;
import java.util.List;
import java.util.Map;

/**
 * A question about a bonus, as a provider sees it.
 *
 * @param kind the kind asked about
 * @param actor the character it's about, or null
 * @param scope the facts the reading mod passed, each a list of values
 * @param world where, or null
 * @param pos where, or null
 */
public record BonusQuestion(String kind, String actor, Map<String, List<String>> scope, String world, BlockPos pos) {
    public BonusQuestion {
        scope = scope == null ? Map.of() : Map.copyOf(scope);
    }

    /** A fact's values, or an empty list when the question doesn't carry it. */
    public List<String> fact(String key) {
        List<String> v = scope.get(key);
        return v == null ? List.of() : v;
    }
}
