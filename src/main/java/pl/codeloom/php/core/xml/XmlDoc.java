package pl.codeloom.php.core.xml;

import java.util.IdentityHashMap;

/**
 * A document: libxml2's {@code xmlDoc}, itself a node (type {@link #DOCUMENT}, or {@link #HTML_DOCUMENT} for a
 * loadHTML result) so tree operations stay uniform. It is the factory of every node it owns ({@code createElement},
 * {@code createTextNode}, ...), and it carries what the XML declaration said plus the {@code DOMDocument} property
 * settings, which the parser and serializer consult.
 *
 * <p>{@link AutoCloseable}: the shared graph itself is plain Java and needs no release, but a backend that keeps a
 * native shadow (e.g. a libxml2 {@code xmlDocPtr} kept for schema validation or C14N, see {@link XmlBackend})
 * attaches it as {@link #nativeHandle} and frees it in {@link #close}. Adapters close a document when its last PHP
 * reference goes (B1's D17 refcount reaching zero) or at request end.
 */
public final class XmlDoc extends XmlNode implements AutoCloseable {
    /** The XML declaration's version ("1.0" when absent: libxml2's default, DOMDocument::$xmlVersion). */
    public String version = "1.0";
    /**
     * The declared / configured encoding (DOMDocument::$encoding / $xmlEncoding), null when none: the serializer then
     * writes non-ASCII text and attribute values as {@code &#xHH;} character references, exactly as libxml2 does.
     */
    public String encoding;
    /** The encoding originally parsed from the XML declaration / BOM (DOMDocument::$xmlEncoding, read-only in PHP). */
    public String xmlEncoding;
    /** standalone: 1 yes, 0 no, -1 not declared (libxml2's convention). */
    public int standalone = -1;
    /** DOMDocument::$documentURI (null for documents loaded from a string). */
    public String uri;
    /** The {@code LIBXML_*} parse options the document was loaded with (php-src keeps them for the serializer). */
    public int parseOptions;

    // ---------------------------------------------------------------- DOMDocument properties (php-src dom_doc_props)

    /** DOMDocument::$preserveWhiteSpace (default true; when false, load adds LIBXML_NOBLANKS). */
    public boolean preserveWhiteSpace = true;
    /** DOMDocument::$formatOutput (default false; used by saveXML / save / saveHTML / saveHTMLFile). */
    public boolean formatOutput;
    /** DOMDocument::$validateOnParse (default false; when true, load adds LIBXML_DTDLOAD | LIBXML_DTDVALID). */
    public boolean validateOnParse;
    /** DOMDocument::$resolveExternals (default false; when true, load adds LIBXML_DTDLOAD | LIBXML_DTDATTR). */
    public boolean resolveExternals;
    /** DOMDocument::$substituteEntities (default false; when true, load adds LIBXML_NOENT). */
    public boolean substituteEntities;
    /** DOMDocument::$recover (default false; when true, load adds LIBXML_RECOVER). */
    public boolean recover;
    /** DOMDocument::$strictErrorChecking (default true). */
    public boolean strictErrorChecking = true;

    /** Release hook of a backend's native shadow; null for the pure-Java backend. */
    public AutoCloseable nativeHandle;
    /** Whether {@link #close} ran. */
    private boolean closed;

    public XmlDoc() {
        this(false);
    }

    public XmlDoc(boolean html) {
        super(html ? HTML_DOCUMENT : DOCUMENT, null);
        this.doc = this;
    }

    public boolean isHtml() {
        return type == HTML_DOCUMENT;
    }

    /** Computes effective LIBXML_* parse options by combining explicit {@code options} with this document's properties. */
    public int effectiveOptions(int options) {
        int eff = options;
        if (!preserveWhiteSpace) {
            eff |= XmlOptions.LIBXML_NOBLANKS;
        }
        if (substituteEntities) {
            eff |= XmlOptions.LIBXML_NOENT;
        }
        if (resolveExternals) {
            eff |= XmlOptions.LIBXML_DTDLOAD | XmlOptions.LIBXML_DTDATTR;
        }
        if (validateOnParse) {
            eff |= XmlOptions.LIBXML_DTDLOAD | XmlOptions.LIBXML_DTDVALID;
        }
        if (recover) {
            eff |= XmlOptions.LIBXML_RECOVER;
        }
        return eff;
    }

    /** Copies the mutable {@code DOMDocument} property flags onto a newly parsed document (php-src's doc_props). */
    public void copyPropertiesTo(XmlDoc target) {
        target.preserveWhiteSpace = preserveWhiteSpace;
        target.formatOutput = formatOutput;
        target.validateOnParse = validateOnParse;
        target.resolveExternals = resolveExternals;
        target.substituteEntities = substituteEntities;
        target.recover = recover;
        target.strictErrorChecking = strictErrorChecking;
    }

    /** The root element (DOMDocument::$documentElement), or null. */
    public XmlNode documentElement() {
        for (XmlNode c = firstChild; c != null; c = c.next) {
            if (c.type == ELEMENT) {
                return c;
            }
        }
        return null;
    }

    /** The DOCTYPE node (DOMDocument::$doctype), or null. */
    public XmlDoctype doctype() {
        for (XmlNode c = firstChild; c != null; c = c.next) {
            if (c instanceof XmlDoctype d) {
                return d;
            }
        }
        return null;
    }

    // ---------------------------------------------------------------- factories (owner = this)

    /**
     * An unattached element named {@code qname}; its prefix (if any) is NOT bound here: the caller (parser,
     * createElementNS, SimpleXML addChild) binds {@link XmlNode#setNamespace} after declaring or looking it up.
     */
    public XmlNode createElement(String qname) {
        XmlNode e = new XmlNode(ELEMENT, this);
        setQualifiedName(e, qname);
        return e;
    }

    public XmlNode createAttribute(String qname, String value) {
        XmlNode a = new XmlNode(ATTRIBUTE, this);
        setQualifiedName(a, qname);
        a.value = value;
        return a;
    }

    public XmlNode createText(String text) {
        XmlNode t = new XmlNode(TEXT, this);
        t.value = text;
        return t;
    }

    public XmlNode createCdata(String text) {
        XmlNode t = new XmlNode(CDATA, this);
        t.value = text;
        return t;
    }

    public XmlNode createComment(String text) {
        XmlNode t = new XmlNode(COMMENT, this);
        t.value = text;
        return t;
    }

    public XmlNode createProcessingInstruction(String target, String data) {
        XmlNode t = new XmlNode(PI, this);
        t.name = target;
        t.localName = target;
        t.value = data;
        return t;
    }

    /** A DOCTYPE node (DOMImplementation::createDocumentType); ids may be null. */
    public XmlDoctype createDoctype(String rootName, String publicId, String systemId) {
        return new XmlDoctype(this, rootName, publicId, systemId);
    }

    /** An entity reference node {@code &name;} (kept when the entity is declared and LIBXML_NOENT is off). */
    public XmlNode createEntityReference(String entity) {
        XmlNode t = new XmlNode(ENTITY_REF, this);
        t.name = entity;
        t.localName = entity;
        if (doctype() != null) {
            t.value = doctype().entities.get(entity);
        }
        return t;
    }

    public XmlNode createFragment() {
        return new XmlNode(FRAGMENT, this);
    }

    static void setQualifiedName(XmlNode n, String qname) {
        n.name = qname;
        int colon = qname.indexOf(':');
        n.localName = colon < 0 ? qname : qname.substring(colon + 1);
    }

    /**
     * Makes {@code node} (and its subtree, attributes included) owned by this document: DOMDocument::adoptNode, and
     * what php-src's {@code dom_reconcile_ns} + {@code xmlSetTreeDoc} do on a cross-document move. Promotes any
     * ancestor namespace bindings before unlinking so the adopted subtree stays self-contained.
     */
    public XmlNode adopt(XmlNode node) {
        if (node.type == ELEMENT && node.parent != null) {
            promoteOuterNamespaces(node, new IdentityHashMap<>());
        }
        node.detach();
        setOwner(node, this);
        return node;
    }

    private static void setOwner(XmlNode node, XmlDoc owner) {
        node.doc = owner;
        for (XmlNode a = node.firstAttr; a != null; a = a.next) {
            setOwner(a, owner);
        }
        for (XmlNode c = node.firstChild; c != null; c = c.next) {
            setOwner(c, owner);
        }
    }

    @Override
    public XmlNode copy(XmlDoc target, boolean deep) {
        XmlDoc c = new XmlDoc(isHtml());
        c.version = version;
        c.encoding = encoding;
        c.xmlEncoding = xmlEncoding;
        c.standalone = standalone;
        c.uri = uri;
        c.parseOptions = parseOptions;
        copyPropertiesTo(c);
        if (deep) {
            for (XmlNode k = firstChild; k != null; k = k.next) {
                c.appendChild(k.copy(c, true));
            }
        }
        return c;
    }

    public boolean isClosed() {
        return closed;
    }

    /** Frees the backend's native shadow, if any (idempotent). The Java graph stays readable. */
    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        AutoCloseable handle = nativeHandle;
        nativeHandle = null;
        if (handle != null) {
            try {
                handle.close();
            } catch (Exception e) {
                throw new IllegalStateException("XML backend failed to release a document", e);
            }
        }
    }
}
