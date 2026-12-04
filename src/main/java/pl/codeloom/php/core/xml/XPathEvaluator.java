package pl.codeloom.php.core.xml;

import pl.codeloom.php.core.xml.XPathAst.Binary;
import pl.codeloom.php.core.xml.XPathAst.Call;
import pl.codeloom.php.core.xml.XPathAst.Expr;
import pl.codeloom.php.core.xml.XPathAst.Filter;
import pl.codeloom.php.core.xml.XPathAst.Neg;
import pl.codeloom.php.core.xml.XPathAst.NumLit;
import pl.codeloom.php.core.xml.XPathAst.PathExpr;
import pl.codeloom.php.core.xml.XPathAst.Step;
import pl.codeloom.php.core.xml.XPathAst.StrLit;
import pl.codeloom.php.core.xml.XPathAst.VarRef;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * One evaluation of a compiled expression (libxml2's xmlXPathCompOpEval over the shared graph). Values are
 * {@link Double}, {@link String}, {@link Boolean} and {@code List<XmlNode>} (a node-set, always in document order
 * without duplicates). All state - the in-scope prefix map, the lazily built document-order index, the synthesized
 * namespace nodes - lives in this instance, so nothing is static or shared between requests.
 */
final class XPathEvaluator {
    /** The context triple (node, proximity position, context size). */
    record Ctx(XmlNode node, int position, int size) {
    }

    private final XmlXPath owner;
    private final LibxmlState state;
    /** Effective prefix bindings: registerNamespace() entries overridden by the context node's declarations. */
    private final Map<String, String> prefixes;
    /** Pre-order index of every node of the trees seen so far (attributes and namespace nodes excluded). */
    private final Map<XmlNode, Integer> order = new IdentityHashMap<>();
    private int nextOrder;
    /** The namespace nodes synthesized per element (stable identity within one evaluation). */
    private final Map<XmlNode, List<XmlXPath.NamespaceNode>> namespaceNodes = new IdentityHashMap<>();
    /** id() lookup table of the document, built on first use. */
    private Map<String, XmlNode> ids;

    XPathEvaluator(XmlXPath owner, LibxmlState state, Map<String, String> prefixes) {
        this.owner = owner;
        this.state = state;
        this.prefixes = prefixes;
    }

    // ---------------------------------------------------------------- expressions

    Object eval(Expr e, Ctx c) {
        return switch (e) {
            case NumLit n -> n.value();
            case StrLit t -> t.value();
            case VarRef v -> throw new XPathError(XPathError.UNDEF_VARIABLE);
            case Neg n -> -toNumber(eval(n.operand(), c));
            case Binary b -> evalBinary(b, c);
            case Call f -> evalCall(f, c);
            case Filter f -> evalFilter(f, c);
            case PathExpr p -> evalPath(p, c);
        };
    }

    private Object evalBinary(Binary b, Ctx c) {
        switch (b.op()) {
            case XPathAst.OP_OR:
                return toBoolean(eval(b.left(), c)) || toBoolean(eval(b.right(), c));
            case XPathAst.OP_AND:
                return toBoolean(eval(b.left(), c)) && toBoolean(eval(b.right(), c));
            case XPathAst.OP_UNION:
                return union(eval(b.left(), c), eval(b.right(), c));
            default:
                break;
        }
        Object l = eval(b.left(), c);
        Object r = eval(b.right(), c);
        switch (b.op()) {
            case XPathAst.OP_EQ, XPathAst.OP_NE, XPathAst.OP_LT, XPathAst.OP_LE, XPathAst.OP_GT, XPathAst.OP_GE:
                return compare(b.op(), l, r);
            case XPathAst.OP_ADD:
                return toNumber(l) + toNumber(r);
            case XPathAst.OP_SUB:
                return toNumber(l) - toNumber(r);
            case XPathAst.OP_MUL:
                return toNumber(l) * toNumber(r);
            case XPathAst.OP_DIV:
                return toNumber(l) / toNumber(r);
            default:
                return toNumber(l) % toNumber(r);
        }
    }

    private List<XmlNode> union(Object l, Object r) {
        List<XmlNode> a = nodes(l);
        List<XmlNode> b = nodes(r);
        List<XmlNode> out = new ArrayList<>(a.size() + b.size());
        Set<XmlNode> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (XmlNode n : a) {
            if (seen.add(n)) {
                out.add(n);
            }
        }
        for (XmlNode n : b) {
            if (seen.add(n)) {
                out.add(n);
            }
        }
        sort(out);
        return out;
    }

    @SuppressWarnings("unchecked")
    private static List<XmlNode> nodes(Object v) {
        if (v instanceof List<?>) {
            return (List<XmlNode>) v;
        }
        throw new XPathError(XPathError.INVALID_TYPE);
    }

    // ---------------------------------------------------------------- conversions

    boolean toBoolean(Object v) {
        if (v instanceof Boolean b) {
            return b;
        }
        if (v instanceof Double d) {
            return !(d == 0.0 || Double.isNaN(d));
        }
        if (v instanceof String s) {
            return !s.isEmpty();
        }
        return !((List<?>) v).isEmpty();
    }

    double toNumber(Object v) {
        if (v instanceof Double d) {
            return d;
        }
        if (v instanceof Boolean b) {
            return b ? 1.0 : 0.0;
        }
        return XmlXPath.stringToNumber(toStr(v));
    }

    String toStr(Object v) {
        if (v instanceof String s) {
            return s;
        }
        if (v instanceof Double d) {
            return XmlXPath.numberToString(d);
        }
        if (v instanceof Boolean b) {
            return b ? "true" : "false";
        }
        List<XmlNode> list = nodes(v);
        return list.isEmpty() ? "" : stringValue(first(list));
    }

    /** The first node of a node-set in document order. */
    private XmlNode first(List<XmlNode> list) {
        XmlNode best = list.get(0);
        for (int i = 1; i < list.size(); i++) {
            if (compareNodes(list.get(i), best) < 0) {
                best = list.get(i);
            }
        }
        return best;
    }

    /** The XPath string-value of a node. */
    static String stringValue(XmlNode n) {
        switch (n.type) {
            case XmlNode.ELEMENT, XmlNode.DOCUMENT, XmlNode.HTML_DOCUMENT, XmlNode.FRAGMENT, XmlNode.ENTITY_REF:
                return n.textContent();
            case XmlNode.DOCTYPE:
                return "";
            default:
                return n.value == null ? "" : n.value;
        }
    }

    // ---------------------------------------------------------------- comparisons

    private boolean compare(int op, Object l, Object r) {
        boolean ln = l instanceof List<?>;
        boolean rn = r instanceof List<?>;
        if (ln && rn) {
            for (XmlNode x : nodes(l)) {
                String sx = stringValue(x);
                for (XmlNode y : nodes(r)) {
                    if (compareScalar(op, sx, stringValue(y))) {
                        return true;
                    }
                }
            }
            return false;
        }
        if (ln || rn) {
            Object other = ln ? r : l;
            List<XmlNode> set = nodes(ln ? l : r);
            if (other instanceof Boolean) {
                Boolean setBool = !set.isEmpty();
                return ln ? compareScalar(op, setBool, other) : compareScalar(op, other, setBool);
            }
            for (XmlNode x : set) {
                String sx = stringValue(x);
                if (ln ? compareScalar(op, sx, other) : compareScalar(op, other, sx)) {
                    return true;
                }
            }
            return false;
        }
        return compareScalar(op, l, r);
    }

    private boolean compareScalar(int op, Object l, Object r) {
        if (op == XPathAst.OP_EQ || op == XPathAst.OP_NE) {
            boolean eq;
            if (l instanceof Boolean || r instanceof Boolean) {
                eq = toBoolean(l) == toBoolean(r);
            } else if (l instanceof Double || r instanceof Double) {
                eq = toNumber(l) == toNumber(r);
            } else {
                eq = toStr(l).equals(toStr(r));
            }
            return op == XPathAst.OP_EQ ? eq : !eq;
        }
        double a = toNumber(l);
        double b = toNumber(r);
        switch (op) {
            case XPathAst.OP_LT:
                return a < b;
            case XPathAst.OP_LE:
                return a <= b;
            case XPathAst.OP_GT:
                return a > b;
            default:
                return a >= b;
        }
    }

    // ---------------------------------------------------------------- paths and steps

    private Object evalFilter(Filter f, Ctx c) {
        List<XmlNode> set = nodes(eval(f.primary(), c));
        for (Expr pred : f.predicates()) {
            set = applyPredicate(set, pred);
        }
        return set;
    }

    private Object evalPath(PathExpr p, Ctx c) {
        List<XmlNode> current;
        if (p.base() != null) {
            current = nodes(eval(p.base(), c));
        } else if (p.absolute()) {
            current = List.of(c.node().ownerDocument());
        } else {
            current = List.of(c.node());
        }
        for (Step step : p.steps()) {
            current = applyStep(current, step);
        }
        return current;
    }

    private List<XmlNode> applyStep(List<XmlNode> input, Step step) {
        String uri = null;
        if (step.prefix() != null) {
            uri = resolvePrefix(step.prefix());
            if (uri == null) {
                throw new XPathError(XPathError.UNDEF_PREFIX);
            }
        }
        List<XmlNode> out = new ArrayList<>();
        Set<XmlNode> seen = input.size() > 1 ? Collections.newSetFromMap(new IdentityHashMap<>()) : null;
        for (XmlNode n : input) {
            List<XmlNode> candidates = new ArrayList<>();
            collectAxis(n, step, uri, candidates);
            for (Expr pred : step.predicates()) {
                candidates = applyPredicate(candidates, pred);
            }
            if (seen == null) {
                out = candidates;
            } else {
                for (XmlNode m : candidates) {
                    if (seen.add(m)) {
                        out.add(m);
                    }
                }
            }
        }
        if (seen != null) {
            sort(out);
        } else if (isReverse(step.axis())) {
            Collections.reverse(out);
        }
        return out;
    }

    private static boolean isReverse(int axis) {
        return axis == XPathAst.ANCESTOR || axis == XPathAst.ANCESTOR_OR_SELF || axis == XPathAst.PRECEDING
                || axis == XPathAst.PRECEDING_SIBLING;
    }

    private List<XmlNode> applyPredicate(List<XmlNode> in, Expr pred) {
        int size = in.size();
        if (pred instanceof NumLit lit) {
            double d = lit.value();
            int idx = (int) d;
            if (d == idx && idx >= 1 && idx <= size) {
                return new ArrayList<>(List.of(in.get(idx - 1)));
            }
            return new ArrayList<>();
        }
        List<XmlNode> out = new ArrayList<>();
        for (int i = 0; i < size; i++) {
            Object v = eval(pred, new Ctx(in.get(i), i + 1, size));
            boolean keep = v instanceof Double d ? d == (i + 1) : toBoolean(v);
            if (keep) {
                out.add(in.get(i));
            }
        }
        return out;
    }

    String resolvePrefix(String prefix) {
        if (prefix.equals("xml")) {
            return XmlNamespace.XML_URI;
        }
        return prefixes.get(prefix);
    }

    // ---------------------------------------------------------------- axes

    private void collectAxis(XmlNode n, Step s, String uri, List<XmlNode> out) {
        switch (s.axis()) {
            case XPathAst.CHILD:
                for (XmlNode k = n.firstChild; k != null; k = k.next) {
                    add(k, s, uri, out);
                }
                break;
            case XPathAst.DESCENDANT:
                collectDescendants(n, s, uri, out);
                break;
            case XPathAst.DESCENDANT_OR_SELF:
                add(n, s, uri, out);
                collectDescendants(n, s, uri, out);
                break;
            case XPathAst.SELF:
                add(n, s, uri, out);
                break;
            case XPathAst.PARENT:
                if (parentOf(n) != null) {
                    add(parentOf(n), s, uri, out);
                }
                break;
            case XPathAst.ANCESTOR:
                for (XmlNode a = parentOf(n); a != null; a = a.parent) {
                    add(a, s, uri, out);
                }
                break;
            case XPathAst.ANCESTOR_OR_SELF:
                add(n, s, uri, out);
                for (XmlNode a = parentOf(n); a != null; a = a.parent) {
                    add(a, s, uri, out);
                }
                break;
            case XPathAst.ATTRIBUTE:
                if (n.type == XmlNode.ELEMENT) {
                    for (XmlNode a = n.firstAttr; a != null; a = a.next) {
                        add(a, s, uri, out);
                    }
                }
                break;
            case XPathAst.NAMESPACE:
                if (n.type == XmlNode.ELEMENT) {
                    for (XmlNode ns : namespaceNodesOf(n)) {
                        add(ns, s, uri, out);
                    }
                }
                break;
            default:
                collectSiblingAxes(n, s, uri, out);
                break;
        }
    }

    private void collectSiblingAxes(XmlNode n, Step s, String uri, List<XmlNode> out) {
        boolean attached = n.type == XmlNode.ATTRIBUTE || n.type == XmlXPath.NAMESPACE_NODE;
        XmlNode start = attached ? n.parent : n;
        switch (s.axis()) {
            case XPathAst.FOLLOWING_SIBLING:
                for (XmlNode k = attached ? null : n.next; k != null; k = k.next) {
                    add(k, s, uri, out);
                }
                break;
            case XPathAst.PRECEDING_SIBLING:
                for (XmlNode k = attached ? null : n.prev; k != null; k = k.prev) {
                    add(k, s, uri, out);
                }
                break;
            case XPathAst.FOLLOWING:
                if (start != null) {
                    collectFollowing(start, s, uri, out);
                }
                break;
            default:
                if (start != null) {
                    collectPreceding(start, s, uri, out);
                }
                break;
        }
    }

    /** following: libxml2's xmlXPathNextFollowing (from an attribute, the owner's children are skipped too). */
    private void collectFollowing(XmlNode start, Step s, String uri, List<XmlNode> out) {
        XmlDoc doc = start.ownerDocument();
        XmlNode cur = nextFollowingFrom(start, doc);
        while (cur != null) {
            add(cur, s, uri, out);
            cur = cur.firstChild != null ? cur.firstChild : nextFollowingFrom(cur, doc);
        }
    }

    /** preceding: reverse document order before {@code start}, ancestors excluded. */
    private void collectPreceding(XmlNode start, Step s, String uri, List<XmlNode> out) {
        XmlNode cur = start;
        XmlNode ancestor = start.parent;
        while (true) {
            if (cur.prev != null) {
                cur = cur.prev;
                while (cur.lastChild != null) {
                    cur = cur.lastChild;
                }
                add(cur, s, uri, out);
            } else {
                cur = cur.parent;
                if (cur == null) {
                    return;
                }
                if (cur == ancestor) {
                    ancestor = ancestor.parent;
                } else {
                    add(cur, s, uri, out);
                }
            }
        }
    }

    /** The node after {@code cur} that is not a descendant: next sibling, else the nearest ancestor's next sibling. */
    private static XmlNode nextFollowingFrom(XmlNode cur, XmlDoc doc) {
        if (cur.next != null) {
            return cur.next;
        }
        XmlNode up = cur.parent;
        while (up != null) {
            if (up == doc) {
                return null;
            }
            if (up.next != null) {
                return up.next;
            }
            up = up.parent;
        }
        return null;
    }
    private static XmlNode parentOf(XmlNode n) {
        return n.parent;
    }

    private void collectDescendants(XmlNode root, Step s, String uri, List<XmlNode> out) {
        if (root.type == XmlNode.ATTRIBUTE || root.type == XmlXPath.NAMESPACE_NODE) {
            return;
        }
        XmlNode n = root.firstChild;
        while (n != null) {
            add(n, s, uri, out);
            if (n.firstChild != null) {
                n = n.firstChild;
                continue;
            }
            while (n != null && n != root && n.next == null) {
                n = n.parent;
            }
            n = n == null || n == root ? null : n.next;
        }
    }

    private void add(XmlNode n, Step s, String uri, List<XmlNode> out) {
        if (matches(n, s, uri)) {
            out.add(n);
        }
    }

    // ---------------------------------------------------------------- node tests

    private static String namespaceUriOf(XmlNode n) {
        if (n.ns != null) {
            return n.ns.uri;
        }
        if (n.type == XmlNode.ATTRIBUTE && n.name != null && n.name.startsWith("xml:")) {
            return XmlNamespace.XML_URI;
        }
        return null;
    }

    private static boolean principal(XmlNode n, int axis) {
        if (axis == XPathAst.ATTRIBUTE) {
            return n.type == XmlNode.ATTRIBUTE;
        }
        if (axis == XPathAst.NAMESPACE) {
            return n.type == XmlXPath.NAMESPACE_NODE;
        }
        return n.type == XmlNode.ELEMENT;
    }

    private boolean matches(XmlNode n, Step s, String uri) {
        switch (s.test()) {
            case XPathAst.TEST_NODE:
                return n.type != XmlNode.DOCTYPE && n.type != XmlNode.ENTITY_REF && n.type != XmlNode.FRAGMENT;
            case XPathAst.TEST_TEXT:
                return n.type == XmlNode.TEXT || n.type == XmlNode.CDATA;
            case XPathAst.TEST_COMMENT:
                return n.type == XmlNode.COMMENT;
            case XPathAst.TEST_PI:
                return n.type == XmlNode.PI && (s.local() == null || s.local().equals(n.name));
            case XPathAst.TEST_STAR:
                return principal(n, s.axis());
            case XPathAst.TEST_PREFIX_STAR:
                return principal(n, s.axis()) && n.type != XmlXPath.NAMESPACE_NODE && uri.equals(namespaceUriOf(n));
            default:
                if (!principal(n, s.axis())) {
                    return false;
                }
                if (n.type == XmlXPath.NAMESPACE_NODE) {
                    return uri == null && s.local().equals(n.name);
                }
                String local = n.localName != null ? n.localName : n.name;
                if (!s.local().equals(local)) {
                    return false;
                }
                String actual = namespaceUriOf(n);
                return uri == null ? actual == null : uri.equals(actual);
        }
    }

    // ---------------------------------------------------------------- namespace nodes

    private List<XmlXPath.NamespaceNode> namespaceNodesOf(XmlNode element) {
        List<XmlXPath.NamespaceNode> cached = namespaceNodes.get(element);
        if (cached != null) {
            return cached;
        }
        // libxml2 yields xml first, then the in-scope declarations innermost-first reversed (oracle-verified)
        List<XmlNamespace> scope = new ArrayList<>();
        Set<String> seenPrefixes = new java.util.HashSet<>();
        for (XmlNode e = element; e != null; e = e.parent) {
            for (XmlNamespace d = e.nsDefs; d != null; d = d.next) {
                if (seenPrefixes.add(d.prefix == null ? "" : d.prefix)) {
                    scope.add(d);
                }
            }
        }
        Collections.reverse(scope);
        List<XmlXPath.NamespaceNode> list = new ArrayList<>();
        list.add(new XmlXPath.NamespaceNode(element, "xml", XmlNamespace.XML_URI, 0));
        for (XmlNamespace d : scope) {
            list.add(new XmlXPath.NamespaceNode(element, d.prefix, d.uri, list.size()));
        }
        namespaceNodes.put(element, list);
        return list;
    }

    // ---------------------------------------------------------------- document order

    private int baseOrder(XmlNode n) {
        XmlNode base = n;
        if (n.type == XmlNode.ATTRIBUTE || n.type == XmlXPath.NAMESPACE_NODE) {
            base = n.parent;
            if (base == null) {
                return -1;
            }
        }
        Integer idx = order.get(base);
        if (idx == null) {
            XmlNode top = base;
            while (top.parent != null) {
                top = top.parent;
            }
            indexTree(top);
            idx = order.get(base);
        }
        return idx == null ? -1 : idx;
    }

    private void indexTree(XmlNode root) {
        XmlNode n = root;
        while (n != null) {
            order.put(n, nextOrder++);
            if (n.firstChild != null) {
                n = n.firstChild;
                continue;
            }
            while (n != null && n != root && n.next == null) {
                n = n.parent;
            }
            n = n == null || n == root ? null : n.next;
        }
    }

    private static int rank(XmlNode n) {
        if (n.type == XmlXPath.NAMESPACE_NODE) {
            return 1;
        }
        return n.type == XmlNode.ATTRIBUTE ? 2 : 0;
    }

    private static int sub(XmlNode n) {
        if (n instanceof XmlXPath.NamespaceNode ns) {
            return ns.sortKey;
        }
        int i = 0;
        if (n.type == XmlNode.ATTRIBUTE) {
            for (XmlNode a = n.prev; a != null; a = a.prev) {
                i++;
            }
        }
        return i;
    }

    int compareNodes(XmlNode a, XmlNode b) {
        if (a == b) {
            return 0;
        }
        int c = Integer.compare(baseOrder(a), baseOrder(b));
        if (c != 0) {
            return c;
        }
        c = Integer.compare(rank(a), rank(b));
        if (c != 0) {
            return c;
        }
        return Integer.compare(sub(a), sub(b));
    }

    void sort(List<XmlNode> list) {
        if (list.size() > 1) {
            list.sort(this::compareNodes);
        }
    }

    // ---------------------------------------------------------------- functions

    private Object evalCall(Call f, Ctx c) {
        List<Object> args = new ArrayList<>(f.args().size());
        for (Expr a : f.args()) {
            args.add(eval(a, c));
        }
        if (f.prefix() == null) {
            return XPathFunctions.core(this, f.name(), args, c);
        }
        String uri = resolvePrefix(f.prefix());
        if (uri == null) {
            state.report(new LibxmlError(XmlOptions.LIBXML_ERR_ERROR, 1, 0,
                    "xmlXPathCompOpEval: function " + f.name() + " bound to undefined prefix " + f.prefix(), "", 0));
            throw new XPathError();
        }
        return external(uri, f.name(), args);
    }

    private Object external(String uri, String name, List<Object> args) {
        XmlXPath.Functions functions = owner.functions();
        if (functions == null) {
            state.report(new LibxmlError(XmlOptions.LIBXML_ERR_ERROR, 1, 0,
                    "xmlXPathCompOpEval: function " + name + " not found", "", 0));
            throw new XPathError(XPathError.UNKNOWN_FUNC);
        }
        Object r = functions.apply(uri, name, args);
        if (r == null) {
            return "";
        }
        if (r instanceof Number num) {
            return num.doubleValue();
        }
        if (r instanceof List<?>) {
            List<XmlNode> list = new ArrayList<>(nodes(r));
            Set<XmlNode> seen = Collections.newSetFromMap(new IdentityHashMap<>());
            list.removeIf(n -> !seen.add(n));
            sort(list);
            return list;
        }
        return r;
    }

    /** Reports the generic "function not found" pair for an unknown unprefixed function and aborts. */
    XPathError unknownFunction(String name) {
        state.report(new LibxmlError(XmlOptions.LIBXML_ERR_ERROR, 1, 0,
                "xmlXPathCompOpEval: function " + name + " not found", "", 0));
        return new XPathError(XPathError.UNKNOWN_FUNC);
    }

    /** The element whose xml:id is {@code id}, in the document of {@code from}. */
    XmlNode elementById(XmlNode from, String id) {
        if (ids == null) {
            ids = new HashMap<>();
            XmlDoc doc = from.ownerDocument();
            for (XmlNode n = doc; n != null; n = nextInTree(n, doc)) {
                if (n.type == XmlNode.ELEMENT) {
                    for (XmlNode a = n.firstAttr; a != null; a = a.next) {
                        if (XmlXPath.isIdAttribute(a)) {
                            ids.putIfAbsent(a.value, n);
                        }
                    }
                }
            }
        }
        return ids.get(id);
    }

    private static XmlNode nextInTree(XmlNode n, XmlNode root) {
        if (n.firstChild != null) {
            return n.firstChild;
        }
        XmlNode cur = n;
        while (cur != null && cur != root) {
            if (cur.next != null) {
                return cur.next;
            }
            cur = cur.parent;
        }
        return null;
    }
}
