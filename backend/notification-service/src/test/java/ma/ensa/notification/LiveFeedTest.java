package ma.ensa.notification;

import ma.ensa.tiko.context.QueueChanged;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class LiveFeedTest {
    @Test
    void scopesQueueInvalidationToTheAuthorizedOrganizationAndTicket() {
        var ticket = UUID.randomUUID();
        var scope = new LiveFeed.Scope("tenant-a", 17L, ticket);
        assertThat(scope.includes(event("tenant-a", 17L, UUID.randomUUID()))).isTrue();
        assertThat(scope.includes(event("tenant-a", 18L, ticket))).isTrue();
        assertThat(scope.includes(event("tenant-a", 18L, UUID.randomUUID()))).isFalse();
        assertThat(scope.includes(event("tenant-b", 17L, ticket))).isFalse();
    }

    private QueueChanged event(String org, long queue, UUID ticket) {
        return new QueueChanged(1, UUID.randomUUID(), org, queue, ticket);
    }
}
