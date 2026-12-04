package pl.codeloom.php.core.xml;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * The Java backend's tolerant HTML 4 parser: a port of libxml2 2.9.14's {@code HTMLparser.c} (the pull parser PHP's
 * {@code DOMDocument::loadHTML} drives with {@code htmlParseDocument}) plus the SAX2 tree builder it feeds
 * ({@code xmlSAX2StartElement}, {@code xmlSAX2Characters}, ...). It is deliberately <em>not</em> an HTML5 parser:
 * names are lower-cased, attributes may be unquoted or bare, {@code html}/{@code head}/{@code body}/{@code p} are
 * implied, the {@code htmlStartClose} pair table auto-closes {@code p}/{@code li}/{@code td}/..., end tags recover by
 * the {@code htmlEndPriority} rules, and misplaced content ends up exactly where libxml2 puts it (for example a second
 * root element becomes a child of the first one).
 *
 * <p>Input handling follows libxml2 too: without a {@code <?xm...} prefix or a BOM the document starts in the
 * "charset unknown" state, so the first byte &gt;= 0x80 switches the rest of the input to the encoding an
 * {@code http-equiv ... charset=} meta announces later in the text, or to ISO-8859-1; with a {@code <?xml ...?>} prefix
 * (the WordPress trick) or a BOM the input is UTF-8, validated, and the first invalid sequence reports
 * {@code Input is not proper UTF-8, indicate encoding !} and switches the rest to ISO-8859-1. {@code <meta charset>}
 * and {@code http-equiv} switch the remainder to the declared encoding and become {@link XmlDoc#encoding}.
 *
 * <p>All state lives in one {@code Parser} per call; nothing is static, thread-local or shared. Errors go to the
 * {@link LibxmlState} as level-2 {@link LibxmlError}s with libxml2's codes (801 {@code Tag x invalid}, 76 {@code
 * Unexpected end tag : x}, ...) and the line / column libxml2's input cursor has at that moment.
 */
final class JavaHtmlParser {
    private JavaHtmlParser() {
    }

    /** See {@link XmlBackend#parseHtml}. */
    static XmlDoc parse(byte[] source, int options, LibxmlState state, String uri) {
        return new Parser(source, options, state, uri).parseDocument();
    }

    /** HTML_PARSE_RECOVER. */
    private static final int OPT_RECOVER = 1;
    /** HTML_PARSE_NOIMPLIED. */
    private static final int OPT_NOIMPLIED = 8192;
    /** HTML_PARSE_NODEFDTD. */
    private static final int OPT_NODEFDTD = 4;
    /** HTML_PARSE_IGNORE_ENC. */
    private static final int OPT_IGNORE_ENC = 2097152;
    /** XML_PARSE_NOBLANKS. */
    private static final int OPT_NOBLANKS = 256;

    private static final int E_INVALID_HEX_CHARREF = 6;
    private static final int E_INVALID_DEC_CHARREF = 7;
    private static final int E_INVALID_CHARREF = 8;
    private static final int E_INVALID_CHAR = 9;
    private static final int E_ENTITYREF_SEMICOL_MISSING = 23;
    private static final int E_UNSUPPORTED_ENCODING = 32;
    private static final int E_ATTRIBUTE_NOT_FINISHED = 40;
    private static final int E_ATTRIBUTE_REDEFINED = 42;
    private static final int E_LITERAL_NOT_STARTED = 43;
    private static final int E_LITERAL_NOT_FINISHED = 44;
    private static final int E_COMMENT_NOT_FINISHED = 45;
    private static final int E_PI_NOT_STARTED = 46;
    private static final int E_PI_NOT_FINISHED = 47;
    private static final int E_DOCTYPE_NOT_FINISHED = 61;
    private static final int E_SPACE_REQUIRED = 65;
    private static final int E_NAME_REQUIRED = 68;
    private static final int E_URI_REQUIRED = 70;
    private static final int E_PUBID_REQUIRED = 71;
    private static final int E_GT_REQUIRED = 73;
    private static final int E_LTSLASH_REQUIRED = 74;
    private static final int E_TAG_NAME_MISMATCH = 76;
    private static final int E_INVALID_ENCODING = 81;
    private static final int E_NS_QNAME = 202;
    private static final int E_DTD_ID_REDEFINED = 513;
    private static final int E_DTD_XMLID_VALUE = 539;
    private static final int E_HTML_STRUCTURE = 800;
    private static final int E_HTML_UNKNOWN_TAG = 801;

    /** libxml2's HTML_PARSER_BUFFER_SIZE: tag and attribute names are cut at this many characters. */
    private static final int NAME_LIMIT = 100;

    /** A growing byte buffer (libxml2's {@code buf}/{@code COPY_BUF}). */
    private static final class Bytes {
        private byte[] a = new byte[64];
        private int n;

        void put(int b) {
            if (n == a.length) {
                a = Arrays.copyOf(a, n * 2);
            }
            a[n++] = (byte) b;
        }

        /** The UTF-8 encoding of a code point (libxml2's xmlCopyChar / the open-coded encoders). */
        void putCodePoint(int c) {
            if (c < 0x80) {
                put(c);
            } else if (c < 0x800) {
                put(((c >> 6) & 0x1F) | 0xC0);
                put((c & 0x3F) | 0x80);
            } else if (c < 0x10000) {
                put(((c >> 12) & 0x0F) | 0xE0);
                put(((c >> 6) & 0x3F) | 0x80);
                put((c & 0x3F) | 0x80);
            } else {
                put(((c >> 18) & 0x07) | 0xF0);
                put(((c >> 12) & 0x3F) | 0x80);
                put(((c >> 6) & 0x3F) | 0x80);
                put((c & 0x3F) | 0x80);
            }
        }

        /** COPY_BUF: a one-byte character is copied as the raw byte, longer ones are re-encoded. */
        void copy(int len, int val) {
            if (len == 1) {
                put(val);
            } else {
                putCodePoint(val);
            }
        }

        int size() {
            return n;
        }

        String str() {
            return new String(a, 0, n, StandardCharsets.UTF_8);
        }

        /** The text up to the first NUL (a C string). */
        String cstr() {
            int k = 0;
            while (k < n && a[k] != 0) {
                k++;
            }
            return new String(a, 0, k, StandardCharsets.UTF_8);
        }
    }

    /** One parse: the parser context, the name stack and the SAX2 tree builder in one object. */
    private static final class Parser {
        private byte[] buf;
        private int pos;
        private int end;
        private int line = 1;
        private int col = 1;
        private final int options;
        private final boolean keepBlanks;
        private final boolean recovery;
        private final LibxmlState state;
        private final String file;

        /** ctxt->charset == XML_CHAR_ENCODING_UTF8 (false: not yet known, bytes &gt;= 0x80 trigger detection). */
        private boolean charsetUtf8;
        /** ctxt->input->encoding (what a meta / sniffing announced). */
        private String inputEncoding;
        /** ctxt->input->buf->encoder != NULL (a conversion to UTF-8 was installed). */
        private boolean encoderSet;
        private boolean eof;
        private boolean disableSax;
        /** ctxt->html: 1 at start, 3 once a head was pushed, 10 once a body was pushed. */
        private int htmlState = 1;
        private int depth;
        /** The out-parameter of {@link #curChar}: the byte length of the current character. */
        private int len;
        /** The out-parameter of {@link #parseEntityRef}: the name read, or null. */
        private String refName;

        private final List<String> names = new ArrayList<>();
        private final List<XmlNode> nodes = new ArrayList<>();
        private final Set<String> ids = new HashSet<>();
        private XmlDoc doc;

        Parser(byte[] source, int options, LibxmlState state, String uri) {
            this.buf = source;
            this.pos = 0;
            this.end = source.length;
            this.options = options;
            this.keepBlanks = (options & OPT_NOBLANKS) == 0;
            this.recovery = (options & OPT_RECOVER) != 0;
            this.state = state;
            this.file = uri == null ? "" : uri;
        }

        // ------------------------------------------------------------ cursor

        private int raw() {
            return pos < end ? buf[pos] & 0xFF : 0;
        }

        private int nxt(int n) {
            int i = pos + n;
            return i < end ? buf[i] & 0xFF : 0;
        }

        private int upp(int n) {
            int c = nxt(n);
            return c >= 'a' && c <= 'z' ? c - 0x20 : c;
        }

        private static boolean isBlank(int c) {
            return c == 0x20 || c == 0x9 || c == 0xA || c == 0xD;
        }

        private static boolean isAsciiLetter(int c) {
            return c >= 'A' && c <= 'Z' || c >= 'a' && c <= 'z';
        }

        private static boolean isAsciiDigit(int c) {
            return c >= '0' && c <= '9';
        }

        private static boolean isChar(int c) {
            return c == 0x9 || c == 0xA || c == 0xD || c >= 0x20 && c <= 0xD7FF || c >= 0xE000 && c <= 0xFFFD
                    || c >= 0x10000 && c <= 0x10FFFF;
        }

        /** xmlNextChar. */
        private void next() {
            if (eof || pos >= end) {
                return;
            }
            int c = buf[pos] & 0xFF;
            int step = 1;
            if (c == '\n') {
                line++;
                col = 1;
            } else {
                col++;
                if (c >= 0x80 && charsetUtf8) {
                    step = utf8Length(pos);
                }
            }
            pos += step;
        }

        /** The length of a valid UTF-8 sequence at {@code at}, else 1. */
        private int utf8Length(int at) {
            int c = buf[at] & 0xFF;
            int n = c >= 0xF0 ? 4 : c >= 0xE0 ? 3 : c >= 0xC2 ? 2 : 1;
            if (n == 1 || at + n > end) {
                return 1;
            }
            for (int k = 1; k < n; k++) {
                if ((buf[at + k] & 0xC0) != 0x80) {
                    return 1;
                }
            }
            return n;
        }

        /** NEXTL(l): consume one character of {@code l} bytes. */
        private void nextl(int l) {
            if (pos < end && buf[pos] == '\n') {
                line++;
                col = 1;
            } else {
                col++;
            }
            pos += l;
        }

        /** SKIP(n): consume {@code n} bytes of known ASCII (the column moves by n). */
        private void skip(int n) {
            pos += n;
            col += n;
        }

        /** htmlSkipBlankChars. */
        private void skipBlanks() {
            while (pos < end && isBlank(buf[pos] & 0xFF)) {
                if (buf[pos] == '\n') {
                    line++;
                    col = 1;
                } else {
                    col++;
                }
                pos++;
            }
        }

        // ------------------------------------------------------------ errors

        private void report(int level, int code, String message) {
            if (disableSax && eof) {
                return;
            }
            if (!state.usesInternalErrors()
                    && (level == XmlOptions.LIBXML_ERR_WARNING
                    ? XmlOptions.has(options, XmlOptions.LIBXML_NOWARNING)
                    : XmlOptions.has(options, XmlOptions.LIBXML_NOERROR))) {
                return;
            }
            state.report(new LibxmlError(level, code, col, message, file, line));
        }

        private void err(int code, String message) {
            report(XmlOptions.LIBXML_ERR_ERROR, code, message);
        }

        private void errHex(int code, String prefix, int value, String suffix) {
            err(code, prefix + Integer.toHexString(value).toUpperCase(Locale.ROOT) + suffix);
        }

        // ------------------------------------------------------------ input decoding

        /** htmlCurrentChar: the current character (a code point, or a raw byte after an encoding error). */
        private int curChar() {
            if (eof) {
                len = 0;
                return 0;
            }
            if (!charsetUtf8) {
                int b = raw();
                if (b < 0x80) {
                    len = 1;
                    if (b == 0 && pos < end) {
                        errHex(E_INVALID_CHAR, "Char 0x", 0, " out of allowed range\n");
                        return ' ';
                    }
                    return b;
                }
                String guess = findEncoding();
                if (guess == null) {
                    switchTo(StandardCharsets.ISO_8859_1);
                } else {
                    inputEncoding = guess;
                    Charset cs = charsetOf(guess);
                    if (cs != null) {
                        if (!cs.equals(StandardCharsets.UTF_8)) {
                            switchTo(cs);
                        }
                    } else {
                        err(E_INVALID_ENCODING, "Unsupported encoding " + guess);
                    }
                }
                charsetUtf8 = true;
            }
            int c = pos < end ? buf[pos] & 0xFF : 0;
            if ((c & 0x80) != 0) {
                int val;
                boolean bad = false;
                if ((c & 0x40) == 0 || (at(pos + 1) & 0xC0) != 0x80) {
                    bad = true;
                    val = 0;
                } else if ((c & 0xE0) == 0xE0) {
                    if ((at(pos + 2) & 0xC0) != 0x80) {
                        bad = true;
                        val = 0;
                    } else if ((c & 0xF0) == 0xF0) {
                        if ((c & 0xF8) != 0xF0 || (at(pos + 3) & 0xC0) != 0x80) {
                            bad = true;
                            val = 0;
                        } else {
                            len = 4;
                            val = (c & 0x7) << 18 | (at(pos + 1) & 0x3F) << 12 | (at(pos + 2) & 0x3F) << 6
                                    | at(pos + 3) & 0x3F;
                            bad = val < 0x10000;
                        }
                    } else {
                        len = 3;
                        val = (c & 0xF) << 12 | (at(pos + 1) & 0x3F) << 6 | at(pos + 2) & 0x3F;
                        bad = val < 0x800;
                    }
                } else {
                    len = 2;
                    val = (c & 0x1F) << 6 | at(pos + 1) & 0x3F;
                    bad = val < 0x80;
                }
                if (!bad) {
                    if (!isChar(val)) {
                        errHex(E_INVALID_CHAR, "Char 0x", val, " out of allowed range\n");
                    }
                    return val;
                }
                err(E_INVALID_ENCODING, "Input is not proper UTF-8, indicate encoding !\n");
                if (!encoderSet) {
                    switchTo(StandardCharsets.ISO_8859_1);
                }
                len = 1;
                return buf[pos] & 0xFF;
            }
            if (c == 0 && pos < end) {
                errHex(E_INVALID_CHAR, "Char 0x", 0, " out of allowed range\n");
                len = 1;
                return ' ';
            }
            len = 1;
            return c;
        }

        private int at(int i) {
            return i < end ? buf[i] & 0xFF : 0;
        }

        /** xmlSwitchEncoding / xmlSwitchToEncoding: the rest of the input (from the cursor) is re-read as {@code cs}. */
        private void switchTo(Charset cs) {
            byte[] tail = Arrays.copyOfRange(buf, pos, end);
            byte[] converted = new String(tail, cs).getBytes(StandardCharsets.UTF_8);
            byte[] merged = Arrays.copyOf(buf, pos + converted.length);
            System.arraycopy(converted, 0, merged, pos, converted.length);
            buf = merged;
            end = merged.length;
            encoderSet = true;
        }

        /** htmlFindEncoding: {@code charset=} of a later {@code http-equiv ... content} text, or null. */
        private String findEncoding() {
            if (inputEncoding != null || encoderSet) {
                return null;
            }
            String tail = new String(buf, pos, end - pos, StandardCharsets.ISO_8859_1).toLowerCase(Locale.ROOT);
            int i = tail.indexOf("http-equiv");
            if (i < 0) {
                return null;
            }
            i = tail.indexOf("content", i);
            if (i < 0) {
                return null;
            }
            i = tail.indexOf("charset=", i);
            if (i < 0) {
                return null;
            }
            i += 8;
            int start = i;
            String original = new String(buf, pos, end - pos, StandardCharsets.ISO_8859_1);
            while (i < tail.length()) {
                char c = tail.charAt(i);
                if (c >= 'a' && c <= 'z' || c >= '0' && c <= '9' || c == '-' || c == '_' || c == ':' || c == '/') {
                    i++;
                } else {
                    break;
                }
            }
            return i == start ? null : original.substring(start, i);
        }

        private static Charset charsetOf(String name) {
            try {
                return Charset.forName(name.trim());
            } catch (IllegalArgumentException e) {
                return null;
            }
        }

        // ------------------------------------------------------------ names

        /** htmlParseHTMLName: a lower-cased tag / attribute name, or null. */
        private String parseHtmlName() {
            int c = raw();
            if (!isAsciiLetter(c) && c != '_' && c != ':' && c != '.') {
                return null;
            }
            StringBuilder sb = new StringBuilder();
            int i = 0;
            while (i < NAME_LIMIT) {
                c = raw();
                if (isAsciiLetter(c) || isAsciiDigit(c) || c == ':' || c == '-' || c == '_' || c == '.') {
                    sb.append((char) (c >= 'A' && c <= 'Z' ? c + 0x20 : c));
                    i++;
                    next();
                } else {
                    break;
                }
            }
            return sb.toString();
        }

        /** htmlParseHTMLName_nonInvasive: the same look-ahead after the {@code <}, without consuming. */
        private String parseHtmlNameNonInvasive() {
            int c = nxt(1);
            if (!isAsciiLetter(c) && c != '_' && c != ':') {
                return null;
            }
            StringBuilder sb = new StringBuilder();
            int i = 0;
            while (i < NAME_LIMIT) {
                c = nxt(1 + i);
                if (isAsciiLetter(c) || isAsciiDigit(c) || c == ':' || c == '-' || c == '_') {
                    sb.append((char) (c >= 'A' && c <= 'Z' ? c + 0x20 : c));
                    i++;
                } else {
                    break;
                }
            }
            return sb.toString();
        }

        /** htmlParseName: a case-sensitive XML-ish name (entities, PI targets, DOCTYPE), or null. */
        private String parseName() {
            int c = raw();
            if (isAsciiLetter(c) || c == '_' || c == ':') {
                int in = pos + 1;
                while (in < end) {
                    int d = buf[in] & 0xFF;
                    if (isAsciiLetter(d) || isAsciiDigit(d) || d == '_' || d == '-' || d == ':' || d == '.') {
                        in++;
                    } else {
                        break;
                    }
                }
                if (in == end) {
                    return null;
                }
                int stop = buf[in] & 0xFF;
                if (stop > 0 && stop < 0x80) {
                    String name = new String(buf, pos, in - pos, StandardCharsets.UTF_8);
                    col += in - pos;
                    pos = in;
                    return name;
                }
            }
            return parseNameComplex();
        }

        private String parseNameComplex() {
            int c = curChar();
            int l = len;
            if (c == ' ' || c == '>' || c == '/' || !isLetter(c) && c != '_' && c != ':') {
                return null;
            }
            int start = pos;
            int total = 0;
            while (c != ' ' && c != '>' && c != '/'
                    && (isLetter(c) || isDigitChar(c) || c == '.' || c == '-' || c == '_' || c == ':'
                    || isCombining(c) || isExtender(c))) {
                total += l;
                nextl(l);
                c = curChar();
                l = len;
            }
            return new String(buf, start, total, StandardCharsets.UTF_8);
        }

        private static boolean isLetter(int c) {
            if (c < 0x80) {
                return isAsciiLetter(c);
            }
            return Character.isLetter(c) || Character.isIdeographic(c) || c == 0x2118 || c == 0x212E;
        }

        private static boolean isDigitChar(int c) {
            return c < 0x80 ? isAsciiDigit(c) : Character.isDigit(c);
        }

        private static boolean isCombining(int c) {
            if (c < 0x80) {
                return false;
            }
            int t = Character.getType(c);
            return t == Character.NON_SPACING_MARK || t == Character.COMBINING_SPACING_MARK
                    || t == Character.ENCLOSING_MARK;
        }

        private static boolean isExtender(int c) {
            return c == 0xB7 || c == 0x2D0 || c == 0x2D1 || c == 0x387 || c == 0x640 || c == 0xE46 || c == 0xEC6
                    || c == 0x3005 || c >= 0x3031 && c <= 0x3035 || c == 0x309D || c == 0x309E
                    || c >= 0x30FC && c <= 0x30FE;
        }

        // ------------------------------------------------------------ name stack (htmlnamePush / Pop)

        private String name() {
            return names.isEmpty() ? null : names.get(names.size() - 1);
        }

        private void namePush(String value) {
            if (htmlState < 3 && value.equals("head")) {
                htmlState = 3;
            }
            if (htmlState < 10 && value.equals("body")) {
                htmlState = 10;
            }
            names.add(value);
        }

        private void namePop() {
            if (!names.isEmpty()) {
                names.remove(names.size() - 1);
            }
        }

        // ------------------------------------------------------------ auto close / implied elements

        private void autoClose(String newTag) {
            while (newTag != null && name() != null && HtmlElements.closes(newTag, name())) {
                endElement();
                namePop();
            }
        }

        private void autoCloseOnEnd() {
            for (int i = names.size() - 1; i >= 0; i--) {
                endElement();
                namePop();
            }
        }

        private static int endPriority(String name) {
            return switch (name) {
                case "div" -> 150;
                case "td", "th" -> 160;
                case "tr" -> 170;
                case "thead", "tbody", "tfoot" -> 180;
                case "table" -> 190;
                case "head", "body" -> 200;
                case "html" -> 220;
                default -> 100;
            };
        }

        private void autoCloseOnClose(String newTag) {
            int priority = endPriority(newTag);
            int i;
            for (i = names.size() - 1; i >= 0; i--) {
                if (newTag.equals(names.get(i))) {
                    break;
                }
                if (endPriority(names.get(i)) > priority) {
                    return;
                }
            }
            if (i < 0) {
                return;
            }
            while (!newTag.equals(name())) {
                HtmlElements.Info info = HtmlElements.tag(name());
                if (info != null && info.endTag() == 3) {
                    err(E_TAG_NAME_MISMATCH, "Opening and ending tag mismatch: " + newTag + " and " + name() + "\n");
                }
                endElement();
                namePop();
            }
        }

        private void checkImplied(String newTag) {
            if ((options & OPT_NOIMPLIED) != 0) {
                return;
            }
            if (newTag.equals("html")) {
                return;
            }
            if (names.isEmpty()) {
                namePush("html");
                startElement("html", List.of());
            }
            if (newTag.equals("body") || newTag.equals("head")) {
                return;
            }
            if (names.size() <= 1 && (newTag.equals("script") || newTag.equals("style") || newTag.equals("meta")
                    || newTag.equals("link") || newTag.equals("title") || newTag.equals("base"))) {
                if (htmlState >= 3) {
                    return;
                }
                namePush("head");
                startElement("head", List.of());
            } else if (!newTag.equals("noframes") && !newTag.equals("frame") && !newTag.equals("frameset")) {
                if (htmlState >= 10) {
                    return;
                }
                for (String n : names) {
                    if (n.equals("body") || n.equals("head")) {
                        return;
                    }
                }
                namePush("body");
                startElement("body", List.of());
            }
        }

        /** htmlCheckParagraph: imply a {@code p} before character data directly in the document, html or head. */
        private void checkParagraph() {
            String tag = name();
            if (tag == null || tag.equals("html") || tag.equals("head")) {
                autoClose("p");
                checkImplied("p");
                namePush("p");
                startElement("p", List.of());
            }
        }

        // ------------------------------------------------------------ SAX2 tree builder

        private XmlNode top() {
            return nodes.isEmpty() ? null : nodes.get(nodes.size() - 1);
        }

        private void startDocument() {
            doc = new XmlDoc(true);
            doc.standalone = 1;
            doc.parseOptions = options;
            doc.uri = file.isEmpty() ? null : file;
        }

        /** xmlSplitQName for an HTML element: the local part (the prefix is dropped, libxml2 binds no namespace). */
        private String splitQName(String fullname) {
            int colon = fullname.indexOf(':');
            if (colon <= 0) {
                return fullname;
            }
            if (colon == fullname.length() - 1) {
                return fullname;
            }
            int first = fullname.charAt(colon + 1);
            boolean ok = first >= 'a' && first <= 'z' || first >= 'A' && first <= 'Z' || first == '_' || first == ':'
                    || first >= 0x80 && isLetter(first);
            if (!ok) {
                report(XmlOptions.LIBXML_ERR_FATAL, E_NS_QNAME,
                        "Name " + fullname + " is not XML Namespace compliant\n");
                if (!recovery) {
                    disableSax = true;
                }
            }
            return fullname.substring(colon + 1);
        }

        private void startElement(String fullname, List<String[]> atts) {
            if (doc == null) {
                return;
            }
            XmlNode parent = top();
            String local = splitQName(fullname);
            XmlNode ret = doc.createElement(local);
            ret.localName = local;
            if (doc.firstChild == null) {
                doc.appendChild(ret);
            } else if (parent == null) {
                parent = doc.firstChild;
            }
            ret.line = Math.min(line, 65535);
            nodes.add(ret);
            if (parent != null) {
                if (parent.type == XmlNode.ELEMENT) {
                    parent.appendChild(ret);
                } else {
                    parent.parent.appendChild(ret);
                }
            }
            for (String[] a : atts) {
                String value = a[1];
                if (value == null && HtmlElements.isBooleanAttr(a[0])) {
                    value = a[0];
                }
                XmlNode attr = doc.createAttribute(a[0], value);
                attr.localName = a[0];
                ret.addAttribute(attr);
                if ("xml:id".equals(a[0])) {
                    if (!isValidNcName(value)) {
                        err(E_DTD_XMLID_VALUE, "xml:id : attribute value " + (value == null ? "(null)" : value)
                                + " is not an NCName\n");
                    }
                    addId(value);
                } else if ("id".equals(a[0]) || "name".equals(a[0]) && "a".equals(local)) {
                    addId(value);
                }
            }
        }

        private void addId(String value) {
            if (value != null && !value.isEmpty() && !ids.add(value)) {
                err(E_DTD_ID_REDEFINED, "ID " + value + " already defined\n");
            }
        }

        /** xmlValidateNCName(value, 1): lexical NCName allowing leading and trailing XML blanks. */
        private static boolean isValidNcName(String value) {
            if (value == null) {
                return false;
            }
            int i = 0;
            int n = value.length();
            while (i < n && isBlank(value.charAt(i))) {
                i++;
            }
            if (i >= n) {
                return false;
            }
            int c = value.codePointAt(i);
            if (!isLetter(c) && c != '_') {
                return false;
            }
            i += Character.charCount(c);
            while (i < n) {
                c = value.codePointAt(i);
                if (isLetter(c) || isDigitChar(c) || c == '.' || c == '-' || c == '_'
                        || isCombining(c) || isExtender(c)) {
                    i += Character.charCount(c);
                } else {
                    break;
                }
            }
            while (i < n && isBlank(value.charAt(i))) {
                i++;
            }
            return i == n;
        }

        private void endElement() {
            if (!nodes.isEmpty()) {
                nodes.remove(nodes.size() - 1);
            }
        }

        /** xmlSAX2Characters. */
        private void characters(String s) {
            XmlNode node = top();
            if (node == null || doc == null) {
                return;
            }
            XmlNode last = node.lastChild;
            if (last != null && last.type == XmlNode.TEXT) {
                last.value = last.value + s;
            } else {
                XmlNode t = doc.createText(s);
                t.line = Math.min(line, 65535);
                node.appendChild(t);
            }
        }

        /** xmlSAX2CDataBlock (script / style content). */
        private void cdataBlock(String s) {
            XmlNode node = top();
            if (node == null || doc == null) {
                return;
            }
            XmlNode last = node.lastChild;
            if (last != null && last.type == XmlNode.CDATA) {
                last.value = last.value + s;
            } else {
                XmlNode t = doc.createCdata(s);
                t.line = Math.min(line, 65535);
                node.appendChild(t);
            }
        }

        private void addMisc(XmlNode ret) {
            ret.line = Math.min(line, 65535);
            XmlNode parent = top();
            if (parent == null) {
                doc.appendChild(ret);
            } else {
                parent.appendChild(ret);
            }
        }

        private void comment(String value) {
            if (doc != null) {
                addMisc(doc.createComment(value));
            }
        }

        private void processingInstruction(String target, String data) {
            if (doc != null) {
                addMisc(doc.createProcessingInstruction(target, data));
            }
        }

        /** xmlSAX2InternalSubset: the first DOCTYPE wins; in an HTML document it is linked before everything else. */
        private void internalSubset(String name, String publicId, String systemId) {
            if (doc == null || doc.doctype() != null) {
                return;
            }
            XmlDoctype dtd = doc.createDoctype(name, publicId, systemId);
            doc.insertBefore(dtd, doc.firstChild);
        }

        // ------------------------------------------------------------ entities and char refs

        /** htmlParseCharRef: the character value, or 0 on error. */
        private int parseCharRef() {
            int val = 0;
            if (raw() == '&' && nxt(1) == '#' && (nxt(2) == 'x' || nxt(2) == 'X')) {
                skip(3);
                while (raw() != ';') {
                    int c = raw();
                    if (c >= '0' && c <= '9') {
                        if (val < 0x110000) {
                            val = val * 16 + (c - '0');
                        }
                    } else if (c >= 'a' && c <= 'f') {
                        if (val < 0x110000) {
                            val = val * 16 + (c - 'a') + 10;
                        }
                    } else if (c >= 'A' && c <= 'F') {
                        if (val < 0x110000) {
                            val = val * 16 + (c - 'A') + 10;
                        }
                    } else {
                        err(E_INVALID_HEX_CHARREF, "htmlParseCharRef: missing semicolon\n");
                        break;
                    }
                    next();
                }
                if (raw() == ';') {
                    next();
                }
            } else if (raw() == '&' && nxt(1) == '#') {
                skip(2);
                while (raw() != ';') {
                    int c = raw();
                    if (c >= '0' && c <= '9') {
                        if (val < 0x110000) {
                            val = val * 10 + (c - '0');
                        }
                    } else {
                        err(E_INVALID_DEC_CHARREF, "htmlParseCharRef: missing semicolon\n");
                        break;
                    }
                    next();
                }
                if (raw() == ';') {
                    next();
                }
            } else {
                err(E_INVALID_CHARREF, "htmlParseCharRef: invalid value\n");
            }
            if (isChar(val)) {
                return val;
            } else if (val >= 0x110000) {
                err(E_INVALID_CHAR, "htmlParseCharRef: value too large\n");
            } else {
                err(E_INVALID_CHAR, "htmlParseCharRef: invalid xmlChar value " + val + "\n");
            }
            return 0;
        }

        /** htmlParseEntityRef: the entity's value (-1 when unknown); {@link #refName} receives the name read. */
        private int parseEntityRef() {
            refName = null;
            int ent = -1;
            if (raw() == '&') {
                next();
                String name = parseName();
                if (name == null) {
                    err(E_NAME_REQUIRED, "htmlParseEntityRef: no name\n");
                } else if (raw() == ';') {
                    refName = name;
                    ent = HtmlElements.entity(name);
                    if (ent >= 0) {
                        next();
                    }
                } else {
                    err(E_ENTITYREF_SEMICOL_MISSING, "htmlParseEntityRef: expecting ';'\n");
                    refName = name;
                }
            }
            return ent;
        }

        /** htmlParseReference: an entity or character reference in content. */
        private void parseReference() {
            if (raw() != '&') {
                return;
            }
            if (nxt(1) == '#') {
                int c = parseCharRef();
                if (c == 0) {
                    return;
                }
                Bytes out = new Bytes();
                out.putCodePoint(c);
                checkParagraph();
                characters(out.str());
            } else {
                int ent = parseEntityRef();
                if (refName == null) {
                    checkParagraph();
                    characters("&");
                    return;
                }
                if (ent <= 0) {
                    checkParagraph();
                    characters("&");
                    characters(refName);
                } else {
                    Bytes out = new Bytes();
                    out.putCodePoint(ent);
                    checkParagraph();
                    characters(out.str());
                }
            }
        }

        // ------------------------------------------------------------ attribute values

        /** htmlParseHTMLAttribute: the value up to {@code stop} (0: up to a blank or {@code >}), entities decoded. */
        private String parseHtmlAttribute(int stop) {
            Bytes out = new Bytes();
            while (raw() != 0 && raw() != stop) {
                if (stop == 0 && raw() == '>') {
                    break;
                }
                if (stop == 0 && isBlank(raw())) {
                    break;
                }
                if (raw() == '&') {
                    if (nxt(1) == '#') {
                        out.putCodePoint(parseCharRef());
                    } else {
                        int ent = parseEntityRef();
                        if (refName == null) {
                            out.put('&');
                        } else if (ent < 0) {
                            out.put('&');
                            for (byte b : refName.getBytes(StandardCharsets.UTF_8)) {
                                out.put(b);
                            }
                        } else {
                            out.putCodePoint(ent);
                        }
                    }
                } else {
                    int c = curChar();
                    out.putCodePoint(c);
                    next();
                }
            }
            return out.cstr();
        }

        /** htmlParseAttValue. */
        private String parseAttValue() {
            String ret;
            if (raw() == '"') {
                next();
                ret = parseHtmlAttribute('"');
                if (raw() != '"') {
                    err(E_ATTRIBUTE_NOT_FINISHED, "AttValue: \" expected\n");
                } else {
                    next();
                }
            } else if (raw() == '\'') {
                next();
                ret = parseHtmlAttribute('\'');
                if (raw() != '\'') {
                    err(E_ATTRIBUTE_NOT_FINISHED, "AttValue: ' expected\n");
                } else {
                    next();
                }
            } else {
                ret = parseHtmlAttribute(0);
            }
            return ret;
        }

        /** htmlParseAttribute: the lower-cased name (value in {@code out[1]}, null when absent), or null. */
        private String[] parseAttribute() {
            String name = parseHtmlName();
            if (name == null) {
                err(E_NAME_REQUIRED, "error parsing attribute name\n");
                return null;
            }
            String val = null;
            skipBlanks();
            if (raw() == '=') {
                next();
                skipBlanks();
                val = parseAttValue();
            }
            return new String[] {name, val};
        }

        // ------------------------------------------------------------ character data

        private boolean areBlanks(Bytes b) {
            for (int j = 0; j < b.n; j++) {
                if (!isBlank(b.a[j] & 0xFF)) {
                    return false;
                }
            }
            if (raw() == 0) {
                return true;
            }
            if (raw() != '<') {
                return false;
            }
            String cur = name();
            if (cur == null || cur.equals("html") || cur.equals("head")) {
                return true;
            }
            if (cur.equals("body") && doc != null) {
                XmlDoctype dtd = doc.doctype();
                if (dtd != null && dtd.publicId != null) {
                    if (dtd.publicId.equalsIgnoreCase("-//W3C//DTD HTML 4.01//EN")
                            || dtd.publicId.equalsIgnoreCase("-//W3C//DTD HTML 4//EN")) {
                        return true;
                    }
                }
            }
            XmlNode node = top();
            if (node == null) {
                return false;
            }
            XmlNode last = node.lastChild;
            while (last != null && last.type == XmlNode.COMMENT) {
                last = last.prev;
            }
            if (last == null) {
                if (HtmlElements.allowsPcData(cur)) {
                    return false;
                }
            } else if (last.type == XmlNode.TEXT) {
                return false;
            } else if (last.type == XmlNode.ELEMENT && HtmlElements.allowsPcData(last.name)) {
                return false;
            }
            return true;
        }

        /** Delivers collected text as htmlParseCharDataInternal does (blank runs never imply a paragraph). */
        private void flushText(Bytes b) {
            if (b.size() == 0 || disableSax) {
                return;
            }
            if (areBlanks(b)) {
                if (keepBlanks) {
                    characters(b.str());
                }
            } else {
                checkParagraph();
                characters(b.str());
            }
        }

        /** htmlParseCharData. */
        private void parseCharData() {
            Bytes b = new Bytes();
            int cur = curChar();
            int l = len;
            while (cur != '<' && cur != '&' && cur != 0) {
                if (!isChar(cur)) {
                    errHex(E_INVALID_CHAR, "Invalid char in CDATA 0x", cur, "\n");
                } else {
                    b.copy(l, cur);
                }
                nextl(l);
                cur = curChar();
                l = len;
            }
            if (b.size() != 0) {
                flushText(b);
            } else if (cur == 0) {
                eof = true;
            }
        }

        /** htmlParseScript: the raw content of a script / style element. */
        private void parseScript() {
            Bytes b = new Bytes();
            int cur = curChar();
            int l = len;
            while (cur != 0) {
                if (cur == '<' && nxt(1) == '/') {
                    if (recovery) {
                        String n = name();
                        if (matchesAt(pos + 2, n)) {
                            break;
                        }
                        err(E_TAG_NAME_MISMATCH, "Element " + n + " embeds close tag\n");
                    } else if (isAsciiLetter(nxt(2))) {
                        break;
                    }
                }
                if (isChar(cur)) {
                    b.copy(l, cur);
                } else {
                    errHex(E_INVALID_CHAR, "Invalid char in CDATA 0x", cur, "\n");
                }
                nextl(l);
                cur = curChar();
                l = len;
            }
            if (b.size() != 0 && !disableSax) {
                cdataBlock(b.str());
            }
        }

        private boolean matchesAt(int at, String n) {
            if (n == null) {
                return true;
            }
            for (int i = 0; i < n.length(); i++) {
                int c = at + i < end ? buf[at + i] & 0xFF : 0;
                if (c >= 'A' && c <= 'Z') {
                    c += 0x20;
                }
                if (c != n.charAt(i)) {
                    return false;
                }
            }
            return true;
        }

        // ------------------------------------------------------------ comments, PIs, DOCTYPE

        /** htmlParseComment. */
        private void parseComment() {
            if (raw() != '<' || nxt(1) != '!' || nxt(2) != '-' || nxt(3) != '-') {
                return;
            }
            skip(4);
            Bytes b = new Bytes();
            int q = curChar();
            int ql = len;
            boolean unfinished = false;
            int r = 0;
            int rl = 0;
            int cur = 0;
            int l = 0;
            if (q == 0) {
                unfinished = true;
            } else {
                nextl(ql);
                r = curChar();
                rl = len;
                if (r == 0) {
                    unfinished = true;
                } else {
                    nextl(rl);
                    cur = curChar();
                    l = len;
                }
            }
            if (!unfinished) {
                while (cur != 0 && (cur != '>' || r != '-' || q != '-')) {
                    nextl(l);
                    int next = curChar();
                    int nl = len;
                    if (next == 0) {
                        next = curChar();
                        nl = len;
                    }
                    if (q == '-' && r == '-' && cur == '!' && next == '>') {
                        err(E_COMMENT_NOT_FINISHED, "Comment incorrectly closed by '--!>'");
                        cur = '>';
                        break;
                    }
                    if (isChar(q)) {
                        b.copy(ql, q);
                    } else {
                        errHex(E_INVALID_CHAR, "Invalid char in comment 0x", q, "\n");
                    }
                    q = r;
                    ql = rl;
                    r = cur;
                    rl = l;
                    cur = next;
                    l = nl;
                }
                if (cur == '>') {
                    next();
                    if (!disableSax) {
                        comment(b.str());
                    }
                    return;
                }
            }
            String shown = b.str();
            byte[] raw50 = shown.getBytes(StandardCharsets.UTF_8);
            if (raw50.length > 50) {
                shown = new String(raw50, 0, 50, StandardCharsets.UTF_8);
            }
            err(E_COMMENT_NOT_FINISHED, "Comment not terminated \n<!--" + shown + "\n");
        }

        /** htmlParsePI. */
        private void parsePi() {
            if (raw() != '<' || nxt(1) != '?') {
                return;
            }
            skip(2);
            String target = parseName();
            if (target == null) {
                err(E_PI_NOT_STARTED, "PI is not started correctly");
                return;
            }
            if (raw() == '>') {
                skip(1);
                if (!disableSax) {
                    processingInstruction(target, null);
                }
                return;
            }
            Bytes b = new Bytes();
            if (!isBlank(raw())) {
                err(E_SPACE_REQUIRED, "ParsePI: PI " + target + " space expected\n");
            }
            skipBlanks();
            int cur = curChar();
            int l = len;
            while (cur != 0 && cur != '>') {
                if (isChar(cur)) {
                    b.copy(l, cur);
                } else {
                    errHex(E_INVALID_CHAR, "Invalid char in processing instruction 0x", cur, "\n");
                }
                nextl(l);
                cur = curChar();
                l = len;
            }
            if (cur != '>') {
                err(E_PI_NOT_FINISHED, "ParsePI: PI " + target + " never end ...\n");
            } else {
                skip(1);
                if (!disableSax) {
                    processingInstruction(target, b.str());
                }
            }
        }

        private static boolean isPubidChar(int c) {
            return c == 0x20 || c == 0x0D || c == 0x0A || isAsciiLetter(c) || isAsciiDigit(c)
                    || "-'()+,./:=?;!*#@$_%".indexOf(c) >= 0 && c != 0;
        }

        private String parseSystemLiteral() {
            if (raw() != '"' && raw() != '\'') {
                err(E_LITERAL_NOT_STARTED, "SystemLiteral \" or ' expected\n");
                return null;
            }
            int quote = raw();
            next();
            int start = pos;
            int n = 0;
            boolean bad = false;
            while (raw() != 0 && raw() != quote) {
                int c = raw();
                if (!(c == 0x9 || c == 0xA || c == 0xD || c >= 0x20)) {
                    errHex(E_INVALID_CHAR, "Invalid char in SystemLiteral 0x", c, "\n");
                    bad = true;
                }
                next();
                n++;
            }
            if (raw() != quote) {
                err(E_LITERAL_NOT_FINISHED, "Unfinished SystemLiteral\n");
                return null;
            }
            int stop = pos;
            next();
            return bad ? null : new String(buf, start, stop - start, StandardCharsets.UTF_8);
        }

        private String parsePubidLiteral() {
            if (raw() != '"' && raw() != '\'') {
                err(E_LITERAL_NOT_STARTED, "PubidLiteral \" or ' expected\n");
                return null;
            }
            int quote = raw();
            next();
            int start = pos;
            boolean bad = false;
            while (raw() != 0 && raw() != quote) {
                int c = raw();
                if (!isPubidChar(c)) {
                    errHex(E_INVALID_CHAR, "Invalid char in PubidLiteral 0x", c, "\n");
                    bad = true;
                }
                next();
            }
            if (raw() != quote) {
                err(E_LITERAL_NOT_FINISHED, "Unfinished PubidLiteral\n");
                return null;
            }
            int stop = pos;
            next();
            return bad ? null : new String(buf, start, stop - start, StandardCharsets.UTF_8);
        }

        /** htmlParseExternalID: returns {systemId, publicId}. */
        private String[] parseExternalId() {
            String uri = null;
            String publicId = null;
            if (upp(0) == 'S' && upp(1) == 'Y' && upp(2) == 'S' && upp(3) == 'T' && upp(4) == 'E' && upp(5) == 'M') {
                skip(6);
                if (!isBlank(raw())) {
                    err(E_SPACE_REQUIRED, "Space required after 'SYSTEM'\n");
                }
                skipBlanks();
                uri = parseSystemLiteral();
                if (uri == null) {
                    err(E_URI_REQUIRED, "htmlParseExternalID: SYSTEM, no URI\n");
                }
            } else if (upp(0) == 'P' && upp(1) == 'U' && upp(2) == 'B' && upp(3) == 'L' && upp(4) == 'I'
                    && upp(5) == 'C') {
                skip(6);
                if (!isBlank(raw())) {
                    err(E_SPACE_REQUIRED, "Space required after 'PUBLIC'\n");
                }
                skipBlanks();
                publicId = parsePubidLiteral();
                if (publicId == null) {
                    err(E_PUBID_REQUIRED, "htmlParseExternalID: PUBLIC, no Public Identifier\n");
                }
                skipBlanks();
                if (raw() == '"' || raw() == '\'') {
                    uri = parseSystemLiteral();
                }
            }
            return new String[] {uri, publicId};
        }

        private boolean atDoctype() {
            return raw() == '<' && nxt(1) == '!' && upp(2) == 'D' && upp(3) == 'O' && upp(4) == 'C' && upp(5) == 'T'
                    && upp(6) == 'Y' && upp(7) == 'P' && upp(8) == 'E';
        }

        /** htmlParseDocTypeDecl. */
        private void parseDocTypeDecl() {
            skip(9);
            skipBlanks();
            String name = parseName();
            if (name == null) {
                err(E_NAME_REQUIRED, "htmlParseDocTypeDecl : no DOCTYPE name !\n");
            }
            skipBlanks();
            String[] ids = parseExternalId();
            skipBlanks();
            if (raw() != '>') {
                err(E_DOCTYPE_NOT_FINISHED, "DOCTYPE improperly terminated\n");
                while (raw() != 0 && raw() != '>') {
                    next();
                }
            }
            if (raw() == '>') {
                next();
            }
            if (!disableSax) {
                internalSubset(name, ids[1], ids[0]);
            }
        }

        // ------------------------------------------------------------ encoding declarations

        private void checkEncodingDirect(String encoding) {
            if ((options & OPT_IGNORE_ENC) != 0 || inputEncoding != null) {
                return;
            }
            int s = 0;
            while (s < encoding.length() && (encoding.charAt(s) == ' ' || encoding.charAt(s) == '\t')) {
                s++;
            }
            String enc = encoding.substring(s);
            inputEncoding = enc;
            String upper = enc.toUpperCase(Locale.ROOT);
            switch (upper) {
                case "UTF-8", "UTF8" -> {
                    // known and needs no conversion
                }
                case "UTF-16", "UTF16", "ISO-10646-UCS-4", "UCS-4", "UCS4" ->
                    err(E_INVALID_ENCODING, "htmlCheckEncoding: wrong encoding meta\n");
                default -> {
                    Charset cs = charsetOf(enc);
                    if (cs == null) {
                        err(E_UNSUPPORTED_ENCODING, "htmlCheckEncoding: unknown encoding " + enc + "\n");
                        return;
                    }
                    if (!cs.equals(StandardCharsets.UTF_8)) {
                        switchTo(cs);
                    }
                }
            }
            charsetUtf8 = true;
        }

        /** htmlCheckEncoding: the {@code charset=} inside an http-equiv Content-Type value. */
        private void checkEncoding(String attvalue) {
            String lower = attvalue.toLowerCase(Locale.ROOT);
            int at = lower.indexOf("charset");
            int p = -1;
            if (at >= 0) {
                p = at + 7;
            }
            if (p >= 0 && p < attvalue.length() && isBlank(attvalue.charAt(p))) {
                p = attvalue.indexOf('=');
            }
            if (p >= 0 && p < attvalue.length() && attvalue.charAt(p) == '=') {
                checkEncodingDirect(attvalue.substring(p + 1));
            }
        }

        private void checkMeta(List<String[]> atts) {
            boolean http = false;
            String content = null;
            for (String[] a : atts) {
                String att = a[0];
                String value = a[1];
                if (value != null && att.equalsIgnoreCase("http-equiv") && value.equalsIgnoreCase("Content-Type")) {
                    http = true;
                } else if (value != null && att.equalsIgnoreCase("charset")) {
                    checkEncodingDirect(value);
                } else if (value != null && att.equalsIgnoreCase("content")) {
                    content = value;
                }
            }
            if (http && content != null) {
                checkEncoding(content);
            }
        }

        // ------------------------------------------------------------ tags

        /** htmlParseStartTag: 0 ok, -1 failed, 1 discarded. */
        private int parseStartTag() {
            if (eof) {
                return -1;
            }
            if (raw() != '<') {
                return -1;
            }
            next();
            String name = parseHtmlName();
            if (name == null) {
                err(E_NAME_REQUIRED, "htmlParseStartTag: invalid element name\n");
                while (raw() != 0 && raw() != '>' && !eof) {
                    next();
                }
                return -1;
            }
            boolean meta = name.equals("meta");
            autoClose(name);
            checkImplied(name);
            boolean discard = false;
            if (!names.isEmpty() && name.equals("html")) {
                err(E_HTML_STRUCTURE, "htmlParseStartTag: misplaced <html> tag\n");
                discard = true;
                depth++;
            }
            if (names.size() != 1 && name.equals("head")) {
                err(E_HTML_STRUCTURE, "htmlParseStartTag: misplaced <head> tag\n");
                discard = true;
                depth++;
            }
            if (name.equals("body")) {
                for (String n : names) {
                    if (n.equals("body")) {
                        err(E_HTML_STRUCTURE, "htmlParseStartTag: misplaced <body> tag\n");
                        discard = true;
                        depth++;
                    }
                }
            }
            skipBlanks();
            List<String[]> atts = new ArrayList<>();
            while (raw() != 0 && raw() != '>' && (raw() != '/' || nxt(1) != '>')) {
                String[] att = parseAttribute();
                if (att != null) {
                    boolean dup = false;
                    for (String[] a : atts) {
                        if (a[0].equals(att[0])) {
                            err(E_ATTRIBUTE_REDEFINED, "Attribute " + att[0] + " redefined\n");
                            dup = true;
                            break;
                        }
                    }
                    if (!dup) {
                        atts.add(att);
                    }
                } else {
                    while (raw() != 0 && !isBlank(raw()) && raw() != '>' && (raw() != '/' || nxt(1) != '>')) {
                        next();
                    }
                }
                skipBlanks();
            }
            if (meta && !atts.isEmpty()) {
                checkMeta(atts);
            }
            if (!discard) {
                namePush(name);
                startElement(name, atts);
            }
            return discard ? 1 : 0;
        }

        /** htmlParseEndTag: whether the current level was closed. */
        private boolean parseEndTag() {
            if (raw() != '<' || nxt(1) != '/') {
                err(E_LTSLASH_REQUIRED, "htmlParseEndTag: '</' not found\n");
                return false;
            }
            skip(2);
            String name = parseHtmlName();
            if (name == null) {
                return false;
            }
            skipBlanks();
            if (raw() != '>') {
                err(E_GT_REQUIRED, "End tag : expected '>'\n");
                while (raw() != 0 && raw() != '>') {
                    next();
                }
            }
            if (raw() == '>') {
                next();
            }
            if (depth > 0 && (name.equals("html") || name.equals("body") || name.equals("head"))) {
                depth--;
                return false;
            }
            int i;
            for (i = names.size() - 1; i >= 0; i--) {
                if (name.equals(names.get(i))) {
                    break;
                }
            }
            if (i < 0) {
                err(E_TAG_NAME_MISMATCH, "Unexpected end tag : " + name + "\n");
                return false;
            }
            autoCloseOnClose(name);
            if (name() != null && !name.equals(name())) {
                err(E_TAG_NAME_MISMATCH, "Opening and ending tag mismatch: " + name + " and " + name() + "\n");
            }
            String old = name();
            if (old != null && old.equals(name)) {
                endElement();
                namePop();
                return true;
            }
            return false;
        }

        /** htmlParseElementInternal: the start tag and what closes it, no content. */
        private void parseElementInternal() {
            if (eof) {
                return;
            }
            int failed = parseStartTag();
            String name = name();
            if (failed == -1 || name == null) {
                if (raw() == '>') {
                    next();
                }
                return;
            }
            HtmlElements.Info info = HtmlElements.tag(name);
            if (info == null) {
                err(E_HTML_UNKNOWN_TAG, "Tag " + name + " invalid\n");
            }
            if (raw() == '/' && nxt(1) == '>') {
                skip(2);
                endElement();
                namePop();
                return;
            }
            if (raw() == '>') {
                next();
            } else {
                err(E_GT_REQUIRED, "Couldn't find end of Start Tag " + name + "\n");
                if (name.equals(name())) {
                    endElement();
                    namePop();
                }
                finishElementParsing();
                return;
            }
            if (info != null && info.empty()) {
                endElement();
                namePop();
            }
        }

        private void finishElementParsing() {
            if (raw() == 0) {
                autoCloseOnEnd();
            }
        }

        // ------------------------------------------------------------ content

        private boolean atCommentStart() {
            return raw() == '<' && nxt(1) == '!' && nxt(2) == '-' && nxt(3) == '-';
        }

        /** htmlParseContentInternal. */
        private void parseContentInternal() {
            String currentNode = name();
            int depthMark = names.size();
            int idle = 0;
            int lastPos = -1;
            int lastNames = -1;
            while (true) {
                if (pos == lastPos && names.size() == lastNames) {
                    if (++idle > 10000) {
                        break;
                    }
                } else {
                    idle = 0;
                    lastPos = pos;
                    lastNames = names.size();
                }
                if (eof) {
                    break;
                }
                if (raw() == '<' && nxt(1) == '/') {
                    if (parseEndTag() && (currentNode != null || names.isEmpty())) {
                        currentNode = name();
                        depthMark = names.size();
                    }
                    continue;
                } else if (raw() == '<' && (isAsciiLetter(nxt(1)) || nxt(1) == '_' || nxt(1) == ':')) {
                    String nm = parseHtmlNameNonInvasive();
                    if (nm == null) {
                        err(E_NAME_REQUIRED, "htmlParseStartTag: invalid element name\n");
                        while (raw() == 0 && raw() != '>') {
                            next();
                        }
                        finishElementParsing();
                        currentNode = name();
                        depthMark = names.size();
                        continue;
                    }
                    if (name() != null && HtmlElements.closes(nm, name())) {
                        autoClose(nm);
                        continue;
                    }
                }
                if (!names.isEmpty() && depthMark >= names.size() && !Objects.equals(currentNode, name())) {
                    finishElementParsing();
                    currentNode = name();
                    depthMark = names.size();
                    continue;
                }
                if (raw() != 0 && ("script".equals(currentNode) || "style".equals(currentNode))) {
                    parseScript();
                } else {
                    if (atDoctype()) {
                        err(E_HTML_STRUCTURE, "Misplaced DOCTYPE declaration\n");
                        parseDocTypeDecl();
                    }
                    if (atCommentStart()) {
                        parseComment();
                    } else if (raw() == '<' && nxt(1) == '?') {
                        parsePi();
                    } else if (raw() == '<' && isAsciiLetter(nxt(1))) {
                        parseElementInternal();
                        currentNode = name();
                        depthMark = names.size();
                    } else if (raw() == '<') {
                        if (!disableSax) {
                            characters("<");
                        }
                        next();
                    } else if (raw() == '&') {
                        parseReference();
                    } else if (raw() == 0) {
                        autoCloseOnEnd();
                        break;
                    } else {
                        parseCharData();
                    }
                }
            }
        }

        // ------------------------------------------------------------ document

        private void detectEncoding() {
            int b0 = nxt(0);
            int b1 = nxt(1);
            int b2 = nxt(2);
            int b3 = nxt(3);
            if (b0 == 0xFE && b1 == 0xFF) {
                switchUtf16(StandardCharsets.UTF_16BE, 2);
            } else if (b0 == 0xFF && b1 == 0xFE) {
                switchUtf16(StandardCharsets.UTF_16LE, 2);
            } else if (b0 == 0xEF && b1 == 0xBB && b2 == 0xBF) {
                charsetUtf8 = true;
                pos += 3;
            } else if (b0 == '<' && b1 == '?' && b2 == 'x' && b3 == 'm') {
                charsetUtf8 = true;
            } else if (b0 == '<' && b1 == 0 && b2 == '?' && b3 == 0) {
                switchUtf16(StandardCharsets.UTF_16LE, 0);
            } else if (b0 == 0 && b1 == '<' && b2 == 0 && b3 == '?') {
                switchUtf16(StandardCharsets.UTF_16BE, 0);
            }
        }

        private void switchUtf16(Charset cs, int bom) {
            pos += bom;
            switchTo(cs);
            charsetUtf8 = true;
        }

        XmlDoc parseDocument() {
            if (end - pos >= 4) {
                detectEncoding();
            }
            skipBlanks();
            if (raw() == 0) {
                err(LibxmlError.DOCUMENT_EMPTY, "Document is empty\n");
            }
            startDocument();
            prolog();
            if (atDoctype()) {
                parseDocTypeDecl();
            }
            skipBlanks();
            prolog();
            parseContentInternal();
            if (raw() == 0) {
                autoCloseOnEnd();
            }
            if (inputEncoding != null && doc.encoding == null) {
                doc.encoding = inputEncoding;
            }
            if ((options & OPT_NODEFDTD) == 0 && doc.doctype() == null) {
                XmlDoctype dtd = doc.createDoctype("html", "-//W3C//DTD HTML 4.0 Transitional//EN",
                        "http://www.w3.org/TR/REC-html40/loose.dtd");
                doc.insertBefore(dtd, doc.firstChild);
            }
            return doc;
        }

        /** Comments and processing instructions before the root content. */
        private void prolog() {
            while (atCommentStart() || raw() == '<' && nxt(1) == '?') {
                parseComment();
                parsePi();
                skipBlanks();
            }
        }
    }
}
