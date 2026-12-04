<?php
function buildCatalog(): array {
    $doc = new DOMDocument('1.0', 'UTF-8');
    $doc->formatOutput = true;
    $root = $doc->createElement('catalog');
    $doc->appendChild($root);

    $book = $doc->createElementNS('urn:books', 'b:book');
    $book->setAttribute('id', 'b1');
    $book->setIdAttribute('id', true);
    $book->setAttributeNS('urn:meta', 'm:lang', 'en');
    $root->appendChild($book);

    $title = $doc->createElement('title', 'XML &amp; PHP');
    $book->appendChild($title);
    $book->appendChild($doc->createComment('nice book'));
    $book->appendChild($doc->createCDATASection('<raw>&data</raw>'));
    $book->appendChild($doc->createProcessingInstruction('custom', 'k=v'));

    $frag = $doc->createDocumentFragment();
    $frag->appendXML('<author>Ada</author><year>2026</year>');
    $book->appendChild($frag);

    echo "=== saveXML ===\n" . $doc->saveXML();
    echo "=== saveXML NOXMLDECL ===\n" . $doc->saveXML(null, LIBXML_NOXMLDECL);
    echo "=== saveXML node ===\n" . $doc->saveXML($title) . "\n";
    return [$doc, $root, $book, $title];
}

function testTraversalAndMutations(DOMDocument $doc, DOMElement $root, DOMElement $book, DOMElement $title): void {
    echo "identity: " . (int)($doc->documentElement === $root) . " "
        . (int)($root->firstChild === $book) . " "
        . (int)($doc->getElementById('b1') === $book) . " "
        . (int)($book->getAttributeNode('id')->isId()) . "\n";

    $books = $doc->getElementsByTagNameNS('urn:books', 'book');
    $all = $doc->getElementsByTagName('*');
    echo "counts before: books=" . count($books) . " all=" . $all->length . "\n";
    $extra = new DOMElement('note', 'standalone');
    echo "standalone owner: " . ($extra->ownerDocument === null ? 'null' : 'doc') . "\n";
    $root->appendChild($extra);
    echo "after append owner same: " . (int)($extra->ownerDocument === $doc) . " all=" . count($all) . "\n";
    echo "list[last]: " . $all[$all->length - 1]->tagName . "\n";

    $attrs = $book->attributes;
    echo "attrs count=" . count($attrs) . " [id]=" . $attrs['id']->value . " [0]=" . $attrs[0]->name . "\n";
    foreach ($attrs as $k => $v) {
        echo "attr foreach: $k=" . $v->value . "\n";
    }

    $t = $doc->createTextNode('Hello, UTF-8 café!');
    $extra->replaceChildren($t);
    echo "len=" . $t->length . " sub=" . $t->substringData(7, 5) . "\n";
    $t->insertData(7, 'world ');
    $t->deleteData(0, 7);
    $t->replaceData(0, 5, 'WORLD');
    $tail = $t->splitText(6);
    echo "split: [" . $t->data . "] + [" . $tail->data . "] whole=" . $t->wholeText . "\n";
    $extra->normalize();
    echo "normalized children: " . $extra->childNodes->length . " text=" . $extra->textContent . "\n";

    $extra->before('prefix-');
    $extra->after($doc->createElement('after'));
    $extra->remove();
    echo "root element children: count=" . $root->childElementCount
        . " first=" . $root->firstElementChild->tagName
        . " last=" . $root->lastElementChild->tagName . "\n";
}

function testImplAndNamespaces(DOMElement $root, DOMElement $book, DOMElement $title): void {
    $impl = new DOMImplementation();
    echo "hasFeature: " . (int)$impl->hasFeature('XML', '1.0') . " " . (int)$impl->hasFeature('HTML', '1.0') . "\n";
    $dt = $impl->createDocumentType('html', '-//W3C//DTD HTML 4.01//EN', 'http://www.w3.org/TR/html4/strict.dtd');
    $doc2 = $impl->createDocument(null, 'html', $dt);
    echo "doc2 doctype: name=" . $doc2->doctype->name . " pub=" . $doc2->doctype->publicId . "\n";
    $imported = $doc2->importNode($title, true);
    $doc2->documentElement->appendChild($imported);
    echo "doc2 xml: " . $doc2->saveXML();

    $cloned = clone $title;
    echo "equal=" . (int)$title->isEqualNode($cloned) . " same=" . (int)$title->isSameNode($cloned)
        . " contains=" . (int)$root->contains($title) . " path=" . $title->getNodePath() . "\n";
    echo "pos: " . $root->compareDocumentPosition($title) . "\n";
    echo "ns: uri=" . $book->lookupNamespaceURI('b') . " pfx=" . $book->lookupPrefix('urn:books')
        . " def=" . (int)$book->isDefaultNamespace('urn:books')
        . " attrNS=" . $book->getAttributeNS('urn:meta', 'lang') . "\n";
}

[$doc, $root, $book, $title] = buildCatalog();
testTraversalAndMutations($doc, $root, $book, $title);
testImplAndNamespaces($root, $book, $title);
