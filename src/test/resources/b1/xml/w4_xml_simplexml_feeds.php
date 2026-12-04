<?php
$rss = '<?xml version="1.0" encoding="UTF-8"?>
<rss version="2.0" xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:content="http://purl.org/rss/1.0/modules/content/">
  <channel>
    <title>WP News</title>
    <item id="101">
      <title>Hello World</title>
      <dc:creator><![CDATA[Jane Doe]]></dc:creator>
      <content:encoded><![CDATA[<p>Body &amp; more</p>]]></content:encoded>
      <views>42</views>
      <rating>4.5</rating>
      <empty/>
    </item>
    <item id="102">
      <title>Second Post</title>
      <dc:creator>John</dc:creator>
      <views>0</views>
    </item>
  </channel>
</rss>';

$s = simplexml_load_string($rss, SimpleXMLElement::class, LIBXML_NOCDATA);
echo "root=" . $s->getName() . " ver=" . $s['version'] . " items=" . count($s->channel->item) . "\n";

$item0 = $s->channel->item[0];
$dc = $item0->children('http://purl.org/dc/elements/1.1/');
$content = $item0->children('content', true);
echo "title=" . $item0->title . " creator=" . $dc->creator . " encoded=" . $content->encoded . "\n";
echo "casts: int=" . (int)$item0->views . " float=" . (float)$item0->rating
    . " boolItem=" . (int)(bool)$item0 . " boolEmpty=" . (int)(bool)$item0->empty[0]
    . " boolMissing=" . (int)(bool)$item0->missing . "\n";
echo "cmp: str=" . (int)($item0->views == '42') . " numStr=" . (int)($item0->views == '042')
    . " int=" . (int)($item0->views == 42) . " float=" . (int)($item0->rating == 4.5) . "\n";
echo "isset: title=" . (int)isset($item0->title) . " missing=" . (int)isset($item0->missing)
    . " attr=" . (int)isset($item0['id']) . " missingAttr=" . (int)isset($item0['nope']) . "\n";
echo "coalesce: " . ($item0->missing ?? 'fallback') . " / " . ($item0['nope'] ?? 'noattr') . "\n";

// Namespaces & XPath
echo "docNs=" . json_encode($s->getDocNamespaces(true)) . "\n";
echo "usedNs=" . json_encode($s->getNamespaces(true)) . "\n";
$s->registerXPathNamespace('dc', 'http://purl.org/dc/elements/1.1/');
$creators = $s->xpath('//dc:creator');
echo "xpath creators=" . count($creators) . ": ";
foreach ($creators as $c) {
    echo (string)$c . ";";
}
echo "\n";

// Mutations (writes, append, unset, addChild, addAttribute)
$doc = simplexml_load_string('<cart><item sku="A">1</item></cart>');
$doc->item[] = '2';
$doc->item[1]['sku'] = 'B';
$doc->addChild('note', 'rush &amp; fragile');
$doc->addAttribute('currency', 'USD');
echo "mutated=" . $doc->asXML();
unset($doc->item[0]);
unset($doc['currency']);
echo "after unset=" . $doc->asXML();

// Clone independence
$copy = clone $doc;
$copy->note = 'cloned';
echo "orig=" . $doc->note . " copy=" . $copy->note . "\n";

// Property-table views: json_encode, (array), get_object_vars, print_r
$mini = simplexml_load_string('<p a="1"><k>v1</k><k>v2</k><e/></p>');
echo "json=" . json_encode($mini) . "\n";
echo "arr=" . json_encode((array)$mini) . "\n";
echo "vars=" . json_encode(get_object_vars($mini)) . "\n";
print_r($mini);

// SimpleXMLIterator + custom subclass
class MySxe extends SimpleXMLElement {
    public function upperName(): string {
        return strtoupper($this->getName());
    }
}
$sub = simplexml_load_string('<box><x>1</x></box>', MySxe::class);
echo "subclass=" . get_class($sub) . " " . $sub->upperName() . " childClass=" . get_class($sub->x) . "\n";

$it = new SimpleXMLIterator('<tree><a><a1/></a><b/></tree>');
for ($it->rewind(); $it->valid(); $it->next()) {
    echo "iter: " . $it->key() . " hasChildren=" . (int)$it->hasChildren();
    if ($it->hasChildren()) {
        $ch = $it->getChildren();
        foreach ($ch as $ck => $cv) {
            echo " -> $ck";
        }
    }
    echo "\n";
}
