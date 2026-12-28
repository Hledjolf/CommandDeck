package hledjolf.conditions.api;

import hledjolf.work.api.JobHandle;
import hledjolf.work.api.Priority;
import java.util.List;

/**
 * The shared condition library: one per game process. Register types and registry entries in your own setup or
 * later, validate documents when they load, and evaluate them on the game's thread.
 */
public interface Conditions {
    /** The library, or null when it isn't installed or hasn't started yet. */
    static Conditions lookup() {
        return Installed.current();
    }

    /** {@code "1.2"} from CommandDeck 1.4, {@code "1.3"} from CommandDeck 1.4.6. */
    String apiVersion();

    Registered registerType(TypeRegistration registration);

    Registered registerEntries(String registry, List<RegistryEntry> entries, String owner);

    /** Problems with a condition document; empty means valid, and every type in it is registered and answered here. */
    List<Problem> validate(String conditionJson);

    /** Evaluates a condition document. Never refuses: what it can't answer is UNKNOWN. */
    Evaluation evaluate(String conditionJson, Context context);

    /** Every registered type, sorted by name. */
    List<TypeInfo> types();

    Registered registerOwnerSource(String owner, OwnerSource source);

    // ---- since 1.2 (CommandDeck 1.4; blocks.md) ----------------------------------------------------------------

    /**
     * Registry membership at the moment it's needed: TRUE or FALSE, or null when no entry has the id (and
     * {@code wanted} isn't the id itself).
     */
    Boolean matches(String registry, String id, String wanted);

    /** A place source for one namespace: the first mod to register it keeps it. */
    Registered registerPlaceSource(String namespace, String owner, PlaceSource source);

    /**
     * Since API 1.3 (CommandDeck 1.4.6): who is on whose side, for {@code allied}, {@code hostile} and
     * {@code noncombatant}. Sources are asked in the order they registered; one per mod, and a second from the same
     * owner replaces the first.
     */
    Registered registerRelationSource(String owner, RelationSource source);

    /** A named selector ({@code <namespace>:<name>}), usable anywhere a selector goes. Same name and owner replaces. */
    Registered registerSelector(String name, String owner, String selectorJson);

    /** Whether one block matches a selector (JSON, or a name). On the game's thread, with the evaluator's budget. */
    Evaluation matchesBlock(String selector, String world, BlockPos pos, Context context);

    /**
     * Finds up to {@code limit} blocks a selector matches in a region of at most 64 sections, as a work-slicer job
     * under {@code owner}. Its result is a {@link Found}. {@code priority}: {@code NORMAL} or {@code BACKGROUND}.
     * Null when the work slicer isn't there (the reason is logged).
     */
    JobHandle find(String owner, String selector, Region region, int limit, Priority priority);

    /** A near watch: {@code core.near_enter} and {@code core.near_leave} on the event bus. Same owner and name replaces. */
    Registered watchNear(String owner, String name, String nearSpecJson);

    /** A block watch: {@code core.block_changed} on the event bus. Same owner and name replaces. */
    Registered watchBlocks(String owner, String name, Region regionOrPositions);

    /** Removes this owner's watches and named selectors, and its scoped owners' ({@code owner/...}). Returns how many. */
    int removeAll(String owner);
}
