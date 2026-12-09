package ma.ensa.platformservice.billing;

import ma.ensa.platformservice.billing.Invoices.Invoice;
import ma.ensa.platformservice.billing.provider.PaymentProvider;
import ma.ensa.platformservice.billing.provider.PaymentProvider.CheckoutRequest;
import ma.ensa.platformservice.billing.provider.PaymentProvider.ProviderUnavailableException;
import ma.ensa.platformservice.billing.provider.StripePaymentProvider.PriceNotSetException;
import ma.ensa.platformservice.web.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Opening a checkout for everything the organization owes. Nothing is "paid" here: the payment
 * stays PENDING until the provider's signed event says otherwise (WebhookService).
 */
@Service
public class Payments {

    public record Started(UUID paymentId, String redirectUrl) {
    }

    private final JdbcClient jdbc;
    private final Platform platform;
    private final Invoices invoices;
    private final PaymentProvider provider;
    private final Clock clock;

    public Payments(JdbcClient jdbc, Platform platform, Invoices invoices, PaymentProvider provider, Clock clock) {
        this.jdbc = jdbc;
        this.platform = platform;
        this.invoices = invoices;
        this.provider = provider;
        this.clock = clock;
    }

    public Started startCheckout(UUID organizationId, String description, String successUrl, String cancelUrl) {
        List<Invoice> open = invoices.open(organizationId);
        if (open.isEmpty()) {
            throw new ApiException(HttpStatus.CONFLICT, "NOTHING_TO_PAY");
        }
        Integer amount = open.stream().anyMatch(i -> i.amountMinor() == null) ? null
                : open.stream().map(Invoice::amountMinor).filter(Objects::nonNull).mapToInt(Integer::intValue).sum();
        UUID paymentId = UUID.randomUUID();
        platform.run(() -> {
            jdbc.sql("INSERT INTO payment (id, organization_id, provider, amount_minor, status, created_at) VALUES (?, ?, ?, ?, 'PENDING', ?)")
                    .params(paymentId, organizationId, provider.code(), amount, OffsetDateTime.now(clock)).update();
            for (Invoice invoice : open) {
                jdbc.sql("INSERT INTO payment_invoice (payment_id, invoice_id, organization_id) VALUES (?, ?, ?)")
                        .params(paymentId, invoice.id(), organizationId).update();
            }
        });
        PaymentProvider.Checkout checkout;
        try {
            checkout = provider.startCheckout(new CheckoutRequest(paymentId, organizationId, description, amount, "MAD",
                    successUrl + (successUrl.contains("?") ? "&" : "?") + "payment=" + paymentId, cancelUrl));
        } catch (PriceNotSetException e) {
            throw new ApiException(HttpStatus.CONFLICT, "PRICE_NOT_SET");
        } catch (ProviderUnavailableException e) {
            throw new ApiException(HttpStatus.BAD_GATEWAY, "PAYMENT_PROVIDER_UNAVAILABLE");
        }
        platform.run(() -> jdbc.sql("UPDATE payment SET provider_ref = ? WHERE id = ?").params(checkout.providerRef(), paymentId).update());
        return new Started(paymentId, checkout.redirectUrl());
    }
}
