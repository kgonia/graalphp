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
 * <p>TODO(XML-2): saveHTML / HTML documents (libxml2's HTMLtree), LIBXML_NOEMPTYTAG on HTML void elements,
 * C14N, and non-UTF-8 output encodings writing unmappable characters as character references.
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
            out.append("<!DOCTYPE ").append(d.name);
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
