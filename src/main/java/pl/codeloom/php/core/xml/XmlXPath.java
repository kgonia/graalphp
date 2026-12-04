package pl.codeloom.php.core.xml;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * XPath 1.0 over the shared graph: what {@code DOMXPath::query / evaluate / registerNamespace} and
 * {@code SimpleXMLElement::xpath / registerXPathNamespace} run on (libxml2's xpath.c in php-src).
 *
 * <h2>Contract (implemented)</h2>
 * <ul>
 *   <li>{@link #compile} parses an expression once (cacheable per request); a syntax error is reported as libxml2
 *       does ({@code LibxmlError} level 2 code 1207 "Invalid expression" / "Undefined namespace prefix" 1219, PHP warning
 *       "DOMXPath::query(): Invalid expression") and yields null (PHP false).</li>
 *   <li>{@link #evaluate} runs it with a context node (the root element when null): all 13 axes, node tests
 *       ({@code node()}, {@code text()}, {@code comment()}, {@code processing-instruction()}, QName / NCName:*
 *       resolved through {@link #registerNamespace} and, when {@code registerNodeNs}, the context node's in-scope
 *       declarations), predicates with proximity positions, the core function library (string / number / boolean /
 *       node-set functions, {@code id()} over xml:id attributes), and {@code DOMXPath::registerPhpFunctions} as an
 *       adapter callback hook.</li>
 *   <li>Node-sets come back in document order without duplicates; attribute nodes are the graph's ATTRIBUTE nodes and
 *       namespace nodes are synthesized as {@link NamespaceNode}s (type 18).</li>
 *   <li>{@code DOMXPath::query} returns only node-sets (a scalar result gives an empty DOMNodeList in PHP 8),
 *       {@code evaluate} returns the typed scalar.</li>
 * </ul>
 */
public final class XmlXPath {
    /** A result: {@link NodeSet}, {@link NumberResult}, {@link StringResult} or {@link BooleanResult}. */
    public sealed interface Result permits NodeSet, NumberResult, StringResult, BooleanResult {
    }

    /** A node-set in document order. */
    public record NodeSet(List<XmlNode> nodes) implements Result {
    }

    public record NumberResult(double value) implements Result {
    }

    public record StringResult(String value) implements Result {
    }

    public record BooleanResult(boolean value) implements Result {
    }

    /** The node type of an XPath namespace node (XML_NAMESPACE_DECL = 18, DOMNameSpaceNode::$nodeType). */
    public static final int NAMESPACE_NODE = 18;
    /** The namespace PHP's {@code php:function()} lives in (registerNamespace('php', ...) by the script). */
    public static final String PHP_NAMESPACE = "http://php.net/xpath";

    /**
     * An XPath namespace node: what {@code namespace::*} yields for a prefix in scope. {@code name()} is the prefix
     * ({@code null} for the default namespace), the string-value is the URI, the parent the element asked.
     */
    public static final class NamespaceNode extends XmlNode {
        /** libxml2 orders the namespace nodes of one element as xml first, then the others in reverse. */
        final int sortKey;

        NamespaceNode(XmlNode element, String prefix, String uri, int sortKey) {
            super(NAMESPACE_NODE, element.ownerDocument());
            this.parent = element;
            this.name = prefix;
            this.localName = prefix;
            this.value = uri;
            this.sortKey = sortKey;
        }

        /** The DOMNameSpaceNode::$nodeName: {@code xmlns:prefix} or {@code xmlns}. */
        public String nodeName() {
            return name == null ? "xmlns" : "xmlns:" + name;
        }
    }

    /**
     * Extension functions ({@code DOMXPath::registerPhpFunctions}): called for every function in a namespace other
     * than the core library. Arguments are {@link Double}, {@link String}, {@link Boolean} or {@code List<XmlNode>};
     * the result may be a Number, String, Boolean, {@code List<XmlNode>} or null (empty string).
     */
    public interface Functions {
        Object apply(String namespaceUri, String name, List<Object> args);
    }

    /** A compiled expression (opaque). */
    public static final class Expression {
        final String source;
        final XPathAst.Expr root;

        Expression(String source, XPathAst.Expr root) {
            this.source = source;
            this.root = root;
        }

        public String source() {
            return source;
        }
    }

    private final XmlDoc doc;
    private boolean registerNodeNs;
    /** registerNamespace()'s prefix bindings (per DOMXPath object). */
    private final Map<String, String> namespaces = new LinkedHashMap<>();
    /** Compiled expressions of this DOMXPath object (never static). */
    private final Map<String, Expression> cache = new HashMap<>();
    private Functions functions;

    public XmlXPath(XmlDoc doc, boolean registerNodeNs) {
        this.doc = doc;
        this.registerNodeNs = registerNodeNs;
    }

    public XmlDoc document() {
        return doc;
    }

    public boolean registersNodeNamespaces() {
        return registerNodeNs;
    }

    /** DOMXPath::$registerNodeNS = bool. */
    public void setRegisterNodeNamespaces(boolean on) {
        this.registerNodeNs = on;
    }

    /** DOMXPath::registerNamespace(string $prefix, string $namespace): bool (false for an empty prefix). */
    public boolean registerNamespace(String prefix, String uri) {
        if (prefix.isEmpty()) {
            return false;
        }
        namespaces.put(prefix, uri);
        return true;
    }

    /** The URI bound to prefix by {@link #registerNamespace}, or null. */
    public String registeredNamespace(String prefix) {
        return namespaces.get(prefix);
    }

    /** DOMXPath::registerPhpFunctions: the callback every non-core function call is routed to (null removes it). */
    public void registerFunctions(Functions f) {
        this.functions = f;
    }

    Functions functions() {
        return functions;
    }

    /**
     * Parses expression; null (PHP false) after reporting a syntax error to state: level 2 code 1207 "Invalid
     * expression", 1206 "Invalid predicate", 1202 "Unfinished literal".
     */
    public Expression compile(String expression, LibxmlState state) {
        Expression cached = cache.get(expression);
        if (cached != null) {
            return cached;
        }
        try {
            Expression compiled = new Expression(expression, XPathParser.parse(expression));
            cache.put(expression, compiled);
            return compiled;
        } catch (XPathError e) {
            state.report(e.toLibxmlError());
            return null;
        }
    }

    /**
     * Evaluates against context (the root element when null, as php-src does) with the DOMXPath object's registerNodeNS setting; null
     * (PHP false) after reporting the libxml2 diagnostics (undefined prefix / function / variable, invalid arity or
     * type) to state.
     */
    public Result evaluate(Expression expression, XmlNode context, LibxmlState state) {
        return evaluate(expression, context, state, registerNodeNs);
    }

    /** As {@link #evaluate(Expression, XmlNode, LibxmlState)} with a per-call registerNodeNS (query's third argument). */
    public Result evaluate(Expression expression, XmlNode context, LibxmlState state, boolean nodeNamespaces) {
        XmlNode ctx = context;
        if (ctx == null) {
            // php_xpath_eval: without a context node the root element is the context (the document if none)
            ctx = doc.documentElement() != null ? doc.documentElement() : doc;
        }
        XPathEvaluator ev = new XPathEvaluator(this, state, prefixesFor(context, nodeNamespaces));
        Object v;
        try {
            v = ev.eval(expression.root, new XPathEvaluator.Ctx(ctx, -1, -1));
        } catch (XPathError e) {
            if (e.code != 0) {
                state.report(e.toLibxmlError());
            }
            return null;
        }
        if (v instanceof Double d) {
            return new NumberResult(d);
        }
        if (v instanceof String s) {
            return new StringResult(s);
        }
        if (v instanceof Boolean b) {
            return new BooleanResult(b);
        }
        @SuppressWarnings("unchecked")
        List<XmlNode> nodes = (List<XmlNode>) v;
        return new NodeSet(nodes);
    }

    /** The prefix map php_xpath_eval builds: registered namespaces, then the context node's in-scope prefixes. */
    private Map<String, String> prefixesFor(XmlNode context, boolean nodeNamespaces) {
        Map<String, String> map = new HashMap<>(namespaces);
        if (nodeNamespaces) {
            XmlNode start = context;
            if (start == null) {
                start = doc.documentElement();
            }
            Map<String, String> inScope = new HashMap<>();
            for (XmlNode e = start; e != null; e = e.parent) {
                for (XmlNamespace d = e.nsDefs; d != null; d = d.next) {
                    if (d.prefix != null) {
                        inScope.putIfAbsent(d.prefix, d.uri);
                    }
                }
            }
            map.putAll(inScope);
        }
        return map;
    }

    /** Whether attribute {@code a} is an ID attribute for id() (xml:id, HTML id / a@name; DTD IDs in XML-2c). */
    static boolean isIdAttribute(XmlNode a) {
        if (a.value == null || a.value.isEmpty()) {
            return false;
        }
        if ("xml:id".equals(a.name)) {
            return true;
        }
        return a.doc != null && a.doc.isHtml() && a.ns == null
                && ("id".equalsIgnoreCase(a.name)
                || "name".equalsIgnoreCase(a.name) && a.parent != null && a.parent.ns == null
                && "a".equalsIgnoreCase(a.parent.name));
    }

    // ---------------------------------------------------------------- numbers (libxml2's xpath.c)

    /** libxml2's xmlXPathRound: round half up, keeping the sign of zero. */
    static double round(double f) {
        if (f >= -0.5 && f < 0.5) {
            return 0.0 * f;
        }
        double rounded = Math.floor(f);
        if (f - rounded >= 0.5) {
            rounded += 1;
        }
        return rounded;
    }

    private static boolean isBlank(char c) {
        return c == ' ' || c == '\t' || c == '\n' || c == '\r';
    }

    /** libxml2's xmlXPathStringEvalNumber: number(string) and the numeric literals of expressions. */
    public static double stringToNumber(String s) {
        int i = 0;
        int n = s.length();
        while (i < n && isBlank(s.charAt(i))) {
            i++;
        }
        boolean negative = false;
        if (i < n && s.charAt(i) == '-') {
            negative = true;
            i++;
        }
        if (i >= n || (s.charAt(i) != '.' && (s.charAt(i) < '0' || s.charAt(i) > '9'))) {
            return Double.NaN;
        }
        double ret = 0;
        boolean ok = false;
        while (i < n && s.charAt(i) >= '0' && s.charAt(i) <= '9') {
            ret = ret * 10 + (s.charAt(i) - '0');
            ok = true;
            i++;
        }
        if (i < n && s.charAt(i) == '.') {
            i++;
            if ((i >= n || s.charAt(i) < '0' || s.charAt(i) > '9') && !ok) {
                return Double.NaN;
            }
            int frac = 0;
            double fraction = 0;
            while (i < n && s.charAt(i) == '0' && frac < 20) {
                frac++;
                i++;
            }
            int max = frac + 20;
            while (i < n && s.charAt(i) >= '0' && s.charAt(i) <= '9' && frac < max) {
                fraction = fraction * 10 + (s.charAt(i) - '0');
                frac++;
                i++;
            }
            fraction /= Math.pow(10.0, frac);
            ret = ret + fraction;
            while (i < n && s.charAt(i) >= '0' && s.charAt(i) <= '9') {
                i++;
            }
        }
        int exponent = 0;
        boolean exponentNegative = false;
        if (i < n && (s.charAt(i) == 'e' || s.charAt(i) == 'E')) {
            i++;
            if (i < n && s.charAt(i) == '-') {
                exponentNegative = true;
                i++;
            } else if (i < n && s.charAt(i) == '+') {
                i++;
            }
            while (i < n && s.charAt(i) >= '0' && s.charAt(i) <= '9') {
                if (exponent < 1000000) {
                    exponent = exponent * 10 + (s.charAt(i) - '0');
                }
                i++;
            }
        }
        while (i < n && isBlank(s.charAt(i))) {
            i++;
        }
        if (i < n) {
            return Double.NaN;
        }
        if (negative) {
            ret = -ret;
        }
        if (exponentNegative) {
            exponent = -exponent;
        }
        return ret * Math.pow(10.0, exponent);
    }

    /**
     * libxml2's xmlXPathCastNumberToString / xmlXPathFormatNumber: integers as integers, 15 significant digits,
     * {@code 1e+20} / {@code 1.5e-07} outside 1e-5..1e9, {@code NaN}, {@code Infinity}, {@code -Infinity}.
     */
    public static String numberToString(double d) {
        if (Double.isNaN(d)) {
            return "NaN";
        }
        if (Double.isInfinite(d)) {
            return d > 0 ? "Infinity" : "-Infinity";
        }
        if (d == 0) {
            return "0";
        }
        if (d > Integer.MIN_VALUE && d < Integer.MAX_VALUE && d == (int) d) {
            return Integer.toString((int) d);
        }
        double abs = Math.abs(d);
        String sign = d < 0 ? "-" : "";
        if (abs > 1e9 || abs < 1e-5) {
            return sign + scientific(abs);
        }
        int integerPlace = (int) Math.log10(abs);
        int fractionPlace = integerPlace > 0 ? 14 - integerPlace : 15 - integerPlace;
        String plain = new BigDecimal(abs).setScale(fractionPlace, RoundingMode.HALF_EVEN).toPlainString();
        return sign + trimZeros(plain);
    }

    private static String trimZeros(String plain) {
        if (plain.indexOf('.') < 0) {
            return plain;
        }
        int end = plain.length();
        while (plain.charAt(end - 1) == '0') {
            end--;
        }
        if (plain.charAt(end - 1) == '.') {
            end--;
        }
        return plain.substring(0, end);
    }

    /** C's {@code %.14e} with the trailing fraction zeros removed. */
    private static String scientific(double abs) {
        BigDecimal rounded = new BigDecimal(abs).round(new MathContext(15, RoundingMode.HALF_EVEN));
        String digits = rounded.unscaledValue().toString();
        int exponent = digits.length() - 1 - rounded.scale();
        String mantissa = digits.length() > 1 ? digits.charAt(0) + "." + digits.substring(1) : digits;
        mantissa = trimZeros(mantissa);
        int e = Math.abs(exponent);
        return mantissa + "e" + (exponent < 0 ? "-" : "+") + (e < 10 ? "0" : "") + e;
    }
}