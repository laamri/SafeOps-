package ma.ensa.tiko.context;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.event.TransactionalEventListener;

class OrganizationEmailNoticeListener {
    private static final Logger LOG = LoggerFactory.getLogger(OrganizationEmailNoticeListener.class);
    private final OrganizationEmails emails;

    OrganizationEmailNoticeListener(OrganizationEmails emails) {
        this.emails = emails;
    }

    @TransactionalEventListener
    public void afterCommit(OrganizationEmailNotice notice) {
        try {
            emails.send(notice.organizationId(), notice.recipient(), notice.subject(), notice.body());
        } catch (RuntimeException failure) {
            LOG.warn("Could not queue a customer e-mail for organization {}", notice.organizationId());
        }
    }
}
