package ma.ensa.appointmentservice.domain;

import ma.ensa.tiko.context.TenantContext;
import ma.ensa.tiko.context.TenantDatabase;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Closes a checked-in appointment once its ticket is over: the agent ends the service in the queue
 * ("served"), and the appointment becomes COMPLETED; a missed call gives NO_SHOW, a cancelled ticket
 * CANCELLED. The customer has nothing to confirm. Runs every few seconds across organizations; each
 * ticket is read by the queue service inside its own organization.
 */
@Component
public class TicketOutcomeJob {

    private static final Logger log = LoggerFactory.getLogger(TicketOutcomeJob.class);
    static final TenantContext JOB = new TenantContext("appointment-service", "", "", "", "TICKET_OUTCOME_JOB", List.of(), false);

    private final AppointmentRepository appointments;
    private final TenantDatabase tenants;
    private final TransactionTemplate tx;
    private final BookingQueueClient queues;

    public TicketOutcomeJob(AppointmentRepository appointments, TenantDatabase tenants, TransactionTemplate tx, BookingQueueClient queues) {
        this.appointments = appointments;
        this.tenants = tenants;
        this.tx = tx;
        this.queues = queues;
    }

    @Scheduled(fixedDelayString = "${appointment.ticket-outcomes.poll-ms:5000}", initialDelayString = "${appointment.ticket-outcomes.poll-ms:5000}")
    public void poll() {
        try {
            int closed = run();
            if (closed > 0) log.info("appointments closed from their tickets: {}", closed);
        } catch (RuntimeException failure) {
            // the queue service is unreachable: asked again at the next run
            log.warn("appointment ticket outcomes will retry: {} {}", failure.getClass().getSimpleName(), failure.getMessage());
        }
    }

    public int run() {
        Integer closed = tx.execute(status -> tenants.as(JOB, "", () -> {
            List<Appointment> checkedIn = appointments.findTop200ByStatusAndTicketIdIsNotNullOrderByStartsAtAsc(AppointmentStatus.BOOKED);
            if (checkedIn.isEmpty()) return 0;
            Map<UUID, Appointment> byId = checkedIn.stream().collect(Collectors.toMap(Appointment::getId, Function.identity()));
            int count = 0;
            for (BookingQueueClient.Outcome outcome : queues.outcomes(checkedIn.stream()
                    .map(a -> new BookingQueueClient.CheckedIn(a.getId(), a.getTicketId(), a.getOrganizationId(), a.getSiteId())).toList())) {
                Appointment appointment = byId.get(outcome.appointmentId());
                AppointmentStatus next = switch (outcome.status()) {
                    case "SERVED" -> AppointmentStatus.COMPLETED;
                    case "NO_SHOW" -> AppointmentStatus.NO_SHOW;
                    case "CANCELLED" -> AppointmentStatus.CANCELLED;
                    default -> null;
                };
                if (appointment == null || next == null) continue;
                appointment.close(next);
                count++;
            }
            // write while the job's database context is still the one in force (row-level security)
            appointments.flush();
            return count;
        }));
        return Objects.requireNonNullElse(closed, 0);
    }
}
