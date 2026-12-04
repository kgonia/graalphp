package pl.codeloom.php.core.xml;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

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
    /** XML_ENTITY_NODE (DTD entity declaration node). */
    public static final int ENTITY_DECL = 6;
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
    /** XML_NOTATION_NODE. */
    public static final int NOTATION = 12;
    /** XML_HTML_DOCUMENT_NODE (a document made by loadHTML). */
    public static final int HTML_DOCUMENT = 13;

    /** One of the type codes above. */
    public final int type;
    /** The owner document (null only for an {@link XmlDoc} under construction or an unattached DOCTYPE). */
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
    /** Attribute only: 0 = automatic (xml:id / DTD / HTML id), 1 = setIdAttribute(true), -1 = setIdAttribute(false). */
    byte idState;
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

    /** Whether this ATTRIBUTE node is an XML/HTML/DTD/user ID attribute (DOMAttr::isId, getElementById). */
    public final boolean isIdAttribute() {
        if (type != ATTRIBUTE) {
            return false;
        }
        if (idState != 0) {
            return idState > 0;
        }
        return isSchemaIdAttribute();
    }

    /** Whether this ATTRIBUTE node is an ID in libxml2's {@code doc->ids} table (xml:id, HTML id/a@name, DTD ID). */
    final boolean isSchemaIdAttribute() {
        if (type != ATTRIBUTE) {
            return false;
        }
        if ("xml:id".equals(name)) {
            return true;
        }
        if (doc != null && doc.isHtml() && ns == null
                && ("id".equalsIgnoreCase(name)
                || "name".equalsIgnoreCase(name) && parent != null && parent.ns == null
                && "a".equalsIgnoreCase(parent.name))) {
            return true;
        }
        if (parent != null && doc != null) {
            XmlDoctype dtd = doc.doctype();
            if (dtd != null && dtd.isIdAttribute(parent.name, name)) {
                return true;
            }
        }
        return false;
    }

    public final void setValue(String value) {
        this.value = value;
        if (type == ATTRIBUTE) {
            while (firstChild != null) {
                firstChild.detach();
            }
        }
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

    /** Lazily materializes an ATTRIBUTE node's value as a TEXT child when its child list is inspected or mutated. */
    final void materializeAttributeChildren() {
        if (type == ATTRIBUTE && firstChild == null && value != null && !value.isEmpty() && doc != null) {
            XmlNode t = doc.createText(value);
            t.parent = this;
            firstChild = t;
            lastChild = t;
        }
    }

    /** Syncs an ATTRIBUTE node's cached {@link #value} from its child nodes after child mutation. */
    final void syncAttributeValue() {
        if (type == ATTRIBUTE) {
            StringBuilder sb = new StringBuilder();
            appendText(this, sb);
            value = sb.toString();
        }
    }

    /** DOMNode::$textContent: the concatenated text of the subtree (comments and PIs excluded below an element). */
    public String textContent() {
        switch (type) {
            case TEXT, CDATA, COMMENT, PI:
                return value == null ? "" : value;
            case ATTRIBUTE:
                if (firstChild != null) {
                    StringBuilder sb = new StringBuilder();
                    appendText(this, sb);
                    return sb.toString();
                }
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
                if (c.value != null) {
                    sb.append(c.value);
                }
            } else if (c.type == ENTITY_REF) {
                if (c.firstChild != null) {
                    appendText(c, sb);
                } else if (c.value != null) {
                    sb.append(c.value);
                }
            } else if (c.type == ELEMENT) {
                appendText(c, sb);
            }
        }
    }

    /** DOMNode::$textContent = s: drops every child and adds one text node (none for ""). */
    public void setTextContent(String text) {
        if (type == TEXT || type == CDATA || type == COMMENT || type == PI) {
            value = text;
            return;
        }
        if (type == ATTRIBUTE) {
            setValue(text);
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
        if (child.type == DOCUMENT || child.type == HTML_DOCUMENT) {
            return false;
        }
        if (child.type == ATTRIBUTE) {
            return type == ELEMENT;
        }
        if (type == ATTRIBUTE) {
            if (child.type == FRAGMENT) {
                for (XmlNode k = child.firstChild; k != null; k = k.next) {
                    if (k.type != TEXT && k.type != ENTITY_REF) {
                        return false;
                    }
                }
                return true;
            }
            return child.type == TEXT || child.type == ENTITY_REF;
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
        if (type == ATTRIBUTE) {
            materializeAttributeChildren();
        }
        if (child.type == ATTRIBUTE && type == ELEMENT) {
            XmlNode old = ns != null || child.ns != null
                    ? attributeNs(child.namespaceUri(), child.localName)
                    : attribute(child.name);
            if (old != null && old != child) {
                old.detach();
            }
            addAttribute(child);
            return child;
        }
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
        if (type == ATTRIBUTE) {
            syncAttributeValue();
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
        if (p.type == ATTRIBUTE) {
            p.syncAttributeValue();
        }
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
            if ("xml".equals(a.prefix()) || a.ns == null && a.name != null && a.name.startsWith("xml:")) {
                String aLocal = a.localName != null ? a.localName : a.name.substring(4);
                if (!none && XmlNamespace.XML_URI.equals(uri) && aLocal.equals(local)) {
                    return a;
                }
                continue;
            }
            if (!local.equals(a.localName)) {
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
            a.setValue(value);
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

    /** Finds a namespace declaration made directly on THIS element, or null. */
    public final XmlNamespace localNamespace(String prefix) {
        for (XmlNamespace d = nsDefs; d != null; d = d.next) {
            if (prefix == null ? d.prefix == null : prefix.equals(d.prefix)) {
                return d;
            }
        }
        return null;
    }

    /** Sets or replaces a namespace declaration on this element, rebinding references to any replaced declaration. */
    public final XmlNamespace setNamespaceDeclaration(String prefix, String uri) {
        XmlNamespace prevDecl = null;
        for (XmlNamespace d = nsDefs; d != null; d = d.next) {
            if (prefix == null ? d.prefix == null : prefix.equals(d.prefix)) {
                XmlNamespace repl = new XmlNamespace(prefix, uri);
                repl.next = d.next;
                if (prevDecl == null) {
                    nsDefs = repl;
                } else {
                    prevDecl.next = repl;
                }
                replaceNamespaceRef(this, d, repl);
                return repl;
            }
            prevDecl = d;
        }
        return declareNamespace(prefix, uri);
    }

    /** Removes a namespace declaration made on this element; returns true if one existed. */
    public final boolean removeNamespaceDeclaration(String prefix) {
        XmlNamespace prevDecl = null;
        for (XmlNamespace d = nsDefs; d != null; d = d.next) {
            if (prefix == null ? d.prefix == null : prefix.equals(d.prefix)) {
                if (prevDecl == null) {
                    nsDefs = d.next;
                } else {
                    prevDecl.next = d.next;
                }
                d.next = null;
                return true;
            }
            prevDecl = d;
        }
        return false;
    }

    static void replaceNamespaceRef(XmlNode root, XmlNamespace from, XmlNamespace to) {
        if (root.ns == from) {
            root.ns = to;
        }
        for (XmlNode a = root.firstAttr; a != null; a = a.next) {
            if (a.ns == from) {
                a.ns = to;
            }
        }
        for (XmlNode c = root.firstChild; c != null; c = c.next) {
            if (c.type == ELEMENT) {
                replaceNamespaceRef(c, from, to);
            }
        }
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
     * DOMNode::cloneNode / DOMDocument::importNode: a copy owned by {@code target}, unattached; {@code deep} copies
     * children too. Namespace declarations inside the copied subtree are remapped to the new ancestor declarations,
     * and outer declarations referenced by the copied subtree are materialized on the copied root element (matching
     * libxml2's {@code xmlCopyNode} and deduplicated on insertion if already in scope).
     */
    public XmlNode copy(XmlDoc target, boolean deep) {
        Map<XmlNamespace, XmlNamespace> nsMap = new IdentityHashMap<>();
        XmlNode copied = copyWithNamespaces(target, deep, nsMap);
        if (copied.type == ELEMENT) {
            promoteOuterNamespaces(copied, nsMap);
        }
        return copied;
    }

    XmlNode copyWithNamespaces(XmlDoc target, boolean deep, Map<XmlNamespace, XmlNamespace> nsMap) {
        XmlNode c = new XmlNode(type, target);
        copyInto(c, target, deep, nsMap);
        return c;
    }

    final void copyInto(XmlNode c, XmlDoc target, boolean deep, Map<XmlNamespace, XmlNamespace> nsMap) {
        c.name = name;
        c.localName = localName;
        c.value = value;
        c.line = line;
        c.idState = idState;
        for (XmlNamespace d = nsDefs; d != null; d = d.next) {
            XmlNamespace copy = c.declareNamespace(d.prefix, d.uri);
            nsMap.put(d, copy);
        }
        c.ns = ns == null ? null : nsMap.getOrDefault(ns, ns);
        for (XmlNode a = firstAttr; a != null; a = a.next) {
            XmlNode ac = a.copyWithNamespaces(target, true, nsMap);
            c.addAttribute(ac);
        }
        if (deep || type == ATTRIBUTE || type == ENTITY_REF) {
            for (XmlNode k = firstChild; k != null; k = k.next) {
                c.appendChild(k.copyWithNamespaces(target, true, nsMap));
            }
        }
    }

    /** Materializes outer namespace bindings referenced anywhere in {@code root} onto {@code root.nsDefs}. */
    static void promoteOuterNamespaces(XmlNode root, Map<XmlNamespace, XmlNamespace> declared) {
        for (XmlNamespace d = root.nsDefs; d != null; d = d.next) {
            declared.put(d, d);
        }
        promoteNode(root, root, declared);
    }

    private static void promoteNode(XmlNode top, XmlNode cur, Map<XmlNamespace, XmlNamespace> declared) {
        for (XmlNamespace d = cur.nsDefs; d != null; d = d.next) {
            declared.putIfAbsent(d, d);
        }
        if (cur.ns != null && cur.ns != XmlNamespace.XML) {
            cur.ns = ensurePromoted(top, cur.ns, declared);
        }
        for (XmlNode a = cur.firstAttr; a != null; a = a.next) {
            if (a.ns != null && a.ns != XmlNamespace.XML) {
                a.ns = ensurePromoted(top, a.ns, declared);
            }
        }
        for (XmlNode k = cur.firstChild; k != null; k = k.next) {
            if (k.type == ELEMENT) {
                promoteNode(top, k, declared);
            }
        }
    }

    private static XmlNamespace ensurePromoted(XmlNode top, XmlNamespace ns, Map<XmlNamespace, XmlNamespace> declared) {
        XmlNamespace mapped = declared.get(ns);
        if (mapped != null) {
            return mapped;
        }
        XmlNamespace existing = top.localNamespace(ns.prefix);
        if (existing != null && existing.uri.equals(ns.uri)) {
            declared.put(ns, existing);
            return existing;
        }
        XmlNamespace created = top.declareNamespace(ns.prefix, ns.uri);
        declared.put(ns, created);
        return created;
    }

    @Override
    public String toString() {
        return "XmlNode[type=" + type + ", name=" + name + "]";
    }
}
