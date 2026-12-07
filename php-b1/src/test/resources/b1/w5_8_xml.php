<?php
// ext/xml (W5-8b): the parser, handlers, options, errors and xml_parse_into_struct, checked against php:8.5.13-cli
function run(string $xml, array $opts = [], ?string $ns = null, ?array $chunks = null, bool $dflt = false) {
    $p = $ns === null ? xml_parser_create() : xml_parser_create_ns(null, $ns);
    foreach ($opts as $k => $v) xml_parser_set_option($p, $k, $v);
    $log = [];
    xml_set_element_handler($p,
        function ($p, $n, $a) use (&$log) { $log[] = "S($n)" . json_encode($a); },
        function ($p, $n) use (&$log) { $log[] = "E($n)"; });
    xml_set_character_data_handler($p, function ($p, $d) use (&$log) { $log[] = "C(" . json_encode($d) . ")"; });
    xml_set_processing_instruction_handler($p, function ($p, $t, $d) use (&$log) { $log[] = "PI($t|$d)"; });
    if ($dflt) xml_set_default_handler($p, function ($p, $d) use (&$log) { $log[] = "D(" . json_encode($d) . ")"; });
    if ($ns !== null) {
        xml_set_start_namespace_decl_handler($p, function ($p, $pre, $uri) use (&$log) { $log[] = "NS+($pre|$uri)"; });
        xml_set_end_namespace_decl_handler($p, function ($p, $pre) use (&$log) { $log[] = "NS-($pre)"; });
    }
    $chunks ??= [$xml];
    $ok = true;
    foreach ($chunks as $i => $c) {
        $ok = xml_parse($p, $c, $i === array_key_last($chunks));
        if (!$ok) break;
    }
    echo json_encode($xml), " => ", $ok ? "ok" : "ERR " . xml_get_error_code($p) . " " . xml_error_string(xml_get_error_code($p)),
        " @", xml_get_current_line_number($p), ":", xml_get_current_column_number($p), ":", xml_get_current_byte_index($p), "\n  ",
        implode(" ", $log), "\n";
}
run('<a>x</a>');
run("<a>x]y ]] z ]>w</a>");
run("<a b='1' c=\"2&amp;3\" d='x\ty\nz'>t</a>");
run("<?xml version='1.0'?><a><!-- c --><?pi data  ?><![CDATA[<x>&]]>t</a>");
run("<?xml version='1.0'?><a><!-- c --><?pi data  ?><![CDATA[<x>&]]>t</a>", [], null, null, true);
run("<A><b/></A>");
run("<A><b/></A>", [XML_OPTION_CASE_FOLDING => 0]);
run("<a> <b> x </b>\n</a>", [XML_OPTION_SKIP_WHITE => 1]);
run("<ns:a>x</ns:a>", [XML_OPTION_SKIP_TAGSTART => 3]);
run("<a><b></a>");
run("<a></a>junk");
run("<a>");
run("");
run("<a b='1' b='2'/>");
run("<a>&foo;</a>");
run("<a>&#0;</a>");
run("<a><</a>");
run("<a b=1/>");
run("<a>\xff</a>");
run("<a>\xc3\xa9</a>");
run("<a>\xc3</a>");
run("<a>\xc3\xa9</a>", [XML_OPTION_TARGET_ENCODING => 'ISO-8859-1']);
run("<?xml version='1.0' encoding='bogus'?><a/>");
run("<a/><?xml version='1.0'?>");
run("<a><![CDATA[x</a>");
run("<a>x</a>", [], null, ["<a>", "x", "</", "a>"]);
run("<a>xyz</a>", [], null, ["<a>xy", "z</a>"]);
run("<a>\n  <b x='1'/>\n</a>\n");
run("<!DOCTYPE a [<!ENTITY e 'hello'>]><a>&e;</a>");
run("<r xmlns='u:1' xmlns:p='u:2'><p:a p:b='1' c='2'/></r>", [], ":");
run("<r xmlns='u:1' xmlns:p='u:2'><p:a p:b='1' c='2'/></r>", [], "|");
run("<q:a/>", [], ":");
run("<a>x</b>");
run("<a b></a>");
run("<1a/>");
run("text");
run("<a/> ");
run("\xef\xbb\xbf<a/>");

function run2($xml, $ns = null, $o = []) {
    $p = $ns === null ? xml_parser_create() : xml_parser_create_ns(null, $ns);
    foreach ($o as $k => $v) xml_parser_set_option($p, $k, $v);
    xml_set_element_handler($p, function ($p, $n, $a) { echo "S($n)", json_encode($a), "\n"; }, function ($p, $n) { echo "E($n)\n"; });
    xml_set_character_data_handler($p, function ($p, $d) { echo "C(", json_encode($d), ")\n"; });
    $ok = xml_parse($p, $xml, true);
    echo $ok ? "ok\n" : "ERR " . xml_get_error_code($p) . "\n";
}
run2("<r b='1' xmlns:p='u' xmlns='d' a='2'><p:x p:y='3' xmlns:q='v'/></r>");
run2("<r b='1' xmlns:p='u' xmlns='d' a='2'><p:x p:y='3' xmlns:q='v'/></r>", ":");
run2("<r xmlns:p='u'>t</r>", ":");
run2("<r>&amp;&#233;</r>", null, [XML_OPTION_TARGET_ENCODING => 'ISO-8859-1']);
run2("<r>\xc3\xa9\xe2\x82\xac</r>", null, [XML_OPTION_TARGET_ENCODING => 'ISO-8859-1']);
run2("<r>\xc3\xa9\xe2\x82\xac</r>", null, [XML_OPTION_TARGET_ENCODING => 'US-ASCII']);
run2("<r>\xe9</r>");
run2("<?xml version='1.0' encoding='ISO-8859-1'?><r a='\xe9'>\xe9</r>", null, [XML_OPTION_TARGET_ENCODING => 'ISO-8859-1']);

class H { function s($p, $n, $a) { echo "H::s $n\n"; } function e($p, $n) { echo "H::e $n\n"; } private function priv() {} static function st($p,$n,$a){ echo "st $n\n"; } }
function fs($p, $n, $a) { echo "fs $n\n"; }
function fe($p, $n) { echo "fe $n\n"; }
function t($label, $f) { echo "== $label\n"; try { var_dump($f()); } catch (Throwable $e) { echo get_class($e), ": ", $e->getMessage(), "\n"; } }
$p = xml_parser_create();
t("fn names", fn() => xml_set_element_handler($p, "fs", "fe"));
t("parse", fn() => xml_parse($p, "<a/>", true));
t("null", fn() => xml_set_element_handler($p, null, null));
t("empty string", fn() => xml_set_element_handler($p, "", ""));
t("array", fn() => xml_set_element_handler($p, [new H, 's'], [new H, 'e']));
t("static string", fn() => xml_set_element_handler($p, "H::st", null));
t("bad fn", fn() => xml_set_element_handler($p, "nonexist", null));
t("bad array", fn() => xml_set_element_handler($p, [new H, 'zzz'], null));
t("private", fn() => xml_set_element_handler($p, [new H, 'priv'], null));
t("int", fn() => xml_set_element_handler($p, 5, null));
t("bad end", fn() => xml_set_element_handler($p, "fs", "nonexist"));
$q = xml_parser_create();
t("setobj", fn() => xml_set_object($q, $h = new H));
t("obj str ok", fn() => xml_set_element_handler($q, "s", "e"));
t("obj parse", fn() => xml_parse($q, "<a><b/></a>", true));
t("obj str bad", fn() => xml_set_element_handler($q, "nope", null));
t("obj fn name", fn() => xml_set_element_handler($q, "fs", null));
t("obj closure", fn() => xml_set_character_data_handler($q, function ($p, $d) { echo "cl $d\n"; }));
t("free", fn() => xml_parser_free($q));
t("default h", fn() => xml_set_default_handler($p, "fs"));
t("unparsed", fn() => xml_set_unparsed_entity_decl_handler($p, "fs"));
t("ext ent", fn() => xml_set_external_entity_ref_handler($p, "fs"));
t("parse into struct", function () { $p = xml_parser_create(); $v = $i = null; $r = xml_parse_into_struct($p, "<a x='1'>t<b>u</b>v<c/> <d> </d>w</a>", $v, $i); var_dump($r); echo json_encode($v), "\n", json_encode($i), "\n"; return 1; });
t("parse into struct no index", function () { $p = xml_parser_create(); $v = null; $r = xml_parse_into_struct($p, "<a><b/></a>", $v); echo json_encode($v), "\n"; return $r; });
t("pis case0/skipwhite", function () { $p = xml_parser_create(); xml_parser_set_option($p, XML_OPTION_CASE_FOLDING, 0); xml_parser_set_option($p, XML_OPTION_SKIP_WHITE, 1); $v = $i = null; $r = xml_parse_into_struct($p, "<a>\n <b> </b><Q>t</Q>\n x \n</a>", $v, $i); echo json_encode($v), "\n", json_encode($i), "\n"; return $r; });
t("pis err", function () { $p = xml_parser_create(); $v = $i = null; $r = xml_parse_into_struct($p, "<a><b>", $v, $i); echo json_encode($v), json_encode($i), "\n"; return $r; });
t("pis empty", function () { $p = xml_parser_create(); $v = $i = null; $r = xml_parse_into_struct($p, "", $v, $i); echo json_encode($v), json_encode($i), "\n"; return $r; });
t("parse after done", function () { $p = xml_parser_create(); var_dump(xml_parse($p, "<a/>", true)); var_dump(xml_parse($p, "<a/>", true)); return xml_get_error_code($p); });
t("parse after err", function () { $p = xml_parser_create(); var_dump(xml_parse($p, "<a>", true)); var_dump(xml_parse($p, "<b/>", true)); return xml_get_error_code($p); });
t("chunks no final", function () { $p = xml_parser_create(); xml_set_element_handler($p, 'fs', 'fe'); var_dump(xml_parse($p, "<a>", false)); var_dump(xml_parse($p, "</a>", false)); var_dump(xml_parse($p, "", true)); return 1; });
t("bad parser arg", fn() => xml_parse("x", "<a/>"));
t("error code getters", function () { $p = xml_parser_create(); xml_parse($p, "<a><b></a>", true); return [xml_get_error_code($p), xml_error_string(xml_get_error_code($p)), xml_get_current_line_number($p), xml_get_current_column_number($p), xml_get_current_byte_index($p)]; });

$p = xml_parser_create();
var_dump(xml_get_error_code($p), xml_get_current_line_number($p), xml_get_current_column_number($p), xml_get_current_byte_index($p));
xml_set_element_handler($p, function ($p, $n, $a) { echo "S $n\n"; }, function ($p, $n) { echo "E $n\n"; });
xml_set_character_data_handler($p, function ($p, $d) { echo "C ", json_encode($d), "\n"; });
var_dump(xml_parse($p, "<a>\n <b>x</b>\n</a>", true));
$s = xml_parser_create_ns();
class W { public $log = []; function start($p, $n, $a) { $this->log[] = "s:$n"; } function end($p, $n) { $this->log[] = "e:$n"; } function cd($p, $d) { $this->log[] = "c:$d"; } }
$w = new W;
xml_set_object($s, $w);
xml_set_element_handler($s, 'start', [$w, 'end']);
xml_set_character_data_handler($s, [$w, 'cd']);
xml_parse($s, '<r xmlns="x"><i>t</i></r>', true);
echo implode(",", $w->log), "\n";
// exceptions inside handler
$q = xml_parser_create();
xml_set_element_handler($q, function () { throw new RuntimeException("boom"); }, null);
try { xml_parse($q, "<a/>", true); } catch (RuntimeException $e) { echo "caught ", $e->getMessage(), "\n"; }
// SimplePie-like usage
$q = xml_parser_create('UTF-8');
xml_parser_set_option($q, XML_OPTION_CASE_FOLDING, 0);
xml_parser_set_option($q, XML_OPTION_SKIP_WHITE, 1);
$vals = [];
xml_parse_into_struct($q, '<?xml version="1.0" encoding="UTF-8"?><methodCall><methodName>x.y</methodName><params><param><value><string>hi &amp; bye</string></value></param></params></methodCall>', $vals, $idx);
echo json_encode($vals), json_encode($idx), "\n";
var_dump(xml_parse($q, "<a/>", true), xml_get_error_code($q));

