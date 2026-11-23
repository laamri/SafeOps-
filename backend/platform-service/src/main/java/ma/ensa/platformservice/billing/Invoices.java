package ma.ensa.platformservice.billing;

import ma.ensa.platformservice.config.PlatformProperties;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Invoices. Amounts in centimes of MAD; null while the plan price is not decided.
 * Every method runs in the PLATFORM context (the only one allowed to write billing rows).
 */
@Component
public class Invoices {

    public record Invoice(UUID id, UUID organizationId, String number, String kind, String plan, LocalDate periodStart,
                          LocalDate periodEnd, Integer amountMinor, String currency, LocalDate dueDate, String status,
                          OffsetDateTime issuedAt, OffsetDateTime paidAt) {
    }

    private final JdbcClient jdbc;
    private final Platform platform;
    private final Clock clock;
    private final Map<String, Integer> provisionalPrices = new HashMap<>();
    private final ma.ensa.tiko.messaging.Outbox outbox;

    public Invoices(JdbcClient jdbc, Platform platform, Clock clock, PlatformProperties properties, ma.ensa.tiko.messaging.Outbox outbox) {
        this.outbox = outbox;
        this.jdbc = jdbc;
        this.platform = platform;
        this.clock = clock;
        // "ESSENTIEL:19900,PRO:49900": for TEST mode only, while the plan table has no price
        String configured = properties.billing().provisionalPrices();
        if (configured != null) {
            for (String pair : configured.split(",")) {
                String[] kv = pair.trim().split(":");
                if (kv.length == 2 && !kv[0].isBlank()) {
                    provisionalPrices.put(kv[0].trim(), Integer.valueOf(kv[1].trim()));
                }
            }
        }
    }

    /** The monthly price of a plan, in centimes: the plan table first, then the provisional TEST prices, else null. */
    public Integer monthlyPrice(String plan) {
        Integer fromTable = platform.run(() -> jdbc.sql("SELECT monthly_price_minor FROM plan WHERE code = ?").param(plan)
                .query().listOfRows().stream().findFirst().map(row -> (Integer) row.get("monthly_price_minor")).orElse(null));
        return fromTable != null ? fromTable : provisionalPrices.get(plan);
    }

    /** Signup: from today to the end of the month, due today. */
    public Invoice firstMonth(UUID organizationId, String plan, LocalDate today) {
        return insert(organizationId, "FIRST_MONTH", plan, today, BillingCalendar.lastOfMonth(today),
                BillingCalendar.prorata(monthlyPrice(plan), today), today);
    }

    /** The full month starting on {@code due} (the 1st); created once (unique per period). */
    public Invoice monthly(UUID organizationId, String plan, LocalDate due) {
        return platform.run(() -> jdbc.sql("SELECT * FROM invoice WHERE organization_id = ? AND kind = 'MONTHLY' AND period_start = ?")
                .params(organizationId, due).query(Invoices::invoice).optional()
                .orElseGet(() -> insert(organizationId, "MONTHLY", plan, due, BillingCalendar.lastOfMonth(due), monthlyPrice(plan), due)));
    }

    /** Upgrade: the price difference for the rest of the month, payable with the next due date. */
    public Invoice upgrade(UUID organizationId, String from, String to, LocalDate today, LocalDate due) {
        Integer fromPrice = monthlyPrice(from);
        Integer toPrice = monthlyPrice(to);
        Integer difference = fromPrice == null || toPrice == null ? null : Math.max(0, toPrice - fromPrice);
        return insert(organizationId, "UPGRADE", to, today, BillingCalendar.lastOfMonth(today), BillingCalendar.prorata(difference, today),
                due == null || due.isBefore(today) ? today : due);
    }

    public List<Invoice> open(UUID organizationId) {
        return platform.run(() -> jdbc.sql("SELECT * FROM invoice WHERE organization_id = ? AND status = 'OPEN' ORDER BY due_date, issued_at")
                .param(organizationId).query(Invoices::invoice).list());
    }

    /** An OPEN invoice whose due date has come: the organization is late. */
    public boolean overdue(UUID organizationId, LocalDate day) {
        return platform.run(() -> jdbc.sql("SELECT count(*) FROM invoice WHERE organization_id = ? AND status = 'OPEN' AND due_date <= ?")
                .params(organizationId, day).query(Long.class).single()) > 0;
    }

    /** The oldest unpaid due date, if any. */
    public LocalDate oldestOverdue(UUID organizationId, LocalDate day) {
        return platform.run(() -> jdbc.sql("SELECT min(due_date) FROM invoice WHERE organization_id = ? AND status = 'OPEN' AND due_date <= ?")
                .params(organizationId, day).query(LocalDate.class).optional().orElse(null));
    }

    public void voidOpenFrom(UUID organizationId, LocalDate periodStart) {
        platform.run(() -> jdbc.sql("UPDATE invoice SET status = 'VOID' WHERE organization_id = ? AND status = 'OPEN' AND period_start >= ?")
                .params(organizationId, periodStart).update());
    }

    private Invoice insert(UUID organizationId, String kind, String plan, LocalDate start, LocalDate end, Integer amount, LocalDate due) {
        return platform.run(() -> {
            UUID id = UUID.randomUUID();
            long sequence = jdbc.sql("SELECT nextval('invoice_number_seq')").query(Long.class).single();
            String number = "TK-%d-%06d".formatted(start.getYear(), sequence);
            jdbc.sql("""
                            INSERT INTO invoice (id, organization_id, number, kind, plan_code, period_start, period_end, amount_minor, due_date, status, issued_at)
                            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 'OPEN', ?)""")
                    .params(id, organizationId, number, kind, plan, start, end, amount, due, OffsetDateTime.now(clock)).update();
            Invoice issued = jdbc.sql("SELECT * FROM invoice WHERE id = ?").param(id).query(Invoices::invoice).single();
            // for an accounting connector (Odoo, docs/ODOO_HOOK.md): organization-level data only
            java.util.Map<String, Object> event = new java.util.LinkedHashMap<>();
            event.put("invoiceId", id.toString());
            event.put("number", number);
            event.put("kind", kind);
            event.put("plan", plan);
            event.put("periodStart", start.toString());
            event.put("periodEnd", end.toString());
            event.put("amountMinor", amount);
            event.put("currency", issued.currency());
            event.put("dueDate", due.toString());
            outbox.add(ma.ensa.tiko.messaging.EventTypes.INVOICE_ISSUED, 1, organizationId.toString(), event);
            return issued;
        });
    }

    public static Invoice invoiceRow(ResultSet rs, int i) throws SQLException {
        return invoice(rs, i);
    }

    static Invoice invoice(ResultSet rs, int i) throws SQLException {
        return new Invoice((UUID) rs.getObject("id"), (UUID) rs.getObject("organization_id"), rs.getString("number"), rs.getString("kind"),
                rs.getString("plan_code"), rs.getObject("period_start", LocalDate.class), rs.getObject("period_end", LocalDate.class),
                (Integer) rs.getObject("amount_minor"), rs.getString("currency"), rs.getObject("due_date", LocalDate.class),
                rs.getString("status"), rs.getObject("issued_at", OffsetDateTime.class), rs.getObject("paid_at", OffsetDateTime.class));
    }
}
