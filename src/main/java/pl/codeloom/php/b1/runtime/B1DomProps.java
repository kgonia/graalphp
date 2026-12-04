package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.core.xml.DomCore;
import pl.codeloom.php.core.xml.DomNamedNodeMap;
import pl.codeloom.php.core.xml.XmlDoc;
import pl.codeloom.php.core.xml.XmlDoctype;
import pl.codeloom.php.core.xml.XmlNode;
import pl.codeloom.php.core.xml.XmlXPath;

import java.util.List;

/**
 * Virtual property, dimension and clone handlers for DOM {@link B1InternalObject}s. Keeps {@link B1DomClasses} focused
 * on class definitions and methods while keeping every method small for B1Lint (B1-01).
 */
final class B1DomProps {
    private B1DomProps() {
    }

    /** Reads a virtual DOM property (borrowed, owned objects pushed via {@code ctx.keep}); MISSING if not a DOM prop. */
    static Object readProperty(B1RequestContext ctx, B1InternalObject self, String name) {
        Object state = self.internal();
        if (state instanceof B1XmlState.DomListHandle h) {
            return "length".equals(name) ? Long.valueOf(h.list.length()) : B1Array.MISSING;
        }
        if (state instanceof B1XmlState.DomMapHandle h) {
            return "length".equals(name) ? Long.valueOf(h.map.length()) : B1Array.MISSING;
        }
        if (state instanceof B1XmlState.DomXPathHandle h) {
            if ("document".equals(name)) {
                return ctx.keep(B1XmlState.wrapDomNode(ctx, h.xpath.document()));
            }
            if ("registerNodeNamespaces".equals(name)) {
                return Boolean.valueOf(h.xpath.registersNodeNamespaces());
            }
            return B1Array.MISSING;
        }
        if (!(state instanceof B1XmlState.DomNodeHandle h) || h.node == null) {
            return B1Array.MISSING;
        }
        XmlNode n = h.node;
        Object specific = readSubtypeProperty(ctx, n, name);
        if (specific != B1Array.MISSING) {
            return specific;
        }
        return readNodeProperty(ctx, n, name);
    }

    private static Object readSubtypeProperty(B1RequestContext ctx, XmlNode n, String name) {
        int type = n.type();
        if (n instanceof XmlDoc doc) {
            return readDocumentProperty(ctx, doc, name);
        }
        if (type == XmlNode.ELEMENT) {
            return readElementProperty(ctx, n, name);
        }
        if (type == XmlNode.ATTRIBUTE) {
            return readAttrProperty(ctx, n, name);
        }
        if (type == XmlNode.TEXT || type == XmlNode.CDATA || type == XmlNode.COMMENT) {
            return readCharDataProperty(ctx, n, name);
        }
        if (type == XmlNode.PI) {
            if ("target".equals(name)) {
                return B1Bytes.ofUtf8(n.name() == null ? "" : n.name());
            }
            if ("data".equals(name)) {
                return B1Bytes.wrap(DomCore.data(n));
            }
            return B1Array.MISSING;
        }
        if (type == XmlNode.FRAGMENT) {
            return readParentNodeProperty(ctx, n, name);
        }
        if (n instanceof XmlDoctype dt) {
            return readDoctypeProperty(ctx, dt, name);
        }
        return B1Array.MISSING;
    }

    private static Object readDocumentProperty(B1RequestContext ctx, XmlDoc doc, String name) {
        return switch (name) {
            case "doctype" -> ctx.keep(B1XmlState.wrapDomNode(ctx, DomCore.doctype(doc)));
            case "implementation" -> ctx.keep(ctx.allocateInternal("DOMImplementation", new B1XmlState.DomImplHandle()));
            case "documentElement" -> ctx.keep(B1XmlState.wrapDomNode(ctx, DomCore.documentElement(doc)));
            case "actualEncoding", "encoding" -> bytesOrNull(DomCore.encoding(doc));
            case "xmlEncoding" -> bytesOrNull(DomCore.xmlEncoding(doc));
            case "standalone", "xmlStandalone" -> Boolean.valueOf(DomCore.xmlStandalone(doc));
            case "version", "xmlVersion" -> bytesOrNull(DomCore.xmlVersion(doc));
            case "strictErrorChecking" -> Boolean.valueOf(DomCore.strictErrorChecking(doc));
            case "documentURI" -> bytesOrNull(DomCore.documentUri(doc));
            case "config" -> null;
            case "formatOutput" -> Boolean.valueOf(DomCore.formatOutput(doc));
            case "validateOnParse" -> Boolean.valueOf(DomCore.validateOnParse(doc));
            case "resolveExternals" -> Boolean.valueOf(DomCore.resolveExternals(doc));
            case "preserveWhiteSpace" -> Boolean.valueOf(DomCore.preserveWhiteSpace(doc));
            case "recover" -> Boolean.valueOf(DomCore.recover(doc));
            case "substituteEntities" -> Boolean.valueOf(DomCore.substituteEntities(doc));
            default -> readParentNodeProperty(ctx, doc, name);
        };
    }

    private static Object readElementProperty(B1RequestContext ctx, XmlNode n, String name) {
        return switch (name) {
            case "tagName" -> B1Bytes.ofUtf8(n.name() == null ? "" : n.name());
            case "className" -> B1Bytes.wrap(DomCore.getAttribute(n, B1Bytes.ofUtf8("class").raw()));
            case "id" -> B1Bytes.wrap(DomCore.getAttribute(n, B1Bytes.ofUtf8("id").raw()));
            case "schemaTypeInfo" -> null;
            case "previousElementSibling" -> ctx.keep(B1XmlState.wrapDomNode(ctx, prevElement(n)));
            case "nextElementSibling" -> ctx.keep(B1XmlState.wrapDomNode(ctx, nextElement(n)));
            default -> readParentNodeProperty(ctx, n, name);
        };
    }

    private static Object readParentNodeProperty(B1RequestContext ctx, XmlNode n, String name) {
        return switch (name) {
            case "firstElementChild" -> ctx.keep(B1XmlState.wrapDomNode(ctx, firstElementChild(n)));
            case "lastElementChild" -> ctx.keep(B1XmlState.wrapDomNode(ctx, lastElementChild(n)));
            case "childElementCount" -> Long.valueOf(countElementChildren(n));
            default -> B1Array.MISSING;
        };
    }

    private static Object readAttrProperty(B1RequestContext ctx, XmlNode n, String name) {
        return switch (name) {
            case "name" -> B1Bytes.ofUtf8(n.localName() != null ? n.localName() : (n.name() == null ? "" : n.name()));
            case "specified" -> Boolean.TRUE;
            case "value" -> B1Bytes.wrap(DomCore.nodeValue(n));
            case "ownerElement" -> ctx.keep(B1XmlState.wrapDomNode(ctx, n.parent()));
            case "schemaTypeInfo" -> null;
            default -> B1Array.MISSING;
        };
    }

    private static Object readCharDataProperty(B1RequestContext ctx, XmlNode n, String name) {
        return switch (name) {
            case "data" -> B1Bytes.wrap(DomCore.data(n));
            case "length" -> Long.valueOf(DomCore.charDataLength(n));
            case "wholeText" -> (n.type() == XmlNode.TEXT || n.type() == XmlNode.CDATA)
                    ? B1Bytes.wrap(DomCore.wholeText(n)) : B1Array.MISSING;
            case "previousElementSibling" -> ctx.keep(B1XmlState.wrapDomNode(ctx, prevElement(n)));
            case "nextElementSibling" -> ctx.keep(B1XmlState.wrapDomNode(ctx, nextElement(n)));
            default -> B1Array.MISSING;
        };
    }

    private static Object readDoctypeProperty(B1RequestContext ctx, XmlDoctype dt, String name) {
        return switch (name) {
            case "name" -> B1Bytes.ofUtf8(dt.name() == null ? "" : dt.name());
            case "entities" -> ctx.keep(B1XmlState.wrapNamedNodeMap(ctx, DomNamedNodeMap.ofNodes(List.of()), dt.ownerDocument()));
            case "notations" -> ctx.keep(B1XmlState.wrapNamedNodeMap(ctx, DomNamedNodeMap.ofNodes(List.of()), dt.ownerDocument()));
            case "publicId" -> B1Bytes.ofUtf8(dt.publicId == null ? "" : dt.publicId);
            case "systemId" -> B1Bytes.ofUtf8(dt.systemId == null ? "" : dt.systemId);
            case "internalSubset" -> dt.internalSubset() == null ? null : B1Bytes.ofUtf8(dt.internalSubset());
            default -> B1Array.MISSING;
        };
    }

    private static Object readNodeProperty(B1RequestContext ctx, XmlNode n, String name) {
        return switch (name) {
            case "nodeName" -> bytesOrNull(DomCore.nodeName(n));
            case "nodeValue" -> bytesOrNull(DomCore.nodeValue(n));
            case "nodeType" -> Long.valueOf(n.type());
            case "parentNode" -> ctx.keep(B1XmlState.wrapDomNode(ctx, n.parent()));
            case "parentElement" -> ctx.keep(B1XmlState.wrapDomNode(ctx,
                    n.parent() != null && n.parent().type() == XmlNode.ELEMENT ? n.parent() : null));
            case "childNodes" -> ctx.keep(B1XmlState.wrapNodeList(ctx, DomCore.childNodes(n), n.ownerDocument()));
            case "firstChild" -> ctx.keep(B1XmlState.wrapDomNode(ctx, n.firstChild()));
            case "lastChild" -> ctx.keep(B1XmlState.wrapDomNode(ctx, n.lastChild()));
            case "previousSibling" -> ctx.keep(B1XmlState.wrapDomNode(ctx, n.previousSibling()));
            case "nextSibling" -> ctx.keep(B1XmlState.wrapDomNode(ctx, n.nextSibling()));
            case "attributes" -> {
                DomNamedNodeMap attrs = DomCore.attributes(n);
                yield attrs == null ? null : ctx.keep(B1XmlState.wrapNamedNodeMap(ctx, attrs, n.ownerDocument()));
            }
            case "isConnected" -> Boolean.valueOf(isConnected(n));
            case "ownerDocument" -> n instanceof XmlDoc ? null : ctx.keep(B1XmlState.wrapDomNode(ctx, n.ownerDocument()));
            case "namespaceURI" -> bytesOrNull(DomCore.namespaceUri(n));
            case "prefix" -> bytesOrNull(DomCore.prefix(n));
            case "localName" -> bytesOrNull(DomCore.localName(n));
            case "baseURI" -> n.ownerDocument() != null && n.ownerDocument().uri != null
                    ? B1Bytes.ofUtf8(n.ownerDocument().uri) : null;
            case "textContent" -> bytesOrNull(DomCore.textContent(n));
            default -> B1Array.MISSING;
        };
    }

    /** Writes a virtual DOM property; returns true if handled as a DOM property, false to fall back to dynamic props. */
    static boolean writeProperty(B1RequestContext ctx, B1InternalObject self, String name, Object value) {
        Object state = self.internal();
        if (state instanceof B1XmlState.DomXPathHandle h) {
            if ("registerNodeNamespaces".equals(name)) {
                h.xpath.setRegisterNodeNamespaces(B1RequestContext.truth(value));
                return true;
            }
            return false;
        }
        if (!(state instanceof B1XmlState.DomNodeHandle h) || h.node == null) {
            return false;
        }
        XmlNode n = h.node;
        try {
            if (n instanceof XmlDoc doc && writeDocumentProperty(ctx, doc, name, value)) {
                return true;
            }
            if (n.type() == XmlNode.ELEMENT) {
                if ("className".equals(name)) {
                    DomCore.setAttribute(n, B1Bytes.ofUtf8("class").raw(), ctx.stringBytes(value));
                    return true;
                }
                if ("id".equals(name)) {
                    DomCore.setAttribute(n, B1Bytes.ofUtf8("id").raw(), ctx.stringBytes(value));
                    return true;
                }
            }
            if (n.type() == XmlNode.ATTRIBUTE && "value".equals(name)) {
                DomCore.setNodeValue(n, ctx.builtins().core.libxml, ctx.stringBytes(value));
                B1XmlState.drainWarnings(ctx, "DOMAttr::$value");
                return true;
            }
            if ((n.type() == XmlNode.TEXT || n.type() == XmlNode.CDATA || n.type() == XmlNode.COMMENT
                    || n.type() == XmlNode.PI) && "data".equals(name)) {
                DomCore.setData(n, ctx.stringBytes(value));
                return true;
            }
            if ("nodeValue".equals(name)) {
                DomCore.setNodeValue(n, ctx.builtins().core.libxml, value == null ? new byte[0] : ctx.stringBytes(value));
                B1XmlState.drainWarnings(ctx, self.definition().name() + "::$nodeValue");
                return true;
            }
            if ("textContent".equals(name)) {
                DomCore.setTextContent(n, value == null ? new byte[0] : ctx.stringBytes(value));
                return true;
            }
            return false;
        } catch (RuntimeException ex) {
            throw B1XmlState.mapException(ctx, self.definition().name() + "::$" + name, ex);
        }
    }

    private static boolean writeDocumentProperty(B1RequestContext ctx, XmlDoc doc, String name, Object value) {
        switch (name) {
            case "encoding" -> DomCore.setEncoding(doc, value == null ? null : ctx.stringBytes(value));
            case "standalone", "xmlStandalone" -> DomCore.setXmlStandalone(doc, B1RequestContext.truth(value));
            case "version", "xmlVersion" -> DomCore.setXmlVersion(doc, value == null ? null : ctx.stringBytes(value));
            case "strictErrorChecking" -> DomCore.setStrictErrorChecking(doc, B1RequestContext.truth(value));
            case "documentURI" -> DomCore.setDocumentUri(doc, value == null ? null : ctx.stringBytes(value));
            case "formatOutput" -> DomCore.setFormatOutput(doc, B1RequestContext.truth(value));
            case "validateOnParse" -> DomCore.setValidateOnParse(doc, B1RequestContext.truth(value));
            case "resolveExternals" -> DomCore.setResolveExternals(doc, B1RequestContext.truth(value));
            case "preserveWhiteSpace" -> DomCore.setPreserveWhiteSpace(doc, B1RequestContext.truth(value));
            case "recover" -> DomCore.setRecover(doc, B1RequestContext.truth(value));
            case "substituteEntities" -> DomCore.setSubstituteEntities(doc, B1RequestContext.truth(value));
            default -> {
                return false;
            }
        }
        return true;
    }

    /** isset/empty check on DOM virtual properties: 1 true, 0 false, -1 not a virtual property. */
    static int hasProperty(B1RequestContext ctx, B1InternalObject self, String name, boolean empty) {
        Object val = readProperty(ctx, self, name);
        if (val == B1Array.MISSING) {
            return -1;
        }
        if (empty) {
            return B1RequestContext.truth(val) ? 1 : 0;
        }
        return val != null ? 1 : 0;
    }

    // ---------------------------------------------------------------- dimension access (DOMNodeList / DOMNamedNodeMap)

    static Object readDim(B1RequestContext ctx, B1InternalObject self, Object key) {
        Object state = self.internal();
        if (state instanceof B1XmlState.DomListHandle h) {
            long idx = toIndex(ctx, key);
            if (idx < 0 || idx > Integer.MAX_VALUE) {
                return null;
            }
            return ctx.keep(B1XmlState.wrapDomNode(ctx, h.list.item((int) idx)));
        }
        if (state instanceof B1XmlState.DomMapHandle h) {
            XmlNode found;
            if (key instanceof Long n) {
                found = n >= 0 && n <= Integer.MAX_VALUE ? h.map.item(n.intValue()) : null;
            } else {
                byte[] bytes = ctx.stringBytes(key);
                Number num = pl.codeloom.php.ir.PhpNumericString.parse(bytes, false);
                if (num instanceof Long n && n >= 0 && n <= Integer.MAX_VALUE) {
                    found = h.map.item(n.intValue());
                } else {
                    found = h.map.getNamedItem(bytes);
                }
            }
            return ctx.keep(B1XmlState.wrapDomNode(ctx, found));
        }
        throw ctx.error("Error", "Cannot use object of type " + self.definition().name() + " as array");
    }

    static boolean issetDim(B1RequestContext ctx, B1InternalObject self, Object key) {
        Object state = self.internal();
        if (state instanceof B1XmlState.DomListHandle h) {
            long idx = toIndex(ctx, key);
            return idx >= 0 && idx <= Integer.MAX_VALUE && h.list.item((int) idx) != null;
        }
        if (state instanceof B1XmlState.DomMapHandle h) {
            if (key instanceof Long n) {
                return n >= 0 && n <= Integer.MAX_VALUE && h.map.item(n.intValue()) != null;
            }
            byte[] bytes = ctx.stringBytes(key);
            Number num = pl.codeloom.php.ir.PhpNumericString.parse(bytes, false);
            if (num instanceof Long n && n >= 0 && n <= Integer.MAX_VALUE) {
                return h.map.item(n.intValue()) != null;
            }
            return h.map.getNamedItem(bytes) != null;
        }
        throw ctx.error("Error", "Cannot use object of type " + self.definition().name() + " as array");
    }

    /** clone $domNode: deep clone owned by the same document. */
    static B1InternalObject cloneDomNode(B1RequestContext ctx, B1InternalObject self) {
        B1XmlState.DomNodeHandle h = (B1XmlState.DomNodeHandle) self.internal();
        if (h == null || h.node == null) {
            throw ctx.error("Error", "Trying to clone an uncloneable object of class " + self.definition().name());
        }
        XmlNode cloned = DomCore.cloneNode(h.node, true);
        B1InternalObject copy = ctx.allocateInternal(self.definition().name(), null);
        B1XmlState.bindDomNode(ctx, copy, cloned);
        if (cloned instanceof XmlDoc && h.docRef != null && copy.internal() instanceof B1XmlState.DomNodeHandle ch
                && ch.docRef != null) {
            ch.docRef.copyRegisteredClassesFrom(h.docRef);
        }
        self.copyMembers(ctx, copy);
        return copy;
    }

    // ---------------------------------------------------------------- helpers

    private static B1Bytes bytesOrNull(byte[] bytes) {
        return bytes == null ? null : B1Bytes.wrap(bytes);
    }

    private static long toIndex(B1RequestContext ctx, Object key) {
        if (key instanceof Long n) {
            return n.longValue();
        }
        return ctx.castLongPrimitive(key);
    }

    private static boolean isConnected(XmlNode n) {
        for (XmlNode cur = n; cur != null; cur = cur.parent()) {
            if (cur instanceof XmlDoc) {
                return true;
            }
        }
        return false;
    }

    private static XmlNode firstElementChild(XmlNode n) {
        for (XmlNode c = n.firstChild(); c != null; c = c.nextSibling()) {
            if (c.type() == XmlNode.ELEMENT) {
                return c;
            }
        }
        return null;
    }

    private static XmlNode lastElementChild(XmlNode n) {
        for (XmlNode c = n.lastChild(); c != null; c = c.previousSibling()) {
            if (c.type() == XmlNode.ELEMENT) {
                return c;
            }
        }
        return null;
    }

    private static long countElementChildren(XmlNode n) {
        long count = 0;
        for (XmlNode c = n.firstChild(); c != null; c = c.nextSibling()) {
            if (c.type() == XmlNode.ELEMENT) {
                count++;
            }
        }
        return count;
    }

    private static XmlNode prevElement(XmlNode n) {
        for (XmlNode s = n.previousSibling(); s != null; s = s.previousSibling()) {
            if (s.type() == XmlNode.ELEMENT) {
                return s;
            }
        }
        return null;
    }

    private static XmlNode nextElement(XmlNode n) {
        for (XmlNode s = n.nextSibling(); s != null; s = s.nextSibling()) {
            if (s.type() == XmlNode.ELEMENT) {
                return s;
            }
        }
        return null;
    }
}
