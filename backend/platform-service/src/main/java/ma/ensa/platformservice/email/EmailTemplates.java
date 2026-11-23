package ma.ensa.platformservice.email;

import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Every e-mail is written from the French dictionary emails/emails_fr.properties, by key: the code
 * that sends an e-mail names a template and its values, never a sentence. A value is inserted as
 * text (an e-mail is plain text: nothing is interpreted).
 */
@Component
public class EmailTemplates {

    public record Rendered(String subject, String body) {
    }

    /** The templates another service may ask for (EmailRequested): customer e-mails only. */
    public static final Set<String> CUSTOMER = Set.of("queue.soon_next", "queue.soon_ahead", "appointment.confirmed", "appointment.moved",
            "appointment.reminder");

    private static final Pattern PLACEHOLDER = Pattern.compile("\\{([a-zA-Z]+)}");

    private final Properties dictionary = new Properties();

    public EmailTemplates() {
        try (InputStream in = EmailTemplates.class.getResourceAsStream("/emails/emails_fr.properties")) {
            if (in == null) {
                throw new IllegalStateException("emails/emails_fr.properties is missing");
            }
            dictionary.load(new InputStreamReader(in, StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    public boolean exists(String template) {
        return dictionary.containsKey(template + ".subject") && dictionary.containsKey(template + ".body");
    }

    public Rendered render(String template, Map<String, String> params) {
        if (!exists(template)) {
            throw new IllegalArgumentException("no e-mail template " + template);
        }
        return new Rendered(fill(dictionary.getProperty(template + ".subject"), params), fill(dictionary.getProperty(template + ".body"), params));
    }

    private static String fill(String text, Map<String, String> params) {
        Matcher m = PLACEHOLDER.matcher(text);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            String key = m.group(1);
            String value;
            if (key.equals("hello")) {
                String name = params.getOrDefault("name", "");
                value = name == null || name.isBlank() ? "Bonjour," : "Bonjour " + name.trim() + ",";
            } else {
                value = params.getOrDefault(key, "");
            }
            m.appendReplacement(out, Matcher.quoteReplacement(value == null ? "" : value));
        }
        m.appendTail(out);
        return out.toString();
    }

    /** Every key of the dictionary (tests check that each template has both parts). */
    public Set<String> keys() {
        return dictionary.stringPropertyNames();
    }
}
