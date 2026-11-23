package ma.ensa.platformservice;

import com.icegreen.greenmail.junit5.GreenMailExtension;
import com.icegreen.greenmail.util.GreenMailUtil;
import com.icegreen.greenmail.util.ServerSetupTest;
import jakarta.mail.internet.MimeMessage;
import ma.ensa.platformservice.billing.BillingFixture;
import ma.ensa.platformservice.email.EmailTemplates;
import ma.ensa.platformservice.email.SmtpMailTransport;
import ma.ensa.tiko.context.ContextSigner;
import ma.ensa.tiko.context.TenantContext;
import ma.ensa.tiko.messaging.InMemoryMessageBus;
import ma.ensa.tiko.messaging.OutboxRelay;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Step 3.4: e-mails written in French from the dictionary, delivered over a real SMTP server
 * (GreenMail), retried up to the limit, then FAILED - visible to the provider without the recipient
 * or the content, and sent again on request.
 */
class EmailDeliveryTest extends PlatformIntegrationTest {

    @RegisterExtension
    static final GreenMailExtension SMTP = new GreenMailExtension(ServerSetupTest.SMTP);

    @Autowired
    EmailTemplates templates;
    @Autowired
    InMemoryMessageBus bus;
    @Autowired
    OutboxRelay relay;

    final ContextSigner signer = new ContextSigner(KEY, Clock.systemUTC(), Duration.ofSeconds(30));

    RequestPostProcessor as(TenantContext caller) {
        return r -> {
            signer.sign(caller, r.getMethod(), r.getRequestURI()).forEach(r::addHeader);
            return r;
        };
    }

    @BeforeEach
    void quiet() {
        bus.pump(relay);
        bus.reset();
    }

    @Test
    void everyTemplateHasASubjectAndABodyInFrenchAndNoPlaceholderIsLeft() {
        Set<String> names = templates.keys().stream().map(k -> k.substring(0, k.lastIndexOf('.'))).collect(Collectors.toSet());
        assertThat(names).contains("signup.verify", "billing.due_soon", "billing.past_due", "billing.suspended", "billing.reactivated",
                "billing.cancelled", "queue.soon_next", "queue.soon_ahead", "appointment.confirmed", "appointment.moved", "appointment.reminder");
        assertThat(EmailTemplates.CUSTOMER).allMatch(templates::exists);
        Map<String, String> values = Map.ofEntries(Map.entry("name", "Salma"), Map.entry("organization", "Clinique Atlas"),
                Map.entry("link", "https://app.test/x"), Map.entry("due", "1 décembre 2026"), Map.entry("code", "A-004"),
                Map.entry("queue", "Analyses"), Map.entry("counter", "Poste 2"), Map.entry("ahead", "2"),
                Map.entry("when", "lundi 30 novembre 2026 à 09:30"), Map.entry("where", "Centre - Accueil"), Map.entry("reason", "Analyse"));
        for (String name : names) {
            EmailTemplates.Rendered e = templates.render(name, values);
            assertThat(e.subject()).as(name).isNotBlank().doesNotContain("{");
            assertThat(e.body()).as(name).startsWith("Bonjour").doesNotContain("{").doesNotContain("}");
        }
        // {hello}: with or without a name; a value is text, never interpreted
        assertThat(templates.render("appointment.reminder", Map.of("when", "demain", "reason", "x")).body()).startsWith("Bonjour,");
        assertThat(templates.render("appointment.reminder", Map.of("name", "<b>$1</b>", "when", "d", "reason", "r")).body()).startsWith("Bonjour <b>$1</b>,");
        assertThat(templates.render("signup.verify", values).body()).contains("Clinique Atlas").contains("https://app.test/x").contains("l’inscription");
        assertThatThrownBy(() -> templates.render("no.such", values)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void theSmtpTransportDeliversAPlainTextUtf8Email() throws Exception {
        JavaMailSenderImpl mail = new JavaMailSenderImpl();
        mail.setHost("127.0.0.1");
        mail.setPort(SMTP.getSmtp().getPort());
        new SmtpMailTransport(mail, "no-reply@tiko.test").deliver("salma@client.test", "Rappel de votre rendez-vous",
                "Bonjour Salma,\n\nNous vous rappelons votre rendez-vous lundi à 09:30 (Analyse).");
        MimeMessage[] received = SMTP.getReceivedMessages();
        assertThat(received).hasSize(1);
        assertThat(received[0].getSubject()).isEqualTo("Rappel de votre rendez-vous");
        assertThat(received[0].getAllRecipients()[0].toString()).isEqualTo("salma@client.test");
        assertThat(received[0].getFrom()[0].toString()).contains("no-reply@tiko.test");
        assertThat(new String(GreenMailUtil.getBody(received[0]).getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8)).isNotBlank();
        assertThat(received[0].getContentType()).containsIgnoringCase("text/plain").containsIgnoringCase("utf-8");
        // no sender configured: refused at start, not at the first e-mail
        assertThatThrownBy(() -> new SmtpMailTransport(mail, "")).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void aFailedEmailIsVisibleToTheProviderWithoutRecipientOrContentAndCanBeSentAgain() throws Exception {
        BillingFixture org = BillingFixture.create("PRO", "ACTIVE", null, "2026-12-01");
        String canary = "canary" + System.nanoTime();
        PlatformTestConfiguration.TRANSPORT_FAILS.set(true);
        MessagingSupport.customerEmail(bus, relay, org.id, canary + "@client.test", "appointment.reminder",
                Map.of("name", canary, "when", "demain", "reason", canary));
        PlatformTestConfiguration.TRANSPORT_FAILS.set(false);
        TenantContext boss = new TenantContext("boss", "boss@provider.test", "", "", "SUPER_ADMIN", List.of(), false);
        String failed = mvc.perform(get("/api/platform/admin/emails/failed").with(as(boss))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(failed).contains("appointment.reminder").contains("simulated SMTP failure").contains("\"attempts\":5").doesNotContain(canary);
        String id = com.jayway.jsonpath.JsonPath.<List<String>>read(failed, "$[?(@.organizationId == '" + org.id + "')].id").get(0);
        // SUPPORT reads, only SUPER_ADMIN sends again; a member never reaches it
        TenantContext support = new TenantContext("support", "", "", "", "SUPPORT", List.of(), false);
        mvc.perform(post("/api/platform/admin/emails/" + id + "/resend").with(as(support))).andExpect(status().isForbidden());
        TenantContext admin = new TenantContext(org.youSubject, "", org.id.toString(), "ACTIVE", "ORG_ADMIN", List.of(), false);
        mvc.perform(get("/api/platform/admin/emails/failed").with(as(admin))).andExpect(status().isForbidden());
        mvc.perform(post("/api/platform/admin/emails/" + id + "/resend").with(as(boss))).andExpect(status().isOk());
        bus.pump(relay);
        assertThat(org.value("SELECT status FROM email_outbox WHERE organization_id = :org")).isEqualTo("SENT");
        assertThat(org.count("SELECT count(*) FROM audit_log WHERE organization_id = :org AND code = 'EMAIL_RESENT'")).isEqualTo(1);
        assertThat(Pattern.compile("FAILED").matcher(String.valueOf(org.value("SELECT status FROM email_outbox WHERE organization_id = :org"))).find()).isFalse();
    }
}
