package pl.codeloom.php.core.xml;

/** ext/xml's parser: the shared pure-Java XML parser, reporting events instead of building a tree for the caller. */
public final class XmlEventParser {
    private XmlEventParser() {}

    /**
     * Parses a complete document (entities expanded, no external ones loaded) and lists its events up to the first
     * fatal error. {@code encoding} is the source encoding the parser was created with, or null (detected).
     */
    public static XmlEventResult parse(byte[] document, String encoding, boolean huge, boolean namespaces) {
        int options = XmlOptions.LIBXML_NOENT | (huge ? XmlOptions.LIBXML_PARSEHUGE : 0);
        return JavaXmlParser.parseEvents(document, encoding, options, namespaces);
    }
}
