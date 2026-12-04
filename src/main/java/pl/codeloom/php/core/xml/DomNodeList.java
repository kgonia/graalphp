package pl.codeloom.php.core.xml;

import java.util.AbstractList;
import java.util.List;

/**
 * Live {@code DOMNodeList} view over the shared graph (or a static XPath snapshot), extending {@link AbstractList} so
 * callers can use both DOM operations ({@link #length()}, {@link #item(int)}) and standard Java {@link List} iteration.
 *
 * <p>Live views hold only the root {@link XmlNode} and filter criteria, recomputing matches on access so tree
 * mutations ({@code appendChild}, {@code removeChild}, tag changes) are immediately reflected without invalidation
 * hooks.
 */
public final class DomNodeList extends AbstractList<XmlNode> {
    private static final int KIND_CHILDREN = 0;
    private static final int KIND_TAG = 1;
    private static final int KIND_TAG_NS = 2;
    private static final int KIND_SNAPSHOT = 3;

    private final int kind;
    private final XmlNode root;
    private final String namespaceUri;
    private final String name;
    private final List<XmlNode> snapshot;

    private DomNodeList(int kind, XmlNode root, String namespaceUri, String name, List<XmlNode> snapshot) {
        this.kind = kind;
        this.root = root;
        this.namespaceUri = namespaceUri;
        this.name = name;
        this.snapshot = snapshot;
    }

    /** Live view of {@code parent}'s direct children ({@code DOMNode::$childNodes}). */
    public static DomNodeList childrenOf(XmlNode parent) {
        return new DomNodeList(KIND_CHILDREN, parent, null, null, null);
    }

    /** Live view of {@code root}'s element descendants matching {@code qname} or {@code "*"}. */
    public static DomNodeList byTagName(XmlNode root, String qname) {
        return new DomNodeList(KIND_TAG, root, null, qname, null);
    }

    /** Live view of {@code root}'s element descendants matching {@code (namespaceUri, localName)} ({@code "*"} wildcards). */
    public static DomNodeList byTagNameNs(XmlNode root, String namespaceUri, String localName) {
        return new DomNodeList(KIND_TAG_NS, root, namespaceUri, localName, null);
    }

    /** Non-live node-list snapshot (e.g. {@code DOMXPath::query} result). */
    public static DomNodeList snapshot(List<XmlNode> nodes) {
        return new DomNodeList(KIND_SNAPSHOT, null, null, null, List.copyOf(nodes));
    }

    /** DOMNodeList::$length / DOMNodeList::count(). */
    public int length() {
        return switch (kind) {
            case KIND_CHILDREN -> countChildren();
            case KIND_TAG, KIND_TAG_NS -> countDescendants();
            default -> snapshot.size();
        };
    }

    /** DOMNodeList::item(int $index): ?DOMNode (null when out of range). */
    public XmlNode item(int index) {
        if (index < 0) {
            return null;
        }
        return switch (kind) {
            case KIND_CHILDREN -> childAt(index);
            case KIND_TAG, KIND_TAG_NS -> descendantAt(index);
            default -> index < snapshot.size() ? snapshot.get(index) : null;
        };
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

    private int countChildren() {
        if (root == null) {
            return 0;
        }
        if (root.type == XmlNode.ATTRIBUTE) {
            root.materializeAttributeChildren();
        }
        return root.childCount();
    }

    private XmlNode childAt(int index) {
        if (root == null) {
            return null;
        }
        if (root.type == XmlNode.ATTRIBUTE) {
            root.materializeAttributeChildren();
        }
        int i = 0;
        for (XmlNode c = root.firstChild; c != null; c = c.next) {
            if (i == index) {
                return c;
            }
            i++;
        }
        return null;
    }

    private int countDescendants() {
        if (root == null) {
            return 0;
        }
        int count = 0;
        for (XmlNode n = root.firstChild; n != null; n = DomCore.nextInTree(n, root)) {
            if (matches(n)) {
                count++;
            }
        }
        return count;
    }

    private XmlNode descendantAt(int index) {
        if (root == null) {
            return null;
        }
        int seen = 0;
        for (XmlNode n = root.firstChild; n != null; n = DomCore.nextInTree(n, root)) {
            if (matches(n)) {
                if (seen == index) {
                    return n;
                }
                seen++;
            }
        }
        return null;
    }

    private boolean matches(XmlNode n) {
        if (n.type != XmlNode.ELEMENT) {
            return false;
        }
        if (kind == KIND_TAG) {
            return "*".equals(name) || name.equals(n.name);
        }
        boolean anyLocal = "*".equals(name);
        String local = n.localName != null ? n.localName : n.name;
        if (!anyLocal && !name.equals(local)) {
            return false;
        }
        if ("*".equals(namespaceUri)) {
            return true;
        }
        boolean wantNone = namespaceUri == null || namespaceUri.isEmpty();
        String actual = n.namespaceUri();
        return wantNone ? actual == null || actual.isEmpty() : namespaceUri.equals(actual);
    }
}
