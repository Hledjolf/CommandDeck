package commanddeck.jvm;

import commanddeck.window.MirrorSession;
import commanddeck.window.ViewOps;
import commanddeck.window.ViewOps.Part;
import commanddeck.window.ViewOps.Ref;
import commanddeck.window.WindowModel;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Runs a {@link WindowModel} off the game's UI thread, for a window whose session waits on the server: the model's
 * calls block until the replies come, and the UI thread must never wait. Events go in from the UI thread, and the
 * model's updates come out of {@link #drain}, which the UI thread calls each frame, in order.
 *
 * <p>Typing events ({@link WindowModel#deferred}) are redrawn once typing pauses, as on Hytale. When a call fails
 * (no answer from the server), the status line says so and the window stays as it was.
 */
public final class WindowDriver {
    public static final long TYPING_DELAY_MS = 250;

    private final WindowModel model;
    private final MirrorSession session;
    private final HostLog log;
    private final ScheduledExecutorService worker;
    private final ConcurrentLinkedQueue<ViewOps> out = new ConcurrentLinkedQueue<>();
    private ScheduledFuture<?> pendingRedraw;

    /** {@code session} is the model's, refreshed each time the window opens; null when it keeps nothing. */
    public WindowDriver(WindowModel model, MirrorSession session, HostLog log) {
        this.model = model;
        this.session = session;
        this.log = log;
        ScheduledThreadPoolExecutor w = new ScheduledThreadPoolExecutor(1, r -> {
            Thread t = new Thread(r, "CommandDeck window");
            t.setDaemon(true);
            return t;
        });
        w.setRemoveOnCancelPolicy(true);
        this.worker = w;
    }

    /** The whole window, drawn fresh: the first update after the renderer has reset its layout. */
    public void open() {
        worker.execute(() -> run("open", () -> {
            if (session != null) session.refresh();
            return model.open();
        }));
    }

    /** An event from the window, with its params and captured values. */
    public void event(String action, Map<String, Object> data) {
        worker.execute(() -> {
            ViewOps ops = attempt(action, () -> model.onEvent(action, data));
            if (!WindowModel.deferred(action)) {
                if (ops != null) out.add(ops);
                return;
            }
            if (pendingRedraw != null) pendingRedraw.cancel(false);
            pendingRedraw = worker.schedule(() -> run(action, () -> model.deferredOps(action)), TYPING_DELAY_MS, TimeUnit.MILLISECONDS);
        });
    }

    /** Everything the model has drawn since the last call, oldest first. On the UI thread. */
    public List<ViewOps> drain() {
        List<ViewOps> all = new ArrayList<>();
        for (ViewOps v; (v = out.poll()) != null;) all.add(v);
        return all;
    }

    /** Ends the worker; the window is gone for good (the player left the server). */
    public void close() {
        worker.shutdownNow();
    }

    private interface Step {
        ViewOps get();
    }

    private void run(String action, Step step) {
        ViewOps ops = attempt(action, step);
        if (ops != null) out.add(ops);
    }

    /** One step on the worker. A failure queues a status line instead, and gives null; it never throws. */
    private ViewOps attempt(String action, Step step) {
        try {
            return step.get();
        } catch (RuntimeException e) {
            log.warn("[CommandDeck] window failed on " + action + ": " + e);
            out.add(new ViewOps().text(Ref.of(Part.STATUS), "Couldn't reach the server: " + e.getMessage()));
            return null;
        }
    }
}
