package pl.codeloom.php.core.xml;

/**
 * Immutable core value denoting what a PHP {@code SimpleXMLElement} (or {@code SimpleXMLIterator}) references on the
 * shared {@link XmlNode} graph: php-src's {@code php_sxe_object} ({@code node} + {@code iter.type} + {@code iter.name}
 * + {@code iter.nsprefix} + {@code iter.isprefix}).
 *
 * <ul>
 *   <li>{@link Kind#ELEMENT}: wraps a single node ({@code $sxe}, {@code $sxe->c[1]}, {@code $sxe['a']}, or an XPath
 *       match; {@code name} is {@code null}).</li>
 *   <li>{@link Kind#CHILD_LIST}: element children of {@code node} matching {@code (ns, isPrefix)}, either filtered by
 *       local {@code name} ({@code $sxe->c}, php-src {@code SXE_ITER_ELEMENT}) or unfiltered ({@code $sxe->children()},
 *       {@code name == null}, php-src {@code SXE_ITER_CHILD}).</li>
 *   <li>{@link Kind#ATTR_LIST}: attributes of {@code node} matching {@code (ns, isPrefix)}, either all matching
 *       attributes ({@code $sxe->attributes()}, {@code name == null}) or named {@code name} ({@code SXE_ITER_ATTRLIST}).</li>
 * </ul>
 *
 * <p>An empty namespace string {@code ""} is canonicalized to {@code null} (matching php-src's
 * {@code if (nsprefix && !nsprefix_len) nsprefix = NULL}).
 */
public record SxeRef(XmlNode node, Kind kind, String name, String ns, boolean isPrefix) {
    /** Iterator/view mode of a {@code SimpleXMLElement}. */
    public enum Kind {
        ELEMENT,
        CHILD_LIST,
        ATTR_LIST
    }

    public SxeRef {
        if (kind == null) {
            throw new IllegalArgumentException("kind must not be null");
        }
        ns = normalizeNs(ns);
    }

    /** Normalizes PHP's {@code ""} namespace/prefix filter argument to {@code null} (unfiltered / default NS). */
    public static String normalizeNs(String ns) {
        return ns == null || ns.isEmpty() ? null : ns;
    }

    /** Wraps a single {@link XmlNode} with no namespace filter. */
    public static SxeRef of(XmlNode node) {
        return new SxeRef(node, Kind.ELEMENT, null, null, false);
    }

    /** Wraps a single {@link XmlNode} carrying the active {@code (ns, isPrefix)} filter. */
    public static SxeRef of(XmlNode node, String ns, boolean isPrefix) {
        return new SxeRef(node, Kind.ELEMENT, null, ns, isPrefix);
    }

    /** Denotes {@code $sxe->name} (or {@code $sxe->children(ns, isPrefix)} when {@code name == null}). */
    public static SxeRef childList(XmlNode parent, String name, String ns, boolean isPrefix) {
        return new SxeRef(parent, Kind.CHILD_LIST, name, ns, isPrefix);
    }

    /** Denotes {@code $sxe->attributes(ns, isPrefix)} (or a named attribute view when {@code name != null}). */
    public static SxeRef attrList(XmlNode parent, String name, String ns, boolean isPrefix) {
        return new SxeRef(parent, Kind.ATTR_LIST, name, ns, isPrefix);
    }
}
