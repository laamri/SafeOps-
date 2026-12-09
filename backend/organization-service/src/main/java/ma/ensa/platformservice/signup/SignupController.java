package ma.ensa.platformservice.signup;

import ma.ensa.tiko.context.Module;

import jakarta.validation.Valid;
import ma.ensa.platformservice.signup.SignupDtos.OutboxMessage;
import ma.ensa.platformservice.signup.SignupDtos.SignupCreated;
import ma.ensa.platformservice.signup.SignupDtos.SignupRequest;
import ma.ensa.platformservice.signup.SignupDtos.SignupStatus;
import ma.ensa.platformservice.signup.SignupDtos.VerifyRequest;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Public endpoints (no account yet): the plans, the signup, the e-mail verification, and the
 * signup's own status. An unfinished signup proves itself with the X-Signup-Token it was given.
 */
@RestController
@RequestMapping("/api/platform")
public class SignupController {

    static final String SIGNUP_TOKEN = "X-Signup-Token";

    private final SignupService signups;
    private final JdbcClient jdbc;

    public SignupController(SignupService signups, JdbcClient jdbc) {
        this.signups = signups;
        this.jdbc = jdbc;
    }

    /** The plan table, reference data. A null limit means unlimited; a null price, to be confirmed. */
    public record PlanView(String code, int rank, Integer maxSites, Integer maxStaff, List<String> modules, Integer monthlyPrice) {
    }

    @Module(Module.NONE)
    @GetMapping("/plans")
    public List<PlanView> plans() {
        return jdbc.sql("SELECT code, rank, max_sites, max_staff, modules, monthly_price_minor FROM plan ORDER BY rank")
                .query((rs, i) -> new PlanView(rs.getString("code"), rs.getInt("rank"),
                        (Integer) rs.getObject("max_sites"), (Integer) rs.getObject("max_staff"),
                        List.of((String[]) rs.getArray("modules").getArray()), (Integer) rs.getObject("monthly_price_minor")))
                .list();
    }

    @Module(Module.NONE)
    @PostMapping("/signup")
    @ResponseStatus(HttpStatus.CREATED)
    public SignupCreated signup(@Valid @RequestBody SignupRequest request) {
        return signups.signup(request);
    }

    @Module(Module.NONE)
    @PostMapping("/signup/verify")
    public Map<String, Boolean> verify(@Valid @RequestBody VerifyRequest request) {
        signups.verify(request.token());
        return Map.of("verified", true);
    }

    @Module(Module.NONE)
    @GetMapping("/signup/{signupId}")
    public SignupStatus status(@PathVariable UUID signupId, @RequestHeader(SIGNUP_TOKEN) String token) {
        return signups.status(signupId, token);
    }

    /** Opens the payment provider's checkout for the first month; answers where to send the browser. */
    @Module(Module.NONE)
    @PostMapping("/signup/{signupId}/checkout")
    public Map<String, String> checkout(@PathVariable UUID signupId, @RequestHeader(SIGNUP_TOKEN) String token) {
        return Map.of("redirectUrl", signups.startCheckout(signupId, token).redirectUrl());
    }

    /** SIMULATED e-mail only (404 otherwise). */
    @Module(Module.NONE)
    @GetMapping("/signup/{signupId}/emails")
    public List<OutboxMessage> emails(@PathVariable UUID signupId, @RequestHeader(SIGNUP_TOKEN) String token) {
        return signups.outbox(signupId, token);
    }
}
