package pl.codeloom.php.core.xml;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Package-private implementation helpers for {@link SimpleXmlCore}: namespace collection, property/dimension
 * mutations, PHP numeric string coercion/comparison, and {@code xmlSearchNsByHref} namespace binding on
 * {@code addChild}/{@code addAttribute}.
 */
final class SimpleXmlOps {
    private SimpleXmlOps() {
    }

    // ---------------------------------------------------------------- getNamespaces / getDocNamespaces

    static Map<String, String> getNamespaces(SxeRef ref, boolean recursive) {
        XmlNode start = SimpleXmlCore.firstNode(ref);
        if (start == null || start.type != XmlNode.ELEMENT) {
            return Map.of();
        }
        Map<String, String> out = new LinkedHashMap<>();
        collectUsedNamespaces(start, recursive, out);
        return out;
    }

    private static void collectUsedNamespaces(XmlNode elem, boolean recursive, Map<String, String> out) {
        recordUsedNamespace(elem.ns, out);
        for (XmlNode a = elem.firstAttr; a != null; a = a.next) {
            if (a.ns != null) {
                recordUsedNamespace(a.ns, out);
            } else if (a.name != null && a.name.startsWith("xml:")) {
                out.putIfAbsent("xml", XmlNamespace.XML_URI);
            }
        }
        if (recursive) {
            for (XmlNode c = elem.firstChild; c != null; c = c.next) {
                if (c.type == XmlNode.ELEMENT) {
                    collectUsedNamespaces(c, true, out);
                }
            }
        }
    }

    private static void recordUsedNamespace(XmlNamespace ns, Map<String, String> out) {
        if (ns == null || ns.uri == null || ns.uri.isEmpty()) {
            return;
        }
        String key = ns.prefix == null ? "" : ns.prefix;
        out.putIfAbsent(key, ns.uri);
    }

    static Map<String, String> getDocNamespaces(SxeRef ref, boolean recursive, boolean fromRoot) {
        if (ref == null || ref.node() == null) {
            return Map.of();
        }
        XmlNode start;
        if (fromRoot) {
            XmlDoc doc = ref.node().ownerDocument();
            start = doc == null ? null : doc.documentElement();
        } else {
            XmlNode first = SimpleXmlCore.firstNode(ref);
            start = first != null ? first : ref.node();
        }
        if (start == null || start.type != XmlNode.ELEMENT) {
            return Map.of();
        }
        Map<String, String> out = new LinkedHashMap<>();
        collectDeclaredNamespaces(start, recursive, out);
        return out;
    }

    private static void collectDeclaredNamespaces(XmlNode elem, boolean recursive, Map<String, String> out) {
        for (XmlNamespace d = elem.nsDefs; d != null; d = d.next) {
            String key = d.prefix == null ? "" : d.prefix;
            out.putIfAbsent(key, d.uri == null ? "" : d.uri);
        }
        if (recursive) {
            for (XmlNode c = elem.firstChild; c != null; c = c.next) {
                if (c.type == XmlNode.ELEMENT) {
                    collectDeclaredNamespaces(c, true, out);
                }
            }
        }
    }

    // ---------------------------------------------------------------- addChild / addAttribute (xmlSearchNsByHref)

    static XmlNode addChildNode(XmlNode parent, LibxmlState state, byte[] qnameBytes, byte[] value, byte[] namespace) {
        String qname = qnameBytes == null ? "" : XmlStrings.str(qnameBytes);
        if (qname.isEmpty()) {
            throw new IllegalArgumentException("Argument #1 ($qualifiedName) must not be empty");
        }
        int colon = qname.indexOf(':');
        String prefix = colon > 0 ? qname.substring(0, colon) : null;
        String local = colon >= 0 ? qname.substring(colon + 1) : qname;

        XmlNode e;
        if (namespace != null) {
            String uri = XmlStrings.str(namespace);
            if (uri.isEmpty()) {
                e = parent.doc.createElement(local);
                XmlNamespace decl = e.declareNamespace(prefix, "");
                e.ns = prefix == null ? null : decl;
            } else {
                XmlNamespace inScope = parent.lookupNamespaceByUri(uri);
                if (inScope != null) {
                    String boundName = inScope.prefix != null ? inScope.prefix + ":" + local : local;
                    e = parent.doc.createElement(boundName);
                    e.ns = inScope;
                } else {
                    String boundName = prefix != null ? prefix + ":" + local : local;
                    e = parent.doc.createElement(boundName);
                    e.ns = e.declareNamespace(prefix, uri);
                }
            }
        } else {
            String boundName = parent.ns != null && parent.ns.prefix != null && !parent.ns.uri.isEmpty()
                    ? parent.ns.prefix + ":" + local
                    : local;
            e = parent.doc.createElement(boundName);
            e.ns = parent.ns;
        }
        if (value != null && value.length > 0) {
            XmlEntities.appendDecodedValue(parent.doc, state, e, XmlStrings.str(value));
        }
        parent.appendChild(e);
        return e;
    }

    static XmlNode addAttributeNode(XmlNode element, SimpleXmlCore.WarningSink warnings, byte[] qnameBytes,
            byte[] value, byte[] namespace) {
        String qname = qnameBytes == null ? "" : XmlStrings.str(qnameBytes);
        if (qname.isEmpty()) {
            throw new IllegalArgumentException("Argument #1 ($qualifiedName) must not be empty");
        }
        int colon = qname.indexOf(':');
        String prefix = colon > 0 ? qname.substring(0, colon) : null;
        String local = colon >= 0 ? qname.substring(colon + 1) : qname;
        String valStr = value == null ? "" : XmlStrings.str(value);

        if (namespace != null) {
            String uri = XmlStrings.str(namespace);
            if (!uri.isEmpty() && prefix == null) {
                warn(warnings, "Attribute requires prefix for namespace");
                return null;
            }
            if (hasAttributeInNs(element, local, uri.isEmpty() ? null : uri)) {
                warn(warnings, "Attribute already exists");
                return null;
            }
            if (uri.isEmpty()) {
                XmlNode a = element.doc.createAttribute(local, valStr);
                element.addAttribute(a);
                return a;
            }
            XmlNamespace inScope = element.lookupNamespaceByUri(uri);
            XmlNamespace bound = inScope != null ? inScope : element.declareNamespace(prefix, uri);
            String attrQName = bound.prefix != null && !bound.uri.isEmpty() ? bound.prefix + ":" + local : local;
            XmlNode a = element.doc.createAttribute(attrQName, valStr);
            a.ns = bound;
            element.addAttribute(a);
            return a;
        }

        if (hasAttributeInNs(element, local, null)) {
            warn(warnings, "Attribute already exists");
            return null;
        }
        XmlNode a = element.doc.createAttribute(local, valStr);
        element.addAttribute(a);
        return a;
    }

    private static boolean hasAttributeInNs(XmlNode element, String local, String uri) {
        for (XmlNode a = element.firstAttr; a != null; a = a.next) {
            if (!local.equals(a.localName)) {
                continue;
            }
            String au = a.namespaceUri();
            if (uri == null ? au == null : uri.equals(au)) {
                return true;
            }
        }
        return false;
    }

    // ---------------------------------------------------------------- property / dimension writes & unsets

    static String coerceWriteValue(Object value, boolean forAttribute) {
        String target = forAttribute ? "attributes" : "properties";
        if (value == null) {
            return "";
        }
        if (value instanceof byte[] b) {
            return XmlStrings.str(b);
        }
        if (value instanceof String s) {
            return s;
        }
        if (value instanceof SxeRef r) {
            return XmlStrings.str(SimpleXmlCore.stringValue(r));
        }
        if (value instanceof Boolean b) {
            return b ? "1" : "";
        }
        if (value instanceof Long || value instanceof Integer || value instanceof Short || value instanceof Byte) {
            return value.toString();
        }
        if (value instanceof Double d) {
            return XmlXPath.numberToString(d);
        }
        if (value instanceof Float f) {
            return XmlXPath.numberToString(f.doubleValue());
        }
        if (value instanceof List<?> || value.getClass().isArray()) {
            throw new SimpleXmlCore.TypeException(
                    "It's not possible to assign a complex type to " + target + ", array given");
        }
        throw new SimpleXmlCore.TypeException(
                "It's not possible to assign a complex type to " + target + ", " + phpTypeName(value) + " given");
    }

    private static String phpTypeName(Object value) {
        String simple = value.getClass().getSimpleName();
        return simple.isEmpty() ? value.getClass().getName() : simple;
    }

    static void propertySet(SxeRef ref, SimpleXmlCore.WarningSink warnings, byte[] propName, Object value) {
        if (ref == null || ref.node() == null) {
            return;
        }
        if (ref.kind() == SxeRef.Kind.ATTR_LIST) {
            dimSetKey(ref, warnings, propName, value);
            return;
        }
        String strVal = coerceWriteValue(value, false);
        XmlNode parent = ref.kind() == SxeRef.Kind.CHILD_LIST && ref.name() == null
                ? ref.node()
                : SimpleXmlCore.firstNode(ref);
        if (parent == null || parent.type != XmlNode.ELEMENT) {
            return;
        }
        String name = XmlStrings.str(propName);
        List<XmlNode> matches = SimpleXmlCore.childrenNamed(parent, propName, ref.ns(), ref.isPrefix());
        if (matches.size() > 1) {
            warn(warnings, "Cannot assign to an array of nodes (duplicate subnodes or attr detected)");
            return;
        }
        if (matches.size() == 1) {
            matches.get(0).setTextContent(strVal);
            return;
        }
        appendNewTextElement(parent, name, strVal);
    }

    static SxeRef propertyAppend(SxeRef ref, Object value) {
        if (ref == null || ref.kind() != SxeRef.Kind.CHILD_LIST || ref.name() == null) {
            throw new IllegalArgumentException("Cannot append to an attribute list");
        }
        String strVal = coerceWriteValue(value, false);
        if (ref.node() == null || ref.node().type != XmlNode.ELEMENT) {
            return SxeRef.of(null);
        }
        XmlNode created = appendNewTextElement(ref.node(), ref.name(), strVal);
        return SxeRef.of(created, ref.ns(), ref.isPrefix());
    }

    static void dimSetInt(SxeRef ref, SimpleXmlCore.WarningSink warnings, long index, Object value) {
        if (ref == null || ref.node() == null) {
            return;
        }
        boolean isAttr = ref.kind() == SxeRef.Kind.ATTR_LIST || ref.node().type == XmlNode.ATTRIBUTE;
        String strVal = coerceWriteValue(value, isAttr);
        if (ref.kind() == SxeRef.Kind.ELEMENT) {
            if (index == 0) {
                ref.node().setTextContent(strVal);
            }
            return;
        }
        if (ref.kind() == SxeRef.Kind.ATTR_LIST) {
            SxeRef target = SimpleXmlCore.dimGetInt(ref, index);
            if (target != null && target.node() != null) {
                target.node().setValue(strVal);
            }
            return;
        }
        // CHILD_LIST
        if (ref.node().type != XmlNode.ELEMENT || index < 0) {
            return;
        }
        List<XmlNode> matches = ref.name() == null
                ? SimpleXmlCore.children(ref.node(), ref.ns(), ref.isPrefix())
                : SimpleXmlCore.childrenNamed(ref.node(), XmlStrings.bytes(ref.name()), ref.ns(), ref.isPrefix());
        if (index < matches.size()) {
            matches.get((int) index).setTextContent(strVal);
        } else if (index == matches.size() && ref.name() != null) {
            appendNewTextElement(ref.node(), ref.name(), strVal);
        } else if (ref.name() != null) {
            if (matches.isEmpty()) {
                // php-src auto-vivifies the empty node during fetch-for-write before reporting out-of-range offset
                appendNewTextElement(ref.node(), ref.name(), "");
            }
            warn(warnings, "Cannot add element " + ref.name() + " number " + index
                    + " when only " + matches.size() + " such elements exist");
        }
    }

    static void dimSetKey(SxeRef ref, SimpleXmlCore.WarningSink warnings, byte[] attrName, Object value) {
        String strVal = coerceWriteValue(value, true);
        if (ref == null || ref.node() == null) {
            return;
        }
        String name = XmlStrings.str(attrName);
        if (name == null || name.isEmpty()) {
            warn(warnings, "Cannot create unnamed attribute");
            return;
        }
        XmlNode elem = ref.kind() == SxeRef.Kind.ATTR_LIST ? ref.node() : SimpleXmlCore.firstNode(ref);
        if (elem == null && ref.kind() == SxeRef.Kind.CHILD_LIST && ref.name() != null
                && ref.node() != null && ref.node().type == XmlNode.ELEMENT) {
            elem = appendNewTextElement(ref.node(), ref.name(), "");
        }
        if (elem == null) {
            return;
        }
        if (elem.type == XmlNode.ATTRIBUTE) {
            elem = elem.parent;
        }
        if (elem == null || elem.type != XmlNode.ELEMENT) {
            return;
        }
        XmlNode existing = SimpleXmlCore.attribute(elem, attrName, ref.ns(), ref.isPrefix());
        if (existing != null) {
            existing.setValue(strVal);
            return;
        }
        XmlNamespace boundNs = null;
        String qname = name;
        if (ref.ns() != null && ref.isPrefix()) {
            XmlNamespace inScope = elem.lookupNamespace(ref.ns());
            if (inScope != null && !inScope.uri.isEmpty()) {
                boundNs = inScope;
                qname = inScope.prefix + ":" + name;
            }
        }
        XmlNode created = elem.doc.createAttribute(qname, strVal);
        created.ns = boundNs;
        elem.addAttribute(created);
    }

    static SxeRef propertyGetForWrite(SxeRef ref, byte[] propName) {
        if (ref == null) {
            return null;
        }
        if (ref.kind() == SxeRef.Kind.ATTR_LIST) {
            return SimpleXmlCore.dimGetKey(ref, propName);
        }
        XmlNode parent = ref.kind() == SxeRef.Kind.CHILD_LIST && ref.name() == null
                ? ref.node()
                : SimpleXmlCore.firstNode(ref);
        String name = XmlStrings.str(propName);
        if (parent == null || parent.type != XmlNode.ELEMENT) {
            return SxeRef.childList(null, name, ref.ns(), ref.isPrefix());
        }
        List<XmlNode> matches = SimpleXmlCore.childrenNamed(parent, propName, ref.ns(), ref.isPrefix());
        if (matches.isEmpty()) {
            appendNewTextElement(parent, name, "");
        }
        return SxeRef.childList(parent, name, ref.ns(), ref.isPrefix());
    }

    static SxeRef dimGetIntForWrite(SxeRef ref, SimpleXmlCore.WarningSink warnings, long index) {
        if (ref == null || ref.node() == null || index < 0) {
            return null;
        }
        if (ref.kind() != SxeRef.Kind.CHILD_LIST || ref.name() == null) {
            return SimpleXmlCore.dimGetInt(ref, index);
        }
        if (ref.node().type != XmlNode.ELEMENT) {
            return null;
        }
        List<XmlNode> matches = SimpleXmlCore.childrenNamed(ref.node(), XmlStrings.bytes(ref.name()),
                ref.ns(), ref.isPrefix());
        if (index < matches.size()) {
            return SxeRef.of(matches.get((int) index), ref.ns(), ref.isPrefix());
        }
        if (index == matches.size()) {
            XmlNode created = appendNewTextElement(ref.node(), ref.name(), "");
            return SxeRef.of(created, ref.ns(), ref.isPrefix());
        }
        if (matches.isEmpty()) {
            // php-src auto-vivifies the empty node during fetch-for-write before reporting out-of-range offset
            appendNewTextElement(ref.node(), ref.name(), "");
        }
        warn(warnings, "Cannot add element " + ref.name() + " number " + index
                + " when only " + matches.size() + " such elements exist");
        return null;
    }

    private static XmlNode appendNewTextElement(XmlNode parent, String localName, String text) {
        String qname = parent.ns != null && parent.ns.prefix != null && !parent.ns.uri.isEmpty()
                ? parent.ns.prefix + ":" + localName
                : localName;
        XmlNode child = parent.doc.createElement(qname);
        child.ns = parent.ns;
        if (text != null && !text.isEmpty()) {
            child.appendChild(parent.doc.createText(text));
        }
        parent.appendChild(child);
        return child;
    }

    static void propertyUnset(SxeRef ref, byte[] propName) {
        if (ref == null || ref.node() == null) {
            return;
        }
        if (ref.kind() == SxeRef.Kind.ATTR_LIST) {
            dimUnsetKey(ref, propName);
            return;
        }
        XmlNode parent = ref.kind() == SxeRef.Kind.CHILD_LIST && ref.name() == null
                ? ref.node()
                : SimpleXmlCore.firstNode(ref);
        if (parent == null || parent.type != XmlNode.ELEMENT) {
            return;
        }
        List<XmlNode> matches = SimpleXmlCore.childrenNamed(parent, propName, ref.ns(), ref.isPrefix());
        for (XmlNode m : matches) {
            m.detach();
        }
    }

    static void dimUnsetInt(SxeRef ref, long index) {
        if (ref == null || ref.node() == null || index < 0) {
            return;
        }
        if (ref.kind() == SxeRef.Kind.ELEMENT) {
            if (index == 0) {
                ref.node().detach();
            }
            return;
        }
        SxeRef target = SimpleXmlCore.dimGetInt(ref, index);
        if (target != null && target.node() != null) {
            target.node().detach();
        }
    }

    static void dimUnsetKey(SxeRef ref, byte[] attrName) {
        if (ref == null || ref.node() == null) {
            return;
        }
        XmlNode elem = ref.kind() == SxeRef.Kind.ATTR_LIST ? ref.node() : SimpleXmlCore.firstNode(ref);
        if (elem != null && elem.type == XmlNode.ELEMENT) {
            XmlNode existing = SimpleXmlCore.attribute(elem, attrName, ref.ns(), ref.isPrefix());
            if (existing != null) {
                existing.detach();
            }
        }
    }

    // ---------------------------------------------------------------- PHP numeric casts & loose string equality

    private static boolean isPhpSpace(char c) {
        return c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\u000b' || c == '\f';
    }

    /** PHP 8 string-to-int cast ({@code (int) (string) $sxe}). */
    static long phpStringToLong(String s) {
        if (s == null || s.isEmpty()) {
            return 0L;
        }
        int n = s.length();
        int i = 0;
        while (i < n && isPhpSpace(s.charAt(i))) {
            i++;
        }
        int start = i;
        boolean neg = false;
        if (i < n && (s.charAt(i) == '+' || s.charAt(i) == '-')) {
            neg = s.charAt(i) == '-';
            i++;
        }
        int intDigitsStart = i;
        while (i < n && s.charAt(i) >= '0' && s.charAt(i) <= '9') {
            i++;
        }
        boolean hasFloatPart = false;
        if (i < n && s.charAt(i) == '.') {
            int dot = i + 1;
            if (intDigitsStart < i || dot < n && s.charAt(dot) >= '0' && s.charAt(dot) <= '9') {
                hasFloatPart = true;
                i = dot;
                while (i < n && s.charAt(i) >= '0' && s.charAt(i) <= '9') {
                    i++;
                }
            }
        }
        if ((intDigitsStart < i || hasFloatPart) && i < n && (s.charAt(i) == 'e' || s.charAt(i) == 'E')) {
            int exp = i + 1;
            if (exp < n && (s.charAt(exp) == '+' || s.charAt(exp) == '-')) {
                exp++;
            }
            if (exp < n && s.charAt(exp) >= '0' && s.charAt(exp) <= '9') {
                hasFloatPart = true;
                i = exp + 1;
                while (i < n && s.charAt(i) >= '0' && s.charAt(i) <= '9') {
                    i++;
                }
            }
        }
        if (hasFloatPart) {
            double d = Double.parseDouble(s.substring(start, i));
            if (d >= (double) Long.MAX_VALUE) {
                return Long.MAX_VALUE;
            }
            if (d <= (double) Long.MIN_VALUE) {
                return Long.MIN_VALUE;
            }
            return (long) d;
        }
        if (intDigitsStart == i) {
            return 0L;
        }
        long acc = 0L;
        for (int k = intDigitsStart; k < i; k++) {
            int digit = s.charAt(k) - '0';
            if (!neg) {
                if (acc > (Long.MAX_VALUE - digit) / 10L) {
                    return Long.MAX_VALUE;
                }
                acc = acc * 10L + digit;
            } else {
                if (acc < (Long.MIN_VALUE + digit) / 10L) {
                    return Long.MIN_VALUE;
                }
                acc = acc * 10L - digit;
            }
        }
        return acc;
    }

    /** PHP 8 string-to-float cast ({@code (float) (string) $sxe}; "INF"/"NaN" yield 0.0 as in zend_strtod). */
    static double phpStringToDouble(String s) {
        if (s == null || s.isEmpty()) {
            return 0.0;
        }
        int n = s.length();
        int i = 0;
        while (i < n && isPhpSpace(s.charAt(i))) {
            i++;
        }
        int start = i;
        if (i < n && (s.charAt(i) == '+' || s.charAt(i) == '-')) {
            i++;
        }
        int digitsStart = i;
        while (i < n && s.charAt(i) >= '0' && s.charAt(i) <= '9') {
            i++;
        }
        boolean hasDigits = i > digitsStart;
        if (i < n && s.charAt(i) == '.') {
            int fracStart = i + 1;
            int p = fracStart;
            while (p < n && s.charAt(p) >= '0' && s.charAt(p) <= '9') {
                p++;
            }
            if (hasDigits || p > fracStart) {
                hasDigits = true;
                i = p;
            }
        }
        if (!hasDigits) {
            return 0.0;
        }
        if (i < n && (s.charAt(i) == 'e' || s.charAt(i) == 'E')) {
            int p = i + 1;
            if (p < n && (s.charAt(p) == '+' || s.charAt(p) == '-')) {
                p++;
            }
            int expDigits = p;
            while (p < n && s.charAt(p) >= '0' && s.charAt(p) <= '9') {
                p++;
            }
            if (p > expDigits) {
                i = p;
            }
        }
        double v = Double.parseDouble(s.substring(start, i));
        return v == 0.0 ? 0.0 : v;
    }

    /** PHP 8 loose string equality ({@code (string) $sxe == $other}), comparing numeric strings numerically. */
    static boolean phpLooseEqualsStrings(String a, String b) {
        if (a.equals(b)) {
            return true;
        }
        BigDecimal na = parsePhpNumericString(a);
        if (na == null) {
            return false;
        }
        BigDecimal nb = parsePhpNumericString(b);
        return nb != null && na.compareTo(nb) == 0;
    }

    private static BigDecimal parsePhpNumericString(String s) {
        if (s == null || s.isEmpty()) {
            return null;
        }
        int start = 0;
        int end = s.length();
        while (start < end && isPhpSpace(s.charAt(start))) {
            start++;
        }
        while (end > start && isPhpSpace(s.charAt(end - 1))) {
            end--;
        }
        if (start >= end) {
            return null;
        }
        try {
            return new BigDecimal(s.substring(start, end));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    static void warn(SimpleXmlCore.WarningSink sink, String message) {
        if (sink != null) {
            sink.warn(message);
        }
    }
}
