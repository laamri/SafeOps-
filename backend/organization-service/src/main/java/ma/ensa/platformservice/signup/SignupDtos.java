package ma.ensa.platformservice.signup;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.time.LocalDate;
import java.util.UUID;

public final class SignupDtos {

    private SignupDtos() {
    }

    public record SignupRequest(
            @NotBlank @Size(max = 120) String organizationName,
            @NotBlank @Pattern(regexp = "clinic|agency|counter") String type,
            @NotBlank @Pattern(regexp = "ESSENTIEL|PRO|MULTI_SITES") String plan,
            @NotBlank @Size(max = 120) String adminName,
            @NotBlank @Email @Size(max = 254) String email,
            // never stored here: handed to the identity provider once
            @NotBlank @Size(min = 8, max = 128) String password) {

        @Override
        public String toString() {
            return "SignupRequest[organizationName=" + organizationName + ", type=" + type + ", plan=" + plan + ", email=" + email + "]";
        }
    }

    /** The browser keeps {signupId, signupToken} to follow the signup before it can log in. */
    public record SignupCreated(UUID signupId, String signupToken, UUID organizationId, String status) {
    }

    public record VerifyRequest(@NotBlank @Size(max = 100) String token) {
    }

    /** amountMinor: the first month pro rata, in centimes (null while the plan price is not decided). */
    public record Checkout(String plan, Integer monthlyPriceMinor, Integer amountMinor, LocalDate periodStart, LocalDate periodEnd,
                           int days, int daysInMonth, LocalDate nextFullPayment) {
    }

    public record SignupStatus(UUID organizationId, String organizationName, String type, String plan, String status,
                               String email, boolean emailVerified, Checkout checkout) {
    }

    public record OutboxMessage(String recipient, String subject, String body) {
    }
}
