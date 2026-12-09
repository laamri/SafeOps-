package ma.ensa.notification;

import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.context.WebServerApplicationContext;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Regression: the service ran with spring.main.web-application-type=none, so the SSE live feed the
 * gateway routes to (port 8090) was never served and every stream answered 500 at the gateway.
 * The citizen's ticket stream must also be a public path (the ticket id is the capability).
 */
class LiveFeedServerTest {
    @Test
    void theLiveFeedIsServedAndTheTicketStreamIsPublic() throws Exception {
        try (var context = new SpringApplicationBuilder(NotificationApplication.class).run(
                "--server.port=0",
                "--spring.rabbitmq.listener.simple.auto-startup=false",
                "--spring.rabbitmq.dynamic=false",
                "--spring.rabbitmq.password=test",
                "--notification.queue-url=http://127.0.0.1:9",
                "--tiko.context.key=notification-integration-test-local-key")) {
            assertThat(context).isInstanceOf(WebServerApplicationContext.class);
            assertThat(context.getEnvironment().getProperty("server.port", "8090")).isNotBlank();
            int port = ((WebServerApplicationContext) context).getWebServer().getPort();
            var client = HttpClient.newHttpClient();
            // no caller: the staff stream is refused by the context filter ...
            var staff = client.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/live/organization")).build(),
                    HttpResponse.BodyHandlers.discarding());
            assertThat(staff.statusCode()).isEqualTo(401);
            // ... the ticket stream is not (queue-service unreachable here: 503, never 401)
            var ticket = client.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port
                    + "/api/public/live/tickets/00000000-0000-0000-0000-000000000001")).build(), HttpResponse.BodyHandlers.discarding());
            assertThat(ticket.statusCode()).isEqualTo(503);
        }
    }
}
