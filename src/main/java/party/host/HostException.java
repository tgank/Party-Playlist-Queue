package party.host;

/**
 * A host action was refused. Carries the HTTP status and error code the servlet sends back.
 * Unchecked so it can be thrown inside DBConnection.inTransaction, which rolls back on it.
 */
public class HostException extends RuntimeException {
    private final int status;
    private final String code;

    public HostException(int status, String code, String message) {
        this(status, code, message, null);
    }

    public HostException(int status, String code, String message, Throwable cause) {
        super(message, cause);
        this.status = status;
        this.code = code;
    }

    public int getStatus() { return status; }
    public String getCode() { return code; }
}
