package pl.codeloom.php.core.xml;

import java.util.ArrayList;
import java.util.List;

/**
 * One node of the shared XML graph: what libxml2's {@code xmlNode} / {@code xmlAttr} is to php-src. ext/dom's
 * {@code DOMNode}, ext/simplexml's {@code SimpleXMLElement} and {@code DOMXPath} all wrap the very same instances,
 * so a mutation through one API is immediately visible through the other ({@code dom_import_simplexml} and
 * {@code simplexml_import_dom} return a wrapper of the same node, never a copy).
 *
 * <p>The layout is deliberately flat and pointer-based (parent / first / last / previous / next, a separate attribute
 * chain and a separate namespace-declaration chain, exactly like libxml2) so that sibling walks, appends and removals
 * are O(1) and nothing of {@code org.w3c.dom} is involved. Node type codes are the DOM / libxml2 integers PHP
 * exposes as {@code DOMNode::$nodeType} ({@code XML_ELEMENT_NODE} = 1, ...).
 *
 * <p>Strings are Java strings (libxml2's internal UTF-8, decoded): the PHP-facing cores ({@link DomCore},
 * {@link SimpleXmlCore}) convert at their byte[] boundary.
 *
 * <p>Not thread-safe: a graph belongs to one request.
 */
public class XmlNode {
    /** XML_ELEMENT_NODE. */
    public static final int ELEMENT = 1;
    /** XML_ATTRIBUTE_NODE. */
    public static final int ATTRIBUTE = 2;
    /** XML_TEXT_NODE. */
    public static final int TEXT = 3;
    /** XML_CDATA_SECTION_NODE. */
    public static final int CDATA = 4;
    /** XML_ENTITY_REF_NODE (kept unexpanded when LIBXML_NOENT is not given and the entity is declared). */
    public static final int ENTITY_REF = 5;
    /** XML_PI_NODE. */
    public static final int PI = 7;
    /** XML_COMMENT_NODE. */
    public static final int COMMENT = 8;
    /** XML_DOCUMENT_NODE. */
    public static final int DOCUMENT = 9;
    /** XML_DOCUMENT_TYPE_NODE. */
    public static final int DOCTYPE = 10;
    /** XML_DOCUMENT_FRAG_NODE. */
    public static final int FRAGMENT = 11;
    /** XML_HTML_DOCUMENT_NODE (a document made by loadHTML). */
    public static final int HTML_DOCUMENT = 13;

    /** One of the type codes above. */
    public final int type;
    /** The owner document (null only for an {@link XmlDoc} under construction; a document owns itself). */
    XmlDoc doc;

    XmlNode parent;
    XmlNode firstChild;
    XmlNode lastChild;
    XmlNode prev;
    XmlNode next;
    /** Element only: the attribute chain (ATTRIBUTE nodes linked through prev/next, parent = the element). */
    XmlNode firstAttr;
    /** Element only: the namespace declarations made on this element ({@code xmlns}/{@code xmlns:p}), in order. */
    XmlNamespace nsDefs;

    /** Qualified name (element, attribute), PI target, doctype or entity name; null for text, comment, ... */
    String name;
    /** Local part of {@link #name}; equals name when there is no prefix. */
    String localName;
    /** Bound namespace of an element / attribute (null: no namespace). */
    XmlNamespace ns;
    /** Text, CDATA, comment, PI data, attribute value, or an entity reference's replacement text. */
    String value;
    /** 1-based source line the parser saw the node at (DOMNode::getLineNo()); 0 when created by script. */
    int line;
    /**
     * The adapter's wrapper (the one DOMNode / B1 internal object for this node): php-src's {@code node->_private}.
     * The core never reads it; it is what keeps {@code $a->firstChild === $a->firstChild} true.
     */
    public Object wrapper;

    protected XmlNode(int type, XmlDoc doc) {
        this.type = type;
        this.doc = doc;
    }

    // ---------------------------------------------------------------- accessors

    public final int type() {
        return type;
    }

    public final XmlDoc ownerDocument() {
        return doc;
    }

    public final XmlNode parent() {
        return parent;
    }

    public final XmlNode firstChild() {
        return firstChild;
    }

    public final XmlNode lastChild() {
        return lastChild;
    }

    public final XmlNode previousSibling() {
        return prev;
    }

    public final XmlNode nextSibling() {
        return next;
    }

    public final XmlNode firstAttribute() {
        return firstAttr;
    }

    public final XmlNamespace namespaceDeclarations() {
        return nsDefs;
    }

    public final String name() {
        return name;
    }

    public final String localName() {
        return localName;
    }

    public final XmlNamespace namespace() {
        return ns;
    }

    public final String namespaceUri() {
        return ns == null ? null : ns.uri;
    }

    public final String prefix() {
        return ns == null ? null : ns.prefix;
    }

    public final String value() {
        return value;
    }

    public final int line() {
        return line;
    }

    public final boolean isElement() {
        return type == ELEMENT;
    }

    /** Whether this node holds character data (text or CDATA): what SimpleXML's (string) cast concatenates. */
    public final boolean isCharacterData() {
        return type == TEXT || type == CDATA;
    }

    public final void setValue(String value) {
        this.value = value;
    }

    /** Sets the bound namespace (the caller has made sure it is declared in scope or will be reconciled). */
    public final void setNamespace(XmlNamespace ns) {
        this.ns = ns;
    }

    // ---------------------------------------------------------------- children

    /** The element children in document order (SimpleXML's children(), getElementsByTagName's level one). */
    public final List<XmlNode> elementChildren() {
        List<XmlNode> out = new ArrayList<>();
        for (XmlNode c = firstChild; c != null; c = c.next) {
            if (c.type == ELEMENT) {
                out.add(c);
            }
        }
        return out;
    }

    public final int childCount() {
        int n = 0;
        for (XmlNode c = firstChild; c != null; c = c.next) {
            n++;
        }
        return n;
    }

    /** DOMNode::$textContent: the concatenated text of the subtree (comments and PIs excluded below an element). */
    public String textContent() {
        switch (type) {
            case TEXT, CDATA, COMMENT, PI, ATTRIBUTE:
                return value == null ? "" : value;
            default:
                StringBuilder sb = new StringBuilder();
                appendText(this, sb);
                return sb.toString();
        }
    }

    private static void appendText(XmlNode node, StringBuilder sb) {
        for (XmlNode c = node.firstChild; c != null; c = c.next) {
            if (c.type == TEXT || c.type == CDATA) {
                sb.append(c.value);
            } else if (c.type == ENTITY_REF) {
                // the replacement text (TODO(XML-2): entities whose replacement holds markup get child nodes)
                if (c.value != null) {
                    sb.append(c.value);
                }
            } else if (c.type == ELEMENT) {
                appendText(c, sb);
            }
        }
    }

    /** DOMNode::$textContent = s: drops every child and adds one text node (none for ""). */
    public void setTextContent(String text) {
        if (type == TEXT || type == CDATA || type == COMMENT || type == PI || type == ATTRIBUTE) {
            value = text;
            return;
        }
        while (firstChild != null) {
            firstChild.detach();
        }
        if (!text.isEmpty()) {
            appendChild(doc.createText(text));
        }
    }

    // ---------------------------------------------------------------- tree mutation (DOM semantics)

    /** Whether {@code child} may be inserted here without a hierarchy error (DOM's HIERARCHY_REQUEST_ERR). */
    public final boolean acceptsChild(XmlNode child) {
        if (child.type == ATTRIBUTE || child.type == DOCUMENT || child.type == HTML_DOCUMENT) {
            return false;
        }
        if (type != ELEMENT && type != DOCUMENT && type != HTML_DOCUMENT && type != FRAGMENT) {
            return false;
        }
        for (XmlNode up = this; up != null; up = up.parent) {
            if (up == child) {
                return false;
            }
        }
        return true;
    }

    /**
     * Appends {@code child} as the last child (moving it if it already has a parent; a fragment's children are moved
     * in its place). The caller has checked {@link #acceptsChild} and the owner document (DOM's WRONG_DOCUMENT_ERR,
     * or an adopt). Returns the appended node.
     */
    public final XmlNode appendChild(XmlNode child) {
        return insertBefore(child, null);
    }

    /** Inserts {@code child} before {@code ref} (null: append); {@code ref} must be a child of this node. */
    public final XmlNode insertBefore(XmlNode child, XmlNode ref) {
        if (child.type == FRAGMENT) {
            while (child.firstChild != null) {
                insertBefore(child.firstChild, ref);
            }
            return child;
        }
        child.detach();
        child.parent = this;
        if (ref == null) {
            child.prev = lastChild;
            if (lastChild != null) {
                lastChild.next = child;
            } else {
                firstChild = child;
            }
            lastChild = child;
        } else {
            child.next = ref;
            child.prev = ref.prev;
            if (ref.prev != null) {
                ref.prev.next = child;
            } else {
                firstChild = child;
            }
            ref.prev = child;
        }
        return child;
    }

    /** Unlinks this node from its parent (or its element, for an attribute); it stays owned by its document. */
    public final void detach() {
        XmlNode p = parent;
        if (p == null) {
            return;
        }
        if (type == ATTRIBUTE) {
            if (p.firstAttr == this) {
                p.firstAttr = next;
            }
        } else {
            if (p.firstChild == this) {
                p.firstChild = next;
            }
            if (p.lastChild == this) {
                p.lastChild = prev;
            }
        }
        if (prev != null) {
            prev.next = next;
        }
        if (next != null) {
            next.prev = prev;
        }
        parent = null;
        prev = null;
        next = null;
    }

    // ---------------------------------------------------------------- attributes

    /** The attribute named {@code qname} (qualified-name match, as DOMElement::getAttributeNode), or null. */
    public final XmlNode attribute(String qname) {
        for (XmlNode a = firstAttr; a != null; a = a.next) {
            if (a.name.equals(qname)) {
                return a;
            }
        }
        return null;
    }

    /** The attribute with local name {@code local} in namespace {@code uri} (null/"" = no namespace), or null. */
    public final XmlNode attributeNs(String uri, String local) {
        boolean none = uri == null || uri.isEmpty();
        for (XmlNode a = firstAttr; a != null; a = a.next) {
            if (!a.localName.equals(local)) {
                continue;
            }
            String au = a.namespaceUri();
            if (none ? au == null : uri.equals(au)) {
                return a;
            }
        }
        return null;
    }

    /** The attribute value, or null when absent. */
    public final String attributeValue(String qname) {
        XmlNode a = attribute(qname);
        return a == null ? null : a.value;
    }

    /** Sets (creating if needed, appended last) the no-namespace attribute {@code qname}; returns it. */
    public final XmlNode setAttribute(String qname, String value) {
        XmlNode a = attribute(qname);
        if (a == null) {
            a = doc.createAttribute(qname, value);
            addAttribute(a);
        } else {
            a.value = value;
        }
        return a;
    }

    /** Links an attribute node last in the chain (the caller ensured no duplicate of its name exists). */
    public final void addAttribute(XmlNode attr) {
        attr.detach();
        attr.parent = this;
        if (firstAttr == null) {
            firstAttr = attr;
            return;
        }
        XmlNode last = firstAttr;
        while (last.next != null) {
            last = last.next;
        }
        last.next = attr;
        attr.prev = last;
    }

    /** Removes the attribute {@code qname}; whether there was one. */
    public final boolean removeAttribute(String qname) {
        XmlNode a = attribute(qname);
        if (a == null) {
            return false;
        }
        a.detach();
        return true;
    }

    // ---------------------------------------------------------------- namespaces

    /** Adds a namespace declaration on this element (last), returning it. */
    public final XmlNamespace declareNamespace(String prefix, String uri) {
        XmlNamespace d = new XmlNamespace(prefix, uri);
        if (nsDefs == null) {
            nsDefs = d;
        } else {
            XmlNamespace last = nsDefs;
            while (last.next != null) {
                last = last.next;
            }
            last.next = d;
        }
        return d;
    }

    /** xmlSearchNs: the declaration of {@code prefix} (null = default namespace) in scope here, or null. */
    public final XmlNamespace lookupNamespace(String prefix) {
        for (XmlNode e = this; e != null; e = e.parent) {
            for (XmlNamespace d = e.nsDefs; d != null; d = d.next) {
                if (prefix == null ? d.prefix == null : prefix.equals(d.prefix)) {
                    return d;
                }
            }
        }
        if ("xml".equals(prefix)) {
            return XmlNamespace.XML;
        }
        return null;
    }

    /** xmlSearchNsByHref: a declaration of {@code uri} in scope here, or null. */
    public final XmlNamespace lookupNamespaceByUri(String uri) {
        for (XmlNode e = this; e != null; e = e.parent) {
            for (XmlNamespace d = e.nsDefs; d != null; d = d.next) {
                if (uri.equals(d.uri)) {
                    return d;
                }
            }
        }
        return XmlNamespace.XML_URI.equals(uri) ? XmlNamespace.XML : null;
    }

    // ---------------------------------------------------------------- copy

    /**
     * DOMNode::cloneNode: a copy owned by {@code target} (this node's document for a plain clone, another for
     * importNode), unattached; {@code deep} copies children too. Namespace declarations made on a copied element are
     * copied; references to outer declarations keep pointing at the shared {@link XmlNamespace} objects (to be
     * reconciled on insertion, see TODO(XML-2) DomCore.reconcileNamespaces).
     */
    public XmlNode copy(XmlDoc target, boolean deep) {
        XmlNode c = new XmlNode(type, target);
        copyInto(c, target, deep);
        return c;
    }

    final void copyInto(XmlNode c, XmlDoc target, boolean deep) {
        c.name = name;
        c.localName = localName;
        c.ns = ns;
        c.value = value;
        c.line = line;
        for (XmlNamespace d = nsDefs; d != null; d = d.next) {
            XmlNamespace copy = c.declareNamespace(d.prefix, d.uri);
            if (ns == d) {
                c.ns = copy;
            }
        }
        for (XmlNode a = firstAttr; a != null; a = a.next) {
            XmlNode ac = a.copy(target, false);
            c.addAttribute(ac);
        }
        if (deep) {
            for (XmlNode k = firstChild; k != null; k = k.next) {
                c.appendChild(k.copy(target, true));
            }
        }
    }

    @Override
    public String toString() {
        return "XmlNode[type=" + type + ", name=" + name + "]";
    }
}
