<?php
// W4-5 Laravel boot review R1 (P0-1..P0-5, P1-1..P1-8) reproducers at top level, variables prefixed per part: p1_mbconv, p1_iconv
// ---- p1_mbconv
set_error_handler(function($q0_n, $q0_s) { echo "ERR($q0_n): $q0_s\n"; return true; });
echo "utf16=", bin2hex(mb_convert_encoding("A", "UTF-16", "UTF-8")), "\n";
echo "utf16_2=", bin2hex(mb_convert_encoding("A\xF0\x9F\x98\x80", "UTF-16", "UTF-8")), "\n";
echo "utf16le=", bin2hex(mb_convert_encoding("A", "UTF-16LE", "UTF-8")), "\n";
echo "utf32=", bin2hex(mb_convert_encoding("A", "UTF-32", "UTF-8")), "\n";
echo "from_utf16_bom=", bin2hex(mb_convert_encoding("\xFF\xFE\x41\x00", "UTF-8", "UTF-16")), "\n";
echo "from_utf16_bebom=", bin2hex(mb_convert_encoding("\xFE\xFF\x00\x41", "UTF-8", "UTF-16")), "\n";
echo "from_utf16_nobom=", bin2hex(mb_convert_encoding("\x00\x41", "UTF-8", "UTF-16")), "\n";
echo "surr_iso=", bin2hex(mb_convert_encoding("\xED\xA0\x80", "ISO-8859-1", "UTF-8")), "\n";
echo "surr_utf8=", bin2hex(mb_convert_encoding("\xED\xA0\x80", "UTF-8", "UTF-8")), "\n";
echo "trunc_iso=", bin2hex(mb_convert_encoding("\xE2\x82", "ISO-8859-1", "UTF-8")), "\n";
echo "trunc_utf8=", bin2hex(mb_convert_encoding("a\xE2\x82b", "UTF-8", "UTF-8")), "\n";
echo "overlong_iso=", bin2hex(mb_convert_encoding("\xC0\xAF", "ISO-8859-1", "UTF-8")), "\n";
echo "f5_iso=", bin2hex(mb_convert_encoding("\xF5\x80\x80\x80", "ISO-8859-1", "UTF-8")), "\n";
echo "f4_90_iso=", bin2hex(mb_convert_encoding("\xF4\x90\x80\x80", "ISO-8859-1", "UTF-8")), "\n";
echo "e0_80_iso=", bin2hex(mb_convert_encoding("\xE0\x80\x80", "ISO-8859-1", "UTF-8")), "\n";
echo "cont_iso=", bin2hex(mb_convert_encoding("\x80\x80", "ISO-8859-1", "UTF-8")), "\n";
echo "ascii=", bin2hex(mb_convert_encoding("\xED\xA0\x80", "ASCII", "UTF-8")), "\n";
echo "html=", mb_convert_encoding("\xC3\xA9<", "HTML-ENTITIES", "UTF-8"), "\n";
echo "html_from=", bin2hex(mb_convert_encoding("&eacute;&#233;&#xE9;&amp;", "UTF-8", "HTML-ENTITIES")), "\n";
echo "b64=", mb_convert_encoding("\xC3\xA9", "BASE64", "UTF-8"), "\n";
echo "b64_from=", bin2hex(mb_convert_encoding("w6k=", "UTF-8", "BASE64")), "\n";
echo "uue=", var_export(mb_convert_encoding("ab", "UUENCODE", "UTF-8"), true), "\n";
echo "qp=", mb_convert_encoding("\xC3\xA9", "Quoted-Printable", "UTF-8"), "\n";
echo "qp_from=", bin2hex(mb_convert_encoding("=C3=A9", "UTF-8", "Quoted-Printable")), "\n";
echo "html_lc=", mb_convert_encoding("\xC3\xA9", "html", "UTF-8"), "\n";
// ---- p1_iconv
set_error_handler(function($q1_n, $q1_s) { echo "ERR($q1_n): $q1_s\n"; return true; });
echo "tr=", bin2hex(iconv("UTF-8", "ASCII//TRANSLIT", "a\xC3\xA9b")), "\n";
echo "ti=", bin2hex(iconv("UTF-8", "ASCII//TRANSLIT//IGNORE", "a\xC3\xA9b")), "\n";
echo "it=", bin2hex(iconv("UTF-8", "ASCII//IGNORE//TRANSLIT", "a\xC3\xA9b")), "\n";
echo "bad=", var_export(iconv("NO_SUCH", "UTF-8", "a"), true), "\n";
echo "bad_to=", var_export(iconv("UTF-8", "NO_SUCH", "a"), true), "\n";
echo "emp=", var_export(iconv("", "UTF-8", "a"), true), "\n";
echo "emp_to=", var_export(iconv("UTF-8", "", "a\xC3\xA9"), true), "\n";
echo "emp_both=", var_export(iconv("", "", "a"), true), "\n";
echo "tr2=", var_export(iconv("UTF-8", "ASCII//TRANSLIT", "\xC5\x81\xC3\xB3d\xC5\xBA \xE2\x80\x9Cq\xE2\x80\x9D \xE2\x82\xAC \xC3\x9F \xC3\x86 \xE2\x80\x94 \xE2\x80\xA6"), true), "\n";
echo "tr3=", bin2hex(iconv("UTF-8", "ISO-8859-1//TRANSLIT", "\xC5\x81\xC3\xA9\xE2\x82\xAC")), "\n";
echo "tr_cjk=", var_export(iconv("UTF-8", "ASCII//TRANSLIT", "a\xE4\xB8\xAD"), true), "\n";
echo "tr_cjk_ig=", var_export(iconv("UTF-8", "ASCII//TRANSLIT//IGNORE", "a\xE4\xB8\xADb"), true), "\n";
echo "ig_bad_in=", var_export(iconv("UTF-8", "ASCII//TRANSLIT//IGNORE", "a\xFFb"), true), "\n";
echo "ig=", var_export(iconv("UTF-8", "ASCII//IGNORE", "a\xC3\xA9b"), true), "\n";
echo "plain=", var_export(iconv("UTF-8", "ASCII", "a\xC3\xA9b"), true), "\n";
echo "tr_lc=", var_export(iconv("utf-8", "ascii//translit", "\xC3\xBC"), true), "\n";
echo "tr_umlaut=", var_export(iconv("UTF-8", "ASCII//TRANSLIT", "\xC3\xA4\xC3\xB6\xC3\xBC\xC3\x84\xC3\x96\xC3\x9C\xC3\xB1\xC3\xA7"), true), "\n";
