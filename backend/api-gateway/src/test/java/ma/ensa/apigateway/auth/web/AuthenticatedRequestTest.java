package ma.ensa.apigateway.auth.web;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

class AuthenticatedRequestTest {

    static MockHttpServletRequest forged() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("X-Auth-Org-Id", "org-b");
        request.addHeader("x-auth-site-ids", "site-b1");
        request.addHeader("X-Auth-Signature", "made-up");
        request.addHeader("X-AUTH-ROLE", "ORG_ADMIN");
        request.addHeader("X-Auth-Something-New", "anything");
        request.addHeader("X-Other", "kept");
        return request;
    }

    @Test
    void everyClientXAuthHeaderIsRemovedWhateverItsName() {
        AuthenticatedRequest wrapped = new AuthenticatedRequest(forged(), Map.of());
        for (String name : List.of("X-Auth-Org-Id", "X-Auth-Site-Ids", "X-Auth-Signature", "X-Auth-Role", "x-auth-something-new")) {
            assertNull(wrapped.getHeader(name), name);
            assertFalse(wrapped.getHeaders(name).hasMoreElements(), name);
        }
        assertFalse(Collections.list(wrapped.getHeaderNames()).stream().anyMatch(n -> n.toLowerCase().startsWith("x-auth-")));
        assertEquals("kept", wrapped.getHeader("X-Other"));
    }

    @Test
    void onlyTheSignedContextIsForwarded() {
        AuthenticatedRequest wrapped = new AuthenticatedRequest(forged(), Map.of("X-Auth-Org-Id", "org-a", "X-Auth-Signature", "real"));
        assertEquals("org-a", wrapped.getHeader("x-auth-org-id"));
        assertEquals(List.of("org-a"), Collections.list(wrapped.getHeaders("X-Auth-Org-Id")));
        assertEquals("real", wrapped.getHeader("X-Auth-Signature"));
        assertNull(wrapped.getHeader("X-Auth-Role"));
        assertNull(wrapped.getHeader("X-Auth-Something-New"));
    }

    @Test
    void aLineBreakCannotInjectAHeader() {
        AuthenticatedRequest wrapped = new AuthenticatedRequest(new MockHttpServletRequest(), Map.of("X-Auth-Email", "a@b.c\r\nX-Evil: 1"));
        assertEquals("a@b.cX-Evil: 1", wrapped.getHeader("X-Auth-Email"));
    }
}
