package ma.ensa.tiko.context;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import java.util.regex.Pattern;

/**
 * The secrets a customer holds without an account: a ticket's tracking token, an appointment's
 * management token. 32 bytes from {@link SecureRandom} (256 bits), base64url without padding
 * (43 characters).
 *
 * <p>Only the SHA-256 of a token is stored. A token is found by looking up its hash, so the
 * database never compares the secret itself and a timing difference could only reveal something
 * about a hash, never about the token. {@link #sameHash} compares in constant time where a
 * comparison happens in code.
 */
public final class PublicTokens {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9_-]{43}");

    private PublicTokens() {
    }

    public static String newToken() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /** A token has exactly the shape {@link #newToken} produces: anything else is not looked up at all. */
    public static boolean wellFormed(String token) {
        return token != null && TOKEN.matcher(token).matches();
    }

    /** Lower-case hex SHA-256 (64 characters). */
    public static String hash(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public static boolean sameHash(String a, String b) {
        return a != null && b != null && MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }
}
