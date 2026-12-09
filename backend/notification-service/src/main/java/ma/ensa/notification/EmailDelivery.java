package ma.ensa.notification;

import ma.ensa.tiko.context.ContextSigner;
import ma.ensa.tiko.context.EmailNoticeMessage;
import ma.ensa.tiko.context.TenantContext;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.UUID;

@Component
class EmailDelivery {
    private final ContextSigner signer;
    private final RestClient organizations;
    private final JsonMapper json = JsonMapper.builder().build();

    EmailDelivery(ContextSigner signer, @Value("${notification.organization-url}") String organizationUrl) {
        this.signer = signer;
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(2));
        factory.setReadTimeout(Duration.ofSeconds(3));
        this.organizations = RestClient.builder().baseUrl(organizationUrl).requestFactory(factory).build();
    }

    @RabbitListener(queues = EmailNoticeMessage.QUEUE)
    public void deliver(Message message) {
        EmailNoticeMessage notice = json.readValue(message.getBody(), EmailNoticeMessage.class);
        String path = "/internal/organizations/" + UUID.fromString(notice.organizationId()) + "/emails";
        var headers = signer.sign(TenantContext.service("notification-service"), "POST", path);
        var body = new EmailInput(notice.id(), notice.recipient(), notice.subject(), notice.body());
        try {
            organizations.post().uri(path).headers(target -> headers.forEach(target::set))
                    .body(body).retrieve().toBodilessEntity();
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().is4xxClientError() && e.getStatusCode().value() != 429) {
                throw new AmqpRejectAndDontRequeueException("Organization rejected notification delivery");
            }
            throw e;
        }
    }

    private record EmailInput(UUID deliveryId, String recipient, String subject, String body) {}
}
