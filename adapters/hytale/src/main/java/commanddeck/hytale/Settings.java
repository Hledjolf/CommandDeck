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
        return warnings.length() == 0 ? null : warnings.toString().trim();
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
        return m;
    }

    private static boolean bool(Map<String, Object> m, String key, boolean def, StringBuilder warnings) {
        Object v = m.get(key);
        if (v == null) return def;
        if (v instanceof Boolean b) return b;
        warnings.append(key).append(" should be true or false; using ").append(def).append(". ");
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
