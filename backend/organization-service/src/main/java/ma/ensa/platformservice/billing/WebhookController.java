package ma.ensa.platformservice.billing;

import ma.ensa.tiko.context.Module;

import ma.ensa.platformservice.billing.WebhookService.Outcome;
import ma.ensa.platformservice.billing.provider.FakePaymentProvider;
import ma.ensa.platformservice.billing.provider.PaymentProvider;
import ma.ensa.platformservice.billing.provider.PaymentProvider.InvalidSignatureException;
import ma.ensa.platformservice.billing.provider.SignedEvents;
import ma.ensa.platformservice.web.ApiException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Public routes (no account: the provider calls them), protected by the provider's signature on
 * the raw body. Not by the gateway's token, not by a header the caller could forge.
 */
@RestController
@RequestMapping("/api/platform")
public class WebhookController {

    private final WebhookService webhooks;
    private final PaymentProvider provider;
    private final JdbcClient jdbc;
    private final Platform platform;

    public WebhookController(WebhookService webhooks, PaymentProvider provider, JdbcClient jdbc, Platform platform) {
        this.webhooks = webhooks;
        this.provider = provider;
        this.jdbc = jdbc;
        this.platform = platform;
    }

    /** /webhooks/stripe or /webhooks/fake: only the active provider's route exists (404 otherwise). */
    @Module(Module.NONE)
    @PostMapping(path = "/webhooks/{provider}", consumes = MediaType.ALL_VALUE)
    public Map<String, String> webhook(@PathVariable("provider") String name, @RequestBody(required = false) byte[] rawBody,
                                       @RequestHeader(name = SignedEvents.HEADER, required = false) String signature) {
        if (!provider.code().equals(name.toUpperCase(Locale.ROOT))) {
            throw new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND");
        }
        try {
            Outcome outcome = webhooks.handle(rawBody == null ? new byte[0] : rawBody, signature);
            return Map.of("outcome", outcome.name());
        } catch (InvalidSignatureException e) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_SIGNATURE");
        }
    }

    public record FakeCompletion(@NotBlank @Size(max = 120) String session) {
    }

    /**
     * The fake provider's hosted page "pays" a checkout session (the session reference is an
     * unguessable secret). The event goes through the same signed webhook path as Stripe's.
     * Only while the fake provider is the active one.
     */
    @Module(Module.NONE)
    @PostMapping("/payments/fake/complete")
    public Map<String, String> completeFake(@Valid @RequestBody FakeCompletion request) {
        if (!(provider instanceof FakePaymentProvider fake)) {
            throw new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND");
        }
        UUID paymentId = platform.run(() -> jdbc.sql("SELECT id FROM payment WHERE provider = 'FAKE' AND provider_ref = ?")
                .param(request.session()).query(UUID.class).optional()
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND")));
        FakePaymentProvider.SignedEvent event = fake.completedEvent(request.session(), paymentId);
        return Map.of("outcome", webhooks.handle(event.body(), event.signature()).name());
    }
}
