package ma.ensa.notification;

import ma.ensa.tiko.context.QueueChanged;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;

@Component
class LiveFeed {
    record Scope(String organization, Long queue, UUID ticket) {
        boolean includes(QueueChanged event) {
            return organization.equals(event.organizationId()) && (ticket == null
                    || ticket.equals(event.ticketId()) || event.queueId() == null || Objects.equals(queue, event.queueId()));
        }
    }

    private record Entry(long cursor, QueueChanged event) {}
    private record Listener(Scope scope, SseEmitter emitter) {}
    private static final int HISTORY_LIMIT = 1024;
    private final String instance = UUID.randomUUID().toString();
    private final JsonMapper json = JsonMapper.builder().build();
    private final Deque<Entry> history = new ArrayDeque<>();
    private final Set<UUID> seen = new LinkedHashSet<>();
    private final Set<Listener> listeners = new HashSet<>();
    private long cursor;

    @RabbitListener(queues = QueueChanged.QUEUE)
    public void accept(Message message) {
        QueueChanged event;
        try {
            event = json.readValue(message.getBody(), QueueChanged.class);
            if (event.version() != 1 || event.id() == null || event.organizationId() == null) {
                throw new IllegalArgumentException("Unsupported event");
            }
        } catch (RuntimeException invalid) {
            throw new AmqpRejectAndDontRequeueException("Invalid queue event", invalid);
        }
        publish(event);
    }

    synchronized void publish(QueueChanged event) {
        if (!seen.add(event.id())) return;
        if (seen.size() > 4096) seen.remove(seen.iterator().next());
        var entry = new Entry(++cursor, event);
        history.addLast(entry);
        if (history.size() > HISTORY_LIMIT) history.removeFirst();
        for (var listener : List.copyOf(listeners)) {
            if (listener.scope().includes(event)) send(listener, "change", entry.cursor());
        }
    }

    synchronized SseEmitter open(Scope scope, String lastId) {
        if (listeners.size() >= 256) {
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE);
        }
        // Short connections revalidate JWT, membership and ticket access on reconnect.
        var emitter = new SseEmitter(25_000L);
        var listener = new Listener(scope, emitter);
        emitter.onCompletion(() -> remove(listener));
        emitter.onTimeout(() -> remove(listener));
        emitter.onError(error -> remove(listener));
        listeners.add(listener);
        long last = readCursor(lastId);
        long oldest = history.isEmpty() ? cursor + 1 : history.getFirst().cursor();
        if (last < oldest - 1 || last > cursor) {
            send(listener, "reset", cursor);
        } else {
            for (var entry : history) {
                if (entry.cursor() > last && scope.includes(entry.event())) send(listener, "change", entry.cursor());
            }
            send(listener, "ready", cursor);
        }
        return emitter;
    }

    private long readCursor(String value) {
        String prefix = instance + ":";
        if (value == null || !value.startsWith(prefix)) return -1;
        try { return Long.parseLong(value.substring(prefix.length())); }
        catch (NumberFormatException invalid) { return -1; }
    }

    private synchronized void remove(Listener listener) { listeners.remove(listener); }

    private void send(Listener listener, String name, long offset) {
        try {
            listener.emitter().send(SseEmitter.event().name(name).id(instance + ":" + offset).data("{}").reconnectTime(1500L));
        } catch (IOException | IllegalStateException disconnected) {
            remove(listener);
            listener.emitter().complete();
        }
    }
}
