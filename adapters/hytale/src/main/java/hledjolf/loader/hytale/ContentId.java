package hledjolf.loader.hytale;

import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.command.system.CommandManager;
import com.hypixel.hytale.server.core.command.system.CommandSender;
import com.hypixel.hytale.server.core.command.system.ParseResult;
import com.hypixel.hytale.server.core.command.system.arguments.types.SingleArgumentType;
import com.hypixel.hytale.server.core.command.system.suggestion.SuggestionResult;
import hledjolf.loader.LoaderService;
import hledjolf.loader.api.Loader;
import hledjolf.loader.api.Resolution;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * A command argument that names an entry of the shared loader's: {@code /kit give <kit>}. It takes the short id when one mod
 * alone defines it, else says which full ids it could be; and it completes full ids as they're typed. The command gets the
 * full id. One per kind is enough: {@code new ContentId("kit")}.
 */
public final class ContentId extends SingleArgumentType<String> {
    /** Every one made, so clients can be told when the ids they were given are out of date. */
    private static final List<ContentId> ALL = new CopyOnWriteArrayList<>();
    private final String kind;

    /** @param kind the kind it names, as its format registered it */
    public ContentId(String kind) {
        super("Content id", "the id of a " + kind + ": <mod>/<id>, or the short id alone", "<" + kind + ">");
        this.kind = kind;
        ALL.add(this);
    }

    @Override
    public String parse(String typed, ParseResult result) {
        Loader l = Loader.lookup();
        Resolution r = l == null ? Resolution.NONE : l.resolve(typed, kind);
        switch (r.state()) {
            case FOUND: return r.id();
            case AMBIGUOUS:
                result.fail(Message.raw("More than one mod has a " + kind + " called " + typed + ". Did you mean " + String.join(" or ", r.candidates()) + "?"));
                return null;
            default:
                result.fail(Message.raw("There's no " + kind + " called " + typed + "."));
                return null;
        }
    }

    @Override
    public void suggest(CommandSender sender, String typed, int argument, SuggestionResult out) {
        if (!(Loader.lookup() instanceof LoaderService s)) return;
        for (String id : s.suggest(typed, kind)) {
            if (out.isFull()) {
                out.markTruncated();
                return;
            }
            out.suggest(id);
        }
    }

    /** The ids changed: clients ask again. Called by CommandDeck. */
    public static void changed() {
        if (ALL.isEmpty() || CommandManager.get() == null) return;
        CommandManager.get().broadcastArgCacheInvalidation(ALL.stream().map(ContentId::getSuggestionTypeId).distinct().toArray(String[]::new));
    }
}
