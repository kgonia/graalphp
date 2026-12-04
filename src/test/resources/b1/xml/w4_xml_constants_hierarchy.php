<?php
echo "ext: " . (int)extension_loaded('libxml') . " " . (int)extension_loaded('dom') . " " . (int)extension_loaded('simplexml') . "\n";
echo "libxml consts: " . LIBXML_VERSION . " " . LIBXML_DOTTED_VERSION . " " . LIBXML_LOADED_VERSION . " "
    . LIBXML_NOBLANKS . " " . LIBXML_NOCDATA . " " . LIBXML_NOEMPTYTAG . " " . LIBXML_NOXMLDECL . " "
    . LIBXML_HTML_NOIMPLIED . " " . LIBXML_HTML_NODEFDTD . " " . LIBXML_ERR_FATAL . "\n";
echo "defined/constant: " . (int)defined('LIBXML_RECOVER') . " " . constant('LIBXML_RECOVER')
    . " " . (int)defined('XML_ELEMENT_NODE') . " " . constant('XML_ELEMENT_NODE')
    . " " . constant('DOM_HIERARCHY_REQUEST_ERR') . "\n";
echo "DOMNode consts: " . DOMNode::DOCUMENT_POSITION_DISCONNECTED . " " . DOMNode::DOCUMENT_POSITION_PRECEDING
    . " " . DOMNode::DOCUMENT_POSITION_FOLLOWING . " " . DOMNode::DOCUMENT_POSITION_CONTAINS
    . " " . DOMNode::DOCUMENT_POSITION_CONTAINED_BY . " " . DOMNode::DOCUMENT_POSITION_IMPLEMENTATION_SPECIFIC . "\n";

$classes = [
    'LibXMLError', 'DOMException', 'DOMImplementation', 'DOMNode', 'DOMDocument',
    'DOMDocumentFragment', 'DOMDocumentType', 'DOMElement', 'DOMAttr',
    'DOMCharacterData', 'DOMText', 'DOMCdataSection', 'DOMComment',
    'DOMProcessingInstruction', 'DOMEntityReference', 'DOMNodeList',
    'DOMNamedNodeMap', 'DOMXPath', 'DOMNameSpaceNode', 'SimpleXMLElement', 'SimpleXMLIterator'
];
foreach ($classes as $c) {
    $parent = get_parent_class($c);
    echo $c . ": exists=" . (int)class_exists($c) . " parent=" . ($parent === false ? 'none' : $parent) . "\n";
}

$doc = new DOMDocument();
$doc->loadXML('<root a="1">text<!--c--><![CDATA[cd]]><?pi data?></root>');
$r = $doc->documentElement;
echo "inst doc: " . (int)($doc instanceof DOMDocument) . " " . (int)($doc instanceof DOMNode) . " " . (int)($doc instanceof DOMParentNode) . "\n";
echo "inst el: " . (int)($r instanceof DOMElement) . " " . (int)($r instanceof DOMNode) . " " . (int)($r instanceof DOMParentNode) . " " . (int)($r instanceof DOMChildNode) . "\n";
echo "inst attr: " . (int)($r->getAttributeNode('a') instanceof DOMAttr) . " " . (int)($r->getAttributeNode('a') instanceof DOMNode) . "\n";
echo "inst text: " . (int)($r->childNodes->item(0) instanceof DOMText) . " " . (int)($r->childNodes->item(0) instanceof DOMCharacterData) . "\n";
echo "inst comment: " . (int)($r->childNodes->item(1) instanceof DOMComment) . " " . (int)($r->childNodes->item(1) instanceof DOMCharacterData) . "\n";
echo "inst cdata: " . (int)($r->childNodes->item(2) instanceof DOMCdataSection) . " " . (int)($r->childNodes->item(2) instanceof DOMText) . " " . (int)($r->childNodes->item(2) instanceof DOMCharacterData) . "\n";
echo "inst pi: " . (int)($r->childNodes->item(3) instanceof DOMProcessingInstruction) . " " . (int)($r->childNodes->item(3) instanceof DOMCharacterData) . "\n";
echo "inst list: " . (int)($r->childNodes instanceof DOMNodeList) . " " . (int)($r->childNodes instanceof IteratorAggregate) . " " . (int)($r->childNodes instanceof Countable) . " " . (int)($r->childNodes instanceof Traversable) . "\n";
echo "inst map: " . (int)($r->attributes instanceof DOMNamedNodeMap) . " " . (int)($r->attributes instanceof IteratorAggregate) . " " . (int)($r->attributes instanceof Countable) . "\n";

$sxe = new SimpleXMLElement('<r/>');
$sit = new SimpleXMLIterator('<r/>');
echo "inst sxe: " . (int)($sxe instanceof SimpleXMLElement) . " " . (int)($sxe instanceof Countable) . " " . (int)($sxe instanceof Stringable) . " " . (int)($sxe instanceof RecursiveIterator) . " " . (int)($sxe instanceof Iterator) . " " . (int)($sxe instanceof ArrayAccess) . "\n";
echo "inst sit: " . (int)($sit instanceof SimpleXMLIterator) . " " . (int)($sit instanceof SimpleXMLElement) . " " . (int)($sit instanceof RecursiveIterator) . "\n";
