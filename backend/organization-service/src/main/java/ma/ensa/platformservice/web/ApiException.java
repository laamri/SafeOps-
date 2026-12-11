package ma.ensa.platformservice.web;

import org.springframework.http.HttpStatus;

/**
 * A refusal with a stable code. The web app translates the code; the message is for logs only.
 * Codes shared with the front-end: INVALID, NOT_FOUND, FORBIDDEN, PLAN_LIMIT, LAST_ADMIN, ...
 */
public class ApiException extends RuntimeException {

    private final HttpStatus status;
    private final String code;

    public ApiException(HttpStatus status, String code) {
        this(status, code, code);
    }

    public ApiException(HttpStatus status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    public HttpStatus status() {
        return status;
    }

    public String code() {
        return code;
    }
}
