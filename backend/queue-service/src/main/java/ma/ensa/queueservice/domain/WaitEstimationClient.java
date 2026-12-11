package ma.ensa.queueservice.domain;

import ma.ensa.tiko.context.ContextSigner;
import ma.ensa.tiko.context.TenantContext;
import ma.ensa.tiko.context.WaitEstimateRequest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;

@Component
class WaitEstimationClient {
    private static final long RETRY_DELAY_MILLIS = Duration.ofSeconds(10).toMillis();
    private final ContextSigner signer;
    private final RestClient service;
    private final AtomicLong retryAt = new AtomicLong();

    @Autowired
    WaitEstimationClient(ContextSigner signer, @Value("${tiko.estimation.url:}") String url) {
        this(signer, createClient(url));
    }

    WaitEstimationClient(ContextSigner signer, RestClient service) {
        this.signer = signer;
        this.service = service;
    }

    private static RestClient createClient(String url) {
        if (url.isBlank()) return null;
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofMillis(250));
        factory.setReadTimeout(Duration.ofMillis(350));
        return RestClient.builder().baseUrl(url).requestFactory(factory).build();
    }

    long estimate(WaitEstimateRequest request) {
        // Never hold a ticket write lock while waiting for the estimation service.
        if (service == null || !TransactionSynchronizationManager.isCurrentTransactionReadOnly()
                || System.currentTimeMillis() < retryAt.get()) {
            return request.calculate();
        }
        String path = WaitEstimateRequest.PATH;
        var headers = signer.sign(TenantContext.service("queue-service"), "POST", path);
        try {
            var result = service.post().uri(path).headers(target -> headers.forEach(target::set))
                    .body(request).retrieve().body(WaitEstimateRequest.Result.class);
            if (result != null && result.minutes() >= 0) return result.minutes();
        } catch (RestClientException failure) {
            // A short cooldown avoids putting every customer refresh through a failing upstream.
        }
        retryAt.set(System.currentTimeMillis() + RETRY_DELAY_MILLIS);
        return request.calculate();
    }
}
