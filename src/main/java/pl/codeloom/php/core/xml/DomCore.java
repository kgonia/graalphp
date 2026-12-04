package pl.codeloom.php.core.xml;

import java.util.ArrayList;
import java.util.List;

/**
 * ext/dom over the shared graph: the semantics of {@code DOMDocument}, {@code DOMNode}, {@code DOMElement},
 * {@code DOMAttr}, {@code DOMCharacterData}/{@code DOMText}/{@code DOMCdataSection}/{@code DOMComment},
 * {@code DOMNodeList} and {@code DOMNamedNodeMap} as PHP 8.5.13 has them. Each PHP object wraps one {@link XmlNode}
 * (the adapter caches it in {@link XmlNode#wrapper}, giving php-src's identity: {@code $a->firstChild ===
 * $a->firstChild}); a DOMDocument wraps an {@link XmlDoc}.
 *
 * <p>Values cross the boundary as PHP strings (byte[], UTF-8). Errors that PHP throws as {@code DOMException} are
 * {@link DomException}s; PHP {@code ValueError}s are {@link IllegalArgumentException}s whose message is the text after
 * "Class::method(): " ({@code "Argument #1 ($source) must not be empty"}). libxml2 diagnostics go to the
 * {@link LibxmlState}.
 *
 * <p>Step 1 (vertical slice, working): loadXML, saveXML, node factories, appendChild / insertBefore / removeChild /
 * replaceChild / cloneNode / importNode, child and attribute reads and writes, textContent, getElementsByTagName.
 * loadHTML / saveHTML are in (XML-2b). TODO(XML-2): load / save (files through the streams layer), createElementNS / setAttributeNS /
 * getElementsByTagNameNS / lookupNamespaceURI, getElementById, normalize, namespace reconciliation on moves, live
 * DOMNodeList / DOMNamedNodeMap views, C14N, validate / schemaValidate, the PHP 8.4 DOM\ classes.
 */
public final class DomCore {
    private DomCore() {
    }

    // ---------------------------------------------------------------- DOMDocument

    /** new DOMDocument(string $version = "1.0", string $encoding = ""). */
    public static XmlDoc createDocument(byte[] version, byte[] encoding) {
        XmlDoc doc = new XmlDoc();
        doc.version = version == null ? "1.0" : XmlStrings.str(version);
        doc.encoding = encoding == null || encoding.length == 0 ? null : XmlStrings.str(encoding);
        return doc;
    }

    /**
     * DOMDocument::loadXML(string $source, int $options = 0): bool. Returns the newly parsed document (the adapter
     * makes it the DOMDocument's document, as php-src replaces {@code intern->document}) or null for false.
     *
     * @throws IllegalArgumentException for an empty source (PHP ValueError)
     */
    public static XmlDoc loadXml(XmlBackend backend, LibxmlState state, byte[] source, long options) {
        if (source.length == 0) {
            throw new IllegalArgumentException("Argument #1 ($source) must not be empty");
        }
        return backend.parseXml(source, (int) options, state, null);
    }

    /**
     * DOMDocument::loadHTML(string $source, int $options = 0): bool: libxml2's tolerant HTML 4 parser. Returns the
     * newly parsed HTML document (the adapter makes it the DOMDocument's document; libxml2 diagnostics are in {@code
     * state}); php-src returns true even when errors were reported.
     *
     * @throws IllegalArgumentException for an empty source (PHP ValueError)
     */
    public static XmlDoc loadHtml(XmlBackend backend, LibxmlState state, byte[] source, long options) {
        if (source.length == 0) {
            throw new IllegalArgumentException("Argument #1 ($source) must not be empty");
        }
        return backend.parseHtml(source, (int) options, state, null);
    }

    /**
     * DOMDocument::saveXML(?DOMNode $node = null, int $options = 0): string|false. {@code node} must belong to the
     * document ({@link DomException#WRONG_DOCUMENT_ERR} otherwise); {@code formatOutput} is
     * DOMDocument::$formatOutput.
     */
    public static byte[] saveXml(XmlBackend backend, XmlDoc doc, XmlNode node, long options, boolean formatOutput) {
        if (node != null && node.doc != doc) {
            throw new DomException(DomException.WRONG_DOCUMENT_ERR);
        }
        return backend.serialize(doc, node, (int) options, formatOutput);
    }

    /**
     * DOMDocument::saveHTML(?DOMNode $node = null): string|false. {@code node} must belong to the document
     * ({@link DomException#WRONG_DOCUMENT_ERR} otherwise); {@code formatOutput} is DOMDocument::$formatOutput.
     */
    public static byte[] saveHtml(XmlBackend backend, XmlDoc doc, XmlNode node, boolean formatOutput) {
        if (node != null && node.doc != doc) {
            throw new DomException(DomException.WRONG_DOCUMENT_ERR);
        }
        return backend.serializeHtml(doc, node, formatOutput);
    }

    /** DOMDocument::$documentElement. */
    public static XmlNode documentElement(XmlDoc doc) {
        return doc.documentElement();
    }

    // ---------------------------------------------------------------- factories

    /**
     * DOMDocument::createElement(string $localName, string $value = ""). TODO(XML-2): php-src passes {@code value} to
     * xmlNewDocNode, which parses entity references in it ("unterminated entity reference" warnings).
     */
    public static XmlNode createElement(XmlDoc doc, byte[] name, byte[] value) {
        String n = XmlStrings.str(name);
        if (!XmlStrings.isName(n)) {
            throw new DomException(DomException.INVALID_CHARACTER_ERR);
        }
        XmlNode e = doc.createElement(n);
        if (value != null && value.length > 0) {
            e.appendChild(doc.createText(XmlStrings.str(value)));
        }
        return e;
    }

    public static XmlNode createTextNode(XmlDoc doc, byte[] data) {
        return doc.createText(XmlStrings.str(data));
    }

    public static XmlNode createComment(XmlDoc doc, byte[] data) {
        return doc.createComment(XmlStrings.str(data));
    }

    public static XmlNode createCdataSection(XmlDoc doc, byte[] data) {
        return doc.createCdata(XmlStrings.str(data));
    }

    public static XmlNode createProcessingInstruction(XmlDoc doc, byte[] target, byte[] data) {
        String t = XmlStrings.str(target);
        if (!XmlStrings.isName(t)) {
            throw new DomException(DomException.INVALID_CHARACTER_ERR);
        }
        return doc.createProcessingInstruction(t, data == null ? "" : XmlStrings.str(data));
    }

    public static XmlNode createAttribute(XmlDoc doc, byte[] name) {
        String n = XmlStrings.str(name);
        if (!XmlStrings.isName(n)) {
            throw new DomException(DomException.INVALID_CHARACTER_ERR);
        }
        return doc.createAttribute(n, "");
    }

    public static XmlNode createDocumentFragment(XmlDoc doc) {
        return doc.createFragment();
    }

    /** DOMDocument::importNode(DOMNode $node, bool $deep = false): a copy owned by doc. */
    public static XmlNode importNode(XmlDoc doc, XmlNode node, boolean deep) {
        if (node.type == XmlNode.DOCUMENT || node.type == XmlNode.HTML_DOCUMENT || node.type == XmlNode.DOCTYPE) {
            throw new DomException(DomException.NOT_SUPPORTED_ERR);
        }
        return node.copy(doc, deep);
    }

    /** DOMDocument::adoptNode(DOMNode $node): the node itself, now owned by doc. */
    public static XmlNode adoptNode(XmlDoc doc, XmlNode node) {
        if (node.type == XmlNode.DOCUMENT || node.type == XmlNode.HTML_DOCUMENT || node.type == XmlNode.DOCTYPE) {
            throw new DomException(DomException.NOT_SUPPORTED_ERR);
        }
        return doc.adopt(node);
    }

    // ---------------------------------------------------------------- DOMNode: tree

    /** DOMNode::appendChild(DOMNode $node): the appended node (moved if attached elsewhere). */
    public static XmlNode appendChild(XmlNode parent, XmlNode child) {
        checkInsert(parent, child);
        return parent.appendChild(child);
    }

    /** DOMNode::insertBefore(DOMNode $node, ?DOMNode $child = null). */
    public static XmlNode insertBefore(XmlNode parent, XmlNode child, XmlNode ref) {
        checkInsert(parent, child);
        if (ref != null && ref.parent != parent) {
            throw new DomException(DomException.NOT_FOUND_ERR);
        }
        return ref == child ? child : parent.insertBefore(child, ref);
    }

    /** DOMNode::removeChild(DOMNode $child): the removed node. */
    public static XmlNode removeChild(XmlNode parent, XmlNode child) {
        if (child.parent != parent || child.type == XmlNode.ATTRIBUTE) {
            throw new DomException(DomException.NOT_FOUND_ERR);
        }
        child.detach();
        return child;
    }

    /** DOMNode::replaceChild(DOMNode $node, DOMNode $child): the replaced (old) child. */
    public static XmlNode replaceChild(XmlNode parent, XmlNode node, XmlNode old) {
        if (old.parent != parent) {
            throw new DomException(DomException.NOT_FOUND_ERR);
        }
        checkInsert(parent, node);
        if (node != old) {
            parent.insertBefore(node, old);
            old.detach();
        }
        return old;
    }

    /** DOMNode::cloneNode(bool $deep = false). */
    public static XmlNode cloneNode(XmlNode node, boolean deep) {
        return node.copy(node.doc, deep);
    }

    private static void checkInsert(XmlNode parent, XmlNode child) {
        if (!parent.acceptsChild(child)) {
            throw new DomException(DomException.HIERARCHY_REQUEST_ERR);
        }
        XmlDoc owner = parent.type == XmlNode.DOCUMENT || parent.type == XmlNode.HTML_DOCUMENT ? (XmlDoc) parent : parent.doc;
        if (child.doc != owner) {
            throw new DomException(DomException.WRONG_DOCUMENT_ERR);
        }
        // TODO(XML-2): a document accepts one element child and one doctype (php-src's dom_node_check_legacy_insertion)
        // TODO(XML-2): dom_reconcile_ns on the moved subtree (prefixes declared outside it)
    }

    /** DOMNode::$childNodes as a snapshot (TODO(XML-2): a live DOMNodeList view over the parent). */
    public static List<XmlNode> childNodes(XmlNode node) {
        List<XmlNode> out = new ArrayList<>();
        for (XmlNode c = node.firstChild; c != null; c = c.next) {
            out.add(c);
        }
        return out;
    }

    /** DOMElement::getElementsByTagName / DOMDocument::getElementsByTagName: descendants by qualified name or "*". */
    public static List<XmlNode> getElementsByTagName(XmlNode root, byte[] qname) {
        String name = XmlStrings.str(qname);
        boolean any = name.equals("*");
        List<XmlNode> out = new ArrayList<>();
        XmlNode n = root.firstChild;
        while (n != null) {
            if (n.type == XmlNode.ELEMENT && (any || name.equals(n.name))) {
                out.add(n);
            }
            n = nextInTree(n, root);
        }
        return out;
    }

    /** Pre-order successor of n within root (descending into elements only), or null. */
    static XmlNode nextInTree(XmlNode n, XmlNode root) {
        if (n.type == XmlNode.ELEMENT && n.firstChild != null) {
            return n.firstChild;
        }
        while (n != null && n != root) {
            if (n.next != null) {
                return n.next;
            }
            n = n.parent;
        }
        return null;
    }

    /** DOMDocument::getElementById. TODO(XML-2): ID-typed attributes (DTD, xml:id, setIdAttribute). */
    public static XmlNode getElementById(XmlDoc doc, byte[] id) {
        throw new UnsupportedOperationException("TODO(XML-2): DOMDocument::getElementById");
    }

    // ---------------------------------------------------------------- DOMNode: properties

    /** DOMNode::$nodeName. */
    public static byte[] nodeName(XmlNode n) {
        return XmlStrings.bytes(switch (n.type) {
            case XmlNode.TEXT -> "#text";
            case XmlNode.CDATA -> "#cdata-section";
            case XmlNode.COMMENT -> "#comment";
            case XmlNode.DOCUMENT, XmlNode.HTML_DOCUMENT -> "#document";
            case XmlNode.FRAGMENT -> "#document-fragment";
            default -> n.name == null ? "" : n.name;
        });
    }

    /** DOMNode::$nodeValue: the data of character nodes, PIs and attributes; null otherwise. */
    public static byte[] nodeValue(XmlNode n) {
        return switch (n.type) {
            case XmlNode.TEXT, XmlNode.CDATA, XmlNode.COMMENT, XmlNode.PI, XmlNode.ATTRIBUTE -> XmlStrings.bytes(
                    n.value == null ? "" : n.value);
            default -> null;
        };
    }

    /** DOMNode::$textContent. */
    public static byte[] textContent(XmlNode n) {
        return XmlStrings.bytes(n.textContent());
    }

    /** DOMNode::$textContent = $value. */
    public static void setTextContent(XmlNode n, byte[] value) {
        n.setTextContent(XmlStrings.str(value));
    }

    // ---------------------------------------------------------------- DOMElement: attributes

    /** DOMElement::getAttribute(string $qualifiedName): string ("" when absent; xmlns / xmlns:p read declarations). */
    public static byte[] getAttribute(XmlNode e, byte[] qname) {
        String name = XmlStrings.str(qname);
        String v = e.attributeValue(name);
        if (v == null && (name.equals("xmlns") || name.startsWith("xmlns:"))) {
            String prefix = name.length() == 5 ? null : name.substring(6);
            for (XmlNamespace d = e.nsDefs; d != null; d = d.next) {
                if (prefix == null ? d.prefix == null : prefix.equals(d.prefix)) {
                    v = d.uri;
                    break;
                }
            }
        }
        return XmlStrings.bytes(v == null ? "" : v);
    }

    /** DOMElement::hasAttribute(string $qualifiedName). */
    public static boolean hasAttribute(XmlNode e, byte[] qname) {
        return e.attribute(XmlStrings.str(qname)) != null;
    }

    /**
     * DOMElement::setAttribute(string $qualifiedName, string $value): the attribute node. TODO(XML-2): xmlns /
     * xmlns:p names create namespace declarations as in php-src.
     */
    public static XmlNode setAttribute(XmlNode e, byte[] qname, byte[] value) {
        String name = XmlStrings.str(qname);
        if (!XmlStrings.isName(name)) {
            throw new DomException(DomException.INVALID_CHARACTER_ERR);
        }
        return e.setAttribute(name, XmlStrings.str(value));
    }

    /** DOMElement::removeAttribute(string $qualifiedName): bool. */
    public static boolean removeAttribute(XmlNode e, byte[] qname) {
        return e.removeAttribute(XmlStrings.str(qname));
    }

    /** DOMElement::getAttributeNode(string $qualifiedName): DOMAttr|false (null = false). */
    public static XmlNode getAttributeNode(XmlNode e, byte[] qname) {
        return e.attribute(XmlStrings.str(qname));
    }

    /** DOMNode::$attributes as a snapshot (TODO(XML-2): a live DOMNamedNodeMap). */
    public static List<XmlNode> attributes(XmlNode e) {
        List<XmlNode> out = new ArrayList<>();
        for (XmlNode a = e.firstAttr; a != null; a = a.next) {
            out.add(a);
        }
        return out;
    }

    // ---------------------------------------------------------------- DOMXPath

    /** new DOMXPath(DOMDocument $document, bool $registerNodeNS = true). */
    public static XmlXPath createXPath(XmlDoc doc, boolean registerNodeNs) {
        return new XmlXPath(doc, registerNodeNs);
    }

    /** DOMXPath::registerNamespace(string $prefix, string $namespace): bool. */
    public static boolean xpathRegisterNamespace(XmlXPath xpath, byte[] prefix, byte[] uri) {
        return xpath.registerNamespace(XmlStrings.str(prefix), XmlStrings.str(uri));
    }

    /** DOMXPath::registerPhpFunctions(): routes every non-core function call to {@code functions}. */
    public static void xpathRegisterPhpFunctions(XmlXPath xpath, XmlXPath.Functions functions) {
        xpath.registerFunctions(functions);
    }

    /**
     * DOMXPath::query(string $expression, ?DOMNode $contextNode = null, bool $registerNodeNS = true): the matching
     * nodes in document order, an empty list for a scalar result (PHP 8 returns an empty DOMNodeList), or null (PHP
     * false) after a libxml2 diagnostic went to {@code state}.
     */
    public static List<XmlNode> xpathQuery(XmlXPath xpath, LibxmlState state, byte[] expression, XmlNode context,
            boolean registerNodeNs) {
        XmlXPath.Result r = xpathEvaluate(xpath, state, expression, context, registerNodeNs);
        if (r == null) {
            return null;
        }
        if (r instanceof XmlXPath.NodeSet set) {
            return set.nodes();
        }
        return new ArrayList<>();
    }

    /**
     * DOMXPath::evaluate(string $expression, ?DOMNode $contextNode = null, bool $registerNodeNS = true): the typed
     * result (node-set, number, string, boolean), or null (PHP false) after a diagnostic went to {@code state}.
     */
    public static XmlXPath.Result xpathEvaluate(XmlXPath xpath, LibxmlState state, byte[] expression, XmlNode context,
            boolean registerNodeNs) {
        XmlXPath.Expression compiled = xpath.compile(XmlStrings.str(expression), state);
        if (compiled == null) {
            return null;
        }
        return xpath.evaluate(compiled, context, state, registerNodeNs);
    }
}
