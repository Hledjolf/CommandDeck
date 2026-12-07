package commanddeck.hytale;

import com.hypixel.hytale.server.core.asset.type.item.config.Item;
import hledjolf.power.PowerService;
import java.util.List;

/**
 * What Hytale tells the power ratings: whether an item exists (vanilla or a mod's), and what a player wears and
 * holds. The vanilla items' kinds, zones and grades come from the table in the jar, not from the game: the scale
 * places vanilla items only, and a mod's own item needs the operator. A player is read on their world's thread
 * ({@link HytaleFacts}); from any other, they aren't found.
 */
final class HytalePower implements PowerService.Host {
    private final HytaleFacts facts;

    HytalePower(HytaleFacts facts) {
        this.facts = facts;
    }

    /** The asset pack an installed item comes from ({@code Hytale:Hytale} for the game's, a mod's id for a mod's), or null. */
    static String pack(String itemId) {
        try {
            return Item.getAssetMap().getAsset(itemId) == null ? null : Item.getAssetMap().getAssetPack(itemId);
        } catch (RuntimeException e) {
            return null; // the assets aren't loaded yet
        }
    }

    @Override
    public boolean itemExists(String itemId) {
        try {
            return Item.getAssetMap().getAsset(itemId) != null;
        } catch (RuntimeException e) {
            return false; // the assets aren't loaded yet
        }
    }

    @Override
    public PowerService.Gear gear(String playerId) {
        List<String> worn = facts.worn(playerId);
        if (worn == null) return null;
        String held = facts.held(playerId);
        return new PowerService.Gear(worn, held == null || held.isEmpty() ? null : held);
    }
}
