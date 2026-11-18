package commanddeck.window;

import commanddeck.api.CheckResult;
import commanddeck.api.RunRequest;
import commanddeck.api.RunStatus;
import commanddeck.api.StartResult;
import commanddeck.command.ArgType;
import commanddeck.command.CommandCatalog;
import commanddeck.macro.Limits;
import commanddeck.macro.Macro;
import commanddeck.macro.Problem;
import commanddeck.window.MacroShelf.Scope;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The client's end of a window session whose deck is on a server: a {@link RemoteSession} with the answers the
 * window asks for again and again kept until {@link #refresh}. The window model asks for the catalog, favourites
 * and permissions many times while drawing once; each would otherwise be a round trip to the server.
 *
 * <p>Kept until refresh: who's at the window, the limits, the catalog, whether each command may run (all at once,
 * through {@code mayRunAll}), argument shapes, asset ids, favourites, macros, held permissions and typed history.
 * A call that changes one of them updates or drops it. Runs, checks and online players always ask the server.
 */
public final class MirrorSession implements DeckSession {
    private final RemoteSession remote;

    private Opened opened;
    private Limits limits;
    private CommandCatalog catalog;
    private Map<String, Boolean> mayRun;
    private Set<String> favorites;
    private final Map<Scope, List<Macro>> macros = new HashMap<>();
    private final Map<String, Integer> tokens = new HashMap<>();
    private final Map<String, Boolean> lists = new HashMap<>();
    private final Map<ArgType, List<String>> assetIds = new HashMap<>();
    private final Map<String, Boolean> holds = new HashMap<>();
    private final Map<String, List<String>> history = new HashMap<>();

    public MirrorSession(RemoteSession remote) {
        this.remote = remote;
    }

    /** Forgets every kept answer, so the next calls ask the server again (each time the window opens). */
    public void refresh() {
        opened = null;
        limits = null;
        catalog = null;
        mayRun = null;
        favorites = null;
        macros.clear();
        tokens.clear();
        lists.clear();
        assetIds.clear();
        holds.clear();
        history.clear();
    }

    @Override
    public Opened open() {
        if (opened == null) opened = remote.open();
        return opened;
    }

    @Override
    public Limits limits() {
        if (limits == null) limits = remote.limits();
        return limits;
    }

    @Override
    public CommandCatalog catalog() {
        if (catalog == null) catalog = remote.catalog();
        return catalog;
    }

    @Override
    public List<String> onlinePlayers() {
        return remote.onlinePlayers();
    }

    @Override
    public Boolean mayRun(String commandName) {
        if (mayRun == null) mayRun = remote.mayRunAll();
        return mayRun.get(commandName);
    }

    private static String key(String commandName, int form, String arg) {
        return commandName + "\u0000" + form + "\u0000" + arg;
    }

    @Override
    public int tokens(String commandName, int form, String arg) {
        return tokens.computeIfAbsent(key(commandName, form, arg), k -> remote.tokens(commandName, form, arg));
    }

    @Override
    public boolean isList(String commandName, int form, String arg) {
        return lists.computeIfAbsent(key(commandName, form, arg), k -> remote.isList(commandName, form, arg));
    }

    @Override
    public List<String> assetIds(ArgType type) {
        return assetIds.computeIfAbsent(type, remote::assetIds);
    }

    @Override
    public CheckResult check(RunRequest request) {
        return remote.check(request);
    }

    @Override
    public StartResult start(RunRequest request, String confirmToken) {
        return remote.start(request, confirmToken);
    }

    @Override
    public List<RunStatus> running() {
        return remote.running();
    }

    @Override
    public boolean stop(String runId) {
        return remote.stop(runId);
    }

    @Override
    public int stopAll() {
        return remote.stopAll();
    }

    @Override
    public boolean holds(String permission) {
        String k = permission == null ? "" : permission;
        Boolean held = holds.get(k);
        if (held == null) {
            held = remote.holds(permission);
            holds.put(k, held);
        }
        return held;
    }

    @Override
    public List<Macro> macros(Scope scope) {
        return macros.computeIfAbsent(scope, remote::macros);
    }

    @Override
    public Problem saveMacro(Scope scope, Macro macro, String replacing) {
        macros.remove(scope);
        return remote.saveMacro(scope, macro, replacing);
    }

    @Override
    public Problem deleteMacro(Scope scope, String id) {
        macros.remove(scope);
        return remote.deleteMacro(scope, id);
    }

    @Override
    public Set<String> favorites() {
        if (favorites == null) favorites = remote.favorites();
        return favorites;
    }

    @Override
    public boolean toggleFavorite(String command) {
        boolean now = remote.toggleFavorite(command);
        Set<String> f = new LinkedHashSet<>(favorites());
        if (now) {
            f.add(command);
        } else {
            f.remove(command);
        }
        favorites = f;
        return now;
    }

    @Override
    public List<String> history(String command) {
        return history.computeIfAbsent(command, remote::history);
    }

    @Override
    public void remember(String command, String text) {
        history.remove(command);
        remote.remember(command, text);
    }
}
