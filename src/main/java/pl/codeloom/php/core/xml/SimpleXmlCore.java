package pl.codeloom.php.core.xml;

import java.util.ArrayList;
import java.util.List;

/**
 * ext/simplexml over the shared graph. A {@code SimpleXMLElement} wraps an element (or, for {@code $sxe['a']} /
 * {@code attributes()} iteration, an attribute) {@link XmlNode} of the very same graph DOM uses:
 * {@link #importDom} and {@link #exportDom} return the node itself, so mutations through either API are seen by the
 * other at once (php-src shares {@code php_libxml_node_object} the same way).
 *
 * <p>The adapter's SimpleXMLElement keeps, besides the node, php-src's iterator state: the namespace filter
 * ({@code nsprefix} + {@code isprefix}, from {@code children($ns, $isPrefix)} / {@code attributes(...)}) and whether it
 * stands for a child-name list ({@code $sxe->c}) or an attribute list. Those are parameters here.
 *
 * <p>Namespace filter ({@code match_ns} in php-src): with no filter (null) an element/attribute matches when it has
 * no namespace or an unprefixed (default) one; otherwise its prefix (isPrefix) or URI must equal the filter.
 *
 * <p>Step 1 (working): load, import/export identity, child / attribute reads, (string), asXML, addChild,
 * addAttribute, count. TODO(XML-3): xpath / registerXPathNamespace, getNamespaces / getDocNamespaces, getName,
 * offsetSet / unset / property writes ({@code $sxe->c = 'v'}, {@code unset($sxe->c[0])}), cast to bool / int /
 * float, var_dump / print_r / json_encode / (array) property tables, iteration order of mixed names,
 * SimpleXMLIterator, simplexml_load_file, the class_name argument, addChild entity semantics.
 */
public final class SimpleXmlCore {
    private SimpleXmlCore() {
    }

    // ---------------------------------------------------------------- loading and DOM interop

    /**
     * simplexml_load_string(string $data, ?string $class_name = SimpleXMLElement::class, int $options = 0, string
     * $namespace_or_prefix = "", bool $is_prefix = false) / new SimpleXMLElement($data, $options): the root
     * element to wrap, or null (PHP false; the constructor throws "String could not be parsed as XML" instead).
     * An empty $data gives false without any libxml error (php-src returns before parsing).
     */
    public static XmlNode loadString(XmlBackend backend, LibxmlState state, byte[] data, long options) {
        if (data.length == 0) {
            return null;
        }
        XmlDoc doc = backend.parseXml(data, (int) options, state, null);
        return doc == null ? null : doc.documentElement();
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

    /**
     * simplexml_import_dom(SimpleXMLElement|DOMNode $node): the node a SimpleXMLElement wraps, the same instance
     * (the document's root element for a DOMDocument). Null when there is none: for a non-element node php-src
     * throws TypeError "...must be of type SimpleXMLElement|DOMNode, ... given" / warns "Invalid Nodetype to
     * import" (adapter), for an empty document it returns null.
     */
    public static XmlNode importDom(XmlNode node) {
        if (node.type == XmlNode.DOCUMENT || node.type == XmlNode.HTML_DOCUMENT) {
            return ((XmlDoc) node).documentElement();
        }
        return node.type == XmlNode.ELEMENT || node.type == XmlNode.ATTRIBUTE ? node : null;
    }

    /**
     * dom_import_simplexml(SimpleXMLElement $node): DOMAttr|DOMElement over the same node. The adapter returns the
     * node's cached DOM wrapper ({@link XmlNode#wrapper}), so repeated imports are identical objects.
     */
    public static XmlNode exportDom(XmlNode node) {
        return node;
    }

    // ---------------------------------------------------------------- reading

    /** php-src's match_ns. */
    public static boolean matchNs(XmlNode node, String ns, boolean isPrefix) {
        if (ns == null) {
            return node.ns == null || node.ns.prefix == null;
        }
        if (node.ns == null) {
            return false;
        }
        return ns.equals(isPrefix ? node.ns.prefix : node.ns.uri);
    }

    /** $sxe->children($ns, $isPrefix): the element children matching the filter, in document order. */
    public static List<XmlNode> children(XmlNode element, String ns, boolean isPrefix) {
        List<XmlNode> out = new ArrayList<>();
        for (XmlNode c = element.firstChild; c != null; c = c.next) {
            if (c.type == XmlNode.ELEMENT && matchNs(c, ns, isPrefix)) {
                out.add(c);
            }
        }
        return out;
    }

    /** $sxe->name / $sxe->name[i]: the element children called name (local name) that match the filter. */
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

    /** $sxe['name']: the attribute node (local name, filter as for elements), or null. */
    public static XmlNode attribute(XmlNode element, byte[] name, String ns, boolean isPrefix) {
        String n = XmlStrings.str(name);
        for (XmlNode a = element.firstAttr; a != null; a = a.next) {
            if (n.equals(a.localName) && matchNs(a, ns, isPrefix)) {
                return a;
            }
        }
        return null;
    }

    /** $sxe->attributes($ns, $isPrefix). */
    public static List<XmlNode> attributes(XmlNode element, String ns, boolean isPrefix) {
        List<XmlNode> out = new ArrayList<>();
        for (XmlNode a = element.firstAttr; a != null; a = a.next) {
            if (matchNs(a, ns, isPrefix)) {
                out.add(a);
            }
        }
        return out;
    }

    /**
     * (string) $sxe: an element's direct text and CDATA children concatenated (not its descendants', unlike DOM's
     * textContent); an attribute's value.
     */
    public static byte[] stringValue(XmlNode node) {
        if (node.type == XmlNode.ATTRIBUTE) {
            return XmlStrings.bytes(node.value == null ? "" : node.value);
        }
        StringBuilder sb = new StringBuilder();
        for (XmlNode c = node.firstChild; c != null; c = c.next) {
            if (c.type == XmlNode.TEXT || c.type == XmlNode.CDATA) {
                sb.append(c.value);
            }
        }
        return XmlStrings.bytes(sb.toString());
    }

    /** count($sxe) for an element wrapper: its element children matching the filter. */
    public static long count(XmlNode element, String ns, boolean isPrefix) {
        long n = 0;
        for (XmlNode c = element.firstChild; c != null; c = c.next) {
            if (c.type == XmlNode.ELEMENT && matchNs(c, ns, isPrefix)) {
                n++;
            }
        }
        return n;
    }

    /**
     * $sxe->asXML(): the whole document (with declaration and trailing newline) when the node is the root element,
     * else the node alone (php-src checks {@code node->parent->type == XML_DOCUMENT_NODE}).
     */
    public static byte[] asXml(XmlBackend backend, XmlNode node) {
        XmlDoc doc = node.doc;
        boolean whole = node.parent != null && node.parent.type == XmlNode.DOCUMENT;
        return backend.serialize(doc, whole ? doc : node, 0, false);
    }

    // ---------------------------------------------------------------- writing

    /**
     * $sxe->addChild(string $qualifiedName, ?string $value = null, ?string $namespace = null): the new element
     * (appended last). Entity references in {@code value} are decoded via {@link XmlEntities} (xmlStringGetNodeList).
     * TODO(XML-3): exact reuse rules of an in-scope declaration (xmlSearchNsByHref).
     */
    public static XmlNode addChild(XmlNode parent, byte[] qname, byte[] value, byte[] namespace) {
        return addChild(parent, null, qname, value, namespace);
    }

    /** As {@link #addChild(XmlNode, byte[], byte[], byte[])}, reporting unterminated-entity diagnostics to {@code state}. */
    public static XmlNode addChild(XmlNode parent, LibxmlState state, byte[] qname, byte[] value, byte[] namespace) {
        String name = XmlStrings.str(qname);
        XmlNode e = parent.doc.createElement(name);
        if (namespace != null) {
            String uri = XmlStrings.str(namespace);
            int colon = name.indexOf(':');
            String prefix = colon > 0 ? name.substring(0, colon) : null;
            XmlNamespace inScope = parent.lookupNamespace(prefix);
            e.ns = inScope != null && inScope.uri.equals(uri) ? inScope : e.declareNamespace(prefix, uri);
        } else {
            e.ns = parent.ns != null && parent.ns.prefix == null ? parent.ns : null;
        }
        if (value != null && value.length > 0) {
            XmlEntities.appendDecodedValue(parent.doc, state, e, XmlStrings.str(value));
        }
        parent.appendChild(e);
        return e;
    }

    /**
     * $sxe->addAttribute(string $qualifiedName, string $value, ?string $namespace = null): void. Returns the new
     * attribute, or null when one of that name exists (php-src warns "Attribute already exists").
     */
    public static XmlNode addAttribute(XmlNode element, byte[] qname, byte[] value, byte[] namespace) {
        String name = XmlStrings.str(qname);
        if (element.attribute(name) != null) {
            return null;
        }
        XmlNode a = element.doc.createAttribute(name, XmlStrings.str(value));
        if (namespace != null) {
            String uri = XmlStrings.str(namespace);
            int colon = name.indexOf(':');
            String prefix = colon > 0 ? name.substring(0, colon) : null;
            XmlNamespace inScope = element.lookupNamespace(prefix);
            a.ns = inScope != null && inScope.uri.equals(uri) ? inScope : element.declareNamespace(prefix, uri);
        }
        element.addAttribute(a);
        return a;
    }
}
