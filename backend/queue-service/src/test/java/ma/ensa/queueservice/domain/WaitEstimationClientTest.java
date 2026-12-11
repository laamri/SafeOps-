package ma.ensa.queueservice.domain;

import ma.ensa.tiko.context.ContextSigner;
import ma.ensa.tiko.context.WaitEstimateRequest;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.client.RestClient;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServiceUnavailable;

class WaitEstimationClientTest {
    private final ContextSigner signer = new ContextSigner("local-queue-test-context-signing-key",
            Clock.systemUTC(), Duration.ofSeconds(30));
    private final WaitEstimateRequest snapshot = new WaitEstimateRequest(2, 5, null, Instant.EPOCH);

    @Test
    void readOnlyRequestsFallBackDuringAnOutageAndObserveTheCooldown() {
        var builder = RestClient.builder().baseUrl("http://estimation-service.test");
        var upstream = MockRestServiceServer.bindTo(builder).build();
        upstream.expect(requestTo("http://estimation-service.test" + WaitEstimateRequest.PATH))
                .andExpect(method(HttpMethod.POST)).andRespond(withServiceUnavailable());
        var client = new WaitEstimationClient(signer, builder.build());
        TransactionSynchronizationManager.setCurrentTransactionReadOnly(true);
        try {
            assertEquals(10, client.estimate(snapshot));
            assertEquals(10, client.estimate(snapshot));
            upstream.verify();
        } finally {
            TransactionSynchronizationManager.setCurrentTransactionReadOnly(false);
        }
    }

    @Test
    void writeTransactionsUseTheLocalEstimateWithoutCallingTheService() {
        var builder = RestClient.builder().baseUrl("http://estimation-service.test");
        var upstream = MockRestServiceServer.bindTo(builder).build();
        assertEquals(10, new WaitEstimationClient(signer, builder.build()).estimate(snapshot));
        upstream.verify();
    }
}
