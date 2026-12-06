package pl.codeloom.php.core.xml;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * W4-XML-2c: full {@link DomCore}, live {@link DomNodeList}/{@link DomNamedNodeMap} views, {@link LibxmlState}
 * external entity loader, {@link XmlEntities} value decoding, file byte-entry points, and XML parser / serializer
 * fidelity backlog. Every expected string, integer, exception code and {@link LibxmlError} tuple below was verified
 * against the PHP 8.5.13 oracle ({@code docker run --rm -i php:8.5-cli php}, libxml2 2.9.14).
 */
class DomCoreTest {
    private static final XmlBackend B = XmlBackend.select("java");

    private static byte[] b(String s) {
        return s == null ? null : s.getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] raw(String s) {
        return s.getBytes(StandardCharsets.ISO_8859_1);
    }

    private static String s(byte[] bytes) {
        return bytes == null ? null : new String(bytes, StandardCharsets.UTF_8);
    }

    private static String latin(byte[] bytes) {
        return bytes == null ? null : new String(bytes, StandardCharsets.ISO_8859_1);
    }

    private static LibxmlState internal() {
        LibxmlState st = new LibxmlState();
        st.useInternalErrors(true);
        return st;
    }

    private static List<String> errors(LibxmlState st) {
        List<String> out = new ArrayList<>();
        for (LibxmlError e : st.getErrors()) {
            String msg = e.message().endsWith("\n") ? e.message().substring(0, e.message().length() - 1) : e.message();
            out.add(e.level() + "," + e.code() + "," + e.column() + "," + msg + "," + e.line());
        }
        return out;
    }

    private static List<String> names(List<XmlNode> nodes) {
        List<String> out = new ArrayList<>();
        for (XmlNode n : nodes) {
            out.add(s(DomCore.nodeName(n)));
        }
        return out;
    }

    // ---------------------------------------------------------------- 1. Namespaced DOM APIs

    @Test
    void createElementNSAndCreateAttributeNSValidateAndBindExactPhp8513Rules() {
        XmlDoc emptyDoc = DomCore.createDocument(null, null);
        LibxmlState st = internal();

        XmlNode e1 = DomCore.createElementNS(emptyDoc, st, b("urn:a"), b("p:el"), null);
        assertEquals("p:el", s(DomCore.nodeName(e1)));
        assertEquals("el", s(DomCore.localName(e1)));
        assertEquals("p", s(DomCore.prefix(e1)));
        assertEquals("urn:a", s(DomCore.namespaceUri(e1)));
        assertEquals("<p:el xmlns:p=\"urn:a\"/>", s(DomCore.saveXml(B, emptyDoc, e1, 0, false)));

        XmlNode e2 = DomCore.createElementNS(emptyDoc, st, b("urn:a"), b("el"), null);
        assertEquals("", s(DomCore.prefix(e2)));
        assertEquals("urn:a", s(DomCore.namespaceUri(e2)));
        assertEquals("<el xmlns=\"urn:a\"/>", s(DomCore.saveXml(B, emptyDoc, e2, 0, false)));

        XmlNode eEmptyNs = DomCore.createElementNS(emptyDoc, st, b(""), b("el"), null);
        assertEquals("<el xmlns=\"\"/>", s(DomCore.saveXml(B, emptyDoc, eEmptyNs, 0, false)));

        XmlNode eNullNs = DomCore.createElementNS(emptyDoc, st, null, b("el"), null);
        assertNull(DomCore.namespaceUri(eNullNs));
        assertEquals("<el/>", s(DomCore.saveXml(B, emptyDoc, eNullNs, 0, false)));

        XmlNode eXml = DomCore.createElementNS(emptyDoc, st, b(XmlNamespace.XML_URI), b("xml:lang"), null);
        assertEquals(XmlNamespace.XML_URI, s(DomCore.namespaceUri(eXml)));
        assertEquals("<xml:lang/>", s(DomCore.saveXml(B, emptyDoc, eXml, 0, false)));

        XmlNode eXmlns = DomCore.createElementNS(emptyDoc, st, b(XmlNamespace.XMLNS_URI), b("xmlns"), null);
        assertEquals("<xmlns xmlns=\"http://www.w3.org/2000/xmlns/\"/>", s(DomCore.saveXml(B, emptyDoc, eXmlns, 0, false)));

        // Invalid namespace/QName combinations all throw NAMESPACE_ERR (14) in PHP 8.5.13
        for (String[] bad : new String[][] {
                {"", "p:el"}, {"urn:wrong", "xml:lang"}, {"urn:wrong", "xmlns:p"}, {"urn:wrong", "xmlns"},
                {XmlNamespace.XMLNS_URI, "p:foo"}, {"urn:a", "a:b:c"}, {"urn:a", ":b"}, {"urn:a", "a:"},
                {"urn:a", "1bad"}, {"urn:a", ""}, {"urn:a", "a b"}
        }) {
            DomException ex = assertThrows(DomException.class,
                    () -> DomCore.createElementNS(emptyDoc, st, b(bad[0]), b(bad[1]), null));
            assertEquals(DomException.NAMESPACE_ERR, ex.code);
        }

        // createAttributeNS without root element warns and returns null (PHP false)
        assertNull(DomCore.createAttributeNS(emptyDoc, st, b("urn:a"), b("p:at")));
        assertEquals(1, st.getErrors().size());
        assertEquals("Document Missing Root Element", st.getLastError().message());

        // createAttributeNS with root element binds/reuses declarations on documentElement
        XmlDoc doc = DomCore.loadXml(B, internal(), b("<root xmlns:existing=\"urn:ex\"/>"), 0);
        XmlNode a1 = DomCore.createAttributeNS(doc, b("urn:a"), b("p:at"));
        assertEquals("p:at", s(DomCore.nodeName(a1)));
        assertEquals("at", s(DomCore.localName(a1)));
        assertEquals("p", s(DomCore.prefix(a1)));
        assertEquals("urn:a", s(DomCore.namespaceUri(a1)));

        XmlNode aReuse = DomCore.createAttributeNS(doc, b("urn:ex"), b("at"));
        assertEquals("existing:at", s(DomCore.nodeName(aReuse)));
        assertEquals("existing", s(DomCore.prefix(aReuse)));

        XmlNode aAuto = DomCore.createAttributeNS(doc, b("urn:fresh"), b("at"));
        assertEquals("default:at", s(DomCore.nodeName(aAuto)));
        assertEquals("default", s(DomCore.prefix(aAuto)));

        XmlNode aXml = DomCore.createAttributeNS(doc, b(XmlNamespace.XML_URI), b("xml:lang"));
        assertEquals("xml:lang", s(DomCore.nodeName(aXml)));
        assertEquals(XmlNamespace.XML_URI, s(DomCore.namespaceUri(aXml)));

        assertEquals(DomException.NAMESPACE_ERR, assertThrows(DomException.class,
                () -> DomCore.createAttributeNS(doc, b(""), b("p:at"))).code);
        assertEquals(DomException.NAMESPACE_ERR, assertThrows(DomException.class,
                () -> DomCore.createAttributeNS(doc, b("urn:wrong"), b("xmlns:p"))).code);
    }

    @Test
    void namespacedAttributesAndLookupMethodsMatchPhp8513() {
        XmlDoc d = DomCore.createDocument(null, null);
        XmlNode r = DomCore.appendChild(d, DomCore.createElement(d, b("r"), null));

        // setAttribute("xmlns", ...) declares default NS and returns null (PHP true); "xmlns:p" is a plain attribute
        assertNull(DomCore.setAttribute(r, b("xmlns"), b("urn:def")));
        XmlNode plainXmlnsP = DomCore.setAttribute(r, b("xmlns:p"), b("urn:p"));
        assertNotNull(plainXmlnsP);
        assertTrue(DomCore.hasAttribute(r, b("xmlns")));
        assertFalse(DomCore.hasAttribute(r, b("xmlns:p")));
        assertTrue(DomCore.getAttributeNode(r, b("xmlns")) instanceof XmlXPath.NamespaceNode);
        assertNull(DomCore.getAttributeNode(r, b("xmlns:p")));
        assertEquals("urn:def", s(DomCore.lookupNamespaceURI(r, null)));
        assertNull(DomCore.lookupNamespaceURI(r, b("p")));
        assertTrue(DomCore.removeAttribute(r, b("xmlns")));
        assertFalse(DomCore.removeAttribute(r, b("xmlns:p")));

        // setAttributeNS with xmlns declarations, prefixed replacement, and unprefixed auto-prefix rules
        XmlDoc d2 = DomCore.createDocument(null, null);
        XmlNode r2 = DomCore.appendChild(d2, DomCore.createElement(d2, b("r"), null));
        DomCore.setAttributeNS(r2, b("urn:1"), b("x:a"), b("1"));
        DomCore.setAttributeNS(r2, b("urn:1"), b("y:a"), b("2"));
        DomCore.setAttributeNS(r2, b("urn:2"), b("k"), b("3"));
        DomCore.setAttributeNS(r2, b("urn:3"), b("m"), b("4"));
        assertEquals("<r xmlns:x=\"urn:1\" xmlns=\"urn:2\" xmlns:default=\"urn:3\" x:a=\"2\" k=\"3\" default:m=\"4\"/>",
                s(DomCore.saveXml(B, d2, r2, 0, false)));
        assertEquals("2", s(DomCore.getAttributeNS(r2, b("urn:1"), b("a"))));
        assertTrue(DomCore.hasAttributeNS(r2, b("urn:3"), b("m")));
        DomCore.removeAttributeNS(r2, b("urn:1"), b("a"));
        assertFalse(DomCore.hasAttributeNS(r2, b("urn:1"), b("a")));

        // setAttributeNS with XMLNS_URI
        DomCore.setAttributeNS(r2, b(XmlNamespace.XMLNS_URI), b("xmlns:q"), b("urn:q"));
        assertTrue(DomCore.hasAttributeNS(r2, b(XmlNamespace.XMLNS_URI), b("q")));
        assertEquals("urn:q", s(DomCore.getAttributeNS(r2, b(XmlNamespace.XMLNS_URI), b("q"))));
        assertTrue(DomCore.getAttributeNodeNS(r2, b(XmlNamespace.XMLNS_URI), b("q")) instanceof XmlXPath.NamespaceNode);
        assertTrue(DomCore.removeAttribute(r2, b("xmlns:q")));

        // setAttributeNode moves attributes across elements and returns replaced attribute
        XmlNode otherEl = DomCore.appendChild(d2, DomCore.createElement(d2, b("o"), null));
        XmlNode kAttr = DomCore.getAttributeNode(r2, b("k"));
        assertNull(DomCore.setAttributeNode(otherEl, kAttr));
        assertFalse(DomCore.hasAttribute(r2, b("k")));
        assertEquals("3", s(DomCore.getAttribute(otherEl, b("k"))));
        assertSame(kAttr, DomCore.removeAttributeNode(otherEl, kAttr));

        // lookupNamespaceURI / lookupPrefix / isDefaultNamespace across tree
        XmlDoc d3 = DomCore.loadXml(B, internal(),
                b("<r xmlns=\"urn:def\" xmlns:p=\"urn:p\"><p:a xmlns=\"\"><b xmlns:p=\"urn:p2\">txt</b></p:a></r>"), 0);
        XmlNode root = d3.documentElement();
        XmlNode pa = root.firstChild();
        XmlNode bEl = pa.firstChild();
        XmlNode txt = bEl.firstChild();

        assertEquals("urn:def", s(DomCore.lookupNamespaceURI(d3, null)));
        assertEquals("urn:p", s(DomCore.lookupNamespaceURI(d3, b("p"))));
        assertEquals(XmlNamespace.XML_URI, s(DomCore.lookupNamespaceURI(root, b("xml"))));
        assertNull(DomCore.lookupPrefix(root, b("urn:def")));
        assertEquals("p", s(DomCore.lookupPrefix(root, b("urn:p"))));
        assertTrue(DomCore.isDefaultNamespace(root, b("urn:def")));
        assertFalse(DomCore.isDefaultNamespace(root, b("")));

        assertEquals("", s(DomCore.lookupNamespaceURI(pa, null)));
        assertFalse(DomCore.isDefaultNamespace(pa, b("urn:def")));
        assertFalse(DomCore.isDefaultNamespace(pa, b("")));

        assertEquals("urn:p2", s(DomCore.lookupNamespaceURI(bEl, b("p"))));
        assertEquals("urn:p2", s(DomCore.lookupNamespaceURI(txt, b("p"))));
        assertNull(DomCore.lookupPrefix(bEl, b("urn:p")));
        assertEquals("p", s(DomCore.lookupPrefix(bEl, b("urn:p2"))));
        assertEquals("xml", s(DomCore.lookupPrefix(bEl, b(XmlNamespace.XML_URI))));

        XmlDoc plainDoc = DomCore.loadXml(B, internal(), b("<plain/>"), 0);
        assertFalse(DomCore.isDefaultNamespace(plainDoc.documentElement(), b("")));
    }

    @Test
    void namespaceReconciliationCloneImportAndAdoptMatchPhp8513() {
        // Standalone clone and import materialize outer declarations; inserting under same scope deduplicates them
        XmlDoc d1 = DomCore.loadXml(B, internal(),
                b("<root><src xmlns:p=\"urn:p\" xmlns=\"urn:d\"><p:child p:a=\"1\"><sub/></p:child></src><dst/></root>"), 0);
        XmlNode src = d1.documentElement().firstChild();
        XmlNode dst = src.nextSibling();
        XmlNode pchild = src.firstChild();

        XmlNode cloned = DomCore.cloneNode(pchild, true);
        assertEquals("<p:child xmlns:p=\"urn:p\" xmlns=\"urn:d\" p:a=\"1\"><sub/></p:child>",
                s(DomCore.saveXml(B, d1, cloned, 0, false)));
        DomCore.appendChild(src, cloned);
        assertEquals("<src xmlns:p=\"urn:p\" xmlns=\"urn:d\"><p:child p:a=\"1\"><sub/></p:child><p:child p:a=\"1\"><sub/></p:child></src>",
                s(DomCore.saveXml(B, d1, src, 0, false)));

        XmlNode clonedToDst = DomCore.cloneNode(pchild, true);
        DomCore.appendChild(dst, clonedToDst);
        assertEquals("<dst><p:child xmlns:p=\"urn:p\" xmlns=\"urn:d\" p:a=\"1\"><sub/></p:child></dst>",
                s(DomCore.saveXml(B, d1, dst, 0, false)));

        // Moving an attached subtree out of scope reconciles outer default NS to xmlns:default + <default:sub/>
        XmlDoc dMove = DomCore.loadXml(B, internal(),
                b("<root><src xmlns:p=\"urn:p\" xmlns=\"urn:d\"><p:child p:a=\"1\"><sub/></p:child></src><dst/></root>"), 0);
        XmlNode srcM = dMove.documentElement().firstChild();
        XmlNode dstM = srcM.nextSibling();
        DomCore.appendChild(dstM, srcM.firstChild());
        assertEquals("<root><src xmlns:p=\"urn:p\" xmlns=\"urn:d\"/><dst><p:child xmlns:p=\"urn:p\" xmlns:default=\"urn:d\" p:a=\"1\"><default:sub/></p:child></dst></root>",
                s(DomCore.saveXml(B, dMove, dMove.documentElement(), 0, false)));

        // Moving into a conflicting prefix scope generates p1
        XmlDoc dConf = DomCore.loadXml(B, internal(),
                b("<root><src xmlns:p=\"urn:p\" xmlns=\"urn:d\"><p:child p:a=\"1\"><sub/></p:child></src><conflict xmlns:p=\"urn:WRONG\"/></root>"), 0);
        XmlNode srcC = dConf.documentElement().firstChild();
        XmlNode confC = srcC.nextSibling();
        DomCore.appendChild(confC, srcC.firstChild());
        assertEquals("<root><src xmlns:p=\"urn:p\" xmlns=\"urn:d\"/><conflict xmlns:p=\"urn:WRONG\"><p1:child xmlns:p1=\"urn:p\" xmlns:default=\"urn:d\" p1:a=\"1\"><default:sub/></p1:child></conflict></root>",
                s(DomCore.saveXml(B, dConf, dConf.documentElement(), 0, false)));

        // adoptNode across documents preserves outer namespace bindings
        XmlDoc dFrom = DomCore.loadXml(B, internal(),
                b("<root xmlns:p=\"urn:p\" xmlns=\"urn:d\"><p:child p:attr=\"1\"><def/></p:child></root>"), 0);
        XmlDoc dTo = DomCore.loadXml(B, internal(), b("<dest/>"), 0);
        XmlNode adopted = DomCore.adoptNode(dTo, dFrom.documentElement().firstChild());
        assertSame(dTo, adopted.ownerDocument());
        DomCore.appendChild(dTo.documentElement(), adopted);
        assertEquals("<?xml version=\"1.0\"?>\n<dest><p:child xmlns:p=\"urn:p\" xmlns=\"urn:d\" p:attr=\"1\"><def/></p:child></dest>\n",
                s(DomCore.saveXml(B, dTo, null, 0, false)));
    }

    // ---------------------------------------------------------------- 2. IDs, live views, getElementsByTagNameNS

    @Test
    void getElementByIdSetIdAttributeAndXPathIdIntegration() {
        XmlDoc d = DomCore.loadXml(B, internal(),
                b("<!DOCTYPE r [<!ATTLIST item code ID #IMPLIED>]><r><item code=\"c1\">one</item><div xml:id=\"x1\">two</div><span k=\"s1\" p:k=\"ns1\" xmlns:p=\"urn:p\">three</span></r>"), 0);

        XmlNode item = DomCore.getElementById(d, b("c1"));
        assertEquals("item", s(DomCore.nodeName(item)));
        assertTrue(DomCore.isId(DomCore.getAttributeNode(item, b("code"))));

        XmlNode div = DomCore.getElementById(d, b("x1"));
        assertEquals("div", s(DomCore.nodeName(div)));
        assertTrue(DomCore.isId(DomCore.getAttributeNode(div, b("xml:id"))));

        XmlNode span = DomCore.getElementsByTagName(d, b("span")).item(0);
        assertNull(DomCore.getElementById(d, b("s1")));
        DomCore.setIdAttribute(span, b("k"), true);
        assertSame(span, DomCore.getElementById(d, b("s1")));
        assertTrue(DomCore.isId(DomCore.getAttributeNode(span, b("k"))));

        // XPath id() finds DTD IDs and xml:id, but not setIdAttribute (verified against PHP 8.5.13)
        XmlXPath xp = DomCore.createXPath(d, true);
        DomNodeList hits = DomCore.xpathQuery(xp, internal(), b("id('s1 c1 x1')"), null, true);
        assertEquals(List.of("item", "div"), names(hits));

        DomCore.setIdAttribute(span, b("k"), false);
        assertNull(DomCore.getElementById(d, b("s1")));
        assertFalse(DomCore.isId(DomCore.getAttributeNode(span, b("k"))));

        DomCore.setIdAttributeNS(span, b("urn:p"), b("k"), true);
        assertSame(span, DomCore.getElementById(d, b("ns1")));

        XmlNode kNode = DomCore.getAttributeNode(span, b("k"));
        DomCore.setIdAttributeNode(span, kNode, true);
        assertSame(span, DomCore.getElementById(d, b("s1")));

        assertEquals(DomException.NOT_FOUND_ERR,
                assertThrows(DomException.class, () -> DomCore.setIdAttribute(span, b("missing"), true)).code);
    }

    @Test
    void liveNodeListsAndNamedNodeMapsReflectMutationsImmediately() {
        XmlDoc d = DomCore.loadXml(B, internal(),
                b("<r xmlns=\"urn:def\" xmlns:a=\"urn:a\" xmlns:b=\"urn:b\"><x/><a:x/><b:x/><a:y/><plain xmlns=\"\"/></r>"), 0);
        XmlNode r = d.documentElement();

        DomNodeList children = DomCore.childNodes(r);
        DomNodeList allNs = DomCore.getElementsByTagNameNS(d, b("*"), b("*"));
        DomNodeList anyNsX = DomCore.getElementsByTagNameNS(d, b("*"), b("x"));
        DomNodeList defX = DomCore.getElementsByTagNameNS(d, b("urn:def"), b("x"));
        DomNodeList aAll = DomCore.getElementsByTagNameNS(d, b("urn:a"), b("*"));
        DomNodeList noNsAll = DomCore.getElementsByTagNameNS(d, b(""), b("*"));
        DomNamedNodeMap attrs = DomCore.attributes(r);

        assertEquals(List.of("r", "x", "a:x", "b:x", "a:y", "plain"), names(allNs));
        assertEquals(List.of("x", "a:x", "b:x"), names(anyNsX));
        assertEquals(List.of("x"), names(defX));
        assertEquals(List.of("a:x", "a:y"), names(aAll));
        assertEquals(List.of("plain"), names(noNsAll));
        assertNull(children.item(-1));
        assertNull(children.item(99));
        assertNull(DomCore.attributes(d));

        // Mutate graph after obtaining views: views update immediately
        assertEquals(5, children.length());
        XmlNode extra = DomCore.createElementNS(d, null, b("urn:a"), b("a:x"), null);
        DomCore.appendChild(r, extra);
        assertEquals(6, children.length());
        assertSame(extra, children.item(5));
        assertEquals(List.of("x", "a:x", "b:x", "a:x"), names(anyNsX));
        assertEquals(List.of("a:x", "a:y", "a:x"), names(aAll));

        assertEquals(0, attrs.length());
        DomCore.setAttribute(r, b("id"), b("root1"));
        DomCore.setAttributeNS(r, b("urn:a"), b("a:flag"), b("yes"));
        assertEquals(2, attrs.length());
        assertEquals("root1", s(DomCore.nodeValue(attrs.getNamedItem(b("id")))));
        assertEquals("yes", s(DomCore.nodeValue(attrs.getNamedItemNS(b("urn:a"), b("flag")))));
        assertNull(attrs.getNamedItem(b("xmlns:a")));
        assertNull(attrs.getNamedItemNS(b(XmlNamespace.XMLNS_URI), b("a")));
        DomCore.removeAttribute(r, b("id"));
        assertEquals(1, attrs.length());
    }

    // ---------------------------------------------------------------- 3. Node ops & CharacterData

    @Test
    void normalizeIsSameIsEqualCompareDocumentPositionContainsPathAndLineNo() {
        XmlDoc d = DomCore.loadXml(B, internal(),
                b("<!--top-->\n<?pi d?>\n<!DOCTYPE r>\n<r xmlns=\"urn:d\" xmlns:p=\"urn:p\">\n  <a k=\"1\">t1<!--c-->t2</a>\n  <a>2</a>\n  <p:b/>\n  <p:b/>\n</r>"), 0);
        XmlNode r = d.documentElement();
        XmlNode a1 = DomCore.getElementsByTagName(r, b("a")).item(0);
        XmlNode a2 = DomCore.getElementsByTagName(r, b("a")).item(1);
        XmlNode pb1 = DomCore.getElementsByTagName(r, b("p:b")).item(0);
        XmlNode pb2 = DomCore.getElementsByTagName(r, b("p:b")).item(1);
        XmlNode kAttr = DomCore.getAttributeNode(a1, b("k"));

        // getNodePath & getLineNo
        assertEquals("/", s(DomCore.getNodePath(d)));
        assertEquals(-1, DomCore.getLineNo(d));
        assertEquals("/comment()", s(DomCore.getNodePath(d.firstChild())));
        assertEquals(1, DomCore.getLineNo(d.firstChild()));
        assertEquals("/processing-instruction('pi')", s(DomCore.getNodePath(d.firstChild().nextSibling())));
        assertNull(DomCore.getNodePath(d.doctype()));
        assertEquals("/*", s(DomCore.getNodePath(r)));
        assertEquals(4, DomCore.getLineNo(r));
        assertEquals("/*/*[1]", s(DomCore.getNodePath(a1)));
        assertEquals("/*/*[1]/@k", s(DomCore.getNodePath(kAttr)));
        assertEquals(5, DomCore.getLineNo(kAttr));
        assertEquals("/*/*[1]/text()[1]", s(DomCore.getNodePath(a1.firstChild())));
        assertEquals("/*/*[1]/comment()", s(DomCore.getNodePath(a1.firstChild().nextSibling())));
        assertEquals("/*/*[1]/text()[2]", s(DomCore.getNodePath(a1.lastChild())));
        assertEquals("/*/*[2]", s(DomCore.getNodePath(a2)));
        assertEquals("/*/p:b[1]", s(DomCore.getNodePath(pb1)));
        assertEquals("/*/p:b[2]", s(DomCore.getNodePath(pb2)));

        XmlNode orphan = DomCore.createElement(d, b("orphan"), null);
        XmlNode kid = DomCore.appendChild(orphan, DomCore.createElement(d, b("kid"), null));
        assertEquals(0, DomCore.getLineNo(orphan));
        assertEquals("/orphan", s(DomCore.getNodePath(orphan)));
        assertEquals("/orphan/kid", s(DomCore.getNodePath(kid)));
        XmlNode frag = DomCore.createDocumentFragment(d);
        XmlNode fk = DomCore.appendChild(frag, DomCore.createElement(d, b("fk"), null));
        assertNull(DomCore.getNodePath(frag));
        assertNull(DomCore.getNodePath(fk));

        // LIBXML_BIGLINES 65535 cap vs full 32-bit line
        byte[] tall = b("<r>" + "\n".repeat(70000) + "<leaf/></r>");
        XmlDoc capped = DomCore.loadXml(B, internal(), tall, 0);
        XmlDoc big = DomCore.loadXml(B, internal(), tall, XmlOptions.LIBXML_BIGLINES);
        assertEquals(65535, DomCore.getLineNo(DomCore.getElementsByTagName(capped, b("leaf")).item(0)));
        assertEquals(70001, DomCore.getLineNo(DomCore.getElementsByTagName(big, b("leaf")).item(0)));

        // compareDocumentPosition & contains
        assertEquals(0, DomCore.compareDocumentPosition(r, r));
        assertEquals(20, DomCore.compareDocumentPosition(d, r));
        assertEquals(10, DomCore.compareDocumentPosition(r, d));
        assertEquals(4, DomCore.compareDocumentPosition(d.doctype(), r));
        assertEquals(20, DomCore.compareDocumentPosition(r, a1));
        assertEquals(10, DomCore.compareDocumentPosition(a1, r));
        assertEquals(4, DomCore.compareDocumentPosition(a1, a2));
        assertEquals(2, DomCore.compareDocumentPosition(a2, a1));
        assertEquals(20, DomCore.compareDocumentPosition(a1, kAttr));
        assertEquals(10, DomCore.compareDocumentPosition(kAttr, a1));
        int disc = DomCore.compareDocumentPosition(r, orphan);
        assertEquals(33, disc & (DomCore.DOCUMENT_POSITION_DISCONNECTED | DomCore.DOCUMENT_POSITION_IMPLEMENTATION_SPECIFIC));

        DomCore.setAttribute(a1, b("m"), b("2"));
        XmlNode mAttr = DomCore.getAttributeNode(a1, b("m"));
        assertEquals(36, DomCore.compareDocumentPosition(kAttr, mAttr));
        assertEquals(34, DomCore.compareDocumentPosition(mAttr, kAttr));

        assertTrue(DomCore.contains(r, r));
        assertTrue(DomCore.contains(r, a1));
        assertTrue(DomCore.contains(a1, kAttr));
        assertTrue(DomCore.contains(d, r));
        assertFalse(DomCore.contains(r, null));
        assertFalse(DomCore.contains(r, orphan));

        // normalize, isSameNode, isEqualNode
        XmlDoc dn = DomCore.createDocument(null, null);
        XmlNode rn = DomCore.appendChild(dn, DomCore.createElement(dn, b("r"), null));
        DomCore.appendChild(rn, DomCore.createTextNode(dn, b("")));
        DomCore.appendChild(rn, DomCore.createTextNode(dn, b("hel")));
        DomCore.appendChild(rn, DomCore.createTextNode(dn, b("lo")));
        DomCore.appendChild(rn, DomCore.createCdataSection(dn, b("cd")));
        DomCore.appendChild(rn, DomCore.createTextNode(dn, b("")));
        DomCore.normalize(dn);
        assertEquals(2, DomCore.childNodes(rn).length());
        assertEquals("hello", s(DomCore.nodeValue(rn.firstChild())));

        XmlDoc eq1 = DomCore.loadXml(B, internal(), b("<r a=\"1\" b=\"2\"><x>hi</x></r>"), 0);
        XmlDoc eq2 = DomCore.loadXml(B, internal(), b("<r b=\"2\" a=\"1\"><x>hi</x></r>"), 0);
        XmlDoc eq3 = DomCore.loadXml(B, internal(), b("<r b=\"2\" a=\"9\"><x>hi</x></r>"), 0);
        assertTrue(DomCore.isSameNode(eq1.documentElement(), eq1.documentElement()));
        assertFalse(DomCore.isSameNode(eq1.documentElement(), eq2.documentElement()));
        assertTrue(DomCore.isEqualNode(eq1.documentElement(), eq2.documentElement()));
        assertFalse(DomCore.isEqualNode(eq1.documentElement(), eq3.documentElement()));
        assertFalse(DomCore.isEqualNode(eq1.documentElement(), null));
    }

    @Test
    void characterDataAndSplitTextUseUtf8CodePointOffsets() {
        XmlDoc d = DomCore.createDocument(b("1.0"), b("UTF-8"));
        XmlNode r = DomCore.appendChild(d, DomCore.createElement(d, b("r"), null));
        XmlNode t = DomCore.appendChild(r, DomCore.createTextNode(d, b("a\u00e9\uD83D\uDE00z")));

        assertEquals(4, DomCore.charDataLength(t));
        assertEquals("\u00e9\uD83D\uDE00", s(DomCore.substringData(t, 1, 2)));
        assertEquals("\uD83D\uDE00z", s(DomCore.substringData(t, 2, 99)));
        assertEquals("", s(DomCore.substringData(t, 4, 0)));
        assertEquals(DomException.INDEX_SIZE_ERR,
                assertThrows(DomException.class, () -> DomCore.substringData(t, -1, 1)).code);
        assertEquals(DomException.INDEX_SIZE_ERR,
                assertThrows(DomException.class, () -> DomCore.substringData(t, 1, -1)).code);
        assertEquals(DomException.INDEX_SIZE_ERR,
                assertThrows(DomException.class, () -> DomCore.substringData(t, 5, 1)).code);

        DomCore.insertData(t, 2, b("X"));
        assertEquals("a\u00e9X\uD83D\uDE00z", s(DomCore.data(t)));
        assertEquals(5, DomCore.charDataLength(t));

        DomCore.deleteData(t, 1, 2);
        assertEquals("a\uD83D\uDE00z", s(DomCore.data(t)));

        DomCore.replaceData(t, 1, 99, b("Y"));
        DomCore.appendData(t, b("!"));
        assertEquals("aY!", s(DomCore.data(t)));

        XmlNode t2 = DomCore.appendChild(r, DomCore.createTextNode(d, b("a\uD83D\uDE00b")));
        XmlNode right = DomCore.splitText(t2, 2);
        assertEquals("a\uD83D\uDE00", s(DomCore.data(t2)));
        assertEquals("b", s(DomCore.data(right)));
        assertSame(right, t2.nextSibling());
        assertEquals("aY!a\uD83D\uDE00b", s(DomCore.wholeText(t)));
        assertTrue(DomCore.isElementContentWhitespace(DomCore.createTextNode(d, b(" \n\t\r"))));
        assertFalse(DomCore.isElementContentWhitespace(t));

        IllegalArgumentException neg = assertThrows(IllegalArgumentException.class, () -> DomCore.splitText(t2, -1));
        assertEquals("Argument #1 ($offset) must be greater than or equal to 0", neg.getMessage());
        assertNull(DomCore.splitText(t2, 99));
    }

    // ---------------------------------------------------------------- 4. Document props, legacy insertion, appendXML

    @Test
    void documentPropertiesAndDomImplementationMatchPhp8513() {
        XmlDoc d = DomCore.createDocument(null, null);
        assertTrue(DomCore.preserveWhiteSpace(d));
        assertFalse(DomCore.formatOutput(d));
        assertNull(DomCore.encoding(d));
        assertFalse(DomCore.xmlStandalone(d));
        assertEquals("1.0", s(DomCore.xmlVersion(d)));
        assertNull(DomCore.documentUri(d));
        assertFalse(DomCore.substituteEntities(d));
        assertFalse(DomCore.resolveExternals(d));
        assertFalse(DomCore.validateOnParse(d));
        assertFalse(DomCore.recover(d));
        assertTrue(DomCore.strictErrorChecking(d));

        DomCore.setPreserveWhiteSpace(d, false);
        DomCore.setFormatOutput(d, true);
        XmlDoc loaded = DomCore.loadXml(B, internal(), d, b("<r>\n   <a/>\n</r>"), 0);
        assertFalse(DomCore.preserveWhiteSpace(loaded));
        assertTrue(DomCore.formatOutput(loaded));
        assertEquals("<?xml version=\"1.0\"?>\n<r>\n  <a/>\n</r>\n",
                s(DomCore.saveXml(B, internal(), loaded, null, 0)));

        XmlDoc sub = DomCore.createDocument(null, null);
        DomCore.setSubstituteEntities(sub, true);
        sub = DomCore.loadXml(B, internal(), sub, b("<!DOCTYPE r [<!ENTITY e \"expanded\">]><r>&e;</r>"), 0);
        assertEquals("<r>expanded</r>", s(DomCore.saveXml(B, sub, sub.documentElement(), 0, false)));

        XmlDoc rec = DomCore.createDocument(null, null);
        DomCore.setRecover(rec, true);
        rec = DomCore.loadXml(B, internal(), rec, b("<a><b>x</a>"), 0);
        assertEquals("<a><b>x</b></a>", s(DomCore.saveXml(B, rec, rec.documentElement(), 0, false)));

        DomCore.setEncoding(loaded, b("ISO-8859-1"));
        DomCore.setXmlStandalone(loaded, true);
        DomCore.setDocumentUri(loaded, b("file:///test.xml"));
        assertEquals("ISO-8859-1", s(DomCore.encoding(loaded)));
        assertEquals("file:///test.xml", s(DomCore.documentUri(loaded)));
        assertTrue(s(DomCore.saveXml(B, internal(), loaded, null, 0))
                .startsWith("<?xml version=\"1.0\" encoding=\"ISO-8859-1\" standalone=\"yes\"?>\n"));
        IllegalArgumentException badEnc = assertThrows(IllegalArgumentException.class,
                () -> DomCore.setEncoding(loaded, b("NOT-AN-ENCODING-XYZ")));
        assertEquals("Invalid document encoding", badEnc.getMessage());

        // DOMImplementation
        assertTrue(DomCore.hasFeature(b("XML"), b("1.0")));
        assertTrue(DomCore.hasFeature(b("XML"), b("2.0")));
        assertFalse(DomCore.hasFeature(b("Core"), b("")));
        XmlDoctype dt = DomCore.createDocumentType(b("p:root"), b("pub"), b("sys"));
        XmlDoc implDoc = DomCore.createImplementationDocument(internal(), b("urn:ns"), b("p:root"), dt);
        assertEquals("<?xml version=\"1.0\"?>\n<!DOCTYPE p:root PUBLIC \"pub\" \"sys\">\n<p:root xmlns:p=\"urn:ns\"/>\n",
                s(DomCore.saveXml(B, implDoc, null, 0, false)));
    }

    @Test
    void legacyInsertionChecksAndDocumentFragmentAppendXmlMatchPhp8513() {
        XmlDoc d = DomCore.createDocument(null, null);
        XmlNode e1 = DomCore.appendChild(d, DomCore.createElement(d, b("e1"), null));
        DomCore.appendChild(d, DomCore.createElement(d, b("e2"), null));
        DomCore.appendChild(d, DomCore.createTextNode(d, b("txt")));
        assertEquals("<?xml version=\"1.0\"?>\n<e1/>\n<e2/>\ntxt\n", s(DomCore.saveXml(B, d, null, 0, false)));

        // At most one DOCTYPE in a document
        XmlDoctype dt1 = DomCore.createDocumentType(b("r"), null, null);
        DomCore.insertBefore(d, dt1, e1);
        DomException dupDtd = assertThrows(DomException.class,
                () -> DomCore.appendChild(d, DomCore.createDocumentType(b("r2"), null, null)));
        assertEquals(DomException.HIERARCHY_REQUEST_ERR, dupDtd.code);
        assertEquals("A document may only contain one document type", dupDtd.getMessage());

        // Replacing existing DOCTYPE is allowed
        XmlDoctype dtRepl = DomCore.createDocumentType(b("replaced"), null, null);
        DomCore.replaceChild(d, dtRepl, dt1);
        assertEquals("replaced", d.doctype().name());

        // Element accepts ATTRIBUTE via appendChild; Document and Fragment reject ATTRIBUTE
        XmlNode attr = DomCore.createAttribute(d, b("k"));
        DomCore.appendChild(attr, DomCore.createTextNode(d, b("v1")));
        DomCore.appendChild(attr, DomCore.createTextNode(d, b("v2")));
        assertEquals("v1v2", s(DomCore.nodeValue(attr)));
        assertEquals(2, DomCore.childNodes(attr).length());
        DomCore.appendChild(e1, attr);
        assertEquals("<e1 k=\"v1v2\"/>", s(DomCore.saveXml(B, d, e1, 0, false)));
        assertEquals(DomException.HIERARCHY_REQUEST_ERR,
                assertThrows(DomException.class, () -> DomCore.appendChild(d, DomCore.createAttribute(d, b("x")))).code);
        assertEquals(DomException.HIERARCHY_REQUEST_ERR,
                assertThrows(DomException.class, () -> DomCore.appendChild(attr, DomCore.createElement(d, b("x"), null))).code);

        // EntityReference is read-only; leaf parents return null (PHP false)
        XmlNode entRef = DomCore.createEntityReference(d, b("e"));
        assertEquals(DomException.NO_MODIFICATION_ALLOWED_ERR,
                assertThrows(DomException.class, () -> DomCore.appendChild(entRef, DomCore.createTextNode(d, b("x")))).code);
        XmlNode leaf = DomCore.createTextNode(d, b("a"));
        assertNull(DomCore.appendChild(leaf, DomCore.createTextNode(d, b("b"))));

        // DOMDocumentFragment::appendXML
        XmlDoc df = DomCore.loadXml(B, internal(), b("<!DOCTYPE r [<!ENTITY ent \"ENTVAL\">]><r xmlns:p=\"urn:p\"/>"), 0);
        XmlNode frag = DomCore.createDocumentFragment(df);
        LibxmlState st = internal();
        assertTrue(DomCore.appendXml(B, st, frag, b("<b>1</b>txt<i>&ent;</i>")));
        assertEquals(3, DomCore.childNodes(frag).length());
        DomCore.appendChild(df.documentElement(), frag);
        assertEquals("<r xmlns:p=\"urn:p\"><b>1</b>txt<i>&ent;</i></r>",
                s(DomCore.saveXml(B, df, df.documentElement(), 0, false)));

        st.clearErrors();
        XmlNode badFrag = DomCore.createDocumentFragment(df);
        assertFalse(DomCore.appendXml(B, st, badFrag, b("<b>unclosed")));
        assertEquals(0, DomCore.childNodes(badFrag).length());
        assertEquals(List.of(
                "3,77,12,Premature end of data in tag b line 1,1",
                "3,85,12,chunk is not well balanced,1"), errors(st));

        st.clearErrors();
        assertFalse(DomCore.appendXml(B, st, badFrag, new byte[0]));
        assertEquals(List.of(), errors(st));
    }

    // ---------------------------------------------------------------- 5. Files, entity loader, entity values, backlog

    @Test
    void fileEntryPointsPropagateUriAndMatchPhp8513() {
        LibxmlState st = internal();
        LibxmlCore.setStreamsContext(st, "ctx");
        assertEquals("ctx", st.streamsContext);

        XmlDoc doc = DomCore.load(B, st, b("<r><c>file</c></r>"), "/tmp/in.xml", 0);
        assertEquals("/tmp/in.xml", s(DomCore.documentUri(doc)));
        assertEquals("<?xml version=\"1.0\"?>\n<r><c>file</c></r>\n", s(DomCore.save(B, st, doc, 0)));

        st.clearErrors();
        assertNull(DomCore.load(B, st, b("<a><b></a>"), "/tmp/bad.xml", 0));
        assertEquals("/tmp/bad.xml", st.getLastError().file());
        assertEquals("Premature end of data in tag a line 1 in /tmp/bad.xml, line: 1", st.getLastError().warningText());

        st.clearErrors();
        assertNull(DomCore.load(B, st, new byte[0], "/tmp/empty.xml", 0));
        assertEquals(List.of("3,4,1,Document is empty,1"), errors(st));
        assertThrows(IllegalArgumentException.class, () -> DomCore.load(B, st, b("<a/>"), "", 0));

        st.clearErrors();
        XmlDoc htmlDoc = DomCore.loadHtmlFile(B, st, new byte[0], "/tmp/empty.html", 0);
        assertNotNull(htmlDoc);
        assertEquals("/tmp/empty.html", s(DomCore.documentUri(htmlDoc)));
        assertTrue(s(DomCore.saveHtmlFile(B, htmlDoc)).startsWith("<!DOCTYPE html PUBLIC"));

        st.clearErrors();
        XmlNode sxe = SimpleXmlCore.loadFile(B, st, b("<feed><item>1</item></feed>"), "/tmp/feed.xml", 0);
        assertEquals("feed", sxe.name());
        assertEquals("/tmp/feed.xml", sxe.ownerDocument().uri);
        assertNull(SimpleXmlCore.loadFile(B, st, new byte[0], "/tmp/empty.xml", 0));
    }

    @Test
    void externalEntityLoaderNoXxeDefaultAndNonet() {
        String xmlWithExt = "<!DOCTYPE r SYSTEM \"http://example.com/ext.dtd\" [<!ENTITY ext SYSTEM \"ext.ent\">]>"
                + "<r dtdid=\"i1\">&fromdtd;-&ext;</r>";

        // Default loader (null): zero XXE even with DTDLOAD | NOENT; without flags &ext; stays an entity ref
        LibxmlState stDefault = internal();
        XmlDoc dNoFlag = DomCore.loadXml(B, stDefault, b("<!DOCTYPE r [<!ENTITY ext SYSTEM \"file:///etc/passwd\">]><r>&ext;</r>"), 0);
        assertEquals("<r>&ext;</r>", s(DomCore.saveXml(B, dNoFlag, dNoFlag.documentElement(), 0, false)));
        assertEquals(List.of(), errors(stDefault));

        // LIBXML_NONET without custom loader blocks network DTD with code 1543
        LibxmlState stNonet = internal();
        XmlDoc dNonet = DomCore.loadXml(B, stNonet, b("<!DOCTYPE r SYSTEM \"http://example.com/ext.dtd\"><r/>"),
                XmlOptions.LIBXML_DTDLOAD | XmlOptions.LIBXML_NONET);
        assertNotNull(dNonet);
        assertEquals(List.of("2,1543,0,Attempt to load network entity http://example.com/ext.dtd,0"), errors(stNonet));

        // Custom ExternalEntityLoader resolves both external DTD subset and external general entity
        List<String> calls = new ArrayList<>();
        LibxmlState stCustom = internal();
        LibxmlCore.setExternalEntityLoader(stCustom, (LibxmlState.ExternalEntityLoader) (pub, sys, ctx) -> {
            calls.add(pub + "|" + sys + "|" + ctx.intSubName());
            if (sys.endsWith("ext.dtd")) {
                return new LibxmlState.ExternalEntity(
                        b("<!ENTITY fromdtd \"DTD_VAL\"><!ATTLIST r dtdid ID #IMPLIED defattr CDATA \"DEF\">"), sys);
            }
            if (sys.endsWith("ext.ent")) {
                return new LibxmlState.ExternalEntity(b("HELLO_EXT"), sys);
            }
            return null;
        });
        XmlDoc resolved = DomCore.loadXml(B, stCustom, b(xmlWithExt),
                XmlOptions.LIBXML_DTDLOAD | XmlOptions.LIBXML_NOENT);
        assertEquals("<r dtdid=\"i1\">DTD_VAL-HELLO_EXT</r>",
                s(DomCore.saveXml(B, resolved, resolved.documentElement(), 0, false)));
        assertSame(resolved.documentElement(), DomCore.getElementById(resolved, b("i1")));
        assertEquals("DEF", s(DomCore.getAttribute(resolved.documentElement(), b("defattr"))));
        assertEquals(List.of("null|http://example.com/ext.dtd|r", "null|/ext.ent|null"), calls);
        assertEquals(List.of(), errors(stCustom));

        // Resolver returning null reports PHP 8.5.13's exact diagnostic
        LibxmlCore.setExternalEntityLoader(stCustom, (LibxmlState.ExternalEntityLoader) (pub, sys, ctx) -> null);
        DomCore.loadXml(B, stCustom, b("<!DOCTYPE r SYSTEM \"http://example.com/a.dtd\"><r/>"),
                XmlOptions.LIBXML_DTDLOAD | XmlOptions.LIBXML_NONET);
        assertEquals(List.of("2,1,0,Failed to load external entity because the resolver function returned null,0"),
                errors(stCustom));
    }

    @Test
    void createElementSetNodeValueAndSimpleXmlAddChildDecodeEntitiesLikeXmlStringGetNodeList() {
        XmlDoc d = DomCore.loadXml(B, internal(), b("<!DOCTYPE r [<!ENTITY myent \"MYVAL\">]><r/>"), 0);
        LibxmlState st = internal();

        XmlNode dec = DomCore.createElement(d, st, b("item"), b("a &amp; b &lt;c&gt; &#65; &#x42;"));
        assertEquals("<item>a &amp; b &lt;c&gt; A B</item>", s(DomCore.saveXml(B, d, dec, 0, false)));
        assertEquals("a & b <c> A B", s(DomCore.textContent(dec)));
        assertEquals(List.of(), errors(st));

        XmlNode bare = DomCore.createElement(d, st, b("item"), b("bare & here"));
        assertEquals("<item/>", s(DomCore.saveXml(B, d, bare, 0, false)));
        assertEquals(List.of("2,1302,0,unterminated entity reference            here,0"), errors(st));

        st.clearErrors();
        XmlNode unterm = DomCore.createElement(d, st, b("item"), b("unterm &foo bar"));
        assertEquals("<item/>", s(DomCore.saveXml(B, d, unterm, 0, false)));
        assertEquals(List.of("2,1302,0,unterminated entity reference         foo bar,0"), errors(st));

        st.clearErrors();
        XmlNode withRefs = DomCore.createElement(d, st, b("item"), b("decl &myent; and &nope;"));
        assertEquals("<item>decl &myent; and &nope;</item>", s(DomCore.saveXml(B, d, withRefs, 0, false)));
        assertEquals("decl MYVAL and ", s(DomCore.textContent(withRefs)));
        assertEquals(List.of(), errors(st));

        // DOMNode::$nodeValue setter on ELEMENT also uses xmlStringGetNodeList
        XmlNode nv = DomCore.createElement(d, b("el"), null);
        DomCore.setNodeValue(nv, st, b("a &amp; b <c> &undef;"));
        assertEquals("<el>a &amp; b &lt;c&gt; &undef;</el>", s(DomCore.saveXml(B, d, nv, 0, false)));

        // SimpleXmlCore::addChild shares the exact same helper
        XmlNode sxe = SimpleXmlCore.loadString(B, st, b("<r/>"), 0);
        SimpleXmlCore.addChild(sxe, st, b("bad"), b("bare & here"), null);
        assertEquals(List.of("2,1302,0,unterminated entity reference            here,0"), errors(st));
        st.clearErrors();
        XmlNode okChild = SimpleXmlCore.addChild(sxe, st, b("ok"), b("x &amp; &#66;"), null);
        assertEquals("<ok>x &amp; B</ok>", s(SimpleXmlCore.asXml(B, okChild)));
    }

    @Test
    void parserAndSerializerBacklogItemsMatchPhp8513Oracle() {
        // Namespace declaration validation (200) & duplicate namespaced attributes (203) & NSCLEAN
        LibxmlState st = internal();
        XmlDoc emptyPfx = DomCore.loadXml(B, st, b("<a xmlns:p=\"\"/>"), 0);
        assertEquals("<?xml version=\"1.0\"?>\n<a/>\n", s(DomCore.saveXml(B, emptyPfx, null, 0, false)));
        assertEquals(List.of("2,200,14,xmlns:p: Empty XML namespace is not allowed,1"), errors(st));

        st.clearErrors();
        DomCore.loadXml(B, st, b("<a xmlns:xml=\"urn:wrong\"/>"), 0);
        assertEquals(List.of("2,200,25,xml namespace prefix mapped to wrong URI,1"), errors(st));

        st.clearErrors();
        XmlDoc validXmlNs = DomCore.loadXml(B, st, b("<a xmlns:xml=\"http://www.w3.org/XML/1998/namespace\"/>"), 0);
        assertEquals("<?xml version=\"1.0\"?>\n<a/>\n", s(DomCore.saveXml(B, validXmlNs, null, 0, false)));
        assertEquals(List.of(), errors(st));

        st.clearErrors();
        DomCore.loadXml(B, st, b("<a xmlns:xmlns=\"http://www.w3.org/2000/xmlns/\"/>"), 0);
        assertEquals(List.of("2,200,47,redefinition of the xmlns prefix is forbidden,1"), errors(st));

        st.clearErrors();
        DomCore.loadXml(B, st, b("<a xmlns=\"http://www.w3.org/XML/1998/namespace\"/>"), 0);
        assertEquals(List.of("2,200,48,xml namespace URI cannot be the default namespace,1"), errors(st));

        st.clearErrors();
        XmlDoc dupNsAttr = DomCore.loadXml(B, st, b("<a xmlns:p=\"urn:x\" xmlns:q=\"urn:x\" p:k=\"1\" q:k=\"2\"/>"), 0);
        assertNotNull(dupNsAttr);
        assertEquals(List.of("2,203,51,Namespaced Attribute k in 'urn:x' redefined,1"), errors(st));

        XmlDoc cleaned = DomCore.loadXml(B, internal(),
                b("<r xmlns:p=\"urn:p\" xmlns=\"urn:d\"><a xmlns:p=\"urn:p\" xmlns=\"urn:d\"><p:b/></a></r>"),
                XmlOptions.LIBXML_NSCLEAN);
        assertEquals("<?xml version=\"1.0\"?>\n<r xmlns:p=\"urn:p\" xmlns=\"urn:d\"><a><p:b/></a></r>\n",
                s(DomCore.saveXml(B, cleaned, null, 0, false)));

        // xml:space="preserve" with LIBXML_NOBLANKS
        XmlDoc space = DomCore.loadXml(B, internal(),
                b("<r><a xml:space=\"preserve\">  <b/>  </a><c>  <d/>  </c></r>"), XmlOptions.LIBXML_NOBLANKS);
        assertEquals("<?xml version=\"1.0\"?>\n<r><a xml:space=\"preserve\">  <b/>  </a><c><d/></c></r>\n",
                s(DomCore.saveXml(B, space, null, 0, false)));

        // Entity replacement text containing markup (kept as ENTITY_REF children vs expanded with LIBXML_NOENT)
        String markupEnt = "<!DOCTYPE r [<!ENTITY m \"<b>bold <i>it</i></b>\">]><r>x&m;y</r>";
        XmlDoc kept = DomCore.loadXml(B, internal(), b(markupEnt), 0);
        XmlNode refNode = DomCore.childNodes(kept.documentElement()).item(1);
        assertEquals(XmlNode.ENTITY_REF, refNode.type());
        assertEquals(1, DomCore.childNodes(refNode).length());
        assertEquals("xbold ity", s(DomCore.textContent(kept.documentElement())));
        assertEquals("<?xml version=\"1.0\"?>\n<!DOCTYPE r [\n<!ENTITY m \"<b>bold <i>it</i></b>\">\n]>\n<r>x&m;y</r>\n",
                s(DomCore.saveXml(B, kept, null, 0, false)));

        XmlDoc expanded = DomCore.loadXml(B, internal(), b(markupEnt), XmlOptions.LIBXML_NOENT);
        assertEquals("<r>x<b>bold <i>it</i></b>y</r>",
                s(DomCore.saveXml(B, expanded, expanded.documentElement(), 0, false)));

        // Parameter entities, canonical DTD re-serialization, and DTD default attributes (flags=0 vs LIBXML_DTDATTR)
        XmlDoc peDoc = DomCore.loadXml(B, internal(),
                b("<!DOCTYPE r [<!ENTITY % pe \"<!ENTITY ge 'PVAL'>\">%pe;]><r>&ge;</r>"), XmlOptions.LIBXML_NOENT);
        assertEquals("<?xml version=\"1.0\"?>\n<!DOCTYPE r [\n<!ENTITY % pe \"<!ENTITY ge 'PVAL'>\">\n<!ENTITY ge \"PVAL\">\n]>\n<r>PVAL</r>\n",
                s(DomCore.saveXml(B, peDoc, null, 0, false)));

        String complexDtd = "<!DOCTYPE r [\n<!ELEMENT   r   ( a | b )* >\n<!ATTLIST r   id ID #IMPLIED  k CDATA 'val'  m (x|y) \"x\" >\n<!ENTITY   ge   'hello \"world\"' >\n<!ENTITY   ge2  \"it's ok\" >\n<!NOTATION gif SYSTEM 'gif.exe'>\n]><r/>";
        XmlDoc dtd0 = DomCore.loadXml(B, internal(), b(complexDtd), 0);
        assertEquals("<?xml version=\"1.0\"?>\n<!DOCTYPE r [\n<!NOTATION gif SYSTEM \"gif.exe\" >\n<!ELEMENT r (a | b)*>\n<!ATTLIST r id ID #IMPLIED>\n<!ATTLIST r k CDATA \"val\">\n<!ATTLIST r m (x | y) \"x\">\n<!ENTITY ge 'hello \"world\"'>\n<!ENTITY ge2 \"it's ok\">\n]>\n<r/>\n",
                s(DomCore.saveXml(B, dtd0, null, 0, false)));
        assertEquals("val", s(DomCore.getAttribute(dtd0.documentElement(), b("k"))));
        assertTrue(DomCore.hasAttribute(dtd0.documentElement(), b("k")));
        assertEquals(0, DomCore.attributes(dtd0.documentElement()).length());

        XmlDoc dtdAttr = DomCore.loadXml(B, internal(), b("<!DOCTYPE r [<!ATTLIST r a CDATA \"v1\">]><r/>"),
                XmlOptions.LIBXML_DTDATTR);
        assertEquals("<r a=\"v1\"/>", s(DomCore.saveXml(B, dtdAttr, dtdAttr.documentElement(), 0, false)));

        // DOCTYPE error cascades
        st.clearErrors();
        assertNull(DomCore.loadXml(B, st, b("<!DOCTYPE>"), 0));
        assertEquals(List.of("3,68,10,xmlParseDocTypeDecl : no DOCTYPE name !,1",
                "3,4,11,Start tag expected, '<' not found,1"), errors(st));

        st.clearErrors();
        assertNull(DomCore.loadXml(B, st, b("<!DOCTYPE r [<!ENTITY>]>"), 0));
        assertEquals(List.of(
                "3,65,22,Space required after '<!ENTITY',1",
                "3,68,22,xmlParseEntityDecl: no name,1",
                "3,1,22,internal error: xmlParseInternalSubset: error detected in Markup declaration,1",
                "3,4,23,Start tag expected, '<' not found,1"), errors(st));
    }

    @Test
    void nonUtf8OutputEncodingsAndInvalidUtf8ScriptStringsMatchPhp8513() {
        // ISO-8859-1 encodes U+00E9 as raw 0xE9 and U+20AC as decimal &#8364;
        XmlDoc iso = DomCore.createDocument(b("1.0"), b("ISO-8859-1"));
        XmlNode ri = DomCore.appendChild(iso, DomCore.createElement(iso, b("r"), null));
        DomCore.setAttribute(ri, b("a"), b("\u00e9-\u20ac"));
        DomCore.appendChild(ri, DomCore.createTextNode(iso, b("\u00e9-\u20ac")));
        assertEquals("<?xml version=\"1.0\" encoding=\"ISO-8859-1\"?>\n<r a=\"\u00e9-&#8364;\">\u00e9-&#8364;</r>\n",
                latin(DomCore.saveXml(B, internal(), iso, null, 0)));

        // US-ASCII encodes supplementary U+1F600 as &#128512;
        XmlDoc ascii = DomCore.createDocument(b("1.0"), b("US-ASCII"));
        XmlNode ra = DomCore.appendChild(ascii, DomCore.createElement(ascii, b("r"), null));
        DomCore.setAttribute(ra, b("k"), b("hi-\u00e9-\uD83D\uDE00"));
        DomCore.appendChild(ra, DomCore.createTextNode(ascii, b("tx-\u00e9-\uD83D\uDE00")));
        assertEquals("<?xml version=\"1.0\" encoding=\"US-ASCII\"?>\n<r k=\"hi-&#233;-&#128512;\">tx-&#233;-&#128512;</r>\n",
                s(DomCore.saveXml(B, internal(), ascii, null, 0)));

        // US-ASCII input with 0xFF stops at byte 45 -> Premature end of data in tag r line 1
        LibxmlState stIn = internal();
        assertNull(DomCore.loadXml(B, stIn, raw("<?xml version=\"1.0\" encoding=\"US-ASCII\"?><r>\u00ff</r>"), 0));
        assertEquals(List.of("3,77,45,Premature end of data in tag r line 1,1"), errors(stIn));

        // Invalid UTF-8 from script: preserved byte-exact in nodeValue and UTF-8 output; code 1401 without encoding
        byte[] badBytes = new byte[] {'o', 'k', (byte) 0xFF, 'e', 'n', 'd'};
        XmlDoc utf8Bad = DomCore.createDocument(b("1.0"), b("UTF-8"));
        XmlNode ru = DomCore.appendChild(utf8Bad, DomCore.createElement(utf8Bad, b("r"), null));
        XmlNode tu = DomCore.appendChild(ru, DomCore.createTextNode(utf8Bad, badBytes));
        assertArrayEquals(badBytes, DomCore.nodeValue(tu));
        assertEquals(-1, DomCore.charDataLength(tu));
        LibxmlState stUtf8 = internal();
        byte[] outUtf8 = DomCore.saveXml(B, stUtf8, utf8Bad, null, 0);
        assertEquals("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<r>ok\u00ffend</r>\n", latin(outUtf8));
        assertEquals(List.of(), errors(stUtf8));

        XmlDoc noEncBad = DomCore.createDocument(null, null);
        XmlNode rn = DomCore.appendChild(noEncBad, DomCore.createElement(noEncBad, b("r"), null));
        DomCore.appendChild(rn, DomCore.createTextNode(noEncBad, badBytes));
        LibxmlState stNoEnc = internal();
        assertEquals("<?xml version=\"1.0\"?>\n<r></r>\n", s(DomCore.saveXml(B, stNoEnc, noEncBad, null, 0)));
        assertEquals(List.of("2,1401,0,invalid character value,0"), errors(stNoEnc));
    }

    @Test
    void wordPressAtomWorkflowRoundTripsByteExact() {
        XmlDoc wp = DomCore.createDocument(b("1.0"), b("UTF-8"));
        DomCore.setPreserveWhiteSpace(wp, false);
        DomCore.setFormatOutput(wp, true);
        wp = DomCore.loadXml(B, internal(), wp, b("<feed xmlns=\"http://www.w3.org/2005/Atom\" xmlns:dc=\"http://purl.org/dc/elements/1.1/\">\n"
                + "  <entry xml:id=\"post-42\">\n"
                + "    <title>Hello &amp; Welcome</title>\n"
                + "    <dc:creator>Ada</dc:creator>\n"
                + "  </entry>\n"
                + "</feed>"), 0);
        XmlNode entry = DomCore.getElementById(wp, b("post-42"));
        DomCore.appendChild(entry, DomCore.createElementNS(wp, internal(),
                b("http://purl.org/dc/elements/1.1/"), b("dc:subject"), b("PHP &amp; XML")));
        assertEquals("<?xml version=\"1.0\"?>\n"
                + "<feed xmlns=\"http://www.w3.org/2005/Atom\" xmlns:dc=\"http://purl.org/dc/elements/1.1/\">\n"
                + "  <entry xml:id=\"post-42\">\n"
                + "    <title>Hello &amp; Welcome</title>\n"
                + "    <dc:creator>Ada</dc:creator>\n"
                + "    <dc:subject>PHP &amp; XML</dc:subject>\n"
                + "  </entry>\n"
                + "</feed>\n", s(DomCore.saveXml(B, internal(), wp, null, 0)));
    }

    @Test
    void cloneShallowVsDeepAndImportAdoptUnsupportedNodeTypes() {
        XmlDoc d = DomCore.loadXml(B, internal(), b("<r k=\"1\"><a>hi</a></r>"), 0);
        XmlNode shallow = DomCore.cloneNode(d.documentElement(), false);
        XmlNode deep = DomCore.cloneNode(d.documentElement(), true);
        assertEquals("<r k=\"1\"/>", s(DomCore.saveXml(B, d, shallow, 0, false)));
        assertEquals("<r k=\"1\"><a>hi</a></r>", s(DomCore.saveXml(B, d, deep, 0, false)));

        XmlDoctype dt = DomCore.createDocumentType(b("x"), null, null);
        assertEquals(DomException.NOT_SUPPORTED_ERR,
                assertThrows(DomException.class, () -> DomCore.importNode(d, d, true)).code);
        assertEquals(DomException.NOT_SUPPORTED_ERR,
                assertThrows(DomException.class, () -> DomCore.importNode(d, dt, true)).code);
        assertEquals(DomException.NOT_SUPPORTED_ERR,
                assertThrows(DomException.class, () -> DomCore.adoptNode(d, d)).code);
        assertEquals(DomException.NOT_SUPPORTED_ERR,
                assertThrows(DomException.class, () -> DomCore.adoptNode(d, dt)).code);
    }

    @Test
    void selfInsertSelfReplaceAndNotFoundErrorsMatchPhp8513() {
        XmlDoc d = DomCore.loadXml(B, internal(), b("<r><a/><b/></r>"), 0);
        XmlNode r = d.documentElement();
        XmlNode a = r.firstChild();
        XmlNode bEl = r.lastChild();
        assertSame(a, DomCore.insertBefore(r, a, a));
        assertSame(bEl, DomCore.replaceChild(r, bEl, bEl));
        assertEquals("<r><a/><b/></r>", s(DomCore.saveXml(B, d, r, 0, false)));

        XmlNode unattached = DomCore.createElement(d, b("u"), null);
        assertEquals(DomException.NOT_FOUND_ERR,
                assertThrows(DomException.class, () -> DomCore.insertBefore(r, a, unattached)).code);
        assertEquals(DomException.NOT_FOUND_ERR,
                assertThrows(DomException.class, () -> DomCore.removeChild(r, unattached)).code);
        assertEquals(DomException.NOT_FOUND_ERR,
                assertThrows(DomException.class, () -> DomCore.replaceChild(r, a, unattached)).code);
    }

    @Test
    void entityReferenceLoopIsDetectedAndAbortsCleanly() {
        LibxmlState st = internal();
        assertNull(DomCore.loadXml(B, st,
                b("<!DOCTYPE r [<!ENTITY a \"&b;\"><!ENTITY b \"&a;\">]><r>&a;</r>"), XmlOptions.LIBXML_NOENT));
        assertFalse(st.getErrors().isEmpty());
        assertEquals(89, st.getErrors().get(0).code());
        assertTrue(st.getErrors().get(0).message().startsWith("Detected an entity reference loop"));
    }

    @Test
    void doctypeInternalSubsetAndEqualityMatchPhp8513() {
        String xml = "<!DOCTYPE r PUBLIC \"pub\" \"sys\" [<!ENTITY e \"v\"><!NOTATION n SYSTEM \"n.bin\">]><r/>";
        XmlDoc d1 = DomCore.loadXml(B, internal(), b(xml), 0);
        XmlDoc d2 = DomCore.loadXml(B, internal(), b(xml), 0);
        XmlDoc d3 = DomCore.loadXml(B, internal(), b("<!DOCTYPE r PUBLIC \"pub2\" \"sys\"><r/>"), 0);
        assertNotNull(d1.doctype().internalSubset());
        assertTrue(DomCore.isEqualNode(d1.doctype(), d2.doctype()));
        assertFalse(DomCore.isEqualNode(d1.doctype(), d3.doctype()));
    }

    @Test
    void copySubtreeRemapsAncestorNamespaceDeclarationsOnAttributesAndDescendants() {
        XmlDoc d = DomCore.loadXml(B, internal(),
                b("<outer xmlns:p=\"urn:p\"><mid p:attr=\"1\"><p:leaf p:k=\"2\"/></mid></outer>"), 0);
        XmlNode outerCopy = DomCore.cloneNode(d.documentElement(), true);
        XmlNamespace copiedDecl = outerCopy.namespaceDeclarations();
        assertNotNull(copiedDecl);
        XmlNode midCopy = outerCopy.firstChild();
        XmlNode leafCopy = midCopy.firstChild();
        assertSame(copiedDecl, midCopy.firstAttribute().namespace(), "attribute remapped to copied ancestor decl");
        assertSame(copiedDecl, leafCopy.namespace(), "descendant element remapped to copied ancestor decl");
        assertSame(copiedDecl, leafCopy.firstAttribute().namespace(), "descendant attribute remapped to copied decl");
    }
}
