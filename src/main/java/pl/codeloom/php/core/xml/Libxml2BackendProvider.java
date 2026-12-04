package pl.codeloom.php.core.xml;

/**
 * The {@code -Db1.xml.backend=libxml2} hook: a {@link XmlBackend.Provider} registered through
 * {@code META-INF/services}, so selection, availability and the error path are already wired end to end.
 *
 * <p>TODO(XML-4+): an FFM binding ({@code java.lang.foreign}, like the PCRE2 and cURL bindings in
 * {@code pl.codeloom.php.core}) to {@code libxml2.so.2} / {@code libxml2-2.dll}: {@code xmlReadMemory} +
 * {@code xmlCtxtSetStructuredErrorHandler} (errors into {@link LibxmlState#report}), one walk of the native tree into
 * the {@link XmlDoc} graph, {@code xmlFreeDoc} (or keep it as {@link XmlDoc#nativeHandle}). Until then it reports
 * itself unavailable: Windows has no libxml2 by default, and the Java backend is the portable default.
 */
public final class Libxml2BackendProvider implements XmlBackend.Provider {
    @Override
    public String name() {
        return "libxml2";
    }

    @Override
    public boolean isAvailable() {
        return false;
    }

    @Override
    public XmlBackend create() {
        throw new UnsupportedOperationException("TODO(XML-4+): libxml2 FFM backend not implemented yet");
    }
}
