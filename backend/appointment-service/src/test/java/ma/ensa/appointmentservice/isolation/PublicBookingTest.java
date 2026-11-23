package ma.ensa.appointmentservice.isolation;

import com.jayway.jsonpath.JsonPath;
import ma.ensa.appointmentservice.FakeEmails;
import ma.ensa.appointmentservice.FakeQueues;
import ma.ensa.appointmentservice.FakeStanding;
import ma.ensa.tiko.context.ContextHeaders;
import ma.ensa.tiko.context.PublicTokens;
import ma.ensa.tiko.context.RateLimiter;
import ma.ensa.tiko.context.TenantContextFilter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Step 2D.2: booking by e-mail without an account, managed by a link. Free slots, one customer per
 * slot, a limit per e-mail and per IP, the organization's real status, and tokens that cannot be
 * guessed (only their hash is stored).
 */
@SpringBootTest(properties = {"tiko.public.appointments-per-email=2", "tiko.public.bookings-per-ip=4"})
class PublicBookingTest {

    static final String URL = AppointmentTestDatabase.create("appointments_public_booking");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> URL);
        registry.add("spring.datasource.username", () -> AppointmentTestDatabase.APP_USER);
        registry.add("spring.datasource.password", () -> AppointmentTestDatabase.APP_PASSWORD);
        registry.add("tiko.context.key", () -> AppointmentTestDatabase.KEY);
    }

    @Autowired
    FakeEmails emails;
    @Autowired
    WebApplicationContext context;
    @Autowired
    FilterRegistrationBean<TenantContextFilter> tenantContextFilter;
    @Autowired
    RateLimiter limits;

    MockMvc mvc;

    @BeforeEach
    void setUp() throws Exception {
        mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(tenantContextFilter.getFilter()).build();
        FakeStanding.reset();
        FakeQueues.reset();
        emails.clear();
        limits.clear();
        try (Connection c = AppointmentTestDatabase.superuser(URL); Statement s = c.createStatement()) {
            s.execute("TRUNCATE appointment");
        }
    }

    List<String> slots(String code) throws Exception {
        String body = mvc.perform(get("/api/public/booking/" + code + "/slots").header(ContextHeaders.CLIENT_IP, "198.51.100.1"))
                .andReturn().getResponse().getContentAsString();
        assertThat(JsonPath.<String>read(body, "$.state")).isEqualTo("OPEN");
        return JsonPath.read(body, "$.slots[*].startsAt");
    }

    MvcResult book(String code, String email, String startsAt, String ip) throws Exception {
        return mvc.perform(post("/api/public/booking/" + code).header(ContextHeaders.CLIENT_IP, ip).contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"" + email + "\",\"name\":\"Salma\",\"startsAt\":\"" + startsAt + "\",\"reason\":\"Analyse\"}")).andReturn();
    }

    static String token(MvcResult booked) throws Exception {
        assertThat(booked.getResponse().getStatus()).as(booked.getResponse().getContentAsString()).isEqualTo(201);
        return JsonPath.read(booked.getResponse().getContentAsString(), "$.token");
    }

    static String single(String sql) throws Exception {
        try (Connection c = AppointmentTestDatabase.superuser(URL); Statement s = c.createStatement(); ResultSet rs = s.executeQuery(sql)) {
            return rs.next() ? rs.getString(1) : null;
        }
    }

    @Test
    void bookByEmailThenMoveAndCancelFromTheLink() throws Exception {
        List<String> free = slots("qr-a");
        assertThat(free).isNotEmpty();
        assertThat(Instant.parse(free.get(0))).isAfter(Instant.now().plusSeconds(29 * 60));
        String token = token(book("qr-a", "salma@client.test", free.get(0), "198.51.100.1"));
        assertThat(PublicTokens.wellFormed(token)).isTrue();
        // the confirmation goes through the outbox, with the management link; only the hash is stored
        assertThat(emails.sent()).hasSize(1);
        assertThat(emails.sent().get(0).recipient()).isEqualTo("salma@client.test");
        assertThat(emails.sent().get(0).organizationId()).isEqualTo("org-a");
        assertThat(emails.sent().get(0).template()).isEqualTo("appointment.confirmed");
        assertThat(emails.sent().get(0).param("link")).isEqualTo("https://app.tiko.test/rdv/" + token);
        assertThat(single("SELECT manage_hash FROM appointment")).isEqualTo(PublicTokens.hash(token));
        assertThat(single("SELECT count(*) FROM appointment WHERE strpos(row(appointment.*)::text, '" + token + "') > 0")).isEqualTo("0");
        // the slot is no longer offered
        assertThat(slots("qr-a")).doesNotContain(free.get(0));

        String managed = mvc.perform(get("/api/public/appointments/" + token)).andReturn().getResponse().getContentAsString();
        assertThat(JsonPath.<Boolean>read(managed, "$.canChange")).isTrue();
        assertThat(JsonPath.<String>read(managed, "$.siteName")).isEqualTo("Site site-a");
        assertThat(managed).doesNotContain("org-a").doesNotContain("\"token\":\"");

        // move to another free slot
        List<String> forMove = JsonPath.read(mvc.perform(get("/api/public/appointments/" + token + "/slots")).andReturn().getResponse().getContentAsString(), "$.slots[*].startsAt");
        String later = forMove.get(3);
        MvcResult moved = mvc.perform(post("/api/public/appointments/" + token + "/move").contentType(MediaType.APPLICATION_JSON)
                .content("{\"startsAt\":\"" + later + "\"}")).andReturn();
        assertThat(moved.getResponse().getStatus()).as(moved.getResponse().getContentAsString()).isEqualTo(200);
        assertThat(Instant.parse(JsonPath.read(moved.getResponse().getContentAsString(), "$.startsAt"))).isEqualTo(Instant.parse(later));
        assertThat(emails.sent()).hasSize(2);
        assertThat(slots("qr-a")).contains(free.get(0)).doesNotContain(later);

        // cancel: once
        MvcResult cancelled = mvc.perform(post("/api/public/appointments/" + token + "/cancel")).andReturn();
        assertThat(JsonPath.<String>read(cancelled.getResponse().getContentAsString(), "$.status")).isEqualTo("CANCELLED");
        assertThat(mvc.perform(post("/api/public/appointments/" + token + "/cancel")).andReturn().getResponse().getStatus()).isEqualTo(409);
        assertThat(slots("qr-a")).contains(later);
    }

    @Test
    void oneCustomerPerSlotAndOnlyRealSlots() throws Exception {
        List<String> free = slots("qr-a");
        token(book("qr-a", "one@client.test", free.get(0), "198.51.100.2"));
        MvcResult again = book("qr-a", "two@client.test", free.get(0), "198.51.100.3");
        assertThat(again.getResponse().getStatus()).isEqualTo(409);
        assertThat(again.getResponse().getContentAsString()).contains("SLOT_TAKEN");
        // off the grid, in the past, beyond 30 days: not a slot
        Instant first = Instant.parse(free.get(1));
        for (Instant wrong : List.of(first.plusSeconds(60), Instant.now().minusSeconds(3600), first.plusSeconds(40L * 24 * 3600))) {
            MvcResult refused = book("qr-a", "three@client.test", wrong.toString(), "198.51.100.4");
            assertThat(refused.getResponse().getStatus()).as(wrong.toString()).isEqualTo(409);
            assertThat(refused.getResponse().getContentAsString()).contains("INVALID");
        }
        // the other organization's queue has its own slots: the same time is free there
        token(book("qr-b", "one@client.test", free.get(0), "198.51.100.5"));
    }

    @Test
    void customersBookingTheSameSlotAtTheSameMomentGetItOnce() throws Exception {
        String slot = slots("qr-a").get(2);
        int customers = 12;
        ExecutorService pool = Executors.newFixedThreadPool(customers);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<MvcResult>> results = new ArrayList<>();
        for (int i = 0; i < customers; i++) {
            String email = "c" + i + "@client.test";
            String ip = "203.0.113." + i;
            results.add(pool.submit(() -> {
                start.await();
                return book("qr-a", email, slot, ip);
            }));
        }
        start.countDown();
        int booked = 0;
        int taken = 0;
        for (Future<MvcResult> f : results) {
            int status = f.get(60, TimeUnit.SECONDS).getResponse().getStatus();
            booked += status == 201 ? 1 : 0;
            taken += status == 409 ? 1 : 0;
        }
        pool.shutdown();
        assertThat(booked).isEqualTo(1);
        assertThat(taken).isEqualTo(customers - 1);
        assertThat(single("SELECT count(*) FROM appointment WHERE status = 'BOOKED'")).isEqualTo("1");
    }

    @Test
    void aLimitedNumberOfActiveAppointmentsPerEmailInOneOrganization() throws Exception {
        List<String> free = slots("qr-a");
        String first = token(book("qr-a", "Same@Client.test", free.get(0), "198.51.100.10"));
        token(book("qr-a", "same@client.test", free.get(1), "198.51.100.11"));
        MvcResult third = book("qr-a", "SAME@client.test", free.get(2), "198.51.100.12");
        assertThat(third.getResponse().getStatus()).isEqualTo(409);
        assertThat(third.getResponse().getContentAsString()).contains("APPOINTMENT_LIMIT");
        // another organization counts its own
        token(book("qr-b", "same@client.test", free.get(2), "198.51.100.13"));
        // a cancelled appointment frees a place
        mvc.perform(post("/api/public/appointments/" + first + "/cancel"));
        token(book("qr-a", "same@client.test", free.get(2), "198.51.100.14"));
    }

    @Test
    void bookingsPerIpAreLimited() throws Exception {
        List<String> free = slots("qr-a");
        for (int i = 0; i < 4; i++) {
            token(book("qr-a", "ip" + i + "@client.test", free.get(i), "192.0.2.50"));
        }
        MvcResult fifth = book("qr-a", "ip9@client.test", free.get(5), "192.0.2.50");
        assertThat(fifth.getResponse().getStatus()).isEqualTo(429);
        assertThat(fifth.getResponse().getContentAsString()).contains("RATE_LIMITED");
        token(book("qr-a", "ip9@client.test", free.get(5), "192.0.2.51"));
    }

    @Test
    void anOrganizationThatCannotWorkGetsTheNeutralAnswer() throws Exception {
        String slot = slots("qr-a").get(0);
        String token = token(book("qr-a", "neutral@client.test", slot, "198.51.100.20"));
        for (String status : List.of("SUSPENDED", "CANCELLED", "PENDING_PAYMENT", "DOWN")) {
            FakeStanding.STATUS.put("org-a", status);
            String page = mvc.perform(get("/api/public/booking/qr-a/slots")).andReturn().getResponse().getContentAsString();
            assertThat(JsonPath.<String>read(page, "$.state")).as(status).isEqualTo("UNAVAILABLE");
            assertThat(JsonPath.<List<Object>>read(page, "$.slots")).isEmpty();
            assertThat(page.toLowerCase()).doesNotContain("suspend").doesNotContain("paiement").doesNotContain("cancelled").doesNotContain("site-a");
            MvcResult refused = book("qr-a", "new@client.test", slots("qr-b").get(0), "198.51.100.21");
            assertThat(refused.getResponse().getStatus()).as(status).isEqualTo(503);
            assertThat(JsonPath.<java.util.Map<String, Object>>read(refused.getResponse().getContentAsString(), "$").keySet()).containsExactlyInAnyOrder("code", "status");
            assertThat(mvc.perform(post("/api/public/appointments/" + token + "/cancel")).andReturn().getResponse().getStatus()).isEqualTo(503);
            assertThat(mvc.perform(get("/api/public/appointments/" + token)).andReturn().getResponse().getContentAsString()).contains("\"canChange\":false");
        }
        assertThat(single("SELECT count(*) FROM appointment")).isEqualTo("1");
        assertThat(single("SELECT status FROM appointment")).isEqualTo("BOOKED");
        // the other organization is not affected
        token(book("qr-b", "new@client.test", slots("qr-b").get(0), "198.51.100.22"));
        // queue-service unreachable: nothing is booked
        FakeQueues.down = true;
        assertThat(book("qr-b", "other@client.test", slot, "198.51.100.23").getResponse().getStatus()).isEqualTo(503);
    }

    @Test
    void guessedCodesAndTokensFindNothing() throws Exception {
        String token = token(book("qr-a", "guess@client.test", slots("qr-a").get(0), "198.51.100.30"));
        String almost = token.substring(0, 42) + (token.charAt(42) == 'A' ? 'B' : 'A');
        String id = single("SELECT id FROM appointment");
        for (String guess : List.of(almost, PublicTokens.newToken(), id, PublicTokens.hash(token), token.substring(1))) {
            MvcResult result = mvc.perform(get("/api/public/appointments/" + guess)).andReturn();
            assertThat(result.getResponse().getStatus()).as(guess).isEqualTo(404);
            assertThat(result.getResponse().getContentAsString()).doesNotContain("guess@client.test");
            assertThat(mvc.perform(post("/api/public/appointments/" + guess + "/cancel")).andReturn().getResponse().getStatus()).isEqualTo(404);
        }
        for (String code : List.of("qr-c", "QR-A", "x".repeat(33), "qr a")) {
            assertThat(mvc.perform(get("/api/public/booking/" + code + "/slots")).andReturn().getResponse().getStatus()).as(code).isEqualTo(404);
        }
        assertThat(single("SELECT status FROM appointment")).isEqualTo("BOOKED");
    }

    @Test
    void withoutWeeklyHoursTheSitesHoursApplyMondayToSaturday() throws Exception {
        String body = mvc.perform(get("/api/public/booking/qr-site-hours/slots").param("days", "14")).andReturn().getResponse().getContentAsString();
        assertThat(JsonPath.<Integer>read(body, "$.slotMinutes")).isEqualTo(10);
        List<String> times = JsonPath.read(body, "$.slots[*].time");
        List<String> days = JsonPath.read(body, "$.slots[*].day");
        assertThat(times).isNotEmpty().allMatch(t -> t.compareTo("08:00") >= 0 && t.compareTo("17:50") <= 0);
        assertThat(days).noneMatch(d -> java.time.LocalDate.parse(d).getDayOfWeek() == java.time.DayOfWeek.SUNDAY);
    }
}
