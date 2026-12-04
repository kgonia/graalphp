package pl.codeloom.php.core.xml;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The static data of libxml2 2.9.14's HTML 4 parser and serializer (HTMLparser.c / HTMLtree.c), transcribed from that
 * source: the {@code html40ElementTable} flags, the {@code htmlStartClose} pair table (which start tag closes which
 * open element), the {@code html40EntitiesTable} (253 entities, {@code apos} included), the boolean attributes and the
 * elements allowing PCDATA. All tables are immutable and built once on first use (never per request).
 */
final class HtmlElements {
    private HtmlElements() {
    }

    /**
     * One {@code htmlElemDesc}: {@code startTag} 1 = may be omitted; {@code endTag} 1 = may be omitted, 2 = forbidden,
     * 3 = stylistic; {@code saveEndTag}; {@code empty}; {@code deprecated}; {@code dtd}; {@code inline} (0 block, 1
     * inline, 2 either).
     */
    record Info(int startTag, int endTag, int saveEndTag, boolean empty, int deprecated, int dtd, int inline) {
    }

    /** name:startTag endTag saveEndTag empty depr dtd inline, one digit each. */
    private static final String ELEMENTS =
            "a:0000001 abbr:0000001 acronym:0000001 address:0000000 applet:0000112 area:0221000 b:0300001 " +
            "base:0221000 basefont:0221111 bdo:0000001 big:0300001 blockquote:0000000 body:1100000 br:0221001 " +
            "button:0000002 caption:0000000 center:0300110 cite:0000001 code:0000001 col:0221000 " +
            "colgroup:0100000 dd:0100000 del:0000002 dfn:0000001 dir:0000110 div:0000000 dl:0000000 dt:0100000 " +
            "em:0300001 embed:0100111 fieldset:0000000 font:0300111 form:0000000 frame:0221020 " +
            "frameset:0000020 h1:0000000 h2:0000000 h3:0000000 h4:0000000 h5:0000000 h6:0000000 head:1100000 " +
            "hr:0221000 html:1100000 i:0300001 iframe:0000012 img:0221001 input:0221001 ins:0000002 " +
            "isindex:0221110 kbd:0000001 label:0000001 legend:0000000 li:0110000 link:0221000 map:0000002 " +
            "menu:0000110 meta:0221000 noframes:0000020 noscript:0000000 object:0000002 ol:0000000 " +
            "optgroup:0000000 option:0100000 p:0100000 param:0221000 pre:0000000 q:0000001 s:0300111 " +
            "samp:0000001 script:0000002 select:0000001 small:0300001 span:0000001 strike:0300111 " +
            "strong:0300001 style:0000000 sub:0300001 sup:0300001 table:0000000 tbody:1000000 td:0000000 " +
            "textarea:0000001 tfoot:0100000 th:0100000 thead:0100000 title:0000000 tr:0000000 tt:0300001 " +
            "u:0300111 ul:0000000 var:0000001";

    /** oldTag:newTag, sorted as libxml2's bsearch table. */
    private static final String START_CLOSE =
            "a:a a:fieldset a:table a:td a:th address:dd address:dl address:dt address:form address:li " +
            "address:ul b:center b:p b:td b:th big:p caption:col caption:colgroup caption:tbody caption:tfoot " +
            "caption:thead caption:tr col:col col:colgroup col:tbody col:tfoot col:thead col:tr " +
            "colgroup:colgroup colgroup:tbody colgroup:tfoot colgroup:thead colgroup:tr dd:dt dir:dd dir:dl " +
            "dir:dt dir:form dir:ul dl:form dl:li dt:dd dt:dl font:center font:td font:th form:form " +
            "h1:fieldset h1:form h1:li h1:p h1:table h2:fieldset h2:form h2:li h2:p h2:table h3:fieldset " +
            "h3:form h3:li h3:p h3:table h4:fieldset h4:form h4:li h4:p h4:table h5:fieldset h5:form h5:li " +
            "h5:p h5:table h6:fieldset h6:form h6:li h6:p h6:table head:a head:abbr head:acronym head:address " +
            "head:b head:bdo head:big head:blockquote head:body head:br head:center head:cite head:code " +
            "head:dd head:dfn head:dir head:div head:dl head:dt head:em head:fieldset head:font head:form " +
            "head:frameset head:h1 head:h2 head:h3 head:h4 head:h5 head:h6 head:hr head:i head:iframe head:img " +
            "head:kbd head:li head:listing head:map head:menu head:ol head:p head:pre head:q head:s head:samp " +
            "head:small head:span head:strike head:strong head:sub head:sup head:table head:tt head:u head:ul " +
            "head:var head:xmp hr:form i:center i:p i:td i:th legend:fieldset li:li link:body link:frameset " +
            "listing:dd listing:dl listing:dt listing:fieldset listing:form listing:li listing:table " +
            "listing:ul menu:dd menu:dl menu:dt menu:form menu:ul ol:form ol:ul option:optgroup option:option " +
            "p:address p:blockquote p:body p:caption p:center p:col p:colgroup p:dd p:dir p:div p:dl p:dt " +
            "p:fieldset p:form p:frameset p:h1 p:h2 p:h3 p:h4 p:h5 p:h6 p:head p:hr p:li p:listing p:menu p:ol " +
            "p:p p:pre p:table p:tbody p:td p:tfoot p:th p:title p:tr p:ul p:xmp pre:dd pre:dl pre:dt " +
            "pre:fieldset pre:form pre:li pre:table pre:ul s:p script:noscript small:p span:td span:th " +
            "strike:p style:body style:frameset tbody:tbody tbody:tfoot td:tbody td:td td:tfoot td:th td:tr " +
            "tfoot:tbody th:tbody th:td th:tfoot th:th th:tr thead:tbody thead:tfoot title:body title:frameset " +
            "tr:tbody tr:tfoot tr:tr tt:p u:p u:td u:th ul:address ul:form ul:menu ul:ol ul:pre xmp:dd xmp:dl " +
            "xmp:dt xmp:fieldset xmp:form xmp:li xmp:table xmp:ul";

    /** name:codepoint in libxml2's table order (ascending value; the first entry of a value wins on reverse lookup). */
    private static final String ENTITIES =
            "quot:34 amp:38 apos:39 lt:60 gt:62 nbsp:160 iexcl:161 cent:162 pound:163 curren:164 yen:165 " +
            "brvbar:166 sect:167 uml:168 copy:169 ordf:170 laquo:171 not:172 shy:173 reg:174 macr:175 deg:176 " +
            "plusmn:177 sup2:178 sup3:179 acute:180 micro:181 para:182 middot:183 cedil:184 sup1:185 ordm:186 " +
            "raquo:187 frac14:188 frac12:189 frac34:190 iquest:191 Agrave:192 Aacute:193 Acirc:194 Atilde:195 " +
            "Auml:196 Aring:197 AElig:198 Ccedil:199 Egrave:200 Eacute:201 Ecirc:202 Euml:203 Igrave:204 " +
            "Iacute:205 Icirc:206 Iuml:207 ETH:208 Ntilde:209 Ograve:210 Oacute:211 Ocirc:212 Otilde:213 " +
            "Ouml:214 times:215 Oslash:216 Ugrave:217 Uacute:218 Ucirc:219 Uuml:220 Yacute:221 THORN:222 " +
            "szlig:223 agrave:224 aacute:225 acirc:226 atilde:227 auml:228 aring:229 aelig:230 ccedil:231 " +
            "egrave:232 eacute:233 ecirc:234 euml:235 igrave:236 iacute:237 icirc:238 iuml:239 eth:240 " +
            "ntilde:241 ograve:242 oacute:243 ocirc:244 otilde:245 ouml:246 divide:247 oslash:248 ugrave:249 " +
            "uacute:250 ucirc:251 uuml:252 yacute:253 thorn:254 yuml:255 OElig:338 oelig:339 Scaron:352 " +
            "scaron:353 Yuml:376 fnof:402 circ:710 tilde:732 Alpha:913 Beta:914 Gamma:915 Delta:916 " +
            "Epsilon:917 Zeta:918 Eta:919 Theta:920 Iota:921 Kappa:922 Lambda:923 Mu:924 Nu:925 Xi:926 " +
            "Omicron:927 Pi:928 Rho:929 Sigma:931 Tau:932 Upsilon:933 Phi:934 Chi:935 Psi:936 Omega:937 " +
            "alpha:945 beta:946 gamma:947 delta:948 epsilon:949 zeta:950 eta:951 theta:952 iota:953 kappa:954 " +
            "lambda:955 mu:956 nu:957 xi:958 omicron:959 pi:960 rho:961 sigmaf:962 sigma:963 tau:964 " +
            "upsilon:965 phi:966 chi:967 psi:968 omega:969 thetasym:977 upsih:978 piv:982 ensp:8194 emsp:8195 " +
            "thinsp:8201 zwnj:8204 zwj:8205 lrm:8206 rlm:8207 ndash:8211 mdash:8212 lsquo:8216 rsquo:8217 " +
            "sbquo:8218 ldquo:8220 rdquo:8221 bdquo:8222 dagger:8224 Dagger:8225 bull:8226 hellip:8230 " +
            "permil:8240 prime:8242 Prime:8243 lsaquo:8249 rsaquo:8250 oline:8254 frasl:8260 euro:8364 " +
            "image:8465 weierp:8472 real:8476 trade:8482 alefsym:8501 larr:8592 uarr:8593 rarr:8594 darr:8595 " +
            "harr:8596 crarr:8629 lArr:8656 uArr:8657 rArr:8658 dArr:8659 hArr:8660 forall:8704 part:8706 " +
            "exist:8707 empty:8709 nabla:8711 isin:8712 notin:8713 ni:8715 prod:8719 sum:8721 minus:8722 " +
            "lowast:8727 radic:8730 prop:8733 infin:8734 ang:8736 and:8743 or:8744 cap:8745 cup:8746 int:8747 " +
            "there4:8756 sim:8764 cong:8773 asymp:8776 ne:8800 equiv:8801 le:8804 ge:8805 sub:8834 sup:8835 " +
            "nsub:8836 sube:8838 supe:8839 oplus:8853 otimes:8855 perp:8869 sdot:8901 lceil:8968 rceil:8969 " +
            "lfloor:8970 rfloor:8971 lang:9001 rang:9002 loz:9674 spades:9824 clubs:9827 hearts:9829 " +
            "diams:9830";

    private static final String BOOLEAN_ATTRS =
            "checked compact declare defer disabled ismap multiple nohref noresize noshade nowrap readonly selected";

    private static final String ALLOW_PCDATA =
            "a abbr acronym address applet b bdo big blockquote body button caption center cite code dd del dfn div dt " +
            "em font form h1 h2 h3 h4 h5 h6 i iframe ins kbd label legend li noframes noscript object p pre q s samp " +
            "small span strike strong td th tt u var";

    private static final class ElementTable {
        static final Map<String, Info> BY_NAME = load();

        private static Map<String, Info> load() {
            Map<String, Info> m = new HashMap<>();
            for (String e : ELEMENTS.split(" ")) {
                int c = e.indexOf(':');
                String f = e.substring(c + 1);
                m.put(e.substring(0, c), new Info(f.charAt(0) - '0', f.charAt(1) - '0', f.charAt(2) - '0',
                        f.charAt(3) == '1', f.charAt(4) - '0', f.charAt(5) - '0', f.charAt(6) - '0'));
            }
            return Map.copyOf(m);
        }
    }

    private static final class CloseTable {
        static final Set<String> PAIRS = load();

        private static Set<String> load() {
            Set<String> s = new HashSet<>();
            for (String p : START_CLOSE.split(" ")) {
                s.add(p);
            }
            return Set.copyOf(s);
        }
    }

    private static final class EntityTable {
        static final Map<String, Integer> BY_NAME = loadByName();
        static final Map<Integer, String> BY_VALUE = loadByValue();

        private static Map<String, Integer> loadByName() {
            Map<String, Integer> m = new HashMap<>();
            for (String e : ENTITIES.split(" ")) {
                int c = e.indexOf(':');
                m.put(e.substring(0, c), Integer.valueOf(e.substring(c + 1)));
            }
            return Map.copyOf(m);
        }

        private static Map<Integer, String> loadByValue() {
            Map<Integer, String> m = new HashMap<>();
            for (String e : ENTITIES.split(" ")) {
                int c = e.indexOf(':');
                m.putIfAbsent(Integer.valueOf(e.substring(c + 1)), e.substring(0, c));
            }
            return Map.copyOf(m);
        }
    }

    private static final class WordSets {
        static final Set<String> BOOLEAN = Set.of(BOOLEAN_ATTRS.split(" "));
        static final Set<String> PCDATA = Set.of(ALLOW_PCDATA.split(" "));
    }

    /** htmlTagLookup (case-insensitive): the element's description, or null for an unknown tag. */
    static Info tag(String name) {
        return name == null ? null : ElementTable.BY_NAME.get(name.toLowerCase(Locale.ROOT));
    }

    /** htmlCheckAutoClose: whether the start tag {@code newTag} closes the open element {@code oldTag}. */
    static boolean closes(String newTag, String oldTag) {
        return CloseTable.PAIRS.contains(oldTag + ":" + newTag);
    }

    /** htmlEntityLookup: the code point of the entity {@code name}, or -1. */
    static int entity(String name) {
        Integer v = EntityTable.BY_NAME.get(name);
        return v == null ? -1 : v;
    }

    /** htmlEntityValueLookup: the name of the entity for {@code codePoint}, or null. */
    static String entityName(int codePoint) {
        return EntityTable.BY_VALUE.get(codePoint);
    }

    /** htmlIsBooleanAttr (case-insensitive). */
    static boolean isBooleanAttr(String name) {
        return WordSets.BOOLEAN.contains(name.toLowerCase(Locale.ROOT));
    }

    /** One of the {@code allowPCData} elements (whitespace after it is kept as text). */
    static boolean allowsPcData(String name) {
        return WordSets.PCDATA.contains(name);
    }
}
