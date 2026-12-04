package pl.codeloom.php.core.xml;

import java.util.List;

/**
 * ext/libxml's constants, with PHP 8.5.13's exact values (checked against {@code php:8.5-cli}, libxml2 2.9.14):
 * parse options (libxml2's {@code XML_PARSE_*} / {@code HTML_PARSE_*}), save options ({@code XML_SAVE_*}) and the
 * error levels. They are plain {@code int}s so a {@code LIBXML_*} bitmask from PHP is tested with one AND.
 */
public final class XmlOptions {
    private XmlOptions() {
    }

    /** LIBXML_VERSION of the reference build (libxml2 2.9.14). A libxml2 backend reports its own (TODO XML-4). */
    public static final int LIBXML_VERSION = 20914;
    public static final String LIBXML_DOTTED_VERSION = "2.9.14";
    public static final int LIBXML_LOADED_VERSION = 20914;

    /** XML_PARSE_RECOVER (PHP 8.4+). */
    public static final int LIBXML_RECOVER = 1;
    /** XML_PARSE_NOENT: substitute entities. */
    public static final int LIBXML_NOENT = 2;
    /** XML_PARSE_DTDLOAD. */
    public static final int LIBXML_DTDLOAD = 4;
    /** XML_PARSE_DTDATTR. */
    public static final int LIBXML_DTDATTR = 8;
    /** XML_PARSE_DTDVALID. */
    public static final int LIBXML_DTDVALID = 16;
    /** XML_PARSE_NOERROR: suppress error reports. */
    public static final int LIBXML_NOERROR = 32;
    /** XML_PARSE_NOWARNING: suppress warning reports. */
    public static final int LIBXML_NOWARNING = 64;
    /** XML_PARSE_PEDANTIC. */
    public static final int LIBXML_PEDANTIC = 128;
    /** XML_PARSE_NOBLANKS: drop ignorable (whitespace-only) text nodes. */
    public static final int LIBXML_NOBLANKS = 256;
    /** XML_PARSE_XINCLUDE. */
    public static final int LIBXML_XINCLUDE = 1024;
    /** XML_PARSE_NONET. */
    public static final int LIBXML_NONET = 2048;
    /** XML_PARSE_NSCLEAN. */
    public static final int LIBXML_NSCLEAN = 8192;
    /** XML_PARSE_NOCDATA: merge CDATA as text nodes. */
    public static final int LIBXML_NOCDATA = 16384;
    /** XML_PARSE_COMPACT. */
    public static final int LIBXML_COMPACT = 65536;
    /** XML_PARSE_HUGE. */
    public static final int LIBXML_PARSEHUGE = 524288;
    /** XML_PARSE_BIG_LINES. */
    public static final int LIBXML_BIGLINES = 4194304;
    /**
     * XML_PARSE_NO_XXE (libxml2 >= 2.13 only; PHP defines LIBXML_NO_XXE only when built against such a libxml2, so
     * the 2.9.14 reference build does NOT define it: it is not in {@link #CONSTANT_NAMES}).
     */
    public static final int LIBXML_NO_XXE = 8388608;

    /** XML_SAVE_NO_DECL: saveXML() without the XML declaration. */
    public static final int LIBXML_NOXMLDECL = 2;
    /** XML_SAVE_NO_EMPTY: {@code <a></a>} instead of {@code <a/>} (a save option for saveXML()). */
    public static final int LIBXML_NOEMPTYTAG = 4;
    /** XML_SCHEMA_VAL_VC_I_CREATE. */
    public static final int LIBXML_SCHEMA_CREATE = 1;
    /** HTML_PARSE_NOIMPLIED. */
    public static final int LIBXML_HTML_NOIMPLIED = 8192;
    /** HTML_PARSE_NODEFDTD. */
    public static final int LIBXML_HTML_NODEFDTD = 4;

    public static final int LIBXML_ERR_NONE = 0;
    public static final int LIBXML_ERR_WARNING = 1;
    public static final int LIBXML_ERR_ERROR = 2;
    public static final int LIBXML_ERR_FATAL = 3;

    /** The constant names PHP 8.5.13 defines (get_defined_constants(true)['libxml'] order), for the adapters. */
    public static final List<String> CONSTANT_NAMES = List.of(
            "LIBXML_VERSION", "LIBXML_DOTTED_VERSION", "LIBXML_LOADED_VERSION", "LIBXML_RECOVER", "LIBXML_NOENT",
            "LIBXML_DTDLOAD", "LIBXML_DTDATTR", "LIBXML_DTDVALID", "LIBXML_NOERROR", "LIBXML_NOWARNING",
            "LIBXML_NOBLANKS", "LIBXML_XINCLUDE", "LIBXML_NSCLEAN", "LIBXML_NOCDATA", "LIBXML_NONET",
            "LIBXML_PEDANTIC", "LIBXML_COMPACT", "LIBXML_NOXMLDECL", "LIBXML_PARSEHUGE", "LIBXML_BIGLINES",
            "LIBXML_NOEMPTYTAG", "LIBXML_SCHEMA_CREATE", "LIBXML_HTML_NOIMPLIED", "LIBXML_HTML_NODEFDTD",
            "LIBXML_ERR_NONE", "LIBXML_ERR_WARNING", "LIBXML_ERR_ERROR", "LIBXML_ERR_FATAL");

    /**
     * The value of a constant named in {@link #CONSTANT_NAMES}: an {@code Integer} or (LIBXML_DOTTED_VERSION) a
     * {@code String}; null for an unknown name. Adapters convert to their PHP representation.
     */
    public static Object constant(String name) {
        return switch (name) {
            case "LIBXML_VERSION" -> LIBXML_VERSION;
            case "LIBXML_DOTTED_VERSION" -> LIBXML_DOTTED_VERSION;
            case "LIBXML_LOADED_VERSION" -> LIBXML_LOADED_VERSION;
            case "LIBXML_RECOVER" -> LIBXML_RECOVER;
            case "LIBXML_NOENT" -> LIBXML_NOENT;
            case "LIBXML_DTDLOAD" -> LIBXML_DTDLOAD;
            case "LIBXML_DTDATTR" -> LIBXML_DTDATTR;
            case "LIBXML_DTDVALID" -> LIBXML_DTDVALID;
            case "LIBXML_NOERROR" -> LIBXML_NOERROR;
            case "LIBXML_NOWARNING" -> LIBXML_NOWARNING;
            case "LIBXML_NOBLANKS" -> LIBXML_NOBLANKS;
            case "LIBXML_XINCLUDE" -> LIBXML_XINCLUDE;
            case "LIBXML_NSCLEAN" -> LIBXML_NSCLEAN;
            case "LIBXML_NOCDATA" -> LIBXML_NOCDATA;
            case "LIBXML_NONET" -> LIBXML_NONET;
            case "LIBXML_PEDANTIC" -> LIBXML_PEDANTIC;
            case "LIBXML_COMPACT" -> LIBXML_COMPACT;
            case "LIBXML_NOXMLDECL" -> LIBXML_NOXMLDECL;
            case "LIBXML_PARSEHUGE" -> LIBXML_PARSEHUGE;
            case "LIBXML_BIGLINES" -> LIBXML_BIGLINES;
            case "LIBXML_NOEMPTYTAG" -> LIBXML_NOEMPTYTAG;
            case "LIBXML_SCHEMA_CREATE" -> LIBXML_SCHEMA_CREATE;
            case "LIBXML_HTML_NOIMPLIED" -> LIBXML_HTML_NOIMPLIED;
            case "LIBXML_HTML_NODEFDTD" -> LIBXML_HTML_NODEFDTD;
            case "LIBXML_ERR_NONE" -> LIBXML_ERR_NONE;
            case "LIBXML_ERR_WARNING" -> LIBXML_ERR_WARNING;
            case "LIBXML_ERR_ERROR" -> LIBXML_ERR_ERROR;
            case "LIBXML_ERR_FATAL" -> LIBXML_ERR_FATAL;
            default -> null;
        };
    }

    public static boolean has(int options, int flag) {
        return (options & flag) != 0;
    }
}
