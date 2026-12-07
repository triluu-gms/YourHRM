package vn.yourhrm.core.internal.application;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * Server-sent events for the in-app inbox (US-CORE-072: new items reach the browser within seconds). Emitters are
 * kept per (tenant, user) on this node; a multi-node deployment needs a pub/sub fan-out (Redis / DB listen-notify),
 * which is a TECH item. Only the notification id and title are pushed; the client reloads the counter.
 */
@Component
public class NotificationStreams {

    static final long TIMEOUT_MS = 30 * 60 * 1000L;

    private record Key(UUID tenantId, UUID userId) {
    }

    private final Map<Key, List<SseEmitter>> emitters = new ConcurrentHashMap<>();

    public SseEmitter open(UUID tenantId, UUID userId) {
        return register(tenantId, userId, new SseEmitter(TIMEOUT_MS));
    }

    SseEmitter register(UUID tenantId, UUID userId, SseEmitter emitter) {
        Key key = new Key(tenantId, userId);
        // atomic with drop(): a list emptied and removed concurrently is never written to
        emitters.compute(key, (k, list) -> {
            List<SseEmitter> l = list == null ? new CopyOnWriteArrayList<>() : list;
            l.add(emitter);
            return l;
        });
        Runnable remove = () -> drop(key, emitter);
        emitter.onCompletion(remove);
        emitter.onTimeout(remove);
        emitter.onError(e -> remove.run());
        return emitter;
    }

    /** Pushes a new-notification event to every open stream of the user (best effort). */
    public void push(UUID tenantId, UUID userId, UUID notificationId, String title) {
        Key key = new Key(tenantId, userId);
        List<SseEmitter> streams = emitters.getOrDefault(key, List.of());
        for (SseEmitter emitter : streams) {
            try {
                emitter.send(SseEmitter.event().name("notification")
                        .data(Map.of("notificationId", notificationId.toString(), "title", title)));
            } catch (Exception e) {
                // The browser went away (closed tab, dropped connection): forget the stream. Completing it may
                // itself throw when the container already handled the async error (FE-BUG-002), so never let that
                // escape to the caller, whose change is already committed.
                drop(key, emitter);
                try {
                    emitter.completeWithError(e);
                } catch (Exception ignored) {
                    // the stream is already dead
                }
            }
        }
    }

    private void drop(Key key, SseEmitter emitter) {
        emitters.computeIfPresent(key, (k, list) -> {
            list.remove(emitter);
            return list.isEmpty() ? null : list;
        });
    }

    int openStreams(UUID tenantId, UUID userId) {
        return emitters.getOrDefault(new Key(tenantId, userId), List.of()).size();
    }
}
