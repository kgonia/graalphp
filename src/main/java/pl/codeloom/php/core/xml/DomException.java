package pl.codeloom.php.core.xml;

/**
 * A DOM error the adapters turn into PHP's {@code DOMException} (with {@link #code} as its {@code $code}), e.g.
 * "Wrong Document Error" (4), "Hierarchy Request Error" (3), "Not Found Error" (8). Messages are php-src's
 * ({@code php_dom_throw_error}).
 */
public final class DomException extends RuntimeException {
    public static final int INDEX_SIZE_ERR = 1;
    public static final int HIERARCHY_REQUEST_ERR = 3;
    public static final int WRONG_DOCUMENT_ERR = 4;
    public static final int INVALID_CHARACTER_ERR = 5;
    public static final int NO_MODIFICATION_ALLOWED_ERR = 7;
    public static final int NOT_FOUND_ERR = 8;
    public static final int NOT_SUPPORTED_ERR = 9;
    public static final int INVALID_STATE_ERR = 11;
    public static final int SYNTAX_ERR = 12;
    public static final int NAMESPACE_ERR = 14;

    /** DOMException::$code. */
    public final int code;

    public DomException(int code) {
        this(code, message(code));
    }

    public DomException(int code, String message) {
        super(message, null, false, false);
        this.code = code;
    }

    /** php_dom_throw_error's message for code. */
    public static String message(int code) {
        return switch (code) {
            case INDEX_SIZE_ERR -> "Index Size Error";
            case HIERARCHY_REQUEST_ERR -> "Hierarchy Request Error";
            case WRONG_DOCUMENT_ERR -> "Wrong Document Error";
            case INVALID_CHARACTER_ERR -> "Invalid Character Error";
            case NO_MODIFICATION_ALLOWED_ERR -> "No Modification Allowed Error";
            case NOT_FOUND_ERR -> "Not Found Error";
            case NOT_SUPPORTED_ERR -> "Not Supported Error";
            case INVALID_STATE_ERR -> "Invalid State Error";
            case SYNTAX_ERR -> "Syntax Error";
            case NAMESPACE_ERR -> "Namespace Error";
            default -> "Unhandled Error";
        };
    }
}
