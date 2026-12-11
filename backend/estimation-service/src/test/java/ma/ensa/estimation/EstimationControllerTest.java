package ma.ensa.estimation;

import ma.ensa.tiko.context.ContextSigner;
import ma.ensa.tiko.context.TenantContext;
import ma.ensa.tiko.context.TenantContextFilter;
import ma.ensa.tiko.context.WaitEstimateRequest;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Clock;
import java.time.Duration;
import java.util.List;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class EstimationControllerTest {
    private static final String PATH = WaitEstimateRequest.PATH;
    private static final String SNAPSHOT = """
            {"ahead":2,"averageMinutes":5,"serviceStartedAt":"2026-12-08T08:58:00Z","capturedAt":"2026-12-08T09:00:00Z"}
            """;
    private final ContextSigner signer = new ContextSigner("local-test-context-signing-key-for-estimation",
            Clock.systemUTC(), Duration.ofSeconds(30));
    private final org.springframework.test.web.servlet.MockMvc mvc = MockMvcBuilders.standaloneSetup(new EstimationController())
            .addFilters(new TenantContextFilter(signer, List.of(), List.of(), List.of("/internal/**"))).build();

    @Test
    void signedQueueSnapshotReturnsEstimatedMinutes() throws Exception {
        mvc.perform(post(PATH).with(as("queue-service")).contentType(MediaType.APPLICATION_JSON).content(SNAPSHOT))
                .andExpect(status().isOk()).andExpect(content().json("""
                        {"minutes":13}
                        """));
    }

    @Test
    void onlyTheQueueServiceCanRequestAnEstimate() throws Exception {
        mvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON).content(SNAPSHOT))
                .andExpect(status().isUnauthorized());
        mvc.perform(post(PATH).with(as("appointment-service")).contentType(MediaType.APPLICATION_JSON).content(SNAPSHOT))
                .andExpect(status().isForbidden());
    }

    @Test
    void rejectsNegativeQueueSizes() throws Exception {
        mvc.perform(post(PATH).with(as("queue-service")).contentType(MediaType.APPLICATION_JSON)
                        .content(SNAPSHOT.replace("\"ahead\":2", "\"ahead\":-1")))
                .andExpect(status().isBadRequest());
    }

    private RequestPostProcessor as(String service) {
        return request -> {
            signer.sign(TenantContext.service(service), request.getMethod(), request.getRequestURI())
                    .forEach(request::addHeader);
            return request;
        };
    }
}
