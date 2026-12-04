package pl.codeloom.php.b1;

import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;
import pl.codeloom.php.b1.runtime.B1Callable;
import pl.codeloom.php.b1.runtime.B1InternalObject;
import pl.codeloom.php.b1.runtime.B1Object;
import pl.codeloom.php.b1.runtime.B1RequestContext;
import pl.codeloom.php.core.xml.XmlDoc;
import pl.codeloom.php.ir.PhpIrLowerer;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * End-to-end B1 runtime tests for W4-XML (XML-4): PHP 8.5.13 oracle fixtures at budgets 7500 and 220, 3-request
 * snapshot restore isolation, D17 refcounting & native-handle teardown, file I/O, external entity loader, and
 * engine-level XmlBackend selection.
 */
class W4XmlB1Test {
    private static final Path XML_FIXTURES = Path.of("src/test/resources/b1/xml");
    private static final int[] BUDGETS = {7500, 220};

    private static String run(String name, String source, int budget) {
        var out = new ByteArrayOutputStream();
        var ctx = new B1RequestContext(out);
        var unit = PhpIrLowerer.lowerB1File(name, source.getBytes(StandardCharsets.UTF_8), f -> false, c -> false);
        ctx.runScript(B1Compiler.compileB1(unit, ctx, budget).entry());
        assertClean(ctx, name + " (budget=" + budget + ")");
        return out.toString(StandardCharsets.UTF_8);
    }

    private static B1Callable compile(B1RequestContext ctx, String name, String source, int budget) {
        var unit = PhpIrLowerer.lowerB1File(name, source.getBytes(StandardCharsets.UTF_8), f -> false, c -> false);
        return B1Compiler.compileB1(unit, ctx, budget).entry();
    }

    private static void runEntry(B1RequestContext ctx, B1Callable entry) {
        B1Object.release(ctx, entry.invoke0(ctx, null));
    }

    private static void assertClean(B1RequestContext ctx, String label) {
        assertEquals(0, ctx.liveDestructibleCount(), label + ": live destructibles");
        assertEquals(0, ctx.gcRootCount(), label + ": GC roots");
        assertEquals(0, ctx.builtinState().liveXmlDocCount(), label + ": live XmlDocs");
        assertFalse(ctx.builtinState().core().holdsNative(), label + ": holdsNative");
        assertFalse(ctx.builtinState().core().holdsHandles(), label + ": holdsHandles");
    }

    /** Every w4_xml_*.php oracle fixture matches PHP 8.5.13 byte-for-byte at BOTH budgets 7500 and 220. */
    @TestFactory
    Stream<DynamicTest> oracleFixturesMatchPhpAt7500And220() throws IOException {
        List<Path> scripts;
        try (Stream<Path> files = Files.list(XML_FIXTURES)) {
            scripts = files.filter(p -> p.getFileName().toString().matches("w4_xml_.*\\.php")).sorted().toList();
        }
        assertFalse(scripts.isEmpty(), "expected w4_xml_*.php fixtures");
        return scripts.stream().flatMap(script -> {
            String name = script.getFileName().toString().replaceFirst("\\.php$", "");
            return Stream.of(7500, 220).map(budget -> DynamicTest.dynamicTest(name + " [budget=" + budget + "]", () -> {
                String source = Files.readString(script, StandardCharsets.UTF_8);
                String expected = Files.readString(XML_FIXTURES.resolve(name + ".stdout"), StandardCharsets.UTF_8);
                assertEquals(expected, run("/fixtures/" + name + ".php", source, budget), name);
            }));
        });
    }

    /**
     * 3 snapshot-restored requests at budgets 7500 and 220: libxml state, entity loader closures (with destructible
     * captures), streams contexts, DOM/SimpleXML graphs and cycles are cleanly isolated and torn down between requests,
     * leaving 0 live destructibles and 0 live XmlDocs.
     */
    @Test
    void threeSnapshotRestoredRequestsIsolateLibxmlAndLeakZeroDestructibles() {
        for (int budget : BUDGETS) {
            var out = new ByteArrayOutputStream();
            var seed = new B1RequestContext(out);
            var cache = new B1CodeCache();
            seed.shareCode(cache);
            runEntry(seed, compile(seed, "seed.php", "<?php $seedReady = true;", budget));
            var snapshot = seed.freezePureData();
            seed.shutdown();
            assertClean(seed, "seed budget=" + budget);

            var reqOut = new ByteArrayOutputStream();
            var ctx = new B1RequestContext(reqOut);
            ctx.shareCode(cache);

            // Request 1: dirty libxml state, install destructible entity loader, create DOM cycle, leave globals
            var req1 = compile(ctx, "req1.php", """
                    <?php
                    class LoaderGuard {
                        public function __destruct() { echo "[guard-freed]"; }
                    }
                    libxml_use_internal_errors(true);
                    $g = new LoaderGuard();
                    libxml_set_external_entity_loader(function ($pub, $sys, $ctx) use ($g) { return null; });
                    $sc = stream_context_create();
                    libxml_set_streams_context($sc);
                    $d = new DOMDocument();
                    $d->loadXML('<a><b></a>');
                    $d->self = $d;
                    echo "r1:errs=" . count(libxml_get_errors()) . "|";
                    """, budget);
            var req2 = compile(ctx, "req2.php", """
                    <?php
                    $wasInternal = libxml_use_internal_errors();
                    $errs = count(libxml_get_errors());
                    $last = libxml_get_last_error();
                    $loader = libxml_get_external_entity_loader();
                    $d = new DOMDocument();
                    $d->loadXML('<ok><v>2</v></ok>');
                    $xp = new DOMXPath($d);
                    echo "r2:int=" . (int)$wasInternal . ",errs=" . $errs . ",last=" . (int)($last === false)
                        . ",loader=" . (int)($loader === null) . ",v=" . $xp->evaluate('string(//v)') . "|";
                    """, budget);
            var req3 = compile(ctx, "req3.php", """
                    <?php
                    $s = simplexml_load_string('<feed><item>A</item><item>B</item></feed>');
                    $dom = dom_import_simplexml($s);
                    $s->item[] = 'C';
                    echo "r3:cnt=" . $dom->childNodes->length . ",json=" . json_encode($s) . "|";
                    """, budget);

            // Execute 3 snapshot-restored requests sequentially on the same context
            ctx.restoreFrom(snapshot);
            runEntry(ctx, req1);
            assertEquals(1, ctx.liveDestructibleCount(), "guard alive during req1");

            ctx.restoreFrom(snapshot);
            assertEquals(0, ctx.liveDestructibleCount(), "req1 guard freed on restoreFrom (budget=" + budget + ")");
            assertEquals(0, ctx.builtinState().liveXmlDocCount(), "req1 XmlDocs freed on restoreFrom");
            runEntry(ctx, req2);

            ctx.restoreFrom(snapshot);
            assertEquals(0, ctx.liveDestructibleCount(), "req2 0 live destructibles");
            assertEquals(0, ctx.builtinState().liveXmlDocCount(), "req2 XmlDocs freed");
            runEntry(ctx, req3);

            ctx.shutdown();
            assertClean(ctx, "after 3 requests budget=" + budget);
            assertEquals(
                    "r1:errs=2|[guard-freed]r2:int=0,errs=0,last=1,loader=1,v=2|r3:cnt=3,json={\"item\":[\"A\",\"B\",\"C\"]}|",
                    reqOut.toString(StandardCharsets.UTF_8),
                    "budget=" + budget);
        }
    }

    /** D17 refcounting: child wrappers, detached subtrees, collections, and SimpleXML keep XmlDoc alive until last dies. */
    @Test
    void d17RefcountingKeepsXmlDocAliveAndClosesWhenLastWrapperDies() {
        var out = new ByteArrayOutputStream();
        var ctx = new B1RequestContext(out);

        runEntry(ctx, compile(ctx, "step1.php", """
                <?php
                $doc = new DOMDocument();
                $doc->loadXML('<root><child id="c1">hello</child><other/></root>');
                $root = $doc->documentElement;
                $child = $root->firstChild;
                $list = $doc->getElementsByTagName('child');
                $sxe = simplexml_import_dom($doc);
                """, 7500));
        assertEquals(1, ctx.builtinState().liveXmlDocCount());
        XmlDoc rawDoc = extractDoc(ctx, "doc");
        assertNotNull(rawDoc);
        assertFalse(rawDoc.isClosed());

        // Drop $doc, $root, $list, $sxe: $child alone keeps XmlDoc alive (even after detaching!)
        runEntry(ctx, compile(ctx, "step2.php", """
                <?php
                $detached = $root->removeChild($child);
                unset($doc, $root, $child, $list, $sxe);
                echo "detached=" . $detached->textContent;
                """, 7500));
        assertEquals("detached=hello", out.toString(StandardCharsets.UTF_8));
        assertEquals(1, ctx.builtinState().liveXmlDocCount(), "detached wrapper keeps XmlDoc alive");
        assertFalse(rawDoc.isClosed(), "XmlDoc must not close while detached wrapper is live");

        // Drop the very last wrapper ($detached): XmlDoc closes immediately (D17) and wrapper slots clear!
        runEntry(ctx, compile(ctx, "step3.php", "<?php unset($detached);", 7500));
        assertEquals(0, ctx.builtinState().liveXmlDocCount(), "0 live XmlDocs once last wrapper dies");
        assertTrue(rawDoc.isClosed(), "XmlDoc.close() must run deterministically when last wrapper dies");
        assertNull(rawDoc.wrapper, "document wrapper slot cleared");

        // loadXML replacing an existing doc closes the old doc immediately
        runEntry(ctx, compile(ctx, "step4.php", """
                <?php
                $d2 = new DOMDocument();
                $d2->loadXML('<first/>');
                """, 7500));
        XmlDoc firstDoc = extractDoc(ctx, "d2");
        assertFalse(firstDoc.isClosed());
        runEntry(ctx, compile(ctx, "step5.php", "<?php $d2->loadXML('<second/>');", 7500));
        assertTrue(firstDoc.isClosed(), "replaced XmlDoc closed immediately when unreferenced");
        assertEquals(1, ctx.builtinState().liveXmlDocCount());

        // Reference cycle with DOMDocument collected by cycle collector
        runEntry(ctx, compile(ctx, "step6.php", """
                <?php
                $d2->self = $d2;
                unset($d2);
                gc_collect_cycles();
                """, 7500));
        assertEquals(0, ctx.builtinState().liveXmlDocCount(), "cycle-collected DOMDocument closes XmlDoc");

        ctx.shutdown();
        assertClean(ctx, "d17Refcounting");
    }

    /** A document holding a backend nativeHandle refuses freezePureData until its last wrapper dies. */
    @Test
    void nativeHandleDocRefusesSnapshotUntilLastWrapperDies() {
        var ctx = new B1RequestContext(new ByteArrayOutputStream());
        AtomicInteger closes = new AtomicInteger();

        runEntry(ctx, compile(ctx, "native1.php", """
                <?php
                $doc = new DOMDocument();
                $doc->loadXML('<n><a/></n>');
                $a = $doc->documentElement->firstChild;
                """, 7500));
        XmlDoc xmlDoc = extractDoc(ctx, "doc");
        xmlDoc.nativeHandle = () -> closes.incrementAndGet();
        ctx.builtinState().core().libxml.registerNativeDoc(xmlDoc);

        assertTrue(ctx.builtinState().core().holdsHandles());
        assertThrows(IllegalArgumentException.class, ctx::freezePureData);

        // Dropping $doc alone keeps native handle alive because $a still holds DocRef
        runEntry(ctx, compile(ctx, "native2.php", "<?php unset($doc);", 7500));
        assertEquals(0, closes.get(), "native handle must stay open while $a is alive");
        assertTrue(ctx.builtinState().core().holdsHandles());

        // Dropping $a closes nativeHandle immediately -> freezePureData now succeeds!
        runEntry(ctx, compile(ctx, "native3.php", "<?php unset($a);", 7500));
        assertEquals(1, closes.get(), "nativeHandle closed exactly once when last wrapper died");
        assertFalse(ctx.builtinState().core().holdsHandles());
        assertNotNull(ctx.freezePureData());

        ctx.shutdown();
        assertClean(ctx, "nativeHandleDoc");
    }

    /** File I/O entry points: DOMDocument::save/load/saveHTMLFile/loadHTMLFile, simplexml_load_file, asXML($file). */
    @Test
    void fileEntryPointsWorkThroughStreamLayer(@TempDir Path tempDir) throws IOException {
        Path xmlFile = tempDir.resolve("sample.xml");
        Path htmlFile = tempDir.resolve("sample.html");
        Path sxeFile = tempDir.resolve("sxe.xml");
        String php = """
                <?php
                $d = new DOMDocument('1.0', 'UTF-8');
                $d->loadXML('<cfg><env>prod</env></cfg>');
                $n = $d->save(%s);
                $d2 = new DOMDocument();
                $ok = $d2->load(%s);
                echo "xml:" . (int)($n > 0) . ":" . (int)$ok . ":" . $d2->documentElement->firstChild->textContent . "\\n";

                $h = new DOMDocument();
                $h->loadHTML('<p>Hi</p>', LIBXML_HTML_NOIMPLIED | LIBXML_HTML_NODEFDTD);
                $hn = $h->saveHTMLFile(%s);
                $h2 = new DOMDocument();
                $hok = $h2->loadHTMLFile(%s, LIBXML_HTML_NOIMPLIED | LIBXML_HTML_NODEFDTD);
                echo "html:" . (int)($hn > 0) . ":" . (int)$hok . ":" . trim($h2->saveHTML()) . "\\n";

                $s = simplexml_load_file(%s);
                $saved = $s->asXML(%s);
                $s2 = new SimpleXMLElement(%s, 0, true);
                echo "sxe:" . (int)$saved . ":" . $s2->env . "\\n";
                """.formatted(
                phpString(xmlFile), phpString(xmlFile),
                phpString(htmlFile), phpString(htmlFile),
                phpString(xmlFile), phpString(sxeFile), phpString(sxeFile));

        String actual = run("file_io.php", php, 7500);
        assertEquals("xml:1:1:prod\nhtml:1:1:<p>Hi</p>\nsxe:1:prod\n", actual);
    }

    /** External entity loader callback resolves entities when LIBXML_DTDLOAD | LIBXML_NOENT; default blocks XXE. */
    @Test
    void externalEntityLoaderCallbackAndXxeProtection() {
        String php = """
                <?php
                $xml = '<!DOCTYPE root [<!ENTITY ext SYSTEM "http://example.com/secret.ent">]><root>&ext;</root>';
                libxml_use_internal_errors(true);
                $d1 = new DOMDocument();
                $d1->loadXML($xml, LIBXML_DTDLOAD | LIBXML_NOENT);
                echo "default:" . $d1->documentElement->textContent . "\\n";

                $cb = function ($pub, $sys, $context) {
                    if ($sys === 'http://example.com/secret.ent') {
                        $fp = fopen('php://memory', 'r+');
                        fwrite($fp, 'LOADED_OK');
                        rewind($fp);
                        return $fp;
                    }
                    return null;
                };
                libxml_set_external_entity_loader($cb);
                echo "sameLoader:" . (int)(libxml_get_external_entity_loader() === $cb) . "\\n";
                $d2 = new DOMDocument();
                $d2->loadXML($xml, LIBXML_DTDLOAD | LIBXML_NOENT);
                echo "custom:" . $d2->documentElement->textContent . "\\n";
                libxml_set_external_entity_loader(null);
                echo "cleared:" . (int)(libxml_get_external_entity_loader() === null) . "\\n";
                """;
        String actual = run("entity_loader.php", php, 7500);
        assertEquals("default:\nsameLoader:1\ncustom:LOADED_OK\ncleared:1\n", actual);
    }

    /** var_dump() of LibXMLError and SimpleXMLElement matches PHP 8.5.13 byte-for-byte. */
    @Test
    void varDumpOfLibxmlErrorAndSimpleXmlMatchesOracle() {
        String expected = """
                object(LibXMLError)#1 (6) {
                  ["level"]=>
                  int(3)
                  ["code"]=>
                  int(77)
                  ["column"]=>
                  int(11)
                  ["message"]=>
                  string(38) "Premature end of data in tag a line 1
                "
                  ["file"]=>
                  string(0) ""
                  ["line"]=>
                  int(1)
                }
                object(SimpleXMLElement)#1 (3) {
                  ["@attributes"]=>
                  array(1) {
                    ["id"]=>
                    string(1) "1"
                  }
                  ["item"]=>
                  array(2) {
                    [0]=>
                    string(1) "A"
                    [1]=>
                    string(1) "B"
                  }
                  ["empty"]=>
                  object(SimpleXMLElement)#2 (0) {
                  }
                }
                """;
        String php = """
                <?php
                libxml_use_internal_errors(true);
                simplexml_load_string('<a><b></a>');
                $e = libxml_get_last_error();
                var_dump($e);
                unset($e);
                libxml_clear_errors();
                $s = simplexml_load_string('<r id="1"><item>A</item><item>B</item><empty/></r>');
                var_dump($s);
                """;
        assertEquals(expected, run("vardump.php", php, 7500));
    }

    /** Engine-level XmlBackend.select() is shared across requests on one B1CodeCache. */
    @Test
    void engineLevelXmlBackendIsSharedAcrossContexts() {
        var cache = new B1CodeCache();
        var ctx1 = new B1RequestContext(new ByteArrayOutputStream());
        var ctx2 = new B1RequestContext(new ByteArrayOutputStream());
        ctx1.shareCode(cache);
        ctx2.shareCode(cache);
        assertSame(cache.xmlBackend(), ctx1.xmlBackend());
        assertSame(ctx1.xmlBackend(), ctx2.xmlBackend());
        assertEquals("java", ctx1.xmlBackend().name());
        ctx1.shutdown();
        ctx2.shutdown();
    }

    /** Unimplemented XML-5+ methods throw a catchable PHP Error naming their TODO (never silently wrong). */
    @Test
    void unimplementedXml5MethodsThrowPhpError() {
        String php = """
                <?php
                $d = new DOMDocument();
                $d->loadXML('<a/>');
                foreach ([
                    function () use ($d) { $d->validate(); },
                    function () use ($d) { $d->schemaValidate('a.xsd'); },
                    function () use ($d) { $d->documentElement->C14N(); },
                ] as $fn) {
                    try {
                        $fn();
                        echo "FAIL\\n";
                    } catch (Error $e) {
                        echo (str_contains($e->getMessage(), 'TODO(XML-5+)') ? 'OK' : 'BAD:' . $e->getMessage()) . "\\n";
                    }
                }
                """;
        assertEquals("OK\nOK\nOK\n", run("todo_errors.php", php, 7500));
    }

    /**
     * PHP 8.5.13 oracle regression test covering P1-1 (registerNodeClass preserved across loadXML/loadHTML/clone),
     * P1-2 (registerNodeClass validation Error/TypeError/ValueError), P1-4 (SimpleXML write-context auto-create
     * placeholders), and P2-4 (setAttributeNode/setAttributeNodeNS adopting standalone DOMAttr), verified at budgets
     * 7500 and 220 across 3 snapshot-restored requests with 0 live destructibles.
     */
    @Test
    void reviewFixR1RegressionsMatchPhp85OracleAcrossBudgetsAndRestores() {
        String php = """
                <?php
                class MyEl extends DOMElement {}
                class Other {}
                abstract class AbsEl extends DOMElement {}

                // P1-1: registerNodeClass preserved across loadXML, loadHTML, clone, and cleared with null
                $d = new DOMDocument();
                $d->registerNodeClass('DOMElement', 'MyEl');
                $d->loadXML('<r><c/></r>');
                echo "p1_1_xml:" . get_class($d->documentElement) . "," . get_class($d->documentElement->firstChild) . "\\n";
                $d->loadHTML('<p>hi</p>', LIBXML_HTML_NOIMPLIED | LIBXML_HTML_NODEFDTD);
                echo "p1_1_html:" . get_class($d->documentElement) . "\\n";
                $c = clone $d;
                echo "p1_1_clone:" . get_class($c->documentElement) . "\\n";
                $d->registerNodeClass('DOMElement', null);
                echo "p1_1_clear:" . get_class($d->createElement('z')) . "\\n";

                // P1-2: registerNodeClass validation errors
                $d2 = new DOMDocument();
                $d2->loadXML('<r/>');
                foreach ([['DOMElement', 'Other'], ['DOMElement', 'Nope'], ['Nope', 'MyEl'], ['DOMText', 'MyEl'], ['DOMElement', 'AbsEl']] as [$b, $e]) {
                    try {
                        $d2->registerNodeClass($b, $e);
                        echo "OK\\n";
                    } catch (Throwable $t) {
                        echo get_class($t) . ": " . $t->getMessage() . "\\n";
                    }
                }

                // P1-4: SimpleXML write-context auto-create placeholders
                $x = simplexml_load_string('<r><e/></r>');
                $x->a->b = 'two';
                echo trim($x->asXML()) . "\\n";

                $x = simplexml_load_string('<r><e/></r>');
                $x->a->b->c = 'deep';
                echo trim($x->asXML()) . "\\n";

                $x = simplexml_load_string('<r><e/></r>');
                $x->n['attr'] = 'v';
                echo trim($x->asXML()) . "\\n";

                $x = simplexml_load_string('<r><e/></r>');
                $x->k->l[] = 'x';
                echo trim($x->asXML()) . "\\n";

                $x = simplexml_load_string('<r><e/></r>');
                $t = $x->missing;
                $t->child = 'via-temp';
                echo trim($x->asXML()) . "\\n";

                $x = new SimpleXMLElement('<urlset/>');
                $u = $x->addChild('url');
                $u->loc = 'https://x/1';
                $x->url[1]->loc = 'https://x/2';
                echo trim($x->asXML()) . "\\n";

                $x = simplexml_load_string('<r/>');
                $x->a[0]['k'] = 'v';
                echo trim($x->asXML()) . "\\n";

                // P2-4: setAttributeNode and setAttributeNodeNS adopting standalone DOMAttr
                $attr = new DOMAttr('k', 'val');
                (function () use ($attr) {
                    $doc = new DOMDocument();
                    $doc->loadXML('<r/>');
                    $doc->documentElement->setAttributeNode($attr);
                })();
                echo "p2_4:" . $attr->ownerElement->nodeName . ":" . trim($attr->ownerDocument->saveXML()) . "\\n";

                $attrNs = new DOMAttr('p', 'q');
                (function () use ($attrNs) {
                    $doc = new DOMDocument();
                    $doc->loadXML('<r/>');
                    $doc->documentElement->setAttributeNodeNS($attrNs);
                })();
                echo "p2_4_ns:" . $attrNs->ownerElement->nodeName . ":" . trim($attrNs->ownerDocument->saveXML()) . "\\n";
                """;
        String expected = """
                p1_1_xml:MyEl,MyEl
                p1_1_html:MyEl
                p1_1_clone:MyEl
                p1_1_clear:DOMElement
                Error: DOMDocument::registerNodeClass(): Argument #2 ($extendedClass) must be a class name derived from DOMElement or null, Other given
                TypeError: DOMDocument::registerNodeClass(): Argument #2 ($extendedClass) must be a valid class name or null, Nope given
                TypeError: DOMDocument::registerNodeClass(): Argument #1 ($baseClass) must be a class name derived from DOMNode, Nope given
                Error: DOMDocument::registerNodeClass(): Argument #2 ($extendedClass) must be a class name derived from DOMText or null, MyEl given
                ValueError: DOMDocument::registerNodeClass(): Argument #2 ($extendedClass) must not be an abstract class
                <?xml version="1.0"?>
                <r><e/><a><b>two</b></a></r>
                <?xml version="1.0"?>
                <r><e/><a><b><c>deep</c></b></a></r>
                <?xml version="1.0"?>
                <r><e/><n attr="v"/></r>
                <?xml version="1.0"?>
                <r><e/><k><l>x</l></k></r>
                <?xml version="1.0"?>
                <r><e/></r>
                <?xml version="1.0"?>
                <urlset><url><loc>https://x/1</loc></url><url><loc>https://x/2</loc></url></urlset>
                <?xml version="1.0"?>
                <r><a k="v"/></r>
                p2_4:r:<?xml version="1.0"?>
                <r k="val"/>
                p2_4_ns:r:<?xml version="1.0"?>
                <r p="q"/>
                """;
        for (int budget : BUDGETS) {
            var seedOut = new ByteArrayOutputStream();
            var seed = new B1RequestContext(seedOut);
            var cache = new B1CodeCache();
            seed.shareCode(cache);
            runEntry(seed, compile(seed, "r1_seed.php", "<?php $r1Seed = 1;", budget));
            var snapshot = seed.freezePureData();
            seed.shutdown();
            assertClean(seed, "r1 seed budget=" + budget);

            var reqOut = new ByteArrayOutputStream();
            var ctx = new B1RequestContext(reqOut);
            ctx.shareCode(cache);
            B1Callable entry = compile(ctx, "r1_regressions.php", php, budget);
            for (int req = 1; req <= 3; req++) {
                reqOut.reset();
                ctx.restoreFrom(snapshot);
                assertClean(ctx, "r1 before req " + req + " budget=" + budget);
                runEntry(ctx, entry);
                assertEquals(expected, reqOut.toString(StandardCharsets.UTF_8),
                        "r1 req " + req + " budget=" + budget);
            }
            ctx.shutdown();
            assertClean(ctx, "r1 after 3 requests budget=" + budget);
        }
    }

    @Test
    void domElementNodeValueMatchesPhp85Oracle() throws Exception {
        // R2 N-P1-1: DOMNode::$nodeValue on DOMElement returns xmlNodeGetContent (same as textContent),
        // while DOMDocument::$nodeValue remains null.
        String php = """
                <?php
                $d = new DOMDocument();
                $d->loadXML('<r><a>q</a><empty/><nested>x<b>y</b>z</nested></r>');
                var_dump($d->nodeValue);
                var_dump($d->documentElement->nodeValue);
                var_dump($d->getElementsByTagName('a')->item(0)->nodeValue);
                var_dump($d->getElementsByTagName('empty')->item(0)->nodeValue);
                var_dump($d->getElementsByTagName('nested')->item(0)->nodeValue);
                var_dump($d->createElement('z', 'zz')->nodeValue);
                $xp = new DOMXPath($d);
                var_dump($xp->query('//a')->item(0)->nodeValue);
                """;
        String expected = """
                NULL
                string(4) "qxyz"
                string(1) "q"
                string(0) ""
                string(3) "xyz"
                string(2) "zz"
                string(1) "q"
                """;
        for (int budget : BUDGETS) {
            var out = new ByteArrayOutputStream();
            var ctx = new B1RequestContext(out);
            runEntry(ctx, compile(ctx, "r2_node_value.php", php, budget));
            assertEquals(expected, out.toString(StandardCharsets.UTF_8), "budget=" + budget);
            ctx.shutdown();
            assertClean(ctx, "r2_node_value budget=" + budget);
        }
    }

    private static String phpString(Path path) {
        String s = path.toAbsolutePath().toString().replace("\\", "\\\\").replace("'", "\\'");
        return "'" + s + "'";
    }

    /** Extracts the underlying XmlDoc from a DOMDocument PHP global for D17 white-box assertions. */
    private static XmlDoc extractDoc(B1RequestContext ctx, String globalName) {
        B1InternalObject obj = (B1InternalObject) ctx.globalValue(globalName);
        Object handle = obj.internal();
        try {
            var field = handle.getClass().getDeclaredField("node");
            field.setAccessible(true);
            return (XmlDoc) field.get(handle);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }
}
