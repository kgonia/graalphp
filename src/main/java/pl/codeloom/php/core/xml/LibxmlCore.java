package pl.codeloom.php.core.xml;

import java.util.List;

/**
 * ext/libxml's functions over the request's {@link LibxmlState} (the adapters only convert values):
 * {@code libxml_use_internal_errors}, {@code libxml_get_errors}, {@code libxml_get_last_error},
 * {@code libxml_clear_errors}, {@code libxml_disable_entity_loader}, {@code libxml_set_external_entity_loader},
 * {@code libxml_get_external_entity_loader}, {@code libxml_set_streams_context}.
 */
public final class LibxmlCore {
    private LibxmlCore() {
    }

    /** libxml_use_internal_errors(?bool $use_errors = null): bool (the previous setting). */
    public static boolean useInternalErrors(LibxmlState state, Boolean use) {
        return state.useInternalErrors(use);
    }

    /** libxml_get_errors(): array of LibXMLError (the adapter builds one object per element, in order). */
    public static List<LibxmlError> getErrors(LibxmlState state) {
        return state.getErrors();
    }

    /** libxml_get_last_error(): LibXMLError|false (null here means false). */
    public static LibxmlError getLastError(LibxmlState state) {
        return state.getLastError();
    }

    /** libxml_clear_errors(): void. */
    public static void clearErrors(LibxmlState state) {
        state.clearErrors();
    }

    /**
     * libxml_disable_entity_loader(bool $disable = true): bool, deprecated since PHP 8.0 (the adapter emits the
     * E_DEPRECATED). External entities are never loaded since libxml2 2.9 unless asked for, so it does nothing but
     * answer false (php-src 8.x behaviour).
     */
    public static boolean disableEntityLoader(LibxmlState state, boolean disable) {
        return false;
    }

    /** libxml_set_external_entity_loader(?callable $resolver_function): true. */
    public static boolean setExternalEntityLoader(LibxmlState state, Object resolver) {
        state.externalEntityLoader = resolver;
        return true;
    }

    /** libxml_get_external_entity_loader(): ?callable. */
    public static Object getExternalEntityLoader(LibxmlState state) {
        return state.externalEntityLoader;
    }

    /** libxml_set_streams_context(resource $context): void. TODO(XML-2): used by DOMDocument::load / simplexml_load_file. */
    public static void setStreamsContext(LibxmlState state, Object context) {
        state.streamsContext = context;
    }
}
