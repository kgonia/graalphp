package pl.codeloom.php.core.xml;

/**
 * The default, pure-Java backend ({@code -Db1.xml.backend=java}): {@link JavaXmlParser} for XML input and the shared
 * {@link XmlSerializer} for output. Stateless and thread-safe; works identically on every OS (no native library).
 *
 * <p>Plug-in point for a faster frontend: an aalto-xml (StAX) based backend would extend nothing here, it would
 * implement {@link XmlBackend#parseXml} by pulling events into {@link XmlDoc} factories and inherit
 * {@link XmlBackend#serialize}. See {@link XmlBackend} for the SPI.
 */
public final class JavaXmlBackend implements XmlBackend {
    @Override
    public String name() {
        return "java";
    }

    @Override
    public XmlDoc parseXml(byte[] source, int options, LibxmlState state, String uri) {
        return JavaXmlParser.parse(source, options, state, uri);
    }

    @Override
    public XmlDoc parseHtml(byte[] source, int options, LibxmlState state, String uri) {
        return JavaHtmlParser.parse(source, options, state, uri);
    }
}
