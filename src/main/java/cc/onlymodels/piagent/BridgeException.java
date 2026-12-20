package cc.onlymodels.piagent;

/** Any failure that should be reported as a clean JSON error instead of a stack trace. */
public class BridgeException extends RuntimeException {
    public BridgeException(String message) {
        super(message);
    }

    public BridgeException(String message, Throwable cause) {
        super(message, cause);
    }
}
