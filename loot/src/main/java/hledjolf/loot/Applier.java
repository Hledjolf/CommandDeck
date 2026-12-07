package hledjolf.loot;

import hledjolf.conditions.GameFacts;
import hledjolf.conditions.api.Answer;
import hledjolf.conditions.api.BlockPos;
import hledjolf.conditions.api.Context;
import hledjolf.loot.api.ItemCount;
import hledjolf.loot.api.Odds;
import hledjolf.loot.api.Source;
import hledjolf.power.api.Budget;
import hledjolf.power.api.Rating;
import hledjolf.power.api.Verdict;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.DoubleSupplier;
import java.util.function.Function;

/**
 * One drop through the rules, in the fixed order: the list swap, the roll, adds, item swaps, gates, scale (quantity,
 * then extra rolls, each repeating the roll, adds, swaps and gates), and the power check on what the rules added, and on
 * everything a mod's own list gave. Also the odds of a source, by the same matching. Used once, on one thread.
 */
final class Applier {
    /** The {@code item_tag} seed whose items are never scaled (conditions 1.3). */
    static final String UNIQUE_DROP = hledjolf.conditions.Library.UNIQUE_DROP;

    private enum Origin {
        /** What the game rolled, or would have. */
        ROLLED,
        /** From a list a mod registered, rolled for a mod: none of it is the game's. */
        MOD_LIST,
        ADDED, SWAPPED, EXTRA_ROLL
    }

    /** A stack on its way through: where it came from, and what the rules did to it. */
    private static final class Stack {
        final String item;
        long count;
        final Origin origin;
        /** The rule that added or swapped it in, or made its extra roll; the list's id for {@link Origin#MOD_LIST}. */
        final String rule;
        boolean unique;
        /** Copies a quantity scale added to a rolled stack, and the rule named for them. */
        long extraCopies;
        String extraRule;

        Stack(String item, long count, Origin origin, String rule, boolean unique) {
            this.item = item;
            this.count = count;
            this.origin = origin;
            this.rule = rule;
            this.unique = unique;
        }
    }

    private final LootService svc;
    private final LootService.Snapshot s;
    private final LootService.Drop drop;
    private final LootService.Settings settings;
    private final DoubleSupplier random;
    private final Source src;
    private final String world;
    private final BlockPos pos;
    private final Context ctx;
    private final Function<String, DropList.Node> lists;
    private final Map<Rule, Answer> whenCache = new HashMap<>();
    private final Map<Rule, Boolean> sourceCache = new HashMap<>();
    /** The lists this drop rolls: the source's own and, after a list swap, the swapped-in one. */
    private final Set<String> rolledLists = new HashSet<>();
    /** True when the adapter already made the list swap (a container's list, before the game fills it). */
    private final boolean swapDecided;
    /** The list swap the adapter made, or null for none. */
    private final Rule decidedSwap;
    /** The bonus engine the scale runs on, or null. */
    private final hledjolf.bonus.BonusService bonuses;
    /** Each bonus question asked for this drop, by kind and item. */
    private final Map<String, hledjolf.bonus.BonusService.Tally> tallies = new HashMap<>();
    /** The list this drop rolls, after the list swap: the {@code list} fact. */
    private String factList;
    private Map<String, List<String>> dropFacts;

    Applier(LootService svc, LootService.Snapshot s, LootService.Drop drop, LootService.Settings settings, DoubleSupplier random) {
        this(svc, s, drop, settings, random, false, null);
    }

    /**
     * {@code swapDecided}: the list swap was made before the game rolled ({@code decidedSwap}, or none), so
     * {@code drop.rolled()} is that list's roll and the list swap step is skipped.
     */
    Applier(LootService svc, LootService.Snapshot s, LootService.Drop drop, LootService.Settings settings, DoubleSupplier random,
            boolean swapDecided, Rule decidedSwap) {
        this.swapDecided = swapDecided;
        this.decidedSwap = decidedSwap;
        this.svc = svc;
        this.s = s;
        this.drop = drop;
        this.settings = settings;
        this.random = random;
        this.src = drop.source();
        this.world = drop.world() != null ? drop.world() : src.world();
        this.pos = drop.pos() != null ? drop.pos() : src.pos();
        this.ctx = svc.host == null ? new Context(drop.actor(), drop.target(), null, null, 0)
            : svc.host.context(drop.actor(), drop.target(), world, pos);
        this.lists = svc.lists(s);
        this.bonuses = svc.bonuses;
        if (src.list() != null) rolledLists.add(src.list());
    }

    // ---- bonuses (bonus.md, "How the loot rules use it") ----------------------------------------------------------

    /** The scope facts a drop's bonus questions carry; with {@code item}, the per-item ones too. Empty facts are left out. */
    private Map<String, List<String>> facts(String item) {
        if (dropFacts == null) {
            Map<String, List<String>> f = new LinkedHashMap<>();
            f.put("source_kind", List.of(src.kind().name().toLowerCase(java.util.Locale.ROOT)));
            if (src.id() != null) f.put("source", List.of(src.id()));
            if (factList != null) f.put("list", List.of(factList));
            if (src.route() != null) f.put("route", List.of(src.route()));
            Set<String> tags = new LinkedHashSet<>(src.tags());
            String reg = src.kind() == Source.Kind.MOB ? "entity_tag" : src.kind() == Source.Kind.LIST ? null : "block_tag";
            Set<String> cats = reg == null || src.id() == null ? null : svc.lib.registries().categories(reg, src.id());
            if (cats != null) tags.addAll(cats);
            if (!tags.isEmpty()) f.put("source_tags", List.copyOf(tags));
            dropFacts = f;
        }
        if (item == null) return dropFacts;
        Map<String, List<String>> f = new LinkedHashMap<>(dropFacts);
        f.put("item", List.of(item));
        Set<String> cats = svc.lib.registries().categories("item_tag", item);
        if (cats != null && !cats.isEmpty()) f.put("item_tags", List.copyOf(cats));
        return f;
    }

    /** The outside contributions to a drop kind for this drop (and item), asked once each. */
    private hledjolf.bonus.BonusService.Tally tally(String kind, String item) {
        if (bonuses == null) return hledjolf.bonus.BonusService.Tally.EMPTY;
        return tallies.computeIfAbsent(kind + "|" + item, k -> bonuses.tally(kind, drop.actor(), facts(item), world, pos, ctx));
    }

    /** Loot's own scale rules of one axis that apply to this drop now (for quantity, to {@code item}; null: unlimited ones only). */
    List<Rule> scaleRules(boolean quantity, String item) {
        List<Rule> out = new ArrayList<>();
        for (Rule r : quantity ? s.quantity() : s.extraRolls()) {
            if (quantity && (item == null ? r.hasItems : !items(r, item))) continue;
            if (applies(r)) out.add(r);
        }
        return out;
    }

    /** The first contribution that counted, as {@code owner/name}, or null. */
    private static String firstCounted(hledjolf.bonus.BonusService.Tally t) {
        for (hledjolf.bonus.BonusService.Part p : t.parts()) if (p.counted()) return p.key();
        return null;
    }

    // ---- matching -----------------------------------------------------------------------------------------------

    /** A rule's {@code when}: TRUE when it has none. */
    private Answer when(Rule r) {
        if (r.when == null) return Answer.TRUE;
        return whenCache.computeIfAbsent(r, k -> svc.lib.evaluateParsed(k.when, "/when", ctx).answer());
    }

    /** Whether a rule's sources take in this drop. A membership nobody can tell (UNKNOWN) isn't a match. */
    private boolean sources(Rule r) {
        return sourceCache.computeIfAbsent(r, this::sourcesNow);
    }

    private boolean sourcesNow(Rule r) {
        if (r.hasBlocks && src.kind() == Source.Kind.BLOCK) {
            boolean route = r.blockRoutes == null || (src.route() != null && r.blockRoutes.contains(src.route()));
            if (route && selects(r.blockSelector)) return true;
        }
        if (r.hasContainers && src.kind() == Source.Kind.CONTAINER && selects(r.containerSelector)) return true;
        if (r.hasMobs && src.kind() == Source.Kind.MOB) {
            if (r.mobIds.contains(src.id())) return true;
            for (String tag : r.mobTags) {
                if (src.tags().contains(tag) || Boolean.TRUE.equals(svc.lib.registries().matches("entity_tag", src.id(), tag))) return true;
            }
        }
        for (String l : r.lists) if (rolledLists.contains(l)) return true;
        return false;
    }

    private boolean selects(Object selector) {
        GameFacts.Block block = new GameFacts.Block(src.id(), src.state(), 0, 0, 0);
        return svc.lib.matchesKnownBlock(selector, world, pos, block, ctx).answer() == Answer.TRUE;
    }

    private boolean applies(Rule r) {
        return sources(r) && when(r) == Answer.TRUE;
    }

    /**
     * Whether an add or a swap names an item or a list that isn't there: it then does nothing, so a misspelt swap leaves
     * the drop it would have replaced ({@link LootService#unknownNames} told of it at start).
     */
    private boolean broken(Rule r) {
        String item = r.item != null ? r.item : r.toItem, list = r.list != null ? r.list : r.toList;
        return (item != null && svc.noSuchItem(item)) || (list != null && !s.lists().containsKey(list));
    }

    /** Whether a rule's {@code items} take in an item (every item when it has none). */
    private boolean items(Rule r, String item) {
        if (!r.hasItems) return true;
        if (r.itemIds.contains(item)) return true;
        for (String tag : r.itemTags) if (Boolean.TRUE.equals(svc.lib.registries().matches("item_tag", item, tag))) return true;
        return false;
    }

    private boolean uniqueDrop(String item) {
        return Boolean.TRUE.equals(svc.lib.registries().matches("item_tag", item, UNIQUE_DROP));
    }

    /** The list swap that wins (highest priority, then the first owner in id order), and those it overrules. */
    private Rule listSwap(List<String> overruled) {
        Rule winner = null;
        for (Rule r : s.listSwaps()) {
            if (!applies(r) || broken(r)) continue;
            if (winner == null) winner = r;
            else overruled.add(r.key);
        }
        if (winner != null) {
            rolledLists.add(winner.list);
            // The source cache was filled against the source's own list; the swapped-in one counts from here on.
            sourceCache.clear();
        }
        return winner;
    }

    /** The list swap that wins for this drop (overruled ones logged once each), without applying anything else. */
    Rule decideListSwap() {
        List<String> overruled = new ArrayList<>();
        Rule swap = listSwap(overruled);
        for (String o : overruled) {
            svc.logOnce("loot: the list swap " + o + " is overruled by " + swap.key + " (higher priority, or an earlier owner) for " + src.id());
        }
        return swap;
    }

    /** Whether any rule's sources take in this drop, whatever its {@code when}: the adapter's cheap pre-check. */
    boolean anySource() {
        for (List<Rule> step : List.of(s.listSwaps(), s.adds(), s.itemSwaps(), s.gates(), s.quantity(), s.extraRolls())) {
            for (Rule r : step) if (sources(r)) return true;
        }
        return false;
    }

    private double next() {
        return random.getAsDouble();
    }

    /**
     * The fingerprint of the rules behind this drop: every rule whose sources take it in and, except for a gate, whose
     * {@code when} is TRUE; a gate with whether it's open. Taken after the list swap, so rules on the swapped-in list
     * count.
     */
    String fingerprint(Set<String> items) {
        List<Fingerprint.Touch> touched = new ArrayList<>();
        for (List<Rule> step : List.of(s.listSwaps(), s.adds(), s.itemSwaps(), s.gates(), s.quantity(), s.extraRolls())) {
            for (Rule r : step) {
                if (!sources(r)) continue;
                boolean on = when(r) == Answer.TRUE;
                if (r.kind == Rule.Kind.GATE) touched.add(new Fingerprint.Touch(r, on));
                else if (on) touched.add(new Fingerprint.Touch(r, null));
            }
        }
        List<hledjolf.bonus.BonusService.Part> parts = new ArrayList<>();
        if (bonuses != null) {
            parts.addAll(tally(LootService.EXTRA_ROLL, null).parts());
            for (String item : items) parts.addAll(tally(LootService.QUANTITY, item).parts());
        }
        return Fingerprint.of(touched, parts);
    }

    // ---- a drop -------------------------------------------------------------------------------------------------

    LootService.Outcome run() {
        List<String> overruled = new ArrayList<>();
        Rule swap;
        if (swapDecided) {
            swap = decidedSwap;
            if (swap != null) {
                rolledLists.add(swap.list);
                sourceCache.clear();
            }
        } else {
            swap = listSwap(overruled);
            for (String o : overruled) {
                svc.logOnce("loot: the list swap " + o + " is overruled by " + swap.key + " (higher priority, or an earlier owner) for " + src.id());
            }
        }
        String rollList = swap != null ? swap.list : src.list();
        factList = rollList;
        // 1 and 2: the list swap, then the roll (the game's own, unless a swap picked another list).
        List<Stack> stacks = new ArrayList<>();
        if (swapDecided && drop.rolled() != null) {
            // The game rolled the list the adapter swapped in: those stacks are the swap's.
            for (ItemCount ic : drop.rolled()) {
                stacks.add(swap != null ? new Stack(ic.item(), ic.count(), Origin.SWAPPED, swap.key, swap.unique)
                    : new Stack(ic.item(), ic.count(), Origin.ROLLED, null, false));
            }
        } else if (swap != null) {
            for (ItemCount ic : rolled(swap.list)) stacks.add(new Stack(ic.item(), ic.count(), Origin.SWAPPED, swap.key, swap.unique));
        } else if (drop.rolled() != null) {
            for (ItemCount ic : drop.rolled()) stacks.add(new Stack(ic.item(), ic.count(), Origin.ROLLED, null, false));
        } else if (rollList != null) {
            boolean mods = src.kind() == Source.Kind.LIST && s.listOwners().containsKey(rollList);
            for (ItemCount ic : rolled(rollList)) stacks.add(new Stack(ic.item(), ic.count(), mods ? Origin.MOD_LIST : Origin.ROLLED, mods ? rollList : null, false));
        }
        // 3 to 5: adds, item swaps, gates.
        stacks = stages(stacks, false);
        // 6: quantity on what's left.
        for (Stack st : stacks) {
            if (exempt(st)) continue;
            double sum = 0;
            String first = null;
            for (Rule r : s.quantity()) {
                if (!items(r, st.item) || !applies(r)) continue;
                sum += r.value;
                if (first == null) first = r.key;
            }
            hledjolf.bonus.BonusService.Tally bt = tally(LootService.QUANTITY, st.item);
            sum += bt.sum();
            if (first == null) first = firstCounted(bt);
            if (first == null) continue;
            Curve.Split split = Curve.scaled(st.count, Curve.quantity(sum, settings.quantityCap()));
            long n = split.whole() + (split.fraction() > 0 && next() < split.fraction() ? 1 : 0);
            if (n > st.count) {
                st.extraCopies += n - st.count;
                if (st.extraRule == null) st.extraRule = first;
            } else if (st.origin == Origin.ROLLED) {
                st.extraCopies = 0;
            }
            st.count = n;
        }
        stacks.removeIf(st -> st.count <= 0);
        // 6, then: extra rolls, each repeating 2 to 5, never scaled.
        double sum = 0;
        String firstExtra = null;
        for (Rule r : s.extraRolls()) {
            if (!applies(r)) continue;
            sum += r.value;
            if (firstExtra == null) firstExtra = r.key;
        }
        hledjolf.bonus.BonusService.Tally xt = tally(LootService.EXTRA_ROLL, null);
        sum += xt.sum();
        if (firstExtra == null) firstExtra = firstCounted(xt);
        if (firstExtra != null) {
            Curve.Split split = Curve.split(Curve.extraRoll(sum, settings.extraRollCap()));
            long rolls = split.whole() + (split.fraction() > 0 && next() < split.fraction() ? 1 : 0);
            for (long i = 0; i < rolls; i++) {
                List<Stack> extra = new ArrayList<>();
                if (rollList != null) {
                    for (ItemCount ic : rolled(rollList)) extra.add(new Stack(ic.item(), ic.count(), Origin.EXTRA_ROLL, firstExtra, false));
                } else if (drop.rolled() != null) {
                    // The game rolled no list (a block's own item): the extra roll is the same drop again.
                    for (ItemCount ic : drop.rolled()) extra.add(new Stack(ic.item(), ic.count(), Origin.EXTRA_ROLL, firstExtra, false));
                }
                extra = stages(extra, true);
                extra.removeIf(this::exempt);
                stacks.addAll(extra);
            }
        }
        // 7: the power check on what the rules added, less what isn't an item here (from a list a rule rolled).
        List<LootService.Withheld> withheld = noSuchItems(stacks);
        withheld.addAll(powerCheck(stacks));
        List<ItemCount> out = new ArrayList<>();
        for (Stack st : stacks) if (st.count > 0) out.add(new ItemCount(st.item, st.count));
        String fp = null;
        if (svc.fingerprintsWanted()) {
            Set<String> possible = new LinkedHashSet<>();
            if (bonuses != null) {
                // Bonus entries come from every item this drop can yield (as the odds list them), not only the items
                // that dropped this time, so the fingerprint names the bonuses in force, not the roll (CD-C032).
                oddsItems().forEach((item, est) -> {
                    if (!est.unique && !uniqueDrop(item)) possible.add(item);
                });
                if (drop.rolled() != null) for (ItemCount ic : drop.rolled()) if (!uniqueDrop(ic.item())) possible.add(ic.item());
            }
            fp = fingerprint(possible);
        }
        return new LootService.Outcome(out, withheld, overruled, rollList, swap != null, fp);
    }

    private List<ItemCount> rolled(String list) {
        List<ItemCount> out = new ArrayList<>();
        DropList.roll(list, lists, random, out);
        return out;
    }

    private boolean exempt(Stack st) {
        return st.unique || uniqueDrop(st.item);
    }

    /** Steps 3 to 5 on one roll's stacks: adds, item swaps, gates. In an extra roll, a unique add doesn't repeat. */
    private List<Stack> stages(List<Stack> stacks, boolean extraRoll) {
        for (Rule r : s.adds()) {
            if (extraRoll && r.unique) continue;
            if (!applies(r)) continue;
            if (r.chance <= 0 || broken(r)) continue;
            if (r.chance < 1 && !(next() < r.chance)) continue;
            if (r.item != null) {
                long c = DropList.uniform(r.countMin, r.countMax, random);
                if (c > 0) stacks.add(new Stack(r.item, c, Origin.ADDED, r.key, r.unique));
            } else {
                for (ItemCount ic : rolled(r.list)) stacks.add(new Stack(ic.item(), ic.count(), Origin.ADDED, r.key, r.unique));
            }
        }
        for (Rule r : s.itemSwaps()) {
            if (!applies(r) || broken(r)) continue;
            List<Stack> next = new ArrayList<>();
            for (Stack st : stacks) {
                if (!items(r, st.item)) {
                    next.add(st);
                    continue;
                }
                boolean unique = r.unique || st.unique;
                if (r.toItem != null) {
                    long c = r.hasCount ? DropList.uniform(r.countMin, r.countMax, random) : st.count;
                    if (c > 0) next.add(new Stack(r.toItem, c, Origin.SWAPPED, r.key, unique));
                } else {
                    for (ItemCount ic : rolled(r.toList)) next.add(new Stack(ic.item(), ic.count(), Origin.SWAPPED, r.key, unique));
                }
            }
            stacks = next;
        }
        List<Stack> kept = new ArrayList<>();
        for (Stack st : stacks) {
            boolean open = true;
            for (Rule g : s.gates()) {
                if (!sources(g) || !items(g, st.item)) continue;
                if (when(g) != Answer.TRUE) {
                    open = false;
                    break;
                }
                if (g.unique) st.unique = true;
            }
            if (open) kept.add(st);
        }
        return kept;
    }

    /** Whether the operator approved an item ({@code loot_approved_items}), by its game id or its power ratings id. */
    private boolean approved(String item) {
        Set<String> ok = settings.approvedItems();
        return !ok.isEmpty() && (ok.contains(item) || ok.contains(svc.host.powerItemId(item)));
    }

    /**
     * Whether an item that fails the check alone fails because the scale can't rate it: no points and no zone (a mod's
     * own material, until mods can declare zones), or an effect item, which isn't held to the ceiling and so fails on
     * its effect's size; not when it's over in points.
     */
    private boolean unratable(String item, long n, Verdict alone) {
        Rating r = svc.power.rateItem(svc.host.powerItemId(item), n);
        if (r == null) return true;
        if (r.points() == null && r.zone() == null) return true;
        return r.has(Rating.EFFECT) && alone.overBy() <= 0;
    }

    /** Takes out what the rules brought in that the game doesn't have, so it neither fails the bundle nor is told of as dropped. */
    private List<LootService.Withheld> noSuchItems(List<Stack> stacks) {
        List<LootService.Withheld> out = new ArrayList<>();
        for (Stack st : stacks) {
            if (st.origin == Origin.ROLLED || st.count <= 0 || !svc.noSuchItem(st.item)) continue;
            out.add(new LootService.Withheld(st.rule, st.item, st.count, 0, LootService.Why.NO_SUCH_ITEM));
            svc.logOnce("loot: " + (st.origin == Origin.MOD_LIST ? "the drop list " : "") + st.rule + " rolled " + st.item
                + ", which isn't an item here: it drops nothing");
            st.count = 0;
        }
        return out;
    }

    /** Whether the game shows an item is good for nothing: never withheld, wherever it drops ({@code power.md}, rule 4). */
    private boolean cosmetic(String item) {
        Rating r = svc.power.rateItem(svc.host.powerItemId(item), 1);
        return r != null && r.has(Rating.COSMETIC);
    }

    /**
     * The extras (added or swapped-in stacks, extra rolls, the copies a quantity scale made, and everything a mod's own list
     * gave) checked as one bundle against the drop's zone, band Hard. Without the operator's opt-in, the extras that fail are
     * withheld: those that fail alone, or all of them when only the bundle fails, or when nobody can tell the zone (CD-D101).
     * Cosmetic items and those the operator approved pass, and aren't in the bundle. Skipped when there's no power ratings.
     */
    private List<LootService.Withheld> powerCheck(List<Stack> stacks) {
        List<LootService.Withheld> withheld = new ArrayList<>();
        if (svc.power == null || svc.host == null) return withheld;
        Map<String, Long> bundle = new LinkedHashMap<>();
        for (Stack st : stacks) {
            long n = st.origin == Origin.ROLLED ? st.extraCopies : st.count;
            if (n > 0 && !approved(st.item) && !cosmetic(st.item)) bundle.merge(st.item, n, Long::sum);
        }
        if (bundle.isEmpty() || settings.powerOptIn()) return withheld;
        Integer zone = svc.host.zoneAt(world, pos);
        Map<String, Double> failing = new LinkedHashMap<>();
        Set<String> unratable = new HashSet<>();
        if (zone == null) {
            for (String item : bundle.keySet()) failing.put(item, 0.0);
        } else {
            Budget budget = Budget.of(zone, Budget.Band.HARD);
            Verdict all = svc.power.check(powerBundle(bundle), budget, false);
            if (all.within()) return withheld;
            for (Map.Entry<String, Long> e : bundle.entrySet()) {
                Verdict v = svc.power.check(powerBundle(Map.of(e.getKey(), e.getValue())), budget, false);
                if (v.within()) continue;
                failing.put(e.getKey(), v.overBy());
                if (unratable(e.getKey(), e.getValue(), v)) unratable.add(e.getKey());
            }
            if (failing.isEmpty()) for (String item : bundle.keySet()) failing.put(item, all.overBy());
        }
        Set<String> reported = new LinkedHashSet<>();
        for (Stack st : stacks) {
            if (!failing.containsKey(st.item) || approved(st.item)) continue;
            long n;
            String rule;
            if (st.origin == Origin.ROLLED) {
                n = st.extraCopies;
                rule = st.extraRule;
                st.count -= n;
                st.extraCopies = 0;
            } else {
                n = st.count;
                rule = st.rule;
                st.count = 0;
            }
            if (n <= 0) continue;
            boolean unr = unratable.contains(st.item);
            double over = unr ? 0 : failing.get(st.item);
            withheld.add(new LootService.Withheld(rule, st.item, n, over, zone == null ? LootService.Why.UNKNOWN_ZONE
                : unr ? LootService.Why.UNRATABLE : LootService.Why.OVER_BUDGET));
            if (reported.add(rule + "|" + st.item)) {
                boolean list = st.origin == Origin.MOD_LIST;
                String owner = list ? s.listOwners().get(rule) : rule.substring(0, rule.lastIndexOf('/'));
                String by = list ? "the drop list " + rule : rule;
                if (zone == null) {
                    svc.logOnce("zone|" + rule + "|" + st.item, String.format(java.util.Locale.ROOT,
                        "loot: %s (owner %s) withheld %s: nobody can tell the zone %s, so its strength can't be checked; to let it drop, add it to %s, or set %s",
                        by, owner, st.item, world == null || pos == null ? "of a roll without a place" : "at " + pos.x() + " " + pos.y() + " " + pos.z() + " in " + world,
                        svc.host.settingName("loot_approved_items"), svc.host.settingName("loot_power_opt_in")));
                } else if (unr) {
                    svc.logOnce(String.format(java.util.Locale.ROOT,
                        "loot: %s (owner %s) withheld %s: unratable (the power scale can't rate it); to let it drop, add it to %s, or set %s",
                        by, owner, st.item, svc.host.settingName("loot_approved_items"), svc.host.settingName("loot_power_opt_in")));
                } else {
                    // How far over it is differs with the amount, so once for the item, not once for every number.
                    svc.logOnce("over|" + rule + "|" + st.item + "|" + zone, String.format(java.util.Locale.ROOT,
                        "loot: %s (owner %s) withheld %s: over zone %d's Hard band by %.0f points", by, owner, st.item, zone, over));
                }
            }
        }
        return withheld;
    }

    private List<hledjolf.power.api.ItemCount> powerBundle(Map<String, Long> items) {
        Map<String, Long> byId = new LinkedHashMap<>();
        items.forEach((item, n) -> byId.merge(svc.host.powerItemId(item), n, Long::sum));
        List<hledjolf.power.api.ItemCount> out = new ArrayList<>();
        byId.forEach((id, n) -> out.add(new hledjolf.power.api.ItemCount(id, n)));
        return out;
    }

    // ---- odds ---------------------------------------------------------------------------------------------------

    /** One item's odds on the way through: as {@link DropList.Stat}, plus whether it's gated or exempt, and by whom. */
    private static final class Est {
        double q = 1;
        double mean;
        long lo;
        long hi;
        boolean gated;
        boolean unique;
        final List<String> rules = new ArrayList<>();

        static Est of(DropList.Stat s) {
            Est e = new Est();
            e.q = s.q();
            e.mean = s.mean();
            e.lo = s.lo();
            e.hi = s.hi();
            return e;
        }

        /** Adds an independent part that happens with chance {@code p}. */
        void plus(double p, Est a) {
            q *= 1 - p + p * a.q;
            mean += p * a.mean;
            lo += p >= 1 ? a.lo : 0;
            hi += p > 0 ? a.hi : 0;
            unique |= a.unique;
            for (String r : a.rules) touched(r);
        }

        void touched(String rule) {
            if (!rules.contains(rule)) rules.add(rule);
        }
    }

    Odds odds() {
        Map<String, Est> items = oddsItems();
        Set<String> possible = new LinkedHashSet<>();
        items.forEach((item, est) -> {
            if (!est.unique && !uniqueDrop(item)) possible.add(item);
        });
        List<Odds.Item> out = new ArrayList<>();
        items.forEach((item, e) -> out.add(e.gated ? new Odds.Item(item, 0, 0, 0, 0, true, e.rules)
            : new Odds.Item(item, Math.max(0, Math.min(1, 1 - e.q)), e.mean, e.lo, e.hi, false, e.rules)));
        return new Odds(out, factList, false, fingerprint(possible));
    }

    /** Each item the source can drop for this actor now, with its odds: the odds' arithmetic, without the fingerprint. */
    private Map<String, Est> oddsItems() {
        Rule swap = listSwap(new ArrayList<>());
        String rollList = swap != null ? swap.list : src.list();
        factList = rollList;
        Map<String, Est> items = base(rollList, swap);
        stagesOdds(items, false);
        for (Map.Entry<String, Est> e : items.entrySet()) {
            Est est = e.getValue();
            if (est.gated || est.unique || uniqueDrop(e.getKey())) continue;
            double sum = 0;
            boolean any = false;
            for (Rule r : s.quantity()) {
                if (!items(r, e.getKey()) || !applies(r)) continue;
                sum += r.value;
                any = true;
                est.touched(r.key);
            }
            hledjolf.bonus.BonusService.Tally bt = tally(LootService.QUANTITY, e.getKey());
            for (hledjolf.bonus.BonusService.Part p : bt.parts()) {
                if (!p.counted()) continue;
                any = true;
                est.touched(p.key());
            }
            sum += bt.sum();
            if (!any) continue;
            double f = 1 + Curve.quantity(sum, settings.quantityCap());
            if (f <= 0) {
                est.q = 1;
                est.mean = 0;
                est.lo = 0;
                est.hi = 0;
                continue;
            }
            est.mean *= f;
            est.lo = (long) Math.floor(est.lo * f + Curve.EPSILON);
            est.hi = (long) Math.ceil(est.hi * f - Curve.EPSILON);
        }
        double sum = 0;
        List<String> extraRules = new ArrayList<>();
        for (Rule r : s.extraRolls()) {
            if (!applies(r)) continue;
            sum += r.value;
            extraRules.add(r.key);
        }
        hledjolf.bonus.BonusService.Tally xt = tally(LootService.EXTRA_ROLL, null);
        for (hledjolf.bonus.BonusService.Part p : xt.parts()) if (p.counted()) extraRules.add(p.key());
        sum += xt.sum();
        double b = extraRules.isEmpty() ? 0 : Curve.extraRoll(sum, settings.extraRollCap());
        if (b > 0) {
            Curve.Split split = Curve.split(b);
            Map<String, Est> extra = base(rollList, swap);
            stagesOdds(extra, true);
            for (Map.Entry<String, Est> e : extra.entrySet()) {
                Est x = e.getValue();
                if (x.unique || uniqueDrop(e.getKey())) continue;
                Est est = items.computeIfAbsent(e.getKey(), k -> new Est());
                if (x.gated) {
                    est.gated |= est.mean == 0;
                    continue;
                }
                double none = (1 - split.fraction()) * Math.pow(x.q, split.whole()) + split.fraction() * Math.pow(x.q, split.whole() + 1);
                est.q *= none;
                est.mean += b * x.mean;
                est.lo += split.whole() * x.lo;
                est.hi += (split.whole() + (split.fraction() > 0 ? 1 : 0)) * x.hi;
                for (String r : extraRules) est.touched(r);
                for (String r : x.rules) est.touched(r);
            }
        }
        return items;
    }

    private Map<String, Est> base(String list, Rule swap) {
        Map<String, Est> out = new LinkedHashMap<>();
        // What the source gives besides a list (a plain block's own item) comes with its own drop, not with a swapped-in one.
        if (swap == null && svc.host != null) {
            for (ItemCount ic : svc.host.ownDrop(src)) {
                Est e = new Est();
                e.q = 0;
                e.mean = e.lo = e.hi = ic.count();
                out.computeIfAbsent(ic.item(), k -> new Est()).plus(1, e);
            }
        }
        if (list == null) return out;
        DropList.odds(list, lists).forEach((item, st) -> {
            Est e = Est.of(st);
            if (swap != null) {
                e.touched(swap.key);
                e.unique = swap.unique;
            }
            if (out.containsKey(item)) out.get(item).plus(1, e);
            else out.put(item, e);
        });
        return out;
    }

    private Map<String, Est> listOdds(String list, String rule, boolean unique) {
        Map<String, Est> out = new LinkedHashMap<>();
        DropList.odds(list, lists).forEach((item, st) -> {
            Est e = Est.of(st);
            e.touched(rule);
            e.unique = unique;
            out.put(item, e);
        });
        return out;
    }

    private void stagesOdds(Map<String, Est> items, boolean extraRoll) {
        for (Rule r : s.adds()) {
            if (extraRoll && r.unique) continue;
            if (!applies(r) || r.chance <= 0 || broken(r)) continue;
            Map<String, Est> part;
            if (r.item != null) {
                Est e = Est.of(DropList.uniformStat(r.countMin, r.countMax));
                e.touched(r.key);
                e.unique = r.unique;
                part = new LinkedHashMap<>();
                part.put(r.item, e);
            } else {
                part = listOdds(r.list, r.key, r.unique);
            }
            part.forEach((item, a) -> items.computeIfAbsent(item, k -> new Est()).plus(r.chance, a));
        }
        for (Rule r : s.itemSwaps()) {
            if (!applies(r) || broken(r)) continue;
            for (String x : new ArrayList<>(items.keySet())) {
                Est from = items.get(x);
                if (from.gated || !items(r, x)) continue;
                items.remove(x);
                double present = 1 - from.q;
                Map<String, Est> into;
                if (r.toItem != null) {
                    Est e = new Est();
                    if (r.hasCount) {
                        DropList.Stat u = DropList.uniformStat(r.countMin, r.countMax);
                        e.q = from.q + present * u.q();
                        e.mean = present * u.mean();
                        e.lo = from.lo > 0 ? u.lo() : 0;
                        e.hi = u.hi();
                    } else {
                        e.q = from.q;
                        e.mean = from.mean;
                        e.lo = from.lo;
                        e.hi = from.hi;
                    }
                    into = new LinkedHashMap<>();
                    into.put(r.toItem, e);
                } else {
                    into = new LinkedHashMap<>();
                    DropList.odds(r.toList, lists).forEach((item, st) -> {
                        Est e = new Est();
                        e.q = from.q + present * st.q();
                        e.mean = present * st.mean();
                        e.lo = from.lo > 0 ? st.lo() : 0;
                        e.hi = st.hi();
                        into.put(item, e);
                    });
                }
                into.forEach((item, e) -> {
                    e.unique = r.unique || from.unique;
                    for (String k : from.rules) e.touched(k);
                    e.touched(r.key);
                    items.computeIfAbsent(item, k -> new Est()).plus(1, e);
                });
            }
        }
        for (Map.Entry<String, Est> e : items.entrySet()) {
            for (Rule g : s.gates()) {
                if (!sources(g) || !items(g, e.getKey())) continue;
                e.getValue().touched(g.key);
                if (when(g) != Answer.TRUE) {
                    e.getValue().gated = true;
                    break;
                }
                if (g.unique) e.getValue().unique = true;
            }
        }
    }
}
