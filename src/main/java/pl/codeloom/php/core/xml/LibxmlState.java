package pl.codeloom.php.core.xml;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;

/**
 * The per-request libxml state php-src keeps in {@code LIBXML(...)} globals and in libxml2's thread-local
 * {@code xmlLastError}: whether {@code libxml_use_internal_errors(true)} is on, the queued errors, the last error,
 * the external entity loader and the streams context. One instance belongs to one request (B1 request context /
 * Truffle context, via {@code CoreState} in XML-4); nothing here is static, thread-local or scoped, so concurrent
 * requests never see each other's errors.
 *
 * <p>Reporting contract ({@code php_libxml_internal_error_handler}): every diagnostic becomes the last error; with
 * internal errors on it is queued for {@code libxml_get_errors()}, otherwise it is handed to the adapter as a pending
 * PHP warning ({@link #drainWarnings}), which the adapter emits as
 * {@code E_WARNING "DOMDocument::loadXML(): <message> in Entity, line: N"} after the builtin returns.
 */
public final class LibxmlState {
    /** The context map PHP passes as the 3rd argument to {@code libxml_set_external_entity_loader}'s resolver. */
    public record ExternalEntityContext(String directory, String intSubName, String extSubUri, String extSubSystem) {
    }

    /** Resolved external entity bytes and its effective URI (for relative resolution and error locations). */
    public record ExternalEntity(byte[] content, String uri) {
    }

    /**
     * Core callback interface for {@code libxml_set_external_entity_loader}. Adapters implement {@link #resolve}
     * (never named {@code invoke*}/{@code call}/{@code dispatch} per B1Lint). Returning {@code null} signals failure
     * to load the entity.
     */
    public interface ExternalEntityLoader {
        ExternalEntity resolve(String publicId, String systemId, ExternalEntityContext context);
    }

    private boolean useInternalErrors;
    /** LIBXML(error_list): only collected while internal errors are on. */
    private final List<LibxmlError> errors = new ArrayList<>();
    /** xmlGetLastError(): set by every diagnostic, internal errors on or off. */
    private LibxmlError lastError;
    /** Diagnostics raised with internal errors off, waiting to be emitted as PHP warnings by the adapter. */
    private final List<LibxmlError> pendingWarnings = new ArrayList<>();
    /**
     * libxml_set_external_entity_loader()'s callable (an adapter value or an {@link ExternalEntityLoader}), null for
     * the default loader (which never fetches external entities in the pure-Java backend, preventing XXE).
     */
    public Object externalEntityLoader;
    /** libxml_set_streams_context()'s context (an adapter value, opaque here; used by the XML-4 stream layer). */
    public Object streamsContext;
    /** Documents of this request that hold a backend native handle ({@link XmlDoc#nativeHandle}). */
    private final IdentityHashMap<XmlDoc, Boolean> nativeDocs = new IdentityHashMap<>();

    /** libxml_use_internal_errors(?bool): returns the previous setting; null only reads. Turning it off drops the queue. */
    public boolean useInternalErrors(Boolean use) {
        boolean previous = useInternalErrors;
        if (use != null) {
            useInternalErrors = use;
            if (!use) {
                errors.clear();
            }
        }
        return previous;
    }

    public boolean usesInternalErrors() {
        return useInternalErrors;
    }

    /** Records one diagnostic (the parser's / serializer's single entry point). */
    public void report(LibxmlError error) {
        lastError = error;
        if (useInternalErrors) {
            errors.add(error);
        } else {
            pendingWarnings.add(error);
        }
    }

    /** libxml_get_errors(): the queued errors, oldest first (a copy). */
    public List<LibxmlError> getErrors() {
        return List.copyOf(errors);
    }

    /** libxml_get_last_error(): the last error, or null (PHP false). */
    public LibxmlError getLastError() {
        return lastError;
    }

    /** libxml_clear_errors(): empties the queue and forgets the last error. */
    public void clearErrors() {
        errors.clear();
        lastError = null;
    }

    /** The diagnostics to emit as PHP warnings now (empties the pending list). */
    public List<LibxmlError> drainWarnings() {
        if (pendingWarnings.isEmpty()) {
            return List.of();
        }
        List<LibxmlError> out = List.copyOf(pendingWarnings);
        pendingWarnings.clear();
        return out;
    }

    /** The active {@link ExternalEntityLoader} if {@link #externalEntityLoader} implements it, else null. */
    public ExternalEntityLoader entityLoader() {
        return externalEntityLoader instanceof ExternalEntityLoader l ? l : null;
    }

    /** Registers a document holding a non-null {@link XmlDoc#nativeHandle} so {@link #holdsHandles} and {@link #close} see it. */
    public void registerNativeDoc(XmlDoc doc) {
        if (doc != null && doc.nativeHandle != null && !doc.isClosed()) {
            nativeDocs.put(doc, Boolean.TRUE);
        }
    }

    /** Unregisters a document once its native handle has been released. */
    public void unregisterNativeDoc(XmlDoc doc) {
        if (doc != null) {
            nativeDocs.remove(doc);
        }
    }

    /** Whether any document of this request still holds an unclosed {@link XmlDoc#nativeHandle}. */
    public boolean holdsHandles() {
        for (XmlDoc doc : nativeDocs.keySet()) {
            if (!doc.isClosed() && doc.nativeHandle != null) {
                return true;
            }
        }
        return false;
    }

    /** Closes any documents still holding native handles and resets per-request libxml state (idempotent). */
    public void close() {
        closeNativeDocs();
        reset();
    }

    private void closeNativeDocs() {
        if (nativeDocs.isEmpty()) {
            return;
        }
        List<XmlDoc> toClose = new ArrayList<>(nativeDocs.keySet());
        nativeDocs.clear();
        for (XmlDoc doc : toClose) {
            doc.close();
        }
    }

    /** A new request's state (CoreState.restore): internal errors off, no errors, default loader, no context. */
    public void reset() {
        closeNativeDocs();
        useInternalErrors = false;
        errors.clear();
        pendingWarnings.clear();
        lastError = null;
        externalEntityLoader = null;
        streamsContext = null;
    }
}
