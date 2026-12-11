package ma.ensa.platformservice.billing;

import ma.ensa.platformservice.PostgresSupport;
import ma.ensa.platformservice.SignupTest;

import java.sql.Connection;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * An organization as the billing tests need it, written as superuser: plan, status, due date,
 * subscription, two sites (centre, maarif) and four active members (you = ORG_ADMIN, a second
 * admin, a manager, an agent), all explicitly assigned.
 */
public final class BillingFixture {

    public final UUID id = UUID.randomUUID();
    public final UUID siteCenter = UUID.randomUUID();
    public final UUID siteMaarif = UUID.randomUUID();
    public final UUID you = UUID.randomUUID();
    public final UUID admin = UUID.randomUUID();
    public final UUID manager = UUID.randomUUID();
    public final UUID agent = UUID.randomUUID();
    public final String youSubject = "subject-" + you;

    public static BillingFixture create(String plan, String status, String reason, String due) throws Exception {
        BillingFixture f = new BillingFixture();
        try (Connection c = PostgresSupport.superuser(); Statement s = c.createStatement()) {
            s.execute(("INSERT INTO organization (id, name, type, plan_code, status, suspension_reason, due_date, created_at)"
                    + " VALUES ('%s', 'Org %s', 'clinic', '%s', '%s', %s, %s, TIMESTAMPTZ '2026-10-01 09:00:00+00')")
                    .formatted(f.id, f.id, plan, status, reason == null ? "NULL" : "'" + reason + "'", due == null ? "NULL" : "DATE '" + due + "'"));
            s.execute("INSERT INTO subscription (organization_id, provider, created_at) VALUES ('%s', 'FAKE', now())".formatted(f.id));
            s.execute(site(f.siteCenter, f.id, "Centre", "2026-10-01"));
            s.execute(site(f.siteMaarif, f.id, "Maarif", "2026-10-02"));
            List<Object[]> members = new ArrayList<>();
            members.add(new Object[]{f.you, "ORG_ADMIN", "2026-10-01"});
            members.add(new Object[]{f.admin, "ORG_ADMIN", "2026-10-02"});
            members.add(new Object[]{f.manager, "MANAGER", "2026-10-03"});
            members.add(new Object[]{f.agent, "AGENT", "2026-10-04"});
            for (Object[] m : members) {
                s.execute(("INSERT INTO membership (id, organization_id, user_subject, email, display_name, role, email_verified, created_at)"
                        + " VALUES ('%s', '%s', 'subject-%s', '%s@org.test', 'member %s', '%s', true, TIMESTAMPTZ '%s 09:00:00+00')")
                        .formatted(m[0], f.id, m[0], m[0], m[0], m[1], m[2]));
                for (UUID site : List.of(f.siteCenter, f.siteMaarif)) {
                    s.execute("INSERT INTO membership_site (membership_id, site_id, organization_id) VALUES ('%s', '%s', '%s')".formatted(m[0], site, f.id));
                }
            }
        }
        return f;
    }

    private static String site(UUID id, UUID org, String name, String day) {
        return ("INSERT INTO site (id, organization_id, name, city, address, short_name, color, tint, opens_at, closes_at, created_at)"
                + " VALUES ('%s', '%s', '%s', 'Casablanca', 'A', 'S', '#1fa38a', '#e0f4ec', '09:00', '17:00', TIMESTAMPTZ '%s 09:00:00+00')")
                .formatted(id, org, name, day);
    }

    /** More agents (counted staff), assigned to the centre, created after the others. */
    public UUID[] addAgents(int n) throws Exception {
        UUID[] ids = new UUID[n];
        try (Connection c = PostgresSupport.superuser(); Statement s = c.createStatement()) {
            for (int i = 0; i < n; i++) {
                ids[i] = UUID.randomUUID();
                s.execute(("INSERT INTO membership (id, organization_id, user_subject, email, display_name, role, email_verified, created_at)"
                        + " VALUES ('%s', '%s', 'subject-%s', '%s@org.test', 'member %s', 'AGENT', true, TIMESTAMPTZ '2026-10-1%d 09:00:00+00')")
                        .formatted(ids[i], id, ids[i], ids[i], ids[i], 5 + i));
                s.execute("INSERT INTO membership_site (membership_id, site_id, organization_id) VALUES ('%s', '%s', '%s')".formatted(ids[i], siteCenter, id));
            }
        }
        return ids;
    }

    /** An organization with its ORG_ADMIN only (no site, no staff). */
    public static BillingFixture bare(String plan) throws Exception {
        BillingFixture f = new BillingFixture();
        try (Connection c = PostgresSupport.superuser(); Statement s = c.createStatement()) {
            s.execute(("INSERT INTO organization (id, name, type, plan_code, status, due_date, created_at)"
                    + " VALUES ('%s', 'Org %s', 'clinic', '%s', 'ACTIVE', DATE '2026-12-01', now())").formatted(f.id, f.id, plan));
            s.execute("INSERT INTO subscription (organization_id, provider, created_at) VALUES ('%s', 'FAKE', now())".formatted(f.id));
            s.execute(("INSERT INTO membership (id, organization_id, user_subject, email, display_name, role, email_verified, created_at)"
                    + " VALUES ('%s', '%s', 'subject-%s', '%s@org.test', 'member %s', 'ORG_ADMIN', true, now())").formatted(f.you, f.id, f.you, f.you, f.you));
        }
        return f;
    }

    /** An OPEN invoice, as the platform would have issued it. */
    public UUID openInvoice(String kind, String periodStart, String periodEnd, String due) throws Exception {
        UUID invoice = UUID.randomUUID();
        try (Connection c = PostgresSupport.superuser(); Statement s = c.createStatement()) {
            s.execute(("INSERT INTO invoice (id, organization_id, number, kind, plan_code, period_start, period_end, due_date, status, issued_at)"
                    + " SELECT '%s', '%s', 'F-%s', '%s', plan_code, DATE '%s', DATE '%s', DATE '%s', 'OPEN', now() FROM organization WHERE id = '%s'")
                    .formatted(invoice, id, invoice.toString().substring(0, 13), kind, periodStart, periodEnd, due, id));
        }
        return invoice;
    }

    public void sql(String sql) throws Exception {
        try (Connection c = PostgresSupport.superuser(); Statement s = c.createStatement()) {
            s.execute(sql.replace(":org", "'" + id + "'"));
        }
    }

    public Object value(String sql) throws Exception {
        return SignupTest.single(sql.replace(":org", "'" + id + "'"));
    }

    public long count(String sql) throws Exception {
        return SignupTest.count(sql.replace(":org", "'" + id + "'"));
    }

    public String status() throws Exception {
        Object reason = value("SELECT suspension_reason FROM organization WHERE id = :org");
        return value("SELECT status FROM organization WHERE id = :org") + (reason == null ? "" : "/" + reason);
    }
}
