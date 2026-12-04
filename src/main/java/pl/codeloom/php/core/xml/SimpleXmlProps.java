package pl.codeloom.php.core.xml;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Builds php-src's {@code sxe_get_prop_hash} property-table view for {@code var_dump}, {@code print_r},
 * {@code (array)}, {@code get_object_vars} and {@code json_encode} (including the ubiquitous WordPress / WooCommerce
 * {@code json_decode(json_encode($sxe), true)} idiom).
 *
 * <p>Semantics verified against PHP 8.5.13 (libxml2 2.9.14):
 * <ul>
 *   <li>{@code @attributes} comes first (ordered {@code Map<String, byte[]>} of matching attributes on the resolved
 *       element; omitted when empty or when the reference is {@code $sxe->children()}).</li>
 *   <li>An attribute wrapper ({@code $sxe['a']}) yields {@code [0 => value]}; {@code $sxe->attributes()} yields only
 *       {@code @attributes}.</li>
 *   <li>An element whose sole child is a non-blank {@link XmlNode#TEXT} node yields {@code [0 => text]} (or, for a
 *       named {@code CHILD_LIST} {@code $sxe->c}, {@code [0 => val0, 1 => val1, ...]} across all matching siblings).</li>
 *   <li>Otherwise children are walked in document order: blank/text/CDATA children are skipped; comments (when
 *       unfiltered) map under {@code "comment"}, processing instructions (when unfiltered) map under their target, and
 *       matching child elements become {@link SimpleXmlCore.PropValue.Text} when their first child is a non-blank
 *       {@link XmlNode#TEXT} node (which means unmerged CDATA without {@code LIBXML_NOCDATA} becomes an empty nested
 *       {@link SimpleXmlCore.PropValue.Element}, whereas {@code LIBXML_NOCDATA} merges CDATA into {@code TEXT} and
 *       surfaces its string!). Duplicate sibling names group into a {@link SimpleXmlCore.PropValue.ListValue}.</li>
 * </ul>
 */
final class SimpleXmlProps {
    private SimpleXmlProps() {
    }

    static List<SimpleXmlCore.PropEntry> build(SxeRef ref) {
        if (ref == null || ref.node() == null) {
            return List.of();
        }
        if (ref.kind() == SxeRef.Kind.ATTR_LIST && ref.name() == null) {
            Map<String, byte[]> attrs = collectAttributes(ref.node(), ref.ns(), ref.isPrefix());
            if (attrs.isEmpty()) {
                return List.of();
            }
            return List.of(new SimpleXmlCore.PropEntry("@attributes", new SimpleXmlCore.PropValue.Attrs(attrs)));
        }
        XmlNode node = SimpleXmlCore.firstNode(ref);
        if (node == null) {
            return List.of();
        }
        if (node.type == XmlNode.ATTRIBUTE) {
            byte[] val = XmlStrings.bytes(node.value == null ? "" : node.value);
            return List.of(new SimpleXmlCore.PropEntry(0, new SimpleXmlCore.PropValue.Text(val)));
        }
        if (node.type == XmlNode.ENTITY_REF) {
            if (node.firstChild == null && node.value != null && node.name != null) {
                return List.of(new SimpleXmlCore.PropEntry(
                        node.name, new SimpleXmlCore.PropValue.Text(XmlStrings.bytes(node.value))));
            }
            return List.of();
        }
        if (node.type != XmlNode.ELEMENT) {
            return List.of();
        }
        boolean iterChildAll = ref.kind() == SxeRef.Kind.CHILD_LIST && ref.name() == null;
        List<SimpleXmlCore.PropEntry> out = new ArrayList<>();
        if (!iterChildAll) {
            Map<String, byte[]> attrs = collectAttributes(node, ref.ns(), ref.isPrefix());
            if (!attrs.isEmpty()) {
                out.add(new SimpleXmlCore.PropEntry("@attributes", new SimpleXmlCore.PropValue.Attrs(attrs)));
            }
            if (node.firstChild == null) {
                return List.copyOf(out);
            }
            if (node.firstChild.next == null && node.firstChild.type == XmlNode.TEXT) {
                if (!isBlankText(node.firstChild.value)) {
                    if (ref.kind() == SxeRef.Kind.CHILD_LIST && ref.name() != null) {
                        int idx = 0;
                        for (XmlNode c = ref.node().firstChild; c != null; c = c.next) {
                            if (c.type == XmlNode.ELEMENT
                                    && ref.name().equals(c.localName)
                                    && SimpleXmlCore.matchNs(c, ref.ns(), ref.isPrefix())) {
                                out.add(new SimpleXmlCore.PropEntry(idx++, classifyChild(c, ref.ns(), ref.isPrefix())));
                            }
                        }
                    } else {
                        out.add(new SimpleXmlCore.PropEntry(
                                0, new SimpleXmlCore.PropValue.Text(XmlStrings.bytes(node.firstChild.value))));
                    }
                }
                return List.copyOf(out);
            }
        }
        XmlNode walkParent = iterChildAll ? ref.node() : node;
        Map<String, SimpleXmlCore.PropValue> grouped = new LinkedHashMap<>();
        for (XmlNode c = walkParent.firstChild; c != null; c = c.next) {
            String key = null;
            SimpleXmlCore.PropValue val = null;
            if (c.type == XmlNode.ELEMENT && SimpleXmlCore.matchNs(c, ref.ns(), ref.isPrefix())) {
                key = c.localName;
                val = classifyChild(c, ref.ns(), ref.isPrefix());
            } else if (ref.ns() == null && c.type == XmlNode.COMMENT) {
                key = "comment";
                val = new SimpleXmlCore.PropValue.Element(SxeRef.of(c, null, false));
            } else if (ref.ns() == null && c.type == XmlNode.PI) {
                key = c.localName != null ? c.localName : c.name;
                val = new SimpleXmlCore.PropValue.Element(SxeRef.of(c, null, false));
            } else if (ref.ns() == null && c.type == XmlNode.ENTITY_REF && c.name != null) {
                key = c.name;
                val = new SimpleXmlCore.PropValue.Element(SxeRef.of(c, null, false));
            }
            if (key != null && val != null) {
                appendGrouped(grouped, key, val);
            }
        }
        for (Map.Entry<String, SimpleXmlCore.PropValue> e : grouped.entrySet()) {
            out.add(new SimpleXmlCore.PropEntry(e.getKey(), e.getValue()));
        }
        return List.copyOf(out);
    }

    private static Map<String, byte[]> collectAttributes(XmlNode node, String ns, boolean isPrefix) {
        Map<String, byte[]> attrs = new LinkedHashMap<>();
        if (node == null) {
            return attrs;
        }
        if (node.type == XmlNode.ATTRIBUTE) {
            if (SimpleXmlCore.matchNs(node, ns, isPrefix)) {
                attrs.put(node.localName, XmlStrings.bytes(node.value == null ? "" : node.value));
            }
            return attrs;
        }
        if (node.type != XmlNode.ELEMENT) {
            return attrs;
        }
        for (XmlNode a = node.firstAttr; a != null; a = a.next) {
            if (SimpleXmlCore.matchNs(a, ns, isPrefix)) {
                attrs.put(a.localName, XmlStrings.bytes(a.value == null ? "" : a.value));
            }
        }
        return attrs;
    }

    private static SimpleXmlCore.PropValue classifyChild(XmlNode elem, String ns, boolean isPrefix) {
        if (elem.firstChild != null && elem.firstChild.type == XmlNode.TEXT && !isBlankText(elem.firstChild.value)) {
            return new SimpleXmlCore.PropValue.Text(SimpleXmlCore.stringValue(elem));
        }
        return new SimpleXmlCore.PropValue.Element(SxeRef.of(elem, ns, isPrefix));
    }

    private static void appendGrouped(
            Map<String, SimpleXmlCore.PropValue> grouped, String key, SimpleXmlCore.PropValue next) {
        SimpleXmlCore.PropValue existing = grouped.get(key);
        if (existing == null) {
            grouped.put(key, next);
        } else if (existing instanceof SimpleXmlCore.PropValue.ListValue list) {
            List<SimpleXmlCore.PropValue> copy = new ArrayList<>(list.items().size() + 1);
            copy.addAll(list.items());
            copy.add(next);
            grouped.put(key, new SimpleXmlCore.PropValue.ListValue(List.copyOf(copy)));
        } else {
            grouped.put(key, new SimpleXmlCore.PropValue.ListValue(List.of(existing, next)));
        }
    }

    /** libxml2's {@code xmlIsBlankNode}: true iff every character is XML whitespace (0x20, 0x09, 0x0A, 0x0D). */
    static boolean isBlankText(String s) {
        if (s == null || s.isEmpty()) {
            return true;
        }
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c != ' ' && c != '\t' && c != '\n' && c != '\r') {
                return false;
            }
        }
        return true;
    }

    /** Renders {@code json_encode($sxe)} (default PHP flags = 0) byte-exact as PHP 8.5.13 produces it. */
    static String toJson(SxeRef ref) {
        StringBuilder sb = new StringBuilder(128);
        writeObjectJson(sb, build(ref));
        return sb.toString();
    }

    private static void writeObjectJson(StringBuilder sb, List<SimpleXmlCore.PropEntry> entries) {
        sb.append('{');
        for (int i = 0; i < entries.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            SimpleXmlCore.PropEntry entry = entries.get(i);
            writeJsonString(sb, String.valueOf(entry.key()));
            sb.append(':');
            writeValueJson(sb, entry.value());
        }
        sb.append('}');
    }

    private static void writeValueJson(StringBuilder sb, SimpleXmlCore.PropValue value) {
        switch (value) {
            case SimpleXmlCore.PropValue.Text t -> writeJsonString(sb, new String(t.value(), StandardCharsets.UTF_8));
            case SimpleXmlCore.PropValue.Attrs a -> {
                sb.append('{');
                int i = 0;
                for (Map.Entry<String, byte[]> e : a.attributes().entrySet()) {
                    if (i++ > 0) {
                        sb.append(',');
                    }
                    writeJsonString(sb, e.getKey());
                    sb.append(':');
                    writeJsonString(sb, new String(e.getValue(), StandardCharsets.UTF_8));
                }
                sb.append('}');
            }
            case SimpleXmlCore.PropValue.Element el -> writeObjectJson(sb, build(el.ref()));
            case SimpleXmlCore.PropValue.ListValue list -> {
                sb.append('[');
                List<SimpleXmlCore.PropValue> items = list.items();
                for (int i = 0; i < items.size(); i++) {
                    if (i > 0) {
                        sb.append(',');
                    }
                    writeValueJson(sb, items.get(i));
                }
                sb.append(']');
            }
        }
    }

    private static void writeJsonString(StringBuilder sb, String s) {
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '/' -> sb.append("\\/");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20 || c >= 0x7F) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        sb.append('"');
    }
}
