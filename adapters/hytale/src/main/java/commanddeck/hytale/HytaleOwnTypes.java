package commanddeck.hytale;

import com.hypixel.hytale.builtin.adventure.memories.component.PlayerMemories;
import com.hypixel.hytale.builtin.adventure.memories.memories.Memory;
import com.hypixel.hytale.builtin.adventure.reputation.ReputationPlugin;
import com.hypixel.hytale.builtin.adventure.reputation.assets.ReputationGroup;
import com.hypixel.hytale.builtin.adventure.reputation.assets.ReputationRank;
import com.hypixel.hytale.builtin.gameflags.GameFlagsResource;
import com.hypixel.hytale.server.core.modules.time.WorldTimeResource;
import com.hypixel.hytale.server.core.universe.Universe;
import com.hypixel.hytale.server.core.universe.world.World;
import hledjolf.conditions.Library;
import hledjolf.conditions.api.Context;
import hledjolf.conditions.api.Evaluation;
import hledjolf.conditions.api.JsonObjectView;
import hledjolf.conditions.api.Registered;
import hledjolf.conditions.api.TypeRegistration;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Hytale's own condition types (conditions 1.1, "Hytale's namespace"), which the adapter registers itself:
 * {@code hytale.game_flag}, {@code hytale.reputation}, {@code hytale.moon_phase} and {@code hytale.memory}. Each is
 * read on the subject's world thread, like the shared types; anything it can't read is UNKNOWN.
 */
final class HytaleOwnTypes {
    private static final String OPS = "\"op\":{\"enum\":[\"eq\",\"ne\",\"lt\",\"le\",\"gt\",\"ge\"]}";
    private static final String SUBJECT = "\"subject\":{\"type\":\"string\",\"default\":\"{self}\"}";
    /** Hytale's default five moon phases, by name; 0 is full. */
    private static final Map<String, Integer> PHASES = Map.of("full", 0, "gibbous", 1, "half", 2, "crescent", 3, "new", 4);

    private HytaleOwnTypes() {}

    /** Registers the four types. Returns a line for the log. */
    static String register(Library lib) {
        List<String> out = new ArrayList<>();
        add(lib, out, "hytale.game_flag", "{\"type\":\"object\",\"required\":[\"type\",\"flag\"],\"additionalProperties\":false,\"properties\":{"
            + "\"type\":{\"const\":\"hytale.game_flag\"},\"flag\":{\"type\":\"string\",\"minLength\":1}," + OPS + ","
            + "\"level\":{\"type\":\"integer\"}}}", HytaleOwnTypes::gameFlag, "A server-wide game flag compares as given (unset is 0)");
        add(lib, out, "hytale.reputation", "{\"type\":\"object\",\"required\":[\"type\",\"group\"],\"additionalProperties\":false,\"properties\":{"
            + "\"type\":{\"const\":\"hytale.reputation\"}," + SUBJECT + ",\"group\":{\"type\":\"string\",\"minLength\":1},"
            + "\"rank\":{\"type\":\"array\",\"minItems\":1,\"items\":{\"type\":\"string\"}}," + OPS + ",\"value\":{\"type\":\"integer\"}},"
            + "\"oneOf\":[{\"required\":[\"rank\"]},{\"required\":[\"op\",\"value\"]}]}", HytaleOwnTypes::reputation,
            "The subject's standing with a reputation group is one of the ranks, or compares as given");
        add(lib, out, "hytale.moon_phase", "{\"type\":\"object\",\"required\":[\"type\",\"phase\"],\"additionalProperties\":false,\"properties\":{"
            + "\"type\":{\"const\":\"hytale.moon_phase\"},\"subject\":{\"type\":\"string\"},\"phase\":{\"type\":\"array\",\"minItems\":1,"
            + "\"items\":{\"oneOf\":[{\"type\":\"integer\",\"minimum\":0},{\"enum\":[\"full\",\"gibbous\",\"half\",\"crescent\",\"new\"]}]}}}}",
            HytaleOwnTypes::moonPhase, "The moon over the subject's world (or the default world) is in one of the phases; 0 is full");
        add(lib, out, "hytale.memory", "{\"type\":\"object\",\"required\":[\"type\",\"memory\"],\"additionalProperties\":false,\"properties\":{"
            + "\"type\":{\"const\":\"hytale.memory\"}," + SUBJECT + ",\"memory\":{\"type\":\"array\",\"minItems\":1,\"items\":{\"type\":\"string\"}}}}",
            HytaleOwnTypes::memory, "The subject has any of the memories recorded");
        return out.isEmpty() ? "4 Hytale types" : "Hytale types refused: " + String.join("; ", out);
    }

    private static void add(Library lib, List<String> refused, String type, String schema, hledjolf.conditions.api.Evaluator e, String text) {
        Registered r = lib.registerOwnType(new TypeRegistration(type, HytaleConditions.OWNER, schema, e, text));
        if (!r.ok()) refused.add(type + " (" + r.reason() + ")");
    }

    private static Evaluation gameFlag(JsonObjectView c, Context ctx) {
        GameFlagsResource flags;
        try {
            flags = GameFlagsResource.get();
        } catch (RuntimeException | LinkageError e) {
            flags = null;
        }
        if (flags == null) return Evaluation.unknown(": the game flags module isn't running");
        BigDecimal want = c.number("level") == null ? BigDecimal.ONE : c.number("level");
        return compare(c.string("op") == null ? "ge" : c.string("op"), BigDecimal.valueOf(flags.getLevel(c.string("flag"))), want);
    }

    private static Evaluation reputation(JsonObjectView c, Context ctx) {
        String subject = subject(c, ctx, "{self}");
        String group = c.string("group");
        Object answer = HytaleFacts.read(subject, h -> {
            if (h.player() == null) return "only players have a reputation";
            ReputationPlugin rp = ReputationPlugin.get();
            if (rp == null) return "the reputation module isn't running";
            if (ReputationGroup.getAssetMap().getAsset(group) == null) return "there's no reputation group " + group;
            if (c.list("rank") != null) {
                ReputationRank rank = rp.getReputationRank(h.store(), h.ref(), group);
                return rank != null && c.list("rank").contains(rank.getId());
            }
            return compare(c.string("op"), BigDecimal.valueOf(rp.getReputationValue(h.store(), h.ref(), group)), c.number("value"));
        });
        return result(answer, subject);
    }

    private static Evaluation moonPhase(JsonObjectView c, Context ctx) {
        World w;
        if (c.string("subject") != null) {
            String subject = subject(c, ctx, null);
            HytaleFacts.Located at = subject == null ? null : HytaleFacts.locate(subject);
            if (at == null) return Evaluation.unknown("/subject: " + c.string("subject") + " isn't online or loaded");
            w = at.world();
        } else {
            Universe u = Universe.get();
            w = u == null ? null : u.getDefaultWorld();
        }
        if (w == null || !w.isInThread()) return Evaluation.unknown(": the moon is read on its world's thread");
        WorldTimeResource t = w.getEntityStore().getStore().getResource(WorldTimeResource.getResourceType());
        if (t == null) return Evaluation.unknown(": the world has no time");
        int total = w.getGameplayConfig().getWorldConfig().getTotalMoonPhases();
        int now = t.getMoonPhase();
        boolean named = false;
        for (Object p : c.list("phase")) {
            if (p instanceof BigDecimal n && n.intValue() == now) return Evaluation.of(true);
            if (p instanceof String name) {
                if (total != PHASES.size()) named = true;
                else if (PHASES.get(name) == now) return Evaluation.of(true);
            }
        }
        return named ? Evaluation.unknown("/phase: phase names need Hytale's default 5 phases; this world has " + total) : Evaluation.of(false);
    }

    private static Evaluation memory(JsonObjectView c, Context ctx) {
        String subject = subject(c, ctx, "{self}");
        Object answer = HytaleFacts.read(subject, h -> {
            if (h.player() == null) return "only players have memories";
            PlayerMemories m;
            try {
                m = h.store().getComponent(h.ref(), PlayerMemories.getComponentType());
            } catch (RuntimeException | LinkageError e) {
                return "the memories module isn't running";
            }
            if (m == null) return "the memories module isn't running";
            for (Memory mem : m.getRecordedMemories()) {
                if (c.list("memory").contains(mem.getId())) return true;
            }
            return false;
        });
        return result(answer, subject);
    }

    /** A read's answer: TRUE or FALSE, an Evaluation as it is, a reason for UNKNOWN, or null (couldn't read). */
    private static Evaluation result(Object answer, String subject) {
        if (answer instanceof Evaluation e) return e;
        if (answer instanceof Boolean b) return Evaluation.of(b);
        if (answer instanceof String why) return Evaluation.unknown(": " + why);
        return Evaluation.unknown("/subject: " + subject + " isn't online or loaded here");
    }

    private static Evaluation compare(String op, BigDecimal actual, BigDecimal want) {
        int c = actual.compareTo(want);
        return Evaluation.of(switch (op) {
            case "eq" -> c == 0;
            case "ne" -> c != 0;
            case "lt" -> c < 0;
            case "le" -> c <= 0;
            case "gt" -> c > 0;
            default -> c >= 0;
        });
    }

    /** {@code {self}}, {@code {target}} and the consumer's placeholders resolved; a plain name or id as it is. */
    private static String subject(JsonObjectView c, Context ctx, String fallback) {
        String spec = c.string("subject") != null ? c.string("subject") : fallback;
        if (spec == null) return null;
        if (spec.equals("{self}")) return ctx.actor();
        if (spec.equals("{target}")) return ctx.target();
        if (spec.length() > 2 && spec.startsWith("{") && spec.endsWith("}")) return ctx.placeholders().get(spec.substring(1, spec.length() - 1));
        return spec;
    }
}
