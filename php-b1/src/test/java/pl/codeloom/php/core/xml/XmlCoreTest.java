package pl.codeloom.php.core.xml;

import org.junit.jupiter.api.Test;
import pl.codeloom.php.b1.B1Lint;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * W4-XML step 1: the Truffle-free shared XML core. Every expected string and LibXMLError below was produced by the
 * oracle, PHP 8.5.13 ({@code docker run php:8.5-cli}, libxml2 2.9.14), from the same input.
 */
class XmlCoreTest {
    private static final XmlBackend B = XmlBackend.select("java");

    private static byte[] b(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    /** A byte string written with \\u00XX escapes standing for raw bytes. */
    private static byte[] raw(String s) {
        return s.getBytes(StandardCharsets.ISO_8859_1);
    }

    private static String s(byte[] b) {
        return new String(b, StandardCharsets.UTF_8);
    }

    private static LibxmlState internal() {
        LibxmlState st = new LibxmlState();
        st.useInternalErrors(true);
        return st;
    }

    /** loadXML($in, $options) then saveXML(), asserting no libxml error. */
    private static void roundTrip(String in, int options, String expected) {
        roundTrip(b(in), options, expected);
    }

    private static void roundTrip(byte[] in, int options, String expected) {
        LibxmlState st = internal();
        XmlDoc doc = DomCore.loadXml(B, st, in, options);
        assertNotNull(doc, () -> "not parsed: " + new String(in, StandardCharsets.UTF_8) + " " + st.getErrors());
        assertEquals(List.of(), st.getErrors(), "errors for " + new String(in, StandardCharsets.UTF_8));
        assertEquals(expected, s(DomCore.saveXml(B, doc, null, 0, false)));
    }

    private static String err(int level, int code, int column, String message, int line) {
        return level + "," + code + "," + column + "," + message + "," + line;
    }

    private static List<String> errors(LibxmlState st) {
        List<String> out = new ArrayList<>();
        for (LibxmlError e : st.getErrors()) {
            out.add(err(e.level(), e.code(), e.column(), e.message(), e.line()));
        }
        return out;
    }

    /** simplexml_load_string($in) === false with exactly these libxml_get_errors(). */
    private static void malformed(byte[] in, String... expected) {
        LibxmlState st = internal();
        assertNull(SimpleXmlCore.loadString(B, st, in, 0), () -> "parsed: " + new String(in, StandardCharsets.UTF_8));
        assertEquals(List.of(expected), errors(st), new String(in, StandardCharsets.UTF_8));
    }

    private static void malformed(String in, String... expected) {
        malformed(b(in), expected);
    }

    private static String fatal(int code, int column, String message) {
        return err(3, code, column, message + "\n", 1);
    }

    // ---------------------------------------------------------------- constants

    @Test
    void libxmlConstantsArePhp8513s() {
        String oracle = "LIBXML_VERSION=20914 LIBXML_DOTTED_VERSION=2.9.14 LIBXML_LOADED_VERSION=20914 LIBXML_RECOVER=1"
                + " LIBXML_NOENT=2 LIBXML_DTDLOAD=4 LIBXML_DTDATTR=8 LIBXML_DTDVALID=16 LIBXML_NOERROR=32"
                + " LIBXML_NOWARNING=64 LIBXML_NOBLANKS=256 LIBXML_XINCLUDE=1024 LIBXML_NSCLEAN=8192"
                + " LIBXML_NOCDATA=16384 LIBXML_NONET=2048 LIBXML_PEDANTIC=128 LIBXML_COMPACT=65536"
                + " LIBXML_NOXMLDECL=2 LIBXML_PARSEHUGE=524288 LIBXML_BIGLINES=4194304 LIBXML_NOEMPTYTAG=4"
                + " LIBXML_SCHEMA_CREATE=1 LIBXML_HTML_NOIMPLIED=8192 LIBXML_HTML_NODEFDTD=4 LIBXML_ERR_NONE=0"
                + " LIBXML_ERR_WARNING=1 LIBXML_ERR_ERROR=2 LIBXML_ERR_FATAL=3";
        StringBuilder mine = new StringBuilder();
        for (String name : XmlOptions.CONSTANT_NAMES) {
            mine.append(mine.isEmpty() ? "" : " ").append(name).append('=').append(XmlOptions.constant(name));
        }
        assertEquals(oracle, mine.toString());
        assertNull(XmlOptions.constant("LIBXML_NO_XXE"), "not defined against libxml2 2.9.14");
    }

    // ---------------------------------------------------------------- parse + saveXML

    @Test
    void wellFormedDocumentsRoundTripByteExact() {
        roundTrip("<?xml version=\"1.0\"?>\n<r a=\"1&amp;2\" xmlns:p=\"urn:p\"><p:c>x&lt;y</p:c><![CDATA[z<]]><!--c--><e/>'\"</r>", 0,
                "<?xml version=\"1.0\"?>\n<r xmlns:p=\"urn:p\" a=\"1&amp;2\"><p:c>x&lt;y</p:c><![CDATA[z<]]><!--c--><e/>'\"</r>\n");
        roundTrip("<r>\u00e9</r>", 0, "<?xml version=\"1.0\"?>\n<r>&#xE9;</r>\n");
        roundTrip("<?xml version=\"1.0\" encoding=\"UTF-8\"?><r>\u00e9 &#233;</r>", 0,
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<r>\u00e9 \u00e9</r>\n");
        roundTrip("<?xml version=\"1.0\" encoding=\"utf-8\"?><a>\u00e9</a>", 0,
                "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<a>\u00e9</a>\n");
        roundTrip("<r a=\"x\ny\tz&#10;\">a>b\r\nc ' \" ]]&gt;</r>", 0,
                "<?xml version=\"1.0\"?>\n<r a=\"x y z&#10;\">a&gt;b\nc ' \" ]]&gt;</r>\n");
        roundTrip("<?xml version='1.0' standalone='yes'?><!-- top --><?pi data?><r/><!--after-->", 0,
                "<?xml version=\"1.0\" standalone=\"yes\"?>\n<!-- top -->\n<?pi data?>\n<r/>\n<!--after-->\n");
        roundTrip("\u00ef\u00bb\u00bf<r>bom</r>".getBytes(StandardCharsets.ISO_8859_1), 0,
                "<?xml version=\"1.0\"?>\n<r>bom</r>\n");
        roundTrip("<r xmlns=\"urn:d\" xmlns:q=\"urn:q\"><q:x q:a=\"1\"/><y/></r>", 0,
                "<?xml version=\"1.0\"?>\n<r xmlns=\"urn:d\" xmlns:q=\"urn:q\"><q:x q:a=\"1\"/><y/></r>\n");
        roundTrip("<a xml:lang=\"pl\" b='&amp;&lt;&gt;&quot;&apos;'/>", 0,
                "<?xml version=\"1.0\"?>\n<a xml:lang=\"pl\" b=\"&amp;&lt;&gt;&quot;'\"/>\n");
        roundTrip("<a b=\"&#x9;&#xA;&#xD;\" c=\"&#60;\"/>", 0, "<?xml version=\"1.0\"?>\n<a b=\"&#9;&#10;&#13;\" c=\"&lt;\"/>\n");
        roundTrip("<a><![CDATA[x]]]]><![CDATA[>]]></a>", 0, "<?xml version=\"1.0\"?>\n<a><![CDATA[x]]]]><![CDATA[>]]></a>\n");
        roundTrip("  <r/>  ", 0, "<?xml version=\"1.0\"?>\n<r/>\n");
        roundTrip("<a xmlns=\"\"><b/></a>", 0, "<?xml version=\"1.0\"?>\n<a xmlns=\"\"><b/></a>\n");
        roundTrip("<r><e></e><f/></r>", XmlOptions.LIBXML_NOEMPTYTAG, "<?xml version=\"1.0\"?>\n<r><e/><f/></r>\n");
    }

    @Test
    void doctypesAndEntities() {
        roundTrip("<!DOCTYPE r><r/>", 0, "<?xml version=\"1.0\"?>\n<!DOCTYPE r>\n<r/>\n");
        roundTrip("<!-- c --><!DOCTYPE a><a/>", 0, "<?xml version=\"1.0\"?>\n<!-- c -->\n<!DOCTYPE a>\n<a/>\n");
        roundTrip("<!DOCTYPE r SYSTEM \"r.dtd\"><r/>", 0, "<?xml version=\"1.0\"?>\n<!DOCTYPE r SYSTEM \"r.dtd\">\n<r/>\n");
        roundTrip("<!DOCTYPE r PUBLIC \"-//X//Y\" \"r.dtd\" [ <!ELEMENT r (#PCDATA)>  <!ATTLIST r a CDATA #IMPLIED> ]><r/>", 0,
                "<?xml version=\"1.0\"?>\n<!DOCTYPE r PUBLIC \"-//X//Y\" \"r.dtd\" [\n<!ELEMENT r (#PCDATA)>\n"
                        + "<!ATTLIST r a CDATA #IMPLIED>\n]>\n<r/>\n");
        roundTrip("<!DOCTYPE r [<!ENTITY e \"v\">]><r>&e;</r>", 0,
                "<?xml version=\"1.0\"?>\n<!DOCTYPE r [\n<!ENTITY e \"v\">\n]>\n<r>&e;</r>\n");
        LibxmlState st = internal();
        XmlDoc kept = DomCore.loadXml(B, st, b("<!DOCTYPE r [<!ENTITY e \"v\">]><r>a&e;b</r>"), 0);
        assertEquals(3, DomCore.childNodes(kept.documentElement()).size());
        assertEquals("avb", s(DomCore.textContent(kept.documentElement())));
        XmlDoc expanded = DomCore.loadXml(B, st, b("<!DOCTYPE r [<!ENTITY e \"v\">]><r>a&e;b</r>"), XmlOptions.LIBXML_NOENT);
        assertEquals(1, DomCore.childNodes(expanded.documentElement()).size());
        assertEquals("<?xml version=\"1.0\"?>\n<!DOCTYPE r [\n<!ENTITY e \"v\">\n]>\n<r>avb</r>\n",
                s(DomCore.saveXml(B, expanded, null, 0, false)));
        assertEquals(List.of(), st.getErrors());
    }

    @Test
    void parseOptions() {
        roundTrip("<r>\n  <a/>\n</r>", XmlOptions.LIBXML_NOBLANKS, "<?xml version=\"1.0\"?>\n<r><a/></r>\n");
        roundTrip("<a> <b/> <c>x</c> </a>", XmlOptions.LIBXML_NOBLANKS, "<?xml version=\"1.0\"?>\n<a><b/><c>x</c></a>\n");
        roundTrip("<a> </a>", XmlOptions.LIBXML_NOBLANKS, "<?xml version=\"1.0\"?>\n<a> </a>\n");
        roundTrip("<a>x <b/> </a>", XmlOptions.LIBXML_NOBLANKS, "<?xml version=\"1.0\"?>\n<a>x <b/> </a>\n");
        roundTrip("<r><![CDATA[x]]></r>", XmlOptions.LIBXML_NOCDATA, "<?xml version=\"1.0\"?>\n<r>x</r>\n");
        roundTrip("<a><![CDATA[x]]>y<![CDATA[z]]></a>", XmlOptions.LIBXML_NOCDATA, "<?xml version=\"1.0\"?>\n<a>xyz</a>\n");
        XmlDoc merged = DomCore.loadXml(B, internal(), b("<a>x<![CDATA[y]]>z</a>"), XmlOptions.LIBXML_NOCDATA);
        assertEquals(1, DomCore.childNodes(merged.documentElement()).size());

        LibxmlState st = internal();
        XmlDoc recovered = DomCore.loadXml(B, st, b("<a><b>x</a>"), XmlOptions.LIBXML_RECOVER);
        assertEquals("<?xml version=\"1.0\"?>\n<a><b>x</b></a>\n", s(DomCore.saveXml(B, recovered, null, 0, false)));
        assertEquals(List.of(fatal(76, 12, "Opening and ending tag mismatch: b line 1 and a"),
                fatal(77, 12, "Premature end of data in tag a line 1")), errors(st));

        LibxmlState quiet = internal();
        assertNull(DomCore.loadXml(B, quiet, b("<a><b></a>"), XmlOptions.LIBXML_NOERROR));
        assertEquals(List.of(), quiet.getErrors());
    }

    @Test
    void saveOptionsFormattingAndNodeDumps() {
        XmlDoc d = DomCore.loadXml(B, internal(), b("<r><a>1</a></r>"), 0);
        assertEquals("<r><a>1</a></r>\n", s(DomCore.saveXml(B, d, null, XmlOptions.LIBXML_NOXMLDECL, false)));
        assertEquals("<?xml version=\"1.0\"?>\n<r><a>1</a></r>\n", s(DomCore.saveXml(B, d, null, XmlOptions.LIBXML_NOEMPTYTAG, false)));

        XmlDoc f = DomCore.loadXml(B, internal(), b("<!--x--><r><!--c--><?p d?><a><b/></a></r>"), 0);
        assertEquals("<?xml version=\"1.0\"?>\n<!--x-->\n<r>\n  <!--c-->\n  <?p d?>\n  <a>\n    <b/>\n  </a>\n</r>\n",
                s(DomCore.saveXml(B, f, null, 0, true)));
        XmlDoc mixed = DomCore.loadXml(B, internal(), b("<r><a>1</a><b><c/></b>t<d>x<e/></d></r>"), 0);
        assertEquals("<?xml version=\"1.0\"?>\n<r><a>1</a><b><c/></b>t<d>x<e/></d></r>\n", s(DomCore.saveXml(B, mixed, null, 0, true)));
        XmlDoc blanks = DomCore.loadXml(B, internal(), b("<r>\n <a/>\n</r>"), 0);
        assertEquals("<?xml version=\"1.0\"?>\n<r>\n <a/>\n</r>\n", s(DomCore.saveXml(B, blanks, null, 0, true)));
        XmlDoc noBlanks = DomCore.loadXml(B, internal(), b("<r>\n <a/>\n</r>"), XmlOptions.LIBXML_NOBLANKS);
        assertEquals("<?xml version=\"1.0\"?>\n<r>\n  <a/>\n</r>\n", s(DomCore.saveXml(B, noBlanks, null, 0, true)));

        XmlDoc n = DomCore.loadXml(B, internal(), b("<r><a/></r>"), 0);
        XmlNode a = n.documentElement().firstChild();
        assertEquals("<a></a>", s(DomCore.saveXml(B, n, a, XmlOptions.LIBXML_NOEMPTYTAG, false)));
        assertEquals("<a/>", s(DomCore.saveXml(B, n, a, 0, false)));
        XmlDoc at = DomCore.loadXml(B, internal(), b("<r a=\"1\"/>"), 0);
        assertEquals(" a=\"1\"", s(DomCore.saveXml(B, at, DomCore.getAttributeNode(at.documentElement(), b("a")), 0, false)));

        // without a declared encoding: a node dump escapes non-ASCII in attributes only, a document dump everywhere
        XmlDoc u = DomCore.loadXml(B, internal(), b("<r a=\"\u00e9\"><c>\u00e9<!--\u00e9--></c></r>"), 0);
        assertEquals("<r a=\"&#xE9;\"><c>\u00e9<!--\u00e9--></c></r>", s(DomCore.saveXml(B, u, u.documentElement(), 0, false)));
        assertEquals("<?xml version=\"1.0\"?>\n<r a=\"&#xE9;\"><c>&#xE9;<!--\u00e9--></c></r>\n", s(DomCore.saveXml(B, u, null, 0, false)));
        XmlNode root = SimpleXmlCore.importDom(u);
        assertEquals("<?xml version=\"1.0\"?>\n<r a=\"&#xE9;\"><c>&#xE9;<!--\u00e9--></c></r>\n", s(SimpleXmlCore.asXml(B, root)));
        XmlNode c = SimpleXmlCore.childrenNamed(root, b("c"), null, false).get(0);
        assertEquals("<c>\u00e9<!--\u00e9--></c>", s(SimpleXmlCore.asXml(B, c)));
        assertEquals("\u00e9", s(SimpleXmlCore.stringValue(c)));
        assertEquals("\u00e9", s(SimpleXmlCore.stringValue(SimpleXmlCore.attribute(root, b("a"), null, false))));

        // escaping of script-made text and CDATA
        XmlDoc t = DomCore.loadXml(B, internal(), b("<r>x</r>"), 0);
        t.documentElement().firstChild().setValue("a]]>b\r<");
        DomCore.appendChild(t.documentElement(), DomCore.createCdataSection(t, b("p]]>q")));
        assertEquals("<?xml version=\"1.0\"?>\n<r>a]]&gt;b&#xD;&lt;<![CDATA[p]]]]><![CDATA[>q]]></r>\n",
                s(DomCore.saveXml(B, t, null, 0, false)));
        assertEquals("<?xml version=\"1.0\"?>\n", s(DomCore.saveXml(B, DomCore.createDocument(b("1.0"), b("")), null, 0, false)));
    }

    // ---------------------------------------------------------------- diagnostics

    @Test
    void malformedDocumentsReportLibxmlErrorsExactly() {
        malformed("<a><b></a>", fatal(76, 11, "Opening and ending tag mismatch: b line 1 and a"),
                fatal(77, 11, "Premature end of data in tag a line 1"));
        malformed("<a>", fatal(77, 4, "Premature end of data in tag a line 1"));
        malformed("<a/><b/>", fatal(5, 5, "Extra content at the end of the document"));
        malformed("hello", fatal(4, 1, "Start tag expected, '<' not found"));
        malformed("   ", fatal(4, 4, "Start tag expected, '<' not found"));
        malformed("<?xml version=\"1.0\"?>", fatal(4, 22, "Start tag expected, '<' not found"));
        malformed("<a x=\"1\" x=\"2\"/>", fatal(42, 15, "Attribute x redefined"));
        malformed("<a>&foo;</a>", fatal(26, 9, "Entity 'foo' not defined"));
        malformed(raw("<r>\u00ff\u00fe</r>"), fatal(9, 4, "Input is not proper UTF-8, indicate encoding !\nBytes: 0xFF 0xFE 0x3C 0x2F"));
        malformed("<r>&#0;</r>", fatal(9, 8, "xmlParseCharRef: invalid xmlChar value 0"));
        malformed("<a>x&#xD800;</a>", fatal(9, 13, "xmlParseCharRef: invalid xmlChar value 55296"));
        malformed("<a>&#65</a>", fatal(7, 8, "CharRef: invalid decimal value"), fatal(9, 8, "xmlParseCharRef: invalid xmlChar value 0"));
        malformed("<a>&</a>", fatal(68, 5, "xmlParseEntityRef: no name"));
        malformed("<a>& b</a>", fatal(68, 5, "xmlParseEntityRef: no name"));
        malformed("<a>\u0001</a>", fatal(9, 4, "PCDATA invalid Char value 1"));
        malformed("<r>]]></r>", fatal(62, 4, "Sequence ']]>' not allowed in content"));
        malformed("<a>x</a>trailing", fatal(5, 9, "Extra content at the end of the document"));
        malformed("<a/><!--c-->x", fatal(5, 13, "Extra content at the end of the document"));
        malformed("<a>&amp;</a>junk<b/>", fatal(5, 13, "Extra content at the end of the document"));
        malformed("<a/><!DOCTYPE a>", fatal(5, 5, "Extra content at the end of the document"));
        malformed("<a><b>", fatal(77, 7, "Premature end of data in tag b line 1"));
        malformed("<a>\n<b>\n<c>", err(3, 77, 4, "Premature end of data in tag c line 3\n", 3));
        malformed("<a>\n</b>", err(3, 76, 5, "Opening and ending tag mismatch: a line 1 and b\n", 2));
        malformed("<a x=\"1\nzz\"\n  y=\"2\"\n><b>\n</c></a>", err(3, 76, 5, "Opening and ending tag mismatch: b line 4 and c\n", 5));
        malformed("<a><!-- x -- y --></a>", fatal(80, 11, "Double hyphen within comment: <!-- x "));
        malformed("<a><!-- x", fatal(45, 10, "Comment not terminated"), fatal(77, 10, "Premature end of data in tag a line 1"));
        malformed("<a><?xml x?></a>", fatal(64, 9, "XML declaration allowed only at the start of the document"));
        malformed("<?xml encoding=\"UTF-8\"?><a/>", fatal(96, 7, "Malformed declaration expecting version"), fatal(65, 7, "Blank needed here"));
        malformed("<a>".repeat(300) + "</a>".repeat(300),
                fatal(1, 772, "Excessive depth in document: 256 use XML_PARSE_HUGE option"));
    }

    @Test
    void startTagErrorCascadesMatchLibxml() {
        malformed("<r a=\"<\"/>", fatal(38, 7, "Unescaped '<' not allowed in attributes values"), fatal(65, 7, "attributes construct error"),
                fatal(73, 7, "Couldn't find end of Start Tag r line 1"), fatal(5, 7, "Extra content at the end of the document"));
        malformed("<1r/>", fatal(68, 2, "StartTag: invalid element name"), fatal(5, 2, "Extra content at the end of the document"));
        malformed("<a><1/></a>", fatal(68, 5, "StartTag: invalid element name"));
        malformed("<r a=b/>", fatal(39, 6, "AttValue: \" or ' expected"), fatal(65, 6, "attributes construct error"),
                fatal(73, 6, "Couldn't find end of Start Tag r line 1"), fatal(5, 6, "Extra content at the end of the document"));
        malformed("<a><b x=1></b></a>", fatal(39, 9, "AttValue: \" or ' expected"), fatal(65, 9, "attributes construct error"),
                fatal(73, 9, "Couldn't find end of Start Tag b line 1"), fatal(76, 15, "Opening and ending tag mismatch: a line 1 and b"),
                fatal(5, 15, "Extra content at the end of the document"));
        malformed("<a 1>", fatal(68, 4, "error parsing attribute name"), fatal(65, 4, "attributes construct error"),
                fatal(73, 4, "Couldn't find end of Start Tag a line 1"), fatal(5, 4, "Extra content at the end of the document"));
        malformed("<a x>", fatal(41, 5, "Specification mandates value for attribute x"), fatal(77, 6, "Premature end of data in tag a line 1"));
        malformed("<a x=\"1\"y=\"2\"/>", fatal(65, 9, "attributes construct error"), fatal(73, 9, "Couldn't find end of Start Tag a line 1"),
                fatal(5, 9, "Extra content at the end of the document"));
    }

    @Test
    void recoverableErrorsKeepTheDocument() {
        LibxmlState st = internal();
        XmlDoc p = DomCore.loadXml(B, st, b("<p:r/>"), 0);
        assertEquals("<?xml version=\"1.0\"?>\n<p:r/>\n", s(DomCore.saveXml(B, p, null, 0, false)));
        assertEquals(List.of(err(2, 201, 5, "Namespace prefix p on r is not defined\n", 1)), errors(st));
        st.clearErrors();
        XmlDoc q = DomCore.loadXml(B, st, b("<a q:x=\"1\"/>"), 0);
        assertEquals("<?xml version=\"1.0\"?>\n<a q:x=\"1\"/>\n", s(DomCore.saveXml(B, q, null, 0, false)));
        assertEquals(List.of(err(2, 201, 11, "Namespace prefix q for x on a is not defined\n", 1)), errors(st));
        st.clearErrors();
        XmlDoc v = DomCore.loadXml(B, st, b("<?xml version=\"1.1\"?><a/>"), 0);
        assertEquals("<?xml version=\"1.1\"?>\n<a/>\n", s(DomCore.saveXml(B, v, null, 0, false)));
        assertEquals(List.of(err(1, 97, 20, "Unsupported version '1.1'\n", 1)), errors(st));
        assertThrows(IllegalArgumentException.class, () -> DomCore.loadXml(B, st, new byte[0], 0));
        st.clearErrors();
        assertNull(SimpleXmlCore.loadString(B, st, new byte[0], 0));
        assertEquals(List.of(), st.getErrors(), "simplexml_load_string('') is false without a libxml error");
    }

    // ---------------------------------------------------------------- per-request state

    @Test
    void libxmlStateIsPerRequestWithoutAmbientContext() {
        LibxmlState a = new LibxmlState();
        LibxmlState b = new LibxmlState();
        assertFalse(LibxmlCore.useInternalErrors(a, true));
        assertTrue(LibxmlCore.useInternalErrors(a, null));
        assertNull(SimpleXmlCore.loadString(B, a, b("<a><b></a>"), 0));
        assertEquals(2, LibxmlCore.getErrors(a).size());
        assertEquals("Premature end of data in tag a line 1\n", LibxmlCore.getLastError(a).message());
        assertEquals(List.of(), a.drainWarnings());
        // request b never saw a's errors, and its own go out as PHP warnings (internal errors off)
        assertEquals(List.of(), LibxmlCore.getErrors(b));
        assertNull(LibxmlCore.getLastError(b));
        assertNull(SimpleXmlCore.loadString(B, b, b("<a/><b/>"), 0));
        assertEquals(List.of(), LibxmlCore.getErrors(b));
        List<LibxmlError> warnings = b.drainWarnings();
        assertEquals(1, warnings.size());
        assertEquals("Extra content at the end of the document in Entity, line: 1", warnings.get(0).warningText());
        assertEquals(warnings.get(0), LibxmlCore.getLastError(b));
        assertEquals(List.of(), b.drainWarnings());
        assertEquals(2, LibxmlCore.getErrors(a).size(), "a untouched by b");
        // concurrent requests on other threads share nothing either
        int[] seen = new int[1];
        Thread t = new Thread(() -> {
            LibxmlState c = new LibxmlState();
            c.useInternalErrors(true);
            SimpleXmlCore.loadString(B, c, b("hello"), 0);
            seen[0] = c.getErrors().size();
        });
        t.start();
        try {
            t.join();
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
        assertEquals(1, seen[0]);
        assertEquals(2, LibxmlCore.getErrors(a).size());
        LibxmlCore.clearErrors(a);
        assertEquals(List.of(), LibxmlCore.getErrors(a));
        assertNull(LibxmlCore.getLastError(a));
        SimpleXmlCore.loadString(B, a, b("<a>"), 0);
        assertTrue(LibxmlCore.useInternalErrors(a, false));
        assertEquals(List.of(), LibxmlCore.getErrors(a), "turning internal errors off drops the queue");
        LibxmlCore.setExternalEntityLoader(a, "loader");
        a.reset();
        assertFalse(a.usesInternalErrors());
        assertNull(a.getLastError());
        assertNull(LibxmlCore.getExternalEntityLoader(a));
    }

    // ---------------------------------------------------------------- SimpleXML <-> DOM

    @Test
    void simpleXmlAndDomShareOneGraph() {
        LibxmlState st = internal();
        XmlNode root = SimpleXmlCore.loadString(B, st, b("<r><c>1</c><c>2</c></r>"), 0);
        XmlNode dom = SimpleXmlCore.exportDom(root);
        assertSame(root, dom, "dom_import_simplexml wraps the same node");
        assertSame(root, SimpleXmlCore.importDom(dom));
        assertSame(root, SimpleXmlCore.importDom(dom.ownerDocument()));
        // DOM mutation seen by SimpleXML (oracle: $dn->appendChild($doc->createElement('n','v')); $s->asXML())
        DomCore.appendChild(dom, DomCore.createElement(dom.ownerDocument(), b("n"), b("v")));
        assertEquals("<?xml version=\"1.0\"?>\n<r><c>1</c><c>2</c><n>v</n></r>\n", s(SimpleXmlCore.asXml(B, root)));
        assertEquals(3, SimpleXmlCore.count(root, null, false));
        assertEquals("2", s(SimpleXmlCore.stringValue(SimpleXmlCore.childrenNamed(root, b("c"), null, false).get(1))));
        // SimpleXML mutation seen by DOM
        XmlNode m = SimpleXmlCore.addChild(root, b("m"), b("w"), null);
        assertSame(m, DomCore.childNodes(dom).get(3));
        assertEquals("12vw", s(DomCore.textContent(dom)));
        SimpleXmlCore.addAttribute(root, b("k"), b("1"), null);
        assertEquals("1", s(DomCore.getAttribute(dom, b("k"))));
        assertNull(SimpleXmlCore.addAttribute(root, b("k"), b("2"), null), "Attribute already exists");
        DomCore.setAttribute(dom, b("k"), b("3"));
        assertEquals("3", s(SimpleXmlCore.stringValue(SimpleXmlCore.attribute(root, b("k"), null, false))));
        DomCore.removeChild(dom, DomCore.childNodes(dom).get(0));
        assertEquals("<?xml version=\"1.0\"?>\n<r k=\"3\"><c>2</c><n>v</n><m>w</m></r>\n",
                s(DomCore.saveXml(B, dom.ownerDocument(), null, 0, false)));
        // the adapter's wrapper slot is per node, so a second import finds the same PHP object
        Object wrapper = new Object();
        dom.wrapper = wrapper;
        assertSame(wrapper, SimpleXmlCore.exportDom(root).wrapper);
        assertEquals(List.of(), st.getErrors());
    }

    @Test
    void simpleXmlNamespaceFilters() {
        XmlNode r = SimpleXmlCore.loadString(B, internal(),
                b("<r xmlns=\"urn:d\" xmlns:p=\"urn:p\" a=\"1\" p:b=\"2\"><c/><p:c/><x:y xmlns:x=\"urn:x\"/></r>"), 0);
        assertEquals(List.of("c"), names(SimpleXmlCore.children(r, null, false)));
        assertEquals(List.of("p:c"), names(SimpleXmlCore.children(r, "urn:p", false)));
        assertEquals(List.of("p:c"), names(SimpleXmlCore.children(r, "p", true)));
        assertEquals(List.of("x:y"), names(SimpleXmlCore.children(r, "urn:x", false)));
        assertEquals(List.of("a"), names(SimpleXmlCore.attributes(r, null, false)));
        assertEquals(List.of("p:b"), names(SimpleXmlCore.attributes(r, "urn:p", false)));
        assertEquals("urn:d", r.namespaceUri());
        XmlNode added = SimpleXmlCore.addChild(r, b("q:z"), null, b("urn:q"));
        assertEquals("urn:q", added.namespaceUri());
        assertEquals("<q:z xmlns:q=\"urn:q\"/>", s(SimpleXmlCore.asXml(B, added)));
    }

    private static List<String> names(List<XmlNode> nodes) {
        List<String> out = new ArrayList<>();
        for (XmlNode n : nodes) {
            out.add(n.name());
        }
        return out;
    }

    @Test
    void domTreeOperations() {
        XmlDoc d = DomCore.loadXml(B, internal(), b("<r><a/><b/></r>"), 0);
        XmlNode r = d.documentElement();
        XmlNode a = r.firstChild();
        XmlNode b = r.lastChild();
        DomCore.insertBefore(r, b, a);
        assertEquals("<r><b/><a/></r>", s(DomCore.saveXml(B, d, r, 0, false)));
        XmlNode clone = DomCore.cloneNode(r, true);
        assertNull(clone.parent());
        DomCore.appendChild(a, clone);
        assertEquals("<r><b/><a><r><b/><a/></r></a></r>", s(DomCore.saveXml(B, d, r, 0, false)));
        assertEquals(2, DomCore.getElementsByTagName(d, b("a")).size());
        assertEquals(2, DomCore.getElementsByTagName(r, b("b")).size());
        assertEquals(List.of("b", "a", "r", "b", "a"), names(DomCore.getElementsByTagName(d, b("*"))).subList(1, 6));
        DomException loop = assertThrows(DomException.class, () -> DomCore.appendChild(a, r));
        assertEquals(DomException.HIERARCHY_REQUEST_ERR, loop.code);
        assertEquals("Hierarchy Request Error", loop.getMessage());
        XmlDoc other = DomCore.createDocument(b("1.0"), b(""));
        DomException wrong = assertThrows(DomException.class, () -> DomCore.appendChild(r, other.createElement("z")));
        assertEquals(DomException.WRONG_DOCUMENT_ERR, wrong.code);
        XmlNode imported = DomCore.importNode(other, r, true);
        DomCore.appendChild(other, imported);
        assertEquals("<?xml version=\"1.0\"?>\n<r><b/><a><r><b/><a/></r></a></r>\n", s(DomCore.saveXml(B, other, null, 0, false)));
        assertSame(a, DomCore.replaceChild(r, DomCore.createTextNode(d, b("t")), a));
        assertEquals("<r><b/>t</r>", s(DomCore.saveXml(B, d, r, 0, false)));
        assertEquals("#text", s(DomCore.nodeName(r.lastChild())));
        assertThrows(DomException.class, () -> DomCore.createElement(d, b("1x"), null));
        assertThrows(DomException.class, () -> DomCore.saveXml(B, d, imported, 0, false));
        DomCore.setTextContent(r, b("x<y"));
        assertEquals("<r>x&lt;y</r>", s(DomCore.saveXml(B, d, r, 0, false)));
    }

    // ---------------------------------------------------------------- backend selection

    @Test
    void backendSelection() {
        assertEquals("java", XmlBackend.select("java").name());
        assertEquals("java", XmlBackend.select(null).name());
        assertEquals("java", XmlBackend.select("auto").name(), "libxml2 provider is registered but unavailable");
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> XmlBackend.select("libxml2"));
        assertTrue(e.getMessage().contains("b1.xml.backend=libxml2"));
        assertTrue(B.parseHtml(b("<p>"), 0, new LibxmlState(), null).isHtml());
        XmlBackend xmlOnly = new XmlBackend() {
            @Override
            public String name() {
                return "stub";
            }

            @Override
            public XmlDoc parseXml(byte[] source, int options, LibxmlState state, String uri) {
                return null;
            }
        };
        assertThrows(UnsupportedOperationException.class, () -> xmlOnly.parseHtml(b("<p>"), 0, new LibxmlState(), null));
        XmlDoc doc = new XmlDoc();
        int[] closed = new int[1];
        doc.nativeHandle = () -> closed[0]++;
        doc.close();
        doc.close();
        assertEquals(1, closed[0]);
        assertTrue(doc.isClosed());
    }

    // ---------------------------------------------------------------- robustness

    @Test
    void everyPrefixAndMutationOfTheSamplesTerminatesCleanly() {
        List<String> samples = List.of(
                "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"no\"?>\n<!DOCTYPE r PUBLIC \"p\" \"s\" [<!ENTITY e \"v&#65;\"><!-- c -->"
                        + "<!ATTLIST r a CDATA #IMPLIED>%pe;]>\n<r xmlns=\"urn:d\" xmlns:p=\"urn:p\" a='1' p:b=\"&lt;&e;\"><p:c>x&amp;&#x42;&e;</p:c>"
                        + "<![CDATA[z]]><!--c--><?pi d?><e/>\u00e9</r><!--after-->",
                "<a><b x=1></b><1/><!-- x -- y --><?xml x?>&#0;&foo;]]></a>junk");
        for (String sample : samples) {
            for (int options : new int[] {0, XmlOptions.LIBXML_RECOVER | XmlOptions.LIBXML_NOBLANKS | XmlOptions.LIBXML_NOCDATA,
                    XmlOptions.LIBXML_NOENT}) {
                byte[] all = b(sample);
                for (int n = 1; n <= all.length; n++) {
                    byte[] prefix = java.util.Arrays.copyOf(all, n);
                    XmlDoc d = B.parseXml(prefix, options, internal(), null);
                    if (d != null) {
                        B.serialize(d, null, 0, true);
                    }
                }
                java.util.Random random = new java.util.Random(42);
                String alphabet = "<>&;\"'/!?[]-x \n\u00c3";
                for (int k = 0; k < 500; k++) {
                    byte[] m = all.clone();
                    m[random.nextInt(m.length)] = (byte) alphabet.charAt(random.nextInt(alphabet.length()));
                    XmlDoc d = B.parseXml(m, options, internal(), null);
                    if (d != null) {
                        B.serialize(d, null, 0, false);
                    }
                }
            }
        }
    }

    // ---------------------------------------------------------------- static gates

    @Test
    void b1LintFindsNoViolationsInTheXmlCore() throws IOException, URISyntaxException {
        Path location = Path.of(XmlNode.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        java.nio.file.FileSystem jarFs = Files.isDirectory(location) ? null : java.nio.file.FileSystems.newFileSystem(location);
        List<String> violations = new ArrayList<>();
        int count = 0;
        try {
            Path classes = (jarFs == null ? location : jarFs.getPath("/")).resolve("pl/codeloom/php/core/xml");
            try (Stream<Path> walk = Files.walk(classes)) {
                for (Path f : walk.filter(p -> p.toString().endsWith(".class")).toList()) {
                    count++;
                    violations.addAll(B1Lint.inspect(Files.readAllBytes(f), B1Lint.Kind.RUNTIME));
                }
            }
        } finally {
            if (jarFs != null) jarFs.close();
        }
        assertTrue(count >= 15, "classes found: " + count);
        assertEquals(List.of(), violations);
    }

    @Test
    void sourcesStayTruffleFreeAmbientFreeAndLf() throws IOException {
        Path src = Path.of("../php-core/src/main/java/pl/codeloom/php/core/xml");
        Pattern localVar = Pattern.compile("(^|[\\s(;])var\\s+\\w+\\s*[=:]");
        List<String> problems = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(src)) {
            for (Path f : walk.filter(p -> p.toString().endsWith(".java")).toList()) {
                byte[] bytes = Files.readAllBytes(f);
                String text = new String(bytes, StandardCharsets.UTF_8);
                for (String banned : List.of("com.oracle.truffle", "org.graalvm", "ThreadLocal", "ScopedValue")) {
                    if (text.contains(banned)) {
                        problems.add(f.getFileName() + ": " + banned);
                    }
                }
                if (localVar.matcher(text).find()) {
                    problems.add(f.getFileName() + ": var");
                }
                for (byte x : bytes) {
                    if (x == '\r') {
                        problems.add(f.getFileName() + ": CR");
                        break;
                    }
                }
            }
        }
        assertEquals(List.of(), problems);
    }
}
