package ma.ensa.platformservice.billing;

import ma.ensa.platformservice.billing.StatusMachine.State;
import ma.ensa.platformservice.email.EmailSender;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Billing e-mails to the organization's active ORG_ADMINs, through the existing e-mail outbox
 * (EmailSender). Each one is sent once per organization, code and reference date
 * (notification_log), so a daily job run twice sends nothing twice.
 * <p>
 * These go to the organization's administrators only, never to its end customers.
 */
@Component
public class Notifier {

    public enum Code { DUE_SOON, PAST_DUE, SUSPENDED, REACTIVATED, CANCELLED }

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.FRENCH);

    private final JdbcClient jdbc;
    private final Platform platform;
    private final EmailSender email;
    private final BillingCalendar calendar;
    private final Clock clock;

    public Notifier(JdbcClient jdbc, Platform platform, EmailSender email, BillingCalendar calendar, Clock clock) {
        this.jdbc = jdbc;
        this.platform = platform;
        this.email = email;
        this.calendar = calendar;
        this.clock = clock;
    }

    /** The e-mail that goes with a status change, if any. */
    void onTransition(UUID organizationId, State from, State to) {
        LocalDate due = platform.run(() -> jdbc.sql("SELECT due_date FROM organization WHERE id = ?").param(organizationId)
                .query(LocalDate.class).optional().orElse(null));
        LocalDate today = calendar.today();
        switch (to) {
            case PAST_DUE -> send(organizationId, Code.PAST_DUE, due == null ? today : due);
            case SUSPENDED_UNPAID, SUSPENDED_MANUAL -> send(organizationId, Code.SUSPENDED, today);
            case CANCELLED -> send(organizationId, Code.CANCELLED, today);
            case ACTIVE -> {
                if (from == State.PAST_DUE || from == State.SUSPENDED_UNPAID || from == State.SUSPENDED_MANUAL) {
                    send(organizationId, Code.REACTIVATED, today);
                }
            }
            default -> {
            }
        }
    }

    /** @return false when this notice was already sent for {@code ref} */
    public boolean send(UUID organizationId, Code code, LocalDate ref) {
        return platform.run(() -> {
            int fresh = jdbc.sql("INSERT INTO notification_log (organization_id, code, ref, sent_at) VALUES (?, ?, ?, ?) ON CONFLICT DO NOTHING")
                    .params(organizationId, code.name(), ref, OffsetDateTime.now(clock)).update();
            if (fresh == 0) {
                return false;
            }
            record Org(String name, LocalDate due) {
            }
            Org org = jdbc.sql("SELECT name, due_date FROM organization WHERE id = ?").param(organizationId)
                    .query((rs, i) -> new Org(rs.getString(1), rs.getObject(2, LocalDate.class))).single();
            List<String> admins = jdbc.sql("SELECT email FROM membership WHERE organization_id = ? AND role = 'ORG_ADMIN' AND active ORDER BY created_at")
                    .param(organizationId).query(String.class).list();
            String[] message = message(code, org.name(), org.due());
            for (String admin : admins) {
                email.send(organizationId, admin, message[0], message[1]);
            }
            return true;
        });
    }

    private String[] message(Code code, String organization, LocalDate due) {
        String dueText = due == null ? "" : DAY.format(due);
        return switch (code) {
            case DUE_SOON -> new String[]{"Votre prochaine échéance Tiko",
                    "Bonjour,\n\nL'abonnement de " + organization + " arrive à échéance le " + dueText
                            + ". Pensez à régler la facture depuis la page « Offre et paiement » de votre espace."};
            case PAST_DUE -> new String[]{"Paiement en attente",
                    "Bonjour,\n\nL'échéance du " + dueText + " de " + organization + " n'est pas encore réglée. Votre espace reste accessible "
                            + "pendant le délai de grâce, puis il sera suspendu. Réglez la facture depuis « Offre et paiement »."};
            case SUSPENDED -> new String[]{"Accès suspendu",
                    "Bonjour,\n\nL'accès de " + organization + " à Tiko est suspendu. Vos données sont conservées. "
                            + "Connectez-vous en administrateur pour en savoir plus."};
            case REACTIVATED -> new String[]{"Accès rétabli",
                    "Bonjour,\n\nMerci : l'accès de " + organization + " à Tiko est rétabli."};
            case CANCELLED -> new String[]{"Abonnement résilié",
                    "Bonjour,\n\nL'abonnement de " + organization + " est résilié. Vos données seront supprimées dans "
                            + "le délai annoncé, sauf les factures, conservées pour la comptabilité."};
        };
    }
}
