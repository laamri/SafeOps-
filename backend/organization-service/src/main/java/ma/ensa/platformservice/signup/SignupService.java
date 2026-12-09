package ma.ensa.platformservice.signup;

import ma.ensa.platformservice.organization.Handles;

import ma.ensa.platformservice.billing.BillingCalendar;
import ma.ensa.platformservice.billing.Invoices;
import ma.ensa.platformservice.billing.Invoices.Invoice;
import ma.ensa.platformservice.billing.Payments;
import ma.ensa.platformservice.billing.Platform;
import ma.ensa.platformservice.billing.provider.PaymentProvider;
import ma.ensa.platformservice.config.PlatformProperties;
import ma.ensa.platformservice.email.EmailSender;
import ma.ensa.platformservice.identity.IdentityProvider;
import ma.ensa.platformservice.signup.SignupDtos.Checkout;
import ma.ensa.platformservice.signup.SignupDtos.OutboxMessage;
import ma.ensa.platformservice.signup.SignupDtos.SignupCreated;
import ma.ensa.platformservice.signup.SignupDtos.SignupRequest;
import ma.ensa.platformservice.signup.SignupDtos.SignupStatus;
import ma.ensa.platformservice.web.ApiException;
import ma.ensa.tiko.context.TenantContext;
import ma.ensa.tiko.context.TenantDatabase;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.temporal.TemporalAdjusters;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Signup: a new organization (PENDING_PAYMENT) and its first ORG_ADMIN, then e-mail verification.
 * The account is created in the identity provider first; if the database work then fails, the
 * account is deleted again, so a failed signup leaves nothing behind.
 */
@Service
public class SignupService {

    static final Duration VERIFICATION_LIFETIME = Duration.ofHours(48);
    static final Duration SESSION_LIFETIME = Duration.ofDays(7);

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final IdentityProvider identity;
    private final EmailSender email;
    private final PlatformProperties properties;
    private final Clock clock;
    private final TenantDatabase tenants;
    private final Invoices invoices;
    private final Payments payments;
    private final PaymentProvider provider;

    public SignupService(JdbcClient jdbc, TransactionTemplate tx, IdentityProvider identity, EmailSender email,
                         PlatformProperties properties, Clock clock, TenantDatabase tenants, Invoices invoices, Payments payments,
                         PaymentProvider provider) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.identity = identity;
        this.email = email;
        this.properties = properties;
        this.clock = clock;
        this.tenants = tenants;
        this.invoices = invoices;
        this.payments = payments;
        this.provider = provider;
    }

    /** The platform acting inside one organization (row-level security lets it see that organization only). */
    static TenantContext inside(UUID organizationId) {
        return new TenantContext("platform", "", organizationId.toString(), "", TenantContext.ORG_ADMIN, List.of(), false);
    }

    /** No organization yet: only the row matching the secret being redeemed is visible. */
    static final TenantContext REDEEMING = new TenantContext("platform", "", "", "", "", List.of(), false);

    public SignupCreated signup(SignupRequest request) {
        String address = request.email().trim().toLowerCase(Locale.ROOT);
        String name = request.adminName().trim();
        String subject = identity.createUser(address, name, request.password());
        try {
            UUID organizationId = UUID.randomUUID();
            // every row of the new organization is written as that organization (WITH CHECK)
            return tx.execute(status -> tenants.as(inside(organizationId), "",
                    () -> createOrganization(organizationId, request, address, name, subject)));
        } catch (RuntimeException e) {
            identity.deleteUserQuietly(subject);
            throw e;
        }
    }

    private SignupCreated createOrganization(UUID organizationId, SignupRequest request, String address, String name, String subject) {
        OffsetDateTime now = OffsetDateTime.now(clock);
        UUID membershipId = UUID.randomUUID();
        UUID signupId = UUID.randomUUID();
        String verificationToken = Tokens.newToken();
        String signupToken = Tokens.newToken();

        // the readable address (fit.tiko.ma); when taken, the name plus the start of the id
        String readable = Handles.suggest(request.organizationName());
        String insert = "INSERT INTO organization (id, name, type, plan_code, status, created_at, handle) "
                + "VALUES (?, ?, ?, ?, 'PENDING_PAYMENT', ?, ?) ON CONFLICT (handle) DO NOTHING";
        int created = 0;
        for (String handle : java.util.stream.Stream.of(readable, Handles.suffixed(readable, organizationId),
                "org-" + organizationId.toString().replace("-", "").substring(0, 16)).filter(Handles::isValid).toList()) {
            created = jdbc.sql(insert).params(organizationId, request.organizationName().trim(), request.type(),
                    request.plan(), now, handle).update();
            if (created == 1) break;
        }
        if (created == 0) throw new ApiException(HttpStatus.CONFLICT, "HANDLE_TAKEN");
        jdbc.sql("INSERT INTO membership (id, organization_id, user_subject, email, display_name, role, created_at) VALUES (?, ?, ?, ?, ?, 'ORG_ADMIN', ?)")
                .params(membershipId, organizationId, subject, address, name, now).update();
        jdbc.sql("INSERT INTO email_verification (token_hash, membership_id, organization_id, expires_at) VALUES (?, ?, ?, ?)")
                .params(Tokens.hash(verificationToken), membershipId, organizationId, now.plus(VERIFICATION_LIFETIME)).update();
        jdbc.sql("INSERT INTO signup_session (id, organization_id, token_hash, expires_at) VALUES (?, ?, ?, ?)")
                .params(signupId, organizationId, Tokens.hash(signupToken), now.plus(SESSION_LIFETIME)).update();
        audit(organizationId, "Plateforme", "ORG_CREATED", "Inscription en ligne, en attente de paiement");
        // billing rows are written by the platform only
        tenants.as(Platform.CONTEXT, "", () -> {
            jdbc.sql("INSERT INTO subscription (organization_id, provider, created_at) VALUES (?, ?, ?)")
                    .params(organizationId, provider.code(), now).update();
            return invoices.firstMonth(organizationId, request.plan(), LocalDate.now(clock));
        });

        String link = properties.publicUrl() + "/signup/verify?token=" + verificationToken;
        email.send(organizationId, address, "Confirmez votre adresse e-mail",
                "Bonjour " + name + ",\n\nConfirmez votre adresse pour continuer l'inscription de "
                        + request.organizationName().trim() + " :\n" + link + "\n\nCe lien expire dans 48 heures.");
        return new SignupCreated(signupId, signupToken, organizationId, "PENDING_PAYMENT");
    }

    /** Uses a verification token once; marks the membership and the account verified. */
    public void verify(String token) {
        tx.executeWithoutResult(status -> {
            OffsetDateTime now = OffsetDateTime.now(clock);
            String hash = Tokens.hash(token);
            // 1. redeem the secret: only the verification row with this hash is visible
            Map<String, Object> row = tenants.as(REDEEMING, hash, () -> jdbc.sql("""
                            SELECT membership_id, organization_id FROM email_verification
                            WHERE token_hash = ? AND used_at IS NULL AND expires_at > ? FOR UPDATE""")
                    .params(hash, now)
                    .query().listOfRows().stream().findFirst().orElseThrow(() -> new ApiException(HttpStatus.BAD_REQUEST, "INVALID_TOKEN")));
            UUID organizationId = (UUID) row.get("organization_id");
            // 2. act inside that organization only
            tenants.as(inside(organizationId), "", () -> {
                jdbc.sql("UPDATE email_verification SET used_at = ? WHERE token_hash = ?").params(now, hash).update();
                String subject = jdbc.sql("UPDATE membership SET email_verified = true WHERE id = ? RETURNING user_subject")
                        .param(row.get("membership_id")).query(String.class).single();
                audit(organizationId, "Plateforme", "EMAIL_VERIFIED", "");
                identity.markEmailVerified(subject);
                return null;
            });
        });
    }

    public SignupStatus status(UUID signupId, String signupToken) {
        UUID organizationId = organizationOf(signupId, signupToken);
        Map<String, Object> row = tenants.as(inside(organizationId), "", () -> jdbc.sql("""
                        SELECT o.name, o.type, o.plan_code, o.status, p.monthly_price_minor, m.email, m.email_verified
                        FROM organization o JOIN plan p ON p.code = o.plan_code
                        JOIN membership m ON m.organization_id = o.id AND m.role = 'ORG_ADMIN'
                        WHERE o.id = ? ORDER BY m.created_at LIMIT 1""")
                .param(organizationId).query().listOfRows().stream().findFirst().orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND")));
        Invoice first = tenants.as(Platform.CONTEXT, "", () -> jdbc.sql(
                        "SELECT * FROM invoice WHERE organization_id = ? AND kind = 'FIRST_MONTH'")
                .param(organizationId).query(Invoices::invoiceRow).single());
        return new SignupStatus(organizationId, (String) row.get("name"), (String) row.get("type"), (String) row.get("plan_code"),
                (String) row.get("status"), (String) row.get("email"), (Boolean) row.get("email_verified"),
                checkout(first, invoices.monthlyPrice((String) row.get("plan_code"))));
    }

    /** First month pro rata from the signup day (Africa/Casablanca) to the end of the month, then every 1st. */
    static Checkout checkout(Invoice first, Integer monthlyPriceMinor) {
        LocalDate start = first.periodStart();
        return new Checkout(first.plan(), monthlyPriceMinor, first.amountMinor(), start, first.periodEnd(),
                BillingCalendar.remainingDays(start), start.lengthOfMonth(), BillingCalendar.firstOfNextMonth(start));
    }

    /**
     * Opens the payment provider's checkout for the first month (Stripe TEST mode, or the fake
     * provider's simulated page). The organization becomes ACTIVE only when the provider's signed
     * event arrives, never because the browser came back from the payment page.
     */
    public Payments.Started startCheckout(UUID signupId, String signupToken) {
        UUID organizationId = organizationOf(signupId, signupToken);
        record State(String status, String plan, boolean verified) {
        }
        State state = tenants.as(inside(organizationId), "", () -> jdbc.sql("""
                        SELECT o.status, o.plan_code, bool_or(m.email_verified) AS verified FROM organization o
                        JOIN membership m ON m.organization_id = o.id AND m.role = 'ORG_ADMIN'
                        WHERE o.id = ? GROUP BY o.status, o.plan_code""")
                .param(organizationId).query((rs, i) -> new State(rs.getString(1), rs.getString(2), rs.getBoolean(3))).single());
        if (!state.verified()) {
            throw new ApiException(HttpStatus.CONFLICT, "EMAIL_NOT_VERIFIED");
        }
        if (!"PENDING_PAYMENT".equals(state.status())) {
            throw new ApiException(HttpStatus.CONFLICT, "NOT_PENDING_PAYMENT");
        }
        return payments.startCheckout(organizationId, "Tiko " + state.plan() + " - premier mois",
                properties.publicUrl() + "/signup/activating", properties.publicUrl() + "/signup/payment");
    }

    /** SIMULATED e-mail only: the unfinished signup may read the messages it was sent. */
    public List<OutboxMessage> outbox(UUID signupId, String signupToken) {
        if (!properties.email().simulated()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND");
        }
        UUID organizationId = organizationOf(signupId, signupToken);
        return tenants.as(inside(organizationId), "", () -> jdbc.sql("SELECT recipient, subject, body FROM email_outbox WHERE organization_id = ? ORDER BY created_at")
                .param(organizationId).query(OutboxMessage.class).list());
    }

    /** The signup session the browser holds; same answer for "unknown" and "wrong token". */
    UUID organizationOf(UUID signupId, String signupToken) {
        if (signupToken == null || signupToken.isBlank()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND");
        }
        // only the session row with this id is visible, and the token must match
        return tenants.as(REDEEMING, signupId.toString(), () -> jdbc.sql(
                        "SELECT organization_id FROM signup_session WHERE id = ? AND token_hash = ? AND expires_at > ?")
                .params(signupId, Tokens.hash(signupToken), OffsetDateTime.now(clock))
                .query(UUID.class).optional()
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND")));
    }

    private void audit(UUID organizationId, String actor, String code, String detail) {
        jdbc.sql("INSERT INTO audit_log (id, organization_id, at, actor, code, detail) VALUES (?, ?, ?, ?, ?, ?)")
                .params(UUID.randomUUID(), organizationId, OffsetDateTime.now(clock), actor, code, detail).update();
    }
}
