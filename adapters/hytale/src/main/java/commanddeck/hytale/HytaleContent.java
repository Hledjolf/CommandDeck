package commanddeck.hytale;

import com.hypixel.hytale.assetstore.AssetPack;
import com.hypixel.hytale.common.plugin.PluginIdentifier;
import com.hypixel.hytale.common.plugin.PluginManifest;
import com.hypixel.hytale.logger.HytaleLogger;
import com.hypixel.hytale.server.core.HytaleServer;
import com.hypixel.hytale.server.core.asset.AssetModule;
import com.hypixel.hytale.server.core.plugin.JavaPlugin;
import com.hypixel.hytale.server.core.plugin.PluginBase;
import com.hypixel.hytale.server.core.plugin.PluginManager;
import com.hypixel.hytale.server.core.universe.Universe;
import com.hypixel.hytale.server.core.universe.world.World;
import commanddeck.command.Sidecar;
import commanddeck.command.SidecarReader;
import commanddeck.command.Sidecars;
import commanddeck.macro.MacroReader;
import hledjolf.bonus.BonusService;
import hledjolf.loader.LoaderService;
import hledjolf.loader.Tree;
import hledjolf.loader.Trees;
import hledjolf.loader.api.Candidate;
import hledjolf.loader.api.Entries;
import hledjolf.loader.api.FormatSpec;
import hledjolf.loader.api.LoadedEntry;
import hledjolf.loader.api.Problem;
import hledjolf.loader.hytale.ContentId;
import hledjolf.loot.LootService;
import hledjolf.power.PowerService;
import hledjolf.power.api.Power;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Stream;

/**
 * The shared content loader on Hytale (measured 2026-12-03, Hytale 0.7.7). A mod is a plugin, or an asset pack with a manifest and no
 * code; both are read in place, jar, zip or folder. {@code ecosystem/} is beside the server's {@code mods} folder. The load at start
 * is when the assets are in and no world is yet; formats that make assets get theirs just before the assets load. And
 * CommandDeck's own formats: the command sidecars, and loot and bonus rules from mods' files.
 */
final class HytaleContent implements LoaderService.Host {
    static final String SIDECAR = "commanddeck.sidecar";
    private static final String GAME = "Hytale";

    final LoaderService service;
    private final Path dataDir;
    private final HytaleLogger log;
    private final Runnable sidecarsChanged;
    /** The command sidecars as last handed over. */
    private volatile Sidecars sidecars = new Sidecars();

    /** {@code sidecarsChanged}: run after each hand-over of sidecars, on the thread it's on. */
    HytaleContent(Path dataDir, Power power, HytaleLogger log, Runnable sidecarsChanged) {
        this.dataDir = dataDir;
        this.log = log;
        this.sidecarsChanged = sidecarsChanged;
        this.service = new LoaderService(this, power);
    }

    // ---- what the loader asks of the game -------------------------------------------------------------------------

    @Override
    public List<LoaderService.Mod> mods() {
        List<LoaderService.Mod> out = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        Set<Path> files = new HashSet<>();
        for (PluginBase p : PluginManager.get().getPlugins()) {
            if (!(p instanceof JavaPlugin jp) || jp.getFile() == null) continue;
            add(p.getManifest(), jp.getFile(), ids, files, out);
        }
        // A pack without code isn't a plugin, but it's a mod all the same.
        for (AssetPack a : AssetModule.get().getAssetPacks()) if (!a.isCoreMod()) add(a.getManifest(), a.getPackLocation(), ids, files, out);
        return out;
    }

    private static void add(PluginManifest m, Path file, Set<String> ids, Set<Path> files, List<LoaderService.Mod> out) {
        if (m == null || m.getGroup() == null || m.getName() == null || GAME.equals(m.getGroup()) || file == null) return;
        String id = m.getGroup() + ":" + m.getName();
        // A jar's second plugin shares its files: they're the first's.
        if (ids.contains(id) || !files.add(file.toAbsolutePath().normalize())) return;
        ids.add(id);
        out.add(new LoaderService.Mod(id, m.getVersion() == null ? "0.0.0" : m.getVersion().toString(), Trees.mod(file)));
    }

    /** The server's ecosystem folder: beside {@code mods}, in the folder the server runs in. */
    Path ecosystemDir() {
        return dataDir.toAbsolutePath().normalize().getParent().resolveSibling("ecosystem");
    }

    @Override
    public Tree ecosystem() {
        return Trees.folder(ecosystemDir());
    }

    /** The server owner's {@code sidecars} folder, from before the loader: each file replaces a mod's sidecar whole. */
    @Override
    public List<LoaderService.Extra> extras(String format) {
        if (!SIDECAR.equals(format)) return List.of();
        Path dir = dataDir.resolve("sidecars");
        List<LoaderService.Extra> out = new ArrayList<>();
        if (!Files.isDirectory(dir)) return out;
        try (Stream<Path> s = Files.list(dir)) {
            for (Path f : s.filter(x -> x.toString().endsWith(".json")).sorted(java.util.Comparator.comparing(x -> x.getFileName().toString())).toList()) {
                try {
                    out.add(new LoaderService.Extra("sidecars/" + f.getFileName(), Files.readString(f, StandardCharsets.UTF_8)));
                } catch (IOException e) {
                    warn("sidecars/" + f.getFileName() + " can't be read: " + e.getMessage());
                }
            }
        } catch (IOException e) {
            warn(dir + " can't be listed: " + e.getMessage());
        }
        return out;
    }

    @Override
    public boolean active(String owner) {
        if (owner.indexOf(':') < 0) return true;
        try {
            PluginBase p = PluginManager.get().getPlugin(PluginIdentifier.fromString(owner));
            return p != null && !p.isDisabled();
        } catch (RuntimeException e) {
            return true; // not a plugin's id
        }
    }

    @Override
    public void onWorker(Runnable r) {
        CompletableFuture.runAsync(r).exceptionally(e -> {
            log.atWarning().withCause(e).log("[Content] a load failed");
            return null;
        });
    }

    @Override
    public void soon(Runnable r) {
        // A mod that reloads registers in its setup, and its asset pack is only there after that.
        HytaleServer.get().getTaskScheduler().schedule(() -> onWorker(r), 1, TimeUnit.SECONDS);
    }

    /** The default world's thread: Hytale has one per world, and none of its own. */
    @Override
    public void onServer(Runnable r) {
        World w = Universe.get() == null ? null : Universe.get().getDefaultWorld();
        if (w == null || !w.isAlive() || w.isInThread()) r.run();
        else w.execute(r);
    }

    @Override
    public void onServerNow(Runnable r) {
        CompletableFuture<Void> done = new CompletableFuture<>();
        onServer(() -> {
            try {
                r.run();
                done.complete(null);
            } catch (Throwable t) {
                done.completeExceptionally(t);
            }
        });
        try {
            done.get(10, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            warn("the world is busy; the content is handed over when it gets to it");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException e) {
            log.atWarning().withCause(e.getCause()).log("[Content] handing over failed");
        }
    }

    @Override
    public void idsChanged() {
        try {
            ContentId.changed();
        } catch (RuntimeException e) {
            log.atWarning().withCause(e).log("[Content] clients couldn't be told the ids changed");
        }
    }

    @Override
    public void info(String message) {
        log.atInfo().log("[Content] %s", message);
    }

    @Override
    public void warn(String message) {
        log.atWarning().log("[Content] %s", message);
    }

    // ---- CommandDeck's own formats --------------------------------------------------------------------------------

    /** Whether the items not for show changed in a hand-over, so what was judged with the old ones is judged again. */
    private final java.util.concurrent.atomic.AtomicBoolean powerChanged = new java.util.concurrent.atomic.AtomicBoolean();

    void registerOwn(LootService loot, BonusService bonuses, PowerService power, Runnable rulesChanged) {
        // First of ours by name, but every format is judged before any is handed over: see judgeAgainIfPowerChanged.
        must(FormatSpec.of(HytaleEvents.SELF, PowerService.FORMAT, PowerService.FORMAT_VERSIONS.toArray(String[]::new)).folder("sidecars/power")
            .entries(Entries.map("/items")).kind("power_item").validate(c -> checkPower(c, power))
            .onLoaded((f, entries) -> {
                Set<String> ids = new java.util.TreeSet<>();
                java.util.Map<String, hledjolf.power.HytaleItems.Declared> declared = new java.util.TreeMap<>();
                java.util.Map<String, Integer> declaredBy = new java.util.TreeMap<>();
                for (LoadedEntry e : entries) {
                    java.util.Map<String, Object> m = commanddeck.json.Json.parseObject(e.json());
                    if (Boolean.FALSE.equals(m.get("for_show"))) ids.add(e.localId());
                    Integer zone = m.get("zone") instanceof Number n ? n.intValue() : null;
                    Double points = m.get("points") instanceof Number n ? n.doubleValue() : null;
                    if (zone != null || points != null) {
                        declared.put(e.localId(), new hledjolf.power.HytaleItems.Declared(zone, points));
                        declaredBy.merge(e.mod(), 1, Integer::sum);
                    }
                }
                if (power.sidecars(ids, declared)) {
                    // Judged again once this hand-over is done: right after the load at start or a reload, or else soon.
                    powerChanged.set(true);
                    HytaleServer.get().getTaskScheduler().schedule(this::judgeAgainIfPowerChanged, 1, TimeUnit.SECONDS);
                    log.atInfo().log("[CommandDeck] power: %s", ids.isEmpty() ? "no item is marked as not for show now"
                        : "not for show, as their mods say: " + String.join(", ", ids));
                    List<String> by = new ArrayList<>();
                    declaredBy.forEach((mod, n) -> by.add(mod + " " + n));
                    log.atInfo().log("[CommandDeck] power: %s", declared.isEmpty() ? "no item's power is declared now"
                        : (declared.size() == 1 ? "1 item rated as its mod declares (" : declared.size() + " items rated as their mods declare (")
                            + String.join(", ", by) + ")");
                    List<String> over = power.overruled();
                    if (!over.isEmpty()) log.atInfo().log("[CommandDeck] power: of those, rated by the scale instead: %s (declared lower than"
                        + " the scale rates them, and caps are on; PowerDeclarationsTrusted turns caps off)", String.join(", ", over));
                }
            }));
        must(FormatSpec.of(HytaleEvents.SELF, SIDECAR, "1.*").alsoNamed("commanddeck.commands").folder("commanddeck/commands.json").entries(Entries.whole("/mod/id")).kind("sidecar")
            .validate(HytaleContent::checkSidecar).onLoaded((f, entries) -> takeSidecars(entries)));
        must(FormatSpec.of(HytaleEvents.SELF, LootService.FORMAT, LootService.FORMAT_VERSION).folder("sidecars/loot").entries(Entries.map("/rules")).kind("loot_rule")
            .validate(c -> problem(loot.check(owner(c.mod()), local(c.id()), c.json())))
            .onLoaded((f, entries) -> {
                List<LootService.ContentRule> rules = new ArrayList<>();
                for (LoadedEntry e : entries) rules.add(new LootService.ContentRule(owner(e.mod()), e.localId(), e.json()));
                for (String p : loot.replaceContent(rules)) warn("loot rule " + p);
                rulesChanged.run();
            }));
        must(FormatSpec.of(HytaleEvents.SELF, BonusService.FORMAT, BonusService.FORMAT_VERSION).folder("sidecars/bonus").entries(Entries.map("/rules")).kind("bonus_rule")
            .validate(c -> problem(bonuses.check(owner(c.mod()), local(c.id()), c.json())))
            .onLoaded((f, entries) -> {
                List<BonusService.ContentRule> rules = new ArrayList<>();
                for (LoadedEntry e : entries) rules.add(new BonusService.ContentRule(owner(e.mod()), e.localId(), e.json()));
                for (String p : bonuses.replaceContent(rules)) warn("bonus rule " + p);
            }));
    }

    /**
     * Every format is judged before any is handed over, so content held to the power check in the same load saw the items
     * not for show as they were before. When they changed, the load runs once more: only the formats whose entries then
     * differ are handed over again. Not from inside a hand-over, which would be handed the stale lists after.
     */
    void judgeAgainIfPowerChanged() {
        if (powerChanged.compareAndSet(true, false)) service.loadNow(false);
    }

    /** The ratings changed outside a hand-over (the caps were turned on or off): what was judged with them is judged again soon. */
    void powerChangedElsewhere() {
        powerChanged.set(true);
        HytaleServer.get().getTaskScheduler().schedule(this::judgeAgainIfPowerChanged, 1, TimeUnit.SECONDS);
    }

    /** The fields of a {@code commanddeck.power} entry: 1.0's {@code for_show}, and 1.1's {@code zone} and {@code points}. */
    static final List<String> POWER_FIELDS = List.of("for_show", "zone", "points");

    /**
     * An entry of {@code commanddeck.power}: an item of the mod whose file it is (a server's {@code default} may name
     * any mod's), with {@code for_show} true or false, and from 1.1 {@code zone} (one of the scale's zones) and
     * {@code points} (0 or more), rule 1's declared rating. A validator isn't told the file's version, so the 1.1 fields
     * are read from a 1.0 file too.
     */
    static List<Problem> checkPower(Candidate c, PowerService power) {
        Object v;
        try {
            v = commanddeck.json.Json.parse(c.json());
        } catch (RuntimeException e) {
            return List.of(new Problem("", "not JSON: " + e.getMessage()));
        }
        if (!(v instanceof java.util.Map<?, ?> m)) return List.of(new Problem("", "should be an object, like {\"zone\": 1} or {\"for_show\": false}"));
        List<Problem> out = new ArrayList<>();
        for (Object k : m.keySet()) {
            if (!POWER_FIELDS.contains(k)) {
                out.add(new Problem("/" + k, "not a field of " + PowerService.FORMAT + " " + PowerService.FORMAT_VERSION + ", which has "
                    + String.join(", ", POWER_FIELDS)));
            }
        }
        if (m.containsKey("for_show") && !(m.get("for_show") instanceof Boolean)) out.add(new Problem("/for_show", "should be true or false"));
        if (m.containsKey("zone")) {
            Object z = m.get("zone");
            boolean whole = z instanceof Number n && n.doubleValue() == Math.rint(n.doubleValue());
            List<Integer> zones = power.zoneIds();
            if (!whole || !power.hasZone(((Number) z).intValue())) {
                out.add(new Problem("/zone", "should be one of the scale's zones, a whole number: "
                    + (zones.isEmpty() ? "this game has no scale" : zones.stream().map(String::valueOf).collect(java.util.stream.Collectors.joining(", ")))
                    + "; it's " + commanddeck.json.Json.write(z)));
            }
        }
        if (m.containsKey("points")) {
            Object p = m.get("points");
            if (!(p instanceof Number n) || !Double.isFinite(n.doubleValue()) || n.doubleValue() < 0) {
                out.add(new Problem("/points", "should be a number, 0 or more, as the scale's points are; it's " + commanddeck.json.Json.write(p)));
            }
        }
        String item = local(c.id()), pack = HytalePower.pack(item);
        if (pack == null) out.add(new Problem("", "no item " + item + " is installed"));
        else if (HytaleItemStats.VANILLA_PACK.equals(pack)) out.add(new Problem("", item + " is the game's: a mod says this of its own items only"));
        else if (!c.mod().equals("default") && !ownPack(pack, c.mod())) {
            out.add(new Problem("", item + " is " + pack + "'s: a mod says this of its own items only, those in its pack or in a pack it named "
                + c.mod() + "/<name>. A server can say it in ecosystem/default/sidecars/power/"));
        }
        return out;
    }

    /**
     * Whether an item in {@code pack} is {@code mod}'s own: in the mod's pack, or in a second pack the mod registered and
     * named {@code <mod id>/<name>}. As everywhere an id is written, the mod id runs to the pack name's last "/", and a
     * plugin's own name has none, so no other mod's pack matches.
     */
    static boolean ownPack(String pack, String mod) {
        if (pack.equalsIgnoreCase(mod)) return true;
        int at = pack.lastIndexOf('/');
        return at > 0 && at < pack.length() - 1 && pack.substring(0, at).equalsIgnoreCase(mod);
    }

    private void must(FormatSpec.Builder b) {
        var r = service.registerFormat(b.build());
        if (!r.ok()) throw new IllegalStateException(r.reason());
    }

    /** A rule's owner is its mod, lower-cased, as loot and bonus rules count mods. */
    private static String owner(String mod) {
        return mod.toLowerCase(Locale.ROOT);
    }

    private static String local(String id) {
        return id.substring(id.lastIndexOf('/') + 1);
    }

    /** {@code invalid: /value: is required} as a problem in the entry, or none. */
    private static List<Problem> problem(String reason) {
        if (reason == null) return List.of();
        String text = reason.startsWith("invalid: ") ? reason.substring("invalid: ".length()) : reason;
        int at = text.startsWith("/") ? text.indexOf(": ") : -1;
        return List.of(at < 0 ? new Problem("", text) : new Problem(text.substring(0, at), text.substring(at + 2)));
    }

    private static List<Problem> checkSidecar(Candidate c) {
        MacroReader.Result<Sidecar> r = SidecarReader.readText(c.json());
        if (r.ok()) return List.of();
        Object at = r.problem().detail() == null ? null : r.problem().detail().get("pointer");
        String pointer = at == null ? "" : at.toString();
        return List.of(new Problem(pointer, r.problem().message().replace(" (at " + (pointer.isEmpty() ? "/" : pointer) + ")", "")));
    }

    private void takeSidecars(List<LoadedEntry> entries) {
        Sidecars out = new Sidecars();
        for (LoadedEntry e : entries) {
            MacroReader.Result<Sidecar> r = SidecarReader.readText(e.json());
            if (!r.ok()) continue; // it passed its check
            Sidecar s = r.value();
            String where = e.overridden() ? e.file() : e.mod() + "!/" + e.file();
            for (commanddeck.macro.Problem p : s.skipped()) {
                log.atWarning().log("[CommandDeck] Sidecar %s: skipped %s: %s", where, p.detail().get("pointer"), p.message());
            }
            log.atInfo().log("[CommandDeck] Sidecar %s for %s: %d commands, %d presets%s", where, s.modId(), s.commands().size(), s.presets().size(),
                s.skipped().isEmpty() ? "" : ", " + s.skipped().size() + " skipped");
            if (e.overridden()) out.addFromOwner(s);
            else out.addFromMod(s);
        }
        sidecars = out;
        sidecarsChanged.run();
    }

    Sidecars sidecars() {
        return sidecars;
    }
}
