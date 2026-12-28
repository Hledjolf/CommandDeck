package hledjolf.loot.api;

import java.util.List;

/**
 * A roll and what the power check held back from it (since 1.2). Three cases a caller can tell apart: stacks (a find);
 * no stacks and nothing withheld (the list rolled nothing, by chance or by a gate); no stacks and something withheld (the
 * server's setting held it back).
 *
 * @param stacks what {@link Loot#roll} would have returned
 * @param withheld one entry per stack the power check held back, empty when it held nothing back. A gate that keeps an
 *     item off, or a chance that rolls nothing, is the list working as its author wrote it, so it isn't here
 */
public record Roll(List<ItemCount> stacks, List<Withheld> withheld) {
    public Roll {
        stacks = List.copyOf(stacks);
        withheld = List.copyOf(withheld);
    }
}
