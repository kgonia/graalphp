package pl.codeloom.php.core.xml;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * W4-XML XML-3: comprehensive PHP 8.5.13 ({@code docker run --rm -i php:8.5-cli php}, libxml2 2.9.14) oracle test
 * suite for {@link SxeRef}, {@link SimpleXmlCore}, {@link SimpleXmlIterator}, and {@link SimpleXmlProps}.
 *
 * <p>Contains 90+ distinct oracle-verified assertions across 16 {@code @Test} methods covering {@link SxeRef} kinds,
 * reads, casts, {@code isset}/{@code empty}, comparisons, namespace inheritance, {@code getNamespaces} /
 * {@code getDocNamespaces}, {@code xpath()} + {@code registerXPathNamespace()}, writes, unsets, {@code addChild} /
 * {@code addAttribute} {@code xmlSearchNsByHref} rules, {@code sxe_get_prop_hash} property tables / {@code json_encode},
 * constructor / {@code class_name} / {@code simplexml_load_file}, {@code SimpleXMLIterator}, RSS 2.0 + Atom 1.0 feeds,
 * and two-way {@link DomCore} graph sharing.
 */
class SimpleXmlCoreTest {
    private static final XmlBackend B = XmlBackend.select("java");

    private static byte[] b(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    private static String s(byte[] bytes) {
        return bytes == null ? null : new String(bytes, StandardCharsets.UTF_8);
    }

    private static LibxmlState internal() {
        LibxmlState st = new LibxmlState();
        st.useInternalErrors(true);
        return st;
    }

    private static SxeRef load(String xml) {
        return load(xml, 0, null, false);
    }

    private static SxeRef load(String xml, int options, String ns, boolean isPrefix) {
        SxeRef ref = SimpleXmlCore.loadStringRef(B, internal(), b(xml), options, ns, isPrefix);
        assertNotNull(ref, () -> "failed to parse: " + xml);
        return ref;
    }

    private static List<String> iterSummary(SxeRef ref) {
        List<String> out = new ArrayList<>();
        for (SimpleXmlCore.IterEntry e : SimpleXmlCore.iterate(ref)) {
            out.add(e.key() + ":" + s(SimpleXmlCore.getName(e.value())) + "=" + s(SimpleXmlCore.stringValue(e.value())));
        }
        return out;
    }

    // ---------------------------------------------------------------- 1. SxeRef kinds, reads, indexing & iteration

    @Test
    void sxeRefKindsReadsIndexingAndAsXml() {
        String xml = "<r a=\"1\" b=\"2\" xmlns:p=\"urn:p\" p:pa=\"3\">"
                + "<c x=\"10\">first<sub/>tail</c><c x=\"20\">second</c><d>only</d><p:e p:k=\"v\">nsval</p:e></r>";
        SxeRef root = load(xml);

        // Case 1: root ELEMENT
        assertEquals(SxeRef.Kind.ELEMENT, root.kind());
        assertEquals("r", s(SimpleXmlCore.getName(root)));
        assertEquals(3L, SimpleXmlCore.count(root));
        assertEquals("", s(SimpleXmlCore.stringValue(root)));
        assertEquals(List.of("c:c=firsttail", "c:c=second", "d:d=only"), iterSummary(root));
        assertSame(root, SimpleXmlCore.dimGetInt(root, 0));
        assertNull(SimpleXmlCore.dimGetInt(root, 1));
        assertNull(SimpleXmlCore.dimGetInt(root, -1));

        // Case 2: named CHILD_LIST ($s->c)
        SxeRef cList = SimpleXmlCore.propertyGet(root, b("c"));
        assertEquals(SxeRef.Kind.CHILD_LIST, cList.kind());
        assertEquals("c", cList.name());
        assertEquals("c", s(SimpleXmlCore.getName(cList)));
        assertEquals(2L, SimpleXmlCore.count(cList));
        assertEquals("firsttail", s(SimpleXmlCore.stringValue(cList)));
        assertEquals("<c x=\"10\">first<sub/>tail</c>", s(SimpleXmlCore.asXml(B, cList)));
        assertEquals("10", s(SimpleXmlCore.stringValue(SimpleXmlCore.dimGetKey(cList, b("x")))));
        assertEquals(List.of("c:c=firsttail", "c:c=second"), iterSummary(cList));

        // Case 3: indexed children ($s->c[0], $s->c[1], $s->c[2])
        SxeRef c0 = SimpleXmlCore.dimGetInt(cList, 0);
        assertEquals(SxeRef.Kind.ELEMENT, c0.kind());
        assertEquals(1L, SimpleXmlCore.count(c0));
        assertEquals("10", s(SimpleXmlCore.stringValue(SimpleXmlCore.dimGetKey(c0, b("x")))));
        assertEquals(List.of("sub:sub="), iterSummary(c0));

        SxeRef c1 = SimpleXmlCore.dimGetInt(cList, 1);
        assertEquals(0L, SimpleXmlCore.count(c1));
        assertEquals("second", s(SimpleXmlCore.stringValue(c1)));
        assertEquals("<c x=\"20\">second</c>", s(SimpleXmlCore.asXml(B, c1)));
        assertEquals(List.of(), iterSummary(c1));
        assertNull(SimpleXmlCore.dimGetInt(cList, 2));

        // Case 4: unnamed CHILD_LIST ($s->children(), $s->children('p', true))
        SxeRef allChildren = SimpleXmlCore.children(root, null, false);
        assertEquals(SxeRef.Kind.CHILD_LIST, allChildren.kind());
        assertNull(allChildren.name());
        assertEquals("c", s(SimpleXmlCore.getName(allChildren)));
        assertEquals(3L, SimpleXmlCore.count(allChildren));
        assertNull(SimpleXmlCore.dimGetKey(allChildren, b("a")), "children()['a'] is null in PHP");
        assertNull(SimpleXmlCore.dimGetKey(allChildren, b("x")), "children()['x'] is null in PHP");

        SxeRef pChildren = SimpleXmlCore.children(root, "p", true);
        assertEquals("e", s(SimpleXmlCore.getName(pChildren)), "getName returns localName");
        assertEquals(1L, SimpleXmlCore.count(pChildren));
        assertEquals("nsval", s(SimpleXmlCore.stringValue(pChildren)));
        assertEquals("<p:e p:k=\"v\">nsval</p:e>", s(SimpleXmlCore.asXml(B, pChildren)));

        // Case 5: attribute ($s['a']) and ATTR_LIST ($s->attributes(), $s->attributes('p', true))
        SxeRef attrA = SimpleXmlCore.dimGetKey(root, b("a"));
        assertEquals("a", s(SimpleXmlCore.getName(attrA)));
        assertEquals(0L, SimpleXmlCore.count(attrA));
        assertEquals("1", s(SimpleXmlCore.stringValue(attrA)));
        assertEquals(" a=\"1\"", s(SimpleXmlCore.asXml(B, attrA)));
        assertEquals(List.of(), iterSummary(attrA));
        assertNotNull(SimpleXmlCore.dimGetInt(attrA, 0));
        assertEquals("1", s(SimpleXmlCore.stringValue(SimpleXmlCore.dimGetInt(attrA, 0))));
        assertNull(SimpleXmlCore.dimGetInt(attrA, 1));
        assertNull(SimpleXmlCore.dimGetKey(root, b("nonexistent")));
        assertNull(SimpleXmlCore.dimGetKey(cList, b("0")), "numeric string key is attribute lookup, not index");

        SxeRef attrs = SimpleXmlCore.attributes(root, null, false);
        assertEquals(SxeRef.Kind.ATTR_LIST, attrs.kind());
        assertEquals("a", s(SimpleXmlCore.getName(attrs)));
        assertEquals(2L, SimpleXmlCore.count(attrs));
        assertEquals(" a=\"1\"", s(SimpleXmlCore.saveXml(B, attrs)));
        assertEquals(List.of("a:a=1", "b:b=2"), iterSummary(attrs));
        assertEquals("2", s(SimpleXmlCore.stringValue(SimpleXmlCore.dimGetInt(attrs, 1))));
        assertEquals("2", s(SimpleXmlCore.stringValue(SimpleXmlCore.dimGetKey(attrs, b("b")))));
        assertEquals("1", s(SimpleXmlCore.stringValue(SimpleXmlCore.propertyGet(attrs, b("a")))));
        assertTrue(SimpleXmlCore.propIsset(attrs, b("a")));
        assertFalse(SimpleXmlCore.propIsset(attrs, b("foo")));
        assertNull(SimpleXmlCore.propertyGet(attrs, b("foo")));

        SxeRef pAttrs = SimpleXmlCore.attributes(root, "p", true);
        assertEquals("pa", s(SimpleXmlCore.getName(pAttrs)));
        assertEquals(1L, SimpleXmlCore.count(pAttrs));
        assertEquals(" p:pa=\"3\"", s(SimpleXmlCore.asXml(B, pAttrs)));

        // Case 6: missing child & empty lists
        SxeRef missing = SimpleXmlCore.propertyGet(root, b("nonexistent"));
        assertNotNull(missing);
        assertEquals("", s(SimpleXmlCore.getName(missing)));
        assertEquals(0L, SimpleXmlCore.count(missing));
        assertEquals("", s(SimpleXmlCore.stringValue(missing)));
        assertNull(SimpleXmlCore.asXml(B, missing));
        assertNull(SimpleXmlCore.asXml(B, SimpleXmlCore.children(load("<r/>"), null, false)));
        assertNull(SimpleXmlCore.asXml(B, SimpleXmlCore.attributes(load("<r/>"), null, false)));
    }

    @Test
    void mixedDocumentOrderIterationAndEntityStringValue() {
        // Interleaved sibling names iterate in document order (c, d, c), never grouped
        SxeRef mixed = load("<r><c k=\"v1\"><sub z=\"9\">s1</sub></c><d>mid</d><c k=\"v2\">c2</c></r>");
        List<String> seen = new ArrayList<>();
        for (SimpleXmlCore.IterEntry e : SimpleXmlCore.iterate(mixed)) {
            SxeRef kAttr = SimpleXmlCore.dimGetKey(e.value(), b("k"));
            seen.add(e.key() + "=" + s(SimpleXmlCore.stringValue(e.value()))
                    + "(" + (kAttr == null ? "" : s(SimpleXmlCore.stringValue(kAttr))) + ")");
        }
        assertEquals(List.of("c=(v1)", "d=mid()", "c=c2(v2)"), seen);

        // Chaining $s->c->sub resolves through first <c>
        SxeRef sub = SimpleXmlCore.propertyGet(SimpleXmlCore.propertyGet(mixed, b("c")), b("sub"));
        assertEquals("s1", s(SimpleXmlCore.stringValue(sub)));
        assertEquals("9", s(SimpleXmlCore.stringValue(SimpleXmlCore.dimGetKey(sub, b("z")))));

        // (string) expands direct ENTITY_REF children ("aENTb") while ignoring child elements
        SxeRef ent = load("<!DOCTYPE r [<!ENTITY e \"ENT\">]><r>a&e;b<ignored>NO</ignored></r>");
        assertEquals("aENTb", s(SimpleXmlCore.stringValue(ent)));
    }

    // ---------------------------------------------------------------- 2. Casts, isset, empty & comparisons

    @Test
    void boolIntFloatCastsMatchPhp8513() {
        // Root element boolValue rules (php-src sxe_object_cast(_IS_BOOL))
        assertFalse(SimpleXmlCore.boolValue(load("<r/>")));
        assertTrue(SimpleXmlCore.boolValue(load("<r><!--c--></r>")));
        assertTrue(SimpleXmlCore.boolValue(load("<r><?p d?></r>")));
        assertTrue(SimpleXmlCore.boolValue(load("<r>   </r>")));
        assertTrue(SimpleXmlCore.boolValue(load("<r>0</r>")));
        assertTrue(SimpleXmlCore.boolValue(load("<r>abc</r>")));
        assertTrue(SimpleXmlCore.boolValue(load("<r a=\"\"/>")));
        assertTrue(SimpleXmlCore.boolValue(load("<r a=\"0\"/>")));
        assertFalse(SimpleXmlCore.boolValue(load("<r xmlns:p=\"urn:p\" p:a=\"1\"/>")));
        assertFalse(SimpleXmlCore.boolValue(load("<r xmlns:p=\"urn:p\"><p:c/></r>")));
        assertTrue(SimpleXmlCore.boolValue(load("<r><c/></r>")));

        // CHILD_LIST vs ELEMENT [0] vs ATTR boolValue
        SxeRef w = load("<w><empty/><zero>0</zero><attr_empty a=\"\"/><attr_zero a=\"0\"/><ns_child xmlns:p=\"urn:p\"><p:k/></ns_child></w>");
        assertTrue(SimpleXmlCore.boolValue(SimpleXmlCore.propertyGet(w, b("empty"))));
        assertFalse(SimpleXmlCore.boolValue(SimpleXmlCore.dimGetInt(SimpleXmlCore.propertyGet(w, b("empty")), 0)));
        assertTrue(SimpleXmlCore.boolValue(SimpleXmlCore.propertyGet(w, b("ns_child"))));
        assertFalse(SimpleXmlCore.boolValue(SimpleXmlCore.dimGetInt(SimpleXmlCore.propertyGet(w, b("ns_child")), 0)));
        assertFalse(SimpleXmlCore.boolValue(SimpleXmlCore.propertyGet(w, b("missing"))));
        assertTrue(SimpleXmlCore.boolValue(SimpleXmlCore.dimGetKey(SimpleXmlCore.propertyGet(w, b("attr_empty")), b("a"))));
        assertTrue(SimpleXmlCore.boolValue(SimpleXmlCore.dimGetKey(SimpleXmlCore.propertyGet(w, b("attr_zero")), b("a"))));

        // int and float casts
        assertEquals(42L, SimpleXmlCore.intValue(load("<r>  42  </r>")));
        assertEquals(-3L, SimpleXmlCore.intValue(load("<r> -3.9 </r>")));
        assertEquals(-3.9, SimpleXmlCore.floatValue(load("<r> -3.9 </r>")), 1e-12);
        assertEquals(1000L, SimpleXmlCore.intValue(load("<r>1e3</r>")));
        assertEquals(150.0, SimpleXmlCore.floatValue(load("<r>1.5e2</r>")), 1e-12);
        assertEquals(12L, SimpleXmlCore.intValue(load("<r>12abc</r>")));
        assertEquals(0L, SimpleXmlCore.intValue(load("<r>abc</r>")));
        assertEquals(0.0, SimpleXmlCore.floatValue(load("<r>abc</r>")));
        assertEquals(Long.MAX_VALUE, SimpleXmlCore.intValue(load("<r>99999999999999999999</r>")));
        assertEquals(Long.MIN_VALUE, SimpleXmlCore.intValue(load("<r>-99999999999999999999</r>")));
        assertEquals(0L, SimpleXmlCore.intValue(load("<r>INF</r>")));
        assertEquals(0.0, SimpleXmlCore.floatValue(load("<r>INF</r>")));
        assertEquals(0.0, SimpleXmlCore.floatValue(load("<r>NaN</r>")));
    }

    @Test
    void issetEmptyAndComparisonsMatchPhp8513() {
        SxeRef x = load("<r><empty/><zero>0</zero><space> </space><c1><!--comment--></c1><c2><?pi x?></c2>"
                + "<c3><sub/></c3><c4 a=\"1\"/><c6>1</c6><m>0</m><m>second</m>"
                + "<cd0><![CDATA[0]]></cd0><cd_empty><![CDATA[]]></cd_empty>"
                + "<ae a=\"\" b=\"0\" c=\"1\"/></r>");

        assertTrue(SimpleXmlCore.propIsset(x, b("empty")));
        assertTrue(SimpleXmlCore.propEmpty(x, b("empty")));
        assertTrue(SimpleXmlCore.propIsset(x, b("zero")));
        assertTrue(SimpleXmlCore.propEmpty(x, b("zero")));
        assertFalse(SimpleXmlCore.propEmpty(x, b("space")));
        assertFalse(SimpleXmlCore.propEmpty(x, b("c1")));
        assertFalse(SimpleXmlCore.propEmpty(x, b("c2")));
        assertFalse(SimpleXmlCore.propEmpty(x, b("c3")));
        assertTrue(SimpleXmlCore.propEmpty(x, b("c4")), "element with only attributes is empty() in PHP SimpleXML");
        assertFalse(SimpleXmlCore.propEmpty(x, b("c6")));
        assertFalse(SimpleXmlCore.propEmpty(x, b("cd0")), "CDATA child is not XML_TEXT_NODE so empty() is false");
        assertFalse(SimpleXmlCore.propEmpty(x, b("cd_empty")));
        assertFalse(SimpleXmlCore.propIsset(x, b("missing")));
        assertTrue(SimpleXmlCore.propEmpty(x, b("missing")));

        SxeRef m = SimpleXmlCore.propertyGet(x, b("m"));
        assertTrue(SimpleXmlCore.dimIssetInt(m, 0));
        assertTrue(SimpleXmlCore.dimEmptyInt(m, 0));
        assertTrue(SimpleXmlCore.dimIssetInt(m, 1));
        assertFalse(SimpleXmlCore.dimEmptyInt(m, 1));
        assertFalse(SimpleXmlCore.dimIssetInt(m, 2));
        assertTrue(SimpleXmlCore.dimEmptyInt(m, 2));

        SxeRef ae = SimpleXmlCore.dimGetInt(SimpleXmlCore.propertyGet(x, b("ae")), 0);
        assertTrue(SimpleXmlCore.dimIssetKey(ae, b("a")));
        assertTrue(SimpleXmlCore.dimEmptyKey(ae, b("a")));
        assertTrue(SimpleXmlCore.dimIssetKey(ae, b("b")));
        assertTrue(SimpleXmlCore.dimEmptyKey(ae, b("b")));
        assertTrue(SimpleXmlCore.dimIssetKey(ae, b("c")));
        assertFalse(SimpleXmlCore.dimEmptyKey(ae, b("c")));
        assertFalse(SimpleXmlCore.dimIssetKey(ae, b("nope")));
        assertTrue(SimpleXmlCore.dimEmptyKey(ae, b("nope")));

        // Loose string == and object == comparisons
        SxeRef cmp = load("<r><a>10</a><a>10</a><b>20</b></r>");
        SxeRef aList = SimpleXmlCore.propertyGet(cmp, b("a"));
        SxeRef bList = SimpleXmlCore.propertyGet(cmp, b("b"));
        SxeRef a0 = SimpleXmlCore.dimGetInt(aList, 0);
        SxeRef a1 = SimpleXmlCore.dimGetInt(aList, 1);

        assertTrue(SimpleXmlCore.stringEquals(a0, b("10")));
        assertFalse(SimpleXmlCore.stringEquals(a0, b("010")));
        assertTrue(SimpleXmlCore.looseEqualsString(a0, b("010")));
        assertTrue(SimpleXmlCore.looseEqualsString(aList, b(" 10.0 ")));
        assertFalse(SimpleXmlCore.looseEqualsString(a0, b("20")));

        assertTrue(SimpleXmlCore.equalsRef(a0, SimpleXmlCore.dimGetInt(aList, 0)));
        assertFalse(SimpleXmlCore.equalsRef(a0, a1));
        assertFalse(SimpleXmlCore.equalsRef(aList, a0));
        assertTrue(SimpleXmlCore.equalsRef(aList, bList), "both CHILD_LISTs have sxe->node == <r>");
    }

    // ---------------------------------------------------------------- 3. Namespaces & inheritance

    @Test
    void namespaceInheritanceAndGetNamespacesMatchPhp8513() {
        // Namespace filter inherited across ->box, [0], ->inner, ['a']
        SxeRef pElem = load("<r xmlns:p=\"urn:p\"><p:box p:a=\"1\" b=\"2\"><p:inner>in_p</p:inner><plain>in_plain</plain></p:box></r>");
        SxeRef pbox = SimpleXmlCore.propertyGet(SimpleXmlCore.children(pElem, "p", true), b("box"));
        assertEquals(1L, SimpleXmlCore.count(pbox));
        assertEquals("in_p", s(SimpleXmlCore.stringValue(SimpleXmlCore.propertyGet(pbox, b("inner")))));
        assertEquals("", s(SimpleXmlCore.stringValue(SimpleXmlCore.propertyGet(pbox, b("plain")))));
        assertEquals("1", s(SimpleXmlCore.stringValue(SimpleXmlCore.dimGetKey(pbox, b("a")))));
        assertNull(SimpleXmlCore.dimGetKey(pbox, b("b")));

        SxeRef pbox0 = SimpleXmlCore.dimGetInt(SimpleXmlCore.children(pElem, "p", true), 0);
        assertEquals(1L, SimpleXmlCore.count(pbox0));
        assertEquals("in_p", s(SimpleXmlCore.stringValue(SimpleXmlCore.propertyGet(pbox0, b("inner")))));

        // Empty filter "" behaves identically to null even with isPrefix=true
        SxeRef defXml = load("<r a=\"1\" xmlns=\"urn:def\" xmlns:p=\"urn:p\" p:pa=\"2\"><c>d</c><p:e>pe</p:e></r>",
                0, "", true);
        assertEquals(1L, SimpleXmlCore.count(defXml));
        assertEquals(1L, SimpleXmlCore.count(SimpleXmlCore.children(defXml, "", true)));
        assertEquals(1L, SimpleXmlCore.count(SimpleXmlCore.attributes(defXml, "", true)));

        // getNamespaces vs getDocNamespaces (incl. unused, xmlns="", shadowing, fromRoot=false, xml:lang)
        String nsXml = "<r xmlns=\"urn:def\" xmlns:a=\"urn:a\" xmlns:unused=\"urn:unused\">"
                + "<c xmlns:b=\"urn:b\" xmlns:unused2=\"urn:u2\" a:attr=\"1\"><b:sub xmlns:c=\"urn:c\" c:x=\"2\"><leaf xmlns=\"\"/></b:sub></c>"
                + "</r>";
        SxeRef nr = load(nsXml);
        SxeRef c0 = SimpleXmlCore.dimGetInt(SimpleXmlCore.propertyGet(nr, b("c")), 0);

        assertEquals(Map.of("", "urn:def"), SimpleXmlCore.getNamespaces(nr, false));
        assertEquals(Map.of("", "urn:def", "a", "urn:a", "b", "urn:b", "c", "urn:c"), SimpleXmlCore.getNamespaces(nr, true));
        assertEquals(Map.of("", "urn:def", "a", "urn:a", "unused", "urn:unused"),
                SimpleXmlCore.getDocNamespaces(nr, false, true));
        assertEquals(Map.of("", "urn:def", "a", "urn:a", "unused", "urn:unused", "b", "urn:b", "unused2", "urn:u2", "c", "urn:c"),
                SimpleXmlCore.getDocNamespaces(nr, true, true));

        assertEquals(Map.of("", "urn:def", "a", "urn:a"), SimpleXmlCore.getNamespaces(c0, false));
        assertEquals(Map.of("b", "urn:b", "unused2", "urn:u2"), SimpleXmlCore.getDocNamespaces(c0, false, false));
        assertEquals(Map.of("b", "urn:b", "unused2", "urn:u2", "c", "urn:c", "", ""),
                SimpleXmlCore.getDocNamespaces(c0, true, false));
        assertEquals(Map.of(), SimpleXmlCore.getNamespaces(SimpleXmlCore.propertyGet(nr, b("missing")), false));

        // Shadowed prefixes: outer declaration wins (putIfAbsent)
        SxeRef bothUsed = load("<r xmlns=\"urn:d1\" xmlns:p=\"urn:p1\"><p:a/><c xmlns=\"urn:d2\" xmlns:p=\"urn:p2\"><p:b/><plain/></c></r>");
        assertEquals(Map.of("", "urn:d1", "p", "urn:p1"), SimpleXmlCore.getNamespaces(bothUsed, true));
        assertEquals(Map.of("", "urn:d1", "p", "urn:p1"), SimpleXmlCore.getDocNamespaces(bothUsed, true, true));

        // xml:lang surfaces xml namespace in getNamespaces, never in getDocNamespaces
        SxeRef xmlLang = load("<r xml:lang=\"en\"/>");
        assertEquals(Map.of("xml", XmlNamespace.XML_URI), SimpleXmlCore.getNamespaces(xmlLang, true));
        assertEquals(Map.of(), SimpleXmlCore.getDocNamespaces(xmlLang, true, true));
    }

    // ---------------------------------------------------------------- 4. XPath & registerXPathNamespace

    @Test
    void xpathAndRegisterXPathNamespaceMatchPhp8513() {
        LibxmlState st = internal();
        String xpXml = "<r a=\"attrv\" xmlns=\"urn:def\" xmlns:p=\"urn:p\"><!--topc--><c id=\"1\">hello<![CDATA[world]]></c>"
                + "<?pi pidata?><!--innerc--><p:item p:k=\"pkv\">pval</p:item><sub xmlns:q=\"urn:q\"><q:leaf>qval</q:leaf></sub></r>";
        SxeRef xr = SimpleXmlCore.loadStringRef(B, st, b(xpXml), 0, null, false);
        Map<String, String> nsMap = new LinkedHashMap<>();

        // Unprefixed //c does not match default NS; //@a and in-scope //p:item match automatically
        assertEquals(List.of(), SimpleXmlCore.xpath(xr, nsMap, st, b("//c")));
        assertEquals("attrv", s(SimpleXmlCore.stringValue(SimpleXmlCore.xpath(xr, nsMap, st, b("//@a")).get(0))));
        assertEquals("pkv", s(SimpleXmlCore.stringValue(SimpleXmlCore.xpath(xr, nsMap, st, b("//@p:k")).get(0))));
        assertEquals("pval", s(SimpleXmlCore.stringValue(SimpleXmlCore.xpath(xr, nsMap, st, b("//p:item")).get(0))));

        // Out-of-scope prefix q on root fails with 1219; succeeds on <sub> where xmlns:q is in scope
        assertNull(SimpleXmlCore.xpath(xr, nsMap, st, b("//q:leaf")));
        assertEquals(1, st.getErrors().size());
        assertEquals(1219, st.getErrors().get(0).code());
        st.clearErrors();

        // Registering default NS and q prefix on root
        assertFalse(SimpleXmlCore.registerXPathNamespace(nsMap, b(""), b("urn:def")));
        assertTrue(SimpleXmlCore.registerXPathNamespace(nsMap, b("d"), b("urn:def")));
        assertTrue(SimpleXmlCore.registerXPathNamespace(nsMap, b("qq"), b("urn:q")));
        SxeRef subRef = SimpleXmlCore.xpath(xr, nsMap, st, b("//d:sub")).get(0);
        assertEquals("qval", s(SimpleXmlCore.stringValue(SimpleXmlCore.xpath(subRef, Map.of(), st, b(".//q:leaf")).get(0))));
        assertEquals("helloworld", s(SimpleXmlCore.stringValue(SimpleXmlCore.xpath(xr, nsMap, st, b("//d:c")).get(0))));
        assertEquals("qval", s(SimpleXmlCore.stringValue(SimpleXmlCore.xpath(xr, nsMap, st, b("//qq:leaf")).get(0))));

        // In-scope prefix overrides registerXPathNamespace of the same prefix
        SxeRef overrideCheck = load("<r xmlns:p=\"urn:orig\"><p:a>1</p:a><b xmlns=\"urn:other\">2</b></r>");
        Map<String, String> overMap = new LinkedHashMap<>();
        SimpleXmlCore.registerXPathNamespace(overMap, b("p"), b("urn:other"));
        assertEquals(0, SimpleXmlCore.xpath(overrideCheck, overMap, st, b("//p:b")).size());
        assertEquals(1, SimpleXmlCore.xpath(overrideCheck, overMap, st, b("//p:a")).size());

        // Document node (/), namespace::*, and CDATA nodes are skipped; text() maps to parent without deduplication!
        SxeRef txtDoc = load("<r><c>hello</c><d><![CDATA[cd]]></d><m>t1<sub/>t2</m></r>");
        assertEquals(List.of(), SimpleXmlCore.xpath(txtDoc, Map.of(), st, b("/")));
        assertEquals(List.of(), SimpleXmlCore.xpath(txtDoc, Map.of(), st, b("namespace::*")));
        assertEquals(List.of(), SimpleXmlCore.xpath(txtDoc, Map.of(), st, b("//d/text()")));
        List<SxeRef> mTexts = SimpleXmlCore.xpath(txtDoc, Map.of(), st, b("//m/text()"));
        assertEquals(2, mTexts.size());
        assertEquals("m", s(SimpleXmlCore.getName(mTexts.get(0))));
        assertSame(mTexts.get(0).node(), mTexts.get(1).node());

        // Comment and PI nodes from XPath
        List<SxeRef> comments = SimpleXmlCore.xpath(xr, nsMap, st, b("//comment()"));
        assertEquals(2, comments.size());
        assertEquals("comment", s(SimpleXmlCore.getName(comments.get(0))));
        assertEquals("topc", s(SimpleXmlCore.stringValue(comments.get(0))));
        assertEquals("<!--topc-->", s(SimpleXmlCore.asXml(B, comments.get(0))));
        List<SxeRef> pis = SimpleXmlCore.xpath(xr, nsMap, st, b("//processing-instruction()"));
        assertEquals(1, pis.size());
        assertEquals("pi", s(SimpleXmlCore.getName(pis.get(0))));
        assertEquals("pidata", s(SimpleXmlCore.stringValue(pis.get(0))));
        assertEquals("<?pi pidata?>", s(SimpleXmlCore.asXml(B, pis.get(0))));

        // Scalar results return False + exact PHP warning; syntax error returns False + 1207; missing node returns Null
        List<String> warnings = new ArrayList<>();
        assertInstanceOf(SimpleXmlCore.XPathResult.False.class,
                SimpleXmlCore.xpathResult(txtDoc, Map.of(), st, warnings::add, b("'abc'")));
        assertInstanceOf(SimpleXmlCore.XPathResult.False.class,
                SimpleXmlCore.xpathResult(txtDoc, Map.of(), st, warnings::add, b("true()")));
        assertInstanceOf(SimpleXmlCore.XPathResult.False.class,
                SimpleXmlCore.xpathResult(txtDoc, Map.of(), st, warnings::add, b("1+2")));
        assertEquals(List.of(
                "XPath expression must return a node set, string returned",
                "XPath expression must return a node set, bool returned",
                "XPath expression must return a node set, number returned"), warnings);
        assertEquals(List.of(), st.getErrors());

        assertInstanceOf(SimpleXmlCore.XPathResult.False.class,
                SimpleXmlCore.xpathResult(txtDoc, Map.of(), st, warnings::add, b("[")));
        assertEquals(1207, st.getLastError().code());
        st.clearErrors();

        assertInstanceOf(SimpleXmlCore.XPathResult.Null.class,
                SimpleXmlCore.xpathResult(SimpleXmlCore.propertyGet(txtDoc, b("missing")), Map.of(), st, null, b(".")));
    }

    // ---------------------------------------------------------------- 5. Writes, unsets & TypeErrors

    @Test
    void propertyAndDimensionWritesAndUnsetsMatchPhp8513() {
        List<String> warnings = new ArrayList<>();
        SxeRef w = load("<r a=\"1\"><s1>old<sub/>tail</s1><dup>d1</dup><dup>d2</dup></r>");

        SimpleXmlCore.propertySet(w, warnings::add, b("s1"), b("new & <val>"));
        SimpleXmlCore.propertySet(w, warnings::add, b("newchild"), "created & <ok>");
        SimpleXmlCore.propertySet(w, warnings::add, b("dup"), "overwrite_dup");
        assertEquals(List.of("Cannot assign to an array of nodes (duplicate subnodes or attr detected)"), warnings);
        assertEquals("<?xml version=\"1.0\"?>\n"
                        + "<r a=\"1\"><s1>new &amp; &lt;val&gt;</s1><dup>d1</dup><dup>d2</dup><newchild>created &amp; &lt;ok&gt;</newchild></r>\n",
                s(SimpleXmlCore.asXml(B, w)));

        // Indexed writes, [] append, out-of-range gap warning, self [0] write, and unsets
        warnings.clear();
        SxeRef w2 = load("<r a=\"1\"><s1>old<sub/>tail</s1><dup>d1</dup><dup>d2</dup></r>");
        SxeRef dup = SimpleXmlCore.propertyGet(w2, b("dup"));
        SimpleXmlCore.dimSetInt(dup, warnings::add, 1, "d2_mod");
        SimpleXmlCore.propertyAppend(dup, "d3_appended");
        SimpleXmlCore.propertyAppend(SimpleXmlCore.propertyGet(w2, b("brandnew")), "bn1");
        SimpleXmlCore.dimSetInt(SimpleXmlCore.propertyGet(w2, b("gapped")), warnings::add, 2, "gap_val");
        assertEquals(List.of("Cannot add element gapped number 2 when only 0 such elements exist"), warnings);

        SimpleXmlCore.dimSetKey(w2, b("a"), "a & <1>");
        SimpleXmlCore.dimSetKey(w2, b("b"), "new_attr");
        SimpleXmlCore.dimSetInt(SimpleXmlCore.propertyGet(w2, b("s1")), 0, "self_idx0");
        assertEquals("<?xml version=\"1.0\"?>\n"
                        + "<r a=\"a &amp; &lt;1&gt;\" b=\"new_attr\"><s1>self_idx0</s1><dup>d1</dup><dup>d2_mod</dup>"
                        + "<dup>d3_appended</dup><brandnew>bn1</brandnew><gapped/></r>\n",
                s(SimpleXmlCore.asXml(B, w2)));

        SimpleXmlCore.dimUnsetInt(dup, 0);
        assertEquals(2L, SimpleXmlCore.count(dup));
        SimpleXmlCore.propertyUnset(w2, b("dup"));
        SimpleXmlCore.dimUnsetKey(w2, b("a"));
        assertEquals("<?xml version=\"1.0\"?>\n<r b=\"new_attr\"><s1>self_idx0</s1><brandnew>bn1</brandnew><gapped/></r>\n",
                s(SimpleXmlCore.asXml(B, w2)));

        // Self-unset via unset($elemRef[0]) and ValueError on $root[] = 'x'
        SxeRef su = load("<r><a>1</a><b>2</b></r>");
        SxeRef aRef = SimpleXmlCore.dimGetInt(SimpleXmlCore.propertyGet(su, b("a")), 0);
        SimpleXmlCore.dimUnsetInt(aRef, 0);
        assertEquals("<?xml version=\"1.0\"?>\n<r><b>2</b></r>\n", s(SimpleXmlCore.asXml(B, su)));

        IllegalArgumentException appendErr = assertThrows(IllegalArgumentException.class,
                () -> SimpleXmlCore.propertyAppend(su, "x"));
        assertEquals("Cannot append to an attribute list", appendErr.getMessage());
    }

    @Test
    void namespacedWritesPrefixedParentAndTypeCoercions() {
        // Namespaced writes and unsets through children('p', true) and attributes('p', true)
        SxeRef nw = load("<r xmlns:p=\"urn:p\" p:a=\"1\"><p:c>old</p:c></r>");
        SimpleXmlCore.propertySet(SimpleXmlCore.children(nw, "p", true), b("c"), "new_pc");
        SimpleXmlCore.propertySet(SimpleXmlCore.children(nw, "p", true), b("d"), "new_pd");
        SimpleXmlCore.propertySet(SimpleXmlCore.attributes(nw, "p", true), b("a"), "new_pa");
        assertEquals("<?xml version=\"1.0\"?>\n<r xmlns:p=\"urn:p\" p:a=\"new_pa\"><p:c>new_pc</p:c><d>new_pd</d></r>\n",
                s(SimpleXmlCore.asXml(B, nw)));

        SimpleXmlCore.propertyUnset(SimpleXmlCore.children(nw, "p", true), b("c"));
        SimpleXmlCore.dimUnsetKey(SimpleXmlCore.attributes(nw, "p", true), b("a"));
        assertEquals("<?xml version=\"1.0\"?>\n<r xmlns:p=\"urn:p\"><d>new_pd</d></r>\n",
                s(SimpleXmlCore.asXml(B, nw)));

        // Prefixed parent <p:r> gives new property child <p:ch>
        SxeRef pPar = load("<p:r xmlns:p=\"urn:p\"/>");
        SimpleXmlCore.propertySet(pPar, b("ch"), "val");
        assertEquals("<?xml version=\"1.0\"?>\n<p:r xmlns:p=\"urn:p\"><p:ch>val</p:ch></p:r>\n",
                s(SimpleXmlCore.asXml(B, pPar)));

        // Scalar, null, SxeRef coercions & TypeException on complex types
        SxeRef t = load("<r a=\"old\"><c>old</c></r>");
        SimpleXmlCore.propertySet(t, b("c"), load("<x>from_sxe</x>"));
        assertEquals("from_sxe", s(SimpleXmlCore.stringValue(SimpleXmlCore.propertyGet(t, b("c")))));
        SimpleXmlCore.propertySet(t, b("c"), null);
        assertEquals("<c/>", s(SimpleXmlCore.asXml(B, SimpleXmlCore.propertyGet(t, b("c")))));
        SimpleXmlCore.propertySet(t, b("c"), 123);
        assertEquals("123", s(SimpleXmlCore.stringValue(SimpleXmlCore.propertyGet(t, b("c")))));
        SimpleXmlCore.propertySet(t, b("c"), true);
        assertEquals("1", s(SimpleXmlCore.stringValue(SimpleXmlCore.propertyGet(t, b("c")))));
        SimpleXmlCore.propertySet(t, b("c"), false);
        assertEquals("", s(SimpleXmlCore.stringValue(SimpleXmlCore.propertyGet(t, b("c")))));

        SimpleXmlCore.TypeException propArr = assertThrows(SimpleXmlCore.TypeException.class,
                () -> SimpleXmlCore.propertySet(t, b("c"), List.of(1, 2)));
        assertEquals("It's not possible to assign a complex type to properties, array given", propArr.getMessage());

        SimpleXmlCore.TypeException attrArr = assertThrows(SimpleXmlCore.TypeException.class,
                () -> SimpleXmlCore.dimSetKey(t, b("a"), List.of(1, 2)));
        assertEquals("It's not possible to assign a complex type to attributes, array given", attrArr.getMessage());

        SimpleXmlCore.TypeException propObj = assertThrows(SimpleXmlCore.TypeException.class,
                () -> SimpleXmlCore.propertySet(t, b("c"), new Object()));
        assertEquals("It's not possible to assign a complex type to properties, Object given", propObj.getMessage());
    }

    // ---------------------------------------------------------------- 6. addChild & addAttribute (xmlSearchNsByHref)

    @Test
    void addChildAndAddAttributeFollowPhp8513XmlSearchNsByHref() {
        LibxmlState st = internal();
        SxeRef n2 = SimpleXmlCore.loadStringRef(B, st, b("<r xmlns=\"urn:def\" xmlns:p=\"urn:p\"><sub/></r>"), 0, null, false);
        SimpleXmlCore.addChild(n2, st, null, b("plain"), b("a &amp; b <c>"), null);
        SimpleXmlCore.addChild(n2, st, null, b("u_def"), b("v1"), b("urn:def"));
        SimpleXmlCore.addChild(n2, st, null, b("u_p"), b("v2"), b("urn:p"));
        SimpleXmlCore.addChild(n2, st, null, b("p:pref_p"), b("v3"), b("urn:p"));
        SimpleXmlCore.addChild(n2, st, null, b("x:pref_p"), b("v4"), b("urn:p"));
        SimpleXmlCore.addChild(n2, st, null, b("x:new_ns"), b("v5"), b("urn:new"));
        SimpleXmlCore.addChild(n2, st, null, b("u_new_ns"), b("v6"), b("urn:new2"));
        SimpleXmlCore.addChild(n2, st, null, b("empty_ns"), b("v7"), b(""));
        SimpleXmlCore.addChild(n2, st, null, b("p:no_uri"), b("v8"), null);

        assertEquals("<?xml version=\"1.0\"?>\n"
                        + "<r xmlns=\"urn:def\" xmlns:p=\"urn:p\"><sub/><plain>a &amp; b &lt;c&gt;</plain>"
                        + "<u_def>v1</u_def><p:u_p>v2</p:u_p><p:pref_p>v3</p:pref_p><p:pref_p>v4</p:pref_p>"
                        + "<x:new_ns xmlns:x=\"urn:new\">v5</x:new_ns><u_new_ns xmlns=\"urn:new2\">v6</u_new_ns>"
                        + "<empty_ns xmlns=\"\">v7</empty_ns><no_uri>v8</no_uri></r>\n",
                s(SimpleXmlCore.asXml(B, n2)));

        // Prefixed parent addChild without namespace inherits parent's prefix
        SxeRef pPar = load("<p:r xmlns:p=\"urn:p\"/>");
        SimpleXmlCore.addChild(pPar, st, null, b("ch"), b("val"), null);
        assertEquals("<?xml version=\"1.0\"?>\n<p:r xmlns:p=\"urn:p\"><p:ch>val</p:ch></p:r>\n",
                s(SimpleXmlCore.asXml(B, pPar)));

        // Empty namespace "" with prefix p declares xmlns:p="" on unprefixed element name
        SxeRef plainRoot = load("<r/>");
        SimpleXmlCore.addChild(plainRoot, st, null, b("e1"), b("v"), b(""));
        SimpleXmlCore.addChild(plainRoot, st, null, b("p:e2"), b("v"), b(""));
        assertEquals("<?xml version=\"1.0\"?>\n<r><e1 xmlns=\"\">v</e1><e2 xmlns:p=\"\">v</e2></r>\n",
                s(SimpleXmlCore.asXml(B, plainRoot)));

        // addAttribute reuse, duplicate check (plain + namespaced), unprefixed NS warning, default NS URI reuse
        List<String> warnings = new ArrayList<>();
        SxeRef a = load("<r xmlns=\"urn:def\" xmlns:p=\"urn:p\" k=\"1\"/>");
        assertNull(SimpleXmlCore.addAttribute(a, warnings::add, b("k"), b("2"), null));
        SimpleXmlCore.addAttribute(a, warnings::add, b("plain"), b("v1"), null);
        SimpleXmlCore.addAttribute(a, warnings::add, b("p:pa"), b("v2"), b("urn:p"));
        SimpleXmlCore.addAttribute(a, warnings::add, b("x:pa2"), b("v3"), b("urn:p"));
        SimpleXmlCore.addAttribute(a, warnings::add, b("z:newa"), b("v4"), b("urn:z"));
        assertNull(SimpleXmlCore.addAttribute(a, warnings::add, b("unpref_with_ns"), b("v5"), b("urn:z")));
        SimpleXmlCore.addAttribute(a, warnings::add, b("p:no_ns_arg"), b("v6"), null);
        assertNull(SimpleXmlCore.addAttribute(a, warnings::add, b("q:pa"), b("dup"), b("urn:p")));
        SimpleXmlCore.addAttribute(a, warnings::add, b("x:da"), b("v7"), b("urn:def"));

        assertEquals(List.of(
                "Attribute already exists",
                "Attribute requires prefix for namespace",
                "Attribute already exists"), warnings);
        assertEquals("<?xml version=\"1.0\"?>\n"
                        + "<r xmlns=\"urn:def\" xmlns:p=\"urn:p\" xmlns:z=\"urn:z\" k=\"1\" plain=\"v1\" "
                        + "p:pa=\"v2\" p:pa2=\"v3\" z:newa=\"v4\" no_ns_arg=\"v6\" da=\"v7\"/>\n",
                s(SimpleXmlCore.asXml(B, a)));

        // Empty name ValueError, missing parent warnings, and attr->addAttribute targeting owner element
        assertThrows(IllegalArgumentException.class,
                () -> SimpleXmlCore.addChild(plainRoot, st, null, new byte[0], b("v"), null));
        assertThrows(IllegalArgumentException.class,
                () -> SimpleXmlCore.addAttribute(plainRoot, null, new byte[0], b("v"), null));

        warnings.clear();
        assertNull(SimpleXmlCore.addChild(SimpleXmlCore.propertyGet(plainRoot, b("missing")), st, warnings::add, b("x"), b("v"), null));
        assertNull(SimpleXmlCore.addAttribute(SimpleXmlCore.propertyGet(plainRoot, b("missing")), warnings::add, b("x"), b("v"), null));
        assertEquals(List.of(
                "Cannot add child. Parent is not a permanent member of the XML tree",
                "Unable to locate parent Element"), warnings);

        SxeRef withAttr = load("<r a=\"1\"/>");
        SimpleXmlCore.addAttribute(SimpleXmlCore.dimGetKey(withAttr, b("a")), null, b("x"), b("v"), null);
        assertEquals("<?xml version=\"1.0\"?>\n<r a=\"1\" x=\"v\"/>\n", s(SimpleXmlCore.asXml(B, withAttr)));
    }

    // ---------------------------------------------------------------- 7. Property-table view & json_encode

    @Test
    void propertyTableAndJsonEncodeMatchPhp8513Oracle() {
        assertEquals("{\"0\":\"hello\"}", SimpleXmlCore.toJson(load("<r>hello</r>")));
        assertEquals("{\"0\":\"0\"}", SimpleXmlCore.toJson(load("<r>0</r>")));
        assertEquals("{}", SimpleXmlCore.toJson(load("<r>   </r>")));
        assertEquals("{}", SimpleXmlCore.toJson(load("<r/>")));
        assertEquals("{\"@attributes\":{\"a\":\"1\",\"b\":\"2\"},\"0\":\"hello\"}",
                SimpleXmlCore.toJson(load("<r a=\"1\" b=\"2\">hello</r>")));
        assertEquals("{\"@attributes\":{\"a\":\"1\"}}", SimpleXmlCore.toJson(load("<r a=\"1\"/>")));
        assertEquals("{\"@attributes\":{\"a\":\"1\"},\"b\":\"x\",\"c\":\"0\",\"d\":{},\"e\":{}}",
                SimpleXmlCore.toJson(load("<r a=\"1\"><b>x</b><c>0</c><d/><e>   </e></r>")));
        assertEquals("{\"a\":[\"1\",\"2\"],\"b\":\"mid\",\"c\":{\"sub\":\"s\"}}",
                SimpleXmlCore.toJson(load("<r><a>1</a><b>mid</b><a>2</a><c><sub k=\"v\">s</sub></c></r>")));

        // CDATA without vs with LIBXML_NOCDATA
        String cdataXml = "<r><c><![CDATA[hello]]></c><m>a<![CDATA[b]]></m><top><![CDATA[topcd]]></top></r>";
        assertEquals("{\"c\":{},\"m\":\"ab\",\"top\":{}}", SimpleXmlCore.toJson(load(cdataXml)));
        assertEquals("{\"c\":\"hello\",\"m\":\"ab\",\"top\":\"topcd\"}",
                SimpleXmlCore.toJson(load(cdataXml, XmlOptions.LIBXML_NOCDATA, null, false)));
        assertEquals("{\"cd_space\":{},\"cd_val\":\"hi\",\"cd_attr\":\"hi\"}",
                SimpleXmlCore.toJson(load("<r><cd_space><![CDATA[   ]]></cd_space><cd_val><![CDATA[hi]]></cd_val>"
                        + "<cd_attr k=\"v\"><![CDATA[hi]]></cd_attr></r>", XmlOptions.LIBXML_NOCDATA, null, false)));

        // Mixed content, comments, PIs, and exact first-child classification
        assertEquals("{\"a\":\"1\"}", SimpleXmlCore.toJson(load("<r>lead<a>1</a>trail</r>")));
        assertEquals("{\"a\":\"1\",\"b\":\"2\"}", SimpleXmlCore.toJson(load("<r>\n  <a>1</a>\n  <b>2</b>\n</r>")));
        assertEquals("{\"comment\":[{},{}],\"a\":\"1\",\"pi\":{}}",
                SimpleXmlCore.toJson(load("<r><!--c1--><a>1</a><!--c2--><?pi d?></r>")));
        assertEquals("{\"a\":\"1\"}", SimpleXmlCore.toJson(SimpleXmlCore.children(
                load("<r xmlns:p=\"urn:p\"><!--c--><?pi x?><p:a>1</p:a><b>2</b></r>"), "p", true)));
        assertEquals("{\"empty_attr\":{\"@attributes\":{\"k\":\"v\"}},\"space_attr\":{\"@attributes\":{\"k\":\"v\"}},"
                        + "\"text_attr\":\"hi\",\"lead_text_and_el\":\"ab\",\"lead_space_text\":\"  hi  \",\"two_texts\":\"t1t2\"}",
                SimpleXmlCore.toJson(load("<r><empty_attr k=\"v\"/><space_attr k=\"v\">   </space_attr>"
                        + "<text_attr k=\"v\">hi</text_attr><lead_text_and_el>a<sub/>b</lead_text_and_el>"
                        + "<lead_space_text>  hi  </lead_space_text><two_texts>t1<?pi x?>t2</two_texts></r>")));
        assertEquals("{\"blank_then_el\":{\"sub\":{}},\"cmt_then_txt\":{\"comment\":{}},\"el_then_txt\":{\"sub\":{}},\"ent_txt\":\"&hi\"}",
                SimpleXmlCore.toJson(load("<r><blank_then_el>   <sub/>  </blank_then_el><cmt_then_txt><!--c-->hi</cmt_then_txt>"
                        + "<el_then_txt><sub/>hi</el_then_txt><ent_txt>&amp;hi</ent_txt></r>")));
        assertEquals("{\"e\":{\"e\":\"E\"}}",
                SimpleXmlCore.toJson(load("<!DOCTYPE r [<!ENTITY e \"E\">]><r>a&e;</r>")));

        // CHILD_LIST, ATTR_LIST, ['a'], children(), and missing shapes
        SxeRef g = load("<r a=\"1\" b=\"2\"><c x=\"9\">one</c><c x=\"8\">two</c><single y=\"7\">only</single></r>");
        assertEquals("{\"@attributes\":{\"x\":\"9\"},\"0\":\"one\",\"1\":\"two\"}",
                SimpleXmlCore.toJson(SimpleXmlCore.propertyGet(g, b("c"))));
        assertEquals("{\"@attributes\":{\"x\":\"9\"},\"0\":\"one\"}",
                SimpleXmlCore.toJson(SimpleXmlCore.dimGetInt(SimpleXmlCore.propertyGet(g, b("c")), 0)));
        assertEquals("{\"@attributes\":{\"y\":\"7\"},\"0\":\"only\"}",
                SimpleXmlCore.toJson(SimpleXmlCore.propertyGet(g, b("single"))));
        assertEquals("{}", SimpleXmlCore.toJson(SimpleXmlCore.propertyGet(g, b("missing"))));
        assertEquals("{\"0\":\"1\"}", SimpleXmlCore.toJson(SimpleXmlCore.dimGetKey(g, b("a"))));
        assertEquals("{\"@attributes\":{\"a\":\"1\",\"b\":\"2\"}}",
                SimpleXmlCore.toJson(SimpleXmlCore.attributes(g, null, false)));
        assertEquals("{\"c\":[\"one\",\"two\"],\"single\":\"only\"}",
                SimpleXmlCore.toJson(SimpleXmlCore.children(g, null, false)));

        // Complex CHILD_LIST shapes
        assertEquals("{}", SimpleXmlCore.toJson(SimpleXmlCore.propertyGet(load("<r><c/><c>two</c></r>"), b("c"))));
        assertEquals("{\"0\":\"one\",\"1\":{\"sub\":\"s2\"}}",
                SimpleXmlCore.toJson(SimpleXmlCore.propertyGet(load("<r><c>one</c><c><sub>s2</sub></c></r>"), b("c"))));
        assertEquals("{\"sub\":\"s1\"}",
                SimpleXmlCore.toJson(SimpleXmlCore.propertyGet(load("<r><c><sub>s1</sub></c><c>two</c></r>"), b("c"))));
    }

    // ---------------------------------------------------------------- 8. Constructor, loadFile, class_name & SimpleXMLIterator

    @Test
    void constructorLoadFileAndClassNameValidation() {
        LibxmlState st = internal();
        SimpleXmlCore.ParseException emptyEx = assertThrows(SimpleXmlCore.ParseException.class,
                () -> SimpleXmlCore.construct(B, st, new byte[0], 0, false, null, "", false));
        assertEquals("String could not be parsed as XML", emptyEx.getMessage());
        assertEquals(List.of(), st.getErrors(), "empty string constructor throws without libxml error");

        SimpleXmlCore.ParseException badEx = assertThrows(SimpleXmlCore.ParseException.class,
                () -> SimpleXmlCore.construct(B, st, b("<bad>"), 0, false, null, "", false));
        assertEquals("String could not be parsed as XML", badEx.getMessage());
        assertEquals(1, st.getErrors().size());
        st.clearErrors();

        // dataIsUrl = true and simplexml_load_file
        SxeRef fromUrl = SimpleXmlCore.construct(B, st, b("<fromfile><x>42</x></fromfile>"), 0, true,
                "/var/www/feed.xml", "", false);
        assertEquals("fromfile", s(SimpleXmlCore.getName(fromUrl)));
        assertEquals(42L, SimpleXmlCore.intValue(SimpleXmlCore.propertyGet(fromUrl, b("x"))));
        assertEquals("/var/www/feed.xml", fromUrl.node().ownerDocument().uri);

        assertThrows(SimpleXmlCore.ParseException.class,
                () -> SimpleXmlCore.construct(B, st, null, 0, true, "", "", false));
        assertThrows(IllegalArgumentException.class,
                () -> SimpleXmlCore.loadFileRef(B, st, b("<r/>"), "", 0, "", false));

        assertNull(SimpleXmlCore.loadFileRef(B, st, b("<broken>"), "/var/www/bad.xml", 0, "", false));
        assertEquals("/var/www/bad.xml", st.getLastError().file());

        // validateClassName
        assertEquals("SimpleXMLElement", SimpleXmlCore.validateClassName("simplexml_load_string", null, null));
        assertEquals("SimpleXMLElement", SimpleXmlCore.validateClassName("simplexml_load_string", b("\\simplexmlelement"), null));
        assertEquals("SimpleXMLIterator", SimpleXmlCore.validateClassName("simplexml_load_string", b("SimpleXMLIterator"), null));
        assertEquals("MySXE", SimpleXmlCore.validateClassName("simplexml_load_string", b("MySXE"), "MySXE"::equals));

        SimpleXmlCore.TypeException badCls = assertThrows(SimpleXmlCore.TypeException.class,
                () -> SimpleXmlCore.validateClassName("simplexml_load_string", b("stdClass"), "MySXE"::equals));
        assertEquals("simplexml_load_string(): Argument #2 ($class_name) must be a class name derived from "
                + "SimpleXMLElement or null, stdClass given", badCls.getMessage());

        SimpleXmlCore.TypeException emptyCls = assertThrows(SimpleXmlCore.TypeException.class,
                () -> SimpleXmlCore.validateClassName("simplexml_import_dom", new byte[0], null));
        assertEquals("simplexml_import_dom(): Argument #2 ($class_name) must be a class name derived from "
                + "SimpleXMLElement or null,  given", emptyCls.getMessage());
    }

    @Test
    void simpleXmlIteratorMatchesPhp8513() {
        SimpleXmlIterator it = new SimpleXmlIterator(
                load("<r xmlns:p=\"urn:p\"><a1><p:onlyns>nsv</p:onlyns></a1><a2><!--c--></a2><a3><?pi d?></a3><a4>txt</a4></r>"),
                "SubIter");

        // Before rewind(): valid=false, hasChildren=false, getChildren=null, current/key throw
        assertFalse(it.valid());
        assertFalse(it.hasChildren());
        assertNull(it.getChildren());
        IllegalStateException uninit = assertThrows(IllegalStateException.class, it::current);
        assertEquals("Iterator not initialized or already consumed", uninit.getMessage());
        assertThrows(IllegalStateException.class, it::key);

        List<String> log = new ArrayList<>();
        for (it.rewind(); it.valid(); it.next()) {
            SimpleXmlIterator childIter = it.getChildren();
            assertEquals("SubIter", childIter.className());
            log.add(it.keyString() + ":" + it.hasChildren() + ":" + SimpleXmlCore.count(childIter.ref()));
        }
        assertEquals(List.of("a1:true:0", "a2:false:0", "a3:false:0", "a4:false:0"), log);

        // Consumed iterator throws again
        assertFalse(it.valid());
        assertThrows(IllegalStateException.class, it::current);

        // Namespace-filtered SimpleXMLIterator
        SimpleXmlIterator itNs = SimpleXmlIterator.parse(B, internal(),
                b("<r xmlns:p=\"urn:p\"><p:a><p:sub>s</p:sub></p:a><p:b><plain>x</plain></p:b></r>"),
                0, "p", true);
        itNs.rewind();
        assertTrue(itNs.valid());
        assertEquals("a", itNs.keyString());
        assertTrue(itNs.hasChildren());
        SimpleXmlIterator subA = itNs.getChildren();
        subA.rewind();
        assertTrue(subA.valid());
        assertEquals("sub", subA.keyString());
        assertEquals("s", s(SimpleXmlCore.stringValue(subA.current())));
    }

    // ---------------------------------------------------------------- 9. WordPress RSS 2.0, Atom 1.0 & two-way DOM sharing

    @Test
    void wordPressRss20AndAtom10FeedsMatchPhp8513() {
        String rss = """
                <?xml version="1.0" encoding="UTF-8"?>
                <rss version="2.0" xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:content="http://purl.org/rss/1.0/modules/content/" xmlns:atom="http://www.w3.org/2005/Atom">
                  <channel>
                    <title>WP Blog</title>
                    <atom:link href="https://example.com/feed/" rel="self" type="application/rss+xml"/>
                    <item>
                      <title>First Post</title>
                      <dc:creator>admin</dc:creator>
                      <category domain="cat">News</category>
                      <category domain="tag">PHP</category>
                      <content:encoded><![CDATA[<p>Hello <b>World</b>!</p>]]></content:encoded>
                    </item>
                    <item>
                      <title>Second Post</title>
                      <dc:creator>editor</dc:creator>
                      <content:encoded><![CDATA[<p>Second</p>]]></content:encoded>
                    </item>
                  </channel>
                </rss>""";
        SxeRef sr = load(rss);
        SxeRef channel = SimpleXmlCore.propertyGet(sr, b("channel"));
        SxeRef item0 = SimpleXmlCore.dimGetInt(SimpleXmlCore.propertyGet(channel, b("item")), 0);

        assertEquals("2.0", s(SimpleXmlCore.stringValue(SimpleXmlCore.dimGetKey(sr, b("version")))));
        assertEquals("WP Blog", s(SimpleXmlCore.stringValue(SimpleXmlCore.propertyGet(channel, b("title")))));
        SxeRef atomLink = SimpleXmlCore.propertyGet(SimpleXmlCore.children(channel, "atom", true), b("link"));
        assertEquals("https://example.com/feed/",
                s(SimpleXmlCore.stringValue(SimpleXmlCore.propertyGet(
                        SimpleXmlCore.attributes(atomLink, null, false), b("href")))));
        assertEquals("admin", s(SimpleXmlCore.stringValue(SimpleXmlCore.propertyGet(
                SimpleXmlCore.children(item0, "http://purl.org/dc/elements/1.1/", false), b("creator")))));
        assertEquals("<p>Hello <b>World</b>!</p>", s(SimpleXmlCore.stringValue(SimpleXmlCore.propertyGet(
                SimpleXmlCore.children(item0, "content", true), b("encoded")))));
        assertEquals("{\"@attributes\":{\"domain\":\"cat\"},\"0\":\"News\",\"1\":\"PHP\"}",
                SimpleXmlCore.toJson(SimpleXmlCore.propertyGet(item0, b("category"))));
        assertEquals(Map.of(
                "atom", "http://www.w3.org/2005/Atom",
                "dc", "http://purl.org/dc/elements/1.1/",
                "content", "http://purl.org/rss/1.0/modules/content/"),
                SimpleXmlCore.getNamespaces(sr, true));

        SxeRef srNoCdata = load(rss, XmlOptions.LIBXML_NOCDATA, null, false);
        assertEquals("{\"@attributes\":{\"version\":\"2.0\"},\"channel\":{\"title\":\"WP Blog\","
                        + "\"item\":[{\"title\":\"First Post\",\"category\":[\"News\",\"PHP\"]},{\"title\":\"Second Post\"}]}}",
                SimpleXmlCore.toJson(srNoCdata));

        // Atom 1.0 feed with default namespace + XPath
        String atom = """
                <?xml version="1.0" encoding="utf-8"?>
                <feed xmlns="http://www.w3.org/2005/Atom">
                  <title>Atom Feed</title>
                  <entry>
                    <title>Atom Entry 1</title>
                    <link href="https://example.com/1" rel="alternate"/>
                    <id>urn:uuid:1</id>
                    <summary type="html">&lt;b&gt;Sum&lt;/b&gt;</summary>
                  </entry>
                </feed>""";
        SxeRef sa = load(atom);
        SxeRef entry0 = SimpleXmlCore.dimGetInt(SimpleXmlCore.propertyGet(sa, b("entry")), 0);
        assertEquals("Atom Entry 1", s(SimpleXmlCore.stringValue(SimpleXmlCore.propertyGet(entry0, b("title")))));
        assertEquals("https://example.com/1",
                s(SimpleXmlCore.stringValue(SimpleXmlCore.dimGetKey(SimpleXmlCore.propertyGet(entry0, b("link")), b("href")))));
        assertEquals("<b>Sum</b>", s(SimpleXmlCore.stringValue(SimpleXmlCore.propertyGet(entry0, b("summary")))));

        Map<String, String> atomNs = new LinkedHashMap<>();
        SimpleXmlCore.registerXPathNamespace(atomNs, b("a"), b("http://www.w3.org/2005/Atom"));
        assertEquals("urn:uuid:1",
                s(SimpleXmlCore.stringValue(SimpleXmlCore.xpath(sa, atomNs, internal(), b("//a:entry/a:id")).get(0))));
    }

    @Test
    void twoWayDomAndSimpleXmlMutationsShareSingleGraph() {
        LibxmlState st = internal();
        SxeRef sxe = SimpleXmlCore.loadStringRef(B, st,
                b("<catalog xmlns:inv=\"urn:inv\"><book id=\"b1\"><title>PHP</title><inv:stock>5</inv:stock></book></catalog>"),
                0, null, false);
        XmlNode domElem = SimpleXmlCore.exportDom(sxe);
        XmlDoc doc = domElem.ownerDocument();
        assertSame(sxe.node(), domElem);
        assertEquals(sxe, SimpleXmlCore.importDomRef(doc));

        // 1. Mutate via SimpleXML SxeRef ops -> immediately visible through DomCore
        SxeRef b0 = SimpleXmlCore.dimGetInt(SimpleXmlCore.propertyGet(sxe, b("book")), 0);
        SimpleXmlCore.propertySet(b0, b("price"), "29.99");
        SimpleXmlCore.dimSetKey(b0, b("lang"), "en");
        SxeRef b2 = SimpleXmlCore.addChild(sxe, st, null, b("book"), null, null);
        SimpleXmlCore.addAttribute(b2, null, b("id"), b("b2"), null);
        SimpleXmlCore.addChild(b2, st, null, b("title"), b("XML &amp; DOM"), null);
        SimpleXmlCore.addChild(b2, st, null, b("inv:stock"), b("12"), b("urn:inv"));

        assertEquals("<?xml version=\"1.0\"?>\n"
                        + "<catalog xmlns:inv=\"urn:inv\"><book id=\"b1\" lang=\"en\"><title>PHP</title>"
                        + "<inv:stock>5</inv:stock><price>29.99</price></book>"
                        + "<book id=\"b2\"><title>XML &amp; DOM</title><inv:stock>12</inv:stock></book></catalog>\n",
                s(DomCore.saveXml(B, doc, null, 0, false)));

        // 2. Mutate via DomCore + DOMXPath -> immediately visible through SimpleXmlCore
        XmlXPath xp = DomCore.createXPath(doc, true);
        DomCore.xpathRegisterNamespace(xp, b("inv"), b("urn:inv"));
        DomNodeList stocks = DomCore.xpathQuery(xp, st, b("//inv:stock"), null, true);
        DomCore.setNodeValue(stocks.item(0), st, b("99"));

        XmlNode domB1 = DomCore.getElementsByTagName(doc, b("book")).item(0);
        DomCore.setAttribute(domB1, b("featured"), b("yes"));
        DomCore.removeChild(domB1, DomCore.getElementsByTagName(domB1, b("price")).item(0));

        assertEquals("99", s(SimpleXmlCore.stringValue(
                SimpleXmlCore.propertyGet(SimpleXmlCore.children(b0, "inv", true), b("stock")))));
        assertEquals("yes", s(SimpleXmlCore.stringValue(SimpleXmlCore.dimGetKey(b0, b("featured")))));
        assertFalse(SimpleXmlCore.propIsset(b0, b("price")));
        assertEquals("{\"book\":[{\"@attributes\":{\"id\":\"b1\",\"lang\":\"en\",\"featured\":\"yes\"},\"title\":\"PHP\"},"
                        + "{\"@attributes\":{\"id\":\"b2\"},\"title\":\"XML & DOM\"}]}",
                SimpleXmlCore.toJson(sxe));

        List<SxeRef> sxeStocks = SimpleXmlCore.xpath(sxe, Map.of(), st, b("//inv:stock"));
        assertEquals(2, sxeStocks.size());
        assertEquals("99", s(SimpleXmlCore.stringValue(sxeStocks.get(0))));
        assertEquals("12", s(SimpleXmlCore.stringValue(sxeStocks.get(1))));

        // Wrapper slot identity across SimpleXML attribute export and DOM attribute lookup
        XmlNode attrNode = SimpleXmlCore.exportDom(SimpleXmlCore.dimGetKey(b0, b("featured")));
        Object sentinel = new Object();
        attrNode.wrapper = sentinel;
        assertSame(sentinel, DomCore.getAttributeNode(domB1, b("featured")).wrapper);
    }

    @Test
    void wooCommerceMerchantFeedUtf8JsonAndPropertyTableStructure() {
        String woo = """
                <?xml version="1.0" encoding="UTF-8"?>
                <rss version="2.0" xmlns:g="http://base.google.com/ns/1.0">
                  <channel>
                    <title>Woo Shop</title>
                    <item>
                      <g:id>SKU-101</g:id>
                      <title><![CDATA[ Tee & Hoodie ]]></title>
                      <g:price>19.99 PLN</g:price>
                      <g:availability>in_stock</g:availability>
                      <tag>cotton</tag>
                      <tag>unisex</tag>
                    </item>
                  </channel>
                </rss>""";
        SxeRef sw = load(woo, XmlOptions.LIBXML_NOCDATA, null, false);
        assertEquals("{\"@attributes\":{\"version\":\"2.0\"},\"channel\":{\"title\":\"Woo Shop\","
                        + "\"item\":{\"title\":\" Tee & Hoodie \",\"tag\":[\"cotton\",\"unisex\"]}}}",
                SimpleXmlCore.toJson(sw));

        SxeRef item0 = SimpleXmlCore.dimGetInt(
                SimpleXmlCore.propertyGet(SimpleXmlCore.propertyGet(sw, b("channel")), b("item")), 0);
        SxeRef gChildren = SimpleXmlCore.children(item0, "http://base.google.com/ns/1.0", false);
        assertEquals("{\"id\":\"SKU-101\",\"price\":\"19.99 PLN\",\"availability\":\"in_stock\"}",
                SimpleXmlCore.toJson(gChildren));

        // Direct structural inspection of propertyTable (for var_dump / print_r / (array) / get_object_vars)
        List<SimpleXmlCore.PropEntry> table = SimpleXmlCore.propertyTable(item0);
        assertEquals(2, table.size());
        assertEquals("title", table.get(0).key());
        assertEquals(" Tee & Hoodie ", s(((SimpleXmlCore.PropValue.Text) table.get(0).value()).value()));
        assertEquals("tag", table.get(1).key());
        SimpleXmlCore.PropValue.ListValue tagList = (SimpleXmlCore.PropValue.ListValue) table.get(1).value();
        assertEquals(2, tagList.items().size());

        // Non-ASCII UTF-8 json_encode (escaped hex code units), root asXML (&#xHEX;), and child node dump (raw UTF-8)
        SxeRef utf = load("<r label=\"\u0142\u00f3d\u017a\"><city>Krak\u00f3w</city></r>");
        assertEquals("{\"@attributes\":{\"label\":\"\\u0142\\u00f3d\\u017a\"},\"city\":\"Krak\\u00f3w\"}",
                SimpleXmlCore.toJson(utf));
        assertEquals("<?xml version=\"1.0\"?>\n<r label=\"&#x142;&#xF3;d&#x17A;\"><city>Krak&#xF3;w</city></r>\n",
                s(SimpleXmlCore.asXml(B, utf)));
        assertEquals("<city>Krak\u00f3w</city>",
                s(SimpleXmlCore.asXml(B, SimpleXmlCore.propertyGet(utf, b("city")))));
    }

    @Test
    void xpathOnChildListAttributeAndChildListAddChild() {
        LibxmlState st = internal();
        SxeRef r = SimpleXmlCore.loadStringRef(B, st, b("<r a=\"attrv\"><c id=\"1\">one</c><c id=\"2\">two</c></r>"), 0, null, false);

        // xpath('@id') on CHILD_LIST evaluates against first matching child (<c id="1">)
        List<SxeRef> idOnFirst = SimpleXmlCore.xpath(SimpleXmlCore.propertyGet(r, b("c")), Map.of(), st, b("@id"));
        assertEquals(1, idOnFirst.size());
        assertEquals("1", s(SimpleXmlCore.stringValue(idOnFirst.get(0))));

        // xpath('.') on attribute wrapper ($r['a']) yields that attribute
        List<SxeRef> selfAttr = SimpleXmlCore.xpath(SimpleXmlCore.dimGetKey(r, b("a")), Map.of(), st, b("."));
        assertEquals(1, selfAttr.size());
        assertEquals("attrv", s(SimpleXmlCore.stringValue(selfAttr.get(0))));

        // addChild and addAttribute on CHILD_LIST target the first matching child
        SimpleXmlCore.addChild(SimpleXmlCore.propertyGet(r, b("c")), st, null, b("sub"), b("v"), null);
        SimpleXmlCore.addAttribute(SimpleXmlCore.propertyGet(r, b("c")), null, b("k"), b("v"), null);
        assertEquals("<?xml version=\"1.0\"?>\n<r a=\"attrv\"><c id=\"1\" k=\"v\">one<sub>v</sub></c><c id=\"2\">two</c></r>\n",
                s(SimpleXmlCore.asXml(B, r)));
    }

    // ---------------------------------------------------------------- 10. Zero TODO(XML-3) invariant

    @Test
    void noTodoXml3MarkersRemainInXmlCore() throws Exception {
        Path src = Path.of("src/main/java/pl/codeloom/php/core/xml");
        List<String> hits = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(src)) {
            for (Path f : walk.filter(p -> p.toString().endsWith(".java")).toList()) {
                String content = Files.readString(f, StandardCharsets.UTF_8);
                if (content.contains("TODO(XML-3)")) {
                    hits.add(f.getFileName().toString());
                }
            }
        }
        assertEquals(List.of(), hits);
    }
}
