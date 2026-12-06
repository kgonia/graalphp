package pl.codeloom.php.core.xml;

/**
 * A namespace declaration ({@code xmlns="uri"} or {@code xmlns:prefix="uri"}): libxml2's {@code xmlNs}. Declarations
 * hang off the element that makes them ({@link XmlNode#namespaceDeclarations()}, linked through {@link #next}), and
 * elements / attributes bind to the declaration object itself, so a prefix lookup never re-walks the tree.
 *
 * <p>The predefined {@code xml} prefix is the immutable {@link #XML} instance (never linked into a chain).
 */
public final class XmlNamespace {
    /** http://www.w3.org/XML/1998/namespace. */
    public static final String XML_URI = "http://www.w3.org/XML/1998/namespace";
    /** http://www.w3.org/2000/xmlns/ (DOM's namespace of the xmlns attributes). */
    public static final String XMLNS_URI = "http://www.w3.org/2000/xmlns/";
    /** The implicit {@code xml:} binding. */
    public static final XmlNamespace XML = new XmlNamespace("xml", XML_URI);

    /** The prefix, null for the default namespace. */
    public final String prefix;
    /** The namespace URI ("" undeclares the default namespace: {@code xmlns=""}). */
    public final String uri;
    /** The next declaration on the same element. */
    XmlNamespace next;

    public XmlNamespace(String prefix, String uri) {
        this.prefix = prefix;
        this.uri = uri;
    }

    public XmlNamespace next() {
        return next;
    }

    /** The attribute name this declaration serializes as: {@code xmlns} or {@code xmlns:prefix}. */
    public String attributeName() {
        return prefix == null ? "xmlns" : "xmlns:" + prefix;
    }

    @Override
    public String toString() {
        return attributeName() + "=\"" + uri + "\"";
    }
}
