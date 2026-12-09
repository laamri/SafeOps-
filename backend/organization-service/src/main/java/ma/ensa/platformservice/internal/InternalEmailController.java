package ma.ensa.platformservice.internal;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import ma.ensa.platformservice.billing.Platform;
import ma.ensa.platformservice.email.EmailSender;
import ma.ensa.platformservice.web.ApiException;
import ma.ensa.tiko.context.Module;
import ma.ensa.tiko.context.TenantContextHolder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;
import java.util.UUID;

/**
 * Backend-to-backend only (/internal/**, SERVICE callers): queue-service and appointment-service
 * send their customer e-mails ("bientôt votre tour", appointment reminders) through the
 * platform's one EmailSender (still the simulated outbox).
 */
@RestController
@RequestMapping("/internal/organizations")
public class InternalEmailController {

    public record EmailInput(@NotBlank @Email @Size(max = 254) String recipient, @NotBlank @Size(max = 200) String subject,
                             @NotBlank @Size(max = 4000) String body, UUID deliveryId) {
    }

    private final EmailSender email;
    private final Platform platform;
    private final JdbcClient jdbc;

    public InternalEmailController(EmailSender email, Platform platform, JdbcClient jdbc) {
        this.email = email;
        this.platform = platform;
        this.jdbc = jdbc;
    }

    @Module(Module.NONE)
    @PostMapping("/{organizationId}/emails")
    @Transactional
    public Map<String, Boolean> send(@PathVariable UUID organizationId, @Valid @RequestBody EmailInput input) {
        String caller = TenantContextHolder.require().subject();
        platform.run(() -> {
            String organizationName = jdbc.sql("SELECT COALESCE(workspace_name, name) FROM organization WHERE id = ?").param(organizationId)
                    .query(String.class).optional()
                    .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND"));
            if (input.deliveryId() != null) {
                if (!"notification-service".equals(caller)) {
                    throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN");
                }
                int inserted = jdbc.sql("INSERT INTO email_notice_receipt (id, organization_id) VALUES (?, ?) ON CONFLICT DO NOTHING")
                        .params(input.deliveryId(), organizationId).update();
                if (inserted == 0) return;
            }
            email.send(organizationId, organizationName, input.recipient(), input.subject(), input.body());
        });
        return Map.of("queued", true);
    }
}
