package ma.ensa.platformservice.email;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * SIMULATED delivery: nothing leaves the platform. The e-mail stays readable in email_outbox (the
 * signup page shows its own). The log names no recipient and no content (they hold tokens).
 */
@Component
public class SimulatedMailTransport implements EmailDelivery.MailTransport {

    private static final Logger log = LoggerFactory.getLogger(SimulatedMailTransport.class);

    @Override
    public void deliver(String recipient, String subject, String body) {
        log.info("simulated e-mail delivery: nothing sent ({} characters)", body.length());
    }
}
