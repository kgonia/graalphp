package pl.codeloom.php.core.xml;

import java.util.List;

/**
 * ext/dom over the shared graph: the semantics of {@code DOMImplementation}, {@code DOMDocument},
 * {@code DOMDocumentType}, {@code DOMDocumentFragment}, {@code DOMNode}, {@code DOMElement}, {@code DOMAttr},
 * {@code DOMCharacterData}/{@code DOMText}/{@code DOMCdataSection}/{@code DOMComment}/{@code DOMProcessingInstruction},
 * {@code DOMNodeList} and {@code DOMNamedNodeMap} as PHP 8.5.13 has them. Each PHP object wraps one {@link XmlNode}
 * (the adapter caches it in {@link XmlNode#wrapper}, giving php-src's identity: {@code $a->firstChild ===
 * $a->firstChild}); a DOMDocument wraps an {@link XmlDoc}.
 *
 * <p>Values cross the boundary as PHP strings (byte[], UTF-8). Errors that PHP throws as {@code DOMException} are
 * {@link DomException}s; PHP {@code ValueError}s are {@link IllegalArgumentException}s whose message is the text after
 * "Class::method(): " ({@code "Argument #1 ($source) must not be empty"}). libxml2 diagnostics go to the
 * {@link LibxmlState}.
 *
 * <p>TODO(XML-5+): C14N, DTD/XSD/RelaxNG validation ({@code validate}, {@code schemaValidate}, {@code relaxNGValidate}),
 * and the PHP 8.4 {@code Dom\*} classes.
 */
public final class DomCore {
    /** DOMNode::compareDocumentPosition bitmask constants. */
    public static final int DOCUMENT_POSITION_DISCONNECTED = 0x01;
    public static final int DOCUMENT_POSITION_PRECEDING = 0x02;
    public static final int DOCUMENT_POSITION_FOLLOWING = 0x04;
    public static final int DOCUMENT_POSITION_CONTAINS = 0x08;
    public static final int DOCUMENT_POSITION_CONTAINED_BY = 0x10;
    public static final int DOCUMENT_POSITION_IMPLEMENTATION_SPECIFIC = 0x20;

    private DomCore() {
    }

    // ---------------------------------------------------------------- DOMImplementation

    /** DOMImplementation::hasFeature(string $feature, string $version): bool. */
    public static boolean hasFeature(byte[] feature, byte[] version) {
        String f = XmlStrings.str(feature);
        String v = XmlStrings.str(version);
        if (f == null || !f.equalsIgnoreCase("xml")) {
            return false;
        }
        return v == null || v.isEmpty() || "1.0".equals(v) || "2.0".equals(v);
    }

    /** DOMImplementation::createDocumentType(string $qualifiedName, string $publicId = "", string $systemId = ""). */
    public static XmlDoctype createDocumentType(byte[] qualifiedName, byte[] publicId, byte[] systemId) {
        String qn = XmlStrings.str(qualifiedName);
        if (qn == null || qn.isEmpty()) {
            throw new DomException(DomException.INVALID_CHARACTER_ERR);
        }
        DomTreeOps.validateQName("urn:check", qn, false);
        String pub = publicId == null || publicId.length == 0 ? null : XmlStrings.str(publicId);
        String sys = systemId == null || systemId.length == 0 ? null : XmlStrings.str(systemId);
        return new XmlDoctype(null, qn, pub, sys);
    }

    /** DOMImplementation::createDocument(?string $namespace = null, string $qualifiedName = "", ?DOMDocumentType $doctype = null). */
    public static XmlDoc createImplementationDocument(LibxmlState state, byte[] namespaceUri, byte[] qualifiedName,
            XmlDoctype doctype) {
        if (doctype != null && doctype.doc != null) {
            throw new DomException(DomException.WRONG_DOCUMENT_ERR);
        }
        XmlDoc doc = new XmlDoc();
        if (doctype != null) {
            doctype.doc = doc;
            doc.appendChild(doctype);
        }
        if (qualifiedName != null && qualifiedName.length > 0) {
            doc.appendChild(createElementNS(doc, state, namespaceUri, qualifiedName, null));
        } else if (namespaceUri != null && namespaceUri.length > 0) {
            throw new DomException(DomException.NAMESPACE_ERR);
        }
        return doc;
    }

    // ---------------------------------------------------------------- DOMDocument: load / save / files

    /** new DOMDocument(string $version = "1.0", string $encoding = ""). */
    public static XmlDoc createDocument(byte[] version, byte[] encoding) {
        XmlDoc doc = new XmlDoc();
        doc.version = version == null ? "1.0" : XmlStrings.str(version);
        if (encoding != null && encoding.length > 0) {
            setEncoding(doc, encoding);
        }
        return doc;
    }

    /**
     * DOMDocument::loadXML(string $source, int $options = 0): bool. Returns the newly parsed document or null (false).
     */
    public static XmlDoc loadXml(XmlBackend backend, LibxmlState state, byte[] source, long options) {
        return loadXml(backend, state, null, source, options);
    }

    /** As {@link #loadXml(XmlBackend, LibxmlState, byte[], long)}, honoring and preserving {@code currentDoc}'s properties. */
    public static XmlDoc loadXml(XmlBackend backend, LibxmlState state, XmlDoc currentDoc, byte[] source, long options) {
        if (source == null || source.length == 0) {
            throw new IllegalArgumentException("Argument #1 ($source) must not be empty");
        }
        int eff = currentDoc == null ? (int) options : currentDoc.effectiveOptions((int) options);
        XmlDoc parsed = backend.parseXml(source, eff, state, null);
        if (parsed != null && currentDoc != null) {
            currentDoc.copyPropertiesTo(parsed);
        }
        return parsed;
    }

    /**
     * DOMDocument::load(string $filename, int $options = 0): bool over already-read file bytes + URI (I/O through
     * {@code PhpStreams} / {@link LibxmlState#streamsContext} is wired in XML-4).
     */
    public static XmlDoc load(XmlBackend backend, LibxmlState state, byte[] source, String uri, long options) {
        return load(backend, state, null, source, uri, options);
    }

    /** As {@link #load(XmlBackend, LibxmlState, byte[], String, long)}, honoring and preserving {@code currentDoc}'s properties. */
    public static XmlDoc load(XmlBackend backend, LibxmlState state, XmlDoc currentDoc, byte[] source, String uri,
            long options) {
        if (uri == null || uri.isEmpty()) {
            throw new IllegalArgumentException("Argument #1 ($filename) must not be empty");
        }
        int eff = currentDoc == null ? (int) options : currentDoc.effectiveOptions((int) options);
        byte[] bytes = source == null ? new byte[0] : source;
        XmlDoc parsed = backend.parseXml(bytes, eff, state, uri);
        if (parsed != null && currentDoc != null) {
            currentDoc.copyPropertiesTo(parsed);
        }
        return parsed;
    }

    /**
     * DOMDocument::loadHTML(string $source, int $options = 0): bool: libxml2's tolerant HTML 4 parser.
     */
    public static XmlDoc loadHtml(XmlBackend backend, LibxmlState state, byte[] source, long options) {
        return loadHtml(backend, state, null, source, options);
    }

    /** As {@link #loadHtml(XmlBackend, LibxmlState, byte[], long)}, honoring and preserving {@code currentDoc}'s properties. */
    public static XmlDoc loadHtml(XmlBackend backend, LibxmlState state, XmlDoc currentDoc, byte[] source, long options) {
        if (source == null || source.length == 0) {
            throw new IllegalArgumentException("Argument #1 ($source) must not be empty");
        }
        int eff = currentDoc == null ? (int) options : currentDoc.effectiveOptions((int) options);
        XmlDoc parsed = backend.parseHtml(source, eff, state, null);
        if (parsed != null && currentDoc != null) {
            currentDoc.copyPropertiesTo(parsed);
        }
        return parsed;
    }

    /**
     * DOMDocument::loadHTMLFile(string $filename, int $options = 0): bool over already-read bytes + URI.
     */
    public static XmlDoc loadHtmlFile(XmlBackend backend, LibxmlState state, byte[] source, String uri, long options) {
        return loadHtmlFile(backend, state, null, source, uri, options);
    }

    /** As {@link #loadHtmlFile(XmlBackend, LibxmlState, byte[], String, long)}, honoring {@code currentDoc}'s properties. */
    public static XmlDoc loadHtmlFile(XmlBackend backend, LibxmlState state, XmlDoc currentDoc, byte[] source,
            String uri, long options) {
        if (uri == null || uri.isEmpty()) {
            throw new IllegalArgumentException("Argument #1 ($filename) must not be empty");
        }
        int eff = currentDoc == null ? (int) options : currentDoc.effectiveOptions((int) options);
        byte[] bytes = source == null ? new byte[0] : source;
        XmlDoc parsed = backend.parseHtml(bytes, eff, state, uri);
        if (parsed != null && currentDoc != null) {
            currentDoc.copyPropertiesTo(parsed);
        }
        return parsed;
    }

    /**
     * DOMDocument::saveXML(?DOMNode $node = null, int $options = 0): string|false.
     */
    public static byte[] saveXml(XmlBackend backend, XmlDoc doc, XmlNode node, long options, boolean formatOutput) {
        if (node != null && node.doc != doc) {
            throw new DomException(DomException.WRONG_DOCUMENT_ERR);
        }
        return backend.serialize(doc, node, (int) options, formatOutput);
    }

    /** As {@link #saveXml}, reading {@code doc.formatOutput} and reporting serializer diagnostics to {@code state}. */
    public static byte[] saveXml(XmlBackend backend, LibxmlState state, XmlDoc doc, XmlNode node, long options) {
        if (node != null && node.doc != doc) {
            throw new DomException(DomException.WRONG_DOCUMENT_ERR);
        }
        return backend.serialize(doc, node, (int) options, doc.formatOutput, state);
    }

    /** DOMDocument::save(string $filename, int $options = 0): serialized document bytes for the stream layer to write. */
    public static byte[] save(XmlBackend backend, LibxmlState state, XmlDoc doc, long options) {
        return backend.serialize(doc, null, (int) options, doc.formatOutput, state);
    }

    /**
     * DOMDocument::saveHTML(?DOMNode $node = null): string|false.
     */
    public static byte[] saveHtml(XmlBackend backend, XmlDoc doc, XmlNode node, boolean formatOutput) {
        if (node != null && node.doc != doc) {
            throw new DomException(DomException.WRONG_DOCUMENT_ERR);
        }
        return backend.serializeHtml(doc, node, formatOutput);
    }

    /** As {@link #saveHtml(XmlBackend, XmlDoc, XmlNode, boolean)}, reading {@code doc.formatOutput}. */
    public static byte[] saveHtml(XmlBackend backend, XmlDoc doc, XmlNode node) {
        return saveHtml(backend, doc, node, doc.formatOutput);
    }

    /** DOMDocument::saveHTMLFile(string $filename): serialized HTML document bytes for the stream layer to write. */
    public static byte[] saveHtmlFile(XmlBackend backend, XmlDoc doc) {
        return backend.serializeHtml(doc, null, doc.formatOutput);
    }

    // ---------------------------------------------------------------- DOMDocument properties

    /** DOMDocument::$documentElement. */
    public static XmlNode documentElement(XmlDoc doc) {
        return doc.documentElement();
    }

    /** DOMDocument::$doctype. */
    public static XmlDoctype doctype(XmlDoc doc) {
        return doc.doctype();
    }

    /** DOMDocument::$encoding: ?string. */
    public static byte[] encoding(XmlDoc doc) {
        return XmlStrings.bytes(doc.encoding);
    }

    /** DOMDocument::$xmlEncoding (read-only): ?string. */
    public static byte[] xmlEncoding(XmlDoc doc) {
        return XmlStrings.bytes(doc.xmlEncoding != null ? doc.xmlEncoding : doc.encoding);
    }

    /** DOMDocument::$encoding = ?string (throws IllegalArgumentException = PHP ValueError on unknown encoding). */
    public static void setEncoding(XmlDoc doc, byte[] encoding) {
        if (encoding == null || encoding.length == 0) {
            doc.encoding = null;
            return;
        }
        String enc = XmlStrings.str(encoding);
        if (!XmlInput.isUtf8(enc) && XmlInput.charset(enc) == null) {
            throw new IllegalArgumentException("Invalid document encoding");
        }
        doc.encoding = enc;
        if (doc.xmlEncoding == null) {
            doc.xmlEncoding = enc;
        }
    }

    /** DOMDocument::$xmlStandalone / $standalone: bool. */
    public static boolean xmlStandalone(XmlDoc doc) {
        return doc.standalone == 1;
    }

    public static void setXmlStandalone(XmlDoc doc, boolean standalone) {
        doc.standalone = standalone ? 1 : 0;
    }

    /** DOMDocument::$xmlVersion / $version: ?string. */
    public static byte[] xmlVersion(XmlDoc doc) {
        return XmlStrings.bytes(doc.version);
    }

    public static void setXmlVersion(XmlDoc doc, byte[] version) {
        doc.version = version == null ? "1.0" : XmlStrings.str(version);
    }

    /** DOMDocument::$documentURI: ?string. */
    public static byte[] documentUri(XmlDoc doc) {
        return XmlStrings.bytes(doc.uri);
    }

    public static void setDocumentUri(XmlDoc doc, byte[] uri) {
        doc.uri = uri == null ? null : XmlStrings.str(uri);
    }

    public static boolean preserveWhiteSpace(XmlDoc doc) {
        return doc.preserveWhiteSpace;
    }

    public static void setPreserveWhiteSpace(XmlDoc doc, boolean preserve) {
        doc.preserveWhiteSpace = preserve;
    }

    public static boolean formatOutput(XmlDoc doc) {
        return doc.formatOutput;
    }

    public static void setFormatOutput(XmlDoc doc, boolean format) {
        doc.formatOutput = format;
    }

    public static boolean validateOnParse(XmlDoc doc) {
        return doc.validateOnParse;
    }

    public static void setValidateOnParse(XmlDoc doc, boolean validate) {
        doc.validateOnParse = validate;
    }

    public static boolean resolveExternals(XmlDoc doc) {
        return doc.resolveExternals;
    }

    public static void setResolveExternals(XmlDoc doc, boolean resolve) {
        doc.resolveExternals = resolve;
    }

    public static boolean substituteEntities(XmlDoc doc) {
        return doc.substituteEntities;
    }

    public static void setSubstituteEntities(XmlDoc doc, boolean substitute) {
        doc.substituteEntities = substitute;
    }

    public static boolean recover(XmlDoc doc) {
        return doc.recover;
    }

    public static void setRecover(XmlDoc doc, boolean recover) {
        doc.recover = recover;
    }

    public static boolean strictErrorChecking(XmlDoc doc) {
        return doc.strictErrorChecking;
    }

    public static void setStrictErrorChecking(XmlDoc doc, boolean strict) {
        doc.strictErrorChecking = strict;
    }

    // ---------------------------------------------------------------- factories

    /**
     * DOMDocument::createElement(string $localName, string $value = ""): decodes entities in {@code value} as
     * {@code xmlNewDocNode} / {@code xmlStringGetNodeList}.
     */
    public static XmlNode createElement(XmlDoc doc, byte[] name, byte[] value) {
        return createElement(doc, null, name, value);
    }

    /** As {@link #createElement(XmlDoc, byte[], byte[])}, reporting unterminated-entity diagnostics to {@code state}. */
    public static XmlNode createElement(XmlDoc doc, LibxmlState state, byte[] name, byte[] value) {
        String n = XmlStrings.str(name);
        if (!XmlStrings.isName(n)) {
            throw new DomException(DomException.INVALID_CHARACTER_ERR);
        }
        XmlNode e = doc.createElement(n);
        if (value != null && value.length > 0) {
            XmlEntities.appendDecodedValue(doc, state, e, XmlStrings.str(value));
        }
        return e;
    }

    /** DOMDocument::createElementNS(?string $namespace, string $qualifiedName, string $value = ""). */
    public static XmlNode createElementNS(XmlDoc doc, LibxmlState state, byte[] namespaceUri, byte[] qualifiedName,
            byte[] value) {
        String uri = namespaceUri == null ? null : XmlStrings.str(namespaceUri);
        String qn = XmlStrings.str(qualifiedName);
        DomTreeOps.QName parsed = DomTreeOps.validateQName(uri, qn, false);
        XmlNode e = doc.createElement(parsed.qualified());
        if ("xml".equals(parsed.prefix())) {
            e.ns = XmlNamespace.XML;
        } else if (uri != null) {
            if (!uri.isEmpty() || parsed.prefix() != null) {
                e.ns = e.declareNamespace(parsed.prefix(), uri);
            } else {
                e.ns = e.declareNamespace(null, "");
            }
        }
        if (value != null && value.length > 0) {
            XmlEntities.appendDecodedValue(doc, state, e, XmlStrings.str(value));
        }
        return e;
    }

    /**
     * DOMDocument::createAttributeNS(?string $namespace, string $qualifiedName): DOMAttr|false (null when the document
     * has no root element, after reporting "Document Missing Root Element" if {@code state} is given).
     */
    public static XmlNode createAttributeNS(XmlDoc doc, byte[] namespaceUri, byte[] qualifiedName) {
        return createAttributeNS(doc, null, namespaceUri, qualifiedName);
    }

    public static XmlNode createAttributeNS(XmlDoc doc, LibxmlState state, byte[] namespaceUri, byte[] qualifiedName) {
        XmlNode root = doc.documentElement();
        if (root == null) {
            if (state != null) {
                state.report(new LibxmlError(XmlOptions.LIBXML_ERR_WARNING, 0, 0,
                        "Document Missing Root Element", "", 0));
            }
            return null;
        }
        String uri = namespaceUri == null ? null : XmlStrings.str(namespaceUri);
        String qn = XmlStrings.str(qualifiedName);
        DomTreeOps.QName parsed = DomTreeOps.validateQName(uri, qn, true);
        if (uri == null || uri.isEmpty()) {
            return doc.createAttribute(parsed.local(), "");
        }
        if ("xml".equals(parsed.prefix())) {
            XmlNode a = doc.createAttribute(parsed.qualified(), "");
            a.ns = XmlNamespace.XML;
            return a;
        }
        if ("xmlns".equals(parsed.qualified())) {
            XmlNode a = doc.createAttribute("xmlns", "");
            a.ns = new XmlNamespace(null, XmlNamespace.XMLNS_URI);
            return a;
        }
        XmlNamespace bound;
        String finalQName;
        if (parsed.prefix() != null) {
            XmlNamespace existing = root.lookupNamespace(parsed.prefix());
            bound = existing != null && existing.uri.equals(uri)
                    ? existing : root.declareNamespace(parsed.prefix(), uri);
            finalQName = parsed.qualified();
        } else {
            bound = findPrefixedNamespaceOn(root, uri);
            if (bound == null) {
                String pfx = DomTreeOps.generateFreePrefix(root, "default", false, uri);
                bound = root.declareNamespace(pfx, uri);
            }
            finalQName = bound.prefix + ":" + parsed.local();
        }
        XmlNode a = doc.createAttribute(finalQName, "");
        a.ns = bound;
        return a;
    }

    private static XmlNamespace findPrefixedNamespaceOn(XmlNode elem, String uri) {
        for (XmlNode cur = elem; cur != null; cur = cur.parent) {
            for (XmlNamespace d = cur.nsDefs; d != null; d = d.next) {
                if (d.prefix != null && uri.equals(d.uri)) {
                    return d;
                }
            }
        }
        return null;
    }

    public static XmlNode createTextNode(XmlDoc doc, byte[] data) {
        return doc.createText(XmlStrings.str(data));
    }

    public static XmlNode createComment(XmlDoc doc, byte[] data) {
        return doc.createComment(XmlStrings.str(data));
    }

    public static XmlNode createCdataSection(XmlDoc doc, byte[] data) {
        return doc.createCdata(XmlStrings.str(data));
    }

    public static XmlNode createProcessingInstruction(XmlDoc doc, byte[] target, byte[] data) {
        String t = XmlStrings.str(target);
        if (!XmlStrings.isName(t)) {
            throw new DomException(DomException.INVALID_CHARACTER_ERR);
        }
        return doc.createProcessingInstruction(t, data == null ? "" : XmlStrings.str(data));
    }

    public static XmlNode createAttribute(XmlDoc doc, byte[] name) {
        String n = XmlStrings.str(name);
        if (!XmlStrings.isName(n)) {
            throw new DomException(DomException.INVALID_CHARACTER_ERR);
        }
        return doc.createAttribute(n, "");
    }

    public static XmlNode createEntityReference(XmlDoc doc, byte[] name) {
        String n = XmlStrings.str(name);
        if (!XmlStrings.isName(n)) {
            throw new DomException(DomException.INVALID_CHARACTER_ERR);
        }
        XmlNode ref = doc.createEntityReference(n);
        XmlEntities.populateEntityChildren(doc, null, ref);
        return ref;
    }

    public static XmlNode createDocumentFragment(XmlDoc doc) {
        return doc.createFragment();
    }

    // ---------------------------------------------------------------- standalone node constructors (new DOMElement, ...)

    /** new DOMElement(string $qualifiedName, ?string $value = "", string $namespace = ""). */
    public static XmlNode newStandaloneElement(LibxmlState state, byte[] qualifiedName, byte[] value, byte[] namespaceUri) {
        String qn = XmlStrings.str(qualifiedName);
        String uri = namespaceUri == null || namespaceUri.length == 0 ? null : XmlStrings.str(namespaceUri);
        XmlNode e;
        if (uri != null) {
            DomTreeOps.QName parsed = DomTreeOps.validateQName(uri, qn, false);
            e = new XmlNode(XmlNode.ELEMENT, null);
            XmlDoc.setQualifiedName(e, parsed.qualified());
            if ("xml".equals(parsed.prefix())) {
                e.ns = XmlNamespace.XML;
            } else {
                e.ns = e.declareNamespace(parsed.prefix(), uri);
            }
        } else {
            if (!XmlStrings.isName(qn)) {
                throw new DomException(DomException.INVALID_CHARACTER_ERR);
            }
            e = new XmlNode(XmlNode.ELEMENT, null);
            XmlDoc.setQualifiedName(e, qn);
        }
        if (value != null && value.length > 0) {
            XmlEntities.appendDecodedValue(null, state, e, XmlStrings.str(value));
        }
        return e;
    }

    /** new DOMAttr(string $name, string $value = ""). */
    public static XmlNode newStandaloneAttr(byte[] name, byte[] value) {
        String n = XmlStrings.str(name);
        if (!XmlStrings.isName(n)) {
            throw new DomException(DomException.INVALID_CHARACTER_ERR);
        }
        XmlNode a = new XmlNode(XmlNode.ATTRIBUTE, null);
        XmlDoc.setQualifiedName(a, n);
        a.value = value == null ? "" : XmlStrings.str(value);
        return a;
    }

    /** new DOMText(string $data = ""). */
    public static XmlNode newStandaloneText(byte[] data) {
        XmlNode t = new XmlNode(XmlNode.TEXT, null);
        t.value = data == null ? "" : XmlStrings.str(data);
        return t;
    }

    /** new DOMCdataSection(string $data). */
    public static XmlNode newStandaloneCdata(byte[] data) {
        XmlNode t = new XmlNode(XmlNode.CDATA, null);
        t.value = data == null ? "" : XmlStrings.str(data);
        return t;
    }

    /** new DOMComment(string $data = ""). */
    public static XmlNode newStandaloneComment(byte[] data) {
        XmlNode t = new XmlNode(XmlNode.COMMENT, null);
        t.value = data == null ? "" : XmlStrings.str(data);
        return t;
    }

    /** new DOMProcessingInstruction(string $name, string $value = ""). */
    public static XmlNode newStandalonePi(byte[] target, byte[] data) {
        String t = XmlStrings.str(target);
        if (!XmlStrings.isName(t)) {
            throw new DomException(DomException.INVALID_CHARACTER_ERR);
        }
        XmlNode p = new XmlNode(XmlNode.PI, null);
        p.name = t;
        p.localName = t;
        p.value = data == null ? "" : XmlStrings.str(data);
        return p;
    }

    /** new DOMEntityReference(string $name). */
    public static XmlNode newStandaloneEntityRef(byte[] name) {
        String n = XmlStrings.str(name);
        if (!XmlStrings.isName(n)) {
            throw new DomException(DomException.INVALID_CHARACTER_ERR);
        }
        XmlNode r = new XmlNode(XmlNode.ENTITY_REF, null);
        r.name = n;
        r.localName = n;
        return r;
    }

    /** new DOMDocumentFragment(). */
    public static XmlNode newStandaloneFragment() {
        return new XmlNode(XmlNode.FRAGMENT, null);
    }

    /** DOMDocumentFragment::appendXML(string $data): bool. */
    public static boolean appendXml(XmlBackend backend, LibxmlState state, XmlNode fragment, byte[] data) {
        if (fragment == null || fragment.type != XmlNode.FRAGMENT) {
            throw new DomException(DomException.NOT_SUPPORTED_ERR);
        }
        int eff = fragment.doc == null ? 0 : fragment.doc.effectiveOptions(0);
        return backend.parseBalancedChunk(fragment.doc, fragment, data, eff, state);
    }

    /** DOMDocument::importNode(DOMNode $node, bool $deep = false): a copy owned by doc. */
    public static XmlNode importNode(XmlDoc doc, XmlNode node, boolean deep) {
        if (node.type == XmlNode.DOCUMENT || node.type == XmlNode.HTML_DOCUMENT || node.type == XmlNode.DOCTYPE) {
            throw new DomException(DomException.NOT_SUPPORTED_ERR);
        }
        return node.copy(doc, deep);
    }

    /** DOMDocument::adoptNode(DOMNode $node): the node itself, now owned by doc. */
    public static XmlNode adoptNode(XmlDoc doc, XmlNode node) {
        if (node.type == XmlNode.DOCUMENT || node.type == XmlNode.HTML_DOCUMENT || node.type == XmlNode.DOCTYPE) {
            throw new DomException(DomException.NOT_SUPPORTED_ERR);
        }
        return doc.adopt(node);
    }

    // ---------------------------------------------------------------- DOMNode: tree & traversal

    /** DOMNode::appendChild(DOMNode $node): the appended node, or null (PHP false) if parent is a leaf node. */
    public static XmlNode appendChild(XmlNode parent, XmlNode child) {
        return insertBefore(parent, child, null);
    }

    /** DOMNode::insertBefore(DOMNode $node, ?DOMNode $child = null). */
    public static XmlNode insertBefore(XmlNode parent, XmlNode child, XmlNode ref) {
        if (!DomTreeOps.checkLegacyInsertion(parent, child, null)) {
            return null;
        }
        if (ref != null && ref.parent != parent) {
            throw new DomException(DomException.NOT_FOUND_ERR);
        }
        if (ref == child) {
            return child;
        }
        List<XmlNode> movedElements = child.type == XmlNode.FRAGMENT ? child.elementChildren() : null;
        DomTreeOps.deduplicateBeforeInsert(parent, child);
        XmlNode res = parent.insertBefore(child, ref);
        if (movedElements != null) {
            for (XmlNode el : movedElements) {
                DomTreeOps.reconcileAfterInsert(el);
            }
        } else if (child.type == XmlNode.ELEMENT) {
            DomTreeOps.reconcileAfterInsert(child);
        }
        return res;
    }

    /** DOMNode::removeChild(DOMNode $child): the removed node. */
    public static XmlNode removeChild(XmlNode parent, XmlNode child) {
        if (DomTreeOps.isReadOnly(parent)) {
            throw new DomException(DomException.NO_MODIFICATION_ALLOWED_ERR);
        }
        if (child.parent != parent || child.type == XmlNode.ATTRIBUTE) {
            throw new DomException(DomException.NOT_FOUND_ERR);
        }
        child.detach();
        return child;
    }

    /** DOMNode::replaceChild(DOMNode $node, DOMNode $child): the replaced (old) child, or null if parent is a leaf. */
    public static XmlNode replaceChild(XmlNode parent, XmlNode node, XmlNode old) {
        if (DomTreeOps.isReadOnly(parent)) {
            throw new DomException(DomException.NO_MODIFICATION_ALLOWED_ERR);
        }
        if (parent.type == XmlNode.TEXT || parent.type == XmlNode.CDATA || parent.type == XmlNode.COMMENT
                || parent.type == XmlNode.PI || parent.type == XmlNode.DOCTYPE) {
            return null;
        }
        if (old.parent != parent || old.type == XmlNode.ATTRIBUTE) {
            throw new DomException(DomException.NOT_FOUND_ERR);
        }
        if (!DomTreeOps.checkLegacyInsertion(parent, node, old)) {
            return null;
        }
        if (node != old) {
            List<XmlNode> movedElements = node.type == XmlNode.FRAGMENT ? node.elementChildren() : null;
            DomTreeOps.deduplicateBeforeInsert(parent, node);
            parent.insertBefore(node, old);
            old.detach();
            if (movedElements != null) {
                for (XmlNode el : movedElements) {
                    DomTreeOps.reconcileAfterInsert(el);
                }
            } else if (node.type == XmlNode.ELEMENT) {
                DomTreeOps.reconcileAfterInsert(node);
            }
        }
        return old;
    }

    /** DOMNode::cloneNode(bool $deep = false). */
    public static XmlNode cloneNode(XmlNode node, boolean deep) {
        return node.copy(node.doc, deep);
    }

    /** DOMNode::normalize(): void. */
    public static void normalize(XmlNode node) {
        DomTreeOps.normalize(node);
    }

    /** DOMNode::isSameNode(DOMNode $otherNode): bool. */
    public static boolean isSameNode(XmlNode a, XmlNode b) {
        if (a == b) {
            return a != null;
        }
        if (a instanceof XmlXPath.NamespaceNode na && b instanceof XmlXPath.NamespaceNode nb) {
            return na.parent == nb.parent && java.util.Objects.equals(na.name, nb.name)
                    && java.util.Objects.equals(na.value, nb.value);
        }
        return false;
    }

    /** DOMNode::isEqualNode(?DOMNode $otherNode): bool. */
    public static boolean isEqualNode(XmlNode a, XmlNode b) {
        return DomTreeOps.isEqualNode(a, b);
    }

    /** DOMNode::compareDocumentPosition(DOMNode $otherNode): int. */
    public static int compareDocumentPosition(XmlNode a, XmlNode b) {
        return DomTreeOps.compareDocumentPosition(a, b);
    }

    /** DOMNode::contains(?DOMNode $other): bool. */
    public static boolean contains(XmlNode a, XmlNode other) {
        if (a == null || other == null) {
            return false;
        }
        if (a == other) {
            return true;
        }
        return DomTreeOps.isAncestorOrOwner(a, other);
    }

    /** DOMNode::getNodePath(): ?string (null when undefined, e.g. DOCTYPE, DocumentFragment, EntityReference). */
    public static byte[] getNodePath(XmlNode node) {
        return XmlStrings.bytes(DomTreeOps.getNodePath(node));
    }

    /** DOMNode::getLineNo(): int (-1 for document, 65535 cap unless LIBXML_BIGLINES). */
    public static int getLineNo(XmlNode node) {
        if (node == null) {
            return 0;
        }
        if (node.type == XmlNode.DOCUMENT || node.type == XmlNode.HTML_DOCUMENT) {
            return -1;
        }
        if (node.type == XmlNode.ATTRIBUTE || node.type == XmlXPath.NAMESPACE_NODE) {
            return node.parent != null ? getLineNo(node.parent) : 0;
        }
        int line = node.line;
        if (line > 65535 && (node.doc == null || !XmlOptions.has(node.doc.parseOptions, XmlOptions.LIBXML_BIGLINES))) {
            return 65535;
        }
        return line;
    }

    /** DOMNode::$childNodes as a live {@link DomNodeList} view over {@code node}. */
    public static DomNodeList childNodes(XmlNode node) {
        return DomNodeList.childrenOf(node);
    }

    /** DOMElement::getElementsByTagName / DOMDocument::getElementsByTagName: live {@link DomNodeList}. */
    public static DomNodeList getElementsByTagName(XmlNode root, byte[] qname) {
        return DomNodeList.byTagName(root, XmlStrings.str(qname));
    }

    /** DOMElement::getElementsByTagNameNS / DOMDocument::getElementsByTagNameNS: live {@link DomNodeList}. */
    public static DomNodeList getElementsByTagNameNS(XmlNode root, byte[] namespaceUri, byte[] localName) {
        return DomNodeList.byTagNameNs(root, XmlStrings.str(namespaceUri), XmlStrings.str(localName));
    }

    /** Pre-order successor of n within root (descending into elements only), or null. */
    static XmlNode nextInTree(XmlNode n, XmlNode root) {
        if (n.type == XmlNode.ELEMENT && n.firstChild != null) {
            return n.firstChild;
        }
        while (n != null && n != root) {
            if (n.next != null) {
                return n.next;
            }
            n = n.parent;
        }
        return null;
    }

    // ---------------------------------------------------------------- IDs (getElementById & setIdAttribute*)

    /** DOMDocument::getElementById(string $elementId): ?DOMElement (xml:id, DTD ID, HTML id, setIdAttribute*). */
    public static XmlNode getElementById(XmlDoc doc, byte[] id) {
        String wanted = XmlStrings.str(id);
        if (doc == null || wanted == null || wanted.isEmpty()) {
            return null;
        }
        for (XmlNode n = doc.firstChild; n != null; n = nextInTree(n, doc)) {
            if (n.type == XmlNode.ELEMENT) {
                for (XmlNode a = n.firstAttr; a != null; a = a.next) {
                    if (wanted.equals(a.value) && a.isIdAttribute()) {
                        return n;
                    }
                }
            }
        }
        return null;
    }

    /** DOMElement::setIdAttribute(string $qualifiedName, bool $isId): void. */
    public static void setIdAttribute(XmlNode elem, byte[] qname, boolean isId) {
        XmlNode a = elem.attribute(XmlStrings.str(qname));
        if (a == null) {
            throw new DomException(DomException.NOT_FOUND_ERR);
        }
        a.idState = (byte) (isId ? 1 : -1);
    }

    /** DOMElement::setIdAttributeNS(?string $namespace, string $localName, bool $isId): void. */
    public static void setIdAttributeNS(XmlNode elem, byte[] namespaceUri, byte[] localName, boolean isId) {
        XmlNode a = elem.attributeNs(XmlStrings.str(namespaceUri), XmlStrings.str(localName));
        if (a == null) {
            throw new DomException(DomException.NOT_FOUND_ERR);
        }
        a.idState = (byte) (isId ? 1 : -1);
    }

    /** DOMElement::setIdAttributeNode(DOMAttr $attr, bool $isId): void. */
    public static void setIdAttributeNode(XmlNode elem, XmlNode attr, boolean isId) {
        if (attr == null || attr.type != XmlNode.ATTRIBUTE || attr.parent != elem) {
            throw new DomException(DomException.NOT_FOUND_ERR);
        }
        attr.idState = (byte) (isId ? 1 : -1);
    }

    /** DOMAttr::isId(): bool. */
    public static boolean isId(XmlNode attr) {
        return attr != null && attr.isIdAttribute();
    }

    // ---------------------------------------------------------------- DOMNode: properties & namespace queries

    /** DOMNode::$nodeName. */
    public static byte[] nodeName(XmlNode n) {
        return XmlStrings.bytes(nodeNameString(n));
    }

    static String nodeNameString(XmlNode n) {
        if (n instanceof XmlXPath.NamespaceNode nsNode) {
            return nsNode.nodeName();
        }
        return switch (n.type) {
            case XmlNode.TEXT -> "#text";
            case XmlNode.CDATA -> "#cdata-section";
            case XmlNode.COMMENT -> "#comment";
            case XmlNode.DOCUMENT -> "#document";
            case XmlNode.HTML_DOCUMENT -> "#document";
            case XmlNode.FRAGMENT -> "#document-fragment";
            default -> n.name == null ? "" : n.name;
        };
    }

    /** DOMNode::$localName: ?string. */
    public static byte[] localName(XmlNode n) {
        if (n.type == XmlNode.ELEMENT || n.type == XmlNode.ATTRIBUTE || n instanceof XmlXPath.NamespaceNode) {
            return XmlStrings.bytes(n.localName);
        }
        return null;
    }

    /** DOMNode::$prefix: string ("" when unprefixed). */
    public static byte[] prefix(XmlNode n) {
        String p = DomTreeOps.effectivePrefix(n);
        return XmlStrings.bytes(p == null ? "" : p);
    }

    /** DOMNode::$namespaceURI: ?string. */
    public static byte[] namespaceUri(XmlNode n) {
        if (n instanceof XmlXPath.NamespaceNode) {
            return XmlStrings.bytes(n.value);
        }
        return XmlStrings.bytes(DomTreeOps.effectiveUri(n));
    }

    /** DOMNode::$nodeValue: element content, character data, PIs and attributes (php-src xmlNodeGetContent); null otherwise. */
    public static byte[] nodeValue(XmlNode n) {
        return XmlStrings.bytes(nodeValueString(n));
    }

    static String nodeValueString(XmlNode n) {
        return switch (n.type) {
            case XmlNode.ELEMENT, XmlNode.TEXT, XmlNode.CDATA, XmlNode.COMMENT, XmlNode.PI, XmlNode.ATTRIBUTE, XmlXPath.NAMESPACE_NODE ->
                    n.textContent();
            default -> null;
        };
    }

    /** DOMNode::$nodeValue = $value (for elements, parses entity references via xmlStringGetNodeList). */
    public static void setNodeValue(XmlNode n, byte[] value) {
        setNodeValue(n, null, value);
    }

    public static void setNodeValue(XmlNode n, LibxmlState state, byte[] value) {
        String v = value == null ? "" : XmlStrings.str(value);
        switch (n.type) {
            case XmlNode.ELEMENT -> {
                while (n.firstChild != null) {
                    n.firstChild.detach();
                }
                XmlEntities.appendDecodedValue(n.doc, state, n, v);
            }
            case XmlNode.TEXT, XmlNode.CDATA, XmlNode.COMMENT, XmlNode.PI, XmlNode.ATTRIBUTE -> n.setValue(v);
            default -> {
                // read-only / ignored on Document, DocumentType, DocumentFragment, EntityReference
            }
        }
    }

    /** DOMNode::$textContent. */
    public static byte[] textContent(XmlNode n) {
        return XmlStrings.bytes(n.textContent());
    }

    /** DOMNode::$textContent = $value. */
    public static void setTextContent(XmlNode n, byte[] value) {
        n.setTextContent(value == null ? "" : XmlStrings.str(value));
    }

    /** DOMNode::lookupNamespaceURI(?string $prefix): ?string. */
    public static byte[] lookupNamespaceURI(XmlNode node, byte[] prefix) {
        XmlNode scope = namespaceScopeElement(node);
        if (scope == null) {
            return null;
        }
        String pfx = prefix == null || prefix.length == 0 ? null : XmlStrings.str(prefix);
        XmlNamespace ns = scope.lookupNamespace(pfx);
        return ns == null ? null : XmlStrings.bytes(ns.uri);
    }

    /** DOMNode::lookupPrefix(string $namespace): ?string (never returns null-prefixed default declarations). */
    public static byte[] lookupPrefix(XmlNode node, byte[] namespaceUri) {
        if (namespaceUri == null || namespaceUri.length == 0) {
            return null;
        }
        XmlNode scope = namespaceScopeElement(node);
        if (scope == null) {
            return null;
        }
        String uri = XmlStrings.str(namespaceUri);
        if (XmlNamespace.XML_URI.equals(uri)) {
            return XmlStrings.bytes("xml");
        }
        for (XmlNode cur = scope; cur != null; cur = cur.parent) {
            for (XmlNamespace d = cur.nsDefs; d != null; d = d.next) {
                if (d.prefix != null && uri.equals(d.uri) && scope.lookupNamespace(d.prefix) == d) {
                    return XmlStrings.bytes(d.prefix);
                }
            }
        }
        return null;
    }

    /** DOMNode::isDefaultNamespace(string $namespace): bool. */
    public static boolean isDefaultNamespace(XmlNode node, byte[] namespaceUri) {
        if (namespaceUri == null || namespaceUri.length == 0) {
            return false;
        }
        XmlNode scope = namespaceScopeElement(node);
        if (scope == null) {
            return false;
        }
        XmlNamespace def = scope.lookupNamespace(null);
        return def != null && !def.uri.isEmpty() && XmlStrings.str(namespaceUri).equals(def.uri);
    }

    private static XmlNode namespaceScopeElement(XmlNode node) {
        if (node == null || node.type == XmlNode.DOCTYPE || node.type == XmlNode.FRAGMENT
                || node.type == XmlNode.ENTITY_DECL || node.type == XmlNode.NOTATION) {
            return null;
        }
        if (node instanceof XmlDoc doc) {
            return doc.documentElement();
        }
        for (XmlNode cur = node; cur != null; cur = cur.parent) {
            if (cur.type == XmlNode.ELEMENT) {
                return cur;
            }
        }
        return null;
    }

    // ---------------------------------------------------------------- CharacterData & DOMText

    /** DOMCharacterData::$length (UTF-8 code-point count, or -1 if invalid UTF-8). */
    public static int charDataLength(XmlNode n) {
        return XmlStrings.utf8Length(n.value);
    }

    /** DOMCharacterData::$data. */
    public static byte[] data(XmlNode n) {
        return XmlStrings.bytes(n.value == null ? "" : n.value);
    }

    /** DOMCharacterData::$data = $value. */
    public static void setData(XmlNode n, byte[] value) {
        n.setValue(value == null ? "" : XmlStrings.str(value));
    }

    /** DOMCharacterData::substringData(int $offset, int $count): string. */
    public static byte[] substringData(XmlNode n, int offset, int count) {
        String s = n.value == null ? "" : n.value;
        int len = XmlStrings.utf8Length(s);
        if (offset < 0 || count < 0 || len < 0 || offset > len) {
            throw new DomException(DomException.INDEX_SIZE_ERR);
        }
        int endCp = count > len - offset ? len : offset + count;
        int startChar = XmlStrings.charOffset(s, offset);
        int endChar = XmlStrings.charOffset(s, endCp);
        return XmlStrings.bytes(s.substring(startChar, endChar));
    }

    /** DOMCharacterData::appendData(string $data): void. */
    public static void appendData(XmlNode n, byte[] arg) {
        String cur = n.value == null ? "" : n.value;
        n.setValue(cur + (arg == null ? "" : XmlStrings.str(arg)));
    }

    /** DOMCharacterData::insertData(int $offset, string $data): void. */
    public static void insertData(XmlNode n, int offset, byte[] arg) {
        String s = n.value == null ? "" : n.value;
        int len = XmlStrings.utf8Length(s);
        if (offset < 0 || len < 0 || offset > len) {
            throw new DomException(DomException.INDEX_SIZE_ERR);
        }
        int at = XmlStrings.charOffset(s, offset);
        String ins = arg == null ? "" : XmlStrings.str(arg);
        n.setValue(s.substring(0, at) + ins + s.substring(at));
    }

    /** DOMCharacterData::deleteData(int $offset, int $count): void. */
    public static void deleteData(XmlNode n, int offset, int count) {
        String s = n.value == null ? "" : n.value;
        int len = XmlStrings.utf8Length(s);
        if (offset < 0 || count < 0 || len < 0 || offset > len) {
            throw new DomException(DomException.INDEX_SIZE_ERR);
        }
        int endCp = count > len - offset ? len : offset + count;
        int startChar = XmlStrings.charOffset(s, offset);
        int endChar = XmlStrings.charOffset(s, endCp);
        n.setValue(s.substring(0, startChar) + s.substring(endChar));
    }

    /** DOMCharacterData::replaceData(int $offset, int $count, string $data): void. */
    public static void replaceData(XmlNode n, int offset, int count, byte[] arg) {
        String s = n.value == null ? "" : n.value;
        int len = XmlStrings.utf8Length(s);
        if (offset < 0 || count < 0 || len < 0 || offset > len) {
            throw new DomException(DomException.INDEX_SIZE_ERR);
        }
        int endCp = count > len - offset ? len : offset + count;
        int startChar = XmlStrings.charOffset(s, offset);
        int endChar = XmlStrings.charOffset(s, endCp);
        String ins = arg == null ? "" : XmlStrings.str(arg);
        n.setValue(s.substring(0, startChar) + ins + s.substring(endChar));
    }

    /**
     * DOMText::splitText(int $offset): DOMText|false (throws ValueError for negative offset; returns null = PHP false
     * when offset exceeds code-point length).
     */
    public static XmlNode splitText(XmlNode textNode, int offset) {
        if (offset < 0) {
            throw new IllegalArgumentException("Argument #1 ($offset) must be greater than or equal to 0");
        }
        String s = textNode.value == null ? "" : textNode.value;
        int len = XmlStrings.utf8Length(s);
        if (len < 0 || offset > len) {
            return null;
        }
        int at = XmlStrings.charOffset(s, offset);
        String left = s.substring(0, at);
        String right = s.substring(at);
        textNode.value = left;
        XmlNode second = textNode.type == XmlNode.CDATA
                ? textNode.doc.createCdata(right) : textNode.doc.createText(right);
        if (textNode.parent != null) {
            textNode.parent.insertBefore(second, textNode.next);
        }
        return second;
    }

    /** DOMText::$wholeText: concatenated text of logically adjacent TEXT/CDATA siblings. */
    public static byte[] wholeText(XmlNode textNode) {
        XmlNode first = textNode;
        while (first.prev != null && first.prev.isCharacterData()) {
            first = first.prev;
        }
        StringBuilder sb = new StringBuilder();
        for (XmlNode cur = first; cur != null && cur.isCharacterData(); cur = cur.next) {
            if (cur.value != null) {
                sb.append(cur.value);
            }
        }
        return XmlStrings.bytes(sb.toString());
    }

    /** DOMText::isElementContentWhitespace(): bool. */
    public static boolean isElementContentWhitespace(XmlNode textNode) {
        String s = textNode.value;
        if (s == null) {
            return true;
        }
        for (int i = 0; i < s.length(); i++) {
            if (!XmlInput.isBlank(s.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    // ---------------------------------------------------------------- DOMElement: attributes

    /** DOMElement::getAttribute(string $qualifiedName): string ("" when absent; reads xmlns decls and DTD defaults). */
    public static byte[] getAttribute(XmlNode e, byte[] qname) {
        String name = XmlStrings.str(qname);
        String v = e.attributeValue(name);
        if (v == null && (name.equals("xmlns") || name.startsWith("xmlns:"))) {
            String prefix = name.length() == 5 ? null : name.substring(6);
            XmlNamespace d = e.localNamespace(prefix);
            if (d != null) {
                v = d.uri;
            }
        }
        if (v == null && e.doc != null && e.doc.doctype() != null) {
            v = e.doc.doctype().defaultAttributeValue(e.name, name);
        }
        return XmlStrings.bytes(v == null ? "" : v);
    }

    /** DOMElement::hasAttribute(string $qualifiedName): bool. */
    public static boolean hasAttribute(XmlNode e, byte[] qname) {
        String name = XmlStrings.str(qname);
        if ("xmlns".equals(name)) {
            return e.localNamespace(null) != null;
        }
        if (name.startsWith("xmlns:")) {
            return e.localNamespace(name.substring(6)) != null;
        }
        if (e.attribute(name) != null) {
            return true;
        }
        return e.doc != null && e.doc.doctype() != null && e.doc.doctype().defaultAttributeValue(e.name, name) != null;
    }

    /**
     * DOMElement::setAttribute(string $qualifiedName, string $value): the attribute node, or null (PHP true) when
     * {@code qualifiedName} is {@code "xmlns"} (which declares the default namespace in php-src).
     */
    public static XmlNode setAttribute(XmlNode e, byte[] qname, byte[] value) {
        String name = XmlStrings.str(qname);
        if (!XmlStrings.isName(name)) {
            throw new DomException(DomException.INVALID_CHARACTER_ERR);
        }
        String val = value == null ? "" : XmlStrings.str(value);
        if ("xmlns".equals(name)) {
            e.setNamespaceDeclaration(null, val);
            return null;
        }
        return e.setAttribute(name, val);
    }

    /** DOMElement::removeAttribute(string $qualifiedName): bool. */
    public static boolean removeAttribute(XmlNode e, byte[] qname) {
        String name = XmlStrings.str(qname);
        if ("xmlns".equals(name)) {
            return e.removeNamespaceDeclaration(null);
        }
        if (name.startsWith("xmlns:")) {
            return e.removeNamespaceDeclaration(name.substring(6));
        }
        return e.removeAttribute(name);
    }

    /** DOMElement::getAttributeNode(string $qualifiedName): DOMAttr|DOMNameSpaceNode|false (null = false). */
    public static XmlNode getAttributeNode(XmlNode e, byte[] qname) {
        String name = XmlStrings.str(qname);
        if ("xmlns".equals(name)) {
            XmlNamespace d = e.localNamespace(null);
            return d == null ? null : new XmlXPath.NamespaceNode(e, null, d.uri, 0);
        }
        if (name.startsWith("xmlns:")) {
            String pfx = name.substring(6);
            XmlNamespace d = e.localNamespace(pfx);
            return d == null ? null : new XmlXPath.NamespaceNode(e, pfx, d.uri, 0);
        }
        return e.attribute(name);
    }

    /** DOMElement::getAttributeNS(?string $namespace, string $localName): string. */
    public static byte[] getAttributeNS(XmlNode e, byte[] namespaceUri, byte[] localName) {
        String uri = namespaceUri == null ? null : XmlStrings.str(namespaceUri);
        String local = XmlStrings.str(localName);
        if (XmlNamespace.XMLNS_URI.equals(uri)) {
            XmlNamespace d = e.localNamespace("xmlns".equals(local) ? null : local);
            return XmlStrings.bytes(d == null ? "" : d.uri);
        }
        XmlNode a = e.attributeNs(uri, local);
        return XmlStrings.bytes(a == null || a.value == null ? "" : a.value);
    }

    /** DOMElement::hasAttributeNS(?string $namespace, string $localName): bool. */
    public static boolean hasAttributeNS(XmlNode e, byte[] namespaceUri, byte[] localName) {
        String uri = namespaceUri == null ? null : XmlStrings.str(namespaceUri);
        String local = XmlStrings.str(localName);
        if (XmlNamespace.XMLNS_URI.equals(uri)) {
            return e.localNamespace("xmlns".equals(local) ? null : local) != null;
        }
        return e.attributeNs(uri, local) != null;
    }

    /** DOMElement::getAttributeNodeNS(?string $namespace, string $localName): DOMAttr|DOMNameSpaceNode|null. */
    public static XmlNode getAttributeNodeNS(XmlNode e, byte[] namespaceUri, byte[] localName) {
        String uri = namespaceUri == null ? null : XmlStrings.str(namespaceUri);
        String local = XmlStrings.str(localName);
        if (XmlNamespace.XMLNS_URI.equals(uri)) {
            String pfx = "xmlns".equals(local) ? null : local;
            XmlNamespace d = e.localNamespace(pfx);
            return d == null ? null : new XmlXPath.NamespaceNode(e, pfx, d.uri, 0);
        }
        return e.attributeNs(uri, local);
    }

    /** DOMElement::setAttributeNS(?string $namespace, string $qualifiedName, string $value): void. */
    public static void setAttributeNS(XmlNode e, byte[] namespaceUri, byte[] qualifiedName, byte[] value) {
        String uri = namespaceUri == null ? null : XmlStrings.str(namespaceUri);
        String qn = XmlStrings.str(qualifiedName);
        String val = value == null ? "" : XmlStrings.str(value);
        DomTreeOps.QName parsed = DomTreeOps.validateQName(uri, qn, true);
        if (XmlNamespace.XMLNS_URI.equals(uri)) {
            e.setNamespaceDeclaration("xmlns".equals(parsed.qualified()) ? null : parsed.local(), val);
            return;
        }
        if (uri == null || uri.isEmpty()) {
            XmlNode existing = e.attributeNs(null, parsed.local());
            if (existing != null) {
                existing.setValue(val);
            } else {
                e.addAttribute(e.doc.createAttribute(parsed.local(), val));
            }
            return;
        }
        XmlNode existing = e.attributeNs(uri, parsed.local());
        if ("xml".equals(parsed.prefix())) {
            if (existing != null) {
                existing.setValue(val);
            } else {
                XmlNode a = e.doc.createAttribute(parsed.qualified(), val);
                a.ns = XmlNamespace.XML;
                e.addAttribute(a);
            }
            return;
        }
        if (existing != null) {
            existing.setValue(val);
            return;
        }
        XmlNamespace bound = resolveOrDeclareAttributeNs(e, parsed.prefix(), uri);
        String attrQName = bound.prefix != null ? bound.prefix + ":" + parsed.local() : parsed.local();
        XmlNode a = e.doc.createAttribute(attrQName, val);
        a.ns = bound;
        e.addAttribute(a);
    }

    private static XmlNamespace resolveOrDeclareAttributeNs(XmlNode e, String prefix, String uri) {
        if (prefix != null) {
            XmlNamespace inScope = e.lookupNamespace(prefix);
            if (inScope != null && inScope.uri.equals(uri)) {
                return inScope;
            }
            if (e.localNamespace(prefix) == null && inScope == null) {
                return e.declareNamespace(prefix, uri);
            }
            String free = DomTreeOps.generateFreePrefix(e, prefix, true, uri);
            return e.declareNamespace(free, uri);
        }
        XmlNamespace byUri = findPrefixedNamespaceOn(e, uri);
        if (byUri != null) {
            return byUri;
        }
        if (e.lookupNamespace(null) == null) {
            return e.declareNamespace(null, uri);
        }
        String free = DomTreeOps.generateFreePrefix(e, "default", false, uri);
        return e.declareNamespace(free, uri);
    }

    /** DOMElement::removeAttributeNS(?string $namespace, string $localName): void. */
    public static void removeAttributeNS(XmlNode e, byte[] namespaceUri, byte[] localName) {
        String uri = namespaceUri == null ? null : XmlStrings.str(namespaceUri);
        String local = XmlStrings.str(localName);
        if (XmlNamespace.XMLNS_URI.equals(uri)) {
            e.removeNamespaceDeclaration("xmlns".equals(local) ? null : local);
            return;
        }
        XmlNode a = e.attributeNs(uri, local);
        if (a != null) {
            a.detach();
        }
    }

    /** DOMElement::setAttributeNode(DOMAttr $attr): ?DOMAttr (moves attr if attached elsewhere; returns old or null). */
    public static XmlNode setAttributeNode(XmlNode e, XmlNode attr) {
        if (attr == null || attr.type != XmlNode.ATTRIBUTE) {
            throw new DomException(DomException.HIERARCHY_REQUEST_ERR);
        }
        DomTreeOps.adoptUnownedNodes(attr, e.doc);
        if (attr.doc != e.doc) {
            throw new DomException(DomException.WRONG_DOCUMENT_ERR);
        }
        XmlNode old = e.attribute(attr.name);
        if (old == attr) {
            return attr;
        }
        if (old != null) {
            old.detach();
        }
        e.addAttribute(attr);
        return old;
    }

    /** DOMElement::setAttributeNodeNS(DOMAttr $attr): ?DOMAttr. */
    public static XmlNode setAttributeNodeNS(XmlNode e, XmlNode attr) {
        if (attr == null || attr.type != XmlNode.ATTRIBUTE) {
            throw new DomException(DomException.HIERARCHY_REQUEST_ERR);
        }
        DomTreeOps.adoptUnownedNodes(attr, e.doc);
        if (attr.doc != e.doc) {
            throw new DomException(DomException.WRONG_DOCUMENT_ERR);
        }
        XmlNode old = e.attributeNs(DomTreeOps.effectiveUri(attr), attr.localName);
        if (old == attr) {
            return attr;
        }
        if (old != null) {
            old.detach();
        }
        e.addAttribute(attr);
        if (attr.ns != null) {
            DomTreeOps.reconcileAfterInsert(e);
        }
        return old;
    }

    /** DOMElement::removeAttributeNode(DOMAttr $attr): DOMAttr. */
    public static XmlNode removeAttributeNode(XmlNode e, XmlNode attr) {
        if (attr == null || attr.type != XmlNode.ATTRIBUTE || attr.parent != e) {
            throw new DomException(DomException.NOT_FOUND_ERR);
        }
        attr.detach();
        return attr;
    }

    /** DOMNode::$attributes as a live {@link DomNamedNodeMap} (null for non-elements, as in PHP DOM). */
    public static DomNamedNodeMap attributes(XmlNode e) {
        return e != null && e.type == XmlNode.ELEMENT ? DomNamedNodeMap.attributesOf(e) : null;
    }

    // ---------------------------------------------------------------- DOMXPath

    /** new DOMXPath(DOMDocument $document, bool $registerNodeNS = true). */
    public static XmlXPath createXPath(XmlDoc doc, boolean registerNodeNs) {
        return new XmlXPath(doc, registerNodeNs);
    }

    /** DOMXPath::registerNamespace(string $prefix, string $namespace): bool. */
    public static boolean xpathRegisterNamespace(XmlXPath xpath, byte[] prefix, byte[] uri) {
        return xpath.registerNamespace(XmlStrings.str(prefix), XmlStrings.str(uri));
    }

    /** DOMXPath::registerPhpFunctions(): routes every non-core function call to {@code functions}. */
    public static void xpathRegisterPhpFunctions(XmlXPath xpath, XmlXPath.Functions functions) {
        xpath.registerFunctions(functions);
    }

    /**
     * DOMXPath::query(string $expression, ?DOMNode $contextNode = null, bool $registerNodeNS = true): the matching
     * nodes in document order as a {@link DomNodeList}, an empty list for a scalar result (PHP 8), or null (PHP false)
     * after a libxml2 diagnostic went to {@code state}.
     */
    public static DomNodeList xpathQuery(XmlXPath xpath, LibxmlState state, byte[] expression, XmlNode context,
            boolean registerNodeNs) {
        XmlXPath.Result r = xpathEvaluate(xpath, state, expression, context, registerNodeNs);
        if (r == null) {
            return null;
        }
        if (r instanceof XmlXPath.NodeSet set) {
            return DomNodeList.snapshot(set.nodes());
        }
        return DomNodeList.snapshot(List.of());
    }

    /**
     * DOMXPath::evaluate(string $expression, ?DOMNode $contextNode = null, bool $registerNodeNS = true): the typed
     * result (node-set, number, string, boolean), or null (PHP false) after a diagnostic went to {@code state}.
     */
    public static XmlXPath.Result xpathEvaluate(XmlXPath xpath, LibxmlState state, byte[] expression, XmlNode context,
            boolean registerNodeNs) {
        XmlXPath.Expression compiled = xpath.compile(XmlStrings.str(expression), state);
        if (compiled == null) {
            return null;
        }
        return xpath.evaluate(compiled, context, state, registerNodeNs);
    }
}
