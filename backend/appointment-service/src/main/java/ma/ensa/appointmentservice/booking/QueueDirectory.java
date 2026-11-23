package ma.ensa.appointmentservice.booking;

import ma.ensa.tiko.context.ContextSigner;
import ma.ensa.tiko.context.TenantContext;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.time.LocalTime;
import java.util.List;
import java.util.Map;

/**
 * The queue behind a QR code's public code, asked from queue-service (signed SERVICE call): its
 * organization, site, pace and weekly hours. The customer never sends an organization or a site.
 */
public interface QueueDirectory {

    record Queue(String organizationId, String siteId, Long queueId, String queueName, int avgServiceMinutes, List<Hours> hours) {
        public record Hours(int dayOfWeek, LocalTime opensAt, LocalTime closesAt) {
        }
    }

    /** @return null when no queue has this code */
    Queue byCode(String code);

    class Unavailable extends RuntimeException {
        public Unavailable(String message) {
            super(message);
        }
    }

    /** GET {queue-service}/internal/public-queues/{code}. */
    class Http implements QueueDirectory {

        private final ContextSigner signer;
        private final String queueUrl;
        private final RestClient http = RestClient.builder().build();

        public Http(ContextSigner signer, String queueUrl) {
            this.signer = signer;
            this.queueUrl = queueUrl.endsWith("/") ? queueUrl.substring(0, queueUrl.length() - 1) : queueUrl;
        }

        @Override
        public Queue byCode(String code) {
            String path = "/internal/public-queues/" + code;
            Map<String, String> headers = signer.sign(TenantContext.service("appointment-service"), "GET", path);
            try {
                // an unknown code is a 404: answered as null without reading the error body
                return http.get().uri(queueUrl + path).headers(h -> headers.forEach(h::set))
                        .exchange((request, response) -> {
                            int status = response.getStatusCode().value();
                            if (status == 404) {
                                return null;
                            }
                            if (status != 200) {
                                throw new Unavailable("queue-service answered " + status + " for a public code");
                            }
                            return response.bodyTo(Queue.class);
                        });
            } catch (RestClientException e) {
                throw new Unavailable("queue-service did not answer for a public code: " + e.getMessage());
            }
        }
    }
}
