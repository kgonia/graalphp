<?php
// Tolerant HTML 4 + WordPress patterns + DOMXPath
libxml_use_internal_errors(true);
$html = '<?xml encoding="utf-8" ?><div class="post"><p>Hello &mdash; <b>world</b><p>Second <a href="https://example.com/?a=1&b=2">link</a></div>';
$doc = new DOMDocument();
$doc->loadHTML($html, LIBXML_HTML_NOIMPLIED | LIBXML_HTML_NODEFDTD);
libxml_clear_errors();
echo "html fragment:\n" . $doc->saveHTML();

// Full HTML with implied html/body and default DOCTYPE
$doc2 = new DOMDocument();
$doc2->loadHTML('<p>First<p>Second<br><input disabled>');
libxml_clear_errors();
echo "html full:\n" . $doc2->saveHTML();

// XPath 1.0 queries & evaluate
$xml = new DOMDocument();
$xml->loadXML('<feed xmlns="http://www.w3.org/2005/Atom" xmlns:dc="http://purl.org/dc/elements/1.1/">
  <title>Blog</title>
  <entry id="e1"><title>First</title><dc:creator>Alice</dc:creator><views>10</views></entry>
  <entry id="e2"><title>Second</title><dc:creator>Bob</dc:creator><views>25</views></entry>
</feed>');
$xp = new DOMXPath($xml);
$xp->registerNamespace('a', 'http://www.w3.org/2005/Atom');
$xp->registerNamespace('dc', 'http://purl.org/dc/elements/1.1/');

$entries = $xp->query('//a:entry');
echo "entries=" . $entries->length . "\n";
foreach ($entries as $i => $entry) {
    $t = $xp->evaluate('string(a:title)', $entry);
    $c = $xp->evaluate('string(dc:creator)', $entry);
    echo "[$i] $t by $c\n";
}
echo "sum=" . $xp->evaluate('sum(//a:views)') . " bool=" . (int)$xp->evaluate('count(//a:entry) = 2') . "\n";
echo "quote1=" . DOMXPath::quote("hello") . " quote2=" . DOMXPath::quote("it's") . " quote3=" . DOMXPath::quote("a'b\"c") . "\n";

// registerPhpFunctions & registerPhpFunctionNS
$xp->registerNamespace('php', 'http://php.net/xpath');
$xp->registerPhpFunctions(['strtoupper']);
echo "phpfn=" . $xp->evaluate("php:functionString('strtoupper', //a:entry[1]/a:title)") . "\n";
$xp->registerNamespace('my', 'urn:my');
$xp->registerPhpFunctionNS('urn:my', 'double', function ($n) { return $n * 2; });
echo "nsfn=" . $xp->evaluate('my:double(sum(//a:views))') . "\n";

// Invalid XPath expression with internal errors off
libxml_use_internal_errors(false);
$bad = $xp->query('///');
echo "bad query: " . var_export($bad, true) . "\n";
