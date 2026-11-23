package ma.ensa.apigateway.auth.web;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Step 2D.1: the client IP of the rate limits cannot be chosen by the client. */
class ClientAddressTest {

    final ClientAddress clients = new ClientAddress(List.of(JwtAuthenticationFilter.DEFAULT_TRUSTED_PROXIES.split(",")));

    static MockHttpServletRequest from(String peer, String forwarded) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr(peer);
        if (forwarded != null) {
            request.addHeader("X-Forwarded-For", forwarded);
        }
        return request;
    }

    @Test
    void aDirectClientIsItsPeerAddressWhateverItWrites() {
        assertThat(clients.of(from("203.0.113.7", "1.2.3.4"))).isEqualTo("203.0.113.7");
    }

    @Test
    void behindTheTrustedNginxTheRightmostUntrustedHopIsTheClient() {
        // the client wrote "1.2.3.4" itself; nginx appended the address it saw
        assertThat(clients.of(from("172.18.0.5", "1.2.3.4, 198.51.100.9"))).isEqualTo("198.51.100.9");
        assertThat(clients.of(from("172.18.0.5", "198.51.100.9, 10.0.0.3"))).isEqualTo("198.51.100.9");
        assertThat(clients.of(from("172.18.0.5", null))).isEqualTo("172.18.0.5");
        assertThat(clients.of(from("172.18.0.5", "not-an-ip"))).isEqualTo("not-an-ip");
    }

    @Test
    void ranges() {
        assertThat(clients.isTrusted("172.16.0.1")).isTrue();
        assertThat(clients.isTrusted("172.32.0.1")).isFalse();
        assertThat(clients.isTrusted("::1")).isTrue();
        assertThat(clients.isTrusted("example.com")).isFalse();
    }
}
