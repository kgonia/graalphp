package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.core.HeldValues;
import pl.codeloom.php.core.PhpResource;
import pl.codeloom.php.core.PhpStream;
import pl.codeloom.php.core.StreamContextCore;
import pl.codeloom.php.core.StreamCore;
import pl.codeloom.php.core.xml.DomException;
import pl.codeloom.php.core.xml.DomNamedNodeMap;
import pl.codeloom.php.core.xml.DomNodeList;
import pl.codeloom.php.core.xml.LibxmlError;
import pl.codeloom.php.core.xml.LibxmlState;
import pl.codeloom.php.core.xml.SimpleXmlCore;
import pl.codeloom.php.core.xml.SimpleXmlIterator;
import pl.codeloom.php.core.xml.SxeRef;
import pl.codeloom.php.core.xml.XmlDoc;
import pl.codeloom.php.core.xml.XmlNode;
import pl.codeloom.php.core.xml.XmlStrings;
import pl.codeloom.php.core.xml.XmlXPath;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Per-request XML runtime state owned by {@link B1BuiltinState}: D17 document reference counts ({@link DocRef}),
 * internal object handles for DOM and SimpleXML wrappers, held PHP callbacks/resources installed via
 * {@code libxml_set_external_entity_loader} / {@code libxml_set_streams_context}, libxml warning emission, exception
 * mapping, and stream-backed file I/O. Nothing here is static.
 */
final class B1XmlState {
    /** Live XmlDocs referenced by at least one B1InternalObject wrapper in this request. */
    final IdentityHashMap<XmlDoc, DocRef> docRefs = new IdentityHashMap<>();
    /** Owned PHP callable installed via libxml_set_external_entity_loader(), or null. */
    private Object heldEntityLoader;
    /** Owned PHP stream context resource installed via libxml_set_streams_context(), or null. */
    private Object heldStreamsContext;

    int liveDocCount() {
        return docRefs.size();
    }

    /** Returns (creating if absent) the shared D17 DocRef for {@code doc} (null for unowned nodes). */
    DocRef docRefFor(B1RequestContext ctx, XmlDoc doc) {
        if (doc == null) {
            return null;
        }
        DocRef existing = docRefs.get(doc);
        if (existing != null) {
            return existing;
        }
        DocRef created = new DocRef(doc, ctx.builtins().core.libxml, this);
        docRefs.put(doc, created);
        return created;
    }

    /** Retains {@code callable} as the request's libxml external entity loader and releases the previous one. */
    void setExternalEntityLoader(B1RequestContext ctx, Object callable) {
        Object previous = heldEntityLoader;
        heldEntityLoader = B1Object.retain(callable);
        ctx.builtins().core.libxml.externalEntityLoader = callable == null
                ? null : new B1EntityLoader(ctx, callable);
        B1Object.release(ctx, previous);
    }

    /** Returns an owned reference to the installed external entity loader callable, or null. */
    Object getExternalEntityLoader() {
        return B1Object.retain(heldEntityLoader);
    }

    /** Retains {@code context} as the request's libxml streams context and releases the previous one. */
    void setStreamsContext(B1RequestContext ctx, Object context) {
        Object previous = heldStreamsContext;
        heldStreamsContext = B1Object.retain(context);
        ctx.builtins().core.libxml.streamsContext = context;
        B1Object.release(ctx, previous);
    }

    /** Releases PHP values held by libxml globals at request end (endRequest / restoreFrom). */
    Throwable releaseHeld(B1RequestContext ctx, Throwable pending) {
        Object loader = heldEntityLoader;
        Object streamCtx = heldStreamsContext;
        heldEntityLoader = null;
        heldStreamsContext = null;
        ctx.builtins().core.libxml.externalEntityLoader = null;
        ctx.builtins().core.libxml.streamsContext = null;
        pending = B1Thrown.released(ctx, loader, pending);
        pending = B1Thrown.released(ctx, streamCtx, pending);
        return pending;
    }

    /** Closes any leftover XmlDocs on request close/restore (normally already empty after D17 release). */
    void closeAll() {
        if (docRefs.isEmpty()) {
            return;
        }
        List<XmlDoc> leftover = new ArrayList<>(docRefs.keySet());
        docRefs.clear();
        for (XmlDoc doc : leftover) {
            clearAllWrappers(doc);
            doc.close();
        }
    }

    /** Shared D17 reference count for one {@link XmlDoc}. */
    static final class DocRef {
        final XmlDoc doc;
        private final LibxmlState libxml;
        private final B1XmlState ownerState;
        private int refs;
        private Map<String, String> registeredClasses;

        DocRef(XmlDoc doc, LibxmlState libxml, B1XmlState ownerState) {
            this.doc = doc;
            this.libxml = libxml;
            this.ownerState = ownerState;
            if (doc != null && doc.nativeHandle != null) {
                libxml.registerNativeDoc(doc);
            }
        }

        void retain() {
            refs++;
        }

        void release() {
            if (--refs == 0 && doc != null) {
                ownerState.docRefs.remove(doc);
                clearAllWrappers(doc);
                doc.close();
                if (libxml != null) {
                    libxml.unregisterNativeDoc(doc);
                }
            }
        }

        void registerNodeClass(String baseLower, String extended) {
            if (extended == null) {
                if (registeredClasses != null) {
                    registeredClasses.remove(baseLower);
                }
                return;
            }
            if (registeredClasses == null) {
                registeredClasses = new HashMap<>();
            }
            registeredClasses.put(baseLower, extended);
        }

        String customClass(String baseLower) {
            return registeredClasses == null ? null : registeredClasses.get(baseLower);
        }

        void copyRegisteredClassesFrom(DocRef source) {
            if (source == null || source.registeredClasses == null || source.registeredClasses.isEmpty()) {
                return;
            }
            if (this.registeredClasses == null) {
                this.registeredClasses = new HashMap<>(source.registeredClasses);
            } else {
                this.registeredClasses.putAll(source.registeredClasses);
            }
        }
    }

    static void clearAllWrappers(XmlNode root) {
        if (root == null) {
            return;
        }
        root.wrapper = null;
        for (XmlNode a = root.firstAttribute(); a != null; a = a.nextSibling()) {
            clearAllWrappers(a);
        }
        for (XmlNode c = root.firstChild(); c != null; c = c.nextSibling()) {
            clearAllWrappers(c);
        }
    }

    // ---------------------------------------------------------------- internal object handles

    /** Base type for all XML internal object states (abstract class, never an interface, per B1-03). */
    abstract static class XmlHandle implements AutoCloseable {
        @Override
        public abstract void close();
    }

    /** Internal state of every DOMNode / DOMDocument / DOMElement / ... wrapper. */
    static final class DomNodeHandle extends XmlHandle {
        XmlNode node;
        DocRef docRef;
        B1InternalObject owner;

        DomNodeHandle(XmlNode node, DocRef docRef, B1InternalObject owner) {
            this.node = node;
            this.docRef = docRef;
            this.owner = owner;
            if (docRef != null) {
                docRef.retain();
            }
        }

        /** Switches a DOMDocument wrapper to a newly loaded XmlDoc, releasing the previous docRef. */
        void replaceDoc(B1RequestContext ctx, XmlDoc next) {
            XmlNode prev = this.node;
            if (prev != null && prev.wrapper == owner) {
                prev.wrapper = null;
            }
            DocRef nextRef = ctx.builtins().xml.docRefFor(ctx, next);
            if (nextRef != null) {
                nextRef.retain();
            }
            DocRef oldRef = this.docRef;
            if (oldRef != null && nextRef != null) {
                nextRef.copyRegisteredClassesFrom(oldRef);
            }
            this.node = next;
            this.docRef = nextRef;
            if (next != null) {
                next.wrapper = owner;
            }
            if (oldRef != null) {
                oldRef.release();
            }
        }

        /** Rebinds this wrapper's docRef after adoptNode / insertion of an unowned node. */
        void rebindDocRef(DocRef nextRef) {
            if (this.docRef == nextRef) {
                return;
            }
            if (nextRef != null) {
                nextRef.retain();
            }
            DocRef oldRef = this.docRef;
            this.docRef = nextRef;
            if (oldRef != null) {
                oldRef.release();
            }
        }

        @Override
        public void close() {
            XmlNode n = this.node;
            B1InternalObject o = this.owner;
            this.node = null;
            this.owner = null;
            if (n != null && n.wrapper == o) {
                n.wrapper = null;
            }
            DocRef d = this.docRef;
            this.docRef = null;
            if (d != null) {
                d.release();
            }
        }
    }

    /** Internal state of DOMImplementation. */
    static final class DomImplHandle extends XmlHandle {
        @Override
        public void close() {
        }
    }

    /** Internal state of DOMNodeList. */
    static final class DomListHandle extends XmlHandle {
        final DomNodeList list;
        private DocRef docRef;

        DomListHandle(DomNodeList list, DocRef docRef) {
            this.list = list;
            this.docRef = docRef;
            if (docRef != null) {
                docRef.retain();
            }
        }

        @Override
        public void close() {
            DocRef d = this.docRef;
            this.docRef = null;
            if (d != null) {
                d.release();
            }
        }
    }

    /** Internal state of DOMNamedNodeMap. */
    static final class DomMapHandle extends XmlHandle {
        final DomNamedNodeMap map;
        private DocRef docRef;

        DomMapHandle(DomNamedNodeMap map, DocRef docRef) {
            this.map = map;
            this.docRef = docRef;
            if (docRef != null) {
                docRef.retain();
            }
        }

        @Override
        public void close() {
            DocRef d = this.docRef;
            this.docRef = null;
            if (d != null) {
                d.release();
            }
        }
    }

    /** Internal state of InternalIterator returned by DOMNodeList::getIterator / DOMNamedNodeMap::getIterator. */
    static final class DomIterHandle extends XmlHandle {
        final DomNodeList list;
        final DomNamedNodeMap map;
        private DocRef docRef;
        int index;

        DomIterHandle(DomNodeList list, DomNamedNodeMap map, DocRef docRef) {
            this.list = list;
            this.map = map;
            this.docRef = docRef;
            if (docRef != null) {
                docRef.retain();
            }
        }

        @Override
        public void close() {
            DocRef d = this.docRef;
            this.docRef = null;
            if (d != null) {
                d.release();
            }
        }
    }

    /** Internal state of DOMXPath. */
    static final class DomXPathHandle extends XmlHandle implements HeldValues {
        final XmlXPath xpath;
        private DocRef docRef;
        private final B1RequestContext ctx;
        boolean phpFunctionsEnabled;
        java.util.Set<String> allowedPhpFunctions;
        Map<String, Map<String, Object>> nsFunctions;

        DomXPathHandle(B1RequestContext ctx, XmlXPath xpath, DocRef docRef) {
            this.ctx = ctx;
            this.xpath = xpath;
            this.docRef = docRef;
            if (docRef != null) {
                docRef.retain();
            }
        }

        void putNsFunction(String ns, String name, Object callable) {
            if (nsFunctions == null) {
                nsFunctions = new HashMap<>();
            }
            Map<String, Object> perNs = nsFunctions.computeIfAbsent(ns, k -> new HashMap<>());
            Object old = perNs.put(name, B1Object.retain(callable));
            B1Object.release(ctx, old);
        }

        @Override
        public void heldValues(Consumer<Object> visit) {
            if (nsFunctions != null) {
                for (Map<String, Object> perNs : nsFunctions.values()) {
                    for (Object cb : perNs.values()) {
                        visit.accept(cb);
                    }
                }
            }
        }

        @Override
        public void close() {
            Map<String, Map<String, Object>> fns = nsFunctions;
            nsFunctions = null;
            Throwable pending = null;
            if (fns != null) {
                for (Map<String, Object> perNs : fns.values()) {
                    for (Object cb : perNs.values()) {
                        pending = B1Thrown.released(ctx, cb, pending);
                    }
                }
            }
            DocRef d = this.docRef;
            this.docRef = null;
            if (d != null) {
                d.release();
            }
            B1Thrown.propagate(pending);
        }
    }

    /** Internal state of SimpleXMLElement and SimpleXMLIterator. */
    static final class SxeHandle extends XmlHandle {
        SxeRef ref;
        private DocRef docRef;
        String className;
        SimpleXmlIterator cursor;
        Map<String, String> xpathNamespaces;

        SxeHandle(SxeRef ref, DocRef docRef, String className) {
            this.ref = ref;
            this.docRef = docRef;
            this.className = className;
            if (docRef != null) {
                docRef.retain();
            }
        }

        SimpleXmlIterator cursor() {
            if (cursor == null && ref != null) {
                cursor = new SimpleXmlIterator(ref, className);
            }
            return cursor;
        }

        Map<String, String> xpathNamespaces() {
            if (xpathNamespaces == null) {
                xpathNamespaces = new HashMap<>();
            }
            return xpathNamespaces;
        }

        @Override
        public void close() {
            this.ref = null;
            this.cursor = null;
            DocRef d = this.docRef;
            this.docRef = null;
            if (d != null) {
                d.release();
            }
        }
    }

    // ---------------------------------------------------------------- wrapping & unwrapping

    /** One PHP object per XmlNode via {@link XmlNode#wrapper} (owned return). */
    static B1InternalObject wrapDomNode(B1RequestContext ctx, XmlNode node) {
        if (node == null) {
            return null;
        }
        if (node.wrapper instanceof B1InternalObject existing) {
            B1Object.retain(existing);
            return existing;
        }
        XmlDoc doc = node instanceof XmlDoc d ? d : node.ownerDocument();
        DocRef docRef = ctx.builtins().xml.docRefFor(ctx, doc);
        String className = domClassName(node, docRef);
        B1InternalObject wrapper = ctx.allocateInternal(className, null);
        DomNodeHandle handle = new DomNodeHandle(node, docRef, wrapper);
        wrapper.setInternal(handle);
        node.wrapper = wrapper;
        return wrapper;
    }

    /** Wraps a newly allocated DOM object (from {@code new DOMDocument}, {@code new DOMElement}, ...). */
    static void bindDomNode(B1RequestContext ctx, B1InternalObject wrapper, XmlNode node) {
        XmlDoc doc = node instanceof XmlDoc d ? d : node.ownerDocument();
        DocRef docRef = ctx.builtins().xml.docRefFor(ctx, doc);
        Object existing = wrapper.internal();
        if (existing instanceof DomNodeHandle oldHandle) {
            oldHandle.close();
        }
        DomNodeHandle handle = new DomNodeHandle(node, docRef, wrapper);
        wrapper.setInternal(handle);
        if (node != null) {
            node.wrapper = wrapper;
        }
    }

    static String domClassName(XmlNode node, DocRef docRef) {
        String base = switch (node.type()) {
            case XmlNode.DOCUMENT, XmlNode.HTML_DOCUMENT -> "DOMDocument";
            case XmlNode.ELEMENT -> "DOMElement";
            case XmlNode.ATTRIBUTE -> "DOMAttr";
            case XmlNode.TEXT -> "DOMText";
            case XmlNode.CDATA -> "DOMCdataSection";
            case XmlNode.COMMENT -> "DOMComment";
            case XmlNode.PI -> "DOMProcessingInstruction";
            case XmlNode.ENTITY_REF -> "DOMEntityReference";
            case XmlNode.FRAGMENT -> "DOMDocumentFragment";
            case XmlNode.DOCTYPE -> "DOMDocumentType";
            case XmlXPath.NAMESPACE_NODE -> "DOMNameSpaceNode";
            default -> "DOMNode";
        };
        if (docRef != null) {
            String custom = docRef.customClass(pl.codeloom.php.ir.AsciiCase.lower(base));
            if (custom != null) {
                return custom;
            }
        }
        return base;
    }

    /** Transfers DocRef ownership for all live DOM wrappers in {@code root}'s subtree after adopt/insert. */
    static void adoptSubtreeRefs(B1RequestContext ctx, XmlNode root, XmlDoc newDoc) {
        if (root == null || newDoc == null) {
            return;
        }
        DocRef nextRef = ctx.builtins().xml.docRefFor(ctx, newDoc);
        adoptSubtreeRecursive(root, nextRef);
    }

    private static void adoptSubtreeRecursive(XmlNode node, DocRef nextRef) {
        if (node.wrapper instanceof B1InternalObject w && w.internal() instanceof DomNodeHandle h) {
            h.rebindDocRef(nextRef);
        }
        for (XmlNode a = node.firstAttribute(); a != null; a = a.nextSibling()) {
            adoptSubtreeRecursive(a, nextRef);
        }
        for (XmlNode c = node.firstChild(); c != null; c = c.nextSibling()) {
            adoptSubtreeRecursive(c, nextRef);
        }
    }

    static B1InternalObject wrapNodeList(B1RequestContext ctx, DomNodeList list, XmlDoc doc) {
        DocRef docRef = ctx.builtins().xml.docRefFor(ctx, doc);
        return ctx.allocateInternal("DOMNodeList", new DomListHandle(list, docRef));
    }

    static B1InternalObject wrapNamedNodeMap(B1RequestContext ctx, DomNamedNodeMap map, XmlDoc doc) {
        DocRef docRef = ctx.builtins().xml.docRefFor(ctx, doc);
        return ctx.allocateInternal("DOMNamedNodeMap", new DomMapHandle(map, docRef));
    }

    static B1InternalObject wrapSxe(B1RequestContext ctx, SxeRef ref, String className) {
        if (ref == null) {
            return null;
        }
        XmlDoc doc = ref.node() == null ? null : ref.node().ownerDocument();
        DocRef docRef = ctx.builtins().xml.docRefFor(ctx, doc);
        String cls = className == null || className.isEmpty() ? SimpleXmlCore.SIMPLE_XML_ELEMENT_CLASS : className;
        return ctx.allocateInternal(cls, new SxeHandle(ref, docRef, cls));
    }

    static XmlNode requireDomNode(B1RequestContext ctx, B1Object self, String caller) {
        if (self instanceof B1InternalObject in && in.internal() instanceof DomNodeHandle h && h.node != null) {
            return h.node;
        }
        throw ctx.error("Error", caller + "(): Couldn't fetch " + self.definition().name());
    }

    static XmlDoc requireDomDoc(B1RequestContext ctx, B1Object self, String caller) {
        XmlNode n = requireDomNode(ctx, self, caller);
        if (n instanceof XmlDoc d) {
            return d;
        }
        throw ctx.error("Error", caller + "(): Couldn't fetch DOMDocument");
    }

    static SxeHandle requireSxe(B1RequestContext ctx, B1Object self) {
        if (self instanceof B1InternalObject in && in.internal() instanceof SxeHandle h && h.ref != null) {
            return h;
        }
        throw ctx.error("Error", "Node no longer exists");
    }

    /** Creates a LibXMLError PHP object populated from a core {@link LibxmlError}. */
    static B1Object wrapLibxmlError(B1RequestContext ctx, LibxmlError err) {
        B1Object obj = ctx.allocate("libxmlerror", "LibXMLError");
        obj.constructing = false;
        obj.write(ctx, "level", (long) err.level());
        obj.write(ctx, "code", (long) err.code());
        obj.write(ctx, "column", (long) err.column());
        obj.write(ctx, "message", B1Bytes.ofUtf8(err.message()));
        obj.write(ctx, "file", B1Bytes.ofUtf8(err.file()));
        obj.write(ctx, "line", (long) err.line());
        return obj;
    }

    // ---------------------------------------------------------------- warnings & exception mapping

    /** Emits pending libxml diagnostics as E_WARNING ("Class::method(): <warningText>"). */
    static void drainWarnings(B1RequestContext ctx, String caller) {
        List<LibxmlError> warnings = ctx.builtins().core.libxml.drainWarnings();
        for (LibxmlError err : warnings) {
            ctx.diagnostic("Warning", caller + "(): " + err.warningText());
        }
    }

    /**
     * Emits pending libxml diagnostics in php-src ext/simplexml's xmlGenericError format (message + source line +
     * caret) when internal errors are off.
     */
    static void drainSimpleXmlWarnings(B1RequestContext ctx, String caller, byte[] source) {
        List<LibxmlError> warnings = ctx.builtins().core.libxml.drainWarnings();
        if (warnings.isEmpty()) {
            return;
        }
        String text = source == null ? "" : new String(source, StandardCharsets.UTF_8);
        String[] lines = text.split("\r\n|\n|\r", -1);
        for (LibxmlError err : warnings) {
            String msg = err.message().endsWith("\n")
                    ? err.message().substring(0, err.message().length() - 1) : err.message();
            if (err.line() <= 0 && err.column() <= 0 && err.file().isEmpty()) {
                ctx.diagnostic("Warning", caller + "(): " + msg);
                continue;
            }
            if (err.code() >= 200 && err.code() < 300) {
                ctx.diagnostic("Warning", caller + "(): namespace error : " + msg);
            } else {
                String where = err.file().isEmpty() ? "Entity" : err.file();
                ctx.diagnostic("Warning", caller + "(): " + where + ": line " + err.line() + ": parser error : " + msg);
            }
            int idx = err.line() - 1;
            String srcLine = idx >= 0 && idx < lines.length ? lines[idx] : "";
            ctx.diagnostic("Warning", caller + "(): " + srcLine);
            int col = Math.max(0, err.column() - 1);
            ctx.diagnostic("Warning", caller + "(): " + " ".repeat(col) + "^");
        }
    }

    /** Maps core XML exceptions to their exact PHP exception classes. */
    static RuntimeException mapException(B1RequestContext ctx, String caller, RuntimeException ex) {
        if (ex instanceof B1Thrown || ex instanceof B1Exit) {
            return ex;
        }
        if (ex instanceof DomException dom) {
            B1Thrown thrown = ctx.error("DOMException", dom.getMessage());
            thrown.exception.write(ctx, "code", (long) dom.code);
            return thrown;
        }
        if (ex instanceof SimpleXmlCore.ParseException parse) {
            return ctx.error("Exception", parse.getMessage());
        }
        if (ex instanceof SimpleXmlCore.TypeException type) {
            return ctx.error("TypeError", type.getMessage());
        }
        if (ex instanceof IllegalArgumentException arg) {
            String msg = arg.getMessage() == null ? "Invalid argument" : arg.getMessage();
            if (!msg.startsWith(caller + "(): ")) {
                msg = caller + "(): " + msg;
            }
            return ctx.error("ValueError", msg);
        }
        if (ex instanceof IllegalStateException state) {
            return ctx.error("Error", state.getMessage() == null ? "Invalid XML state" : state.getMessage());
        }
        if (ex instanceof UnsupportedOperationException unsup) {
            return ctx.error("Error", unsup.getMessage() == null ? caller + "() is not implemented" : unsup.getMessage());
        }
        return ex;
    }

    // ---------------------------------------------------------------- stream I/O (load / save / loadHTMLFile / ...)

    /** Reads a file/stream via {@link StreamCore}, emitting php-src warnings on failure and returning null. */
    static byte[] readFileBytes(B1RequestContext ctx, String caller, byte[] filename) {
        if (filename == null || filename.length == 0) {
            throw ctx.error("ValueError", caller + "(): Argument #1 ($filename) must not be empty");
        }
        for (byte b : filename) {
            if (b == 0) {
                throw ctx.error("ValueError", caller + "(): Argument #1 ($filename) must not contain any null bytes");
            }
        }
        String path = XmlStrings.str(filename);
        PhpStream stream = StreamCore.open(ctx.builtins().host, caller, path, "rb");
        if (stream == null) {
            return null;
        }
        try {
            return stream.readAll(-1);
        } finally {
            StreamCore.close(ctx.builtins().host, stream);
        }
    }

    /** Writes serialized XML/HTML bytes to a file/stream via {@link StreamCore}; returns byte count or null on error. */
    static Long writeFileBytes(B1RequestContext ctx, String caller, byte[] filename, byte[] data) {
        if (filename == null || filename.length == 0) {
            throw ctx.error("ValueError", caller + "(): Argument #1 ($filename) must not be empty");
        }
        for (byte b : filename) {
            if (b == 0) {
                throw ctx.error("ValueError", caller + "(): Argument #1 ($filename) must not contain any null bytes");
            }
        }
        String path = XmlStrings.str(filename);
        PhpStream stream = StreamCore.open(ctx.builtins().host, caller, path, "wb");
        if (stream == null) {
            return null;
        }
        try {
            long written = stream.write(data);
            return written < 0 ? null : Long.valueOf(written);
        } finally {
            StreamCore.close(ctx.builtins().host, stream);
        }
    }

    /** Validates a stream-context resource for {@code libxml_set_streams_context}. */
    static void validateStreamsContext(B1RequestContext ctx, Object resource) {
        StreamContextCore.fromArgument(ctx.builtins().host, resource, "libxml_set_streams_context", 1, "context", false);
    }

    /** Adapts a PHP callable installed via {@code libxml_set_external_entity_loader} to {@link LibxmlState.ExternalEntityLoader}. */
    private static final class B1EntityLoader implements LibxmlState.ExternalEntityLoader {
        private final B1RequestContext ctx;
        private final Object callable;

        B1EntityLoader(B1RequestContext ctx, Object callable) {
            this.ctx = ctx;
            this.callable = callable;
        }

        @Override
        public LibxmlState.ExternalEntity resolve(String publicId, String systemId,
                LibxmlState.ExternalEntityContext context) {
            B1Array ctxArr = new B1Array(4);
            ctxArr.put(ctx, B1Bytes.ofUtf8("directory"),
                    context.directory() == null ? null : B1Bytes.ofUtf8(context.directory()));
            ctxArr.put(ctx, B1Bytes.ofUtf8("intSubName"),
                    context.intSubName() == null ? null : B1Bytes.ofUtf8(context.intSubName()));
            ctxArr.put(ctx, B1Bytes.ofUtf8("extSubURI"),
                    context.extSubUri() == null ? null : B1Bytes.ofUtf8(context.extSubUri()));
            ctxArr.put(ctx, B1Bytes.ofUtf8("extSubSystem"),
                    context.extSubSystem() == null ? null : B1Bytes.ofUtf8(context.extSubSystem()));
            Object pub = publicId == null ? null : B1Bytes.ofUtf8(publicId);
            Object sys = systemId == null ? null : B1Bytes.ofUtf8(systemId);
            Object result = null;
            try {
                result = ctx.callInternal(callable, new Object[] {pub, sys, ctxArr});
            } finally {
                B1Object.release(ctx, ctxArr);
            }
            if (result == null || Boolean.FALSE.equals(result)) {
                return null;
            }
            try {
                if (result instanceof PhpResource res && res.getHandle() instanceof PhpStream stream) {
                    byte[] bytes = stream.readAll(-1);
                    return new LibxmlState.ExternalEntity(bytes, systemId == null ? "" : systemId);
                }
                if (result instanceof B1Bytes || result instanceof String) {
                    byte[] path = B1Bytes.bytes(result);
                    byte[] bytes = readFileBytes(ctx, "libxml_external_entity_loader", path);
                    return bytes == null ? null : new LibxmlState.ExternalEntity(bytes, XmlStrings.str(path));
                }
                return null;
            } finally {
                B1Object.release(ctx, result);
            }
        }
    }
}
