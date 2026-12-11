package ma.ensa.appointmentservice.domain;

import ma.ensa.appointmentservice.web.Views.AppointmentView;
import ma.ensa.tiko.context.OrganizationStanding;
import ma.ensa.tiko.context.TenantContext;
import ma.ensa.tiko.context.TenantContextHolder;
import ma.ensa.appointmentservice.web.Views.BookRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.UUID;

import static ma.ensa.tiko.context.TenantContext.AGENT;
import static ma.ensa.tiko.context.TenantContext.MANAGER;
import static ma.ensa.tiko.context.TenantContext.ORG_ADMIN;

/**
 * The appointments of a site, for its staff. Isolation is NOT checked here: PostgreSQL row-level
 * security only lets the caller's organization and sites through (V2). Only the role is checked.
 */
@Service
@Transactional
public class AppointmentService {

    private final AppointmentRepository appointments;
    private final OrganizationStanding.Source standing;
    private final SlotCapacity capacity;
    private final BookingQueueClient queues;

    public AppointmentService(AppointmentRepository appointments, OrganizationStanding.Source standing, SlotCapacity capacity, BookingQueueClient queues) {
        this.appointments = appointments;
        this.standing = standing;
        this.capacity = capacity;
        this.queues = queues;
    }

    /**
     * Staff book for a customer. The organization's REAL status is asked from platform-service at
     * this moment, whatever the caller's token or context says: SUSPENDED, CANCELLED or not yet
     * paid, or a read-only site, books nothing. If the platform cannot answer, nothing is booked.
     */
    public AppointmentView book(BookRequest request) {
        TenantContext caller = TenantContextHolder.require().requireRole(AGENT, MANAGER, ORG_ADMIN);
        OrganizationStanding now;
        try {
            now = standing.standing(caller.organizationId(), request.siteId());
        } catch (OrganizationStanding.StandingUnavailableException e) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "PLATFORM_UNAVAILABLE");
        }
        if (!now.acceptsNewWork()) {
            String code = "SUSPENDED".equals(now.status()) ? "ORG_SUSPENDED"
                    : "ACTIVE".equals(now.status()) || "PAST_DUE".equals(now.status()) ? "READ_ONLY" : "ORG_NOT_ACTIVE";
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, code);
        }
        String name = request.customerName() == null || request.customerName().isBlank() ? null : request.customerName().trim();
        // row-level security refuses a site that is not one of the caller's (403)
        if (!caller.siteIds().contains(request.siteId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "FORBIDDEN");
        }
        var queue = queues.getForStaff(request.queueId(), caller.organizationId(), request.siteId());
        var nowInstant = java.time.Instant.now();
        var day = request.startsAt().atZone(java.time.ZoneId.of("Africa/Casablanca")).toLocalDate();
        if (!PublicBookingService.scheduled(queue, day, nowInstant).contains(request.startsAt())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "SLOT_UNAVAILABLE");
        }
        capacity.reserve(queue, request.startsAt());
        Appointment booked = new Appointment(caller.organizationId(), request.siteId(), request.queueId(),
                request.startsAt(), request.reason().trim(), name);
        booked.setExpectedDurationMinutes(queue.duration());
        booked.setBookedServiceName(queue.name());
        booked.setCustomerEmail(request.customerEmail() == null || request.customerEmail().isBlank() ? null : request.customerEmail().trim());
        return toView(appointments.saveAndFlush(booked));
    }

    private static void staff() {
        TenantContextHolder.require().requireRole(AGENT, MANAGER, ORG_ADMIN);
    }

    @Transactional(readOnly = true)
    public List<AppointmentView> bySite(String siteId) {
        staff();
        return appointments.findBySiteIdOrderByStartsAtAsc(siteId).stream().map(AppointmentService::toView).toList();
    }

    public AppointmentView cancel(UUID id) {
        return close(id, AppointmentStatus.CANCELLED);
    }

    public AppointmentView complete(UUID id) {
        return close(id, AppointmentStatus.COMPLETED);
    }

    public AppointmentView noShow(UUID id) {
        return close(id, AppointmentStatus.NO_SHOW);
    }

    private AppointmentView close(UUID id, AppointmentStatus outcome) {
        staff();
        // same answer for "does not exist" and "not yours": ids are not to be probed
        Appointment appointment = appointments.findByIdForUpdate(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "NOT_FOUND"));
        try {
            appointment.close(outcome);
        } catch (IllegalStateException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "INVALID_TRANSITION");
        }
        return toView(appointment);
    }

    /** Regular export (EXPORT module): the site's appointments as CSV. */
    @Transactional(readOnly = true)
    public String exportCsv(String siteId) {
        TenantContextHolder.require().requireRole(MANAGER, ORG_ADMIN);
        StringBuilder csv = new StringBuilder("starts_at;queue_id;reason;customer;status\n");
        for (Appointment a : appointments.findBySiteIdOrderByStartsAtAsc(siteId)) {
            csv.append(String.join(";", a.getStartsAt().toString(), String.valueOf(a.getQueueId()), cell(a.getReason()),
                    cell(a.getCustomerName()), a.getStatus().name())).append('\n');
        }
        return csv.toString();
    }

    /** The FULL export (every plan, ORG_ADMIN): every appointment of the organization. */
    @Transactional(readOnly = true)
    public List<java.util.Map<String, Object>> exportFull() {
        TenantContextHolder.require().requireRole(ORG_ADMIN);
        return appointments.findAllByOrderByStartsAtAsc().stream().map(a -> {
            java.util.Map<String, Object> row = new java.util.LinkedHashMap<>();
            row.put("id", a.getId());
            row.put("siteId", a.getSiteId());
            row.put("queueId", a.getQueueId());
            row.put("startsAt", a.getStartsAt());
            row.put("reason", a.getReason());
            row.put("customerName", a.getCustomerName());
            row.put("customerEmail", a.getCustomerEmail());
            row.put("status", a.getStatus());
            return row;
        }).toList();
    }

    private static String cell(String value) {
        return value == null ? "" : "\"" + value.replace("\"", "\"\"") + "\"";
    }

    static AppointmentView toView(Appointment a) {
        return new AppointmentView(a.getId(), a.getSiteId(), a.getQueueId(), a.getStartsAt(), a.getReason(), a.getStatus(), a.getCreatedAt(),
                a.getCustomerName());
    }
}
