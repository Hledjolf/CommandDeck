package commanddeck.hytale;

import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.component.system.tick.TickingSystem;
import com.hypixel.hytale.logger.HytaleLogger;
import com.hypixel.hytale.server.core.plugin.PluginBase;
import com.hypixel.hytale.server.core.plugin.PluginManager;
import com.hypixel.hytale.server.core.universe.Universe;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import hledjolf.work.WorkService;

/**
 * The work slicer on Hytale. Each world ticks on its own thread, so each has its own scheduler: {@link Ticker}, an
 * entity-store system, runs once per tick inside every world's tick, on its thread, and reports whether the
 * world's previous tick ran over its length (the world's own tick-length metric against its tick step).
 */
final class HytaleWork implements WorkService.Host {
    final WorkService service;

    HytaleWork(HytaleLogger log) {
        service = new WorkService(this, () -> System.nanoTime() / 1000, m -> log.atWarning().log("%s", m));
    }

    @Override
    public boolean worldExists(String world) {
        Universe u = Universe.get();
        return u != null && u.getWorld(world) != null;
    }

    @Override
    public String defaultWorld() {
        Universe u = Universe.get();
        World w = u == null ? null : u.getDefaultWorld();
        return w == null ? null : w.getName();
    }

    @Override
    public boolean isMod(String owner) {
        for (PluginBase p : PluginManager.get().getPlugins()) {
            if (p.getIdentifier().toString().equals(owner)) return true;
        }
        return false;
    }

    /** Hytale's entity and chunk stores refuse a call from another thread with this (measured 2026-11-10: 46 store methods check). */
    @Override
    public boolean gameThreadError(Throwable t) {
        if (!(t instanceof IllegalStateException)) return false;
        for (StackTraceElement f : t.getStackTrace()) {
            if (f.getClassName().equals("com.hypixel.hytale.component.Store") && f.getMethodName().equals("assertThread")) return true;
        }
        return false;
    }

    @Override
    public void onWorldThread(String world, Runnable r) {
        Universe u = Universe.get();
        World w = u == null ? null : u.getWorld(world);
        if (w == null || w.isInThread()) {
            r.run();
        } else {
            w.execute(r);
        }
    }

    /** Ticks a world's jobs from inside its tick. */
    static final class Ticker extends TickingSystem<EntityStore> {
        private final WorkService service;
        private final HytaleLogger log;

        Ticker(WorkService service, HytaleLogger log) {
            this.service = service;
            this.log = log;
        }

        @Override
        public void tick(float dt, int index, Store<EntityStore> store) {
            World w = store.getExternalData().getWorld();
            try {
                boolean late = w.getBufferedTickLengthMetricSet().getLastValue() > w.getTickStepNanos();
                service.tick(w.getName(), late);
            } catch (RuntimeException e) {
                // The jobs' own failures end inside the scheduler; this is the slicer's, so it mustn't stop the world.
                log.atSevere().withCause(e).log("[CommandDeck] work slicer failed in world %s", w.getName());
            }
        }
    }
}
