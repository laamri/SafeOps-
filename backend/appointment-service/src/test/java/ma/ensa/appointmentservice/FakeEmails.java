package ma.ensa.appointmentservice;

import ma.ensa.tiko.context.OrganizationEmails;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/** The platform's e-mail outbox, in the tests: what was sent, in order. */
@Component
public class FakeEmails implements OrganizationEmails {

    public record Sent(String organizationId, String recipient, String subject, String body) {
    }

    public static final List<Sent> SENT = new CopyOnWriteArrayList<>();

    @Override
    public void send(String organizationId, String recipient, String subject, String body) {
        SENT.add(new Sent(organizationId, recipient, subject, body));
    }
}
