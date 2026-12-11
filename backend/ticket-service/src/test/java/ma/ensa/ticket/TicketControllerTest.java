package ma.ensa.ticket;

import ma.ensa.tiko.context.ContextSigner;
import ma.ensa.tiko.context.TenantContext;
import ma.ensa.tiko.context.TenantContextFilter;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.client.RestClient;

import java.time.Clock;
import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withRawStatus;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class TicketControllerTest {
    private static final String ARRIVAL = "/internal/appointment-arrivals";
    private static final String INPUT = """
            {"appointmentId":"354cb012-954e-477e-87af-8c653bdc4201","queueId":1,"organizationId":"org",
             "siteId":"site","proof":"test-proof"}
            """;

    private final ContextSigner signer = new ContextSigner("local-ticket-service-test-signing-key", Clock.systemUTC(),
            Duration.ofSeconds(30));
    private final RestClient.Builder builder = RestClient.builder().baseUrl("http://queue-service.test");
    private final MockRestServiceServer upstream = MockRestServiceServer.bindTo(builder).build();
    private final org.springframework.test.web.servlet.MockMvc mvc = MockMvcBuilders
            .standaloneSetup(new TicketController(new TicketQueueClient(signer, builder.build())))
            .addFilters(new TenantContextFilter(signer, List.of("/api/public/**"), List.of(), List.of("/internal/**")))
            .build();

    @Test
    void walkInIsForwardedAsTheTicketService() throws Exception {
        expectSigned("/internal/tickets/queues/qr-a", 201, """
                {"id":"354cb012-954e-477e-87af-8c653bdc4201","code":"A-001","status":"WAITING"}
                """);
        mvc.perform(post("/api/public/queues/qr-a/tickets")).andExpect(status().isCreated())
                .andExpect(content().json(""" 
                        {"code":"A-001","status":"WAITING"}
                        """));
        upstream.verify();
    }

    @Test
    void onlyAppointmentsCanRequestCheckInIssuance() throws Exception {
        mvc.perform(post(ARRIVAL).contentType(MediaType.APPLICATION_JSON).content(INPUT))
                .andExpect(status().isUnauthorized());
        var invalidCaller = post(ARRIVAL).contentType(MediaType.APPLICATION_JSON).content(INPUT);
        signer.sign(TenantContext.service("user-service"), "POST", ARRIVAL).forEach(invalidCaller::header);
        mvc.perform(invalidCaller).andExpect(status().isForbidden());

        expectSigned(ARRIVAL, 200, "{\"ticketId\":\"354cb012-954e-477e-87af-8c653bdc4201\"}");
        var appointment = post(ARRIVAL).contentType(MediaType.APPLICATION_JSON).content(INPUT);
        signer.sign(TenantContext.service("appointment-service"), "POST", ARRIVAL).forEach(appointment::header);
        mvc.perform(appointment).andExpect(status().isOk());
        upstream.verify();
    }

    private void expectSigned(String path, int status, String body) {
        upstream.expect(requestTo("http://queue-service.test" + path))
                .andExpect(request -> assertThat(signer.verify(request.getHeaders()::getFirst,
                        "POST", path).subject()).isEqualTo("ticket-service"))
                .andRespond(withRawStatus(status).contentType(MediaType.APPLICATION_JSON).body(body));
    }
}
