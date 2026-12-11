package ma.ensa.platformservice.email;

import ma.ensa.tiko.context.TenantContext;
import ma.ensa.tiko.context.TenantDatabase;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.UUID;

@Component
class SmtpOutboxDispatch {
    private final JdbcClient jdbc;
    private final TenantDatabase tenants;
    private final TransactionTemplate tx;
    private final ObjectProvider<JavaMailSender> mail;
    private final String from;

    SmtpOutboxDispatch(JdbcClient jdbc, TenantDatabase tenants, TransactionTemplate tx,
                       ObjectProvider<JavaMailSender> mail, @Value("${tiko.mail.from:}") String from) {
        this.jdbc=jdbc;
        this.tenants=tenants;
        this.tx=tx;
        this.mail=mail;
        this.from=from;
    }

    private record Delivery(UUID id,String senderName,String recipient,String subject,String body) {}

    @Scheduled(fixedDelayString="${tiko.mail.poll-ms:3000}")
    void send() {
        if (from.isBlank()) return;
        var sender=mail.getIfAvailable();
        if (sender==null) return;
        var scope=new TenantContext("smtp-dispatch","","","","EMAIL_DISPATCH",List.of(),false);
        for (int i=0;i<10;i++) {
            if (!Boolean.TRUE.equals(tx.execute(status->tenants.as(scope,"",()->deliver(sender))))) break;
        }
    }

    private boolean deliver(JavaMailSender sender) {
        var delivery=jdbc.sql("""
                SELECT id,sender_name,recipient,subject,body FROM email_outbox
                WHERE smtp_accepted_at IS NULL AND attempts<8 AND next_attempt_at<=now()
                  AND created_at>now()-interval '48 hours'
                ORDER BY created_at,id LIMIT 1 FOR UPDATE SKIP LOCKED
                """).query(Delivery.class).optional().orElse(null);
        if (delivery==null) return false;
        try {
            var message=sender.createMimeMessage();
            var mime=new MimeMessageHelper(message,false,"UTF-8");
            if (delivery.senderName()==null) mime.setFrom(from);
            else mime.setFrom(from,delivery.senderName());
            mime.setTo(delivery.recipient());
            mime.setSubject(delivery.subject());
            mime.setText(delivery.body());
            sender.send(message);
            jdbc.sql("UPDATE email_outbox SET smtp_accepted_at=now(),attempts=attempts+1,last_error=NULL WHERE id=?")
                    .param(delivery.id()).update();
        } catch (org.springframework.mail.MailException | jakarta.mail.MessagingException | java.io.UnsupportedEncodingException failure) {
            jdbc.sql("""
                    UPDATE email_outbox SET attempts=attempts+1,last_error=?,
                        next_attempt_at=now()+make_interval(secs=>LEAST(1800,30*(1<<attempts))) WHERE id=?
                    """).params(failure.getClass().getSimpleName(),delivery.id()).update();
        }
        return true;
    }
}
