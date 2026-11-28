package pl.codeloom.php.core;

/** The E_* error levels (Zend/zend_errors.h). */
public final class ErrorLevels {
    private ErrorLevels() {
    }

    public static final int E_ERROR = 1;
    public static final int E_WARNING = 2;
    public static final int E_PARSE = 4;
    public static final int E_NOTICE = 8;
    public static final int E_CORE_ERROR = 16;
    public static final int E_CORE_WARNING = 32;
    public static final int E_COMPILE_ERROR = 64;
    public static final int E_COMPILE_WARNING = 128;
    public static final int E_USER_ERROR = 256;
    public static final int E_USER_WARNING = 512;
    public static final int E_USER_NOTICE = 1024;
    /** Gone since PHP 8.0 (no error raises it), but the constant remains. */
    public static final int E_STRICT = 2048;
    public static final int E_RECOVERABLE_ERROR = 4096;
    public static final int E_DEPRECATED = 8192;
    public static final int E_USER_DEPRECATED = 16384;
    public static final int E_ALL = 30719;

    /** The level of a diagnostic's label as php_error_cb prints it ("Warning", "Notice", ...); E_ALL if unknown. */
    public static int ofLabel(String label) {
        return switch (label) {
            case "Warning" -> E_WARNING;
            case "Notice" -> E_NOTICE;
            case "Deprecated" -> E_DEPRECATED;
            default -> E_ALL;
        };
    }
}
