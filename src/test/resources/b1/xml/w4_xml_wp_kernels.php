<?php
// WordPress / WooCommerce realistic XML idioms

// 1. WordPress oEmbed XML parsing (class-wp-oembed.php)
$oembedXml = '<?xml version="1.0" encoding="utf-8" standalone="yes"?>
<oembed>
  <version>1.0</version>
  <type>video</type>
  <provider_name>Example</provider_name>
  <title>Demo &amp; Guide</title>
  <width>640</width>
  <height>360</height>
  <html>&lt;iframe src=&quot;https://example.com/embed/1&quot;&gt;&lt;/iframe&gt;</html>
</oembed>';
libxml_use_internal_errors(true);
$oembed = simplexml_load_string($oembedXml);
$data = json_decode(json_encode($oembed), true);
echo "oembed: " . $data['type'] . " | " . $data['title'] . " | " . $data['width'] . "x" . $data['height'] . " | " . $data['html'] . "\n";

// 2. WordPress HTML processing (rewrite links + extract headings with DOMDocument + DOMXPath)
$postHtml = '<?xml encoding="utf-8" ?><h2>Intro</h2><p>Read <a href="http://site.test/a">A</a> and <a href="https://ext.test/b">B</a>.</p><h2>Summary</h2>';
$doc = new DOMDocument();
$doc->loadHTML($postHtml, LIBXML_HTML_NOIMPLIED | LIBXML_HTML_NODEFDTD);
$xp = new DOMXPath($doc);
foreach ($xp->query('//a[@href]') as $link) {
    if (str_starts_with($link->getAttribute('href'), 'https://ext.test/')) {
        $link->setAttribute('rel', 'noopener noreferrer');
        $link->setAttribute('target', '_blank');
    }
}
$headings = [];
foreach ($xp->query('//h2') as $h) {
    $headings[] = $h->textContent;
}
echo "headings: " . implode(', ', $headings) . "\n";
echo "rewritten: " . trim($doc->saveHTML()) . "\n";

// 3. RSS feed generation via DOMDocument and round-trip read via SimpleXMLElement
$feed = new DOMDocument('1.0', 'UTF-8');
$feed->formatOutput = true;
$rss = $feed->createElement('rss');
$rss->setAttribute('version', '2.0');
$feed->appendChild($rss);
$ch = $feed->createElement('channel');
$rss->appendChild($ch);
$ch->appendChild($feed->createElement('title', 'Site Feed'));
foreach ([['Post 1', 'https://site.test/1'], ['Post 2', 'https://site.test/2']] as $p) {
    $it = $feed->createElement('item');
    $it->appendChild($feed->createElement('title', $p[0]));
    $it->appendChild($feed->createElement('link', $p[1]));
    $ch->appendChild($it);
}
$xmlOut = $feed->saveXML();
$parsed = simplexml_load_string($xmlOut);
echo "feed items=" . count($parsed->channel->item) . ": ";
foreach ($parsed->channel->item as $it) {
    echo $it->title . "(" . $it->link . ") ";
}
echo "\n";
libxml_clear_errors();
libxml_use_internal_errors(false);
