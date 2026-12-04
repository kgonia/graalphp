package pl.codeloom.php.core.xml;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * ext/simplexml over the shared graph. A {@code SimpleXMLElement} is denoted by an immutable {@link SxeRef}
 * ({@code node}, {@link SxeRef.Kind}, {@code name}, {@code ns}, {@code isPrefix}) pointing directly into the very same
 * {@link XmlNode} graph DOM uses: {@link #importDom} and {@link #exportDom} return the node itself, so mutations
 * through either API are visible through the other immediately (matching php-src's shared {@code php_libxml_node_object}).
 *
 * <p>Namespace filter ({@code match_ns} in php-src): with no filter ({@code null} or {@code ""}) an element/attribute
 * matches when it has no namespace or an unprefixed (default) one; otherwise its prefix ({@code isPrefix}) or URI must
 * equal the filter, and that filter is inherited across child/attribute/iteration traversals until overridden by
 * {@link #children(SxeRef, String, boolean)} or {@link #attributes(SxeRef, String, boolean)}.
 */
public final class SimpleXmlCore {
    /** Canonical PHP class name for {@code SimpleXMLElement}. */
    public static final String SIMPLE_XML_ELEMENT_CLASS = "SimpleXMLElement";
    /** Canonical PHP class name for {@code SimpleXMLIterator}. */
    public static final String SIMPLE_XML_ITERATOR_CLASS = "SimpleXMLIterator";

    private SimpleXmlCore() {
    }

    // ---------------------------------------------------------------- core types, callbacks & exceptions

    /** Thrown by {@link #construct} when XML cannot be parsed (mapped to PHP {@code Exception} by the adapter). */
    public static final class ParseException extends RuntimeException {
        public ParseException(String message) {
            super(message);
        }
    }

    /**
     * Thrown when a complex type is assigned to a SimpleXML property/attribute or an invalid {@code class_name} is
     * supplied (mapped to PHP {@code TypeError} by the adapter).
     */
    public static final class TypeException extends RuntimeException {
        public TypeException(String message) {
            super(message);
        }
    }

    /** Callback receiving PHP-level {@code E_WARNING} messages raised by SimpleXML operations (not libxml2 parser errors). */
    public interface WarningSink {
        void warn(String message);
    }

    /** Callback used by {@link #validateClassName} to check user-defined subclasses of {@code SimpleXMLElement}. */
    public interface ClassValidator {
        boolean isSubclass(String className);
    }

    /** One {@code foreach ($sxe as $key => $value)} entry in document/attribute order. */
    public record IterEntry(String key, SxeRef value) {
    }

    /**
     * Neutral ordered value inside {@link #propertyTable(SxeRef)} (php-src's {@code sxe_get_prop_hash} for
     * {@code var_dump}, {@code print_r}, {@code (array)}, {@code get_object_vars}, and {@code json_encode}).
     */
    public sealed interface PropValue permits PropValue.Text, PropValue.Attrs, PropValue.Element, PropValue.ListValue {
        /** A scalar string leaf ({@code byte[]} UTF-8). */
        record Text(byte[] value) implements PropValue {
        }

        /** The {@code "@attributes"} map in attribute declaration order. */
        record Attrs(Map<String, byte[]> attributes) implements PropValue {
        }

        /** A nested {@code SimpleXMLElement} (empty element, complex child, unmerged CDATA, comment, PI). */
        record Element(SxeRef ref) implements PropValue {
        }

        /** Repeated sibling values sharing the same property name. */
        record ListValue(List<PropValue> items) implements PropValue {
        }
    }

    /** One ordered entry in {@link #propertyTable(SxeRef)}: {@code key} is {@link String} or {@link Integer}. */
    public record PropEntry(Object key, PropValue value) {
    }

    /** Result of {@link #xpathResult}: distinguishes PHP {@code array}, {@code false}, and {@code null}. */
    public sealed interface XPathResult permits XPathResult.Nodes, XPathResult.False, XPathResult.Null {
        record Nodes(List<SxeRef> nodes) implements XPathResult {
        }

        record False() implements XPathResult {
        }

        record Null() implements XPathResult {
        }
    }

    // ---------------------------------------------------------------- loading, constructor, class_name & DOM interop

    /**
     * Validates the optional {@code $class_name} argument of {@code simplexml_load_string}, {@code simplexml_load_file}
     * and {@code simplexml_import_dom}, returning the resolved class name or throwing {@link TypeException} with
     * PHP 8.5.13's exact {@code TypeError} message.
     */
    public static String validateClassName(String functionName, byte[] className, ClassValidator validator) {
        if (className == null) {
            return SIMPLE_XML_ELEMENT_CLASS;
        }
        String name = XmlStrings.str(className);
        String trimmed = name.startsWith("\\") ? name.substring(1) : name;
        if (SIMPLE_XML_ELEMENT_CLASS.equalsIgnoreCase(trimmed)) {
            return SIMPLE_XML_ELEMENT_CLASS;
        }
        if (SIMPLE_XML_ITERATOR_CLASS.equalsIgnoreCase(trimmed)) {
            return SIMPLE_XML_ITERATOR_CLASS;
        }
        if (!trimmed.isEmpty() && validator != null && validator.isSubclass(trimmed)) {
            return trimmed;
        }
        throw new TypeException(functionName + "(): Argument #2 ($class_name) must be a class name derived from "
                + "SimpleXMLElement or null, " + name + " given");
    }

    /**
     * simplexml_load_string(string $data, ?string $class_name = SimpleXMLElement::class, int $options = 0, string
     * $namespace_or_prefix = "", bool $is_prefix = false): the root element to wrap, or null (PHP false).
     * An empty $data gives false without any libxml error (php-src returns before parsing).
     */
    public static XmlNode loadString(XmlBackend backend, LibxmlState state, byte[] data, long options) {
        if (data == null || data.length == 0) {
            return null;
        }
        XmlDoc doc = backend.parseXml(data, (int) options, state, null);
        return doc == null ? null : doc.documentElement();
    }

    /** As {@link #loadString}, returning an {@link SxeRef} carrying {@code (nsOrPrefix, isPrefix)}, or null. */
    public static SxeRef loadStringRef(XmlBackend backend, LibxmlState state, byte[] data, long options,
            String nsOrPrefix, boolean isPrefix) {
        XmlNode root = loadString(backend, state, data, options);
        return root == null ? null : SxeRef.of(root, nsOrPrefix, isPrefix);
    }

    /**
     * simplexml_load_file(string $filename, ?string $class_name = SimpleXMLElement::class, int $options = 0, ...) over
     * already-read bytes + URI (I/O through {@code PhpStreams} / {@link LibxmlState#streamsContext} lands in XML-4).
     */
    public static XmlNode loadFile(XmlBackend backend, LibxmlState state, byte[] data, String uri, long options) {
        if (uri == null || uri.isEmpty()) {
            throw new IllegalArgumentException("Argument #1 ($filename) must not be empty");
        }
        byte[] bytes = data == null ? new byte[0] : data;
        XmlDoc doc = backend.parseXml(bytes, (int) options, state, uri);
        return doc == null ? null : doc.documentElement();
    }

    /** As {@link #loadFile}, returning an {@link SxeRef} carrying {@code (nsOrPrefix, isPrefix)}, or null. */
    public static SxeRef loadFileRef(XmlBackend backend, LibxmlState state, byte[] data, String uri, long options,
            String nsOrPrefix, boolean isPrefix) {
        XmlNode root = loadFile(backend, state, data, uri, options);
        return root == null ? null : SxeRef.of(root, nsOrPrefix, isPrefix);
    }

    /**
     * {@code new SimpleXMLElement(string $data, int $options = 0, bool $dataIsURL = false, string $ns = "", bool $isPrefix = false)}:
     * parses {@code data} (either XML string bytes or already-loaded file bytes at {@code uri} when {@code dataIsUrl})
     * and throws {@link ParseException} ({@code "String could not be parsed as XML"}) when empty or malformed.
     */
    public static SxeRef construct(XmlBackend backend, LibxmlState state, byte[] data, long options, boolean dataIsUrl,
            String uri, String nsOrPrefix, boolean isPrefix) {
        XmlNode root;
        if (dataIsUrl) {
            if (uri == null || uri.isEmpty() || data == null) {
                throw new ParseException("String could not be parsed as XML");
            }
            XmlDoc doc = backend.parseXml(data, (int) options, state, uri);
            root = doc == null ? null : doc.documentElement();
        } else {
            root = loadString(backend, state, data, options);
        }
        if (root == null) {
            throw new ParseException("String could not be parsed as XML");
        }
        return SxeRef.of(root, nsOrPrefix, isPrefix);
    }

    /**
     * simplexml_import_dom(SimpleXMLElement|DOMNode $node): the node a SimpleXMLElement wraps, the same instance
     * (the document's root element for a DOMDocument), or null when none / invalid nodetype.
     */
    public static XmlNode importDom(XmlNode node) {
        if (node == null) {
            return null;
        }
        if (node.type == XmlNode.DOCUMENT || node.type == XmlNode.HTML_DOCUMENT) {
            return ((XmlDoc) node).documentElement();
        }
        return node.type == XmlNode.ELEMENT || node.type == XmlNode.ATTRIBUTE ? node : null;
    }

    /** As {@link #importDom(XmlNode)}, wrapped as an {@link SxeRef} (or null). */
    public static SxeRef importDomRef(XmlNode node) {
        XmlNode imported = importDom(node);
        return imported == null ? null : SxeRef.of(imported);
    }

    /**
     * dom_import_simplexml(SimpleXMLElement $node): DOMAttr|DOMElement over the same node. The adapter returns the
     * node's cached DOM wrapper ({@link XmlNode#wrapper}), so repeated imports are identical objects.
     */
    public static XmlNode exportDom(XmlNode node) {
        return node;
    }

    /** {@code dom_import_simplexml} over an {@link SxeRef}: resolves {@link #firstNode(SxeRef)}. */
    public static XmlNode exportDom(SxeRef ref) {
        return firstNode(ref);
    }

    // ---------------------------------------------------------------- node resolution & reading

    /** php-src's {@code match_ns}. */
    public static boolean matchNs(XmlNode node, String ns, boolean isPrefix) {
        String filter = SxeRef.normalizeNs(ns);
        if (filter == null) {
            return node.ns == null || node.ns.prefix == null;
        }
        if (node.ns == null) {
            return false;
        }
        return filter.equals(isPrefix ? node.ns.prefix : node.ns.uri);
    }

    /** php-src's {@code php_sxe_get_first_node}: resolves the primary target {@link XmlNode} of {@code ref}, or null. */
    public static XmlNode firstNode(SxeRef ref) {
        if (ref == null || ref.node() == null) {
            return null;
        }
        return switch (ref.kind()) {
            case ELEMENT -> ref.node();
            case CHILD_LIST -> {
                if (ref.node().type != XmlNode.ELEMENT) {
                    yield null;
                }
                for (XmlNode c = ref.node().firstChild; c != null; c = c.next) {
                    if (c.type == XmlNode.ELEMENT
                            && (ref.name() == null || ref.name().equals(c.localName))
                            && matchNs(c, ref.ns(), ref.isPrefix())) {
                        yield c;
                    }
                }
                yield null;
            }
            case ATTR_LIST -> {
                if (ref.node().type == XmlNode.ATTRIBUTE) {
                    boolean ok = (ref.name() == null || ref.name().equals(ref.node().localName))
                            && matchNs(ref.node(), ref.ns(), ref.isPrefix());
                    yield ok ? ref.node() : null;
                }
                if (ref.node().type != XmlNode.ELEMENT) {
                    yield null;
                }
                for (XmlNode a = ref.node().firstAttr; a != null; a = a.next) {
                    if ((ref.name() == null || ref.name().equals(a.localName))
                            && matchNs(a, ref.ns(), ref.isPrefix())) {
                        yield a;
                    }
                }
                yield null;
            }
        };
    }

    /** {@code SimpleXMLElement::getName()} over a raw {@link XmlNode}. */
    public static byte[] getName(XmlNode node) {
        if (node == null) {
            return new byte[0];
        }
        if (node.type == XmlNode.COMMENT) {
            return XmlStrings.bytes("comment");
        }
        if (node.type == XmlNode.ELEMENT || node.type == XmlNode.ATTRIBUTE || node.type == XmlNode.PI) {
            String n = node.localName != null ? node.localName : node.name;
            return XmlStrings.bytes(n == null ? "" : n);
        }
        return new byte[0];
    }

    /** {@code SimpleXMLElement::getName()} over an {@link SxeRef} (empty string when no matching node exists). */
    public static byte[] getName(SxeRef ref) {
        return getName(firstNode(ref));
    }

    /** {@code $sxe->children($ns, $isPrefix)}: the element children matching the filter, in document order. */
    public static List<XmlNode> children(XmlNode element, String ns, boolean isPrefix) {
        List<XmlNode> out = new ArrayList<>();
        for (XmlNode c = element.firstChild; c != null; c = c.next) {
            if (c.type == XmlNode.ELEMENT && matchNs(c, ns, isPrefix)) {
                out.add(c);
            }
        }
        return out;
    }

    /** {@code $sxe->children($ns, $isPrefix)} as an {@link SxeRef} (null on an attribute list, as in php-src). */
    public static SxeRef children(SxeRef ref, String ns, boolean isPrefix) {
        if (ref == null || ref.kind() == SxeRef.Kind.ATTR_LIST) {
            return null;
        }
        XmlNode target = firstNode(ref);
        if (target != null && target.type == XmlNode.ATTRIBUTE) {
            return null;
        }
        return SxeRef.childList(target, null, ns, isPrefix);
    }

    /** {@code $sxe->name} / {@code $sxe->name[i]}: the element children called {@code name} matching the filter. */
    public static List<XmlNode> childrenNamed(XmlNode element, byte[] name, String ns, boolean isPrefix) {
        String n = XmlStrings.str(name);
        List<XmlNode> out = new ArrayList<>();
        for (XmlNode c = element.firstChild; c != null; c = c.next) {
            if (c.type == XmlNode.ELEMENT && n.equals(c.localName) && matchNs(c, ns, isPrefix)) {
                out.add(c);
            }
        }
        return out;
    }

    /** {@code $sxe['name']}: the attribute node (local name, filter as for elements), or null. */
    public static XmlNode attribute(XmlNode element, byte[] name, String ns, boolean isPrefix) {
        String n = XmlStrings.str(name);
        for (XmlNode a = element.firstAttr; a != null; a = a.next) {
            if (n.equals(a.localName) && matchNs(a, ns, isPrefix)) {
                return a;
            }
        }
        return null;
    }

    /** {@code $sxe->attributes($ns, $isPrefix)}. */
    public static List<XmlNode> attributes(XmlNode element, String ns, boolean isPrefix) {
        List<XmlNode> out = new ArrayList<>();
        for (XmlNode a = element.firstAttr; a != null; a = a.next) {
            if (matchNs(a, ns, isPrefix)) {
                out.add(a);
            }
        }
        return out;
    }

    /** {@code $sxe->attributes($ns, $isPrefix)} as an {@link SxeRef} (null when already an attribute list). */
    public static SxeRef attributes(SxeRef ref, String ns, boolean isPrefix) {
        if (ref == null || ref.kind() == SxeRef.Kind.ATTR_LIST) {
            return null;
        }
        XmlNode target = firstNode(ref);
        if (target != null && target.type == XmlNode.ATTRIBUTE) {
            return null;
        }
        return SxeRef.attrList(target, null, ns, isPrefix);
    }

    /** Property read {@code $sxe->propName}: returns a {@link SxeRef.Kind#CHILD_LIST} (or attribute lookup on {@code ATTR_LIST}). */
    public static SxeRef propertyGet(SxeRef ref, byte[] propName) {
        if (ref == null) {
            return null;
        }
        if (ref.kind() == SxeRef.Kind.ATTR_LIST) {
            return dimGetKey(ref, propName);
        }
        XmlNode target = ref.kind() == SxeRef.Kind.CHILD_LIST && ref.name() == null ? ref.node() : firstNode(ref);
        if (target != null && target.type != XmlNode.ELEMENT) {
            target = null;
        }
        return SxeRef.childList(target, XmlStrings.str(propName), ref.ns(), ref.isPrefix());
    }

    /** Property fetch in write context ({@code $sxe->a->b = ...}): auto-creates the missing child element. */
    public static SxeRef propertyGetForWrite(SxeRef ref, byte[] propName) {
        return SimpleXmlOps.propertyGetForWrite(ref, propName);
    }

    /** Integer dimension fetch in write context ({@code $sxe->url[1]->loc = ...}): appends at {@code count}. */
    public static SxeRef dimGetIntForWrite(SxeRef ref, WarningSink warnings, long index) {
        return SimpleXmlOps.dimGetIntForWrite(ref, warnings, index);
    }

    /** Integer dimension read {@code $sxe[$index]}: n-th sibling in a list, or {@code [0]} self-access on an element/attr. */
    public static SxeRef dimGetInt(SxeRef ref, long index) {
        if (ref == null || ref.node() == null || index < 0) {
            return null;
        }
        return switch (ref.kind()) {
            case ELEMENT -> index == 0 ? ref : null;
            case CHILD_LIST -> {
                if (ref.node().type != XmlNode.ELEMENT) {
                    yield null;
                }
                long seen = 0;
                for (XmlNode c = ref.node().firstChild; c != null; c = c.next) {
                    if (c.type == XmlNode.ELEMENT
                            && (ref.name() == null || ref.name().equals(c.localName))
                            && matchNs(c, ref.ns(), ref.isPrefix())) {
                        if (seen == index) {
                            yield SxeRef.of(c, ref.ns(), ref.isPrefix());
                        }
                        seen++;
                    }
                }
                yield null;
            }
            case ATTR_LIST -> {
                if (ref.node().type == XmlNode.ATTRIBUTE) {
                    boolean ok = index == 0
                            && (ref.name() == null || ref.name().equals(ref.node().localName))
                            && matchNs(ref.node(), ref.ns(), ref.isPrefix());
                    yield ok ? SxeRef.of(ref.node(), ref.ns(), ref.isPrefix()) : null;
                }
                if (ref.node().type != XmlNode.ELEMENT) {
                    yield null;
                }
                long seen = 0;
                for (XmlNode a = ref.node().firstAttr; a != null; a = a.next) {
                    if ((ref.name() == null || ref.name().equals(a.localName))
                            && matchNs(a, ref.ns(), ref.isPrefix())) {
                        if (seen == index) {
                            yield SxeRef.of(a, ref.ns(), ref.isPrefix());
                        }
                        seen++;
                    }
                }
                yield null;
            }
        };
    }

    /** String dimension read {@code $sxe['attr']}: looks up matching attribute (null on {@code $sxe->children()}). */
    public static SxeRef dimGetKey(SxeRef ref, byte[] attrName) {
        if (ref == null || ref.node() == null) {
            return null;
        }
        if (ref.kind() == SxeRef.Kind.CHILD_LIST && ref.name() == null) {
            return null;
        }
        XmlNode elem = ref.kind() == SxeRef.Kind.ATTR_LIST ? ref.node() : firstNode(ref);
        if (elem == null || elem.type != XmlNode.ELEMENT) {
            return null;
        }
        XmlNode a = attribute(elem, attrName, ref.ns(), ref.isPrefix());
        return a == null ? null : SxeRef.of(a, ref.ns(), ref.isPrefix());
    }

    // ---------------------------------------------------------------- isset, empty, count, iteration & casts

    /** {@code isset($sxe->propName)}. */
    public static boolean propIsset(SxeRef ref, byte[] propName) {
        SxeRef p = propertyGet(ref, propName);
        return p != null && firstNode(p) != null;
    }

    /** {@code empty($sxe->propName)}. */
    public static boolean propEmpty(SxeRef ref, byte[] propName) {
        SxeRef p = propertyGet(ref, propName);
        return p == null || isNodeEmpty(firstNode(p));
    }

    /** {@code isset($sxe[$index])}. */
    public static boolean dimIssetInt(SxeRef ref, long index) {
        SxeRef d = dimGetInt(ref, index);
        return d != null && firstNode(d) != null;
    }

    /** {@code empty($sxe[$index])}. */
    public static boolean dimEmptyInt(SxeRef ref, long index) {
        SxeRef d = dimGetInt(ref, index);
        return d == null || isNodeEmpty(firstNode(d));
    }

    /** {@code isset($sxe['attr'])}. */
    public static boolean dimIssetKey(SxeRef ref, byte[] attrName) {
        return dimGetKey(ref, attrName) != null;
    }

    /** {@code empty($sxe['attr'])}. */
    public static boolean dimEmptyKey(SxeRef ref, byte[] attrName) {
        SxeRef d = dimGetKey(ref, attrName);
        return d == null || isNodeEmpty(firstNode(d));
    }

    /** php-src's {@code sxe_prop_dim_exists(..., check_empty=1)} emptiness rule on a resolved target node. */
    private static boolean isNodeEmpty(XmlNode n) {
        if (n == null) {
            return true;
        }
        if (n.type == XmlNode.ATTRIBUTE) {
            return n.value == null || n.value.isEmpty() || "0".equals(n.value);
        }
        if (n.type != XmlNode.ELEMENT) {
            return n.value == null || n.value.isEmpty() || "0".equals(n.value);
        }
        if (n.firstChild == null) {
            return true;
        }
        if (n.firstChild.next == null && n.firstChild.type == XmlNode.TEXT) {
            String v = n.firstChild.value;
            return v == null || v.isEmpty() || "0".equals(v);
        }
        return false;
    }

    /** {@code count($sxe)} for an element wrapper: its element children matching the filter. */
    public static long count(XmlNode element, String ns, boolean isPrefix) {
        long n = 0;
        for (XmlNode c = element.firstChild; c != null; c = c.next) {
            if (c.type == XmlNode.ELEMENT && matchNs(c, ns, isPrefix)) {
                n++;
            }
        }
        return n;
    }

    /** {@code count($sxe)} per {@link SxeRef.Kind} (element children, named/all child list, or attribute list). */
    public static long count(SxeRef ref) {
        if (ref == null || ref.node() == null) {
            return 0;
        }
        return switch (ref.kind()) {
            case ELEMENT -> ref.node().type == XmlNode.ELEMENT ? count(ref.node(), ref.ns(), ref.isPrefix()) : 0;
            case CHILD_LIST -> {
                if (ref.node().type != XmlNode.ELEMENT) {
                    yield 0L;
                }
                long n = 0;
                for (XmlNode c = ref.node().firstChild; c != null; c = c.next) {
                    if (c.type == XmlNode.ELEMENT
                            && (ref.name() == null || ref.name().equals(c.localName))
                            && matchNs(c, ref.ns(), ref.isPrefix())) {
                        n++;
                    }
                }
                yield n;
            }
            case ATTR_LIST -> {
                if (ref.node().type == XmlNode.ATTRIBUTE) {
                    boolean ok = (ref.name() == null || ref.name().equals(ref.node().localName))
                            && matchNs(ref.node(), ref.ns(), ref.isPrefix());
                    yield ok ? 1L : 0L;
                }
                if (ref.node().type != XmlNode.ELEMENT) {
                    yield 0L;
                }
                long n = 0;
                for (XmlNode a = ref.node().firstAttr; a != null; a = a.next) {
                    if ((ref.name() == null || ref.name().equals(a.localName))
                            && matchNs(a, ref.ns(), ref.isPrefix())) {
                        n++;
                    }
                }
                yield n;
            }
        };
    }

    /** Materializes {@code foreach ($sxe as $key => $value)} entries in document/attribute order, inheriting {@code (ns, isPrefix)}. */
    public static List<IterEntry> iterate(SxeRef ref) {
        if (ref == null || ref.node() == null) {
            return List.of();
        }
        List<IterEntry> out = new ArrayList<>();
        switch (ref.kind()) {
            case ELEMENT -> {
                if (ref.node().type == XmlNode.ELEMENT) {
                    for (XmlNode c = ref.node().firstChild; c != null; c = c.next) {
                        if (c.type == XmlNode.ELEMENT && matchNs(c, ref.ns(), ref.isPrefix())) {
                            out.add(new IterEntry(c.localName, SxeRef.of(c, ref.ns(), ref.isPrefix())));
                        }
                    }
                }
            }
            case CHILD_LIST -> {
                if (ref.node().type == XmlNode.ELEMENT) {
                    for (XmlNode c = ref.node().firstChild; c != null; c = c.next) {
                        if (c.type == XmlNode.ELEMENT
                                && (ref.name() == null || ref.name().equals(c.localName))
                                && matchNs(c, ref.ns(), ref.isPrefix())) {
                            out.add(new IterEntry(c.localName, SxeRef.of(c, ref.ns(), ref.isPrefix())));
                        }
                    }
                }
            }
            case ATTR_LIST -> {
                if (ref.node().type == XmlNode.ATTRIBUTE) {
                    if ((ref.name() == null || ref.name().equals(ref.node().localName))
                            && matchNs(ref.node(), ref.ns(), ref.isPrefix())) {
                        out.add(new IterEntry(
                                ref.node().localName, SxeRef.of(ref.node(), ref.ns(), ref.isPrefix())));
                    }
                } else if (ref.node().type == XmlNode.ELEMENT) {
                    for (XmlNode a = ref.node().firstAttr; a != null; a = a.next) {
                        if ((ref.name() == null || ref.name().equals(a.localName))
                                && matchNs(a, ref.ns(), ref.isPrefix())) {
                            out.add(new IterEntry(a.localName, SxeRef.of(a, ref.ns(), ref.isPrefix())));
                        }
                    }
                }
            }
        }
        return List.copyOf(out);
    }

    /** Creates a {@link SimpleXmlIterator} cursor over {@code ref}. */
    public static SimpleXmlIterator iterator(SxeRef ref) {
        return new SimpleXmlIterator(ref);
    }

    /**
     * {@code (string) $sxe} / {@code __toString()}: an element's direct text, CDATA and entity-ref children
     * concatenated (never descendants', unlike DOM's {@code textContent}); an attribute/comment/PI's value.
     */
    public static byte[] stringValue(XmlNode node) {
        if (node == null) {
            return new byte[0];
        }
        if (node.type == XmlNode.ATTRIBUTE || node.type == XmlNode.COMMENT
                || node.type == XmlNode.PI || node.type == XmlNode.TEXT || node.type == XmlNode.CDATA) {
            return XmlStrings.bytes(node.value == null ? "" : node.value);
        }
        if (node.type != XmlNode.ELEMENT) {
            return new byte[0];
        }
        StringBuilder sb = new StringBuilder();
        for (XmlNode c = node.firstChild; c != null; c = c.next) {
            if (c.type == XmlNode.TEXT || c.type == XmlNode.CDATA) {
                if (c.value != null) {
                    sb.append(c.value);
                }
            } else if (c.type == XmlNode.ENTITY_REF) {
                if (c.firstChild != null) {
                    sb.append(c.textContent());
                } else if (c.value != null) {
                    sb.append(c.value);
                }
            }
        }
        return XmlStrings.bytes(sb.toString());
    }

    /** {@code (string) $sxe} over an {@link SxeRef}. */
    public static byte[] stringValue(SxeRef ref) {
        return stringValue(firstNode(ref));
    }

    /** {@code (bool) $sxe}: php-src's {@code sxe_object_cast(_IS_BOOL)}. */
    public static boolean boolValue(SxeRef ref) {
        if (ref == null || ref.node() == null) {
            return false;
        }
        if (ref.kind() != SxeRef.Kind.ELEMENT) {
            return firstNode(ref) != null;
        }
        XmlNode n = ref.node();
        if (n.type != XmlNode.ELEMENT) {
            return true;
        }
        for (XmlNode a = n.firstAttr; a != null; a = a.next) {
            if (matchNs(a, ref.ns(), ref.isPrefix())) {
                return true;
            }
        }
        for (XmlNode c = n.firstChild; c != null; c = c.next) {
            if (c.type != XmlNode.ELEMENT || matchNs(c, ref.ns(), ref.isPrefix())) {
                return true;
            }
        }
        return false;
    }

    /** {@code (int) $sxe}: PHP string-to-long conversion of {@link #stringValue(SxeRef)}. */
    public static long intValue(SxeRef ref) {
        return SimpleXmlOps.phpStringToLong(XmlStrings.str(stringValue(ref)));
    }

    /** {@code (float) $sxe}: PHP string-to-double conversion of {@link #stringValue(SxeRef)}. */
    public static double floatValue(SxeRef ref) {
        return SimpleXmlOps.phpStringToDouble(XmlStrings.str(stringValue(ref)));
    }

    /** Byte-exact equality of {@code (string) $sxe} with {@code expected}. */
    public static boolean stringEquals(SxeRef ref, byte[] expected) {
        return expected != null && Arrays.equals(stringValue(ref), expected);
    }

    /** PHP {@code ==} loose comparison between {@code $sxe} and a PHP string (handles numeric strings like {@code '10' == '010'}). */
    public static boolean looseEqualsString(SxeRef ref, byte[] other) {
        if (other == null) {
            return stringValue(ref).length == 0;
        }
        return SimpleXmlOps.phpLooseEqualsStrings(XmlStrings.str(stringValue(ref)), XmlStrings.str(other));
    }

    /** php-src's {@code sxe_objects_compare}: 0 when two {@code SimpleXMLElement}s wrap the same {@code sxe->node}, else 1. */
    public static int compareRefs(SxeRef a, SxeRef b) {
        XmlNode na = a == null ? null : a.node();
        XmlNode nb = b == null ? null : b.node();
        if (na == null) {
            return nb == null ? 0 : 1;
        }
        return na == nb ? 0 : 1;
    }

    /** PHP {@code $a == $b} between two {@code SimpleXMLElement} objects. */
    public static boolean equalsRef(SxeRef a, SxeRef b) {
        return compareRefs(a, b) == 0;
    }

    // ---------------------------------------------------------------- serialization (asXML / saveXML)

    /**
     * {@code $sxe->asXML()}: the whole document (with declaration and trailing newline) when the node is the root
     * element, else the node alone (php-src checks {@code node->parent->type == XML_DOCUMENT_NODE}).
     */
    public static byte[] asXml(XmlBackend backend, XmlNode node) {
        if (node == null) {
            return null;
        }
        XmlDoc doc = node.doc;
        boolean whole = node.parent != null && node.parent.type == XmlNode.DOCUMENT;
        return backend.serialize(doc, whole ? doc : node, 0, false);
    }

    /** {@code $sxe->asXML()} over an {@link SxeRef}; returns {@code null} (PHP {@code false}) when no node matches. */
    public static byte[] asXml(XmlBackend backend, SxeRef ref) {
        XmlNode n = firstNode(ref);
        return n == null ? null : asXml(backend, n);
    }

    /** {@code SimpleXMLElement::saveXML()}: PHP alias of {@link #asXml(XmlBackend, SxeRef)}. */
    public static byte[] saveXml(XmlBackend backend, SxeRef ref) {
        return asXml(backend, ref);
    }

    // ---------------------------------------------------------------- namespaces & XPath

    /** {@code $sxe->getNamespaces(bool $recursive = false)}: prefixes -> URIs actually used on element/attributes. */
    public static Map<String, String> getNamespaces(SxeRef ref, boolean recursive) {
        return SimpleXmlOps.getNamespaces(ref, recursive);
    }

    /** {@code $sxe->getNamespaces(bool $recursive = false)} over a raw {@link XmlNode}. */
    public static Map<String, String> getNamespaces(XmlNode node, boolean recursive) {
        return SimpleXmlOps.getNamespaces(SxeRef.of(node), recursive);
    }

    /** {@code $sxe->getDocNamespaces(bool $recursive = false, bool $fromRoot = true)}: declared {@code xmlns} bindings. */
    public static Map<String, String> getDocNamespaces(SxeRef ref, boolean recursive, boolean fromRoot) {
        return SimpleXmlOps.getDocNamespaces(ref, recursive, fromRoot);
    }

    /** {@code $sxe->getDocNamespaces(bool $recursive = false, bool $fromRoot = true)} over a raw {@link XmlNode}. */
    public static Map<String, String> getDocNamespaces(XmlNode node, boolean recursive, boolean fromRoot) {
        return SimpleXmlOps.getDocNamespaces(SxeRef.of(node), recursive, fromRoot);
    }

    /** {@code $sxe->registerXPathNamespace(string $prefix, string $namespace)}: stores in a per-object prefix map. */
    public static boolean registerXPathNamespace(Map<String, String> namespaces, byte[] prefix, byte[] uri) {
        String p = prefix == null ? "" : XmlStrings.str(prefix);
        if (p.isEmpty()) {
            return false;
        }
        namespaces.put(p, uri == null ? "" : XmlStrings.str(uri));
        return true;
    }

    /** {@code $sxe->registerXPathNamespace(string $prefix, string $namespace)} directly on an {@link XmlXPath}. */
    public static boolean registerXPathNamespace(XmlXPath xpath, byte[] prefix, byte[] uri) {
        String p = prefix == null ? "" : XmlStrings.str(prefix);
        return xpath.registerNamespace(p, uri == null ? "" : XmlStrings.str(uri));
    }

    /**
     * Full {@code SimpleXMLElement::xpath(string $expression)} evaluation, distinguishing PHP {@code null} (when
     * {@code $sxe} points to no node), PHP {@code false} (syntax/namespace error or scalar XPath result, emitting
     * PHP 8.5.13's scalar warning to {@code warnings}), and {@code array<SimpleXMLElement>}.
     */
    public static XPathResult xpathResult(SxeRef ref, Map<String, String> registeredNamespaces, LibxmlState state,
            WarningSink warnings, byte[] expression) {
        XmlNode ctx = firstNode(ref);
        if (ctx == null) {
            return new XPathResult.Null();
        }
        XmlXPath xp = new XmlXPath(ctx.ownerDocument(), true);
        if (registeredNamespaces != null) {
            for (Map.Entry<String, String> e : registeredNamespaces.entrySet()) {
                xp.registerNamespace(e.getKey(), e.getValue());
            }
        }
        XmlXPath.Expression compiled = xp.compile(XmlStrings.str(expression), state);
        if (compiled == null) {
            return new XPathResult.False();
        }
        XmlXPath.Result eval = xp.evaluate(compiled, ctx, state, true);
        if (eval == null) {
            return new XPathResult.False();
        }
        switch (eval) {
            case XmlXPath.NumberResult ignored -> {
                SimpleXmlOps.warn(warnings, "XPath expression must return a node set, number returned");
                return new XPathResult.False();
            }
            case XmlXPath.StringResult ignored -> {
                SimpleXmlOps.warn(warnings, "XPath expression must return a node set, string returned");
                return new XPathResult.False();
            }
            case XmlXPath.BooleanResult ignored -> {
                SimpleXmlOps.warn(warnings, "XPath expression must return a node set, bool returned");
                return new XPathResult.False();
            }
            case XmlXPath.NodeSet set -> {
                List<SxeRef> out = new ArrayList<>(set.nodes().size());
                for (XmlNode n : set.nodes()) {
                    switch (n.type) {
                        case XmlNode.ELEMENT, XmlNode.ATTRIBUTE, XmlNode.COMMENT, XmlNode.PI -> out.add(SxeRef.of(n));
                        case XmlNode.TEXT -> {
                            if (n.parent != null
                                    && (n.parent.type == XmlNode.ELEMENT || n.parent.type == XmlNode.ATTRIBUTE)) {
                                out.add(SxeRef.of(n.parent));
                            }
                        }
                        default -> {
                            // DOCUMENT, HTML_DOCUMENT, CDATA, NAMESPACE_NODE, DOCTYPE, ENTITY_REF are skipped by php-src
                        }
                    }
                }
                return new XPathResult.Nodes(List.copyOf(out));
            }
        }
    }

    /** Convenience {@code $sxe->xpath($expression)}: matching {@link SxeRef}s, or {@code null} on error/scalar/missing. */
    public static List<SxeRef> xpath(SxeRef ref, Map<String, String> registeredNamespaces, LibxmlState state,
            byte[] expression) {
        XPathResult res = xpathResult(ref, registeredNamespaces, state, null, expression);
        return res instanceof XPathResult.Nodes nodes ? nodes.nodes() : null;
    }

    /** Convenience {@code $sxe->xpath($expression)} over a raw {@link XmlNode}. */
    public static List<SxeRef> xpath(XmlNode node, Map<String, String> registeredNamespaces, LibxmlState state,
            byte[] expression) {
        return xpath(SxeRef.of(node), registeredNamespaces, state, expression);
    }

    // ---------------------------------------------------------------- writing & unsetting

    /** {@code $sxe->prop = $value}. */
    public static void propertySet(SxeRef ref, byte[] propName, Object value) {
        SimpleXmlOps.propertySet(ref, null, propName, value);
    }

    /** {@code $sxe->prop = $value}, reporting duplicate-node warnings to {@code warnings}. */
    public static void propertySet(SxeRef ref, WarningSink warnings, byte[] propName, Object value) {
        SimpleXmlOps.propertySet(ref, warnings, propName, value);
    }

    /** {@code $sxe->c[] = $value}: appends a sibling element to a named {@link SxeRef.Kind#CHILD_LIST}. */
    public static SxeRef propertyAppend(SxeRef childList, Object value) {
        return SimpleXmlOps.propertyAppend(childList, value);
    }

    /** {@code $sxe[$index] = $value}. */
    public static void dimSetInt(SxeRef ref, long index, Object value) {
        SimpleXmlOps.dimSetInt(ref, null, index, value);
    }

    /** {@code $sxe[$index] = $value}, reporting out-of-range index warnings to {@code warnings}. */
    public static void dimSetInt(SxeRef ref, WarningSink warnings, long index, Object value) {
        SimpleXmlOps.dimSetInt(ref, warnings, index, value);
    }

    /** {@code $sxe['attr'] = $value}. */
    public static void dimSetKey(SxeRef ref, byte[] attrName, Object value) {
        SimpleXmlOps.dimSetKey(ref, null, attrName, value);
    }

    /** {@code $sxe['attr'] = $value}, reporting warnings to {@code warnings}. */
    public static void dimSetKey(SxeRef ref, WarningSink warnings, byte[] attrName, Object value) {
        SimpleXmlOps.dimSetKey(ref, warnings, attrName, value);
    }

    /** {@code unset($sxe->prop)}: detaches all matching child elements (or attribute on {@code ATTR_LIST}). */
    public static void propertyUnset(SxeRef ref, byte[] propName) {
        SimpleXmlOps.propertyUnset(ref, propName);
    }

    /** {@code unset($sxe[$index])}: detaches the indexed sibling or self-unsets {@code [0]} on an element. */
    public static void dimUnsetInt(SxeRef ref, long index) {
        SimpleXmlOps.dimUnsetInt(ref, index);
    }

    /** {@code unset($sxe['attr'])}: detaches the matching attribute. */
    public static void dimUnsetKey(SxeRef ref, byte[] attrName) {
        SimpleXmlOps.dimUnsetKey(ref, attrName);
    }

    /**
     * {@code $sxe->addChild(string $qualifiedName, ?string $value = null, ?string $namespace = null)}: appends a new
     * child element, reusing in-scope declarations via {@code xmlSearchNsByHref} rules and decoding entity references
     * in {@code value} via {@link XmlEntities}.
     */
    public static XmlNode addChild(XmlNode parent, byte[] qname, byte[] value, byte[] namespace) {
        return addChild(parent, null, qname, value, namespace);
    }

    /** As {@link #addChild(XmlNode, byte[], byte[], byte[])}, reporting unterminated-entity diagnostics to {@code state}. */
    public static XmlNode addChild(XmlNode parent, LibxmlState state, byte[] qname, byte[] value, byte[] namespace) {
        return SimpleXmlOps.addChildNode(parent, state, qname, value, namespace);
    }

    /** {@code $sxe->addChild(...)} over an {@link SxeRef}, reporting PHP warnings to {@code warnings}. */
    public static SxeRef addChild(SxeRef ref, LibxmlState state, WarningSink warnings, byte[] qname, byte[] value,
            byte[] namespace) {
        if (qname == null || qname.length == 0) {
            throw new IllegalArgumentException("Argument #1 ($qualifiedName) must not be empty");
        }
        XmlNode target = firstNode(ref);
        if (target == null || target.type != XmlNode.ELEMENT) {
            SimpleXmlOps.warn(warnings, "Cannot add child. Parent is not a permanent member of the XML tree");
            return null;
        }
        XmlNode created = SimpleXmlOps.addChildNode(target, state, qname, value, namespace);
        return SxeRef.of(created);
    }

    /** {@code $sxe->addAttribute(string $qualifiedName, string $value, ?string $namespace = null)} over an {@link XmlNode}. */
    public static XmlNode addAttribute(XmlNode element, byte[] qname, byte[] value, byte[] namespace) {
        return SimpleXmlOps.addAttributeNode(element, null, qname, value, namespace);
    }

    /** {@code $sxe->addAttribute(...)} over an {@link XmlNode}, reporting PHP warnings to {@code warnings}. */
    public static XmlNode addAttribute(XmlNode element, WarningSink warnings, byte[] qname, byte[] value,
            byte[] namespace) {
        return SimpleXmlOps.addAttributeNode(element, warnings, qname, value, namespace);
    }

    /** {@code $sxe->addAttribute(...)} over an {@link SxeRef}, reporting PHP warnings to {@code warnings}. */
    public static XmlNode addAttribute(SxeRef ref, WarningSink warnings, byte[] qname, byte[] value, byte[] namespace) {
        if (qname == null || qname.length == 0) {
            throw new IllegalArgumentException("Argument #1 ($qualifiedName) must not be empty");
        }
        XmlNode target = firstNode(ref);
        if (target != null && target.type == XmlNode.ATTRIBUTE) {
            target = target.parent;
        }
        if (target == null || target.type != XmlNode.ELEMENT) {
            SimpleXmlOps.warn(warnings, "Unable to locate parent Element");
            return null;
        }
        return SimpleXmlOps.addAttributeNode(target, warnings, qname, value, namespace);
    }

    // ---------------------------------------------------------------- property-table view (var_dump / (array) / json_encode)

    /** Builds php-src's {@code sxe_get_prop_hash} ordered property table for {@code ref}. */
    public static List<PropEntry> propertyTable(SxeRef ref) {
        return SimpleXmlProps.build(ref);
    }

    /** Builds php-src's {@code sxe_get_prop_hash} ordered property table for {@code node}. */
    public static List<PropEntry> propertyTable(XmlNode node) {
        return SimpleXmlProps.build(SxeRef.of(node));
    }

    /** Renders {@code json_encode($sxe)} (default PHP flags) from {@link #propertyTable(SxeRef)}. */
    public static String toJson(SxeRef ref) {
        return SimpleXmlProps.toJson(ref);
    }

    /** Renders {@code json_encode($sxe)} (default PHP flags) from {@link #propertyTable(XmlNode)}. */
    public static String toJson(XmlNode node) {
        return SimpleXmlProps.toJson(SxeRef.of(node));
    }
}
