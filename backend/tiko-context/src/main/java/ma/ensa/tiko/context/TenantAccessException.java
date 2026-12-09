package ma.ensa.tiko.context;

/** A refusal decided from the caller's context: HTTP status and a stable code for the web app. */
public class TenantAccessException extends RuntimeException {

    private final int status;
    private final String code;

    public TenantAccessException(int status, String code) {
        super(code);
        this.status = status;
        this.code = code;
    }

    public int status() {
        return status;
    }

    public String code() {
        return code;
    }
}
