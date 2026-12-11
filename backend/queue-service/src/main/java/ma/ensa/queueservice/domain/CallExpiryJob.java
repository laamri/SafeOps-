package ma.ensa.queueservice.domain;

import ma.ensa.tiko.context.TenantContext;
import ma.ensa.tiko.context.TenantDatabase;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Component
@EnableScheduling
class CallExpiryJob {
    private final JdbcTemplate jdbc;
    private final boolean requeueOnce;
    private final TenantDatabase tenants;

    CallExpiryJob(JdbcTemplate jdbc, TenantDatabase tenants,
                  @org.springframework.beans.factory.annotation.Value("${tiko.queue.requeue-expired-once:false}") boolean requeueOnce) {
        this.jdbc = jdbc;
        this.tenants = tenants;
        this.requeueOnce = requeueOnce;
    }

    @Scheduled(fixedDelayString = "${tiko.queue.call-expiry-poll-ms:5000}")
    @Transactional
    public void expire() {
        var scope = new TenantContext("", "", "", "", "CALL_EXPIRY_JOB", List.of(), true);
        tenants.as(scope, "", () -> jdbc.update("""
                UPDATE ticket
                SET status=CASE WHEN ? AND expired_calls=0 THEN 'WAITING' ELSE 'NO_SHOW' END,
                    closed_at=CASE WHEN ? AND expired_calls=0 THEN NULL ELSE now() END,
                    assigned_counter_id=CASE WHEN ? AND expired_calls=0 THEN NULL ELSE assigned_counter_id END,
                    assigned_counter_name=CASE WHEN ? AND expired_calls=0 THEN NULL ELSE assigned_counter_name END,
                    reserved_agent_subject=CASE WHEN ? AND expired_calls=0 THEN NULL ELSE reserved_agent_subject END,
                    expired_calls=expired_calls+1
                WHERE status='CALLED' AND call_expires_at <= now()
                """, requeueOnce, requeueOnce, requeueOnce, requeueOnce, requeueOnce));
    }
}
