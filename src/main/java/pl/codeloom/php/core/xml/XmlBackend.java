package pl.codeloom.php.core.xml;

import java.util.ServiceLoader;

/**
 * The pluggable parser / serializer under the shared XML core ("engine in engine"). {@link DomCore},
 * {@link SimpleXmlCore} and {@link LibxmlCore} only ever see the backend-neutral graph ({@link XmlDoc} /
 * {@link XmlNode}) and the per-request {@link LibxmlState}; which engine turned bytes into that graph is invisible to
 * them and to PHP code.
 *
 * <h2>Selection</h2>
 * {@code -Db1.xml.backend=java|libxml2|auto|<provider name>} ({@link #PROPERTY}), read by {@link #select()}:
 * <ul>
 *   <li>{@code java} (default): {@link JavaXmlBackend}, pure Java, zero native code, identical on Windows and Linux
 *       (Windows ships no libxml2.dll; Git's mingw64 does not have one either).</li>
 *   <li>{@code libxml2}: a {@link Provider} named "libxml2" found by {@link ServiceLoader} (an FFM binding to the
 *       system libxml2, TODO(XML-4+)); selecting it when no such provider is available fails loudly.</li>
 *   <li>{@code auto}: the first available non-java provider, else java.</li>
 * </ul>
 * There is deliberately no cached static: the host (B1 engine / PhpContext) calls {@link #select()} once and keeps
 * the result. Backends must be stateless and thread-safe (all per-parse state lives in locals and the
 * {@link LibxmlState} passed in), so one instance serves every request.
 *
 * <h2>Plug-in points</h2>
 * <ul>
 *   <li><b>Native libxml2 (FFM)</b>: implement {@link XmlBackend} (parse with {@code xmlReadMemory}, walk the
 *       native tree once into an {@link XmlDoc} graph, route {@code xmlStructuredError} into
 *       {@link LibxmlState#report}); optionally keep the native doc as {@link XmlDoc#nativeHandle} for
 *       C14N / schema validation. Register a {@link Provider} in
 *       {@code META-INF/services/pl.codeloom.php.core.xml.XmlBackend$Provider}.</li>
 *   <li><b>aalto-xml / any StAX parser</b>: a frontend only. Implement {@link #parseXml} by pulling StAX events into
 *       the graph (the graph-building calls are the {@link XmlDoc} factories plus {@link XmlNode#appendChild}),
 *       map {@code XMLStreamException} locations to {@link LibxmlError}s, and inherit {@link #serialize} (the shared
 *       {@link XmlSerializer}). It ships as an optional jar with its own Provider; the core never depends on it,
 *       so {@code pom.xml} stays unchanged and {@code mvn -o} keeps working offline.</li>
 * </ul>
 */
public interface XmlBackend {
    /** The system property choosing the backend. */
    String PROPERTY = "b1.xml.backend";

    /** The backend's name ("java", "libxml2", ...). */
    String name();

    /**
     * Parses an XML document (DOMDocument::loadXML / ::load, simplexml_load_string / _file). Diagnostics go to
     * {@code state.report}. Returns the document, or null when the input is not well-formed and
     * {@link XmlOptions#LIBXML_RECOVER} is not set (php-src then returns false).
     *
     * @param source  the raw bytes (encoding from BOM / XML declaration, UTF-8 by default)
     * @param options a {@code LIBXML_*} parse option mask
     * @param uri     the document URI / file name for error reports, or null for a string input
     */
    XmlDoc parseXml(byte[] source, int options, LibxmlState state, String uri);

    /**
     * Parses tolerant HTML 4 (DOMDocument::loadHTML / ::loadHTMLFile) into an {@link XmlNode#HTML_DOCUMENT} with
     * libxml2's HTMLparser semantics: implied html/head/body/p ({@code LIBXML_HTML_NOIMPLIED} switches that off),
     * auto-closing p/li/td/..., end-tag recovery, the HTML 4 entity table, charset sniffing, the default DOCTYPE
     * ({@code LIBXML_HTML_NODEFDTD} switches it off) and "Tag x invalid" (801) style errors in {@code state}. The
     * result is never null (php-src returns the document even when errors were reported).
     */
    default XmlDoc parseHtml(byte[] source, int options, LibxmlState state, String uri) {
        throw new UnsupportedOperationException(name() + " backend has no HTML parser");
    }

    /**
     * Serializes {@code node} (the whole document, with the output encoder, when null) as DOMDocument::saveHTML() /
     * saveHTML($node) do, with libxml2's HTMLtree rules; {@code format} is DOMDocument::$formatOutput.
     */
    default byte[] serializeHtml(XmlDoc doc, XmlNode node, boolean format) {
        return XmlSerializer.serializeHtml(doc, node, format);
    }

    /**
     * Parses a well-balanced XML chunk into {@code targetFragment} ({@code DOMDocumentFragment::appendXML}), returning
     * true iff well-balanced.
     */
    default boolean parseBalancedChunk(XmlDoc ownerDoc, XmlNode targetFragment, byte[] source, int options,
            LibxmlState state) {
        return JavaXmlParser.parseBalancedChunk(ownerDoc, targetFragment, source, options, state);
    }

    /**
     * Serializes {@code node} (the whole document when {@code node} is the document or null) exactly as libxml2's
     * {@code xmlDocDumpFormatMemoryEnc} / {@code xmlNodeDump} do for DOMDocument::saveXML and
     * SimpleXMLElement::asXML. {@code saveOptions} is a {@code LIBXML_NOXMLDECL | LIBXML_NOEMPTYTAG} mask; {@code
     * format} is DOMDocument::$formatOutput. Returns bytes in the document's declared encoding (UTF-8 when none).
     */
    default byte[] serialize(XmlDoc doc, XmlNode node, int saveOptions, boolean format) {
        return XmlSerializer.serialize(doc, node, saveOptions, format, null);
    }

    /** As {@link #serialize(XmlDoc, XmlNode, int, boolean)}, routing encoding diagnostics to {@code state}. */
    default byte[] serialize(XmlDoc doc, XmlNode node, int saveOptions, boolean format, LibxmlState state) {
        return XmlSerializer.serialize(doc, node, saveOptions, format, state);
    }

    /** A discoverable backend factory (ServiceLoader SPI). */
    interface Provider {
        /** The name {@code -Db1.xml.backend} selects it by. */
        String name();

        /** Whether the backend can run here (e.g. libxml2 found by the FFM linker). */
        boolean isAvailable();

        /** The backend (called once per host). */
        XmlBackend create();
    }

    /** The backend {@link #PROPERTY} names (default {@code java}). */
    static XmlBackend select() {
        return select(System.getProperty(PROPERTY, "java"));
    }

    /** The backend called {@code choice}: {@code java}, {@code auto} or a {@link Provider}'s name. */
    static XmlBackend select(String choice) {
        String wanted = choice == null || choice.isBlank() ? "java" : choice.trim();
        if (wanted.equals("java")) {
            return new JavaXmlBackend();
        }
        for (Provider p : ServiceLoader.load(Provider.class, XmlBackend.class.getClassLoader())) {
            boolean match = wanted.equals("auto") ? !p.name().equals("java") : wanted.equals(p.name());
            if (match && p.isAvailable()) {
                return p.create();
            }
        }
        if (wanted.equals("auto")) {
            return new JavaXmlBackend();
        }
        throw new IllegalArgumentException("-D" + PROPERTY + "=" + wanted
                + ": no such XML backend available (built in: java, auto; libxml2 needs its FFM provider on the class path)");
    }
}
