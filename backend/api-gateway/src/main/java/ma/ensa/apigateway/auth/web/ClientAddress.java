package ma.ensa.apigateway.auth.web;

import jakarta.servlet.http.HttpServletRequest;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.List;

/**
 * The client's IP address, for the rate limits of the public endpoints. X-Forwarded-For is a
 * client-controlled header: it is read only when the direct peer is a trusted proxy (the web
 * front's nginx, an ingress), and then from the right, skipping the trusted proxies, so a value a
 * client wrote at the left is never taken.
 */
public final class ClientAddress {

    private record Range(byte[] network, int bits) {
    }

    private final List<Range> trusted;

    /** @param trustedProxies CIDR ranges, e.g. "10.0.0.0/8, 172.16.0.0/12, 127.0.0.1/32" */
    public ClientAddress(List<String> trustedProxies) {
        this.trusted = trustedProxies.stream().map(String::trim).filter(s -> !s.isEmpty()).map(ClientAddress::range).toList();
    }

    public String of(HttpServletRequest request) {
        String peer = request.getRemoteAddr();
        if (!isTrusted(peer)) {
            return peer;
        }
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded == null || forwarded.isBlank()) {
            return peer;
        }
        String[] hops = forwarded.split(",");
        for (int i = hops.length - 1; i >= 0; i--) {
            String hop = hops[i].trim();
            if (!hop.isEmpty() && !isTrusted(hop)) {
                return hop.length() > 64 ? hop.substring(0, 64) : hop;
            }
        }
        return peer;
    }

    boolean isTrusted(String address) {
        byte[] bytes = literal(address);
        if (bytes == null) {
            return false;
        }
        for (Range r : trusted) {
            if (r.network().length == bytes.length && matches(bytes, r)) {
                return true;
            }
        }
        return false;
    }

    private static boolean matches(byte[] address, Range r) {
        int full = r.bits() / 8;
        for (int i = 0; i < full; i++) {
            if (address[i] != r.network()[i]) {
                return false;
            }
        }
        int rest = r.bits() % 8;
        if (rest == 0) {
            return true;
        }
        int mask = (0xFF << (8 - rest)) & 0xFF;
        return (address[full] & mask) == (r.network()[full] & mask);
    }

    private static Range range(String cidr) {
        String[] parts = cidr.split("/");
        byte[] network = literal(parts[0]);
        if (network == null) {
            throw new IllegalArgumentException("not an IP range: " + cidr);
        }
        int bits = parts.length > 1 ? Integer.parseInt(parts[1]) : network.length * 8;
        return new Range(network, bits);
    }

    /** An IP literal only: never a DNS lookup. */
    private static byte[] literal(String address) {
        if (address == null || address.isBlank() || !address.matches("[0-9a-fA-F:.]+")) {
            return null;
        }
        try {
            return InetAddress.getByName(address).getAddress();
        } catch (UnknownHostException e) {
            return null;
        }
    }
}
