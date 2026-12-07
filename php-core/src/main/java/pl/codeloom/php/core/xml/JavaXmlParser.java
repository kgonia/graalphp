package pl.codeloom.php.core.xml;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/**
 * The pure-Java XML 1.0 parser behind {@link JavaXmlBackend}: one instance per parse (all state is local to it), a
 * single forward pass over the decoded text that builds the shared {@link XmlDoc} graph directly (no intermediate
 * DOM, no SAX objects) with an explicit element stack (no recursion, so deep documents cannot overflow the Java
 * stack; libxml2's 256-level limit, 2048 with LIBXML_PARSEHUGE, is enforced like libxml2 does).
 *
 * <p>Diagnostics follow libxml2 2.9.14 as PHP 8.5.13 shows them: code, message, line and column (the 1-based
 * position of libxml2's cursor when it raises the error), including follow-up error cascades, namespace validation
 * (codes 200, 201, 203), {@code xml:space="preserve"} with {@code LIBXML_NOBLANKS}, {@code LIBXML_NSCLEAN},
 * {@code LIBXML_DTDATTR}, parameter entities, entity replacement markup, external subsets / entities through
 * {@link LibxmlState#entityLoader()}, and balanced-chunk parsing for {@code DOMDocumentFragment::appendXML}.
 */
final class JavaXmlParser {
    private static final int MAX_DEPTH = 256;
    private static final int MAX_DEPTH_HUGE = 2048;
    private static final int MAX_ENTITY_DEPTH = 20;

    private final String src;
    private final int len;
    private final int options;
    private final LibxmlState state;
    private final String file;
    private final Set<String> activeEntities;
    private int pos;
    private XmlDoc doc;
    private XmlDoctype doctype;
    private boolean wellFormed = true;
    private boolean halted;

    /** Open elements (the innermost at depth - 1) and the line each started on. */
    private XmlNode[] stack = new XmlNode[16];
    private int[] stackLines = new int[16];
    private int depth;

    /** Character data not yet turned into a text node, and where it began. */
    private final StringBuilder text = new StringBuilder();
    private int textLine;

    /** Line cache for position-to-line/column (positions mostly grow). */
    private int lcPos;
    private int lcLine = 1;
    private int lcLineStart;

    /** The last start tag: whether it ended with "/>". */
    private boolean selfClosed;

    /** ext/xml's event consumer (null for a tree parse); events stop at the first fatal error, as libxml2's SAX does. */
    private java.util.List<XmlEvent> sink;
    private boolean sinkDead;
    /** Where the start tag, the end tag and the processing instruction being parsed began. */
    private int tagStart;
    private int closeStart = -1;
    private int piStart;
    /** The attributes of the start tag being parsed, xmlns declarations included, in document order (events only). */
    private java.util.List<String[]> rawAttributes;
    /** Whether namespace errors are raised (xml_parser_create_ns); xml_parser_create's SAX1 parser has none. */
    private boolean nsAware = true;
    /** How much of {@link #text} the sink has been given. */
    private int emitted;
    /** The first error of level ERROR or above (null if none). */
    private LibxmlError firstError;
    /** The parser's position when the first error was raised. */
    private int firstErrorAt;

    private JavaXmlParser(String src, int options, LibxmlState state, String file, Set<String> activeEntities) {
        this.src = src;
        this.len = src.length();
        this.options = options;
        this.state = state;
        this.file = file;
        this.activeEntities = activeEntities;
    }

    /**
     * ext/xml's parse: the whole document, its events given to {@code sink} until the first fatal error. Returns the
     * first error raised (fatal or namespace), or null; {@code consumed} receives where the parser stopped (a
     * character offset of the decoded text).
     */
    static XmlEventResult parseEvents(byte[] source, String encoding, int options, boolean namespaces) {
        String text = XmlInput.decodeForEvents(source, encoding);
        if (text == null) {
            LibxmlError failure = XmlInput.decode(source, "").error();
            return new XmlEventResult(failure, failure.line(), 0, failure.column(), java.util.List.of(), 0, -1);
        }
        java.util.List<XmlEvent> sink = new java.util.ArrayList<>();
        JavaXmlParser parser = new JavaXmlParser(text, options, null, "", new HashSet<>());
        parser.sink = sink;
        parser.nsAware = namespaces;
        parser.run(null);
        parser.flushText();
        int at = parser.firstError != null ? parser.firstErrorAt : parser.pos;
        parser.lineOf(at);
        int column = at - parser.lcLineStart + 1;
        String before = parser.src.substring(0, Math.min(at, parser.len));
        int bytes = before.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
        // a byte the decoder could not read stands as U+FFFF (three bytes in UTF-8) for one in the input
        for (int i = before.indexOf('￿'); i >= 0; i = before.indexOf('￿', i + 1)) {
            bytes -= 2;
        }
        if (source.length >= 3 && (source[0] & 0xFF) == 0xEF && (source[1] & 0xFF) == 0xBB && (source[2] & 0xFF) == 0xBF) bytes += 3;
        return new XmlEventResult(parser.firstError, parser.lcLine, bytes, column, sink, parser.len,
                parser.firstError == null ? -1 : parser.firstErrorAt);
    }

    /** Parses {@code source}; see {@link XmlBackend#parseXml}. */
    static XmlDoc parse(byte[] source, int options, LibxmlState state, String uri) {
        String file = uri == null ? "" : uri;
        XmlInput.Decoded in = XmlInput.decode(source, file);
        if (in.text() == null) {
            report(state, options, in.error());
            return null;
        }
        return new JavaXmlParser(in.text(), options, state, file, new HashSet<>()).run(uri);
    }

    /**
     * Parses a well-balanced XML chunk ({@code DOMDocumentFragment::appendXML}) into {@code targetFragment}, returning
     * true iff well-balanced (recoverable namespace warnings/errors keep the result; fatal errors discard it).
     */
    static boolean parseBalancedChunk(XmlDoc ownerDoc, XmlNode targetFragment, byte[] source, int options,
            LibxmlState state) {
        if (source == null || source.length == 0) {
            return false;
        }
        XmlInput.Decoded in = XmlInput.decode(source, "");
        if (in.text() == null) {
            report(state, options, in.error());
            return false;
        }
        XmlNode staging = ownerDoc.createFragment();
        JavaXmlParser p = new JavaXmlParser(in.text(), options, state, "", new HashSet<>());
        p.doc = ownerDoc;
        p.doctype = ownerDoc.doctype();
        boolean ok = p.runChunk(staging, true);
        if (!ok) {
            return false;
        }
        targetFragment.appendChild(staging);
        return true;
    }

    /** Parses markup inside an entity replacement text onto {@code entityContainer} (with loop protection). */
    static boolean parseEntityMarkup(XmlDoc ownerDoc, XmlNode entityContainer, String markup, LibxmlState state) {
        return parseEntityMarkup(ownerDoc, entityContainer, markup, ownerDoc.parseOptions, state, new HashSet<>());
    }

    private static boolean parseEntityMarkup(XmlDoc ownerDoc, XmlNode entityContainer, String markup, int options,
            LibxmlState state, Set<String> activeEntities) {
        if (activeEntities.size() >= MAX_ENTITY_DEPTH) {
            return false;
        }
        JavaXmlParser p = new JavaXmlParser(XmlInput.normalizeNewlines(markup), options, state, "", activeEntities);
        p.doc = ownerDoc;
        p.doctype = ownerDoc.doctype();
        return p.runChunk(entityContainer, false);
    }

    private boolean runChunk(XmlNode container, boolean reportUnbalanced) {
        push(container, 1);
        int maxDepth = XmlOptions.has(options, XmlOptions.LIBXML_PARSEHUGE) ? MAX_DEPTH_HUGE : MAX_DEPTH;
        while (pos < len && !halted && depth > 0) {
            char c = src.charAt(pos);
            if (c == '<') {
                if (depth == 1 && at("</")) {
                    flushText();
                    fatal(LibxmlError.LTSLASH_REQUIRED, "Extra content at the end of the document", pos);
                    halted = true;
                    break;
                }
                markup(maxDepth);
            } else if (c == '&') {
                reference();
            } else {
                charData();
            }
        }
        flushText();
        if (depth > 1 && !halted) {
            XmlNode top = stack[depth - 1];
            fatal(LibxmlError.TAG_NOT_FINISHED,
                    "Premature end of data in tag " + top.name + " line " + stackLines[depth - 1], pos);
        }
        if (!wellFormed) {
            if (reportUnbalanced) {
                fatal(85, "chunk is not well balanced", pos);
            }
            return false;
        }
        return true;
    }

    private XmlDoc run(String uri) {
        doc = new XmlDoc();
        doc.parseOptions = options;
        doc.uri = uri;
        if (len == 0) {
            fatal(LibxmlError.DOCUMENT_EMPTY, "Document is empty", 0);
            return null;
        }
        if (src.startsWith("<?xml") && len > 5 && XmlInput.isBlank(src.charAt(5))) {
            parseXmlDeclaration();
        }
        if (!halted) {
            parseMisc(true);
        }
        if (!halted) {
            if (pos >= len || src.charAt(pos) != '<') {
                fatal(LibxmlError.DOCUMENT_EMPTY, "Start tag expected, '<' not found", pos);
                halted = true;
            } else {
                parseRootElement();
            }
        }
        if (!halted) {
            parseMisc(false);
            if (!halted && pos < len) {
                fatal(LibxmlError.DOCUMENT_END, "Extra content at the end of the document", pos);
            }
        }
        return wellFormed || XmlOptions.has(options, XmlOptions.LIBXML_RECOVER) ? doc : null;
    }

    // ---------------------------------------------------------------- diagnostics

    private static void report(LibxmlState state, int options, LibxmlError e) {
        if (state == null) {
            return;
        }
        if (e.level() == XmlOptions.LIBXML_ERR_WARNING ? XmlOptions.has(options, XmlOptions.LIBXML_NOWARNING)
                : XmlOptions.has(options, XmlOptions.LIBXML_NOERROR)) {
            return;
        }
        state.report(e);
    }

    private void diagnose(int level, int code, String message, int at) {
        if (!nsAware && code >= 200 && code < 300) {
            return;
        }
        int line = lineOf(at);
        int column = at - lcLineStart + 1;
        LibxmlError error = new LibxmlError(level, code, column, message + "\n", file, line);
        if (firstError == null && level >= XmlOptions.LIBXML_ERR_ERROR) {
            firstError = error;
            firstErrorAt = at;
        }
        report(state, options, error);
    }

    private void fatal(int code, String message, int at) {
        wellFormed = false;
        diagnose(XmlOptions.LIBXML_ERR_FATAL, code, message, at);
        sinkDead = true;
    }

    /** The 1-based line of position p (also leaves that line's start in lcLineStart). */
    private int lineOf(int p) {
        if (p < lcPos) {
            lcPos = 0;
            lcLine = 1;
            lcLineStart = 0;
        }
        for (int i = lcPos; i < p && i < len; i++) {
            if (src.charAt(i) == '\n') {
                lcLine++;
                lcLineStart = i + 1;
            }
        }
        lcPos = p;
        return lcLine;
    }

    // ---------------------------------------------------------------- lexical helpers

    private boolean at(String s) {
        return src.startsWith(s, pos);
    }

    private int skipBlanks() {
        int from = pos;
        while (pos < len && XmlInput.isBlank(src.charAt(pos))) {
            pos++;
        }
        return pos - from;
    }

    static boolean isNameStart(int c) {
        return c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c == '_' || c == ':'
                || c >= 0xC0 && c <= 0xD6 || c >= 0xD8 && c <= 0xF6 || c >= 0xF8 && c <= 0x2FF
                || c >= 0x370 && c <= 0x37D || c >= 0x37F && c <= 0x1FFF || c == 0x200C || c == 0x200D
                || c >= 0x2070 && c <= 0x218F || c >= 0x2C00 && c <= 0x2FEF || c >= 0x3001 && c <= 0xDBFF
                || c >= 0xF900 && c <= 0xFDCF || c >= 0xFDF0 && c <= 0xFFFD;
    }

    static boolean isNameChar(int c) {
        return isNameStart(c) || c >= '0' && c <= '9' || c == '-' || c == '.' || c == 0xB7
                || c >= 0x300 && c <= 0x36F || c == 0x203F || c == 0x2040 || c >= 0xDC00 && c <= 0xDFFF;
    }

    static boolean isNameStartCp(int cp) {
        return cp >= 'a' && cp <= 'z' || cp >= 'A' && cp <= 'Z' || cp == '_' || cp == ':'
                || cp >= 0xC0 && cp <= 0xD6 || cp >= 0xD8 && cp <= 0xF6 || cp >= 0xF8 && cp <= 0x2FF
                || cp >= 0x370 && cp <= 0x37D || cp >= 0x37F && cp <= 0x1FFF || cp == 0x200C || cp == 0x200D
                || cp >= 0x2070 && cp <= 0x218F || cp >= 0x2C00 && cp <= 0x2FEF || cp >= 0x3001 && cp <= 0xD7FF
                || cp >= 0xF900 && cp <= 0xFDCF || cp >= 0xFDF0 && cp <= 0xFFFD || cp >= 0x10000 && cp <= 0xEFFFF;
    }

    static boolean isNameCharCp(int cp) {
        return isNameStartCp(cp) || cp >= '0' && cp <= '9' || cp == '-' || cp == '.' || cp == 0xB7
                || cp >= 0x300 && cp <= 0x36F || cp == 0x203F || cp == 0x2040;
    }

    /** An XML Name at pos (advancing past it), or null (pos unchanged). */
    private String parseName() {
        if (pos >= len || !isNameStart(src.charAt(pos))) {
            return null;
        }
        int from = pos++;
        while (pos < len && isNameChar(src.charAt(pos))) {
            pos++;
        }
        return src.substring(from, pos);
    }

    static boolean isXmlChar(int c) {
        return c >= 0x20 && c <= 0xD7FF || c == 0x9 || c == 0xA || c == 0xD || c >= 0xE000 && c <= 0xFFFD
                || c >= 0x10000 && c <= 0x10FFFF;
    }

    // ---------------------------------------------------------------- prolog

    private void parseXmlDeclaration() {
        pos = 5;
        skipBlanks();
        String version;
        if (at("version")) {
            version = pseudoAttribute("version");
            if (version == null) {
                return;
            }
        } else {
            fatal(96, "Malformed declaration expecting version", pos);
            fatal(65, "Blank needed here", pos);
            halted = true;
            return;
        }
        doc.version = version;
        if (!version.equals("1.0")) {
            diagnose(XmlOptions.LIBXML_ERR_WARNING, 97, "Unsupported version '" + version + "'", pos);
        }
        skipBlanks();
        if (at("encoding")) {
            String enc = pseudoAttribute("encoding");
            if (enc == null) {
                return;
            }
            doc.encoding = enc;
            doc.xmlEncoding = enc;
            skipBlanks();
        }
        if (at("standalone")) {
            String sa = pseudoAttribute("standalone");
            if (sa == null) {
                return;
            }
            doc.standalone = sa.equals("yes") ? 1 : 0;
            skipBlanks();
        }
        if (at("?>")) {
            pos += 2;
        } else {
            fatal(57, "parsing XML declaration: '?>' expected", pos);
            halted = true;
        }
    }

    /** name = "value" inside the XML declaration; null (halted) when malformed. */
    private String pseudoAttribute(String name) {
        pos += name.length();
        skipBlanks();
        if (pos < len && src.charAt(pos) == '=') {
            pos++;
            skipBlanks();
            if (pos < len && (src.charAt(pos) == '"' || src.charAt(pos) == '\'')) {
                int close = src.indexOf(src.charAt(pos), pos + 1);
                if (close > 0) {
                    String v = src.substring(pos + 1, close);
                    pos = close + 1;
                    return v;
                }
            }
        }
        fatal(65, "Blank needed here", pos);
        halted = true;
        return null;
    }

    /** Comments, PIs and blanks before (and a DOCTYPE in the prolog) or after the root element. */
    private void parseMisc(boolean prolog) {
        while (!halted) {
            skipBlanks();
            if (at("<!--")) {
                XmlNode c = parseComment();
                if (c != null) {
                    doc.appendChild(c);
                    if (live()) sink.add(new XmlEvent(XmlEvent.COMMENT, null, null, c.value, null, null, pos));
                }
            } else if (at("<?")) {
                piStart = pos;
                XmlNode p = parsePi();
                if (p != null) {
                    doc.appendChild(p);
                    if (live()) sink.add(new XmlEvent(XmlEvent.PI, null, null, p.name, p.value, src.substring(piStart, pos), pos));
                }
            } else if (prolog && doctype == null && doc.documentElement() == null && at("<!DOCTYPE")) {
                parseDoctype();
            } else {
                return;
            }
        }
    }

    // ---------------------------------------------------------------- DOCTYPE

    private void parseDoctype() {
        int line = lineOf(pos);
        pos += 9;
        skipBlanks();
        String name = parseName();
        if (name == null) {
            fatal(68, "xmlParseDocTypeDecl : no DOCTYPE name !", pos);
            if (pos < len && src.charAt(pos) == '>') {
                pos++;
            }
            return;
        }
        skipBlanks();
        String publicId = null;
        String systemId = null;
        if (at("PUBLIC")) {
            pos += 6;
            skipBlanks();
            publicId = quoted();
            skipBlanks();
            systemId = quoted();
            if (publicId == null || systemId == null) {
                fatal(61, "DOCTYPE improperly terminated", pos);
                halted = true;
                return;
            }
        } else if (at("SYSTEM")) {
            pos += 6;
            skipBlanks();
            systemId = quoted();
            if (systemId == null) {
                fatal(61, "DOCTYPE improperly terminated", pos);
                halted = true;
                return;
            }
        }
        doctype = doc.createDoctype(name, publicId, systemId);
        doctype.line = line;
        XmlDtdParser dtdParser = new XmlDtdParser(doctype, options, state, doc.uri);
        skipBlanks();
        if (pos < len && src.charAt(pos) == '[') {
            pos++;
            if (!parseInternalSubset(dtdParser)) {
                return;
            }
            skipBlanks();
        }
        if (pos < len && src.charAt(pos) == '>') {
            pos++;
            doc.appendChild(doctype);
            dtdParser.loadExternalSubsetIfRequested();
        } else {
            fatal(61, "DOCTYPE improperly terminated", pos);
        }
    }

    private String quoted() {
        if (pos >= len || src.charAt(pos) != '"' && src.charAt(pos) != '\'') {
            return null;
        }
        int close = src.indexOf(src.charAt(pos), pos + 1);
        if (close < 0) {
            return null;
        }
        String v = src.substring(pos + 1, close);
        pos = close + 1;
        return v;
    }

    /** Markup declarations up to ']': kept canonical for the serializer; entities, IDs and defaults recorded. */
    private boolean parseInternalSubset(XmlDtdParser dtdParser) {
        while (pos < len && !halted) {
            skipBlanks();
            if (pos >= len) {
                break;
            }
            char c = src.charAt(pos);
            if (c == ']') {
                pos++;
                return true;
            }
            if (at("<!--")) {
                int end = src.indexOf("-->", pos + 4);
                if (end < 0) {
                    pos = len;
                    break;
                }
                dtdParser.processDeclaration(src.substring(pos, end + 3), true);
                pos = end + 3;
            } else if (at("<?")) {
                int end = src.indexOf("?>", pos + 2);
                if (end < 0) {
                    pos = len;
                    break;
                }
                dtdParser.processDeclaration(src.substring(pos, end + 2), true);
                pos = end + 2;
            } else if (c == '%') {
                int end = src.indexOf(';', pos + 1);
                if (end < 0) {
                    break;
                }
                dtdParser.processDeclaration(src.substring(pos, end + 1), true);
                pos = end + 1;
            } else if (c == '<') {
                if (at("<!ENTITY") && pos + 8 < len && !XmlInput.isBlank(src.charAt(pos + 8))) {
                    pos += 8;
                    fatal(65, "Space required after '<!ENTITY'", pos);
                    fatal(68, "xmlParseEntityDecl: no name", pos);
                    fatal(1, "internal error: xmlParseInternalSubset: error detected in Markup declaration", pos);
                    skipBrokenDoctypeTail();
                    return false;
                }
                int end = XmlDtdParser.declarationEnd(src, pos);
                if (end <= pos) {
                    pos = len;
                    break;
                }
                String rawDecl = src.substring(pos, end);
                if (!dtdParser.processDeclaration(rawDecl, true)) {
                    break;
                }
                pos = end;
            } else {
                break;
            }
        }
        fatal(1, "internal error: xmlParseInternalSubset: error detected in Markup declaration", pos);
        fatal(61, "DOCTYPE improperly terminated", pos);
        pos = len;
        return false;
    }

    private void skipBrokenDoctypeTail() {
        int closeBracket = src.indexOf("]>", pos);
        if (closeBracket >= 0) {
            pos = closeBracket;
        } else {
            pos = len;
        }
    }

    // ---------------------------------------------------------------- comments, PIs, CDATA

    /** At "<!--": the comment node, or null after an error. */
    private XmlNode parseComment() {
        int line = lineOf(pos);
        int from = pos + 4;
        int i = from;
        while (true) {
            int dd = src.indexOf("--", i);
            if (dd < 0) {
                pos = len;
                fatal(LibxmlError.COMMENT_NOT_FINISHED, "Comment not terminated", pos);
                return null;
            }
            if (dd + 2 < len && src.charAt(dd + 2) == '>') {
                XmlNode c = doc.createComment(src.substring(from, dd));
                c.line = line;
                pos = dd + 3;
                return c;
            }
            if (dd + 2 >= len) {
                pos = len;
                fatal(LibxmlError.COMMENT_NOT_FINISHED, "Comment not terminated", pos);
                return null;
            }
            fatal(80, "Double hyphen within comment: <!--" + src.substring(from, Math.min(dd, from + 50)), dd);
            i = dd + 1;
        }
    }

    /** At "<?": the PI node, or null after an error. */
    private XmlNode parsePi() {
        int line = lineOf(pos);
        pos += 2;
        String target = parseName();
        if (target == null) {
            fatal(46, "xmlParsePI : no target name", pos);
            halted = true;
            return null;
        }
        if (target.equals("xml")) {
            fatal(64, "XML declaration allowed only at the start of the document", pos);
        }
        int blanks = skipBlanks();
        int end = src.indexOf("?>", pos);
        if (end < 0) {
            pos = len;
            fatal(LibxmlError.PI_NOT_FINISHED, "ParsePI: PI " + target + " never end ...", pos);
            return null;
        }
        if (blanks == 0 && end != pos) {
            fatal(65, "ParsePI: PI " + target + " space expected", pos);
        }
        XmlNode p = doc.createProcessingInstruction(target, src.substring(pos, end));
        p.line = line;
        pos = end + 2;
        if (firstError != null && firstError.code() == 64 && target.equals("xml")) {
            firstErrorAt = pos;
        }
        return p;
    }

    // ---------------------------------------------------------------- elements

    private void push(XmlNode e, int line) {
        if (depth == stack.length) {
            stack = Arrays.copyOf(stack, depth * 2);
            stackLines = Arrays.copyOf(stackLines, depth * 2);
        }
        stack[depth] = e;
        stackLines[depth] = line;
        depth++;
    }

    private void parseRootElement() {
        int line = lineOf(pos);
        XmlNode root = parseStartTag(null);
        if (root == null) {
            if (!halted && pos < len) {
                fatal(LibxmlError.DOCUMENT_END, "Extra content at the end of the document", pos);
                halted = true;
            }
            return;
        }
        doc.appendChild(root);
        startEvent(root);
        if (selfClosed) {
            endEvent(root);
        } else {
            push(root, line);
            parseContent();
        }
    }

    /** Content of the open elements until the root closes, the input ends, or the parser halts. */
    private void parseContent() {
        int maxDepth = XmlOptions.has(options, XmlOptions.LIBXML_PARSEHUGE) ? MAX_DEPTH_HUGE : MAX_DEPTH;
        while (depth > 0 && !halted) {
            if (pos >= len) {
                flushText();
                XmlNode top = stack[depth - 1];
                fatal(LibxmlError.TAG_NOT_FINISHED,
                        "Premature end of data in tag " + top.name + " line " + stackLines[depth - 1], pos);
                halted = true;
                return;
            }
            char c = src.charAt(pos);
            if (c == '<') {
                markup(maxDepth);
            } else if (c == '&') {
                reference();
            } else {
                charData();
            }
        }
    }

    private void markup(int maxDepth) {
        XmlNode top = stack[depth - 1];
        if (at("<![CDATA[")) {
            cdata(top);
            return;
        }
        flushText();
        if (at("</")) {
            endTag();
        } else if (at("<!--")) {
            XmlNode c = parseComment();
            if (c != null) {
                top.appendChild(c);
                if (live()) sink.add(new XmlEvent(XmlEvent.COMMENT, null, null, c.value, null, null, pos));
            }
        } else if (at("<?")) {
            piStart = pos;
            XmlNode p = parsePi();
            if (p != null) {
                top.appendChild(p);
                if (live()) sink.add(new XmlEvent(XmlEvent.PI, null, null, p.name, p.value, src.substring(piStart, pos), pos));
            }
        } else {
            if (depth > maxDepth) {
                fatal(1, "Excessive depth in document: " + MAX_DEPTH + " use XML_PARSE_HUGE option", pos);
                halted = true;
                return;
            }
            int line = lineOf(pos);
            XmlNode e = parseStartTag(top.type == XmlNode.ELEMENT ? top : null);
            if (e != null) {
                top.appendChild(e);
                startEvent(e);
                if (selfClosed) {
                    endEvent(e);
                } else {
                    push(e, line);
                }
            }
        }
    }

    private void endTag() {
        closeStart = pos;
        pos += 2;
        String name = parseName();
        XmlNode top = stack[depth - 1];
        int topLine = stackLines[depth - 1];
        if (name == null) {
            fatal(LibxmlError.LTSLASH_REQUIRED, "EndTag: '</' not found", pos);
            halted = true;
            return;
        }
        skipBlanks();
        if (pos < len && src.charAt(pos) == '>') {
            pos++;
        } else {
            fatal(LibxmlError.GT_REQUIRED, "expected '>'", pos);
        }
        if (!name.equals(top.name)) {
            fatal(LibxmlError.TAG_NAME_MISMATCH,
                    "Opening and ending tag mismatch: " + top.name + " line " + topLine + " and " + name, pos);
        } else {
            endEvent(top);
        }
        stack[--depth] = null;
    }

    /**
     * At '<' + name: the element with its attributes and namespace bindings (unattached; parent is where its
     * prefixes resolve), or null after an error (pos where libxml2's cursor stops). Sets {@link #selfClosed}.
     */
    private XmlNode parseStartTag(XmlNode parent) {
        int line = lineOf(pos);
        LibxmlError errorBefore = firstError;
        pos++;
        String qname = parseName();
        if (qname == null) {
            fatal(LibxmlError.NAME_REQUIRED, "StartTag: invalid element name", pos);
            return null;
        }
        XmlNode e = doc.createElement(qname);
        e.line = line;
        tagStart = pos - qname.length() - 1;
        rawAttributes = sink != null ? new java.util.ArrayList<>() : null;
        skipBlanks();
        while (pos < len && !atTagEnd()) {
            attribute(e, parent);
            if (pos >= len || atTagEnd()) {
                break;
            }
            if (skipBlanks() == 0) {
                fatal(65, "attributes construct error", pos);
                break;
            }
        }
        if (pos >= len || !atTagEnd()) {
            fatal(LibxmlError.GT_REQUIRED, "Couldn't find end of Start Tag " + qname + " line " + line, pos);
            return null;
        }
        if (XmlOptions.has(options, XmlOptions.LIBXML_DTDATTR) && doctype != null) {
            applyDtdDefaultAttributes(e);
        }
        bindNamespaces(e, parent);
        selfClosed = src.charAt(pos) == '/';
        pos += selfClosed ? 2 : 1;
        if (firstError != errorBefore && errorBefore == null
                && (firstError.code() == LibxmlError.ATTRIBUTE_REDEFINED || firstError.code() == 201 || firstError.code() == 203)) {
            firstErrorAt = pos;
        }
        return e;
    }

    private void applyDtdDefaultAttributes(XmlNode e) {
        for (XmlDoctype.AttrDecl ad : doctype.attributeDeclsFor(e.name)) {
            if (ad.defaultValue() == null) {
                continue;
            }
            String attrName = ad.name();
            if (attrName.equals("xmlns")) {
                if (e.localNamespace(null) == null) {
                    e.declareNamespace(null, ad.defaultValue());
                }
            } else if (attrName.startsWith("xmlns:")) {
                String pfx = attrName.substring(6);
                if (e.localNamespace(pfx) == null) {
                    e.declareNamespace(pfx, ad.defaultValue());
                }
            } else if (e.attribute(attrName) == null) {
                e.addAttribute(doc.createAttribute(attrName, ad.defaultValue()));
            }
        }
    }

    private boolean atTagEnd() {
        char c = src.charAt(pos);
        return c == '>' || c == '/' && pos + 1 < len && src.charAt(pos + 1) == '>';
    }

    /** One attribute (or xmlns declaration) onto e; false after an error. */
    private boolean attribute(XmlNode e, XmlNode parent) {
        String name = parseName();
        if (name == null) {
            fatal(LibxmlError.NAME_REQUIRED, "error parsing attribute name", pos);
            return false;
        }
        skipBlanks();
        if (pos >= len || src.charAt(pos) != '=') {
            fatal(41, "Specification mandates value for attribute " + name, sink != null ? pos + 1 : pos);
            return false;
        }
        pos++;
        skipBlanks();
        String value = attributeValue();
        if (value == null) {
            return false;
        }
        if (rawAttributes != null) {
            rawAttributes.add(new String[] {name, value});
        }
        if (name.equals("xmlns")) {
            declareDefaultNs(e, parent, value);
        } else if (name.startsWith("xmlns:")) {
            declarePrefixedNs(e, parent, name.substring(6), value);
        } else if (e.attribute(name) != null) {
            fatal(LibxmlError.ATTRIBUTE_REDEFINED, "Attribute " + name + " redefined", pos);
        } else {
            e.addAttribute(doc.createAttribute(name, value));
        }
        return true;
    }

    private void declareDefaultNs(XmlNode e, XmlNode parent, String value) {
        if (XmlNamespace.XML_URI.equals(value)) {
            diagnose(XmlOptions.LIBXML_ERR_ERROR, 200, "xml namespace URI cannot be the default namespace", pos);
            return;
        }
        if (XmlNamespace.XMLNS_URI.equals(value)) {
            diagnose(XmlOptions.LIBXML_ERR_ERROR, 200, "reuse of the xmlns namespace name is forbidden", pos);
            return;
        }
        if (e.localNamespace(null) != null) {
            fatal(LibxmlError.ATTRIBUTE_REDEFINED, "Attribute xmlns redefined", pos);
            return;
        }
        if (XmlOptions.has(options, XmlOptions.LIBXML_NSCLEAN) && parent != null) {
            XmlNamespace inScope = parent.lookupNamespace(null);
            String curUri = inScope == null ? "" : inScope.uri;
            if (curUri.equals(value)) {
                return;
            }
        }
        e.declareNamespace(null, value);
    }

    private void declarePrefixedNs(XmlNode e, XmlNode parent, String prefix, String value) {
        if (prefix.isEmpty()) {
            fatal(LibxmlError.NAME_REQUIRED, "error parsing attribute name", pos);
            return;
        }
        if ("xmlns".equals(prefix)) {
            diagnose(XmlOptions.LIBXML_ERR_ERROR, 200, "redefinition of the xmlns prefix is forbidden", pos);
            return;
        }
        if ("xml".equals(prefix)) {
            if (!XmlNamespace.XML_URI.equals(value)) {
                diagnose(XmlOptions.LIBXML_ERR_ERROR, 200, "xml namespace prefix mapped to wrong URI", pos);
            }
            return;
        }
        if (XmlNamespace.XMLNS_URI.equals(value)) {
            diagnose(XmlOptions.LIBXML_ERR_ERROR, 200, "reuse of the xmlns namespace name is forbidden", pos);
            return;
        }
        if (XmlNamespace.XML_URI.equals(value)) {
            diagnose(XmlOptions.LIBXML_ERR_ERROR, 200, "xml namespace URI cannot be bound to another prefix", pos);
            return;
        }
        if (value.isEmpty()) {
            diagnose(XmlOptions.LIBXML_ERR_ERROR, 200, "xmlns:" + prefix + ": Empty XML namespace is not allowed", pos);
            return;
        }
        if (e.localNamespace(prefix) != null) {
            fatal(LibxmlError.ATTRIBUTE_REDEFINED, "Attribute xmlns:" + prefix + " redefined", pos);
            return;
        }
        if (XmlOptions.has(options, XmlOptions.LIBXML_NSCLEAN) && parent != null) {
            XmlNamespace inScope = parent.lookupNamespace(prefix);
            if (inScope != null && inScope.uri.equals(value)) {
                return;
            }
        }
        e.declareNamespace(prefix, value);
    }

    /** A quoted attribute value, normalized (blanks to spaces, references expanded); null after an error. */
    private String attributeValue() {
        if (pos >= len || src.charAt(pos) != '"' && src.charAt(pos) != '\'') {
            fatal(sink != null ? 73 : LibxmlError.ATTRIBUTE_NOT_STARTED, "AttValue: \" or ' expected", pos);
            return null;
        }
        char quote = src.charAt(pos++);
        StringBuilder sb = new StringBuilder();
        while (true) {
            if (pos >= len) {
                fatal(40, "AttValue: ' expected", pos);
                return null;
            }
            char c = src.charAt(pos);
            if (c == quote) {
                pos++;
                return sb.toString();
            }
            if (c == '<') {
                fatal(LibxmlError.LT_IN_ATTRIBUTE, "Unescaped '<' not allowed in attributes values", pos);
                return null;
            }
            if (c == '&') {
                if (!expandReference(sb, true)) {
                    return null;
                }
            } else {
                sb.append(c == '\t' || c == '\n' ? ' ' : c);
                pos++;
            }
        }
    }

    /** Binds e's prefix and its attributes' prefixes (declarations on e itself first, then the ancestors). */
    private void bindNamespaces(XmlNode e, XmlNode parent) {
        String qname = e.name;
        int colon = qname.indexOf(':');
        String prefix = colon > 0 ? qname.substring(0, colon) : null;
        String local = e.localName;
        XmlNamespace ns = lookup(e, parent, prefix);
        if (ns != null && !ns.uri.isEmpty()) {
            e.ns = ns;
        } else if (prefix != null) {
            diagnose(XmlOptions.LIBXML_ERR_ERROR, LibxmlError.NS_UNDEFINED_NAMESPACE,
                    "Namespace prefix " + prefix + " on " + local + " is not defined", pos);
            e.localName = qname;
        }
        for (XmlNode a = e.firstAttr; a != null; a = a.next) {
            int ac = a.name.indexOf(':');
            if (ac <= 0) {
                continue;
            }
            String ap = a.name.substring(0, ac);
            XmlNamespace ans = lookup(e, parent, ap);
            if (ans != null) {
                a.ns = ans;
                for (XmlNode prev = e.firstAttr; prev != a; prev = prev.next) {
                    if (prev.ns != null && prev.ns.uri.equals(ans.uri) && prev.localName.equals(a.localName)) {
                        diagnose(XmlOptions.LIBXML_ERR_ERROR, 203,
                                "Namespaced Attribute " + a.localName + " in '" + ans.uri + "' redefined", pos);
                        break;
                    }
                }
            } else {
                diagnose(XmlOptions.LIBXML_ERR_ERROR, LibxmlError.NS_UNDEFINED_NAMESPACE,
                        "Namespace prefix " + ap + " for " + a.localName + " on " + local + " is not defined",
                        pos);
                a.localName = a.name;
            }
        }
    }

    private static XmlNamespace lookup(XmlNode e, XmlNode parent, String prefix) {
        for (XmlNamespace d = e.nsDefs; d != null; d = d.next) {
            if (prefix == null ? d.prefix == null : prefix.equals(d.prefix)) {
                return d;
            }
        }
        if (parent != null) {
            return parent.lookupNamespace(prefix);
        }
        return "xml".equals(prefix) ? XmlNamespace.XML : null;
    }

    // ---------------------------------------------------------------- character data and references

    private boolean live() {
        return sink != null && !sinkDead;
    }

    private void startEvent(XmlNode e) {
        if (live()) sink.add(new XmlEvent(XmlEvent.START, e, rawAttributes, null, null, src.substring(tagStart, pos), pos));
    }

    private void endEvent(XmlNode e) {
        if (live()) {
            String raw = closeStart >= 0 ? src.substring(closeStart, pos) : null;
            sink.add(new XmlEvent(XmlEvent.END, e, null, null, null, raw, pos));
        }
        closeStart = -1;
    }

    /** Gives the sink the character data gathered since the last event. */
    private void emitText() {
        if (live() && text.length() > emitted) {
            sink.add(new XmlEvent(XmlEvent.TEXT, null, null, text.substring(emitted), null, null, pos));
        }
        emitted = text.length();
    }

    private void charData() {
        charData0();
        emitText();
    }

    private void charData0() {
        if (text.isEmpty()) {
            textLine = lineOf(pos);
        }
        while (pos < len) {
            char c = src.charAt(pos);
            if (c == '<' || c == '&') {
                return;
            }
            if (c == ']' && at("]]>")) {
                fatal(LibxmlError.MISPLACED_CDATA_END, "Sequence ']]>' not allowed in content", pos);
            }
            if (c < 0x20 && c != '\t' && c != '\n' || c == 0xFFFE || c == 0xFFFF) {
                fatal(LibxmlError.INVALID_CHAR, "PCDATA invalid Char value " + (int) c, sink != null ? pos + 1 : pos);
                pos++;
                continue;
            }
            text.append(c);
            pos++;
        }
    }

    /** At '&' in content: character / predefined refs join text; general / external entities expand or keep nodes. */
    private void reference() {
        reference0();
        emitText();
    }

    private void reference0() {
        if (text.isEmpty()) {
            textLine = lineOf(pos);
        }
        if (pos + 1 < len && src.charAt(pos + 1) != '#') {
            int save = pos;
            pos++;
            String name = parseName();
            pos = save;
            if (name != null && doctype != null && src.startsWith(";", save + 1 + name.length())) {
                if (doctype.entities.containsKey(name)) {
                    handleDeclaredInternalEntity(name, save);
                    return;
                }
                if (doctype.externalEntityIds.containsKey(name)) {
                    handleDeclaredExternalEntity(name, save);
                    return;
                }
            }
        }
        expandReference(text, false);
    }

    private void handleDeclaredInternalEntity(String name, int save) {
        String repl = doctype.entities.get(name);
        boolean noent = XmlOptions.has(options, XmlOptions.LIBXML_NOENT);
        boolean hasMarkup = repl != null && (repl.indexOf('<') >= 0 || repl.indexOf('&') >= 0);
        int afterSemi = save + name.length() + 2;
        if (noent && !hasMarkup) {
            text.append(repl == null ? "" : repl);
            pos = afterSemi;
            return;
        }
        flushText();
        pos = afterSemi;
        XmlNode top = stack[depth - 1];
        if (noent) {
            if (!activeEntities.add(name)) {
                fatal(89, "Detected an entity reference loop", pos);
                halted = true;
                return;
            }
            try {
                if (!parseEntityMarkup(doc, top, repl, options, state, activeEntities)) {
                    wellFormed = false;
                }
            } finally {
                activeEntities.remove(name);
            }
            return;
        }
        XmlNode ref = doc.createEntityReference(name);
        ref.value = repl;
        ref.line = lineOf(save);
        if (hasMarkup) {
            if (!activeEntities.add(name)) {
                fatal(89, "Detected an entity reference loop", pos);
                halted = true;
                return;
            }
            try {
                if (!parseEntityMarkup(doc, ref, repl, options, state, activeEntities)) {
                    wellFormed = false;
                }
            } finally {
                activeEntities.remove(name);
            }
        }
        top.appendChild(ref);
    }

    private void handleDeclaredExternalEntity(String name, int save) {
        int afterSemi = save + name.length() + 2;
        boolean noent = XmlOptions.has(options, XmlOptions.LIBXML_NOENT);
        String repl = XmlDtdParser.resolveExternalGeneralEntity(doctype, name, options, state, doc.uri);
        flushText();
        pos = afterSemi;
        XmlNode top = stack[depth - 1];
        if (noent && repl != null) {
            if (activeEntities.add(name)) {
                try {
                    parseEntityMarkup(doc, top, repl, options, state, activeEntities);
                } finally {
                    activeEntities.remove(name);
                }
            }
            return;
        }
        XmlNode ref = doc.createEntityReference(name);
        ref.value = repl;
        ref.line = lineOf(save);
        if (repl != null && activeEntities.add(name)) {
            try {
                parseEntityMarkup(doc, ref, repl, options, state, activeEntities);
            } finally {
                activeEntities.remove(name);
            }
        }
        top.appendChild(ref);
    }

    /**
     * At '&': appends the expansion of a character, predefined or declared internal entity reference to sb. Returns
     * false when the reference is so broken that an attribute value cannot go on.
     */
    private boolean expandReference(StringBuilder sb, boolean inAttribute) {
        if (pos + 1 < len && src.charAt(pos + 1) == '#') {
            charRef(sb);
            return true;
        }
        pos++;
        String name = parseName();
        if (name == null) {
            fatal(LibxmlError.NAME_REQUIRED, "xmlParseEntityRef: no name", pos);
            return !inAttribute;
        }
        if (pos >= len || src.charAt(pos) != ';') {
            fatal(23, "EntityRef: expecting ';'", pos);
            return !inAttribute;
        }
        pos++;
        String v = switch (name) {
            case "lt" -> "<";
            case "gt" -> ">";
            case "amp" -> "&";
            case "apos" -> "'";
            case "quot" -> "\"";
            default -> doctype == null ? null : doctype.entities.get(name);
        };
        if (v == null) {
            fatal(LibxmlError.UNDECLARED_ENTITY, "Entity '" + name + "' not defined", pos);
            return true;
        }
        sb.append(v);
        return true;
    }

    /** At "&#": a decimal or hexadecimal character reference. */
    private void charRef(StringBuilder sb) {
        pos += 2;
        boolean hex = pos < len && src.charAt(pos) == 'x';
        if (hex) {
            pos++;
        }
        long v = 0;
        int digits = 0;
        while (pos < len) {
            int d = Character.digit(src.charAt(pos), hex ? 16 : 10);
            if (d < 0) {
                break;
            }
            v = Math.min(v * (hex ? 16 : 10) + d, 0x110000);
            digits++;
            pos++;
        }
        if (digits == 0 || pos >= len || src.charAt(pos) != ';') {
            fatal(hex ? 6 : 7, hex ? "CharRef: invalid hexadecimal value" : "CharRef: invalid decimal value", pos);
            v = 0;
        } else {
            pos++;
        }
        if (!isXmlChar((int) v) || v >= 0xD800 && v <= 0xDFFF) {
            fatal(LibxmlError.INVALID_CHAR, "xmlParseCharRef: invalid xmlChar value " + v, pos);
            return;
        }
        sb.appendCodePoint((int) v);
    }

    /** At "<![CDATA[": a CDATA node (or text, with LIBXML_NOCDATA). */
    private void cdata(XmlNode top) {
        int from = pos + 9;
        int end = src.indexOf("]]>", from);
        if (end < 0) {
            pos = len;
            fatal(LibxmlError.CDATA_NOT_FINISHED, "CData section not finished", sink != null ? from : pos);
            return;
        }
        String data = src.substring(from, end);
        if (XmlOptions.has(options, XmlOptions.LIBXML_NOCDATA)) {
            if (text.isEmpty()) {
                textLine = lineOf(pos);
            }
            text.append(data);
        } else {
            flushText();
            XmlNode c = doc.createCdata(data);
            c.line = lineOf(pos);
            top.appendChild(c);
            if (live() && !data.isEmpty()) sink.add(new XmlEvent(XmlEvent.TEXT, null, null, data, null, null, end + 3));
        }
        pos = end + 3;
    }

    /** Turns the pending character data into a text node of the innermost element (unless it is ignorable). */
    private void flushText() {
        if (text.isEmpty()) {
            return;
        }
        emitText();
        XmlNode top = stack[depth - 1];
        String s = text.toString();
        text.setLength(0);
        emitted = 0;
        if (XmlOptions.has(options, XmlOptions.LIBXML_NOBLANKS) && ignorable(top, s)) {
            return;
        }
        XmlNode last = top.lastChild;
        if (last != null && last.type == XmlNode.TEXT) {
            last.value = last.value + s;
            return;
        }
        XmlNode t = doc.createText(s);
        t.line = textLine;
        top.appendChild(t);
    }

    /** libxml2's areBlanks(): blank text before markup, not under xml:space="preserve", not alone, not next to text. */
    private boolean ignorable(XmlNode top, String s) {
        if (preservesSpace(top)) {
            return false;
        }
        for (int i = 0; i < s.length(); i++) {
            if (!XmlInput.isBlank(s.charAt(i))) {
                return false;
            }
        }
        if (pos >= len || src.charAt(pos) != '<') {
            return false;
        }
        if (top.firstChild == null && pos + 1 < len && src.charAt(pos + 1) == '/') {
            return false;
        }
        XmlNode last = top.lastChild;
        if (last != null && last.type == XmlNode.TEXT) {
            return false;
        }
        return top.firstChild == null || top.firstChild.type != XmlNode.TEXT;
    }

    private boolean preservesSpace(XmlNode top) {
        for (int i = depth - 1; i >= 0; i--) {
            XmlNode el = stack[i];
            if (el.type != XmlNode.ELEMENT) {
                continue;
            }
            String sp = el.attributeValue("xml:space");
            if (sp == null && doctype != null) {
                sp = doctype.defaultAttributeValue(el.name, "xml:space");
            }
            if (sp != null) {
                return "preserve".equals(sp);
            }
        }
        for (XmlNode p = top != null ? top.parent : null; p != null; p = p.parent) {
            if (p.type == XmlNode.ELEMENT) {
                String sp = p.attributeValue("xml:space");
                if (sp != null) {
                    return "preserve".equals(sp);
                }
            }
        }
        return false;
    }
}
