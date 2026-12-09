package ma.ensa.tiko.context;

import java.util.List;

/** The headers the api-gateway sets. Any of them coming from a client is removed by the gateway. */
public final class ContextHeaders {

    public static final String SUBJECT = "X-Auth-Subject";
    public static final String EMAIL = "X-Auth-Email";
    public static final String ORGANIZATION = "X-Auth-Org-Id";
    public static final String ORGANIZATION_STATUS = "X-Auth-Org-Status";
    public static final String ROLE = "X-Auth-Role";
    public static final String SITES = "X-Auth-Site-Ids";
    public static final String READ_ONLY = "X-Auth-Read-Only";
    /** The optional modules of the organization's plan (comma separated). */
    public static final String MODULES = "X-Auth-Modules";
    public static final String TIMESTAMP = "X-Auth-Timestamp";
    public static final String SIGNATURE = "X-Auth-Signature";

    /** Every name in the X-Auth-* family is reserved: the gateway strips all of them from clients. */
    public static final String PREFIX = "x-auth-";

    public static final List<String> ALL = List.of(SUBJECT, EMAIL, ORGANIZATION, ORGANIZATION_STATUS, ROLE, SITES, MODULES,
            READ_ONLY, TIMESTAMP, SIGNATURE);

    private ContextHeaders() {
    }
}
