package commanddeck.hytale;

import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.command.system.CommandContext;
import com.hypixel.hytale.server.core.command.system.CommandSender;
import com.hypixel.hytale.server.core.command.system.ParseResult;
import com.hypixel.hytale.server.core.command.system.ParserContext;
import com.hypixel.hytale.server.core.command.system.basecommands.AbstractAsyncCommand;
import com.hypixel.hytale.server.core.console.ConsoleSender;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import commanddeck.api.CheckResult;
import commanddeck.api.Presser;
import commanddeck.api.RunItem;
import commanddeck.api.RunListener;
import commanddeck.api.RunRequest;
import commanddeck.api.RunResult;
import commanddeck.api.RunStatus;
import commanddeck.api.StartResult;
import commanddeck.api.StepEvent;
import commanddeck.api.StopPoint;
import commanddeck.command.Preset;
import commanddeck.macro.Macro;
import hledjolf.loader.api.Report;
import hledjolf.work.WorkService;
import hledjolf.work.api.JobHandle;
import hledjolf.work.api.JobInfo;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import commanddeck.window.RunText;

/**
 * {@code /deck}: run a saved macro or preset by id, confirm one that asks first, stop your runs (operators:
 * everyone's), list what you can run, and reload. Works from the console too. The game still checks every
 * command a macro sends, as the player who ran it.
 */
final class DeckCommand extends AbstractAsyncCommand {
    static final String NAME = "deck";
    private static final long CONFIRM_MILLIS = 60_000;
    /** {@code /deck blank}: lines sent, well past any chat window's height. Hytale can't clear chat, only push it up. */
    static final int BLANK_LINES = 100;

    private final CommandDeckPlugin plugin;
    private final Map<String, Waiting> waiting = new ConcurrentHashMap<>();

    /** A run that needs the presser's confirmation: the request and the token from check. */
    private record Waiting(RunRequest request, String token, long until) {}

    /** The line as typed, for the call in progress: the context only has the tokens with escapes removed. */
    private static final ThreadLocal<String> RAW_INPUT = new ThreadLocal<>();

    DeckCommand(CommandDeckPlugin plugin) {
        super(NAME, "CommandDeck: run, stop and list macros. /deck help for more");
        this.plugin = plugin;
        setAllowsExtraArguments(true);
        requireNoPermission();
    }

    @Override
    public CompletableFuture<Void> acceptCall(CommandSender sender, ParserContext parser, ParseResult result) {
        RAW_INPUT.set(parser.getRawInput());
        try {
            return super.acceptCall(sender, parser, result);
        } finally {
            RAW_INPUT.remove();
        }
    }

    @Override
    protected CompletableFuture<Void> executeAsync(CommandContext context) {
        String raw = RAW_INPUT.get();
        List<String> args = words(raw != null ? raw : context.getInputString());
        Presser presser = context.isPlayer() ? new Presser(context.sender().getUuid().toString(), context.sender().getUsername())
            : HytaleGame.console();
        List<String> out = new ArrayList<>();
        try {
            handle(presser, args, out);
        } catch (Refused e) {
            // The game counts a CommandException as the command refusing, which ends a run at this step.
            for (String l : out) context.sendMessage(Message.raw(l));
            throw e;
        } catch (RuntimeException e) {
            plugin.getLogger().atSevere().withCause(e).log("[CommandDeck] /deck failed");
            out.add("/deck failed: " + e.getMessage());
        }
        for (String l : out) context.sendMessage(Message.raw(l));
        return CompletableFuture.completedFuture(null);
    }

    private void handle(Presser presser, List<String> args, List<String> out) {
        String sub = args.isEmpty() ? "" : args.get(0).toLowerCase(java.util.Locale.ROOT);
        switch (sub) {
            case "run":
                if (args.size() != 2) {
                    out.add("Usage: /deck run <macro id>");
                } else {
                    run(presser, new RunRequest(List.of(RunItem.ref(args.get(1))), "deck"), null, out);
                }
                return;
            case "confirm": {
                Waiting w = waiting.remove(presser.id());
                if (w == null || w.until() < System.currentTimeMillis()) {
                    out.add("Nothing is waiting for your confirmation.");
                } else {
                    run(presser, w.request(), w.token(), out);
                }
                return;
            }
            case "stop":
                if (args.size() == 2 && args.get(1).equalsIgnoreCase("all")) {
                    int n = plugin.deck().stopAll(presser);
                    out.add(n < 0 ? "Only operators can stop everyone's runs." : "Asked " + n + " run" + (n == 1 ? "" : "s") + " to stop.");
                } else if (args.size() == 1) {
                    int n = 0;
                    for (RunStatus s : plugin.deck().running(presser)) {
                        if (plugin.deck().stop(s.runId(), presser)) n++;
                    }
                    out.add(n == 0 ? "You have no runs going." : "Asked " + n + " run" + (n == 1 ? "" : "s") + " to stop.");
                } else {
                    out.add("Usage: /deck stop, or /deck stop all");
                }
                return;
            case "list":
                list(presser, out);
                return;
            case "reload":
                if (!plugin.game().isOperator(presser)) {
                    out.add("Only operators can reload CommandDeck.");
                } else {
                    out.add(plugin.reload());
                }
                return;
            case "work":
                if (!plugin.game().isOperator(presser)) {
                    out.add("Only operators can see and stop the server's jobs.");
                } else {
                    work(plugin.work(), args, out);
                }
                return;
            case "blank":
                blank(out);
                return;
            case "events":
                if (!plugin.game().isOperator(presser)) {
                    out.add("Only operators can see the server's events.");
                } else {
                    events(presser, args, out);
                }
                return;
            case "bonus":
                if (!plugin.game().isOperator(presser)) {
                    out.add("Only operators can see players' bonuses.");
                } else {
                    bonus(args, out);
                }
                return;
            case "content":
                if (!plugin.game().isOperator(presser)) {
                    out.add("Only operators can see and reload the server's content.");
                } else {
                    content(args, out);
                }
                return;
            case "alive":
                if (args.size() != 2) {
                    out.add("Usage: /deck alive <player>");
                } else {
                    alive(args.get(1), out);
                }
                return;
            case "":
                openWindow(presser, out);
                return;
            default:
                usage(out);
        }
    }

    private void openWindow(Presser presser, List<String> out) {
        PlayerRef p = HytaleGame.player(presser.id());
        if (p == null) {
            out.add("The window needs a player. From the console:");
            usage(out);
            return;
        }
        if (!plugin.game().mayUse(presser)) {
            out.add("You may not use CommandDeck on this server.");
            return;
        }
        if (!DeckPage.open(p, plugin.windowFor(presser), plugin.getLogger())) out.add("Can't open the window: you aren't in a world.");
    }

    /** The most lines {@code /deck content} says in chat; the log has every problem. */
    static final int CONTENT_LINES = 40;

    /** {@code /deck content}: what the shared loader made of every mod's content. */
    private void content(List<String> args, List<String> out) {
        hledjolf.loader.LoaderService loader = plugin.content();
        if (args.size() == 2 && args.get(1).equalsIgnoreCase("reload")) {
            loader.reload();
            out.add("Reading every mod's content, and the server's in " + plugin.ecosystemDir() + ", again. /deck content says what came of it.");
            return;
        }
        Report r = loader.report();
        if (args.size() == 1) {
            contentSummary(loader, r, out);
        } else if (args.size() <= 3) {
            String format = loader.formats().keySet().stream().filter(f -> f.equalsIgnoreCase(args.get(1))).findFirst().orElse(null);
            if (format == null) out.add("No installed mod reads " + args.get(1) + ". The formats: " + String.join(", ", loader.formats().keySet()));
            else contentOf(r, format, args.size() == 3 ? args.get(2) : null, out);
        } else {
            out.add("Usage: /deck content, /deck content <format> [<mod>], or /deck content reload");
        }
        if (out.size() > CONTENT_LINES) {
            int more = out.size() - CONTENT_LINES + 1;
            out.subList(CONTENT_LINES - 1, out.size()).clear();
            out.add("... and " + more + " more. Name a format and a mod to see less at a time; the server's log has every problem.");
        }
    }

    private static void contentSummary(hledjolf.loader.LoaderService loader, Report r, List<String> out) {
        Map<String, Map<String, Map<Report.Status, Integer>>> by = new java.util.TreeMap<>();
        for (Report.Entry e : r.entries()) {
            by.computeIfAbsent(e.format(), k -> new java.util.TreeMap<>()).computeIfAbsent(e.mod(), k -> new java.util.EnumMap<>(Report.Status.class)).merge(e.status(), 1, Integer::sum);
        }
        loader.formats().forEach((format, owner) -> {
            Map<String, Map<Report.Status, Integer>> mods = by.getOrDefault(format, Map.of());
            out.add(format + " (" + owner + "): " + (mods.isEmpty() ? "no content" : ""));
            mods.forEach((mod, n) -> out.add("  " + mod + ": " + hledjolf.loader.LoaderService.counts(n)));
        });
        for (Report.Waiting w : r.waiting()) out.add(hledjolf.loader.LoaderService.waiting(w));
        out.addAll(hledjolf.loader.LoaderService.lines(new Report(List.of(), r.files(), r.overrides(), r.overruled(), r.warnings(), List.of())));
    }

    private static void contentOf(Report r, String format, String mod, List<String> out) {
        for (Report.Entry e : r.entries()) {
            if (!e.format().equals(format) || (mod != null && !e.mod().equalsIgnoreCase(mod))) continue;
            StringBuilder b = new StringBuilder(e.id()).append(": ").append(e.status());
            if (e.message() != null) b.append(": ").append(e.message());
            else if (!e.dormant().isEmpty()) b.append(": ").append(String.join(", ", e.dormant().stream().map(hledjolf.loader.api.Dormant::id).toList())).append(e.dormant().size() == 1 ? " isn't there" : " aren't there");
            if (e.overridden()) b.append(" (the server's, in ").append(e.file()).append(")");
            out.add(b.toString());
        }
        for (Report.FileProblem p : r.files()) {
            if (format.equals(p.format()) && (mod == null || mod.equalsIgnoreCase(p.mod()))) out.add(p.mod() + ", " + p.file() + ": " + p.message());
        }
        if (out.isEmpty()) out.add("No " + format + (mod == null ? "" : " in " + mod) + ".");
    }

    /** One space per line: an empty message may not show as a line. */
    static void blank(List<String> out) {
        for (int i = 0; i < BLANK_LINES; i++) out.add(" ");
    }

    private static void usage(List<String> out) {
        out.add("/deck: open the window");
        out.add("/deck run <id>: run one of your macros, a server macro or a preset");
        out.add("/deck confirm: run what's waiting for your confirmation (within 60 seconds)");
        out.add("/deck stop: stop your runs. /deck stop all: everyone's (operators)");
        out.add("/deck list: what you can run, and your runs");
        out.add("/deck reload: read the sidecars, macros and settings again (operators)");
        out.add("/deck content: the kits, quests, effects and rules mods ship, and what didn't load. /deck content <format> [<mod>]: each one. /deck content reload: read them again (operators)");
        out.add("/deck blank: lots of blank lines, to push the chat out of view");
        out.add("/deck alive <player>: fails unless that player is online and alive, so a macro stops there");
        out.add("/deck work: other mods' long jobs. /deck work pause|resume|stop <id>, /deck work stop all <mod> (operators)");
        out.add("/deck events: event types, subscriptions and watches. /deck events watch <pattern>|off, /deck events resume <owner> (operators)");
        out.add("/deck bonus <player> <kind> [key=value ...]: a player's bonus now, with every contribution; /deck bonus kinds (operators)");
    }

    /** Operators' {@code /deck events watch}, by presser id: one each. */
    private static final Map<String, hledjolf.events.api.Subscription> TAPS = new java.util.concurrent.ConcurrentHashMap<>();

    /** A player left: their {@code /deck events watch} ends. */
    static void stopWatching(String presserId) {
        hledjolf.events.api.Subscription s = TAPS.remove(presserId);
        if (s != null) s.cancel();
    }

    /** {@code /deck events}: types, subscriptions and watches; {@code watch <pattern>|off}; {@code resume <owner>}. */
    private void events(Presser presser, List<String> args, List<String> out) {
        HytaleEvents ev = plugin.events();
        if (ev == null) {
            out.add("The event bus isn't running.");
            return;
        }
        hledjolf.events.EventBus bus = ev.bus;
        String sub = args.size() < 2 ? "" : args.get(1).toLowerCase(java.util.Locale.ROOT);
        if (sub.equals("watch")) {
            if (args.size() != 3) {
                out.add("Usage: /deck events watch <pattern>, or /deck events watch off");
                return;
            }
            stopWatching(presser.id());
            if (args.get(2).equalsIgnoreCase("off")) {
                out.add("Stopped watching events.");
                return;
            }
            hledjolf.events.api.Subscription s = bus.tap("operator/" + presser.id(), args.get(2), e -> {
                String json = e.payloadJson();
                if (json.length() > 300) json = json.substring(0, 300) + "...";
                tell(presser, "[event #" + e.id() + "] " + e.type() + (e.world() == null ? "" : " in " + e.world()) + " from " + e.emitter()
                    + (e.owner() == null ? "" : " for " + e.owner()) + ": " + json);
            });
            if (!s.ok()) {
                out.add(s.message());
                return;
            }
            TAPS.put(presser.id(), s);
            out.add("Watching " + args.get(2) + ". /deck events watch off to stop.");
            return;
        }
        if (sub.equals("resume")) {
            if (args.size() != 3) {
                out.add("Usage: /deck events resume <owner>");
                return;
            }
            int n = bus.resume(args.get(2));
            out.add(n == 0 ? "No suspended subscriber of " + args.get(2) + "." : "Resumed " + n + " subscriber" + (n == 1 ? "" : "s") + " of " + args.get(2) + ".");
            return;
        }
        if (!sub.isEmpty()) {
            out.add("Usage: /deck events, /deck events watch <pattern>|off, or /deck events resume <owner>");
            return;
        }
        List<hledjolf.events.api.EventTypeInfo> types = bus.types();
        out.add(types.size() + " event types:");
        for (hledjolf.events.api.EventTypeInfo t : types) out.add("  " + t.type() + " (" + t.owner() + "): " + t.delivered() + " delivered");
        List<hledjolf.events.EventBus.SubscriptionInfo> subs = bus.subscriptions();
        out.add(subs.size() + " subscriptions" + (subs.isEmpty() ? "." : ", slowest first:"));
        int shown = 0;
        for (hledjolf.events.EventBus.SubscriptionInfo x : subs) {
            if (shown++ == 20) {
                out.add("  ... and " + (subs.size() - 20) + " more");
                break;
            }
            out.add("  " + x.owner() + ": " + x.pattern() + ", " + x.calls() + " calls, slowest " + ms(x.slowestMicros())
                + (x.suspended() ? ", SUSPENDED (/deck events resume " + x.owner() + ")" : "") + (x.waitingForType() ? ", waiting for a type" : ""));
        }
        hledjolf.conditions.Watches w = plugin.watches();
        if (w == null) return;
        Map<String, int[]> byOwner = new java.util.TreeMap<>();
        Map<String, Long> oldest = new java.util.HashMap<>();
        for (hledjolf.conditions.Watches.WatchInfo i : w.list()) {
            int[] c = byOwner.computeIfAbsent(i.owner(), k -> new int[2]);
            c[i.kind().equals("near") ? 0 : 1]++;
            oldest.merge(i.owner(), i.ageMicros(), Math::max);
        }
        out.add(byOwner.isEmpty() ? "No watches." : "Watches by owner:");
        byOwner.forEach((o, c) -> out.add("  " + o + ": " + c[0] + " near, " + c[1] + " block, oldest " + oldest.get(o) / 60_000_000L + " min"));
        long[] idx = w.indexSize();
        out.add("Block index: " + idx[1] + " entries, " + idx[0] / 1024 + " KB; last full check " + ms(w.lastPassMicros()) + ".");
    }

    /** The worker threads' state, when there's something to say: replaced or stopped ({@code work.md} 1.1). */
    static String workers(WorkService work) {
        int replaced = work.workersReplaced();
        if (!work.workersAvailable() && replaced > 0) {
            return "Worker threads are stopped until the server restarts: they died too often (" + replaced + " replaced first).";
        }
        if (replaced > 0) return "Worker threads replaced since start: " + replaced + " (see the log for why).";
        return null;
    }

    /** {@code /deck work}: the work slicer's jobs, and pausing, resuming and stopping them. */
    static void work(WorkService work, List<String> args, List<String> out) {
        String sub = args.size() < 2 ? "" : args.get(1).toLowerCase(java.util.Locale.ROOT);
        if (sub.isEmpty()) {
            List<JobInfo> jobs = work.jobs();
            String workers = workers(work);
            if (workers != null) out.add(workers);
            if (jobs.isEmpty()) {
                out.add("No jobs.");
                return;
            }
            out.add(jobs.size() + " job" + (jobs.size() == 1 ? "" : "s") + ":");
            for (JobInfo j : jobs) {
                StringBuilder b = new StringBuilder();
                b.append('#').append(j.id()).append(' ').append(j.owner()).append(": ").append(j.name())
                    .append(" (").append(j.priority().name().toLowerCase(java.util.Locale.ROOT)).append(", ")
                    .append(j.state().name().toLowerCase(java.util.Locale.ROOT)).append(", ").append(j.world()).append(')');
                if (j.progressDone() > 0 || j.progressTotal() > 0) {
                    b.append(", ").append(j.progressDone()).append(j.progressTotal() >= 0 ? " of " + j.progressTotal() : "");
                }
                b.append(", ").append(ms(j.microsUsed())).append(" used, ").append(ms(j.microsRecent())).append(" in the last 100 ticks")
                    .append(", longest step ").append(ms(j.longestStepMicros()));
                if (j.microsWorker() > 0) b.append(", ").append(ms(j.microsWorker())).append(" on worker threads");
                if (j.overruns() > 0) b.append(", ").append(j.overruns()).append(" step").append(j.overruns() == 1 ? "" : "s").append(" overran by 0.2 ms or more");
                if (j.debtMicros() > 0) b.append(", sitting out ").append(ms(j.debtMicros())).append(" of overrun");
                out.add(b.toString());
            }
            return;
        }
        if (sub.equals("stop") && args.size() == 4 && args.get(2).equalsIgnoreCase("all")) {
            int n = work.stopAll(args.get(3), "stopped by an operator");
            out.add(n == 0 ? args.get(3) + " has no jobs." : "Stopping " + n + " job" + (n == 1 ? "" : "s") + " of " + args.get(3) + ".");
            return;
        }
        if (args.size() != 3 || !(sub.equals("pause") || sub.equals("resume") || sub.equals("stop"))) {
            out.add("Usage: /deck work, /deck work pause|resume|stop <id>, or /deck work stop all <mod>");
            return;
        }
        String id = args.get(2).startsWith("#") ? args.get(2).substring(1) : args.get(2);
        JobHandle h = work.find(id);
        if (h == null) {
            out.add("There's no job #" + id + ".");
            return;
        }
        switch (sub) {
            case "pause" -> h.pause();
            case "resume" -> h.resume();
            default -> work.stop(id, "stopped by an operator");
        }
        out.add((sub.equals("stop") ? "Stopping" : sub.equals("pause") ? "Pausing" : "Resuming") + " job #" + id + " before its next step.");
    }

    private static String ms(long micros) {
        return micros < 10_000 ? (micros / 10) / 100.0 + " ms" : micros / 1000 + " ms";
    }

    /**
     * {@code /deck bonus <player> <kind> [key=value ...]}: the answer as it is now, every contribution, whether it
     * counted, the sum, the curve and the value (bonus.md, "Operators"); {@code /deck bonus kinds}: every kind. A value
     * may list several, separated by commas ({@code verb=browse,search}).
     */
    private void bonus(List<String> args, List<String> out) {
        hledjolf.bonus.BonusService b = plugin.bonuses();
        if (b == null) {
            out.add("The bonuses aren't running.");
            return;
        }
        if (args.size() == 2 && args.get(1).equalsIgnoreCase("kinds")) {
            var kinds = b.kinds();
            if (kinds.isEmpty()) out.add("No bonus kinds are registered.");
            kinds.forEach((id, e) -> {
                hledjolf.bonus.api.KindSpec k = e.getValue();
                out.add(id + " (" + e.getKey() + "): cap " + num(b.capOf(id, k)) + ", " + k.curve() + ", floor " + num(k.floor())
                    + (k.description().isEmpty() ? "" : ". " + k.description()));
                if (!k.scopeKeys().isEmpty()) out.add("  facts: " + String.join(", ", k.scopeKeys().keySet()));
            });
            return;
        }
        if (args.size() < 3) {
            out.add("Usage: /deck bonus <player> <kind> [key=value ...], or /deck bonus kinds");
            return;
        }
        String kind = args.get(2);
        Map<String, List<String>> facts = new java.util.LinkedHashMap<>();
        for (String a : args.subList(3, args.size())) {
            int eq = a.indexOf('=');
            if (eq <= 0 || eq == a.length() - 1) {
                out.add("Facts are key=value (or key=a,b): " + a + " isn't one.");
                return;
            }
            facts.put(a.substring(0, eq), List.of(a.substring(eq + 1).split(",")));
        }
        PlayerRef p = HytaleFacts.player(args.get(1));
        if (p == null) {
            out.add(args.get(1) + " isn't online.");
            return;
        }
        com.hypixel.hytale.server.core.universe.world.World w = HytaleFacts.worldOf(p);
        if (w == null) {
            out.add("Can't tell which world " + p.getUsername() + " is in.");
            return;
        }
        String actor = p.getUuid().toString();
        java.util.function.Supplier<List<String>> ask = () -> {
            List<String> lines = new ArrayList<>();
            double[] at = new HytaleFacts().position(actor);
            hledjolf.conditions.api.BlockPos pos = at == null ? null
                : new hledjolf.conditions.api.BlockPos((int) Math.floor(at[0]), (int) Math.floor(at[1]), (int) Math.floor(at[2]));
            hledjolf.bonus.api.Answer ans = b.bonus(kind, actor, facts, w.getName(), pos);
            hledjolf.bonus.api.KindSpec spec = b.kind(kind);
            Map<String, Double> lootRules = plugin.lootService() == null ? Map.of() : plugin.lootService().scaleRulesFor(kind, actor, facts, w.getName(), pos);
            if (spec == null) {
                lines.add(kind + ": 0 (" + ans.reason() + "; nobody has registered it yet)");
            } else if (lootRules.isEmpty()) {
                lines.add(kind + " for " + p.getUsername() + ": " + signed(ans.value()) + " (sum " + signed(ans.sum()) + ", cap " + num(b.capOf(kind, spec))
                    + ", " + spec.curve() + ")" + (ans.reason() == null ? "" : ", " + ans.reason()) + (ans.partial() ? ", partial: ran out of time" : ""));
            } else {
                double sum = Math.max(spec.floor(), ans.sum() + lootRules.values().stream().mapToDouble(Double::doubleValue).sum());
                lines.add(kind + " for " + p.getUsername() + ": " + signed(hledjolf.bonus.BonusService.curve(sum, b.capOf(kind, spec), spec.curve()))
                    + " (sum " + signed(sum) + " with loot's own scale rules, cap " + num(b.capOf(kind, spec)) + ", " + spec.curve() + ")"
                    + (ans.partial() ? ", partial: ran out of time" : ""));
            }
            lootRules.forEach((key, v) -> lines.add("  " + key + ": " + signed(v) + ", loot scale rule, counted"));
            for (hledjolf.bonus.api.Answer.Contribution c : ans.contributions()) {
                lines.add("  " + c.owner() + "/" + c.name() + ": " + signed(c.value()) + ", " + (c.provider() ? "provider" : "rule")
                    + (c.group() == null ? "" : ", group " + c.group()) + (c.counted() ? ", counted" : ", not counted (a larger one in its group)"));
            }
            if (ans.contributions().isEmpty() && lootRules.isEmpty()) lines.add("  Nothing adds to it for these facts.");
            if (!ans.fingerprint().isEmpty()) lines.add("  fingerprint " + ans.fingerprint());
            return lines;
        };
        if (w.isInThread()) {
            out.addAll(ask.get());
            return;
        }
        CompletableFuture<List<String>> got = new CompletableFuture<>();
        w.execute(() -> {
            try {
                got.complete(ask.get());
            } catch (Throwable e) {
                got.completeExceptionally(e);
            }
        });
        try {
            out.addAll(got.get(2, java.util.concurrent.TimeUnit.SECONDS));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            out.add("Interrupted.");
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException e) {
            out.add("Couldn't ask on " + p.getUsername() + "'s world: " + e);
        }
    }

    private static String num(double v) {
        return String.format(java.util.Locale.ROOT, "%.3f", v).replaceAll("0+$", "").replaceAll("\\.$", "");
    }

    private static String signed(double v) {
        return (v >= 0 ? "+" : "") + num(v);
    }

    /**
     * {@code /deck alive <player>}: says so if the player is online and alive, and otherwise fails as a command
     * refusing, so a macro such as the {@code heal} preset stops before it touches a dead or absent player.
     */
    private static void alive(String who, List<String> out) {
        PlayerRef p = HytaleFacts.player(who);
        if (p == null) throw new Refused(who + " isn't online");
        Boolean alive = HytaleGame.alive(p);
        if (alive == null) throw new Refused("Can't tell whether " + p.getUsername() + " is alive");
        if (!alive) throw new Refused(p.getUsername() + " is dead");
        out.add(p.getUsername() + " is alive");
    }

    /**
     * A refusal from {@code /deck alive} or {@code /deck run}: the command fails, so a run or a playtest step that
     * sent it sees a failure rather than a chat line.
     */
    static final class Refused extends com.hypixel.hytale.server.core.command.system.exceptions.CommandException {
        private static final long serialVersionUID = 1L;
        private final String text;

        Refused(String text) {
            this.text = text;
        }

        @Override
        public String getMessage() {
            return text;
        }

        @Override
        public void sendTranslatedMessage(com.hypixel.hytale.server.core.command.system.CommandSender sender) {
            sender.sendMessage(Message.raw(text));
        }
    }

    private void run(Presser presser, RunRequest request, String token, List<String> out) {
        if (token == null) {
            CheckResult c = plugin.deck().check(presser, request);
            if (!c.ok()) {
                throw new Refused("Can't run that: " + c.refusal().message());
            }
            if (c.needsConfirmation()) {
                waiting.put(presser.id(), new Waiting(request, c.confirmToken(), System.currentTimeMillis() + CONFIRM_MILLIS));
                out.add(c.confirmPrompt() + " Type /deck confirm within 60 seconds to run it.");
                return;
            }
        }
        StartResult s = plugin.deck().start(presser, request, new Reporter(presser), token);
        if (!s.started()) {
            throw new Refused("Can't run that: " + s.refusal().message());
        }
        out.add("Started run " + s.runId() + ".");
    }

    private void list(Presser presser, List<String> out) {
        List<String> mine = new ArrayList<>();
        // As in the window: your own macros that need a permission you lack are marked with it (you can only
        // delete them); anything else that needs one is left out.
        for (Macro m : plugin.macros().player(presser.id())) {
            boolean held = plugin.deck().holds(presser, m.permission());
            mine.add(m.id() + " (" + m.name() + (held ? "" : ", needs " + m.permission()) + ")");
        }
        List<String> server = new ArrayList<>();
        for (Macro m : plugin.macros().server()) {
            if (plugin.deck().holds(presser, m.permission())) server.add(m.id() + " (" + m.name() + ")");
        }
        List<String> presets = new ArrayList<>();
        if (plugin.catalog() != null) {
            for (Map.Entry<String, Preset> e : plugin.catalog().presets().entrySet()) {
                if (!plugin.deck().holds(presser, e.getValue().permission())) continue;
                presets.add(e.getValue().id() + " (" + e.getValue().name() + ", from " + e.getKey().substring(0, e.getKey().lastIndexOf('/')) + ")");
            }
        }
        out.add("Your macros: " + (mine.isEmpty() ? "none" : String.join(", ", mine)));
        out.add("Server macros: " + (server.isEmpty() ? "none" : String.join(", ", server)));
        out.add("Presets: " + (presets.isEmpty() ? "none" : String.join(", ", presets)));
        List<RunStatus> runs = plugin.deck().running(presser);
        if (runs.isEmpty()) {
            out.add("You have no runs going.");
        } else {
            for (RunStatus r : runs) {
                out.add(RunText.line(r));
            }
        }
    }

    private static List<String> words(String raw) {
        List<String> out = new ArrayList<>();
        for (String w : raw.trim().split("[ \t]+")) {
            if (!w.isEmpty()) out.add(w);
        }
        if (!out.isEmpty() && out.get(0).replace("/", "").equalsIgnoreCase(NAME)) out.remove(0);
        return out;
    }

    /** Tells the presser how a {@code /deck run} ended. Runs on the tick thread, so it only sends a message. */
    static final class Reporter implements RunListener {
        private final Presser presser;

        Reporter(Presser presser) {
            this.presser = presser;
        }

        @Override
        public void onStep(StepEvent step) {}

        @Override
        public void onFinish(RunResult r) {
            StringBuilder b = new StringBuilder("Run ").append(r.runId()).append(' ').append(r.end().name().toLowerCase())
                .append(" after ").append(r.stepsCompleted()).append(" step").append(r.stepsCompleted() == 1 ? "" : "s");
            StopPoint p = r.stoppedAt();
            if (p != null) {
                b.append("; stopped at ").append(p.path());
                if (p.iterations() > 0) b.append(", iteration ").append(p.iteration()).append(" of ").append(p.iterations());
                if (p.nextLine() != null) b.append("; next would have been ").append(p.nextLine());
            }
            if (r.message() != null) b.append(". ").append(r.message());
            tell(presser, b.toString());
        }
    }

    static void tell(Presser presser, String text) {
        if (HytaleGame.isConsole(presser.id())) {
            ConsoleSender.INSTANCE.sendMessage(Message.raw(text));
            return;
        }
        PlayerRef p = HytaleGame.player(presser.id());
        if (p != null) p.sendMessage(Message.raw(text));
    }
}
