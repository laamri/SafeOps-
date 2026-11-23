package ma.ensa.platformservice.email;

import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;

import java.nio.charset.StandardCharsets;

/**
 * Real delivery over SMTP (platform.email.mode=smtp). The server and its credentials come from the
 * environment only (SMTP_HOST, SMTP_PORT, SMTP_USERNAME, SMTP_PASSWORD, SMTP_STARTTLS, SMTP_FROM):
 * nothing in the repository. Plain-text UTF-8 e-mails. A refusal or a timeout is thrown: the broker
 * delivers the event again later, up to the retry limit.
 */
public class SmtpMailTransport implements EmailDelivery.MailTransport {

    private final JavaMailSender mail;
    private final String from;

    public SmtpMailTransport(JavaMailSender mail, String from) {
        if (from == null || from.isBlank()) {
            throw new IllegalStateException("platform.email.from (SMTP_FROM) is required with platform.email.mode=smtp");
        }
        this.mail = mail;
        this.from = from;
    }

    @Override
    public void deliver(String recipient, String subject, String body) throws Exception {
        MimeMessage message = mail.createMimeMessage();
        MimeMessageHelper helper = new MimeMessageHelper(message, false, StandardCharsets.UTF_8.name());
        helper.setFrom(new InternetAddress(from, "Tiko", StandardCharsets.UTF_8.name()));
        helper.setTo(recipient);
        helper.setSubject(subject);
        helper.setText(body, false);
        mail.send(message);
    }
}
