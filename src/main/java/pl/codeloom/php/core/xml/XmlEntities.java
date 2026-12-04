package pl.codeloom.php.core.xml;

import java.util.ArrayList;
import java.util.List;

/**
 * Shared implementation of libxml2's {@code xmlStringGetNodeList}: turns the string value passed to
 * {@code DOMDocument::createElement($n, $value)}, {@code createElementNS}, {@code DOMNode::$nodeValue = $v} and
 * {@code SimpleXMLElement::addChild($n, $value)} into child {@link XmlNode}s.
 *
 * <p>Semantics verified against PHP 8.5.13 (libxml2 2.9.14):
 * <ul>
 *   <li>Markup characters {@code <} and {@code >} are literal text (never parsed as elements).</li>
 *   <li>Character references ({@code &#65;}, {@code &#x42;}) and the five predefined XML entities ({@code &amp;},
 *       {@code &lt;}, {@code &gt;}, {@code &apos;}, {@code &quot;}) decode directly into adjacent {@code TEXT} nodes.</li>
 *   <li>Any other well-formed {@code &name;} becomes an {@link XmlNode#ENTITY_REF} child node (whether declared in
 *       the DTD or not), splitting surrounding text into separate {@code TEXT} nodes.</li>
 *   <li>A bare {@code &} or unterminated reference raises libxml2 error code 1302
 *       ({@code String.format("unterminated entity reference %15s\n", tail)}) on {@link LibxmlState} and aborts,
 *       producing an empty child list.</li>
 * </ul>
 */
public final class XmlEntities {
    private XmlEntities() {
    }

    /** Appends the decoded text / entity-reference node list of {@code value} onto {@code parent}. */
    public static void appendDecodedValue(XmlDoc doc, LibxmlState state, XmlNode parent, String value) {
        if (value == null || value.isEmpty()) {
            return;
        }
        List<XmlNode> nodes = parseValueNodes(doc, state, value);
        for (XmlNode n : nodes) {
            parent.appendChild(n);
        }
    }

    /** Parses {@code value} as libxml2's {@code xmlStringGetNodeList(doc, value)}. */
    public static List<XmlNode> parseValueNodes(XmlDoc doc, LibxmlState state, String value) {
        if (value == null || value.isEmpty()) {
            return List.of();
        }
        if (value.indexOf('&') < 0) {
            return List.of(createTextNode(doc, value));
        }
        List<XmlNode> out = new ArrayList<>(4);
        StringBuilder text = new StringBuilder(value.length());
        int len = value.length();
        int i = 0;
        while (i < len) {
            char c = value.charAt(i);
            if (c != '&') {
                text.append(c);
                i++;
                continue;
            }
            int ampAt = i;
            if (i + 1 < len && value.charAt(i + 1) == '#') {
                int next = parseCharRef(value, i + 2, text);
                if (next < 0) {
                    reportUnterminated(state, value, ampAt + 1);
                    return List.of();
                }
                i = next;
                continue;
            }
            int nameStart = i + 1;
            int p = nameStart;
            if (p < len && JavaXmlParser.isNameStart(value.charAt(p))) {
                p++;
                while (p < len && JavaXmlParser.isNameChar(value.charAt(p))) {
                    p++;
                }
            }
            if (p == nameStart || p >= len || value.charAt(p) != ';') {
                reportUnterminated(state, value, ampAt + 1);
                return List.of();
            }
            String name = value.substring(nameStart, p);
            i = p + 1;
            String predef = switch (name) {
                case "lt" -> "<";
                case "gt" -> ">";
                case "amp" -> "&";
                case "apos" -> "'";
                case "quot" -> "\"";
                default -> null;
            };
            if (predef != null) {
                text.append(predef);
            } else {
                if (!text.isEmpty()) {
                    out.add(createTextNode(doc, text.toString()));
                    text.setLength(0);
                }
                XmlNode ref = createEntityRefNode(doc, name);
                if (doc != null) {
                    populateEntityChildren(doc, state, ref);
                }
                out.add(ref);
            }
        }
        if (!text.isEmpty()) {
            out.add(createTextNode(doc, text.toString()));
        }
        return out;
    }

    private static XmlNode createTextNode(XmlDoc doc, String value) {
        if (doc != null) {
            return doc.createText(value);
        }
        XmlNode t = new XmlNode(XmlNode.TEXT, null);
        t.value = value;
        return t;
    }

    private static XmlNode createEntityRefNode(XmlDoc doc, String name) {
        if (doc != null) {
            return doc.createEntityReference(name);
        }
        XmlNode r = new XmlNode(XmlNode.ENTITY_REF, null);
        r.name = name;
        r.localName = name;
        return r;
    }

    static void populateEntityChildren(XmlDoc doc, LibxmlState state, XmlNode ref) {
        if (ref.value != null && ref.value.indexOf('<') >= 0) {
            JavaXmlParser.parseEntityMarkup(doc, ref, ref.value, state);
        }
    }

    private static int parseCharRef(String s, int pos, StringBuilder out) {
        int len = s.length();
        boolean hex = pos < len && (s.charAt(pos) == 'x' || s.charAt(pos) == 'X');
        if (hex && s.charAt(pos) == 'x') {
            pos++;
        } else if (hex) {
            return -1;
        }
        long v = 0;
        int digits = 0;
        while (pos < len) {
            int d = Character.digit(s.charAt(pos), hex ? 16 : 10);
            if (d < 0) {
                break;
            }
            v = Math.min(v * (hex ? 16 : 10) + d, 0x110000);
            digits++;
            pos++;
        }
        if (digits == 0 || pos >= len || s.charAt(pos) != ';') {
            return -1;
        }
        if (!JavaXmlParser.isXmlChar((int) v) || v >= 0xD800 && v <= 0xDFFF) {
            return -1;
        }
        out.appendCodePoint((int) v);
        return pos + 1;
    }

    private static void reportUnterminated(LibxmlState state, String s, int afterAmp) {
        if (state == null) {
            return;
        }
        String tail = s.substring(afterAmp, Math.min(s.length(), afterAmp + 15));
        String msg = String.format("unterminated entity reference %15s\n", tail);
        state.report(new LibxmlError(XmlOptions.LIBXML_ERR_ERROR, 1302, 0, msg, "", 0));
    }
}
