package hledjolf.loot.api;

import hledjolf.conditions.api.BlockPos;
import java.util.List;

/**
 * Loot rules: gate, scale, add and swap rules that change what drops, applied by one engine in a fixed order. One per
 * game process, installed by the hosting mod. Registering is safe from any thread; {@link #odds} and {@link #roll}
 * are answered on the actor's world thread (the game's thread where it has one).
 */
public interface Loot {
    /** The rules, or null without CommandDeck (or before it has started). */
    static Loot lookup() {
        return Installed.current();
    }

    /** {@code "1.0"}. */
    String apiVersion();

    /**
     * Registers a rule (one JSON document in the rule format). The same owner and name again replaces it. Refused
     * ({@code invalid}, {@code too_many}) with the reason; an unknown axis is {@code invalid}.
     *
     * @param owner a mod id, or a scoped owner below it ({@code questgenerator/q17/step3})
     * @param name lower case: letters, digits and {@code _ . / -}
     */
    Registered registerRule(String owner, String name, String ruleJson);

    /**
     * Registers a drop list in the core's neutral shape ({@code single}, {@code multiple}, {@code choice}, {@code list},
     * {@code empty}) under a namespace of the owner's own ({@code strangedrops:hoard_minor}). The same owner and id
     * again replaces it. The game's own lists come from the game adapter, and their namespaces can't be used.
     */
    Registered registerList(String owner, String listId, String dropListJson);

    /** Removes an owner's rules and lists, and its scoped owners' ({@code owner/...}). Returns how many. */
    int removeAll(String owner);

    /** What a source can drop for an actor (or none), with every rule applied, now. Changes nothing and rolls nothing. */
    Odds odds(Source source, String actor);

    /**
     * Rolls a drop list and applies every rule on that list (sources {@code lists}). Drops nothing: the caller hands
     * out the stacks. {@code world} and {@code pos}: where it happens (for {@code {here}} and the power check's zone),
     * or null.
     */
    List<ItemCount> roll(String owner, String listId, String actor, String world, BlockPos pos);
}
