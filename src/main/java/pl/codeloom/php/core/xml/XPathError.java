package pl.codeloom.php.core.xml;

/** A libxml2 XPath error (xmlXPathError code + its message) raised while compiling or evaluating; never escapes the core. */
final class XPathError extends RuntimeException {
    /** XPATH_UNFINISHED_LITERAL_ERROR. */
    static final int UNFINISHED_LITERAL = 1202;
    /** XPATH_UNDEF_VARIABLE_ERROR. */
    static final int UNDEF_VARIABLE = 1205;
    /** XPATH_INVALID_PREDICATE_ERROR. */
    static final int INVALID_PREDICATE = 1206;
    /** XPATH_EXPR_ERROR. */
    static final int EXPR_ERROR = 1207;
    /** XPATH_UNCLOSED_ERROR (a node type test without its closing parenthesis). */
    static final int UNCLOSED = 1208;
    /** XPATH_UNKNOWN_FUNC_ERROR. */
    static final int UNKNOWN_FUNC = 1209;
    /** XPATH_INVALID_TYPE. */
    static final int INVALID_TYPE = 1211;
    /** XPATH_INVALID_CTXT_SIZE (last() outside a predicate). */
    static final int INVALID_CTXT_SIZE = 1213;
    /** XPATH_INVALID_CTXT_POSITION (position() outside a predicate). */
    static final int INVALID_CTXT_POSITION = 1214;
    /** XPATH_INVALID_ARITY. */
    static final int INVALID_ARITY = 1212;
    /** XPATH_UNDEF_PREFIX_ERROR. */
    static final int UNDEF_PREFIX = 1219;

    private static final long serialVersionUID = 1L;

    /** libxml2's error code. */
    final int code;

    XPathError(int code) {
        super(messageOf(code), null, false, false);
        this.code = code;
    }

    /** An error whose diagnostics were already reported (code 0). */
    XPathError() {
        super("reported", null, false, false);
        this.code = 0;
    }

    /** The text libxml2's xmlXPathErrorMessages gives {@code code} (without the newline __xmlRaiseError appends). */
    static String messageOf(int code) {
        switch (code) {
            case UNFINISHED_LITERAL:
                return "Unfinished literal";
            case UNDEF_VARIABLE:
                return "Undefined variable";
            case INVALID_PREDICATE:
                return "Invalid predicate";
            case EXPR_ERROR:
                return "Invalid expression";
            case UNCLOSED:
                return "Missing closing curly brace";
            case INVALID_CTXT_SIZE:
                return "Invalid context size";
            case INVALID_CTXT_POSITION:
                return "Invalid context position";
            case UNKNOWN_FUNC:
                return "Unregistered function";
            case INVALID_TYPE:
                return "Invalid type";
            case INVALID_ARITY:
                return "Invalid number of arguments";
            case UNDEF_PREFIX:
                return "Undefined namespace prefix";
            default:
                return "Unknown error";
        }
    }

    /** The diagnostic as libxml_get_errors() shows it (level ERROR, no line / column). */
    LibxmlError toLibxmlError() {
        return new LibxmlError(XmlOptions.LIBXML_ERR_ERROR, code, 0, getMessage() + "\n", "", 0);
    }
}
