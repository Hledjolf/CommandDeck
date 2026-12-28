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

    /**
     * {@code "1.2"} from CommandDeck 1.4.6, with {@link #rollWithheld}; {@code "1.1"} from 1.4.2, with {@link #revision};
     * {@code "1.0"} before.
     */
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
     * <p>
     * <b>A list a mod registered is held to the power curve whole</b> (since 1.1): nothing in it is the game's, so every stack
     * counts as an extra. One over the zone's Hard band, or one the scale can't rate, isn't in the answer unless the operator
     * approved it or opted in, and the server log says so once. Without a place, or where the zone can't be told, only cosmetic
     * and approved items are left. Of a game list, only what rules added is checked.
     */
    List<ItemCount> roll(String owner, String listId, String actor, String world, BlockPos pos);

    /**
     * Rolls exactly as {@link #roll} does, and says what the power check held back as well as what it delivers (since 1.2).
     * So a caller can tell a roll the server emptied from a list that rolled nothing: a search that found nothing by chance is
     * spent, and one the server held back needn't be. What to tell the player is the caller's choice; the operator already has
     * the log line naming the setting to change.
     */
    Roll rollWithheld(String owner, String listId, String actor, String world, BlockPos pos);

    /**
     * A number that goes up when anything moves {@link #odds} without moving their fingerprint: a loot cap, a mod's list registered,
     * registered again or removed, the entries of {@code item_tag}, {@code entity_tag} or {@code block_tag}, and {@code /deck reload}
     * (since 1.1). Keep odds by source, list, fingerprint and this. It starts over at each server start, so keep none across one.
     * Any thread.
     */
    long revision();
}
