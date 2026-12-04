package pl.codeloom.php.core.xml;

import java.util.AbstractList;
import java.util.List;

/**
 * Live {@code DOMNamedNodeMap} view over an element's attribute chain (or a static/doctype named map), extending
 * {@link AbstractList} so both DOM methods ({@link #length()}, {@link #item(int)}, {@link #getNamedItem},
 * {@link #getNamedItemNS}) and {@link List} iteration work directly and reflect mutations immediately.
 */
public final class DomNamedNodeMap extends AbstractList<XmlNode> {
    private final XmlNode element;
    private final List<XmlNode> fixed;

    private DomNamedNodeMap(XmlNode element, List<XmlNode> fixed) {
        this.element = element;
        this.fixed = fixed;
    }

    /** Live view over {@code element}'s attributes ({@code DOMNode::$attributes}). */
    public static DomNamedNodeMap attributesOf(XmlNode element) {
        return new DomNamedNodeMap(element, null);
    }

    /** Fixed named map (e.g. {@code DOMDocumentType::$entities} / {@code $notations}). */
    public static DomNamedNodeMap ofNodes(List<XmlNode> nodes) {
        return new DomNamedNodeMap(null, List.copyOf(nodes));
    }

    /** DOMNamedNodeMap::$length / DOMNamedNodeMap::count(). */
    public int length() {
        if (fixed != null) {
            return fixed.size();
        }
        if (element == null || element.type != XmlNode.ELEMENT) {
            return 0;
        }
        int n = 0;
        for (XmlNode a = element.firstAttr; a != null; a = a.next) {
            n++;
        }
        return n;
    }

    /** DOMNamedNodeMap::item(int $index): ?DOMNode (null when out of range). */
    public XmlNode item(int index) {
        if (index < 0) {
            return null;
        }
        if (fixed != null) {
            return index < fixed.size() ? fixed.get(index) : null;
        }
        if (element == null || element.type != XmlNode.ELEMENT) {
            return null;
        }
        int i = 0;
        for (XmlNode a = element.firstAttr; a != null; a = a.next) {
            if (i == index) {
                return a;
            }
            i++;
        }
        return null;
    }

    /** DOMNamedNodeMap::getNamedItem(string $qualifiedName): ?DOMNode. */
    public XmlNode getNamedItem(byte[] qualifiedName) {
        return getNamedItem(XmlStrings.str(qualifiedName));
    }

    public XmlNode getNamedItem(String qualifiedName) {
        if (qualifiedName == null) {
            return null;
        }
        if (fixed != null) {
            for (XmlNode n : fixed) {
                if (qualifiedName.equals(n.name)) {
                    return n;
                }
            }
            return null;
        }
        return element != null && element.type == XmlNode.ELEMENT ? element.attribute(qualifiedName) : null;
    }

    /** DOMNamedNodeMap::getNamedItemNS(?string $namespace, string $localName): ?DOMNode. */
    public XmlNode getNamedItemNS(byte[] namespaceUri, byte[] localName) {
        return getNamedItemNS(XmlStrings.str(namespaceUri), XmlStrings.str(localName));
    }

    public XmlNode getNamedItemNS(String namespaceUri, String localName) {
        if (localName == null) {
            return null;
        }
        if (fixed != null) {
            boolean none = namespaceUri == null || namespaceUri.isEmpty();
            for (XmlNode n : fixed) {
                if (localName.equals(n.localName)) {
                    String nu = n.namespaceUri();
                    if (none ? nu == null : namespaceUri.equals(nu)) {
                        return n;
                    }
                }
            }
            return null;
        }
        return element != null && element.type == XmlNode.ELEMENT ? element.attributeNs(namespaceUri, localName) : null;
    }

    @Override
    public int size() {
        return length();
    }

    @Override
    public XmlNode get(int index) {
        XmlNode n = item(index);
        if (n == null) {
            throw new IndexOutOfBoundsException("Index: " + index + ", Size: " + length());
        }
        return n;
    }
}
