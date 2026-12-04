package pl.codeloom.php.core.xml;

import java.util.Arrays;

/**
 * The pure-Java XML 1.0 parser behind {@link JavaXmlBackend}: one instance per parse (all state is local to it), a
 * single forward pass over the decoded text that builds the shared {@link XmlDoc} graph directly (no intermediate
 * DOM, no SAX objects) with an explicit element stack (no recursion, so deep documents cannot overflow the Java
 * stack; libxml2's 256-level limit, 2048 with LIBXML_PARSEHUGE, is enforced like libxml2 does).
 *
 * <p>Diagnostics follow libxml2 2.9.14 as PHP 8.5.13 shows them: code, message, line and column (the 1-based
 * position of libxml2's cursor when it raises the error), including the common follow-up errors (e.g. a bad
 * attribute gives 39/38, then 65 "attributes construct error", then 73 "Couldn't find end of Start Tag", then 5
 * "Extra content at the end of the document" at document level). A fatal error makes the document not well-formed
 * (null result unless LIBXML_RECOVER) but parsing continues as libxml2's does; some errors halt it.
 *
 * <p>TODO(XML-2): xml:space, attribute-value normalization for DTD-declared non-CDATA types, entity replacement texts
 * containing markup, parameter entities, external subsets / entities through {@link LibxmlState#externalEntityLoader},
 * LIBXML_NSCLEAN, LIBXML_XINCLUDE, the remaining follow-up error cascades.
 */
final class JavaXmlParser {
    private static final int MAX_DEPTH = 256;
    private static final int MAX_DEPTH_HUGE = 2048;

    private final String src;
    private final int len;
    private final int options;
    private final LibxmlState state;
    private final String file;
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

    private JavaXmlParser(String src, int options, LibxmlState state, String file) {
        this.src = src;
        this.len = src.length();
        this.options = options;
        this.state = state;
        this.file = file;
    }

    /** Parses {@code source}; see {@link XmlBackend#parseXml}. */
    static XmlDoc parse(byte[] source, int options, LibxmlState state, String uri) {
        String file = uri == null ? "" : uri;
        XmlInput.Decoded in = XmlInput.decode(source, file);
        if (in.text() == null) {
            report(state, options, in.error());
            return null;
        }
        return new JavaXmlParser(in.text(), options, state, file).run(uri);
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
        if (e.level() == XmlOptions.LIBXML_ERR_WARNING ? XmlOptions.has(options, XmlOptions.LIBXML_NOWARNING)
                : XmlOptions.has(options, XmlOptions.LIBXML_NOERROR)) {
            return;
        }
        state.report(e);
    }

    private void diagnose(int level, int code, String message, int at) {
        int line = lineOf(at);
        int column = at - lcLineStart + 1;
        report(state, options, new LibxmlError(level, code, column, message + "\n", file, line));
    }

    private void fatal(int code, String message, int at) {
        wellFormed = false;
        diagnose(XmlOptions.LIBXML_ERR_FATAL, code, message, at);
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
        String version = null;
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
                }
            } else if (at("<?")) {
                XmlNode p = parsePi();
                if (p != null) {
                    doc.appendChild(p);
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
            halted = true;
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
        } else if (at("SYSTEM")) {
            pos += 6;
            skipBlanks();
            systemId = quoted();
        }
        doctype = doc.createDoctype(name, publicId, systemId);
        doctype.line = line;
        skipBlanks();
        if (pos < len && src.charAt(pos) == '[') {
            pos++;
            parseInternalSubset();
            skipBlanks();
        }
        if (pos < len && src.charAt(pos) == '>') {
            pos++;
            doc.appendChild(doctype);
        } else {
            fatal(61, "DOCTYPE improperly terminated", pos);
            halted = true;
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

    /** Markup declarations up to ']': kept normalized for the serializer; internal general entities recorded. */
    private void parseInternalSubset() {
        while (pos < len && !halted) {
            skipBlanks();
            if (pos >= len) {
                break;
            }
            char c = src.charAt(pos);
            if (c == ']') {
                pos++;
                return;
            }
            if (at("<!--")) {
                int end = src.indexOf("-->", pos + 4);
                int stop = end < 0 ? len : end + 3;
                doctype.declarations.add(src.substring(pos, stop));
                pos = stop;
            } else if (c == '<' || c == '%') {
                int end = c == '%' ? src.indexOf(';', pos) + 1 : declarationEnd(pos);
                if (end <= pos) {
                    break;
                }
                String decl = normalizeDeclaration(src.substring(pos, end));
                if (c == '<') {
                    doctype.declarations.add(decl);
                    recordEntity(decl);
                }
                pos = end;
            } else {
                break;
            }
        }
        fatal(83, "xmlParseInternalSubset: error detected in Markup declaration", pos);
        halted = true;
    }

    /** One past the '>' closing the declaration at from (quotes respected), or -1. */
    private int declarationEnd(int from) {
        char quote = 0;
        for (int i = from + 1; i < len; i++) {
            char c = src.charAt(i);
            if (quote != 0) {
                if (c == quote) {
                    quote = 0;
                }
            } else if (c == '"' || c == '\'') {
                quote = c;
            } else if (c == '>') {
                return i + 1;
            }
        }
        return -1;
    }

    /** Whitespace runs outside quotes collapse to one space; none before the closing '>'. */
    private static String normalizeDeclaration(String d) {
        StringBuilder sb = new StringBuilder(d.length());
        char quote = 0;
        boolean blank = false;
        for (int i = 0; i < d.length(); i++) {
            char c = d.charAt(i);
            if (quote == 0 && XmlInput.isBlank(c)) {
                blank = true;
                continue;
            }
            if (blank && !(quote == 0 && c == '>')) {
                sb.append(' ');
            }
            blank = false;
            if (quote != 0 && c == quote) {
                quote = 0;
            } else if (quote == 0 && (c == '"' || c == '\'')) {
                quote = c;
            }
            sb.append(c);
        }
        return sb.toString();
    }

    private void recordEntity(String decl) {
        if (!decl.startsWith("<!ENTITY ") || decl.startsWith("<!ENTITY % ")) {
            return;
        }
        int nameEnd = decl.indexOf(' ', 9);
        if (nameEnd < 0) {
            return;
        }
        String name = decl.substring(9, nameEnd);
        int q = nameEnd + 1;
        if (q < decl.length() && (decl.charAt(q) == '"' || decl.charAt(q) == '\'')) {
            int close = decl.indexOf(decl.charAt(q), q + 1);
            if (close > q && !doctype.entities.containsKey(name)) {
                doctype.entities.put(name, resolveCharRefs(decl.substring(q + 1, close)));
            }
        } else if (!doctype.externalEntities.contains(name)) {
            doctype.externalEntities.add(name);
        }
    }

    private static String resolveCharRefs(String v) {
        if (v.indexOf("&#") < 0) {
            return v;
        }
        StringBuilder sb = new StringBuilder(v.length());
        for (int i = 0; i < v.length(); i++) {
            int semi = v.startsWith("&#", i) ? v.indexOf(';', i) : -1;
            if (semi > i + 2) {
                boolean hex = v.charAt(i + 2) == 'x';
                try {
                    sb.appendCodePoint(Integer.parseInt(v.substring(i + (hex ? 3 : 2), semi), hex ? 16 : 10));
                    i = semi;
                    continue;
                } catch (IllegalArgumentException e) {
                    // not a character reference: keep it literally
                }
            }
            sb.append(v.charAt(i));
        }
        return sb.toString();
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
        if (!selfClosed) {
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
            }
        } else if (at("<?")) {
            XmlNode p = parsePi();
            if (p != null) {
                top.appendChild(p);
            }
        } else {
            if (depth > maxDepth) {
                fatal(1, "Excessive depth in document: " + MAX_DEPTH + " use XML_PARSE_HUGE option", pos);
                halted = true;
                return;
            }
            int line = lineOf(pos);
            XmlNode e = parseStartTag(top);
            if (e != null) {
                top.appendChild(e);
                if (!selfClosed) {
                    push(e, line);
                }
            }
        }
    }

    private void endTag() {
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
        }
        stack[--depth] = null;
    }

    /**
     * At '<' + name: the element with its attributes and namespace bindings (unattached; parent is where its
     * prefixes resolve), or null after an error (pos where libxml2's cursor stops). Sets {@link #selfClosed}.
     */
    private XmlNode parseStartTag(XmlNode parent) {
        int line = lineOf(pos);
        pos++;
        String qname = parseName();
        if (qname == null) {
            fatal(LibxmlError.NAME_REQUIRED, "StartTag: invalid element name", pos);
            return null;
        }
        XmlNode e = doc.createElement(qname);
        e.line = line;
        skipBlanks();
        // xmlParseStartTag2: attribute, then either the end of the tag or a required blank before the next one
        while (pos < len && !atTagEnd()) {
            attribute(e);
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
        // libxml2 resolves prefixes before consuming '>' or "/>" (the reported column is theirs)
        bindNamespaces(e, parent);
        selfClosed = src.charAt(pos) == '/';
        pos += selfClosed ? 2 : 1;
        return e;
    }

    private boolean atTagEnd() {
        char c = src.charAt(pos);
        return c == '>' || c == '/' && pos + 1 < len && src.charAt(pos + 1) == '>';
    }

    /** One attribute (or xmlns declaration) onto e; false after an error. */
    private boolean attribute(XmlNode e) {
        String name = parseName();
        if (name == null) {
            fatal(LibxmlError.NAME_REQUIRED, "error parsing attribute name", pos);
            return false;
        }
        skipBlanks();
        if (pos >= len || src.charAt(pos) != '=') {
            fatal(41, "Specification mandates value for attribute " + name, pos);
            return false;
        }
        pos++;
        skipBlanks();
        String value = attributeValue();
        if (value == null) {
            return false;
        }
        if (name.equals("xmlns")) {
            e.declareNamespace(null, value);
        } else if (name.startsWith("xmlns:")) {
            e.declareNamespace(name.substring(6), value);
        } else if (e.attribute(name) != null) {
            fatal(LibxmlError.ATTRIBUTE_REDEFINED, "Attribute " + name + " redefined", pos);
        } else {
            e.addAttribute(doc.createAttribute(name, value));
        }
        return true;
    }

    /** A quoted attribute value, normalized (blanks to spaces, references expanded); null after an error. */
    private String attributeValue() {
        if (pos >= len || src.charAt(pos) != '"' && src.charAt(pos) != '\'') {
            fatal(LibxmlError.ATTRIBUTE_NOT_STARTED, "AttValue: \" or ' expected", pos);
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

    private void charData() {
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
                fatal(LibxmlError.INVALID_CHAR, "PCDATA invalid Char value " + (int) c, pos);
                pos++;
                continue;
            }
            text.append(c);
            pos++;
        }
    }

    /** At '&' in content: a character / predefined reference joins the text; a declared entity may become a node. */
    private void reference() {
        if (text.isEmpty()) {
            textLine = lineOf(pos);
        }
        if (pos + 1 < len && src.charAt(pos + 1) != '#') {
            int save = pos;
            pos++;
            String name = parseName();
            pos = save;
            if (name != null && doctype != null && doctype.entities.containsKey(name)
                    && !XmlOptions.has(options, XmlOptions.LIBXML_NOENT) && src.startsWith(";", save + 1 + name.length())) {
                flushText();
                XmlNode ref = doc.createEntityReference(name);
                ref.value = doctype.entities.get(name);
                ref.line = lineOf(pos);
                stack[depth - 1].appendChild(ref);
                pos = save + name.length() + 2;
                return;
            }
        }
        expandReference(text, false);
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
            fatal(LibxmlError.CDATA_NOT_FINISHED, "CData section not finished", pos);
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
        }
        pos = end + 3;
    }

    /** Turns the pending character data into a text node of the innermost element (unless it is ignorable). */
    private void flushText() {
        if (text.isEmpty()) {
            return;
        }
        XmlNode top = stack[depth - 1];
        String s = text.toString();
        text.setLength(0);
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

    /** libxml2's areBlanks() without a DTD: blank text before markup, not alone in an element, not next to text. */
    private boolean ignorable(XmlNode top, String s) {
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
}
