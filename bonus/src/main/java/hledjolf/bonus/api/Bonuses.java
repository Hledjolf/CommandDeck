package hledjolf.bonus.api;

import hledjolf.conditions.api.BlockPos;
import java.util.List;
import java.util.Map;

/**
 * Bonuses: kinds a reading mod defines ("this character is better at that"), contributions from rules (data) and
 * providers (code) that any mod or server file adds, and one way of adding them up: summed, same-group bonuses not
 * stacking, floored, one curve, capped, with a breakdown and a fingerprint. One per game process, installed by the
 * hosting mod. Registering is safe from any thread; {@link #bonus} is answered on the asker's world thread.
 */
public interface Bonuses {
    /** The bonuses, or null without CommandDeck (or before it has started). */
    static Bonuses lookup() {
        return Installed.current();
    }

    /** {@code "1.0"}. */
    String apiVersion();

    /**
     * Registers a kind, by the mod that reads it. Its namespace belongs to the first mod that registers a kind in it
     * ({@code core} is CommandDeck's). The same owner and id again replaces it.
     */
    Registered registerKind(String owner, String id, KindSpec spec);

    /**
     * Registers a rule: one JSON document ({@code kind}, {@code value}, optional {@code when}, {@code scope},
     * {@code group}). The same owner and name again replaces it. Refused ({@code invalid}, {@code too_many}) with the
     * reason.
     *
     * @param owner a mod id, or a scoped owner below it ({@code questgenerator/q17/step3})
     * @param name lower case: letters, digits and {@code _ . / -}
     */
    Registered registerRule(String owner, String name, String ruleJson);

    /**
     * Registers a provider: asked for its value at the moment of each question about {@code kind}.
     *
     * @param group bonuses that mustn't stack with it, or null
     */
    Registered registerProvider(String owner, String name, String kind, String group, Provider provider);

    /** Removes an owner's kinds, rules and providers, and its scoped owners'. Returns how many. */
    int removeAll(String owner);

    /**
     * The bonus of a kind for an actor now.
     *
     * @param actor the character it's about, or null
     * @param scope the facts the reading mod passes ({@code verb: [browse]}), each a list of values; empty for none
     * @param world where, or null
     * @param pos where, or null
     */
    Answer bonus(String kind, String actor, Map<String, List<String>> scope, String world, BlockPos pos);
}
