package commanddeck.hytale;

import commanddeck.json.Json;
import commanddeck.macro.Limits;
import hledjolf.work.WorkService;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * CommandDeck's own settings, {@code config.json} in its data folder. Written with the defaults on first boot;
 * a missing or wrong value falls back to its default, with a warning.
 */
final class Settings {
    private boolean enabled = true;
    private boolean everyoneInSingleplayer = true;
    private boolean plainSender = false;
    private int commandTimeoutSeconds = 10;
    private int conditionBudgetMs = 2;
    private Limits limits = Limits.DEFAULTS;
    private WorkService.Limits workLimits = WorkService.Limits.DEFAULTS;
    private hledjolf.conditions.Watches.Limits watchLimits = hledjolf.conditions.Watches.Limits.DEFAULTS;
    private int eventQueueMax = 4096;
    private long eventBudgetMicros = 2000;
    private hledjolf.loot.LootService.Settings loot = hledjolf.loot.LootService.Settings.DEFAULTS;
    private boolean powerDeclarationsTrusted = false;
    private boolean deedsVanilla = true;
    private Map<String, Double> bonusCaps = Map.of();

    /**
     * Since 1.4.1: loot_quantity_cap, loot_extra_roll_cap, loot_power_opt_in and loot_approved_items (LootQuantityCap and
     * so on here).
     */
    hledjolf.loot.LootService.Settings loot() {
        return loot;
    }

    /**
     * Since 1.4.7: power_declarations_trusted. A mod's declaration of its own items' power counts as written, even lower
     * than the scale rates them. Apart from LootPowerOptIn, which lets extras past the power check.
     */
    boolean powerDeclarationsTrusted() {
        return powerDeclarationsTrusted;
    }

    /**
     * Since 1.4.1: bonus_caps, the operator's cap per bonus kind (bonus.md, "Operators"). The two loot kinds' caps are
     * LootQuantityCap and LootExtraRollCap, not this.
     */
    Map<String, Double> bonusCaps() {
        return bonusCaps;
    }

    /** Since 1.4.1: deeds_vanilla, the hytale:kill deeds. */
    boolean deedsVanilla() {
        return deedsVanilla;
    }

    /** Since 1.4: near_check_ticks, near_max_watches, near_max_watches_per_mod, block_index_kb, block_index_rebuild_ticks. */
    hledjolf.conditions.Watches.Limits watchLimits() {
        return watchLimits;
    }

    /** Since 1.4: event_queue_max, event_budget_ms, and a subscriber's budget (condition_budget_ms). */
    hledjolf.events.EventBus.Limits eventLimits() {
        return new hledjolf.events.EventBus.Limits(eventQueueMax, eventBudgetMicros, conditionBudgetMs * 1000L);
    }

    boolean enabled() {
        return enabled;
    }

    boolean everyoneInSingleplayer() {
        return everyoneInSingleplayer;
    }

    /** Run lines through the server's own handler, without the response or a refusal signal. */
    boolean plainSender() {
        return plainSender;
    }

    int commandTimeoutSeconds() {
        return commandTimeoutSeconds;
    }

    /** How long one condition check from another mod's type may take before it counts as unanswered. */
    int conditionBudgetMs() {
        return conditionBudgetMs;
    }

    Limits limits() {
        return limits;
    }

    /** The work slicer's budget (microseconds) and job limits. */
    WorkService.Limits workLimits() {
        return workLimits;
    }

    /** Reads the file, writing it first if it doesn't exist. Returns a problem for the log, or null. */
    String load(Path file) {
        if (!Files.exists(file)) {
            try {
                Files.createDirectories(file.getParent());
                Files.writeString(file, Json.pretty(toJson()) + "\n", StandardCharsets.UTF_8);
            } catch (IOException e) {
                return "Can't write " + file + ": " + e.getMessage();
            }
            return null;
        }
        Map<String, Object> m;
        try {
            m = Json.parseObject(Files.readString(file, StandardCharsets.UTF_8));
        } catch (IOException | RuntimeException e) {
            return "Can't read " + file + ", using the defaults: " + e.getMessage();
        }
        StringBuilder warnings = new StringBuilder();
        enabled = bool(m, "Enabled", true, warnings);
        everyoneInSingleplayer = bool(m, "EveryoneInSingleplayer", true, warnings);
        plainSender = bool(m, "PlainSender", false, warnings);
        commandTimeoutSeconds = integer(m, "CommandTimeoutSeconds", 10, 1, 600, warnings);
        Limits d = Limits.DEFAULTS;
        limits = new Limits(integer(m, "MaxIterations", d.maxIterations(), 1, 100_000, warnings),
            integer(m, "MaxDepth", d.maxDepth(), 1, 64, warnings), integer(m, "MaxRuntimeSeconds", d.maxRuntimeSeconds(), 1, 86_400, warnings),
            integer(m, "StepsPerTick", d.stepsPerTick(), 1, 100, warnings),
            integer(m, "MaxRunningPerPlayer", d.maxRunningPerPlayer(), 1, 100, warnings),
            integer(m, "MaxRunningForConsole", d.maxRunningConsole(), 1, 100, warnings),
            integer(m, "MaxNodes", d.maxNodes(), 100, 1_000_000, warnings));
        conditionBudgetMs = integer(m, "ConditionBudgetMs", 2, 1, 50, warnings);
        WorkService.Limits w = WorkService.Limits.DEFAULTS;
        long budget = micros(m, "WorkBudgetMs", w.budgetMicros(), 200, 33_000, warnings);
        long least = micros(m, "WorkBudgetMinMs", w.budgetMinMicros(), 200, 33_000, warnings);
        if (least > budget) {
            warnings.append("WorkBudgetMinMs is more than WorkBudgetMs; using WorkBudgetMs for both. ");
            least = budget;
        }
        workLimits = new WorkService.Limits(budget, least, integer(m, "WorkMaxJobs", w.maxJobs(), 1, 1000, warnings),
            integer(m, "WorkMaxJobsPerOwner", w.maxJobsPerOwner(), 1, 1000, warnings), bool(m, "WorkStrict", false, warnings),
            integer(m, "WorkWorkerThreads", w.workerThreads(), 0, 4, warnings), integer(m, "WorkWorkerQueue", w.workerQueue(), 1, 64, warnings),
            integer(m, "WorkComputeLimitSeconds", w.computeLimitSeconds(), 5, 600, warnings));
        hledjolf.conditions.Watches.Limits n = hledjolf.conditions.Watches.Limits.DEFAULTS;
        watchLimits = new hledjolf.conditions.Watches.Limits(integer(m, "NearCheckTicks", n.checkTicks(), 1, 30, warnings),
            integer(m, "NearMaxWatches", n.maxWatches(), 1, 1_000_000, warnings), integer(m, "NearMaxWatchesPerMod", n.maxPerMod(), 1, 1_000_000, warnings),
            integer(m, "BlockIndexKb", n.indexKb(), 64, 1_048_576, warnings), integer(m, "BlockIndexRebuildTicks", n.rebuildTicks(), 1, 600, warnings));
        eventQueueMax = integer(m, "EventQueueMax", 4096, 16, 1_000_000, warnings);
        eventBudgetMicros = micros(m, "EventBudgetMs", 2000, 200, 33_000, warnings);
        hledjolf.loot.LootService.Settings l = hledjolf.loot.LootService.Settings.DEFAULTS;
        loot = new hledjolf.loot.LootService.Settings(number(m, "LootQuantityCap", l.quantityCap(), 0, 10, warnings),
            number(m, "LootExtraRollCap", l.extraRollCap(), 0, 10, warnings), bool(m, "LootPowerOptIn", l.powerOptIn(), warnings),
            ids(m, "LootApprovedItems", warnings));
        powerDeclarationsTrusted = bool(m, "PowerDeclarationsTrusted", false, warnings);
        deedsVanilla = bool(m, "DeedsVanilla", true, warnings);
        bonusCaps = caps(m, "BonusCaps", warnings);
        return warnings.length() == 0 ? null : warnings.toString().trim();
    }

    /**
     * At the start, after {@link #load}: a config.json from before 1.4.7, where LootPowerOptIn also trusted what mods declare,
     * gets PowerDeclarationsTrusted with that setting's value, so a server's ratings don't change with the update. Written even
     * when it's off: once it's there, the two are separate, whatever is turned on later. Returns what to log, or null.
     */
    String carryOver(Path file) {
        Map<String, Object> m;
        try {
            m = Json.parseObject(Files.readString(file, StandardCharsets.UTF_8));
        } catch (IOException | RuntimeException e) {
            return null; // load has told of it
        }
        if (m.containsKey("PowerDeclarationsTrusted")) return null;
        powerDeclarationsTrusted = loot.powerOptIn();
        Map<String, Object> out = new LinkedHashMap<>();
        m.forEach((k, v) -> {
            out.put(k, v);
            if (k.equals("LootPowerOptIn")) out.put("PowerDeclarationsTrusted", powerDeclarationsTrusted);
        });
        out.putIfAbsent("PowerDeclarationsTrusted", powerDeclarationsTrusted);
        String failed = "";
        try {
            Path fresh = file.resolveSibling(file.getFileName() + ".new");
            Files.writeString(fresh, Json.pretty(out) + "\n", StandardCharsets.UTF_8);
            Files.move(fresh, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            failed = " It couldn't be written to config.json (" + e.getMessage() + "), so it's tried again at the next start.";
        }
        if (!powerDeclarationsTrusted) return failed.isEmpty() ? null : "PowerDeclarationsTrusted is off." + failed;
        return "PowerDeclarationsTrusted is turned on, because LootPowerOptIn is on: until 1.4.7 that setting also trusted the power mods declare"
            + " for their items. From now on the two are separate." + failed;
    }

    Map<String, Object> toJson() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("Enabled", enabled);
        m.put("EveryoneInSingleplayer", everyoneInSingleplayer);
        m.put("PlainSender", plainSender);
        m.put("CommandTimeoutSeconds", (long) commandTimeoutSeconds);
        m.put("MaxIterations", (long) limits.maxIterations());
        m.put("MaxDepth", (long) limits.maxDepth());
        m.put("MaxRuntimeSeconds", (long) limits.maxRuntimeSeconds());
        m.put("StepsPerTick", (long) limits.stepsPerTick());
        m.put("MaxRunningPerPlayer", (long) limits.maxRunningPerPlayer());
        m.put("MaxRunningForConsole", (long) limits.maxRunningConsole());
        m.put("MaxNodes", (long) limits.maxNodes());
        m.put("ConditionBudgetMs", (long) conditionBudgetMs);
        m.put("WorkBudgetMs", workLimits.budgetMicros() / 1000.0);
        m.put("WorkBudgetMinMs", workLimits.budgetMinMicros() / 1000.0);
        m.put("WorkMaxJobs", (long) workLimits.maxJobs());
        m.put("WorkMaxJobsPerOwner", (long) workLimits.maxJobsPerOwner());
        m.put("WorkStrict", workLimits.strict());
        m.put("WorkWorkerThreads", (long) workLimits.workerThreads());
        m.put("WorkWorkerQueue", (long) workLimits.workerQueue());
        m.put("WorkComputeLimitSeconds", (long) workLimits.computeLimitSeconds());
        m.put("NearCheckTicks", (long) watchLimits.checkTicks());
        m.put("NearMaxWatches", (long) watchLimits.maxWatches());
        m.put("NearMaxWatchesPerMod", (long) watchLimits.maxPerMod());
        m.put("BlockIndexKb", (long) watchLimits.indexKb());
        m.put("BlockIndexRebuildTicks", (long) watchLimits.rebuildTicks());
        m.put("EventQueueMax", (long) eventQueueMax);
        m.put("EventBudgetMs", eventBudgetMicros / 1000.0);
        m.put("LootQuantityCap", loot.quantityCap());
        m.put("LootExtraRollCap", loot.extraRollCap());
        m.put("LootPowerOptIn", loot.powerOptIn());
        m.put("LootApprovedItems", String.join(", ", new java.util.TreeSet<>(loot.approvedItems())));
        m.put("PowerDeclarationsTrusted", powerDeclarationsTrusted);
        m.put("DeedsVanilla", deedsVanilla);
        StringBuilder caps = new StringBuilder();
        new java.util.TreeMap<>(bonusCaps).forEach((k, v) -> caps.append(caps.length() == 0 ? "" : ", ").append(k).append('=').append(v));
        m.put("BonusCaps", caps.toString());
        return m;
    }

    /**
     * Caps by bonus kind: text of {@code kind=cap} pairs separated by commas or spaces, or a JSON object. A cap is a
     * number from 0 to 10; 0 turns the kind off. The loot kinds' caps come from their own settings, so they're left
     * out here with a warning.
     */
    private static Map<String, Double> caps(Map<String, Object> m, String key, StringBuilder warnings) {
        Object v = m.get(key);
        Map<String, Double> out = new LinkedHashMap<>();
        if (v == null) return out;
        Map<String, Object> pairs = new LinkedHashMap<>();
        if (v instanceof String s) {
            for (String x : s.split("[,\\s]+")) {
                if (x.isBlank()) continue;
                int eq = x.indexOf('=');
                if (eq <= 0) {
                    warnings.append(key).append(": ").append(x).append(" isn't kind=cap; left out. ");
                    continue;
                }
                String num = x.substring(eq + 1).trim();
                try {
                    pairs.put(x.substring(0, eq).trim(), Double.parseDouble(num));
                } catch (NumberFormatException e) {
                    pairs.put(x.substring(0, eq).trim(), num);
                }
            }
        } else if (v instanceof Map<?, ?> obj) {
            obj.forEach((k, c) -> pairs.put(String.valueOf(k), c));
        } else {
            warnings.append(key).append(" should be kind=cap pairs separated by commas; using none. ");
            return out;
        }
        pairs.forEach((kind, c) -> {
            if (!kind.matches("^[a-z][a-z0-9_]*:[a-z0-9_./-]+$")) {
                warnings.append(key).append(": ").append(kind).append(" isn't a kind id; left out. ");
            } else if (kind.equals("core:loot_quantity") || kind.equals("core:loot_extra_roll")) {
                warnings.append(key).append(": ").append(kind).append("'s cap is LootQuantityCap or LootExtraRollCap; left out here. ");
            } else if (c instanceof Number n && Double.isFinite(n.doubleValue()) && n.doubleValue() >= 0 && n.doubleValue() <= 10) {
                out.put(kind, n.doubleValue());
            } else {
                warnings.append(key).append(": ").append(kind).append("'s cap should be a number from 0 to 10; left out. ");
            }
        });
        return out;
    }

    /**
     * Item ids: text, separated by commas or spaces, or a JSON list of text. A vanilla item may be written with or
     * without {@code hytale:}.
     */
    private static java.util.Set<String> ids(Map<String, Object> m, String key, StringBuilder warnings) {
        Object v = m.get(key);
        java.util.Set<String> out = new java.util.LinkedHashSet<>();
        if (v == null) return out;
        java.util.List<Object> parts = new java.util.ArrayList<>();
        if (v instanceof String s) {
            for (String x : s.split("[,\\s]+")) if (!x.isBlank()) parts.add(x.trim());
        } else if (v instanceof java.util.List<?> l) {
            parts.addAll(l);
        } else {
            warnings.append(key).append(" should be item ids separated by commas; using none. ");
            return out;
        }
        for (Object x : parts) {
            if (!(x instanceof String id) || id.isBlank()) {
                warnings.append(key).append(" should hold only item ids; ").append(x).append(" is left out. ");
                continue;
            }
            out.add(id.trim());
        }
        return out;
    }

    private static boolean bool(Map<String, Object> m, String key, boolean def, StringBuilder warnings) {
        Object v = m.get(key);
        if (v == null) return def;
        if (v instanceof Boolean b) return b;
        warnings.append(key).append(" should be true or false; using ").append(def).append(". ");
        return def;
    }

    /** A number, whole or not, from min to max. */
    private static double number(Map<String, Object> m, String key, double def, double min, double max, StringBuilder warnings) {
        Object v = m.get(key);
        if (v == null) return def;
        if (v instanceof Number n && Double.isFinite(n.doubleValue()) && n.doubleValue() >= min && n.doubleValue() <= max) return n.doubleValue();
        warnings.append(key).append(" should be a number from ").append(min).append(" to ").append(max).append("; using ").append(def).append(". ");
        return def;
    }

    /** Milliseconds, whole or not, as whole microseconds. */
    private static long micros(Map<String, Object> m, String key, long def, long min, long max, StringBuilder warnings) {
        Object v = m.get(key);
        if (v == null) return def;
        if (v instanceof Number n) {
            long us = Math.round(n.doubleValue() * 1000);
            if (us >= min && us <= max) return us;
        }
        warnings.append(key).append(" should be a number of milliseconds from ").append(min / 1000.0).append(" to ")
            .append(max / 1000.0).append("; using ").append(def / 1000.0).append(". ");
        return def;
    }

    private static int integer(Map<String, Object> m, String key, int def, int min, int max, StringBuilder warnings) {
        Object v = m.get(key);
        if (v == null) return def;
        if (v instanceof Long l && l >= min && l <= max) return l.intValue();
        warnings.append(key).append(" should be a whole number from ").append(min).append(" to ").append(max)
            .append("; using ").append(def).append(". ");
        return def;
    }
}
