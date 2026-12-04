package pl.codeloom.php.core.xml;

/**
 * One libxml2 diagnostic, as PHP's {@code LibXMLError} object shows it: {@code level} (LIBXML_ERR_WARNING / _ERROR /
 * _FATAL), libxml2's {@code xmlParserErrors} {@code code}, the 1-based {@code column} and {@code line} libxml2
 * reports, the {@code message} with libxml2's trailing newline, and the {@code file} ("" for a string input; the URI
 * for a file).
 *
 * <p>Codes and messages follow libxml2 2.9.14 (the library PHP 8.5.13's official docker image links), e.g. 76
 * "Opening and ending tag mismatch: b line 1 and a\n", 77 "Premature end of data in tag a line 1\n", 5 "Extra
 * content at the end of the document\n", 4 "Start tag expected, '<' not found\n".
 */
public record LibxmlError(int level, int code, int column, String message, String file, int line) {
    /** XML_ERR_DOCUMENT_EMPTY. */
    public static final int DOCUMENT_EMPTY = 4;
    /** XML_ERR_DOCUMENT_END ("Extra content at the end of the document"). */
    public static final int DOCUMENT_END = 5;
    /** XML_ERR_INVALID_CHAR: "Input is not proper UTF-8", "xmlParseCharRef: invalid xmlChar value n". */
    public static final int INVALID_CHAR = 9;
    /** XML_ERR_UNDECLARED_ENTITY ("Entity 'x' not defined"). */
    public static final int UNDECLARED_ENTITY = 26;
    /** XML_ERR_LT_IN_ATTRIBUTE. */
    public static final int LT_IN_ATTRIBUTE = 38;
    /** XML_ERR_ATTRIBUTE_NOT_STARTED ("AttValue: \" or ' expected"). */
    public static final int ATTRIBUTE_NOT_STARTED = 39;
    /** XML_ERR_ATTRIBUTE_REDEFINED. */
    public static final int ATTRIBUTE_REDEFINED = 42;
    /** XML_ERR_COMMENT_NOT_FINISHED. */
    public static final int COMMENT_NOT_FINISHED = 45;
    /** XML_ERR_PI_NOT_FINISHED. */
    public static final int PI_NOT_FINISHED = 47;
    /** XML_ERR_CDATA_NOT_FINISHED. */
    public static final int CDATA_NOT_FINISHED = 63;
    /** XML_ERR_MISPLACED_CDATA_END ("Sequence ']]>' not allowed in content"). */
    public static final int MISPLACED_CDATA_END = 62;
    /** XML_ERR_NAME_REQUIRED ("StartTag: invalid element name"). */
    public static final int NAME_REQUIRED = 68;
    /** XML_ERR_GT_REQUIRED ("Couldn't find end of Start Tag x line n"). */
    public static final int GT_REQUIRED = 73;
    /** XML_ERR_LTSLASH_REQUIRED ("EndTag: '</' not found"). */
    public static final int LTSLASH_REQUIRED = 74;
    /** XML_ERR_TAG_NAME_MISMATCH. */
    public static final int TAG_NAME_MISMATCH = 76;
    /** XML_ERR_TAG_NOT_FINISHED ("Premature end of data in tag x line n"). */
    public static final int TAG_NOT_FINISHED = 77;
    /** XML_NS_ERR_UNDEFINED_NAMESPACE ("Namespace prefix p on r is not defined", a recoverable ERROR). */
    public static final int NS_UNDEFINED_NAMESPACE = 201;

    /** A fatal error (LIBXML_ERR_FATAL) at line/column of a string input. */
    public static LibxmlError fatal(int code, String message, int line, int column) {
        return new LibxmlError(XmlOptions.LIBXML_ERR_FATAL, code, column, message + "\n", "", line);
    }

    /** A recoverable error (LIBXML_ERR_ERROR), e.g. an undefined namespace prefix. */
    public static LibxmlError error(int code, String message, int line, int column) {
        return new LibxmlError(XmlOptions.LIBXML_ERR_ERROR, code, column, message + "\n", "", line);
    }

    /** The warning text php-src emits when internal errors are off (without the "Class::method(): " prefix). */
    public String warningText() {
        String m = message.endsWith("\n") ? message.substring(0, message.length() - 1) : message;
        if (line == 0 && column == 0 && file.isEmpty()) {
            // XPath / non-parser diagnostics carry no location: php prints just the message
            return m;
        }
        return file.isEmpty() ? m + " in Entity, line: " + line : m + " in " + file + ", line: " + line;
    }
}
