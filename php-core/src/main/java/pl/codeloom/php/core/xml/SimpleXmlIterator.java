package pl.codeloom.php.core.xml;

import java.util.List;

/**
 * Stateful cursor modeling PHP's {@code SimpleXMLIterator} (and {@code SimpleXMLElement}'s {@code RecursiveIterator}
 * cursor in PHP 8+): {@link #rewind()}, {@link #valid()}, {@link #current()}, {@link #key()}, {@link #next()},
 * {@link #hasChildren()} and {@link #getChildren()}, plus custom {@code class_name} propagation.
 *
 * <p>Verified against PHP 8.5.13:
 * <ul>
 *   <li>Before {@link #rewind()} or after advancing past the last element, {@link #valid()} is {@code false},
 *       {@link #hasChildren()} is {@code false}, {@link #getChildren()} returns {@code null}, and {@link #current()} /
 *       {@link #key()} throw {@link IllegalStateException} ({@code "Iterator not initialized or already consumed"},
 *       mapped to PHP {@code Error} by the runtime adapter).</li>
 *   <li>{@link #hasChildren()} checks whether the current element has any {@link XmlNode#ELEMENT} child in the graph
 *       (irrespective of namespace filter, matching php-src's {@code zim_SimpleXMLIterator_hasChildren}).</li>
 *   <li>{@link #getChildren()} returns a new {@link SimpleXmlIterator} wrapping the current element with the same
 *       {@link #className()} and namespace filter.</li>
 * </ul>
 */
public final class SimpleXmlIterator {
    private final SxeRef root;
    private final String className;
    private List<SimpleXmlCore.IterEntry> entries;
    private int index = -1;

    public SimpleXmlIterator(SxeRef root) {
        this(root, SimpleXmlCore.SIMPLE_XML_ITERATOR_CLASS);
    }

    public SimpleXmlIterator(SxeRef root, String className) {
        if (root == null) {
            throw new IllegalArgumentException("root must not be null");
        }
        this.root = root;
        this.className = className == null || className.isEmpty()
                ? SimpleXmlCore.SIMPLE_XML_ITERATOR_CLASS
                : className;
    }

    /** Constructs from XML bytes (throwing {@link SimpleXmlCore.ParseException} on failure, as {@code new SimpleXMLIterator}). */
    public static SimpleXmlIterator parse(XmlBackend backend, LibxmlState state, byte[] data, long options,
            String nsOrPrefix, boolean isPrefix) {
        SxeRef ref = SimpleXmlCore.construct(backend, state, data, options, false, null, nsOrPrefix, isPrefix);
        return new SimpleXmlIterator(ref, SimpleXmlCore.SIMPLE_XML_ITERATOR_CLASS);
    }

    public SxeRef ref() {
        return root;
    }

    public String className() {
        return className;
    }

    /** Rewinds to the first matching child/attribute entry (recomputing live from the graph). */
    public void rewind() {
        this.entries = SimpleXmlCore.iterate(root);
        this.index = entries.isEmpty() ? -1 : 0;
    }

    /** Whether the cursor currently points at a valid entry. */
    public boolean valid() {
        return entries != null && index >= 0 && index < entries.size();
    }

    /** Advances to the next entry. */
    public void next() {
        if (entries != null && index >= 0) {
            index++;
            if (index >= entries.size()) {
                index = -1;
            }
        }
    }

    /** The current {@link SxeRef}; throws {@link IllegalStateException} when {@code !valid()}. */
    public SxeRef current() {
        if (!valid()) {
            throw new IllegalStateException("Iterator not initialized or already consumed");
        }
        return entries.get(index).value();
    }

    /** The current local-name key as UTF-8 PHP bytes; throws {@link IllegalStateException} when {@code !valid()}. */
    public byte[] key() {
        return XmlStrings.bytes(keyString());
    }

    /** The current local-name key as a {@link String}; throws {@link IllegalStateException} when {@code !valid()}. */
    public String keyString() {
        if (!valid()) {
            throw new IllegalStateException("Iterator not initialized or already consumed");
        }
        return entries.get(index).key();
    }

    /**
     * RecursiveIterator::hasChildren(): whether the current node has at least one {@link XmlNode#ELEMENT} child
     * (php-src inspects {@code node->children} for {@code XML_ELEMENT_NODE} without applying {@code match_ns}).
     */
    public boolean hasChildren() {
        if (!valid()) {
            return false;
        }
        XmlNode cur = SimpleXmlCore.firstNode(entries.get(index).value());
        if (cur == null || cur.type != XmlNode.ELEMENT) {
            return false;
        }
        for (XmlNode c = cur.firstChild; c != null; c = c.next) {
            if (c.type == XmlNode.ELEMENT) {
                return true;
            }
        }
        return false;
    }

    /**
     * RecursiveIterator::getChildren(): a sub-iterator over {@link #current()} preserving {@link #className()} and
     * namespace filter, or {@code null} when {@code !valid()}.
     */
    public SimpleXmlIterator getChildren() {
        if (!valid()) {
            return null;
        }
        return new SimpleXmlIterator(entries.get(index).value(), className);
    }
}
