package commanddeck.jvm;

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A window session's transport where replies arrive later, on another thread (Necesse's packets): each request
 * gets an id, is sent, and the caller waits until the reply with that id comes back, or the time runs out. Never
 * called on the thread that delivers the replies.
 */
public final class PendingCalls {
    /** Sends one request with its id. */
    public interface Sender {
        void send(int id, String request);
    }

    private final Sender sender;
    private final long timeoutMillis;
    private final AtomicInteger next = new AtomicInteger();
    private final Map<Integer, CompletableFuture<String>> waiting = new ConcurrentHashMap<>();

    public PendingCalls(Sender sender, long timeoutMillis) {
        this.sender = sender;
        this.timeoutMillis = timeoutMillis;
    }

    /** The reply to a request. Throws {@link IllegalStateException} when there's none in time, or the session ended. */
    public String call(String request) {
        int id = next.incrementAndGet();
        CompletableFuture<String> reply = new CompletableFuture<>();
        waiting.put(id, reply);
        try {
            sender.send(id, request);
            return reply.get(timeoutMillis, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            throw new IllegalStateException("The server didn't answer in time.");
        } catch (ExecutionException e) {
            throw new IllegalStateException(e.getCause().getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Stopped waiting for the server.");
        } finally {
            waiting.remove(id);
        }
    }

    /** A reply has arrived; one nobody waits for any more (it came too late) is dropped. */
    public void reply(int id, String reply) {
        CompletableFuture<String> f = waiting.remove(id);
        if (f != null) f.complete(reply);
    }

    /** Ends every wait with this reason (the player left the server). */
    public void failAll(String why) {
        for (Integer id : waiting.keySet()) {
            CompletableFuture<String> f = waiting.remove(id);
            if (f != null) f.completeExceptionally(new IllegalStateException(why));
        }
    }

    /** How many calls are waiting now. */
    public int waiting() {
        return waiting.size();
    }
}
