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

    private static void usage(List<String> out) {
        out.add("/deck: open the window");
        out.add("/deck run <id>: run one of your macros, a server macro or a preset");
        out.add("/deck confirm: run what's waiting for your confirmation (within 60 seconds)");
        out.add("/deck stop: stop your runs. /deck stop all: everyone's (operators)");
        out.add("/deck list: what you can run, and your runs");
        out.add("/deck reload: read the sidecars, macros and settings again (operators)");
        out.add("/deck alive <player>: fails unless that player is online and alive, so a macro stops there");
        out.add("/deck work: other mods' long jobs. /deck work pause|resume|stop <id>, /deck work stop all <mod> (operators)");
    }

    /** {@code /deck work}: the work slicer's jobs, and pausing, resuming and stopping them. */
    static void work(WorkService work, List<String> args, List<String> out) {
        String sub = args.size() < 2 ? "" : args.get(1).toLowerCase(java.util.Locale.ROOT);
        if (sub.isEmpty()) {
            List<JobInfo> jobs = work.jobs();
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
