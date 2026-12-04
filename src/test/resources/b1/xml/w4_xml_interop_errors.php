<?php
// Shared graph identity & two-way live mutation between DOM and SimpleXML
$dom = new DOMDocument();
$dom->loadXML('<root a="1"><item>alpha</item></root>');
$sxe = simplexml_import_dom($dom);
$back = dom_import_simplexml($sxe);
echo "shared identity: " . (int)($back === $dom->documentElement) . " "
    . (int)(dom_import_simplexml($sxe) === $back) . "\n";
$sxe->item = 'beta';
echo "dom sees sxe write: " . $dom->documentElement->firstChild->textContent . "\n";
$dom->documentElement->setAttribute('a', '99');
echo "sxe sees dom write: " . $sxe['a'] . "\n";

// libxml internal errors ON
$prev = libxml_use_internal_errors(true);
echo "prev=" . (int)$prev . " now=" . (int)libxml_use_internal_errors() . "\n";
$badDom = new DOMDocument();
$ok = $badDom->loadXML('<a><b></a>');
echo "load ok=" . (int)$ok . " errCount=" . count(libxml_get_errors()) . "\n";
$last = libxml_get_last_error();
echo "last: level=" . $last->level . " code=" . $last->code . " col=" . $last->column . " line=" . $last->line . " msg=" . trim($last->message) . "\n";
libxml_clear_errors();
echo "after clear: count=" . count(libxml_get_errors()) . " last=" . var_export(libxml_get_last_error(), true) . "\n";

// libxml internal errors OFF -> exact E_WARNING text
libxml_use_internal_errors(false);
$badDom->loadXML('<a><b></a>');
simplexml_load_string('<a><b></a>');

// Exception mapping
try {
    $dom->appendChild($dom);
} catch (DOMException $e) {
    echo "DOMException: code=" . $e->getCode() . " prop=" . $e->code . " msg=" . $e->getMessage() . "\n";
}
try {
    $dom->loadXML('');
} catch (ValueError $e) {
    echo "ValueError: " . $e->getMessage() . "\n";
}
try {
    new SimpleXMLElement('<a><b></a>');
} catch (Exception $e) {
    echo "ParseException: " . get_class($e) . ": " . $e->getMessage() . "\n";
}
try {
    $sxe->item = ['bad'];
} catch (TypeError $e) {
    echo "TypeError: " . $e->getMessage() . "\n";
}
try {
    dom_import_simplexml(new stdClass());
} catch (TypeError $e) {
    echo "ImportTypeError: " . $e->getMessage() . "\n";
}

// libxml_disable_entity_loader deprecation
$dis = libxml_disable_entity_loader(true);
echo "disable=" . (int)$dis . "\n";
