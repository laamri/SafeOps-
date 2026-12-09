package ma.ensa.appointmentservice.domain;

import ma.ensa.tiko.context.Module;
import ma.ensa.tiko.context.OrganizationEmails;
import ma.ensa.tiko.context.OrganizationStanding;
import ma.ensa.tiko.context.TenantContext;
import ma.ensa.tiko.context.TenantDatabase;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;

/**
 * Reminder e-mails (REMINDERS module, Pro and Multi-sites): every hour, the booked appointments
 * starting within the next 24 hours, with an e-mail and not reminded yet, get one reminder
 * through the platform's e-mail outbox - when the organization's plan (asked from the platform
 * at that moment) has REMINDERS and the organization may work. Sent once (reminder_sent_at).
 */
@Component
public class ReminderJob {

    private static final Logger log = LoggerFactory.getLogger(ReminderJob.class);
    static final TenantContext JOB = new TenantContext("appointment-service", "", "", "", "REMINDER_JOB", List.of(), false);
    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("EEEE d MMMM 'à' HH:mm", Locale.FRENCH)
            .withZone(ZoneId.of("Africa/Casablanca"));

    private final AppointmentRepository appointments;
    private final TenantDatabase tenants;
    private final TransactionTemplate tx;
    private final OrganizationStanding.Source standing;
    private final OrganizationEmails emails;

    public ReminderJob(AppointmentRepository appointments, TenantDatabase tenants, TransactionTemplate tx,
                       OrganizationStanding.Source standing, OrganizationEmails emails) {
        this.appointments = appointments;
        this.tenants = tenants;
        this.tx = tx;
        this.standing = standing;
        this.emails = emails;
    }

    @Scheduled(cron = "${appointment.reminders.cron:0 0 * * * *}", zone = "Africa/Casablanca")
    public void hourly() {
        log.info("appointment reminders: {} sent", run(Instant.now()));
    }

    public int run(Instant now) {
        Integer sent = tx.execute(status -> tenants.as(JOB, "", () -> {
            int count = 0;
            for (Appointment a : appointments.findByStatusAndReminderSentAtIsNullAndCustomerEmailIsNotNullAndStartsAtBetween(
                    AppointmentStatus.BOOKED, now, now.plus(Duration.ofHours(24)))) {
                OrganizationStanding org;
                try {
                    org = standing.standing(a.getOrganizationId(), a.getSiteId());
                } catch (OrganizationStanding.StandingUnavailableException e) {
                    continue; // asked again at the next run
                }
                if (!org.hasModule(Module.REMINDERS) || !org.acceptsNewWork()) {
                    continue;
                }
                try {
                    emails.send(a.getOrganizationId(), a.getCustomerEmail(), "Rappel de votre rendez-vous",
                            "Bonjour" + (a.getCustomerName() == null ? "" : " " + a.getCustomerName()) + ",\n\nNous vous rappelons votre rendez-vous "
                                    + WHEN.format(a.getStartsAt()) + " (" + a.getReason() + ").");
                    a.markReminded(now);
                    count++;
                } catch (RuntimeException e) {
                    log.warn("reminder not sent for appointment {}: {}", a.getId(), e.getMessage());
                }
            }
            // write while the job's database context is still the one in force (row-level security)
            appointments.flush();
            return count;
        }));
        return sent == null ? 0 : sent;
    }
}
