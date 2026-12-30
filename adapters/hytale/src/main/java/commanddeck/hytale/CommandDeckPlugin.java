package commanddeck.hytale;

import com.hypixel.hytale.server.core.HytaleServer;
import com.hypixel.hytale.server.core.command.system.CommandSender;
import com.hypixel.hytale.server.core.console.ConsoleSender;
import com.hypixel.hytale.server.core.asset.LoadAssetEvent;
import com.hypixel.hytale.server.core.event.events.BootEvent;
import com.hypixel.hytale.server.core.event.events.player.PlayerDisconnectEvent;
import com.hypixel.hytale.server.core.universe.world.events.RemoveWorldEvent;
import com.hypixel.hytale.server.core.permissions.PermissionsModule;
import com.hypixel.hytale.server.core.plugin.JavaPlugin;
import com.hypixel.hytale.server.core.plugin.JavaPluginInit;
import com.hypixel.hytale.server.core.util.thread.TickingThread;
import com.hypixel.hytale.server.core.Constants;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.Universe;
import commanddeck.api.CommandDeckApi;
import commanddeck.jvm.FileMacros;
import commanddeck.jvm.FilePrefs;
import commanddeck.jvm.HostLog;
import commanddeck.jvm.LockedDeck;
import commanddeck.jvm.RunsFile;
import commanddeck.api.Deck;
import commanddeck.api.Presser;
import commanddeck.api.RunListener;
import commanddeck.command.ArgType;
import commanddeck.command.CommandCatalog;
import commanddeck.deck.MacroLookup;
import commanddeck.command.CommandInfo;
import commanddeck.command.Level;
import commanddeck.command.Sidecars;
import commanddeck.deck.DeckService;
import commanddeck.hytale.window.DeckWindow;
import commanddeck.window.LocalSession;
import commanddeck.window.MacroShelf;
import commanddeck.window.Prefs;
import commanddeck.macro.Limits;
import commanddeck.macro.Problem;
import commanddeck.run.RunLog;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * CommandDeck for Hytale: an in-game command browser and macro builder. Wires the Hytale side (the command
 * registry, players, the tick) to the game-agnostic deck. The deck is published for other mods at setup; the
 * command list is read at boot, once every mod has registered its commands, and again on {@code /deck reload}.
 */
public final class CommandDeckPlugin extends JavaPlugin {
    private static volatile CommandDeckPlugin instance;

    private Settings settings;
    private FilePrefs prefs;
    private FileMacros macros;
    private HytaleAssets assets;
    private HytaleGame game;
    /** The shared condition library this process hosts, and its port for macros' loops. */
    private hledjolf.conditions.Library conditionLibrary;
    private HytaleConditions conditions;
    /** The shared work slicer this process hosts. */
    private HytaleWork work;
    /** Since 1.4: the event bus and the near and block watches. */
    private HytaleEvents events;
    private hledjolf.conditions.Watches watches;
    private hledjolf.power.PowerService power;
    /** Since 1.4.1: the loot rules and their hooks. */
    private HytaleLoot loot;
    private hledjolf.bonus.BonusService bonuses;
    /** Since 1.4.2: the shared content loader, and CommandDeck's own content. */
    private HytaleContent content;
    /** True while {@link #reload} reads everything, so a change of sidecars alone needn't rebuild the command list too. */
    private volatile boolean reloading;
    private LockedDeck deck;
    private volatile CommandCatalog catalog;
    private volatile HytaleCommands commands;
    private volatile ScheduledFuture<?> ticker;
    /** Each player's window, kept while they are online so closing it loses nothing (an unsaved macro included). */
    private final Map<String, DeckWindow> windows = new ConcurrentHashMap<>();
    private long tick;

    /** The plugin's log, for the shared files and sidecars. */
    private HostLog hostLog;

    public CommandDeckPlugin(JavaPluginInit init) {
        super(init);
    }

    @Override
    protected void setup() {
        Path data = getDataDirectory();
        settings = new Settings();
        String problem = settings.load(data.resolve("config.json"));
        if (problem != null) getLogger().atWarning().log("[CommandDeck] %s", problem);
        String carried = settings.carryOver(data.resolve("config.json"));
        if (carried != null) getLogger().atInfo().log("[CommandDeck] %s", carried);
        hostLog = new HostLog() {
            @Override
            public void info(String message) {
                getLogger().atInfo().log("%s", message);
            }

            @Override
            public void warn(String message) {
                getLogger().atWarning().log("%s", message);
            }
        };
        macros = new FileMacros(data, hostLog, () -> settings.limits());
        prefs = new FilePrefs(data, hostLog);
        assets = new HytaleAssets(getLogger());
        game = new HytaleGame(settings, () -> catalog, () -> commands, new HytaleEscaper.Shapes() {
            @Override
            public int tokens(String command, int form, String arg) {
                HytaleCommands c = commands;
                HytaleCommands.Shape s = c == null ? null : c.shape(command, form, arg);
                return s == null ? 0 : s.tokens();
            }

            @Override
            public boolean isList(String command, int form, String arg) {
                HytaleCommands c = commands;
                HytaleCommands.Shape s = c == null ? null : c.shape(command, form, arg);
                return s != null && s.list();
            }
        }, getLogger());
        RunLog runLog = new RunLog(new RunsFile(data.resolve("runs.log"), hostLog));
        macros.usePresets(() -> catalog);
        // The condition library is up from CommandDeck's setup on, so other mods can register in theirs.
        conditionLibrary = new hledjolf.conditions.Library(new HytaleFacts(), m -> getLogger().atWarning().log("[Conditions] %s", m),
            System::nanoTime, () -> settings.conditionBudgetMs());
        if (!hledjolf.conditions.api.Installed.install(conditionLibrary)) {
            getLogger().atWarning().log("[CommandDeck] Another condition library is already installed; loops use their own");
        }
        conditions = new HytaleConditions(conditionLibrary);
        getLogger().atInfo().log("[CommandDeck] conditions: %s", HytaleOwnTypes.register(conditionLibrary));
        // The work slicer too: one scheduler per world, ticked from inside each world's tick.
        work = new HytaleWork(getLogger());
        if (!hledjolf.work.api.Installed.install(work.service)) {
            getLogger().atWarning().log("[CommandDeck] Another work slicer is already installed");
        }
        getEntityStoreRegistry().registerSystem(new HytaleWork.Ticker(work.service, getLogger()));
        // The event bus (1.4): delivered last in each world's tick. Then the watches and the block index, as jobs.
        HytaleFacts blockFacts = new HytaleFacts();
        events = new HytaleEvents(conditionLibrary, blockFacts, getLogger());
        if (!hledjolf.events.api.Installed.install(events.bus)) {
            getLogger().atWarning().log("[CommandDeck] Another event bus is already installed");
        }
        getChunkStoreRegistry().registerSystem(new HytaleEvents.Deliver(events.bus, getLogger()));
        watches = conditionLibrary.startWatches(work.service, HytaleEvents.SELF, events.emitter(), settings.watchLimits());
        // And the power ratings: the scale's tables are in the jar, so they're ready before the assets load.
        hledjolf.power.HytaleTable powerTable = hledjolf.power.HytaleTable.load();
        power = new hledjolf.power.PowerService(powerTable, new HytalePower(new HytaleFacts()));
        if (!hledjolf.power.api.Installed.install(power)) {
            getLogger().atWarning().log("[CommandDeck] Other power ratings are already installed");
        }
        getLogger().atInfo().log("[CommandDeck] power ratings: scale %s, %d vanilla items (stats from Hytale %s)",
            powerTable.scaleVersion(), powerTable.items().size(), powerTable.itemsFrom());
        // The bonuses (1.4.1, bonus.md): up from setup, so other mods register kinds, rules and providers in theirs. A
        // question has 1 ms; a provider a condition evaluator's budget.
        HytaleFacts bonusFacts = new HytaleFacts();
        HytaleEvents bonusEvents = events;
        hledjolf.bonus.BonusService.Host bonusHost = new hledjolf.bonus.BonusService.Host() {
            @Override
            public Boolean onWorldThread(String world) {
                return bonusFacts.onWorldThread(world);
            }

            @Override
            public String caller() {
                return bonusEvents == null ? null : bonusEvents.callerMod();
            }
        };
        bonuses = new hledjolf.bonus.BonusService(conditionLibrary, bonusHost, this::bonusCaps, m -> getLogger().atInfo().log("[Bonus] %s", m), null,
            1000, settings.conditionBudgetMs() * 1000L);
        if (!hledjolf.bonus.api.Installed.install(bonuses)) {
            getLogger().atWarning().log("[CommandDeck] Other bonuses are already installed");
        }
        // The loot rules (1.4.1): up from setup, so other mods register in theirs; the game's lists are read at boot.
        loot = new HytaleLoot(conditionLibrary, power, () -> settings.loot(), () -> settings.deedsVanilla(), events, getLogger());
        if (!hledjolf.loot.api.Installed.install(loot.service)) {
            getLogger().atWarning().log("[CommandDeck] Other loot rules are already installed");
        }
        // The scale runs on the bonuses: their kinds core:loot_quantity and core:loot_extra_roll.
        loot.service.useBonuses(bonuses, HytaleEvents.SELF);
        loot.register(this);
        // The content loader (1.4.2): up from setup, so engines register their formats in theirs. Its load is once the assets are in
        // and before any world is; formats that make assets get their content before the assets load. Worlds load before a
        // mod's start(), so this can't wait for it (measured 2026-12-03).
        content = new HytaleContent(data, power, getLogger(), this::sidecarsChanged);
        if (!hledjolf.loader.api.Installed.install(content.service)) {
            getLogger().atWarning().log("[CommandDeck] Another content loader is already installed");
        }
        content.registerOwn(loot.service, bonuses, power, () -> loot.tellNames(false));
        getEventRegistry().register((short) -128, LoadAssetEvent.class, e -> content.service.beforeAssets());
        getEventRegistry().register((short) 127, LoadAssetEvent.class, e -> {
            // Content is held to the power ratings, so the items are rated first.
            ratePower();
            content.service.ready();
            content.judgeAgainIfPowerChanged();
        });
        game.useConditions(conditions);
        macros.useConditions(() -> conditions);
        deck = new LockedDeck(new DeckService(game, macros, () -> catalog, runLog, System::currentTimeMillis));
        applySettings();
        CommandDeckApi.publish(deck);
        instance = this;

        PermissionsModule.registerPermission(HytaleGame.USE);
        PermissionsModule.registerPermission(HytaleGame.MACROS_EDIT);
        PermissionsModule.registerPermission(HytaleGame.RUN_OTHERS);
        PermissionsModule.registerPermission(HytaleGame.OPERATOR);
        PermissionsModule.registerPermission(HytaleGame.HEAL);
        getCommandRegistry().registerCommand(new DeckCommand(this));
        getEventRegistry().register(BootEvent.class, e -> boot());
        getEventRegistry().register(PlayerDisconnectEvent.class, e -> {
            String id = e.getPlayerRef().getUuid().toString();
            windows.remove(id);
            work.service.playerLeft(id);
            if (watches != null) watches.subjectLeft(id, "disconnected");
            DeckCommand.stopWatching(id);
        });
        getEventRegistry().registerGlobal(com.hypixel.hytale.server.core.event.events.player.DrainPlayerFromWorldEvent.class, e -> {
            // Leaving a world for another: near watches there say so at once (their check would find it too).
            com.hypixel.hytale.server.core.entity.UUIDComponent u = e.getHolder().getComponent(com.hypixel.hytale.server.core.entity.UUIDComponent.getComponentType());
            if (u != null && watches != null) {
                String id = u.getUuid().toString();
                com.hypixel.hytale.server.core.universe.world.World from = e.getSourceWorld();
                if (from != null) from.execute(() -> watches.subjectLeft(id, "left_world"));
            }
        });
        getEventRegistry().registerGlobal(RemoveWorldEvent.class, e -> {
            work.service.worldClosed(e.getWorld().getName());
            events.bus.worldClosed(e.getWorld().getName());
        });
    }

    private synchronized void boot() {
        HytaleSink.watchMessages();
        // Again, now that every mod has started: some add items, or finish theirs, after the assets are in.
        ratePower();
        try {
            getLogger().atInfo().log("[CommandDeck] conditions: %s", conditions.seed(conditionLibrary));
        } catch (RuntimeException e) {
            getLogger().atWarning().withCause(e).log("[CommandDeck] Couldn't read the game's weathers, fluids and items for conditions");
        }
        try {
            java.util.List<hledjolf.conditions.api.RegistryEntry> tags = HytaleBlocks.tags();
            conditionLibrary.registerEntries("block_tag", tags, HytaleConditions.OWNER);
            getLogger().atInfo().log("[CommandDeck] blocks: %d block types in Hytale's groups and categories (block_tag)", tags.size());
        } catch (RuntimeException e) {
            getLogger().atWarning().withCause(e).log("[CommandDeck] Couldn't read the game's block groups for block_tag");
        }
        // The vanilla deeds' kind (loot.md, "Vanilla deeds").
        conditionLibrary.registerEntries("deed_kind", List.of(new hledjolf.conditions.api.RegistryEntry(HytaleLoot.KILL, List.of("core:kill"))),
            HytaleConditions.OWNER);
        String loaded = load();
        long stepNanos = 1_000_000_000L / TickingThread.TPS;
        // The server's scheduler (Hytale 0.8.1): a pool of threads, so a task may run beside another; a fixed-rate one never beside itself.
        if (ticker == null) ticker = HytaleServer.get().getTaskScheduler().scheduleAtFixedRate(this::tick, stepNanos, stepNanos, TimeUnit.NANOSECONDS);
        getLogger().atInfo().log("[CommandDeck] ready (API %s): %s", Deck.API_VERSION, loaded);
    }

    @Override
    protected synchronized void shutdown() {
        if (work != null) work.service.shutdown();
        if (ticker != null) ticker.cancel(false);
        ticker = null;
        windows.clear();
        HytaleSink.stopWatching();
        if (CommandDeckApi.get() == deck) CommandDeckApi.publish(null);
        if (instance == this) instance = null;
    }

    private void tick() {
        try {
            deck.tick(++tick, System.currentTimeMillis());
        } catch (Throwable t) {
            // An exception would cancel the scheduled task and stop every run for good.
            getLogger().atSevere().withCause(t).log("[CommandDeck] tick %d failed", tick);
        }
    }

    /** Whether this start's vanilla mismatches have been listed in the log. */
    private boolean powerListed;

    /**
     * Rates every installed item from the game's registry, and holds the vanilla ones to the scale's table: a vanilla
     * item whose rating differs is logged once per start, and uses the table's points where the table has them. Once the
     * assets are in, for the content loader, and again at boot. Kept until the next start or reload.
     */
    private void ratePower() {
        try {
            long start = System.nanoTime();
            List<hledjolf.power.ItemStats> items = HytaleItemStats.read(m -> getLogger().atWarning().log("[CommandDeck] power: %s", m));
            long read = System.nanoTime();
            hledjolf.power.HytaleItems.Pass pass = power.rateRegistry(items);
            long ms = (System.nanoTime() - start) / 1_000_000;
            int noTablePoints = 0;
            for (hledjolf.power.HytaleItems.Mismatch m : pass.mismatches()) {
                if (!m.tableUsed()) noTablePoints++;
                // Each item once per start: a reload rates the same items again, and its summary line says how many.
                if (!powerListed) getLogger().atInfo().log("[CommandDeck] power: %s (%s) rates %s at run time, the table %s (%s): %s",
                    m.id(), m.kind(), points(m.runTime()), points(m.table()), m.why(), m.tableUsed() ? "the table's used" : "the run-time rating stands");
            }
            for (hledjolf.power.HytaleItems.Rated r : pass.declaredDiffering()) {
                // A declaration stands; where the method rates the item otherwise, it's said once per start.
                if (!powerListed) getLogger().atInfo().log("[CommandDeck] power: %s is rated as its mod declares (points %s, zone %s); the method would say %s",
                    r.stats().id(), points(r.rating().points()), r.rating().zone(), points(r.fresh().points()));
            }
            for (hledjolf.power.HytaleItems.Rated r : pass.items().values()) {
                // A mod's item whose stats the method can't grade is unrated; it's named once per start, so its mod can be
                // found. The game's own (a debug chestpiece that takes no damage) are unrated in the table too: not named.
                String why = r.fresh() != null ? r.fresh().reason() : r.rating().reason();
                if (!powerListed && !r.stats().vanilla() && why != null && why.startsWith(hledjolf.power.HytaleItems.UNGRADABLE))
                    getLogger().atWarning().log("[CommandDeck] power: %s is unrated: %s", r.stats().id(), why);
            }
            // Armor rated without some of its stats: the first five named once per start, then how many.
            List<String> partial = new ArrayList<>();
            for (hledjolf.power.HytaleItems.Rated r : pass.items().values()) {
                String why = r.rating().reason();
                if (why != null && why.startsWith(hledjolf.power.HytaleItems.PARTIAL))
                    partial.add(r.stats().id() + " (" + why.substring(hledjolf.power.HytaleItems.PARTIAL.length()).replace(",", ", ") + ")");
            }
            if (!powerListed && !partial.isEmpty()) {
                java.util.Collections.sort(partial);
                getLogger().atInfo().log("[CommandDeck] power: %d armor pieces are rated from Health and Physical only; they also change: %s%s",
                    partial.size(), String.join("; ", partial.subList(0, Math.min(5, partial.size()))),
                    partial.size() > 5 ? "; and " + (partial.size() - 5) + " more" : "");
            }
            powerListed = true;
            getLogger().atInfo().log("[CommandDeck] power ratings: %d items rated in %d ms (reading %d ms; %d vanilla, %d mod, %d vanilla not in the"
                    + " table); %d vanilla mismatches, %d of them items the table gives no points (their run-time rating stands); cosmetic: %d vanilla, %d mod;"
                    + " declared by their mods: %d",
                pass.items().size(), ms, (read - start) / 1_000_000, pass.vanilla(), pass.mod(), pass.vanillaNotInTable(),
                pass.mismatches().size(), noTablePoints, pass.cosmetic(true), pass.cosmetic(false), pass.declared().size());
        } catch (RuntimeException e) {
            getLogger().atWarning().withCause(e).log("[CommandDeck] Couldn't rate the game's items; the vanilla table answers");
        }
    }

    private static String points(Double p) {
        return p == null ? "no points" : String.format(java.util.Locale.ROOT, "%.1f", p);
    }

    /** The power ratings, for the scenarios. */
    public hledjolf.power.PowerService power() {
        return power;
    }

    /** {@code /deck reload}: settings, sidecars, the command list and macros. Observers of runs end. */
    String reload() {
        String problem = settings.load(getDataDirectory().resolve("config.json"));
        if (problem != null) getLogger().atWarning().log("[CommandDeck] %s", problem);
        applySettings();
        deck.clearObservers();
        String loaded;
        ratePower(); // before the content, which is held to the ratings
        reloading = true;
        try {
            content.service.loadNow(false);
            content.judgeAgainIfPowerChanged();
            loaded = load();
        } finally {
            reloading = false;
        }
        getLogger().atInfo().log("[CommandDeck] reloaded: %s", loaded);
        return "Reloaded: " + loaded + (problem == null ? "" : " Settings: " + problem);
    }

    /**
     * Mod Settings Manager's live-apply hook: {@code config.json} is already written when this runs. Every
     * setting takes effect for runs started from now on.
     */
    public boolean onSettingsChanged(Map<String, Object> changed) {
        String problem = settings.load(getDataDirectory().resolve("config.json"));
        if (problem != null) getLogger().atWarning().log("[CommandDeck] %s", problem);
        // The ratings changed with the caps: what the loader judged with the old ones is judged again.
        if (applySettings() && content != null) content.powerChangedElsewhere();
        getLogger().atInfo().log("[CommandDeck] settings applied: %s", String.join(", ", changed.keySet()));
        return true;
    }

    /** @return whether the power ratings were made again, because the caps were turned on or off */
    private boolean applySettings() {
        deck.setLimits(settings.limits());
        work.service.limits(settings.workLimits());
        if (watches != null) watches.limits(settings.watchLimits());
        if (events != null) events.bus.limits(settings.eventLimits());
        deck.setEnabled(settings.enabled());
        // Caps are on unless the operator trusts what mods declare (PowerDeclarationsTrusted): then a mod's declaration of
        // its own items counts as written, and otherwise it can't rate an item lower than the scale does. LootPowerOptIn,
        // which lets extras past the power check, has no say in it.
        boolean capsOn = !settings.powerDeclarationsTrusted();
        if (power == null || power.caps() == capsOn) return false;
        boolean rerated = power.caps(capsOn);
        getLogger().atInfo().log("[CommandDeck] power: caps are %s (PowerDeclarationsTrusted %s), so an item its mod declares lower than the scale rates it"
            + " is rated %s", capsOn ? "on" : "off", capsOn ? "off" : "on", capsOn ? "by the scale" : "as declared");
        logOverruled();
        return rerated;
    }

    /** The declared items rated by the scale instead, because caps are on: one line, when there are any. */
    private void logOverruled() {
        List<String> over = power == null ? List.of() : power.overruled();
        if (!over.isEmpty()) getLogger().atInfo().log("[CommandDeck] power: rated by the scale, not as their mods declare: %s"
            + " (declared lower than the scale rates them, and caps are on; PowerDeclarationsTrusted turns caps off)", String.join(", ", over));
    }

    private String load() {
        int registryEntries = conditions.port().readRegistryFiles(getDataDirectory().resolve("registries"), hostLog::warn);
        int selectorFiles = readSelectors(getDataDirectory().resolve("selectors"));
        String lootLoaded = loot.load(getDataDirectory().resolve("loot")) + ", "
            + loot.loadBonuses(bonuses, getDataDirectory().resolve("bonus"));
        if (events != null) events.bus.resume(null);
        String listed = listCommands();
        return listed + registryEntries + " registry entries from files, " + selectorFiles + " named selectors from files, " + lootLoaded + ", " + commandWarnings + " warnings.";
    }

    /** How many warnings the last {@link #listCommands} gave. */
    private volatile int commandWarnings;

    /** Mods' or the server's command sidecars changed while the server runs (a content reload): the command list with them. */
    private synchronized void sidecarsChanged() {
        if (catalog == null || reloading) return;
        getLogger().atInfo().log("[CommandDeck] the command sidecars changed: %s%d warnings.", listCommands(), commandWarnings);
    }

    /** The command list: the game's commands, described by the sidecars, with the presets and saved macros. */
    private String listCommands() {
        Sidecars sidecars = content.sidecars();
        HytaleCommands found = new HytaleCommands();
        CommandCatalog cat = CommandCatalog.build(found, sidecars);
        commands = found;
        for (Problem w : cat.warnings()) getLogger().atWarning().log("[CommandDeck] %s: %s", w.code(), w.message());
        catalog = cat;
        int described = 0;
        for (CommandInfo c : cat.commands()) {
            if (c.level() == Level.DESCRIBED) described++;
        }
        int n = macros.reload();
        // Presets' calls are checked once the server macros they may name are read.
        List<Problem> calls = MacroLookup.presetWarnings(cat, macros);
        for (Problem w : calls) getLogger().atWarning().log("[CommandDeck] %s: %s", w.code(), w.message());
        commandWarnings = cat.warnings().size() + calls.size();
        return cat.commands().size() + " commands (" + described + " described by sidecars), " + sidecars.effective().size()
            + " sidecars, " + cat.presets().size() + " presets, " + n + " saved macros, ";
    }

    /**
     * The server's named selectors (1.4): every {@code .json} file in {@code selectors}, format
     * {@code hledjolf.blocks.selectors} 1.0, names in the {@code server} namespace only. Returns how many were read.
     */
    @SuppressWarnings("unchecked")
    private int readSelectors(java.nio.file.Path dir) {
        conditionLibrary.clearServerSelectors();
        if (!java.nio.file.Files.isDirectory(dir)) return 0;
        int n = 0;
        try (java.util.stream.Stream<java.nio.file.Path> files = java.nio.file.Files.list(dir)) {
            for (java.nio.file.Path f : files.filter(x -> x.toString().endsWith(".json")).sorted().toList()) {
                Object doc;
                try {
                    doc = hledjolf.conditions.Jv.parse(java.nio.file.Files.readString(f, java.nio.charset.StandardCharsets.UTF_8));
                } catch (java.io.IOException | RuntimeException e) {
                    hostLog.warn("selectors/" + f.getFileName() + " can't be read: " + e.getMessage());
                    continue;
                }
                if (!(doc instanceof Map<?, ?> m) || !"hledjolf.blocks.selectors".equals(m.get("format")) || !(m.get("selectors") instanceof Map<?, ?> sels)) {
                    hostLog.warn("selectors/" + f.getFileName() + " isn't a hledjolf.blocks.selectors file");
                    continue;
                }
                for (Map.Entry<?, ?> e : ((Map<Object, Object>) sels).entrySet()) {
                    hledjolf.conditions.api.Registered r = conditionLibrary.registerServerSelector(String.valueOf(e.getKey()), hledjolf.conditions.Jv.write(e.getValue()));
                    if (r.ok()) n++;
                    else hostLog.warn("selectors/" + f.getFileName() + ": " + e.getKey() + " refused: " + r.reason());
                }
            }
        } catch (java.io.IOException e) {
            hostLog.warn("selectors/ can't be listed: " + e.getMessage());
        }
        return n;
    }

    /** The last drops the loot rules changed, oldest first (for the scenarios). */
    public List<String> lootRecent() {
        return loot == null ? List.of() : loot.recent();
    }

    /** The bonus engine (1.4.1). */
    hledjolf.bonus.BonusService bonuses() {
        return bonuses;
    }

    /** The content loader (1.4.2). */
    public hledjolf.loader.LoaderService content() {
        return content == null ? null : content.service;
    }

    /** Where the server's own content goes. */
    java.nio.file.Path ecosystemDir() {
        return content.ecosystemDir();
    }

    /** The loot rules' core (1.4.1). */
    hledjolf.loot.LootService lootService() {
        return loot == null ? null : loot.service;
    }

    /** The caps in force by kind: the operator's BonusCaps, and the loot settings for the two drop kinds. */
    private java.util.Map<String, Double> bonusCaps() {
        java.util.Map<String, Double> out = new java.util.HashMap<>(settings.bonusCaps());
        out.put(hledjolf.loot.LootService.QUANTITY, settings.loot().quantityCap());
        out.put(hledjolf.loot.LootService.EXTRA_ROLL, settings.loot().extraRollCap());
        return out;
    }

    /** The event bus and the watches, for {@code /deck events}; null before setup. */
    HytaleEvents events() {
        return events;
    }

    hledjolf.conditions.Watches watches() {
        return watches;
    }

    /** The current command list (rebuilt on reload); null before boot. */
    public CommandCatalog catalog() {
        return catalog;
    }

    /** The running plugin, or null before setup. For the headless scenarios. */
    public static CommandDeckPlugin instance() {
        return instance;
    }

    /** A fresh window for a presser. Public for the headless scenarios, which drive it without a client. */
    public DeckWindow window(Presser presser) {
        return new DeckWindow(new LocalSession(new WindowHost(presser)), HytaleLines.RULES);
    }

    /** The presser's own window: the same one every time until they leave, so a closed window keeps its state. */
    public DeckWindow windowFor(Presser presser) {
        return windows.computeIfAbsent(presser.id(), id -> window(presser));
    }

    /** What one presser's window sees of the plugin. */
    private final class WindowHost implements LocalSession.Game {
        private final Presser presser;
        private final RunListener reporter;

        WindowHost(Presser presser) {
            this.presser = presser;
            this.reporter = new DeckCommand.Reporter(presser);
        }

        @Override
        public Presser presser() {
            return presser;
        }

        @Override
        public LockedDeck deck() {
            return deck;
        }

        @Override
        public int stopAll(Presser by) {
            return deck.stopAll(by);
        }

        @Override
        public boolean holds(Presser p, String permission) {
            return deck.holds(p, permission);
        }

        @Override
        public CommandCatalog catalog() {
            return catalog;
        }

        @Override
        public MacroShelf macros() {
            return macros;
        }

        @Override
        public Prefs prefs() {
            return prefs;
        }

        @Override
        public Limits limits() {
            return settings.limits();
        }

        @Override
        public commanddeck.macro.ConditionPort conditions() {
            return conditions;
        }

        /** For the editor's Here button: where the presser stands now. */
        @Override
        public double[] position() {
            PlayerRef p = HytaleGame.player(presser.id());
            com.hypixel.hytale.math.vector.Transform t = p == null ? null : p.getTransform();
            if (t == null || t.getPosition() == null) return null;
            return new double[] {t.getPosition().x, t.getPosition().y, t.getPosition().z};
        }

        @Override
        public boolean canEditOwn() {
            return HytaleGame.has(presser.id(), HytaleGame.MACROS_EDIT) || Constants.SINGLEPLAYER && settings.everyoneInSingleplayer()
                || game.isOperator(presser);
        }

        @Override
        public boolean isOperator() {
            return game.isOperator(presser);
        }

        @Override
        public int coordinates() {
            return 3;
        }

        @Override
        public List<String> onlinePlayers() {
            List<String> out = new ArrayList<>();
            Universe u = Universe.get();
            if (u != null) {
                for (PlayerRef p : u.getPlayers()) out.add(p.getUsername());
            }
            out.sort(String.CASE_INSENSITIVE_ORDER);
            return out;
        }

        @Override
        public RunListener reporter() {
            return reporter;
        }

        @Override
        public int tokens(String commandName, int form, String arg) {
            HytaleCommands c = commands;
            HytaleCommands.Shape s = c == null ? null : c.shape(commandName, form, arg);
            return s == null ? 0 : s.tokens();
        }

        @Override
        public boolean isList(String commandName, int form, String arg) {
            HytaleCommands c = commands;
            HytaleCommands.Shape s = c == null ? null : c.shape(commandName, form, arg);
            return s != null && s.list();
        }

        @Override
        public Boolean mayRun(String commandName) {
            HytaleCommands c = commands;
            if (c == null) return null;
            CommandSender sender = HytaleGame.isConsole(presser.id()) ? ConsoleSender.INSTANCE : HytaleGame.player(presser.id());
            return HytaleCommands.mayRun(c.find(commandName), sender);
        }

        @Override
        public List<String> assetIds(ArgType type) {
            return assets.ids(type);
        }
    }

    LockedDeck deck() {
        return deck;
    }

    HytaleGame game() {
        return game;
    }

    hledjolf.work.WorkService work() {
        return work.service;
    }

    FileMacros macros() {
        return macros;
    }
}
