package pl.codeloom.php.core.xml;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * XPath 1.0 over the shared graph: what {@code DOMXPath::query / evaluate / registerNamespace} and
 * {@code SimpleXMLElement::xpath / registerXPathNamespace} run on (libxml2's xpath.c in php-src).
 *
 * <h2>Contract (TODO(XML-2) implements it)</h2>
 * <ul>
 *   <li>{@link #compile} parses an expression once (cacheable per request); a syntax error is reported as libxml2
 *       does ({@code LibxmlError} level 2 code 1207 "Invalid expression" / "Undefined namespace prefix" 1219, PHP warning
 *       "DOMXPath::query(): Invalid expression") and yields null (PHP false).</li>
 *   <li>{@link #evaluate} runs it with a context node (the document when null): all 13 axes, node tests
 *       ({@code node()}, {@code text()}, {@code comment()}, {@code processing-instruction()}, QName / NCName:*
 *       resolved through {@link #registerNamespace} and, when {@code registerNodeNs}, the context node's in-scope
 *       declarations), predicates with proximity positions, the core function library (string / number / boolean /
 *       node-set functions, {@code id()} TODO with getElementById), and {@code DOMXPath::registerPhpFunctions} as an
 *       adapter callback hook.</li>
 *   <li>Node-sets come back in document order without duplicates; attribute nodes are the graph's ATTRIBUTE nodes and
 *       namespace nodes are synthesized as {@code DOMNameSpaceNode}-like nodes (adapter concern).</li>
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

    /** A compiled expression (opaque; TODO(XML-2): the AST). */
    public static final class Expression {
        final String source;

        Expression(String source) {
            this.source = source;
        }

        public String source() {
            return source;
        }
    }

    private final XmlDoc doc;
    private final boolean registerNodeNs;
    /** registerNamespace()'s prefix bindings (per DOMXPath object). */
    private final Map<String, String> namespaces = new LinkedHashMap<>();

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

    /** DOMXPath::registerNamespace(string $prefix, string $namespace): bool. */
    public boolean registerNamespace(String prefix, String uri) {
        namespaces.put(prefix, uri);
        return true;
    }

    /** The URI bound to prefix by {@link #registerNamespace}, or null. */
    public String registeredNamespace(String prefix) {
        return namespaces.get(prefix);
    }

    /** Parses expression; null (PHP false) after reporting a syntax error to state. TODO(XML-2). */
    public Expression compile(String expression, LibxmlState state) {
        throw new UnsupportedOperationException("TODO(XML-2): XPath 1.0 parser");
    }

    /** Evaluates against context (the document when null). TODO(XML-2). */
    public Result evaluate(Expression expression, XmlNode context, LibxmlState state) {
        throw new UnsupportedOperationException("TODO(XML-2): XPath 1.0 evaluator");
    }
}
