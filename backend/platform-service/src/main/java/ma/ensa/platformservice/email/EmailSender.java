package ma.ensa.platformservice.email;

import java.util.Map;
import java.util.UUID;

/**
 * Sends an e-mail written from a template of the French dictionary ({@link EmailTemplates}). Called
 * inside the business transaction: the e-mail is only recorded (email_outbox + an EmailQueued
 * event) and delivered after commit, through the broker, so a rolled-back signup sends nothing and
 * a delivery failure never undoes the signup.
 */
public interface EmailSender {

    void send(UUID organizationId, String recipient, String template, Map<String, String> params);
}
