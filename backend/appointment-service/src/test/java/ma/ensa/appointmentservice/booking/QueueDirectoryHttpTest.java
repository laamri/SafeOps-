package ma.ensa.appointmentservice.booking;

import com.sun.net.httpserver.HttpServer;
import ma.ensa.tiko.context.ContextSigner;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalTime;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The real HTTP client to queue-service (the other tests use a fake): an unknown code is "not
 * found", not "unavailable"; a known code is read with its weekly hours; the call is signed.
 */
class QueueDirectoryHttpTest {

    HttpServer server;
    final AtomicReference<String> signature = new AtomicReference<>();

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/internal/public-queues/", exchange -> {
            signature.set(exchange.getRequestHeaders().getFirst("X-Auth-Signature"));
            String code = exchange.getRequestURI().getPath().substring("/internal/public-queues/".length());
            String body;
            int status;
            if (code.equals("known")) {
                status = 200;
                body = "{\"organizationId\":\"org-a\",\"siteId\":\"site-a\",\"queueId\":7,\"queueName\":\"Analyses\",\"avgServiceMinutes\":12,"
                        + "\"hours\":[{\"dayOfWeek\":1,\"opensAt\":\"08:30:00\",\"closesAt\":\"12:00:00\"}]}";
            } else if (code.equals("broken")) {
                status = 500;
                body = "{\"code\":\"ERROR\",\"status\":500}";
            } else {
                status = 404;
                body = "{\"code\":\"NOT_FOUND\",\"status\":404}";
            }
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    QueueDirectory.Http client() {
        return new QueueDirectory.Http(new ContextSigner("appointment-test-key-0123456789abcdef", Clock.systemUTC(), Duration.ofSeconds(30)),
                "http://127.0.0.1:" + server.getAddress().getPort());
    }

    @Test
    void anUnknownCodeIsNotFoundNotUnavailable() {
        assertThat(client().byCode("no-such-code")).isNull();
        assertThat(signature.get()).as("signed as a SERVICE caller").isNotBlank();
    }

    @Test
    void aKnownCodeIsReadWithItsHours() {
        QueueDirectory.Queue queue = client().byCode("known");
        assertThat(queue.organizationId()).isEqualTo("org-a");
        assertThat(queue.queueId()).isEqualTo(7L);
        assertThat(queue.hours()).singleElement().satisfies(h -> {
            assertThat(h.dayOfWeek()).isEqualTo(1);
            assertThat(h.opensAt()).isEqualTo(LocalTime.of(8, 30));
        });
    }

    @Test
    void anErrorOrNoAnswerIsUnavailable() {
        assertThatThrownBy(() -> client().byCode("broken")).isInstanceOf(QueueDirectory.Unavailable.class);
        server.stop(0);
        assertThatThrownBy(() -> client().byCode("known")).isInstanceOf(QueueDirectory.Unavailable.class);
    }
}
