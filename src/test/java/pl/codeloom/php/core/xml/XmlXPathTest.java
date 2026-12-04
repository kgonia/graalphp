package pl.codeloom.php.core.xml;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * W4-XML-2a: XPath 1.0 ({@link XmlXPath}) over the shared graph. Every expected value in {@link #CASES} was produced by
 * the oracle, PHP 8.5.13 ({@code docker run php:8.5-cli}, libxml2 2.9.14): {@code DOMXPath::evaluate()} of the same
 * expression on the same document, rendered as {@code N:<number>}, {@code S:<string>}, {@code B:<0|1>},
 * {@code L<count>:<nodeType>:<nodeName>[=<nodeValue>]|...} or {@code F} (false), plus the {@code libxml_get_errors()}
 * of the call as {@code level,code,column,line,message} joined by {@code |}.
 */
class XmlXPathTest {
    private static final XmlBackend B = XmlBackend.select("java");

    private static final String DOC_CAT = "<?xml version=\"1.0\"?>\n<!--top--><?sty a=\"b\"?><catalog xml:lang=\"en-US\"><book id=\"b1\" xml:id=\"x1\" year=\"1999\" price=\"10.50\"><title>Alpha</title><author>Ann</author><author>Bob</author><tags><t>a</t><t>b</t><t>c</t></tags></book><book id=\"b2\" year=\"2005\" price=\"20\"><title xml:lang=\"fr-CA\">Beta</title><author>Cy</author><?pi data?><!--note--></book><book id=\"b3\" year=\"2010\"><title>Gamma &amp; Delta</title><![CDATA[raw <cdata>]]></book><empty/><n>3</n><n>10</n><n> 7 </n><s>  a  b  </s></catalog>";
    private static final String DOC_NS = "<root xmlns=\"urn:def\" xmlns:a=\"urn:a\" xmlns:b=\"urn:b\"><a:item k=\"1\">one</a:item><a:item k=\"2\" b:z=\"q\">two</a:item><b:item>three</b:item><plain xmlns=\"\">p<inner xmlns:c=\"urn:c\"><c:x/></inner></plain><item>d</item></root>";
    private static final String DOC_WS = "<list>\n  <i>1</i>\n  <i>2</i>\n  <!--c-->\n</list>";

    /** {doc, context selector, registerNodeNS (1/0), registered namespaces, expression, expected}. */
    private static final String[][] CASES = {
        {"cat", "", "1", "", "/catalog/book", "L3:1:book|1:book|1:book", ""},
        {"cat", "", "1", "", "//book", "L3:1:book|1:book|1:book", ""},
        {"cat", "", "1", "", "//title", "L3:1:title|1:title|1:title", ""},
        {"cat", "", "1", "", "count(//*)", "N:19", ""},
        {"cat", "", "1", "", "/catalog/*", "L8:1:book|1:book|1:book|1:empty|1:n|1:n|1:n|1:s", ""},
        {"cat", "", "1", "", "//book[1]", "L1:1:book", ""},
        {"cat", "", "1", "", "//book[last()]", "L1:1:book", ""},
        {"cat", "", "1", "", "//book[2]/title", "L1:1:title", ""},
        {"cat", "", "1", "", "//book[@id=\"b3\"]", "L1:1:book", ""},
        {"cat", "", "1", "", "//book[@year>2000]", "L2:1:book|1:book", ""},
        {"cat", "", "1", "", "//book[@price]", "L2:1:book|1:book", ""},
        {"cat", "", "1", "", "//book[not(@price)]", "L1:1:book", ""},
        {"cat", "", "1", "", "//book[author=\"Bob\"]", "L1:1:book", ""},
        {"cat", "", "1", "", "//book[count(author)>1]/@id", "L1:2:id=b1", ""},
        {"cat", "", "1", "", "//t[2]", "L1:1:t", ""},
        {"cat", "", "1", "", "//t[position()>1]", "L2:1:t|1:t", ""},
        {"cat", "", "1", "", "//t[last()-1]", "L1:1:t", ""},
        {"cat", "", "1", "", "(//t)[last()]", "L1:1:t", ""},
        {"cat", "", "1", "", "//book/*[2]", "L2:1:author|1:author", ""},
        {"cat", "", "1", "", "//tags/t[. = \"b\"]", "L1:1:t", ""},
        {"cat", "", "1", "", "//t[1]/ancestor::*", "L3:1:catalog|1:book|1:tags", ""},
        {"cat", "", "1", "", "count(//t/ancestor::*)", "N:3", ""},
        {"cat", "", "1", "", "//t[3]/ancestor::book/@id", "L1:2:id=b1", ""},
        {"cat", "", "1", "", "//t[1]/ancestor-or-self::*[2]", "L1:1:tags", ""},
        {"cat", "", "1", "", "name(//t[1]/ancestor-or-self::*[1])", "S:t", ""},
        {"cat", "", "1", "", "//book[1]/following-sibling::*", "L7:1:book|1:book|1:empty|1:n|1:n|1:n|1:s", ""},
        {"cat", "", "1", "", "//book[3]/preceding-sibling::*", "L2:1:book|1:book", ""},
        {"cat", "", "1", "", "//book[3]/preceding-sibling::book[1]/@id", "L1:2:id=b2", ""},
        {"cat", "", "1", "", "//tags/following::*", "L10:1:book|1:title|1:author|1:book|1:title|1:empty|1:n|1:n|1:n|1:s", ""},
        {"cat", "", "1", "", "//empty/preceding::book", "L3:1:book|1:book|1:book", ""},
        {"cat", "", "1", "", "//empty/preceding::*[1]", "L1:1:title", ""},
        {"cat", "", "1", "", "count(//n[1]/following::*)", "N:3", ""},
        {"cat", "", "1", "", "//title/@xml:lang/preceding::*", "L8:1:book|1:title|1:author|1:author|1:tags|1:t|1:t|1:t", ""},
        {"cat", "", "1", "", "//book[1]/@id/following::*", "L10:1:book|1:title|1:author|1:book|1:title|1:empty|1:n|1:n|1:n|1:s", ""},
        {"cat", "", "1", "", "count(//book[2]/descendant::*)", "N:2", ""},
        {"cat", "", "1", "", "count(//book[2]/descendant-or-self::*)", "N:3", ""},
        {"cat", "", "1", "", "//book[2]/self::book/@id", "L1:2:id=b2", ""},
        {"cat", "", "1", "", "//book[2]/parent::*", "L1:1:catalog", ""},
        {"cat", "", "1", "", "name(//t/..)", "S:tags", ""},
        {"cat", "", "1", "", "//t[1]/../..", "L1:1:book", ""},
        {"cat", "", "1", "", "count(//@*)", "N:11", ""},
        {"cat", "", "1", "", "//@id", "L3:2:id=b1|2:id=b2|2:id=b3", ""},
        {"cat", "", "1", "", "//book/@*[2]", "L3:2:xml:id=x1|2:year=2005|2:year=2010", ""},
        {"cat", "", "1", "", "//book[2]/@*", "L3:2:id=b2|2:year=2005|2:price=20", ""},
        {"cat", "", "1", "", "count(/catalog/namespace::*)", "N:1", ""},
        {"cat", "", "1", "", "//book[2]/preceding::node()", "L16:8:#comment=top|7:sty=a=\"b\"|1:book|1:title|3:#text=Alpha|1:author|3:#text=Ann|1:author|3:#text=Bob|1:tags|1:t|3:#text=a|1:t|3:#text=b|1:t|3:#text=c", ""},
        {"cat", "", "1", "", "count(//text())", "N:14", ""},
        {"cat", "", "1", "", "//comment()", "L2:8:#comment=top|8:#comment=note", ""},
        {"cat", "", "1", "", "//processing-instruction()", "L2:7:sty=a=\"b\"|7:pi=data", ""},
        {"cat", "", "1", "", "//processing-instruction('pi')", "L1:7:pi=data", ""},
        {"cat", "", "1", "", "count(/node())", "N:3", ""},
        {"cat", "", "1", "", "/comment()", "L1:8:#comment=top", ""},
        {"cat", "", "1", "", "/processing-instruction(\"sty\")", "L1:7:sty=a=\"b\"", ""},
        {"cat", "", "1", "", "count(//node())", "N:37", ""},
        {"cat", "", "1", "", "//book[3]/text()", "L1:4:#cdata-section=raw <cdata>", ""},
        {"cat", "", "1", "", "string(//book[3])", "S:Gamma & Deltaraw <cdata>", ""},
        {"cat", "", "1", "", "/descendant::comment()", "L2:8:#comment=top|8:#comment=note", ""},
        {"cat", "", "1", "", "//book[2]/node()", "L4:1:title|1:author|7:pi=data|8:#comment=note", ""},
        {"cat", "", "1", "", "//book[2]/node()[last()]", "L1:8:#comment=note", ""},
        {"cat", "", "1", "", "id(\"x1\")", "L1:1:book", ""},
        {"cat", "", "1", "", "id(\"b1\")", "L0:", ""},
        {"cat", "", "1", "", "id(\"x1\")/title", "L1:1:title", ""},
        {"cat", "", "1", "", "count(id(\"x1 nothing\"))", "N:1", ""},
        {"cat", "", "1", "", "id(\"x1\")/@id", "L1:2:id=b1", ""},
        {"cat", "", "1", "", "name(id(//book[1]/@xml:id))", "S:book", ""},
        {"cat", "", "1", "", "//title[lang(\"fr\")]", "L1:1:title", ""},
        {"cat", "", "1", "", "//title[lang(\"en\")]", "L2:1:title|1:title", ""},
        {"cat", "", "1", "", "lang(\"en\")", "B:1", ""},
        {"cat", "", "1", "", "//title[lang(\"fr-CA\")]", "L1:1:title", ""},
        {"cat", "", "1", "", "//title[lang(\"EN\")]", "L2:1:title|1:title", ""},
        {"cat", "", "1", "", "sum(//n)", "N:20", ""},
        {"cat", "", "1", "", "sum(//book/@year)", "N:6014", ""},
        {"cat", "", "1", "", "sum(//book/@price)", "N:30.5", ""},
        {"cat", "", "1", "", "sum(//title)", "N:NaN", ""},
        {"cat", "", "1", "", "sum(//nothing)", "N:0", ""},
        {"cat", "", "1", "", "count(//n[. > 5])", "N:2", ""},
        {"cat", "", "1", "", "//n[. = 7]", "L1:1:n", ""},
        {"cat", "", "1", "", "//n[number(.) mod 2 = 1]", "L2:1:n|1:n", ""},
        {"cat", "", "1", "", "sum(//n) div count(//n)", "N:6.666666666666667", ""},
        {"cat", "", "1", "", "round(sum(//n) div 3)", "N:7", ""},
        {"cat", "", "1", "", "floor(2.7)", "N:2", ""},
        {"cat", "", "1", "", "ceiling(2.1)", "N:3", ""},
        {"cat", "", "1", "", "round(2.5)", "N:3", ""},
        {"cat", "", "1", "", "round(-2.5)", "N:-2", ""},
        {"cat", "", "1", "", "round(-0.5)", "N:-0", ""},
        {"cat", "", "1", "", "1 div round(-0.2)", "N:-Infinity", ""},
        {"cat", "", "1", "", "ceiling(-0.5)", "N:-0", ""},
        {"cat", "", "1", "", "floor(-0.5)", "N:-1", ""},
        {"cat", "", "1", "", "-5 mod 3", "N:-2", ""},
        {"cat", "", "1", "", "5 mod -3", "N:2", ""},
        {"cat", "", "1", "", "5 div 0", "N:Infinity", ""},
        {"cat", "", "1", "", "-5 div 0", "N:-Infinity", ""},
        {"cat", "", "1", "", "0 div 0", "N:NaN", ""},
        {"cat", "", "1", "", "-0", "N:-0", ""},
        {"cat", "", "1", "", "2 + 3 * 4", "N:14", ""},
        {"cat", "", "1", "", "(2+3)*4", "N:20", ""},
        {"cat", "", "1", "", "10 - 2 - 3", "N:5", ""},
        {"cat", "", "1", "", "8 div 4 div 2", "N:1", ""},
        {"cat", "", "1", "", "- - 3", "N:3", ""},
        {"cat", "", "1", "", "3 - -3", "N:6", ""},
        {"cat", "", "1", "", "4 -3", "N:1", ""},
        {"cat", "", "1", "", "1 div 3", "N:0.33333333333333331", ""},
        {"cat", "", "1", "", "string(1 div 3)", "S:0.333333333333333", ""},
        {"cat", "", "1", "", "string(1e20)", "S:1e+20", ""},
        {"cat", "", "1", "", "string(0.00001)", "S:0.00001", ""},
        {"cat", "", "1", "", "string(1e-20)", "S:1e-20", ""},
        {"cat", "", "1", "", "string(123456789012345678)", "S:1.23456789012346e+17", ""},
        {"cat", "", "1", "", "string(-0)", "S:0", ""},
        {"cat", "", "1", "", "string(1 div 0)", "S:Infinity", ""},
        {"cat", "", "1", "", "string(-1 div 0)", "S:-Infinity", ""},
        {"cat", "", "1", "", "string(0 div 0)", "S:NaN", ""},
        {"cat", "", "1", "", "string(0.1+0.2)", "S:0.3", ""},
        {"cat", "", "1", "", "string(2147483647)", "S:2.147483647e+09", ""},
        {"cat", "", "1", "", "string(2147483648)", "S:2.147483648e+09", ""},
        {"cat", "", "1", "", "string(1234567.891)", "S:1234567.891", ""},
        {"cat", "", "1", "", "string(123456789.123456789)", "S:123456789.123457", ""},
        {"cat", "", "1", "", "string(0.000123456789012345678)", "S:0.000123456789012346", ""},
        {"cat", "", "1", "", "string(100 div 3)", "S:33.3333333333333", ""},
        {"cat", "", "1", "", "string(2.5e-7)", "S:2.5e-07", ""},
        {"cat", "", "1", "", "string(-1500000000.5)", "S:-1.5000000005e+09", ""},
        {"cat", "", "1", "", "string(3000000000)", "S:3e+09", ""},
        {"cat", "", "1", "", "string(999999999.9999999)", "S:1000000000", ""},
        {"cat", "", "1", "", "string(1 div 7)", "S:0.142857142857143", ""},
        {"cat", "", "1", "", "string(22 div 7)", "S:3.142857142857143", ""},
        {"cat", "", "1", "", "number(\"1e3\")", "N:1000", ""},
        {"cat", "", "1", "", "number(\"+1\")", "N:NaN", ""},
        {"cat", "", "1", "", "number(\" 12 \")", "N:12", ""},
        {"cat", "", "1", "", "number(\".5\")", "N:0.5", ""},
        {"cat", "", "1", "", "number(\"5.\")", "N:5", ""},
        {"cat", "", "1", "", "number(\"\")", "N:NaN", ""},
        {"cat", "", "1", "", "number(\"abc\")", "N:NaN", ""},
        {"cat", "", "1", "", "number(true())", "N:1", ""},
        {"cat", "", "1", "", "number(\"-0\")", "N:-0", ""},
        {"cat", "", "1", "", "string(number(\"-.5e1\"))", "S:-5", ""},
        {"cat", "", "1", "", "1 = 1.0", "B:1", ""},
        {"cat", "", "1", "", "\"a\" = \"a\"", "B:1", ""},
        {"cat", "", "1", "", "//title = \"Beta\"", "B:1", ""},
        {"cat", "", "1", "", "//title != \"Alpha\"", "B:1", ""},
        {"cat", "", "1", "", "not(//title = \"zz\")", "B:1", ""},
        {"cat", "", "1", "", "//book/@id = //book/@id", "B:1", ""},
        {"cat", "", "1", "", "//book/@year = //n", "B:0", ""},
        {"cat", "", "1", "", "//n = //n", "B:1", ""},
        {"cat", "", "1", "", "//n < 4", "B:1", ""},
        {"cat", "", "1", "", "//n > 9", "B:1", ""},
        {"cat", "", "1", "", "//n >= 10", "B:1", ""},
        {"cat", "", "1", "", "//n <= 2", "B:0", ""},
        {"cat", "", "1", "", "//n = 7", "B:1", ""},
        {"cat", "", "1", "", "//n = \" 7 \"", "B:1", ""},
        {"cat", "", "1", "", "true() = \"x\"", "B:1", ""},
        {"cat", "", "1", "", "false() = \"\"", "B:1", ""},
        {"cat", "", "1", "", "//empty = true()", "B:1", ""},
        {"cat", "", "1", "", "//nothing = false()", "B:1", ""},
        {"cat", "", "1", "", "//nothing = //nothing", "B:0", ""},
        {"cat", "", "1", "", "//nothing != \"x\"", "B:0", ""},
        {"cat", "", "1", "", "1 < 2 < 3", "B:1", ""},
        {"cat", "", "1", "", "3 > 2 > 1", "B:0", ""},
        {"cat", "", "1", "", "\"2\" < \"10\"", "B:1", ""},
        {"cat", "", "1", "", "\"a\" < \"b\"", "B:0", ""},
        {"cat", "", "1", "", "0 div 0 = 0 div 0", "B:0", ""},
        {"cat", "", "1", "", "0 div 0 != 0 div 0", "B:1", ""},
        {"cat", "", "1", "", "1 and 0", "B:0", ""},
        {"cat", "", "1", "", "1 or 0", "B:1", ""},
        {"cat", "", "1", "", "//nothing and 1", "B:0", ""},
        {"cat", "", "1", "", "//book and //empty", "B:1", ""},
        {"cat", "", "1", "", "not(//book) or //title", "B:1", ""},
        {"cat", "", "1", "", "boolean(\"\")", "B:0", ""},
        {"cat", "", "1", "", "boolean(\"false\")", "B:1", ""},
        {"cat", "", "1", "", "boolean(//empty)", "B:1", ""},
        {"cat", "", "1", "", "boolean(0)", "B:0", ""},
        {"cat", "", "1", "", "boolean(0 div 0)", "B:0", ""},
        {"cat", "", "1", "", "boolean(//nothing)", "B:0", ""},
        {"cat", "", "1", "", "string(//book)", "S:AlphaAnnBobabc", ""},
        {"cat", "", "1", "", "string(/)", "S:AlphaAnnBobabcBetaCyGamma & Deltaraw <cdata>310 7   a  b  ", ""},
        {"cat", "", "1", "", "string(/catalog/@xml:lang)", "S:en-US", ""},
        {"cat", "", "1", "", "concat(\"a\",\"b\",\"c\")", "S:abc", ""},
        {"cat", "", "1", "", "concat(\"a\")", "F", "2,1212,0,0,Invalid number of arguments\n"},
        {"cat", "", "1", "", "concat(//n[1],\"-\",//n[2])", "S:3-10", ""},
        {"cat", "", "1", "", "starts-with(\"abc\",\"ab\")", "B:1", ""},
        {"cat", "", "1", "", "starts-with(\"abc\",\"\")", "B:1", ""},
        {"cat", "", "1", "", "contains(\"abc\",\"\")", "B:1", ""},
        {"cat", "", "1", "", "contains(//title, \"amm\")", "B:0", ""},
        {"cat", "", "1", "", "substring-before(\"a-b-c\",\"-\")", "S:a", ""},
        {"cat", "", "1", "", "substring-after(\"a-b-c\",\"-\")", "S:b-c", ""},
        {"cat", "", "1", "", "substring-after(\"abc\",\"x\")", "S:", ""},
        {"cat", "", "1", "", "substring(\"12345\",2,3)", "S:234", ""},
        {"cat", "", "1", "", "substring(\"12345\",1.5,2.6)", "S:234", ""},
        {"cat", "", "1", "", "substring(\"12345\",0)", "S:12345", ""},
        {"cat", "", "1", "", "substring(\"12345\",-1,3)", "S:1", ""},
        {"cat", "", "1", "", "substring(\"12345\",2,1 div 0)", "S:2345", ""},
        {"cat", "", "1", "", "substring(\"12345\",0 div 0)", "S:", ""},
        {"cat", "", "1", "", "substring(\"h\u00e9llo\",2,3)", "S:\u00e9ll", ""},
        {"cat", "", "1", "", "translate(\"bar\",\"abc\",\"AB\")", "S:BAr", ""},
        {"cat", "", "1", "", "translate(\"--aaa--\",\"abc-\",\"ABC\")", "S:AAA", ""},
        {"cat", "", "1", "", "normalize-space(//s)", "S:a b", ""},
        {"cat", "", "1", "", "normalize-space(\"  a   b \")", "S:a b", ""},
        {"cat", "", "1", "", "string-length(//s)", "N:8", ""},
        {"cat", "", "1", "", "string-length(\"h\u00e9llo\")", "N:5", ""},
        {"cat", "", "1", "", "string-length(\"\ud83d\ude00x\")", "N:2", ""},
        {"cat", "", "1", "", "string-length()", "N:58", ""},
        {"cat", "", "1", "", "name(//book[1]/@xml:id)", "S:xml:id", ""},
        {"cat", "", "1", "", "local-name(/*)", "S:catalog", ""},
        {"cat", "", "1", "", "local-name(//@xml:lang)", "S:lang", ""},
        {"cat", "", "1", "", "namespace-uri(//@xml:lang)", "S:http://www.w3.org/XML/1998/namespace", ""},
        {"cat", "", "1", "", "name(/)", "S:", ""},
        {"cat", "", "1", "", "name(//comment())", "S:", ""},
        {"cat", "", "1", "", "name(//processing-instruction())", "S:sty", ""},
        {"cat", "", "1", "", "local-name(//processing-instruction())", "S:sty", ""},
        {"cat", "", "1", "", "name(//text())", "S:", ""},
        {"cat", "", "1", "", "count(//book | //title | //book)", "N:6", ""},
        {"cat", "", "1", "", "//title | //author", "L6:1:title|1:author|1:author|1:title|1:author|1:title", ""},
        {"cat", "", "1", "", "//n[1] | //book[1]", "L2:1:book|1:n", ""},
        {"cat", "", "1", "", "//book[1] | //n[1]", "L2:1:book|1:n", ""},
        {"cat", "", "1", "", "count(//book/*)", "N:7", ""},
        {"cat", "", "1", "", "//book[position()>1 and position()<3]/@id", "L1:2:id=b2", ""},
        {"cat", "", "1", "", "-//n", "N:-3", ""},
        {"cat", "", "1", "", "count(//book[1]/..)", "N:1", ""},
        {"cat", "", "1", "", "name(*)", "S:book", ""},
        {"cat", "", "1", "", "count(.|..)", "N:2", ""},
        {"cat", "", "1", "", "count(//*[self::book or self::empty])", "N:4", ""},
        {"cat", "", "1", "", "//*[@id][2]", "L1:1:book", ""},
        {"cat", "", "1", "", "(//book)[2]/@id", "L1:2:id=b2", ""},
        {"cat", "", "1", "", "//book[title=\"Alpha\"]/@id", "L1:2:id=b1", ""},
        {"cat", "", "1", "", "//book[.//t=\"c\"]/@id", "L1:2:id=b1", ""},
        {"cat", "", "1", "", "//*[@year=\"2005\"]", "L1:1:book", ""},
        {"cat", "", "1", "", "//book[@year=2005]/title", "L1:1:title", ""},
        {"cat", "", "1", "", "//book[position()=last()]/@id", "L1:2:id=b3", ""},
        {"cat", "", "1", "", "//book[last()]/@id", "L1:2:id=b3", ""},
        {"cat", "", "1", "", "//book[1]/author[last()]", "L1:1:author", ""},
        {"cat", "", "1", "", "//author[position()=2]", "L1:1:author", ""},
        {"cat", "", "1", "", "//book[2]//text()", "L2:3:#text=Beta|3:#text=Cy", ""},
        {"cat", "", "1", "", "string(//processing-instruction())", "S:a=\"b\"", ""},
        {"cat", "", "1", "", "string(//comment())", "S:top", ""},
        {"cat", "", "1", "", "(//book | //empty)[last()]", "L1:1:empty", ""},
        {"cat", "", "1", "", "//book[1]/following-sibling::*[1]", "L1:1:book", ""},
        {"cat", "", "1", "", "//book[1]/following-sibling::*[last()]", "L1:1:s", ""},
        {"cat", "", "1", "", "//n[position() mod 2 = 1]", "L2:1:n|1:n", ""},
        {"cat", "", "1", "", "//n[last()]", "L1:1:n", ""},
        {"cat", "", "1", "", "//n[1][. = 3]", "L1:1:n", ""},
        {"cat", "", "1", "", "//n[. = 3][1]", "L1:1:n", ""},
        {"cat", "", "1", "", "/catalog/book[title][2]/@id", "L1:2:id=b2", ""},
        {"cat", "", "1", "", "(/catalog/book)[position()=2]/@id", "L1:2:id=b2", ""},
        {"cat", "", "1", "", "/.", "L1:9:#document=", ""},
        {"cat", "", "1", "", "/*/*[1]", "L1:1:book", ""},
        {"cat", "", "1", "", "//*[name()=\"t\"][2]", "L1:1:t", ""},
        {"cat", "", "1", "", "//*[local-name()=\"n\" and . > 5]", "L2:1:n|1:n", ""},
        {"cat", "", "1", "", "//*[starts-with(name(),\"t\")]", "L7:1:title|1:tags|1:t|1:t|1:t|1:title|1:title", ""},
        {"cat", "", "1", "", "//*[contains(@id,\"2\")]/@id", "L1:2:id=b2", ""},
        {"cat", "", "1", "", "//*[string-length(name())=1]", "L7:1:t|1:t|1:t|1:n|1:n|1:n|1:s", ""},
        {"cat", "", "1", "", "//book[count(*) = 4]/@id", "L1:2:id=b1", ""},
        {"cat", "", "1", "", "//book[1]/*[position() = 2 or position() = 3]", "L2:1:author|1:author", ""},
        {"cat", "", "1", "", "//t[. != \"b\"]", "L2:1:t|1:t", ""},
        {"cat", "", "1", "", "//*[not(*)][@id]", "L0:", ""},
        {"cat", "", "1", "", "count(//*[not(*)])", "N:14", ""},
        {"cat", "", "1", "", "count(//*[*])", "N:5", ""},
        {"cat", "", "1", "", "count(/descendant::*)", "N:19", ""},
        {"cat", "", "1", "", "count(//book[1]/descendant::t/preceding::*)", "N:5", ""},
        {"cat", "", "1", "", "comment()", "L0:", ""},
        {"cat", "", "1", "", "processing-instruction(\"pi\")", "L0:", ""},
        {"cat", "", "1", "", "//processing-instruction(\"zz\")", "L0:", ""},
        {"cat", "", "1", "", "text()", "L0:", ""},
        {"cat", "", "1", "", "/text()", "L0:", ""},
        {"cat", "", "1", "", "count(//comment() | //processing-instruction())", "N:4", ""},
        {"cat", "", "1", "", "  //book [ 1 ] / title  ", "L1:1:title", ""},
        {"cat", "", "1", "", "//book[1]/title/text()", "L1:3:#text=Alpha", ""},
        {"cat", "", "1", "", "//book/title[.=\"Beta\"]/..", "L1:1:book", ""},
        {"cat", "", "1", "", "//book[.=\"x\"]/@id", "L0:", ""},
        {"cat", "", "1", "", "child::catalog/child::book[child::title=\"Beta\"]/attribute::id", "L0:", ""},
        {"cat", "", "1", "", "/descendant-or-self::node()/child::book[2]/@id", "L1:2:id=b2", ""},
        {"cat", "", "1", "", "//book[ancestor::catalog]/@id", "L3:2:id=b1|2:id=b2|2:id=b3", ""},
        {"cat", "", "1", "", "/catalog//t[2]", "L1:1:t", ""},
        {"cat", "", "1", "", "/catalog/descendant::t[2]", "L1:1:t", ""},
        {"cat", "", "1", "", "//self::node()[1]/@xml:lang", "L2:2:xml:lang=en-US|2:xml:lang=fr-CA", ""},
        {"cat", "", "1", "", "..", "L1:9:#document=", ""},
        {"cat", "", "1", "", ".", "L1:1:catalog", ""},
        {"cat", "", "1", "", "/..", "L0:", ""},
        {"cat", "", "1", "", "self::node()", "L1:1:catalog", ""},
        {"cat", "", "1", "", "ancestor::*", "L0:", ""},
        {"cat", "", "1", "", "//book/@id[. = \"b2\"]", "L1:2:id=b2", ""},
        {"cat", "", "1", "", "//@id[.=\"b3\"]/..", "L1:1:book", ""},
        {"cat", "", "1", "", "//n[2]/following-sibling::n[1]", "L1:1:n", ""},
        {"cat", "", "1", "", "1 div 3 * 3", "N:1", ""},
        {"cat", "", "1", "", "2 * 3 div 3", "N:2", ""},
        {"cat", "", "1", "", "1 - 1 - 1", "N:-1", ""},
        {"cat", "", "1", "", "2 - -2", "N:4", ""},
        {"cat", "", "1", "", "5 mod 3 mod 2", "N:0", ""},
        {"cat", "", "1", "", "7 div 2", "N:3.5", ""},
        {"cat", "", "1", "", "-7 div 2", "N:-3.5", ""},
        {"cat", "", "1", "", "-7 mod 2", "N:-1", ""},
        {"cat", "", "1", "", "1.5 + 1.5", "N:3", ""},
        {"cat", "", "1", "", ".5 + .5", "N:1", ""},
        {"cat", "", "1", "", "5. + 1", "N:6", ""},
        {"cat", "", "1", "", "1e2 + 1", "N:101", ""},
        {"cat", "", "1", "", "10 div 4", "N:2.5", ""},
        {"cat", "", "1", "", "0.1 * 3", "N:0.30000000000000004", ""},
        {"cat", "", "1", "", "1000000 * 1000000", "N:1000000000000", ""},
        {"cat", "", "1", "", "1 div 3 + 1 div 3 + 1 div 3", "N:1", ""},
        {"cat", "//book[2]", "1", "", "title", "L1:1:title", ""},
        {"cat", "//book[2]", "1", "", "@id", "L1:2:id=b2", ""},
        {"cat", "//book[2]", "1", "", "..", "L1:1:catalog", ""},
        {"cat", "//t[2]", "1", "", "preceding-sibling::t", "L1:1:t", ""},
        {"cat", "//t[2]", "1", "", "following-sibling::*", "L1:1:t", ""},
        {"cat", "//t[2]", "1", "", "/catalog/book[1]/@id", "L1:2:id=b1", ""},
        {"cat", "//book[1]", "1", "", ".//t", "L3:1:t|1:t|1:t", ""},
        {"cat", "//book[1]", "1", "", "author[2]", "L1:1:author", ""},
        {"cat", "//book[1]", "1", "", "string(title)", "S:Alpha", ""},
        {"cat", "//book[1]", "1", "", "lang(\"en\")", "B:1", ""},
        {"cat", "//book[2]/title", "1", "", "lang(\"fr\")", "B:1", ""},
        {"cat", "//book[2]/title", "1", "", "lang(\"fr-CA\")", "B:1", ""},
        {"cat", "//book[2]/title", "1", "", "lang(\"fr-CA-x\")", "B:0", ""},
        {"cat", "//book[2]", "1", "", "count(preceding::*)", "N:8", ""},
        {"cat", "//book[2]", "1", "", "count(following::*)", "N:7", ""},
        {"cat", "//book[2]/@id", "1", "", "..", "L1:1:book", ""},
        {"cat", "//book[2]/@id", "1", "", "../title", "L1:1:title", ""},
        {"cat", "//book[2]/@id", "1", "", "string()", "S:b2", ""},
        {"cat", "//book[2]/@id", "1", "", "name()", "S:id", ""},
        {"cat", "//book[2]", "1", "", "name()", "S:book", ""},
        {"cat", "//book[2]/title/text()", "1", "", "..", "L1:1:title", ""},
        {"cat", "//book[2]/title/text()", "1", "", "ancestor::*", "L3:1:catalog|1:book|1:title", ""},
        {"cat", "//book[2]/@id", "1", "", "following::*[1]", "L1:1:book", ""},
        {"cat", "//book[2]/@id", "1", "", "preceding::*[1]", "L1:1:t", ""},
        {"cat", "//book[1]", "1", "", "id(\"x1\")", "L1:1:book", ""},
        {"cat", "//book[3]", "1", "", "string()", "S:Gamma & Deltaraw <cdata>", ""},
        {"cat", "//book[3]", "1", "", "string-length()", "N:24", ""},
        {"cat", "//book[3]", "1", "", "number(@year)", "N:2010", ""},
        {"cat", "//book[3]", "1", "", "position() + last()", "F", "2,1214,0,0,Invalid context position\n"},
        {"cat", "//t[1]", "1", "", "//t[last()]", "L1:1:t", ""},
        {"cat", "//s", "1", "", "normalize-space()", "S:a b", ""},
        {"ns", "", "1", "", "//a:item", "L2:1:a:item|1:a:item", ""},
        {"ns", "", "1", "", "//item", "L0:", ""},
        {"ns", "", "1", "", "//a:*", "L2:1:a:item|1:a:item", ""},
        {"ns", "", "1", "", "//b:*", "L1:1:b:item", ""},
        {"ns", "", "1", "", "//*[local-name()=\"item\"]", "L4:1:a:item|1:a:item|1:b:item|1:item", ""},
        {"ns", "", "1", "", "count(//namespace::*)", "N:34", ""},
        {"ns", "", "1", "", "count(/*/namespace::*)", "N:4", ""},
        {"ns", "", "1", "", "count(//plain/namespace::*)", "N:4", ""},
        {"ns", "", "1", "", "//plain/namespace::*", "L4:18:xmlns:xml=http://www.w3.org/XML/1998/namespace|18:xmlns:b=urn:b|18:xmlns:a=urn:a|18:xmlns=", ""},
        {"ns", "", "1", "", "/*/namespace::*", "L4:18:xmlns:xml=http://www.w3.org/XML/1998/namespace|18:xmlns:b=urn:b|18:xmlns:a=urn:a|18:xmlns=urn:def", ""},
        {"ns", "", "1", "", "/*/namespace::*[1]", "L1:18:xmlns:xml=http://www.w3.org/XML/1998/namespace", ""},
        {"ns", "", "1", "", "/*/namespace::*[2]", "L1:18:xmlns:b=urn:b", ""},
        {"ns", "", "1", "", "name(/*/namespace::*[1])", "S:xml", ""},
        {"ns", "", "1", "", "//d:item", "F", "2,1219,0,0,Undefined namespace prefix\n"},
        {"ns", "", "1", "", "namespace-uri(//a:item)", "S:urn:a", ""},
        {"ns", "", "1", "", "namespace-uri(//item)", "S:", ""},
        {"ns", "", "1", "", "namespace-uri(//plain)", "S:", ""},
        {"ns", "", "1", "", "namespace-uri(/*/@*)", "S:", ""},
        {"ns", "", "1", "", "namespace-uri(//@b:z)", "S:urn:b", ""},
        {"ns", "", "1", "", "count(//a:item/@*)", "N:3", ""},
        {"ns", "", "1", "", "//a:item/@b:z", "L1:2:b:z=q", ""},
        {"ns", "", "1", "", "//a:item/@*", "L3:2:k=1|2:k=2|2:b:z=q", ""},
        {"ns", "", "1", "", "//a:item/@a:k", "L0:", ""},
        {"ns", "", "1", "", "//*[namespace-uri()=\"urn:a\"]", "L2:1:a:item|1:a:item", ""},
        {"ns", "", "1", "", "//*[namespace-uri()=\"\"]", "L2:1:plain|1:inner", ""},
        {"ns", "", "1", "", "name(//a:item)", "S:a:item", ""},
        {"ns", "", "1", "", "local-name(//a:item)", "S:item", ""},
        {"ns", "", "1", "", "//a:item/namespace::*[name()=\"a\"]", "L2:18:xmlns:a=urn:a|18:xmlns:a=urn:a", ""},
        {"ns", "", "1", "", "string(//a:item/namespace::a)", "S:urn:a", ""},
        {"ns", "", "1", "", "count(//a:item/namespace::xml)", "N:2", ""},
        {"ns", "", "1", "", "//inner/namespace::*", "L5:18:xmlns:xml=http://www.w3.org/XML/1998/namespace|18:xmlns:b=urn:b|18:xmlns:a=urn:a|18:xmlns=|18:xmlns:c=urn:c", ""},
        {"ns", "", "1", "", "//c:x", "F", "2,1219,0,0,Undefined namespace prefix\n"},
        {"ns", "", "1", "", "//inner/c:x", "F", "2,1219,0,0,Undefined namespace prefix\n"},
        {"ns", "", "1", "", "name(//c:x)", "F", "2,1219,0,0,Undefined namespace prefix\n"},
        {"ns", "", "1", "", "//*[name()=\"a:item\"]", "L2:1:a:item|1:a:item", ""},
        {"ns", "", "1", "", "//a:item[@k=\"2\"]", "L1:1:a:item", ""},
        {"ns", "", "1", "", "//a:item[2]", "L1:1:a:item", ""},
        {"ns", "", "1", "", "//a:item[. = \"two\"]/@k", "L1:2:k=2", ""},
        {"ns", "", "1", "", "/root/a:item[1] | /root/b:item", "L0:", ""},
        {"ns", "", "1", "", "//xml:*", "L0:", ""},
        {"ns", "", "1", "", "//@xml:*", "L0:", ""},
        {"ns", "", "1", "", "string(/*/namespace::xml)", "S:http://www.w3.org/XML/1998/namespace", ""},
        {"ns", "", "1", "", "//a:item/namespace::node()[1]", "L2:18:xmlns:xml=http://www.w3.org/XML/1998/namespace|18:xmlns:xml=http://www.w3.org/XML/1998/namespace", ""},
        {"ns", "", "1", "", "count(//a:item/namespace::*)", "N:8", ""},
        {"ns", "", "1", "", "count(//inner/namespace::*)", "N:5", ""},
        {"ns", "", "1", "", "//@*[namespace-uri()=\"urn:b\"]", "L1:2:b:z=q", ""},
        {"ns", "", "1", "", "//*[namespace::a]", "L8:1:root|1:a:item|1:a:item|1:b:item|1:plain|1:inner|1:c:x|1:item", ""},
        {"ns", "", "1", "", "count(//*[namespace::c])", "N:2", ""},
        {"ns", "", "1", "a=urn:other", "//a:item", "L2:1:a:item|1:a:item", ""},
        {"ns", "", "1", "d=urn:def", "//d:item", "L1:1:item", ""},
        {"ns", "", "0", "d=urn:def", "//d:item", "L1:1:item", ""},
        {"ns", "", "0", "d=urn:def", "//d:item/@k", "L0:", ""},
        {"ns", "", "0", "", "//a:item", "F", "2,1219,0,0,Undefined namespace prefix\n"},
        {"ns", "", "0", "a=urn:a", "//a:item", "L2:1:a:item|1:a:item", ""},
        {"ns", "", "1", "z=urn:b", "//z:item", "L1:1:b:item", ""},
        {"ns", "", "1", "z=urn:def;z=urn:a", "//z:item", "L2:1:a:item|1:a:item", ""},
        {"ns", "/*", "1", "", "a:item", "L2:1:a:item|1:a:item", ""},
        {"ns", "/*", "0", "", "a:item", "F", "2,1219,0,0,Undefined namespace prefix\n"},
        {"ns", "//inner", "1", "", "c:x", "L1:1:c:x", ""},
        {"ns", "/*", "1", "", "c:x", "F", "2,1219,0,0,Undefined namespace prefix\n"},
        {"ns", "//plain", "1", "", "namespace::*", "L4:18:xmlns:xml=http://www.w3.org/XML/1998/namespace|18:xmlns:b=urn:b|18:xmlns:a=urn:a|18:xmlns=", ""},
        {"ns", "//*[local-name()='x']", "1", "", "count(namespace::*)", "N:5", ""},
        {"ns", "", "1", "d=urn:def", "//d:*[1]", "L2:1:root|1:item", ""},
        {"ns", "", "1", "d=urn:def", "count(//d:*)", "N:2", ""},
        {"ns", "", "1", "d=urn:def", "//d:item[1]", "L1:1:item", ""},
        {"ns", "/*", "1", "d=urn:def", "d:*", "L1:1:item", ""},
        {"ns", "/*", "1", "d=urn:def", "name(d:item)", "S:item", ""},
        {"ns", "", "1", "x=urn:a", "//x:*", "L2:1:a:item|1:a:item", ""},
        {"ws", "", "1", "", "count(//text())", "N:6", ""},
        {"ws", "", "1", "", "//i[1]/following-sibling::text()", "L3:3:#text=\n  |3:#text=\n  |3:#text=\n", ""},
        {"ws", "", "1", "", "string(/list/text()[1])", "S:\n  ", ""},
        {"ws", "", "1", "", "normalize-space(/list)", "S:1 2", ""},
        {"ws", "", "1", "", "/list/i[2]/preceding-sibling::node()[1]", "L1:3:#text=\n  ", ""},
        {"ws", "", "1", "", "count(/list/node())", "N:7", ""},
        {"ws", "", "1", "", "/list/i[1]/following-sibling::node()[2]", "L1:1:i", ""},
        {"ws", "", "1", "", "/list/comment()/preceding-sibling::*", "L2:1:i|1:i", ""},
        {"ws", "", "1", "", "//i[. > 1]", "L1:1:i", ""},
        {"ws", "", "1", "", "string(//i[2]/following-sibling::node()[1])", "S:\n  ", ""},
        {"ws", "", "1", "", "/list/i[2]/following::text()", "L2:3:#text=\n  |3:#text=\n", ""},
        {"ws", "", "1", "", "/list/i/text()", "L2:3:#text=1|3:#text=2", ""},
        {"ws", "", "1", "", "count(/list/i[2]/preceding::text())", "N:3", ""},
        {"cat", "", "1", "", "//", "F", "2,1207,0,0,Invalid expression\n"},
        {"cat", "", "1", "", "a[", "F", "2,1207,0,0,Invalid expression\n"},
        {"cat", "", "1", "", "//q:z", "F", "2,1219,0,0,Undefined namespace prefix\n"},
        {"cat", "", "1", "", "foo()", "F", "2,1,0,0,xmlXPathCompOpEval: function foo not found|2,1209,0,0,Unregistered function\n"},
        {"cat", "", "1", "", "//c[", "F", "2,1207,0,0,Invalid expression\n"},
        {"cat", "", "1", "", "1 +", "F", "2,1207,0,0,Invalid expression\n"},
        {"cat", "", "1", "", "$v", "F", "2,1205,0,0,Undefined variable\n"},
        {"cat", "", "1", "", "count()", "F", "2,1212,0,0,Invalid number of arguments\n"},
        {"cat", "", "1", "", "count(1)", "F", "2,1211,0,0,Invalid type\n"},
        {"cat", "", "1", "", "string(1,2)", "F", "2,1212,0,0,Invalid number of arguments\n"},
        {"cat", "", "1", "", "@@a", "F", "2,1207,0,0,Invalid expression\n"},
        {"cat", "", "1", "", "/r/", "F", "2,1207,0,0,Invalid expression\n"},
        {"cat", "", "1", "", "1 div", "F", "2,1207,0,0,Invalid expression\n"},
        {"cat", "", "1", "", "'abc", "F", "2,1202,0,0,Unfinished literal\n"},
        {"cat", "", "1", "", "//*[1", "F", "2,1206,0,0,Invalid predicate\n"},
        {"cat", "", "1", "", "substring()", "F", "2,1212,0,0,Invalid number of arguments\n"},
        {"cat", "", "1", "", "..//", "F", "2,1207,0,0,Invalid expression\n"},
        {"cat", "", "1", "", "child::", "F", "2,1207,0,0,Invalid expression\n"},
        {"cat", "", "1", "", "bogus::x", "F", "2,1207,0,0,Invalid expression\n"},
        {"cat", "", "1", "", "5 5", "F", "2,1207,0,0,Invalid expression\n"},
        {"cat", "", "1", "", "id()", "F", "2,1212,0,0,Invalid number of arguments\n"},
        {"cat", "", "1", "", "r)", "F", "2,1207,0,0,Invalid expression\n"},
        {"cat", "", "1", "", "name(1)", "F", "2,1211,0,0,Invalid type\n"},
        {"cat", "", "1", "", ".5.5", "F", "2,1207,0,0,Invalid expression\n"},
        {"cat", "", "1", "", "lang()", "F", "2,1212,0,0,Invalid number of arguments\n"},
        {"cat", "", "1", "", "-", "F", "2,1207,0,0,Invalid expression\n"},
        {"cat", "", "1", "", "//*[position()=last(]", "F", "2,1207,0,0,Invalid expression\n"},
        {"cat", "", "1", "", "", "F", "2,1207,0,0,Invalid expression\n"},
        {"cat", "", "1", "", "   ", "F", "2,1207,0,0,Invalid expression\n"},
        {"cat", "", "1", "", "x:foo()", "F", "2,1,0,0,xmlXPathCompOpEval: function foo bound to undefined prefix x"},
        {"cat", "", "1", "", "(1", "F", "2,1207,0,0,Invalid expression\n"},
        {"cat", "", "1", "", "(1))", "F", "2,1207,0,0,Invalid expression\n"},
        {"cat", "", "1", "", "a/", "F", "2,1207,0,0,Invalid expression\n"},
        {"cat", "", "1", "", "//a[]", "F", "2,1207,0,0,Invalid expression\n"},
        {"cat", "", "1", "", "a||b", "F", "2,1207,0,0,Invalid expression\n"},
        {"cat", "", "1", "", "1 | 2", "F", "2,1211,0,0,Invalid type\n"},
        {"cat", "", "1", "", "sum(1)", "F", "2,1211,0,0,Invalid type\n"},
        {"cat", "", "1", "", "//a|", "L0:", ""},
        {"cat", "", "1", "", "///a", "L0:", ""},
        {"cat", "", "1", "", "a b", "F", "2,1207,0,0,Invalid expression\n"},
        {"cat", "", "1", "", "@", "F", "2,1207,0,0,Invalid expression\n"},
        {"cat", "", "1", "", "a::b", "F", "2,1207,0,0,Invalid expression\n"},
        {"cat", "", "1", "", "text(1)", "F", "2,1208,0,0,Missing closing curly brace\n"},
        {"cat", "", "1", "", "node(", "F", "2,1208,0,0,Missing closing curly brace\n"},
        {"cat", "", "1", "", "@*:a", "F", "2,1207,0,0,Invalid expression\n"},
        {"cat", "", "1", "", "a:", "F", "2,1207,0,0,Invalid expression\n"},
        {"cat", "", "1", "", "1 +* 2", "F", "2,1207,0,0,Invalid expression\n"},
        {"cat", "", "1", "", "\"a\"/b", "F", "2,1211,0,0,Invalid type\n"},
        {"cat", "", "1", "", "(1)/b", "F", "2,1211,0,0,Invalid type\n"},
    };

    private static byte[] b(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    private static String docSource(String key) {
        switch (key) {
            case "cat":
                return DOC_CAT;
            case "ns":
                return DOC_NS;
            default:
                return DOC_WS;
        }
    }

    private static XmlDoc load(String source) {
        LibxmlState st = new LibxmlState();
        st.useInternalErrors(true);
        XmlDoc doc = DomCore.loadXml(B, st, b(source), 0);
        assertNotNull(doc, () -> "not parsed: " + st.getErrors());
        return doc;
    }

    private static LibxmlState internal() {
        LibxmlState st = new LibxmlState();
        st.useInternalErrors(true);
        return st;
    }

    private static String nodeName(XmlNode n) {
        switch (n.type()) {
            case XmlNode.TEXT:
                return "#text";
            case XmlNode.CDATA:
                return "#cdata-section";
            case XmlNode.COMMENT:
                return "#comment";
            case XmlNode.DOCUMENT, XmlNode.HTML_DOCUMENT:
                return "#document";
            case XmlXPath.NAMESPACE_NODE:
                return ((XmlXPath.NamespaceNode) n).nodeName();
            default:
                return n.name();
        }
    }

    /** The oracle's rendering of a result (null = the PHP false of a failed call). */
    private static String render(XmlXPath.Result r, boolean failed) {
        if (failed) {
            return "F";
        }
        if (r instanceof XmlXPath.BooleanResult v) {
            return "B:" + (v.value() ? 1 : 0);
        }
        if (r instanceof XmlXPath.NumberResult v) {
            return "N:" + v.value();
        }
        if (r instanceof XmlXPath.StringResult v) {
            return "S:" + v.value();
        }
        List<XmlNode> nodes = ((XmlXPath.NodeSet) r).nodes();
        StringBuilder sb = new StringBuilder("L" + nodes.size() + ":");
        for (int i = 0; i < nodes.size(); i++) {
            XmlNode n = nodes.get(i);
            sb.append(i == 0 ? "" : "|").append(n.type()).append(':').append(nodeName(n));
            if (n.type() != XmlNode.ELEMENT) {
                sb.append('=').append(n.value() == null ? "" : n.value());
            }
        }
        return sb.toString();
    }

    /** Numbers are compared as doubles (the oracle prints %.17g); everything else byte-for-byte. */
    private static boolean same(String expected, String actual) {
        if (expected.startsWith("N:") && actual.startsWith("N:")) {
            return Double.doubleToLongBits(parseNumber(expected.substring(2)))
                    == Double.doubleToLongBits(parseNumber(actual.substring(2)));
        }
        return expected.equals(actual);
    }

    private static double parseNumber(String s) {
        switch (s) {
            case "NaN":
                return Double.NaN;
            case "Infinity":
                return Double.POSITIVE_INFINITY;
            case "-Infinity":
                return Double.NEGATIVE_INFINITY;
            default:
                return Double.parseDouble(s);
        }
    }

    private static String errorsOf(LibxmlState st) {
        List<String> out = new ArrayList<>();
        for (LibxmlError e : st.getErrors()) {
            out.add(e.level() + "," + e.code() + "," + e.column() + "," + e.line() + "," + e.message());
        }
        return String.join("|", out);
    }

    private static XmlXPath xpathFor(XmlDoc doc, boolean nodeNs, String registered) {
        XmlXPath xp = DomCore.createXPath(doc, nodeNs);
        for (String pair : registered.split(";")) {
            if (!pair.isEmpty()) {
                String[] kv = pair.split("=", 2);
                xp.registerNamespace(kv[0], kv[1]);
            }
        }
        return xp;
    }

    private static XmlNode firstNode(XmlDoc doc, String selector) {
        LibxmlState st = internal();
        List<XmlNode> nodes = DomCore.xpathQuery(DomCore.createXPath(doc, true), st, b(selector), null, true);
        assertNotNull(nodes, selector);
        assertFalse(nodes.isEmpty(), selector);
        return nodes.get(0);
    }

    // ---------------------------------------------------------------- the oracle table

    @Test
    void oracleExpressions() {
        assertTrue(CASES.length >= 60, "at least 60 oracle expressions");
        List<String> mismatches = new ArrayList<>();
        for (String[] c : CASES) {
            XmlDoc doc = load(docSource(c[0]));
            XmlXPath xp = xpathFor(doc, true, c[3]);
            XmlNode ctx = c[1].isEmpty() ? null : firstNode(doc, c[1]);
            LibxmlState st = internal();
            XmlXPath.Result r = DomCore.xpathEvaluate(xp, st, b(c[4]), ctx, c[2].equals("1"));
            String actual = render(r, r == null);
            String actualErrors = errorsOf(st);
            if (!same(c[5], actual) || !c[6].equals(actualErrors)) {
                mismatches.add("[" + c[0] + (c[1].isEmpty() ? "" : " @" + c[1]) + (c[3].isEmpty() ? "" : " reg " + c[3])
                        + (c[2].equals("1") ? "" : " noNodeNs") + "] " + c[4] + "\n    expected " + c[5] + " / "
                        + c[6].replace("\n", "\\n") + "\n    actual   " + actual + " / "
                        + actualErrors.replace("\n", "\\n"));
            }
        }
        assertEquals(List.of(), mismatches, mismatches.size() + " of " + CASES.length + " expressions differ");
    }

    // ---------------------------------------------------------------- PHP-facing behaviour

    /** With internal errors off the diagnostics become the php warnings "DOMXPath::query(): Invalid expression". */
    @Test
    void warningTextsWithoutInternalErrors() {
        XmlDoc doc = load(DOC_CAT);
        XmlXPath xp = DomCore.createXPath(doc, true);
        LibxmlState st = new LibxmlState();
        assertNull(DomCore.xpathQuery(xp, st, b("//"), null, true));
        assertEquals(List.of("Invalid expression"), texts(st));
        assertNull(DomCore.xpathEvaluate(xp, st, b("foo()"), null, true));
        assertEquals(List.of("xmlXPathCompOpEval: function foo not found", "Unregistered function"), texts(st));
        assertNull(DomCore.xpathQuery(xp, st, b("//q:z"), null, true));
        assertEquals(List.of("Undefined namespace prefix"), texts(st));
        assertNull(DomCore.xpathEvaluate(xp, st, b("'abc"), null, true));
        assertEquals(List.of("Unfinished literal"), texts(st));
        assertEquals("Unfinished literal\n", st.getLastError().message());
        assertEquals(1202, st.getLastError().code());
    }

    private static List<String> texts(LibxmlState st) {
        List<String> out = new ArrayList<>();
        for (LibxmlError e : st.drainWarnings()) {
            out.add(e.warningText());
        }
        return out;
    }

    /** DOMXPath::query() yields only node lists: a scalar result is an empty list, a failure is null (false). */
    @Test
    void queryYieldsNodeListsOnly() {
        XmlDoc doc = load(DOC_CAT);
        XmlXPath xp = DomCore.createXPath(doc, true);
        LibxmlState st = internal();
        assertEquals(List.of(), DomCore.xpathQuery(xp, st, b("1"), null, true));
        assertEquals(List.of(), DomCore.xpathQuery(xp, st, b("string(//title)"), null, true));
        assertEquals(List.of(), DomCore.xpathQuery(xp, st, b("count(//book) = 3"), null, true));
        assertEquals(3, DomCore.xpathQuery(xp, st, b("//book"), null, true).size());
        assertEquals("book", DomCore.xpathQuery(xp, st, b("//book"), null, true).get(0).name());
        assertEquals(List.of(), st.getErrors());
        assertNull(DomCore.xpathQuery(xp, st, b("//"), null, true));
        assertEquals(1, st.getErrors().size());
    }

    @Test
    void compiledExpressionsAreCachedPerObject() {
        XmlDoc doc = load(DOC_CAT);
        XmlXPath xp = DomCore.createXPath(doc, true);
        LibxmlState st = internal();
        XmlXPath.Expression one = xp.compile("//book[1]", st);
        assertSame(one, xp.compile("//book[1]", st));
        assertEquals("//book[1]", one.source());
        assertTrue(DomCore.createXPath(doc, true).compile("//book[1]", st) != one, "per XmlXPath, never static");
        assertNull(xp.compile("//", st));
        assertNull(xp.compile("//", st));
        assertEquals(2, st.getErrors().size(), "a failed compile is reported every time");
    }

    @Test
    void registerNamespaceRules() {
        XmlDoc doc = load(DOC_NS);
        XmlXPath xp = DomCore.createXPath(doc, true);
        assertFalse(xp.registerNamespace("", "urn:x"));
        assertTrue(xp.registerNamespace("a", "urn:other"));
        assertEquals("urn:other", xp.registeredNamespace("a"));
        assertTrue(xp.registerNamespace("a", "urn:again"));
        assertEquals("urn:again", xp.registeredNamespace("a"));
        assertNull(xp.registeredNamespace("zz"));
        assertTrue(DomCore.xpathRegisterNamespace(xp, b("d"), b("urn:def")));
        // the context node's declarations win over registerNamespace(), the default namespace is never registered
        LibxmlState st = internal();
        assertEquals(2, DomCore.xpathQuery(xp, st, b("//a:item"), null, true).size());
        assertEquals(1, DomCore.xpathQuery(xp, st, b("//d:item"), null, true).size());
        xp.setRegisterNodeNamespaces(false);
        assertFalse(xp.registersNodeNamespaces());
        assertNull(DomCore.xpathQuery(xp, internal(), b("//b:item"), null, false));
        assertEquals(1, DomCore.xpathQuery(xp, st, b("//d:item"), null, false).size());
    }

    /** registerPhpFunctions(): php:function / php:functionString reach the adapter callback (oracle values). */
    @Test
    void phpFunctionsHook() {
        XmlDoc doc = load("<a><b>xy</b><b>zw</b></a>");
        XmlXPath xp = DomCore.createXPath(doc, true);
        LibxmlState st = internal();
        assertNull(DomCore.xpathEvaluate(xp, st, b("php:function('strtoupper','abc')"), null, true));
        assertEquals("2,1,0,0,xmlXPathCompOpEval: function function bound to undefined prefix php", errorsOf(st));
        List<String> calls = new ArrayList<>();
        DomCore.xpathRegisterPhpFunctions(xp, (uri, name, args) -> {
            calls.add(uri + " " + name + " " + args);
            String callee = (String) args.get(0);
            Object arg = args.get(1);
            String text = arg instanceof List<?> l ? XPathEvaluator.stringValue((XmlNode) l.get(0))
                    : arg instanceof Double d ? XmlXPath.numberToString(d) : (String) arg;
            return callee.equals("strtoupper") ? text.toUpperCase() : new StringBuilder(text).reverse().toString();
        });
        xp.registerNamespace("php", XmlXPath.PHP_NAMESPACE);
        assertEquals(new XmlXPath.StringResult("ABC"),
                DomCore.xpathEvaluate(xp, internal(), b("php:function('strtoupper','abc')"), null, true));
        assertEquals(new XmlXPath.StringResult("cba"),
                DomCore.xpathEvaluate(xp, internal(), b("php:functionString('strrev','abc')"), null, true));
        assertEquals(new XmlXPath.StringResult("XY"),
                DomCore.xpathEvaluate(xp, internal(), b("php:functionString('strtoupper', //b)"), null, true));
        assertEquals(new XmlXPath.StringResult("5"),
                DomCore.xpathEvaluate(xp, internal(), b("php:function('strtoupper', 5)"), null, true));
        assertEquals(4, calls.size());
        assertEquals(XmlXPath.PHP_NAMESPACE + " function [strtoupper, abc]", calls.get(0));
        // a core function is never routed to the callback
        assertEquals(new XmlXPath.NumberResult(2), DomCore.xpathEvaluate(xp, internal(), b("count(//b)"), null, true));
        assertEquals(4, calls.size());
    }

    // ---------------------------------------------------------------- numbers (libxml2's xpath.c)

    @Test
    void numberToStringMatchesLibxml2() {
        String[][] expected = {
            {"0.3333333333333333", "0.333333333333333"}, {"1e20", "1e+20"}, {"0.00001", "0.00001"},
            {"1e-20", "1e-20"}, {"-1e-20", "-1e-20"}, {"123456789012345678", "1.23456789012346e+17"},
            {"-0.0", "0"}, {"2147483647", "2.147483647e+09"}, {"2147483646", "2147483646"}, {"2147483648", "2.147483648e+09"},
            {"1234567.891", "1234567.891"}, {"123456789.123456789", "123456789.123457"},
            {"0.000123456789012345678", "0.000123456789012346"}, {"22.0", "22"}, {"3.0E9", "3e+09"},
            {"2.5e-7", "2.5e-07"}, {"-1500000000.5", "-1.5000000005e+09"}, {"999999999.9999999", "1000000000"},
            {"0.14285714285714285", "0.142857142857143"}, {"3.142857142857143", "3.142857142857143"},
            {"1.0E15", "1e+15"}, {"0.1", "0.1"}, {"-0.5", "-0.5"}, {"1.7976931348623157e308", "1.79769313486232e+308"},
        };
        for (String[] e : expected) {
            assertEquals(e[1], XmlXPath.numberToString(Double.parseDouble(e[0])), e[0]);
        }
        assertEquals("NaN", XmlXPath.numberToString(Double.NaN));
        assertEquals("Infinity", XmlXPath.numberToString(Double.POSITIVE_INFINITY));
        assertEquals("-Infinity", XmlXPath.numberToString(Double.NEGATIVE_INFINITY));
    }

    @Test
    void stringToNumberMatchesLibxml2() {
        assertEquals(1000.0, XmlXPath.stringToNumber("1e3"));
        assertEquals(12.0, XmlXPath.stringToNumber(" 12 "));
        assertEquals(0.5, XmlXPath.stringToNumber(".5"));
        assertEquals(5.0, XmlXPath.stringToNumber("5."));
        assertEquals(-5.0, XmlXPath.stringToNumber("-5"));
        assertEquals(-0.0, XmlXPath.stringToNumber("-0"));
        assertTrue(Double.isNaN(XmlXPath.stringToNumber("")));
        assertTrue(Double.isNaN(XmlXPath.stringToNumber("+1")));
        assertTrue(Double.isNaN(XmlXPath.stringToNumber("1 2")));
        assertTrue(Double.isNaN(XmlXPath.stringToNumber(".")));
        assertTrue(Double.isNaN(XmlXPath.stringToNumber("abc")));
        assertEquals(0.0, XmlXPath.stringToNumber("5e-324"));
    }

    // ---------------------------------------------------------------- the graph is live

    @Test
    void evaluationSeesMutationsMadeThroughTheGraph() {
        XmlDoc doc = load("<r><i/><i/></r>");
        XmlXPath xp = DomCore.createXPath(doc, true);
        assertEquals(new XmlXPath.NumberResult(2), DomCore.xpathEvaluate(xp, internal(), b("count(//i)"), null, true));
        XmlNode r = doc.documentElement();
        XmlNode extra = doc.createElement("i");
        extra.setAttribute("n", "x");
        r.insertBefore(extra, r.firstChild());
        assertEquals(new XmlXPath.NumberResult(3), DomCore.xpathEvaluate(xp, internal(), b("count(//i)"), null, true));
        List<XmlNode> hit = DomCore.xpathQuery(xp, internal(), b("//i[@n='x']"), null, true);
        assertEquals(1, hit.size());
        assertSame(extra, hit.get(0));
        assertSame(extra, DomCore.xpathQuery(xp, internal(), b("/r/i[1]"), null, true).get(0));
        extra.detach();
        assertEquals(new XmlXPath.NumberResult(2), DomCore.xpathEvaluate(xp, internal(), b("count(//i)"), null, true));
        // a detached subtree can still be a context node: its root is the top of its own tree
        assertEquals(new XmlXPath.NumberResult(1),
                DomCore.xpathEvaluate(xp, internal(), b("count(@n)"), extra, true));
        assertEquals(new XmlXPath.NumberResult(1), DomCore.xpathEvaluate(xp, internal(), b("count(self::i)"), extra, true));
    }

    @Test
    void nodeSetsKeepGraphIdentityAndDocumentOrder() {
        XmlDoc doc = load(DOC_CAT);
        XmlXPath xp = DomCore.createXPath(doc, true);
        List<XmlNode> union = DomCore.xpathQuery(xp, internal(), b("//n[2] | //book[1]/@id | /catalog | //book[1] | //n[2]"),
                null, true);
        assertEquals(List.of("catalog", "book", "id", "n"), union.stream().map(XmlNode::name).toList());
        assertSame(doc.documentElement(), union.get(0));
        assertSame(union.get(1).firstAttribute(), union.get(2));
        // reverse axes are numbered nearest-first but returned in document order
        List<XmlNode> pre = DomCore.xpathQuery(xp, internal(), b("//n[3]/preceding-sibling::*[position() < 3]"), null, true);
        assertEquals(List.of("n", "n"), pre.stream().map(XmlNode::name).toList());
        assertSame(doc.documentElement().elementChildren().get(4), pre.get(0));
    }

    /** XPath over a 250-deep chain and a 30000-wide sibling list needs neither recursion over the tree nor O(n^2). */
    @Test
    void deepAndWideTrees() {
        StringBuilder deep = new StringBuilder();
        for (int i = 0; i < 250; i++) {
            deep.append("<e").append(i).append('>');
        }
        deep.append("leaf");
        for (int i = 249; i >= 0; i--) {
            deep.append("</e").append(i).append('>');
        }
        XmlDoc d = load(deep.toString());
        XmlXPath xp = DomCore.createXPath(d, true);
        assertEquals(new XmlXPath.NumberResult(250), DomCore.xpathEvaluate(xp, internal(), b("count(//*)"), null, true));
        assertEquals(new XmlXPath.NumberResult(250),
                DomCore.xpathEvaluate(xp, internal(), b("count(//text()/ancestor::*)"), null, true));
        assertEquals(new XmlXPath.StringResult("leaf"), DomCore.xpathEvaluate(xp, internal(), b("string(/*)"), null, true));
        StringBuilder wide = new StringBuilder("<r>");
        for (int i = 0; i < 30000; i++) {
            wide.append("<i v=\"").append(i).append("\"/>");
        }
        wide.append("</r>");
        XmlDoc w = load(wide.toString());
        XmlXPath wx = DomCore.createXPath(w, true);
        assertEquals(new XmlXPath.NumberResult(15000),
                DomCore.xpathEvaluate(wx, internal(), b("count(//i[@v mod 2 = 0])"), null, true));
        assertEquals(new XmlXPath.StringResult("29999"), DomCore.xpathEvaluate(wx, internal(), b("string(//i[last()]/@v)"), null, true));
        assertEquals(new XmlXPath.NumberResult(30000),
                DomCore.xpathEvaluate(wx, internal(), b("count(/r/i[1]/following-sibling::* | //i)"), null, true));
        assertEquals(new XmlXPath.NumberResult(29999),
                DomCore.xpathEvaluate(wx, internal(), b("count(//i[last()]/preceding::i)"), null, true));
    }

    @Test
    void invariantsOfTheXPathFiles() throws Exception {
        for (String f : new String[] {"XmlXPath", "XPathAst", "XPathParser", "XPathEvaluator", "XPathFunctions", "XPathError"}) {
            String src = readMain(f);
            assertFalse(src.matches("(?s).*\\bvar\\s+\\w+\\s*=.*"), f + " uses var");
            assertFalse(src.contains("ThreadLocal") || src.contains("ScopedValue"), f);
            assertFalse(src.contains("import com.oracle") || src.contains("import org.graalvm"), f);
            assertFalse(src.contains("\r"), f + " has CR");
        }
    }

    private static String readMain(String cls) throws java.io.IOException {
        java.nio.file.Path p = java.nio.file.Path.of("src", "main", "java", "pl", "codeloom", "php", "core", "xml", cls + ".java");
        return java.nio.file.Files.readString(p, StandardCharsets.UTF_8);
    }
}
