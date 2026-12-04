package pl.codeloom.php.core.xml;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CharsetEncoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;

/**
 * Writes the shared graph back as libxml2 2.9.14 does for PHP (byte-exact against PHP 8.5.13):
 * <ul>
 *   <li>document dump ({@code DOMDocument::saveXML()}, {@code SimpleXMLElement::asXML()} on the root): the XML
 *       declaration ({@code <?xml version="1.0" encoding="..." standalone="..."?>}, unless LIBXML_NOXMLDECL), then
 *       every top-level node followed by a newline;</li>
 *   <li>node dump ({@code saveXML($node)}, {@code asXML()} below the root): the node alone, no trailing newline.</li>
 * </ul>
 * Escaping: text {@code < > &} and CR as {@code &#xD;}; attribute values additionally {@code "}, TAB, LF, CR as
 * {@code &#9; &#10; &#13;}; CDATA containing {@code ]]>} is split. Without a declared encoding, non-ASCII characters
 * become {@code &#xHH;} in attribute values, and in text too for a document dump (libxml2's node dump writes text as
 * raw UTF-8). Namespace declarations precede attributes. {@code formatOutput} indents by two spaces any element whose
 * children include no text, CDATA or entity reference.
 *
 * <p>HTML mode ({@link #serializeHtml}, {@code DOMDocument::saveHTML}) follows libxml2's {@code HTMLtree.c}: void
 * elements without {@code /}, boolean attributes minimized, raw {@code script}/{@code style} text, URI escaping of
 * {@code href}/{@code src}/{@code action}/{@code a name}, and {@code formatOutput} newlines by element kind; the
 * output is ASCII with HTML entities / decimal references unless a {@code <meta http-equiv=Content-Type>} announces
 * an encoding.
 *
 * <p>TODO(XML-2c): C14N, and non-UTF-8 XML output encodings writing unmappable characters as character references.
 */
public final class XmlSerializer {
    private XmlSerializer() {
    }

    /** See {@link XmlBackend#serialize}. */
    public static byte[] serialize(XmlDoc doc, XmlNode node, int saveOptions, boolean format) {
        StringBuilder out = new StringBuilder(256);
        boolean asciiOnly = doc.encoding == null;
        if (node == null || node == doc) {
            Writer w = new Writer(out, saveOptions, asciiOnly, asciiOnly);
            if (!XmlOptions.has(saveOptions, XmlOptions.LIBXML_NOXMLDECL)) {
                out.append("<?xml version=\"").append(doc.version).append('"');
                if (doc.encoding != null) {
                    out.append(" encoding=\"").append(doc.encoding).append('"');
                }
                if (doc.standalone >= 0) {
                    out.append(doc.standalone == 1 ? " standalone=\"yes\"" : " standalone=\"no\"");
                }
                out.append("?>\n");
            }
            for (XmlNode c = doc.firstChild; c != null; c = c.next) {
                w.node(c, 0, format);
                out.append('\n');
            }
        } else {
            new Writer(out, saveOptions, false, asciiOnly).node(node, 0, format);
        }
        return encode(out, doc.encoding);
    }

    // ---------------------------------------------------------------- HTML mode (HTMLtree.c)

    /**
     * {@code DOMDocument::saveHTML()} ({@code node} null: htmlDocDumpMemoryFormat) and {@code saveHTML($node)}
     * (htmlNodeDumpFormatOutput): libxml2's HTML serializer over the graph. The whole-document dump is written in
     * the encoding a Content-Type meta announces (UTF-8 raw, or converted with unmappable characters as {@code
     * &#N;}); without one it is ASCII with the HTML 4 entity names ({@code &eacute;}) and decimal references. A node
     * dump (even of the document node itself) has no output encoder: raw UTF-8.
     */
    public static byte[] serializeHtml(XmlDoc doc, XmlNode node, boolean format) {
        StringBuilder out = new StringBuilder(256);
        if (node != null) {
            HtmlWriter w = new HtmlWriter(out, doc, format);
            if (node.type == XmlNode.FRAGMENT) {
                for (XmlNode c = node.firstChild; c != null; c = c.next) {
                    w.dump(c);
                }
            } else {
                w.dump(node);
            }
            return out.toString().getBytes(StandardCharsets.UTF_8);
        }
        new HtmlWriter(out, doc, format).dump(doc);
        return encodeHtml(out, metaEncoding(doc));
    }

    /** htmlGetMetaEncoding: the charset a {@code http-equiv=Content-Type} meta announces, or null. */
    static String metaEncoding(XmlDoc doc) {
        XmlNode cur = doc.firstChild;
        while (cur != null) {
            if (cur.type == XmlNode.ELEMENT && cur.name != null) {
                if (cur.name.equals("html") || cur.name.equals("head") || cur.name.equals("meta")) {
                    break;
                }
            }
            cur = cur.next;
        }
        if (cur == null) {
            return null;
        }
        if (cur.name.equals("html")) {
            cur = cur.firstChild;
            while (cur != null) {
                if (cur.type == XmlNode.ELEMENT && cur.name != null
                        && (cur.name.equals("head") || cur.name.equals("meta"))) {
                    break;
                }
                cur = cur.next;
            }
            if (cur == null) {
                return null;
            }
        }
        if (cur.name.equals("head")) {
            cur = cur.firstChild;
        }
        for (; cur != null; cur = cur.next) {
            if (cur.type != XmlNode.ELEMENT || cur.name == null || !cur.name.equals("meta")) {
                continue;
            }
            boolean http = false;
            String content = null;
            for (XmlNode a = cur.firstAttr; a != null; a = a.next) {
                if (a.value == null) {
                    continue;
                }
                if (a.name.equalsIgnoreCase("http-equiv") && a.value.equalsIgnoreCase("Content-Type")) {
                    http = true;
                } else if (a.name.equalsIgnoreCase("content")) {
                    content = a.value;
                }
                if (http && content != null) {
                    return charsetOf(content);
                }
            }
        }
        return null;
    }

    private static String charsetOf(String content) {
        int at = content.indexOf("charset=");
        if (at < 0) {
            at = content.indexOf("Charset=");
        }
        if (at < 0) {
            at = content.indexOf("CHARSET=");
        }
        int start;
        if (at >= 0) {
            start = at + 8;
        } else {
            at = content.indexOf("charset =");
            if (at < 0) {
                at = content.indexOf("Charset =");
            }
            if (at < 0) {
                at = content.indexOf("CHARSET =");
            }
            if (at < 0) {
                return null;
            }
            start = at + 9;
        }
        while (start < content.length() && (content.charAt(start) == ' ' || content.charAt(start) == '\t')) {
            start++;
        }
        return content.substring(start);
    }

    private static byte[] encodeHtml(StringBuilder out, String encoding) {
        if (encoding != null) {
            if (XmlInput.isUtf8(encoding)) {
                return out.toString().getBytes(StandardCharsets.UTF_8);
            }
            Charset cs;
            try {
                cs = Charset.forName(encoding);
            } catch (IllegalArgumentException e) {
                return out.toString().getBytes(StandardCharsets.UTF_8);
            }
            CharsetEncoder enc = cs.newEncoder();
            StringBuilder ascii = new StringBuilder(out.length() + 16);
            for (int i = 0; i < out.length(); i++) {
                int cp = out.codePointAt(i);
                if (Character.charCount(cp) == 2) {
                    i++;
                }
                if (cp < 0x80 || enc.canEncode(new String(Character.toChars(cp)))) {
                    ascii.appendCodePoint(cp);
                } else {
                    ascii.append("&#").append(cp).append(';');
                }
            }
            return ascii.toString().getBytes(cs);
        }
        StringBuilder ascii = new StringBuilder(out.length() + 16);
        for (int i = 0; i < out.length(); i++) {
            int cp = out.codePointAt(i);
            if (Character.charCount(cp) == 2) {
                i++;
            }
            if (cp < 0x80) {
                ascii.append((char) cp);
            } else {
                String name = HtmlElements.entityName(cp);
                if (name == null) {
                    ascii.append("&#").append(cp).append(';');
                } else {
                    ascii.append('&').append(name).append(';');
                }
            }
        }
        return ascii.toString().getBytes(StandardCharsets.US_ASCII);
    }

    /** HTMLtree.c's htmlNodeDumpFormatOutput, iterative as libxml2 2.9.14 has it. */
    private static final class HtmlWriter {
        private final StringBuilder out;
        private final XmlDoc doc;
        private final boolean format;

        HtmlWriter(StringBuilder out, XmlDoc doc, boolean format) {
            this.out = out;
            this.doc = doc;
            this.format = format;
        }

        private static boolean blockElement(HtmlElements.Info info) {
            return info != null && info.inline() == 0;
        }

        private static boolean notPre(XmlNode n) {
            return n.name != null && n.name.charAt(0) != 'p';
        }

        private static boolean textual(XmlNode n) {
            return n.type == XmlNode.TEXT || n.type == XmlNode.ENTITY_REF;
        }

        void dump(XmlNode root) {
            XmlNode cur = root;
            XmlNode parent = cur.parent;
            while (true) {
                switch (cur.type) {
                    case XmlNode.HTML_DOCUMENT, XmlNode.DOCUMENT -> {
                        XmlDoctype dtd = ((XmlDoc) cur).doctype();
                        if (dtd != null) {
                            dtd(dtd);
                        }
                        if (cur.firstChild != null) {
                            parent = cur;
                            cur = cur.firstChild;
                            continue;
                        }
                        out.append('\n');
                    }
                    case XmlNode.ELEMENT -> {
                        HtmlElements.Info info = cur.ns == null ? HtmlElements.tag(cur.name) : null;
                        out.append('<');
                        prefix(cur);
                        out.append(cur.name);
                        for (XmlNamespace d = cur.nsDefs; d != null; d = d.next) {
                            out.append(' ').append(d.attributeName()).append('=');
                            quoted(d.uri);
                        }
                        for (XmlNode a = cur.firstAttr; a != null; a = a.next) {
                            attribute(a);
                        }
                        if (info != null && info.empty()) {
                            out.append('>');
                        } else if (cur.firstChild == null) {
                            if (info != null && info.saveEndTag() != 0 && !cur.name.equals("html")
                                    && !cur.name.equals("body")) {
                                out.append('>');
                            } else {
                                out.append("></");
                                prefix(cur);
                                out.append(cur.name).append('>');
                            }
                        } else {
                            out.append('>');
                            if (format && blockElement(info) && !textual(cur.firstChild)
                                    && cur.firstChild != cur.lastChild && notPre(cur)) {
                                out.append('\n');
                            }
                            parent = cur;
                            cur = cur.firstChild;
                            continue;
                        }
                        if (format && cur.next != null && blockElement(info)) {
                            if (!textual(cur.next) && parent != null && notPre(parent)) {
                                out.append('\n');
                            }
                        }
                    }
                    case XmlNode.ATTRIBUTE -> attribute(cur);
                    case XmlNode.TEXT -> {
                        if (cur.value != null) {
                            boolean raw = parent != null && parent.name != null
                                    && (parent.name.equalsIgnoreCase("script") || parent.name.equalsIgnoreCase("style"));
                            out.append(raw ? cur.value : encodeEntities(cur.value, false));
                        }
                    }
                    case XmlNode.COMMENT -> {
                        if (cur.value != null) {
                            out.append("<!--").append(cur.value).append("-->");
                        }
                    }
                    case XmlNode.PI -> {
                        if (cur.name != null) {
                            out.append("<?").append(cur.name);
                            if (cur.value != null) {
                                out.append(' ').append(cur.value);
                            }
                            out.append('>');
                        }
                    }
                    case XmlNode.ENTITY_REF -> out.append('&').append(cur.name).append(';');
                    case XmlNode.CDATA -> {
                        if (cur.value != null) {
                            out.append(cur.value);
                        }
                    }
                    default -> {
                        // DOCTYPE and fragments produce nothing here
                    }
                }
                while (true) {
                    if (cur == root) {
                        return;
                    }
                    if (cur.next != null) {
                        cur = cur.next;
                        break;
                    }
                    cur = parent;
                    parent = cur.parent;
                    if (cur.type == XmlNode.HTML_DOCUMENT || cur.type == XmlNode.DOCUMENT) {
                        out.append('\n');
                    } else {
                        HtmlElements.Info info = format && cur.ns == null ? HtmlElements.tag(cur.name) : null;
                        if (format && blockElement(info) && !textual(cur.lastChild)
                                && cur.firstChild != cur.lastChild && notPre(cur)) {
                            out.append('\n');
                        }
                        out.append("</");
                        prefix(cur);
                        out.append(cur.name).append('>');
                        if (format && blockElement(info) && cur.next != null) {
                            if (!textual(cur.next) && parent != null && notPre(parent)) {
                                out.append('\n');
                            }
                        }
                    }
                }
            }
        }

        private void prefix(XmlNode n) {
            if (n.ns != null && n.ns.prefix != null) {
                out.append(n.ns.prefix).append(':');
            }
        }

        /** htmlDtdDumpOutput. */
        private void dtd(XmlDoctype d) {
            out.append("<!DOCTYPE ").append(d.name == null ? "" : d.name);
            if (d.publicId != null) {
                out.append(" PUBLIC ");
                quoted(d.publicId);
                if (d.systemId != null) {
                    out.append(' ');
                    quoted(d.systemId);
                }
            } else if (d.systemId != null && !d.systemId.equals("about:legacy-compat")) {
                out.append(" SYSTEM ");
                quoted(d.systemId);
            }
            out.append(">\n");
        }

        /** xmlBufWriteQuotedString. */
        private void quoted(String s) {
            if (s.indexOf('"') >= 0) {
                if (s.indexOf('\'') >= 0) {
                    out.append('"').append(s.replace("\"", "&quot;")).append('"');
                } else {
                    out.append('\'').append(s).append('\'');
                }
            } else {
                out.append('"').append(s).append('"');
            }
        }

        /** htmlAttrDumpOutput. */
        private void attribute(XmlNode a) {
            out.append(' ');
            prefix(a);
            out.append(a.name);
            if (a.value == null || HtmlElements.isBooleanAttr(a.name)) {
                return;
            }
            String value = encodeEntities(a.value, true);
            out.append('=');
            XmlNode p = a.parent;
            if (a.ns == null && p != null && p.ns == null
                    && (a.name.equalsIgnoreCase("href") || a.name.equalsIgnoreCase("action")
                    || a.name.equalsIgnoreCase("src")
                    || a.name.equalsIgnoreCase("name") && p.name != null && p.name.equalsIgnoreCase("a"))) {
                int s = 0;
                while (s < value.length() && value.charAt(s) <= ' ' && XmlInput.isBlank(value.charAt(s))) {
                    s++;
                }
                quoted(uriEscape(value.substring(s)));
            } else {
                quoted(value);
            }
        }

        /** xmlURIEscapeStr(str, "@/:=?;#%&,+<>"). */
        private static String uriEscape(String s) {
            StringBuilder sb = new StringBuilder(s.length() + 8);
            for (byte b : s.getBytes(StandardCharsets.UTF_8)) {
                int c = b & 0xFF;
                boolean keep = c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9'
                        || "-_.!~*'()@/:=?;#%&,+<>".indexOf(c) >= 0 && c < 0x80;
                if (keep) {
                    sb.append((char) c);
                } else {
                    sb.append('%').append(Character.toUpperCase(Character.forDigit(c >> 4, 16)))
                            .append(Character.toUpperCase(Character.forDigit(c & 15, 16)));
                }
            }
            return sb.toString();
        }

        /** xmlEncodeEntitiesInternal(doc, s, attr). */
        private String encodeEntities(String s, boolean attr) {
            boolean html = doc.isHtml();
            boolean hasEncoding = doc.encoding != null;
            StringBuilder sb = new StringBuilder(s.length() + 16);
            int i = 0;
            while (i < s.length()) {
                int cp = s.codePointAt(i);
                int n = Character.charCount(cp);
                if (cp == '<') {
                    int close = html && attr && s.startsWith("<!--", i) ? s.indexOf("-->", i) : -1;
                    if (close >= 0) {
                        sb.append(s, i, close + 3);
                        i = close + 3;
                        continue;
                    }
                    sb.append("&lt;");
                } else if (cp == '>') {
                    sb.append("&gt;");
                } else if (cp == '&') {
                    int close = html && attr && i + 1 < s.length() && s.charAt(i + 1) == '{' ? s.indexOf('}', i) : -1;
                    if (close >= 0) {
                        sb.append(s, i, close + 1);
                        i = close + 1;
                        continue;
                    }
                    sb.append("&amp;");
                } else if (cp >= 0x20 && cp < 0x80 || cp == '\n' || cp == '\t' || html && cp == '\r') {
                    sb.append((char) cp);
                } else if (cp >= 0x80) {
                    if (hasEncoding || html) {
                        sb.appendCodePoint(cp);
                    } else {
                        sb.append("&#x").append(Integer.toHexString(cp).toUpperCase(java.util.Locale.ROOT)).append(';');
                    }
                } else if (cp == '\r') {
                    sb.append("&#13;");
                }
                i += n;
            }
            return sb.toString();
        }
    }

    private static byte[] encode(StringBuilder out, String encoding) {
        if (encoding == null || XmlInput.isUtf8(encoding)) {
            return out.toString().getBytes(StandardCharsets.UTF_8);
        }
        try {
            CharsetEncoder enc = Charset.forName(encoding).newEncoder()
                    .onUnmappableCharacter(CodingErrorAction.REPORT).onMalformedInput(CodingErrorAction.REPORT);
            ByteBuffer bb = enc.encode(CharBuffer.wrap(out));
            byte[] b = new byte[bb.remaining()];
            bb.get(b);
            return b;
        } catch (IllegalArgumentException | CharacterCodingException e) {
            // TODO(XML-2): libxml2 writes unmappable characters as &#N; and reports unknown encodings
            return out.toString().getBytes(StandardCharsets.UTF_8);
        }
    }

    /** One dump's settings and buffer. */
    private static final class Writer {
        private final StringBuilder out;
        private final boolean noEmpty;
        private final boolean asciiText;
        private final boolean asciiAttr;

        Writer(StringBuilder out, int saveOptions, boolean asciiText, boolean asciiAttr) {
            this.out = out;
            this.noEmpty = XmlOptions.has(saveOptions, XmlOptions.LIBXML_NOEMPTYTAG);
            this.asciiText = asciiText;
            this.asciiAttr = asciiAttr;
        }

        void node(XmlNode n, int level, boolean format) {
            switch (n.type) {
                case XmlNode.ELEMENT -> element(n, level, format);
                case XmlNode.TEXT -> text(n.value);
                case XmlNode.CDATA -> cdata(n.value);
                case XmlNode.COMMENT -> out.append("<!--").append(n.value).append("-->");
                case XmlNode.PI -> {
                    out.append("<?").append(n.name);
                    if (n.value != null && !n.value.isEmpty()) {
                        out.append(' ').append(n.value);
                    }
                    out.append("?>");
                }
                case XmlNode.ENTITY_REF -> out.append('&').append(n.name).append(';');
                case XmlNode.ATTRIBUTE -> attribute(n.name, n.value);
                case XmlNode.DOCTYPE -> doctype((XmlDoctype) n);
                case XmlNode.DOCUMENT, XmlNode.HTML_DOCUMENT, XmlNode.FRAGMENT -> {
                    for (XmlNode c = n.firstChild; c != null; c = c.next) {
                        node(c, level, format);
                    }
                }
                default -> throw new IllegalStateException("unknown XML node type " + n.type);
            }
        }

        private void element(XmlNode e, int level, boolean format) {
            out.append('<').append(e.name);
            for (XmlNamespace d = e.nsDefs; d != null; d = d.next) {
                attribute(d.attributeName(), d.uri);
            }
            for (XmlNode a = e.firstAttr; a != null; a = a.next) {
                attribute(a.name, a.value);
            }
            if (e.firstChild == null) {
                if (noEmpty) {
                    out.append("></").append(e.name).append('>');
                } else {
                    out.append("/>");
                }
                return;
            }
            out.append('>');
            boolean indent = format;
            for (XmlNode c = e.firstChild; indent && c != null; c = c.next) {
                if (c.type == XmlNode.TEXT || c.type == XmlNode.CDATA || c.type == XmlNode.ENTITY_REF) {
                    indent = false;
                }
            }
            if (indent) {
                out.append('\n');
            }
            for (XmlNode c = e.firstChild; c != null; c = c.next) {
                if (indent) {
                    spaces(level + 1);
                }
                node(c, level + 1, indent);
                if (indent) {
                    out.append('\n');
                }
            }
            if (indent) {
                spaces(level);
            }
            out.append("</").append(e.name).append('>');
        }

        private void spaces(int level) {
            for (int i = 0; i < level; i++) {
                out.append("  ");
            }
        }

        private void attribute(String name, String value) {
            out.append(' ').append(name).append("=\"");
            String v = value == null ? "" : value;
            for (int i = 0; i < v.length(); i++) {
                char c = v.charAt(i);
                switch (c) {
                    case '<' -> out.append("&lt;");
                    case '>' -> out.append("&gt;");
                    case '&' -> out.append("&amp;");
                    case '"' -> out.append("&quot;");
                    case '\t' -> out.append("&#9;");
                    case '\n' -> out.append("&#10;");
                    case '\r' -> out.append("&#13;");
                    default -> i = nonAscii(v, i, asciiAttr);
                }
            }
            out.append('"');
        }

        private void text(String v) {
            for (int i = 0; i < v.length(); i++) {
                char c = v.charAt(i);
                switch (c) {
                    case '<' -> out.append("&lt;");
                    case '>' -> out.append("&gt;");
                    case '&' -> out.append("&amp;");
                    case '\r' -> out.append("&#xD;");
                    default -> i = nonAscii(v, i, asciiText);
                }
            }
        }

        /** Appends the character at i (a char reference when escaping non-ASCII); returns the last index used. */
        private int nonAscii(String v, int i, boolean escape) {
            char c = v.charAt(i);
            if (c < 0x80 || !escape) {
                out.append(c);
                return i;
            }
            int cp = v.codePointAt(i);
            out.append("&#x").append(Integer.toHexString(cp).toUpperCase(java.util.Locale.ROOT)).append(';');
            return i + Character.charCount(cp) - 1;
        }

        private void cdata(String v) {
            out.append("<![CDATA[");
            int from = 0;
            int at;
            while ((at = v.indexOf("]]>", from)) >= 0) {
                out.append(v, from, at + 2).append("]]><![CDATA[");
                from = at + 2;
            }
            out.append(v, from, v.length()).append("]]>");
        }

        private void doctype(XmlDoctype d) {
            out.append("<!DOCTYPE ").append(d.name == null ? "" : d.name);
            if (d.publicId != null) {
                out.append(" PUBLIC \"").append(d.publicId).append('"');
                if (d.systemId != null) {
                    out.append(" \"").append(d.systemId).append('"');
                }
            } else if (d.systemId != null) {
                out.append(" SYSTEM \"").append(d.systemId).append('"');
            }
            if (!d.declarations.isEmpty()) {
                out.append(" [\n");
                for (String decl : d.declarations) {
                    out.append(decl).append('\n');
                }
                out.append(']');
            }
            out.append('>');
        }
    }
}
