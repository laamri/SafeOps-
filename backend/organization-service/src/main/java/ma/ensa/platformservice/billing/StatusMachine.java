package ma.ensa.platformservice.billing;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * THE organization status state machine. One table of allowed transitions; every status change
 * of the platform goes through {@link #apply}. A transition that is not in the table is refused
 * and written to the audit log with the code TRANSITION_REFUSED (details: "EVENT FROM -> TO").
 * <p>
 * Only the platform calls it: the signed payment webhook, the daily job and the provider's
 * SUPER_ADMIN actions. No screen and no business service writes the status (the database refuses
 * it outside the PLATFORM context, see V3).
 */
@Component
public class StatusMachine {

    /** organization.status + suspension_reason, as one state. */
    public enum State {
        PENDING_PAYMENT, ACTIVE, PAST_DUE, SUSPENDED_UNPAID, SUSPENDED_MANUAL, CANCELLED;

        public static State of(String status, String reason) {
            if ("SUSPENDED".equals(status)) {
                return "MANUAL".equals(reason) ? SUSPENDED_MANUAL : SUSPENDED_UNPAID;
            }
            return valueOf(status);
        }

        public String status() {
            return this == SUSPENDED_UNPAID || this == SUSPENDED_MANUAL ? "SUSPENDED" : name();
        }

        public String reason() {
            return this == SUSPENDED_UNPAID ? "UNPAID" : this == SUSPENDED_MANUAL ? "MANUAL" : null;
        }
    }

    /** What happened. */
    public enum Event {
        /** signed provider event: paid */
        PAYMENT_RECEIVED,
        /** daily job: due date D reached, unpaid */
        DUE_DATE_UNPAID,
        /** daily job: the grace days are over (D+3), still unpaid */
        GRACE_EXPIRED,
        /** SUPER_ADMIN gives more days */
        GRACE_EXTENDED,
        /** SUPER_ADMIN suspends by hand */
        SUSPEND_MANUAL,
        /** SUPER_ADMIN lifts a manual suspension; the status then follows what is owed */
        LIFT_MANUAL,
        /** daily job: the end of the period of a subscription cancelled by the customer */
        PERIOD_END_CANCELLATION
    }

    /** The table. Everything not listed is refused. A state to itself means "nothing to change". */
    static final Map<Event, Map<State, Set<State>>> ALLOWED = new EnumMap<>(Event.class);

    static {
        allow(Event.PAYMENT_RECEIVED, State.PENDING_PAYMENT, State.ACTIVE);
        allow(Event.PAYMENT_RECEIVED, State.ACTIVE, State.ACTIVE);
        allow(Event.PAYMENT_RECEIVED, State.PAST_DUE, State.ACTIVE);
        // after a delay, a payment reactivates at once - an UNPAID suspension only
        allow(Event.PAYMENT_RECEIVED, State.SUSPENDED_UNPAID, State.ACTIVE);

        allow(Event.DUE_DATE_UNPAID, State.ACTIVE, State.PAST_DUE);

        allow(Event.GRACE_EXPIRED, State.PAST_DUE, State.SUSPENDED_UNPAID);

        allow(Event.GRACE_EXTENDED, State.PAST_DUE, State.PAST_DUE);
        allow(Event.GRACE_EXTENDED, State.SUSPENDED_UNPAID, State.PAST_DUE);

        allow(Event.SUSPEND_MANUAL, State.ACTIVE, State.SUSPENDED_MANUAL);
        allow(Event.SUSPEND_MANUAL, State.PAST_DUE, State.SUSPENDED_MANUAL);
        allow(Event.SUSPEND_MANUAL, State.SUSPENDED_UNPAID, State.SUSPENDED_MANUAL);

        allow(Event.LIFT_MANUAL, State.SUSPENDED_MANUAL, State.ACTIVE);
        allow(Event.LIFT_MANUAL, State.SUSPENDED_MANUAL, State.PAST_DUE);
        allow(Event.LIFT_MANUAL, State.SUSPENDED_MANUAL, State.SUSPENDED_UNPAID);

        allow(Event.PERIOD_END_CANCELLATION, State.ACTIVE, State.CANCELLED);
        allow(Event.PERIOD_END_CANCELLATION, State.PAST_DUE, State.CANCELLED);
        allow(Event.PERIOD_END_CANCELLATION, State.SUSPENDED_UNPAID, State.CANCELLED);
        allow(Event.PERIOD_END_CANCELLATION, State.SUSPENDED_MANUAL, State.CANCELLED);
    }

    private static void allow(Event event, State from, State to) {
        ALLOWED.computeIfAbsent(event, e -> new EnumMap<>(State.class)).computeIfAbsent(from, s -> EnumSet.noneOf(State.class)).add(to);
    }

    public static boolean allowed(Event event, State from, State to) {
        return ALLOWED.getOrDefault(event, Map.of()).getOrDefault(from, Set.of()).contains(to);
    }

    public enum Result { CHANGED, UNCHANGED, REFUSED }

    private final JdbcClient jdbc;
    private final Platform platform;
    private final Notifier notifier;
    private final Clock clock;

    public StatusMachine(JdbcClient jdbc, Platform platform, Notifier notifier, Clock clock) {
        this.jdbc = jdbc;
        this.platform = platform;
        this.notifier = notifier;
        this.clock = clock;
    }

    public State current(UUID organizationId) {
        return platform.run(() -> jdbc.sql("SELECT status, suspension_reason FROM organization WHERE id = ? FOR UPDATE")
                .param(organizationId).query((rs, i) -> State.of(rs.getString(1), rs.getString(2))).single());
    }

    /** Applies {@code event} towards {@code to}; refused (and audited) when the table does not allow it. */
    public Result apply(UUID organizationId, Event event, State to, String actor) {
        return platform.run(() -> {
            State from = current(organizationId);
            if (!allowed(event, from, to)) {
                platform.audit(organizationId, actor, "TRANSITION_REFUSED", event + " " + from + " -> " + to);
                return Result.REFUSED;
            }
            if (from == to) {
                return Result.UNCHANGED;
            }
            jdbc.sql("UPDATE organization SET status = ?, suspension_reason = ? WHERE id = ?")
                    .params(to.status(), to.reason(), organizationId).update();
            jdbc.sql("""
                            INSERT INTO status_history (id, organization_id, at, event, from_status, from_reason, to_status, to_reason, actor)
                            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)""")
                    .params(UUID.randomUUID(), organizationId, OffsetDateTime.now(clock), event.name(), from.status(), from.reason(),
                            to.status(), to.reason(), actor).update();
            platform.audit(organizationId, actor, "STATUS_CHANGED", event + " " + from + " -> " + to);
            notifier.onTransition(organizationId, from, to);
            return Result.CHANGED;
        });
    }
}
