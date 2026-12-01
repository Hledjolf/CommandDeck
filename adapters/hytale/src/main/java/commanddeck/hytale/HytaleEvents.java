package commanddeck.hytale;

import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.component.dependency.Dependency;
import com.hypixel.hytale.component.dependency.RootDependency;
import com.hypixel.hytale.component.system.tick.TickingSystem;
import com.hypixel.hytale.logger.HytaleLogger;
import com.hypixel.hytale.server.core.plugin.JavaPlugin;
import com.hypixel.hytale.server.core.plugin.PluginBase;
import com.hypixel.hytale.server.core.plugin.PluginManager;
import com.hypixel.hytale.server.core.universe.Universe;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hypixel.hytale.server.core.universe.world.storage.ChunkStore;
import hledjolf.conditions.GameFacts;
import hledjolf.conditions.Library;
import hledjolf.conditions.Watches;
import hledjolf.events.EventBus;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * The event bus and the watches on Hytale (measured 2026-11-27, profile "Blocks and events"):
 * <ul>
 *   <li>Events are delivered by {@link Deliver}, a chunk-store system that runs last in each world's tick
 *       ({@link RootDependency#lastSet()}), on its thread. Server-wide events go with the default world's.</li>
 *   <li>The emitting mod is the first caller outside CommandDeck on the stack, matched to a plugin by its class
 *       loader (each plugin jar has its own).</li>
 *   <li>Emitting from CommandDeck's worker threads is refused.</li>
 * </ul>
 */
final class HytaleEvents implements EventBus.Host {
    static final String SELF = "Hledjolf:CommandDeck";
    private static final StackWalker WALKER = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);

    final EventBus bus;
    private final HytaleFacts facts;

    HytaleEvents(Library lib, HytaleFacts facts, HytaleLogger log) {
        this.facts = facts;
        this.bus = new EventBus(this, () -> System.nanoTime() / 1000, new EventBus.Log() {
            @Override
            public void warn(String message) {
                log.atWarning().log("%s", message);
            }

            @Override
            public void severe(String message, Throwable error) {
                if (error == null) log.atSevere().log("%s", message);
                else log.atSevere().withCause(error).log("%s", message);
            }
        }, lib.registries(), SELF);
    }

    @Override
    public boolean onGameThread() {
        return !Thread.currentThread().getName().startsWith("CommandDeck work");
    }

    @Override
    public String callerMod() {
        ClassLoader own = HytaleEvents.class.getClassLoader();
        ClassLoader platform = ClassLoader.getPlatformClassLoader();
        // The first frame that isn't CommandDeck's or the JDK's: a plugin's (its own loader), else the server's.
        ClassLoader cl = WALKER.walk(frames -> frames.map(f -> f.getDeclaringClass().getClassLoader())
            .filter(l -> l != own && l != null && l != platform).findFirst().orElse(own));
        if (cl == own) return SELF;
        for (PluginBase p : PluginManager.get().getPlugins()) {
            if (p instanceof JavaPlugin jp && jp.getClassLoader() == cl) return p.getIdentifier().toString();
        }
        // A call through the server's own classes: no mod can be named, so the emit is refused.
        return null;
    }

    @Override
    public long tick(String world) {
        World w = HytaleBlocks.world(world != null ? world : defaultWorld());
        return w == null ? 0 : w.getTick();
    }

    @Override
    public List<String> witnesses(String world, double x, double y, double z, double radius) {
        List<GameFacts.Entity> near = facts.entitiesNearPoint(world, x, y, z, radius);
        List<String> out = new ArrayList<>();
        if (near != null) for (GameFacts.Entity e : near) if (e.id() != null) out.add(e.id());
        return out;
    }

    static String defaultWorld() {
        Universe u = Universe.get();
        World w = u == null ? null : u.getDefaultWorld();
        return w == null ? null : w.getName();
    }

    /** The watches' events, onto the bus as CommandDeck's own. */
    Watches.Emitter emitter() {
        return (type, payload, world, owner) -> bus.emitOwn(type, payload, world, owner);
    }

    /** Delivers a world's events last in its tick, and the server-wide ones with the default world's. */
    static final class Deliver extends TickingSystem<ChunkStore> {
        private final EventBus bus;
        private final HytaleLogger log;

        Deliver(EventBus bus, HytaleLogger log) {
            this.bus = bus;
            this.log = log;
        }

        @Override
        public Set<Dependency<ChunkStore>> getDependencies() {
            return RootDependency.lastSet();
        }

        @Override
        public void tick(float dt, int index, Store<ChunkStore> store) {
            World w = store.getExternalData().getWorld();
            try {
                bus.deliver(w.getName());
                if (w.getName().equals(defaultWorld())) bus.deliver(null);
            } catch (RuntimeException e) {
                log.atSevere().withCause(e).log("[CommandDeck] event delivery failed in world %s", w.getName());
            }
        }
    }
}
