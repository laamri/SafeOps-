package ma.ensa.apigateway.auth.web;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import ma.ensa.tiko.context.ContextHeaders;

import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The request as the downstream services see it:
 * <ul>
 *     <li>EVERY header of the X-Auth-* family the client sent is removed, whatever its exact name;</li>
 *     <li>only the caller context signed by this gateway is added (see tiko-context ContextSigner).</li>
 * </ul>
 * Services verify the signature, so headers a client manages to send by any other way are refused.
 */
public class AuthenticatedRequest extends HttpServletRequestWrapper {

    private final Map<String, String> context;

    /** @param signedContext the signed X-Auth-* headers, empty on public paths */
    public AuthenticatedRequest(HttpServletRequest request, Map<String, String> signedContext) {
        super(request);
        Map<String, String> clean = new LinkedHashMap<>();
        signedContext.forEach((name, value) -> clean.put(name, value == null ? "" : value.replaceAll("[\\r\\n]", "")));
        this.context = clean;
    }

    static boolean reserved(String name) {
        return name != null && name.toLowerCase(Locale.ROOT).startsWith(ContextHeaders.PREFIX);
    }

    @Override
    public String getHeader(String name) {
        if (reserved(name)) {
            return context.get(canonical(name));
        }
        return super.getHeader(name);
    }

    @Override
    public Enumeration<String> getHeaders(String name) {
        if (reserved(name)) {
            String value = context.get(canonical(name));
            return Collections.enumeration(value == null ? List.of() : List.of(value));
        }
        return super.getHeaders(name);
    }

    @Override
    public Enumeration<String> getHeaderNames() {
        Set<String> names = new LinkedHashSet<>();
        Enumeration<String> original = super.getHeaderNames();
        while (original != null && original.hasMoreElements()) {
            String name = original.nextElement();
            if (!reserved(name)) {
                names.add(name);
            }
        }
        names.addAll(context.keySet());
        return Collections.enumeration(names);
    }

    private String canonical(String name) {
        for (String managed : context.keySet()) {
            if (managed.equalsIgnoreCase(name)) {
                return managed;
            }
        }
        return name;
    }
}
