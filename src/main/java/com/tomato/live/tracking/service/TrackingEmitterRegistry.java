
package com.tomato.live.tracking.service;

import java.io.IOException;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@Component
public class TrackingEmitterRegistry {

    private static final long CONNECTION_TIMEOUT_MS = 0L;
    private static final int LOCK_STRIPES = 256;

    private final ConcurrentHashMap<UUID, CopyOnWriteArrayList<SseEmitter>>
            emitters = new ConcurrentHashMap<>();

    private final Object[] orderLocks = new Object[LOCK_STRIPES];
    private final AtomicLong eventSequence = new AtomicLong(0);

    public TrackingEmitterRegistry() {
        for (int i = 0; i < LOCK_STRIPES; i++) {
            orderLocks[i] = new Object();
        }
    }

    public SseEmitter register(UUID orderId) {
        SseEmitter emitter = new SseEmitter(CONNECTION_TIMEOUT_MS);

        synchronized (lockFor(orderId)) {
            emitters.computeIfAbsent(
                    orderId, key -> new CopyOnWriteArrayList<>())
                    .add(emitter);
        }

        registerCleanup(orderId, emitter);
        return emitter;
    }

    public SseEmitter registerWithSnapshot(
            UUID orderId,
            Supplier<?> snapshotSupplier) {

        SseEmitter emitter = new SseEmitter(CONNECTION_TIMEOUT_MS);

        synchronized (lockFor(orderId)) {
            Object snapshot = snapshotSupplier.get();

            emitters.computeIfAbsent(
                    orderId, key -> new CopyOnWriteArrayList<>())
                    .add(emitter);

            try {
                emitter.send(SseEmitter.event()
                        .id(String.valueOf(eventSequence.incrementAndGet()))
                        .name("snapshot")
                        .data(snapshot));
            } catch (IOException | IllegalStateException exception) {
                remove(orderId, emitter);
                emitter.completeWithError(exception);
            }
        }

        registerCleanup(orderId, emitter);
        return emitter;
    }

    public void send(UUID orderId, String eventName, Object data) {
        synchronized (lockFor(orderId)) {
            CopyOnWriteArrayList<SseEmitter> orderEmitters =
                    emitters.get(orderId);

            if (orderEmitters == null) {
                return;
            }

            for (SseEmitter emitter : orderEmitters) {
                try {
                    emitter.send(SseEmitter.event()
                            .id(String.valueOf(
                                    eventSequence.incrementAndGet()))
                            .name(eventName)
                            .data(data));
                } catch (IOException | IllegalStateException exception) {
                    remove(orderId, emitter);
                    emitter.completeWithError(exception);
                }
            }
        }
    }

    @Scheduled(fixedRate = 15_000)
    public void sendHeartbeats() {
        for (UUID orderId : emitters.keySet()) {
            send(orderId, "heartbeat",
                    Map.of("timestamp", OffsetDateTime.now().toString()));
        }
    }

    private void registerCleanup(UUID orderId, SseEmitter emitter) {
        Runnable cleanup = () -> remove(orderId, emitter);

        emitter.onCompletion(cleanup);
        emitter.onTimeout(cleanup);
        emitter.onError(error -> cleanup.run());
    }

    private void remove(UUID orderId, SseEmitter emitter) {
        synchronized (lockFor(orderId)) {
            CopyOnWriteArrayList<SseEmitter> orderEmitters =
                    emitters.get(orderId);

            if (orderEmitters == null) {
                return;
            }

            orderEmitters.remove(emitter);

            if (orderEmitters.isEmpty()) {
                emitters.remove(orderId, orderEmitters);
            }
        }
    }

    private Object lockFor(UUID orderId) {
        int index = (orderId.hashCode() & 0x7fffffff) % LOCK_STRIPES;
        return orderLocks[index];
    }
}
