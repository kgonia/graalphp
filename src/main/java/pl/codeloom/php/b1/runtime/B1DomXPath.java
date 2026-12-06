package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.core.CoreArgs;
import pl.codeloom.php.core.xml.DomCore;
import pl.codeloom.php.core.xml.DomException;
import pl.codeloom.php.core.xml.DomNodeList;
import pl.codeloom.php.core.xml.XmlDoc;
import pl.codeloom.php.core.xml.XmlDoctype;
import pl.codeloom.php.core.xml.XmlNode;
import pl.codeloom.php.core.xml.XmlStrings;
import pl.codeloom.php.core.xml.XmlXPath;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Class definitions and method dispatch for {@code DOMImplementation}, {@code DOMNodeList}, {@code DOMNamedNodeMap},
 * {@code DOMXPath}, and {@code InternalIterator}.
 */
final class B1DomXPath {
    private B1DomXPath() {
    }

    private static final int IMPL_HAS_FEATURE = 1, IMPL_CREATE_DOCTYPE = 2, IMPL_CREATE_DOC = 3;
    private static final int LIST_ITEM = 10, LIST_COUNT = 11, LIST_GET_ITER = 12;
    private static final int MAP_ITEM = 20, MAP_GET_NAMED = 21, MAP_GET_NAMED_NS = 22, MAP_COUNT = 23, MAP_GET_ITER = 24;
    private static final int ITER_REWIND = 30, ITER_VALID = 31, ITER_CURRENT = 32, ITER_KEY = 33, ITER_NEXT = 34;
    private static final int XP_CONSTRUCT = 40, XP_REGISTER_NS = 41, XP_QUERY = 42, XP_EVALUATE = 43,
            XP_REG_PHP_FUNCS = 44, XP_REG_PHP_FUNC_NS = 45, XP_QUOTE = 46;

    static void installClasses(Map<String, B1RequestContext.ClassDef> into) {
        B1RequestContext.ClassDef iterAgg = into.get("iteratoraggregate");
        B1RequestContext.ClassDef countable = into.get("countable");
        B1RequestContext.ClassDef iterator = into.get("iterator");

        installImplementation(into);
        installNodeList(into, iterAgg, countable);
        installNamedNodeMap(into, iterAgg, countable);
        installInternalIterator(into, iterator);
        installXPath(into);
    }

    private static void installImplementation(Map<String, B1RequestContext.ClassDef> into) {
        Map<String, B1Callable> m = new LinkedHashMap<>();
        Map<String, String> names = new LinkedHashMap<>();
        add(m, names, "DOMImplementation", "hasFeature", IMPL_HAS_FEATURE, 2, false, "feature", "version");
        add(m, names, "DOMImplementation", "createDocumentType", IMPL_CREATE_DOCTYPE, 1, false,
                "qualifiedName", "publicId", "systemId");
        add(m, names, "DOMImplementation", "createDocument", IMPL_CREATE_DOC, 0, false,
                "namespace", "qualifiedName", "doctype");
        into.put("domimplementation", B1Linkage.builtinSubClass("DOMImplementation", null, List.of(),
                m, names, Map.of(), List.of(), 0));
    }

    private static void installNodeList(Map<String, B1RequestContext.ClassDef> into,
            B1RequestContext.ClassDef iterAgg, B1RequestContext.ClassDef countable) {
        Map<String, B1Callable> m = new LinkedHashMap<>();
        Map<String, String> names = new LinkedHashMap<>();
        add(m, names, "DOMNodeList", "item", LIST_ITEM, 1, false, "index");
        add(m, names, "DOMNodeList", "count", LIST_COUNT, 0, false);
        add(m, names, "DOMNodeList", "getIterator", LIST_GET_ITER, 0, false);
        into.put("domnodelist", B1Linkage.builtinSubClass("DOMNodeList", null, List.of(iterAgg, countable),
                m, names, Map.of(), List.of(), 0));
    }

    private static void installNamedNodeMap(Map<String, B1RequestContext.ClassDef> into,
            B1RequestContext.ClassDef iterAgg, B1RequestContext.ClassDef countable) {
        Map<String, B1Callable> m = new LinkedHashMap<>();
        Map<String, String> names = new LinkedHashMap<>();
        add(m, names, "DOMNamedNodeMap", "item", MAP_ITEM, 1, false, "index");
        add(m, names, "DOMNamedNodeMap", "getNamedItem", MAP_GET_NAMED, 1, false, "qualifiedName");
        add(m, names, "DOMNamedNodeMap", "getNamedItemNS", MAP_GET_NAMED_NS, 2, false, "namespace", "localName");
        add(m, names, "DOMNamedNodeMap", "count", MAP_COUNT, 0, false);
        add(m, names, "DOMNamedNodeMap", "getIterator", MAP_GET_ITER, 0, false);
        into.put("domnamednodemap", B1Linkage.builtinSubClass("DOMNamedNodeMap", null, List.of(iterAgg, countable),
                m, names, Map.of(), List.of(), 0));
    }

    private static void installInternalIterator(Map<String, B1RequestContext.ClassDef> into,
            B1RequestContext.ClassDef iterator) {
        Map<String, B1Callable> m = new LinkedHashMap<>();
        Map<String, String> names = new LinkedHashMap<>();
        add(m, names, "InternalIterator", "rewind", ITER_REWIND, 0, false);
        add(m, names, "InternalIterator", "valid", ITER_VALID, 0, false);
        add(m, names, "InternalIterator", "current", ITER_CURRENT, 0, false);
        add(m, names, "InternalIterator", "key", ITER_KEY, 0, false);
        add(m, names, "InternalIterator", "next", ITER_NEXT, 0, false);
        into.put("internaliterator", B1Linkage.builtinSubClass("InternalIterator", null, List.of(iterator),
                m, names, Map.of(), List.of(), B1Linkage.FINAL));
    }

    private static void installXPath(Map<String, B1RequestContext.ClassDef> into) {
        Map<String, B1Callable> m = new LinkedHashMap<>();
        Map<String, String> names = new LinkedHashMap<>();
        add(m, names, "DOMXPath", "__construct", XP_CONSTRUCT, 1, false, "document", "registerNodeNS");
        add(m, names, "DOMXPath", "registerNamespace", XP_REGISTER_NS, 2, false, "prefix", "namespace");
        add(m, names, "DOMXPath", "query", XP_QUERY, 1, false, "expression", "contextNode", "registerNodeNS");
        add(m, names, "DOMXPath", "evaluate", XP_EVALUATE, 1, false, "expression", "contextNode", "registerNodeNS");
        add(m, names, "DOMXPath", "registerPhpFunctions", XP_REG_PHP_FUNCS, 0, false, "restrict");
        add(m, names, "DOMXPath", "registerPhpFunctionNS", XP_REG_PHP_FUNC_NS, 3, false, "namespaceURI", "name", "callable");
        add(m, names, "DOMXPath", "quote", XP_QUOTE, 1, true, "str");
        into.put("domxpath", B1Linkage.builtinSubClass("DOMXPath", null, List.of(),
                m, names, Map.of(), List.of(), 0));
    }

    private static void add(Map<String, B1Callable> map, Map<String, String> names, String cls, String method,
            int id, int min, boolean isStatic, String... params) {
        String lower = pl.codeloom.php.ir.AsciiCase.lower(method);
        AuxMethod fn = new AuxMethod(cls + "::" + method, id, min, isStatic, params);
        map.put(lower, fn);
        names.put(lower, method);
    }

    /** Zero-allocating fixed-arity callable for auxiliary DOM classes (B1Lint B1-06 clean). */
    private static final class AuxMethod extends B1Callable {
        private final int id;
        private final int min;

        AuxMethod(String display, int id, int min, boolean isStatic, String... params) {
            super(new boolean[params.length], params);
            this.display = display;
            this.id = id;
            this.min = min;
            this.requiredParams = min;
            this.isStatic = isStatic;
        }

        @Override
        public Object invoke0(B1RequestContext ctx, B1Object self) {
            return exec(ctx, self, 0, OMITTED, OMITTED, OMITTED);
        }

        @Override
        public Object invoke1(B1RequestContext ctx, B1Object self, Object a) {
            return exec(ctx, self, 1, a, OMITTED, OMITTED);
        }

        @Override
        public Object invoke2(B1RequestContext ctx, B1Object self, Object a, Object b) {
            return exec(ctx, self, 2, a, b, OMITTED);
        }

        @Override
        public Object invoke3(B1RequestContext ctx, B1Object self, Object a, Object b, Object c) {
            return exec(ctx, self, 3, a, b, c);
        }

        @Override
        public Object invoke(B1RequestContext ctx, B1Object self, Object[] args) {
            if (args.length > arity()) {
                throw arityError(ctx, args.length);
            }
            return exec(ctx, self, args.length,
                    args.length > 0 ? args[0] : OMITTED,
                    args.length > 1 ? args[1] : OMITTED,
                    args.length > 2 ? args[2] : OMITTED);
        }

        private B1Thrown arityError(B1RequestContext ctx, int count) {
            int max = arity();
            int expected = count < min ? min : max;
            String limit = min == max ? "exactly" : count < min ? "at least" : "at most";
            return ctx.error("ArgumentCountError", display + "() expects " + limit + " " + expected + " argument"
                    + (expected == 1 ? "" : "s") + ", " + count + " given");
        }

        private Object exec(B1RequestContext ctx, B1Object self, int count, Object a, Object b, Object c) {
            if (count < min || count > arity()) {
                throw arityError(ctx, count);
            }
            try {
                if (id < 10) {
                    return execImpl(ctx, this, a, b, c);
                }
                if (id < 20) {
                    return execList(ctx, self, this, a);
                }
                if (id < 30) {
                    return execMap(ctx, self, this, a, b);
                }
                if (id < 40) {
                    return execIter(ctx, self, id);
                }
                return execXPath(ctx, self, this, a, b, c);
            } catch (RuntimeException ex) {
                throw B1XmlState.mapException(ctx, display, ex);
            }
        }
    }

    private static Object execImpl(B1RequestContext ctx, AuxMethod fn, Object a, Object b, Object c) {
        B1CoreHost host = ctx.builtins().host;
        switch (fn.id) {
            case IMPL_HAS_FEATURE: {
                byte[] feature = CoreArgs.string(host, a, fn.display, 1, "feature");
                byte[] version = CoreArgs.string(host, b, fn.display, 2, "version");
                return Boolean.valueOf(DomCore.hasFeature(feature, version));
            }
            case IMPL_CREATE_DOCTYPE: {
                byte[] qname = CoreArgs.string(host, a, fn.display, 1, "qualifiedName");
                byte[] pub = b == B1Callable.OMITTED ? new byte[0] : CoreArgs.string(host, b, fn.display, 2, "publicId");
                byte[] sys = c == B1Callable.OMITTED ? new byte[0] : CoreArgs.string(host, c, fn.display, 3, "systemId");
                XmlDoctype dt = DomCore.createDocumentType(qname, pub, sys);
                return B1XmlState.wrapDomNode(ctx, dt);
            }
            case IMPL_CREATE_DOC: {
                byte[] ns = a == B1Callable.OMITTED || a == null
                        ? null : CoreArgs.string(host, a, fn.display, 1, "namespace", "?string");
                byte[] qname = b == B1Callable.OMITTED
                        ? new byte[0] : CoreArgs.string(host, b, fn.display, 2, "qualifiedName");
                XmlDoctype dt = null;
                if (c != B1Callable.OMITTED && c != null) {
                    if (!(c instanceof B1InternalObject in && in.internal() instanceof B1XmlState.DomNodeHandle dh
                            && dh.node instanceof XmlDoctype found)) {
                        throw CoreArgs.typeError(host, fn.display, 3, "doctype", "?DOMDocumentType", c);
                    }
                    dt = found;
                }
                XmlDoc doc = DomCore.createImplementationDocument(ctx.builtins().core.libxml, ns, qname, dt);
                B1XmlState.drainWarnings(ctx, fn.display);
                if (dt != null) {
                    B1XmlState.adoptSubtreeRefs(ctx, dt, doc);
                }
                return B1XmlState.wrapDomNode(ctx, doc);
            }
            default:
                throw new IllegalStateException(fn.display);
        }
    }

    private static Object execList(B1RequestContext ctx, B1Object self, AuxMethod fn, Object a) {
        B1XmlState.DomListHandle h = (B1XmlState.DomListHandle) ((B1InternalObject) self).internal();
        switch (fn.id) {
            case LIST_ITEM: {
                long idx = CoreArgs.integer(ctx.builtins().host, a, fn.display, 1, "index");
                if (idx < 0 || idx > Integer.MAX_VALUE) {
                    return null;
                }
                return B1XmlState.wrapDomNode(ctx, h.list.item((int) idx));
            }
            case LIST_COUNT:
                return Long.valueOf(h.list.length());
            case LIST_GET_ITER: {
                XmlDoc doc = h.list.length() > 0 && h.list.item(0) != null ? h.list.item(0).ownerDocument() : null;
                B1XmlState.DocRef docRef = ctx.builtins().xml.docRefFor(ctx, doc);
                return ctx.allocateInternal("InternalIterator", new B1XmlState.DomIterHandle(h.list, null, docRef));
            }
            default:
                throw new IllegalStateException(fn.display);
        }
    }

    private static Object execMap(B1RequestContext ctx, B1Object self, AuxMethod fn, Object a, Object b) {
        B1XmlState.DomMapHandle h = (B1XmlState.DomMapHandle) ((B1InternalObject) self).internal();
        B1CoreHost host = ctx.builtins().host;
        switch (fn.id) {
            case MAP_ITEM: {
                long idx = CoreArgs.integer(host, a, fn.display, 1, "index");
                if (idx < 0 || idx > Integer.MAX_VALUE) {
                    return null;
                }
                return B1XmlState.wrapDomNode(ctx, h.map.item((int) idx));
            }
            case MAP_GET_NAMED: {
                byte[] qn = CoreArgs.string(host, a, fn.display, 1, "qualifiedName");
                return B1XmlState.wrapDomNode(ctx, h.map.getNamedItem(qn));
            }
            case MAP_GET_NAMED_NS: {
                byte[] ns = a == null ? null : CoreArgs.string(host, a, fn.display, 1, "namespace", "?string");
                byte[] local = CoreArgs.string(host, b, fn.display, 2, "localName");
                return B1XmlState.wrapDomNode(ctx, h.map.getNamedItemNS(ns, local));
            }
            case MAP_COUNT:
                return Long.valueOf(h.map.length());
            case MAP_GET_ITER: {
                XmlDoc doc = h.map.length() > 0 && h.map.item(0) != null ? h.map.item(0).ownerDocument() : null;
                B1XmlState.DocRef docRef = ctx.builtins().xml.docRefFor(ctx, doc);
                return ctx.allocateInternal("InternalIterator", new B1XmlState.DomIterHandle(null, h.map, docRef));
            }
            default:
                throw new IllegalStateException(fn.display);
        }
    }

    private static Object execIter(B1RequestContext ctx, B1Object self, int id) {
        Object raw = ((B1InternalObject) self).internal();
        if (raw instanceof B1DateState.PeriodIterObj periodIter) {
            int op = switch (id) {
                case ITER_REWIND -> 0;
                case ITER_VALID -> 1;
                case ITER_CURRENT -> 2;
                case ITER_KEY -> 3;
                case ITER_NEXT -> 4;
                default -> throw new IllegalStateException("unknown iter id " + id);
            };
            return B1DatePeriod.dispatchPeriodIter(ctx, periodIter, op);
        }
        if (raw instanceof B1PdoIterator pdo) {
            return pdo.operation(switch (id) {
                case ITER_REWIND -> "rewind"; case ITER_VALID -> "valid"; case ITER_CURRENT -> "current";
                case ITER_KEY -> "key"; case ITER_NEXT -> "next"; default -> throw new IllegalStateException();
            });
        }
        if (raw instanceof B1WeakClasses.WeakMapIter wmIter) {
            int op = switch (id) {
                case ITER_REWIND -> 0;
                case ITER_VALID -> 1;
                case ITER_CURRENT -> 2;
                case ITER_KEY -> 3;
                case ITER_NEXT -> 4;
                default -> throw new IllegalStateException("unknown iter id " + id);
            };
            return wmIter.step(op);
        }
        B1XmlState.DomIterHandle h = (B1XmlState.DomIterHandle) raw;
        switch (id) {
            case ITER_REWIND:
                h.index = 0;
                return null;
            case ITER_VALID: {
                int len = h.list != null ? h.list.length() : h.map.length();
                return Boolean.valueOf(h.index >= 0 && h.index < len);
            }
            case ITER_CURRENT: {
                XmlNode n = h.list != null ? h.list.item(h.index) : h.map.item(h.index);
                return B1XmlState.wrapDomNode(ctx, n);
            }
            case ITER_KEY: {
                if (h.list != null) {
                    return Long.valueOf(h.index);
                }
                XmlNode n = h.map.item(h.index);
                if (n == null) {
                    return null;
                }
                String k = n.localName() != null ? n.localName() : (n.name() == null ? "" : n.name());
                return B1Bytes.ofUtf8(k);
            }
            case ITER_NEXT:
                h.index++;
                return null;
            default:
                throw new IllegalStateException("iter op " + id);
        }
    }

    private static Object execXPath(B1RequestContext ctx, B1Object self, AuxMethod fn, Object a, Object b, Object c) {
        B1CoreHost host = ctx.builtins().host;
        if (fn.id == XP_QUOTE) {
            String s = XmlStrings.str(CoreArgs.string(host, a, fn.display, 1, "str"));
            return B1Bytes.ofUtf8(xpathQuote(s));
        }
        if (fn.id == XP_CONSTRUCT) {
            if (!(a instanceof B1InternalObject in && in.internal() instanceof B1XmlState.DomNodeHandle dh
                    && dh.node instanceof XmlDoc doc)) {
                throw CoreArgs.typeError(host, fn.display, 1, "document", "DOMDocument", a);
            }
            boolean regNs = b == B1Callable.OMITTED || CoreArgs.bool(host, b, fn.display, 2, "registerNodeNS");
            XmlXPath xp = DomCore.createXPath(doc, regNs);
            B1XmlState.DocRef docRef = ctx.builtins().xml.docRefFor(ctx, doc);
            ((B1InternalObject) self).setInternal(new B1XmlState.DomXPathHandle(ctx, xp, docRef));
            return null;
        }
        B1XmlState.DomXPathHandle h = (B1XmlState.DomXPathHandle) ((B1InternalObject) self).internal();
        if (h == null) {
            throw ctx.error("Error", fn.display + "(): Invalid State Error");
        }
        switch (fn.id) {
            case XP_REGISTER_NS: {
                byte[] prefix = CoreArgs.string(host, a, fn.display, 1, "prefix");
                byte[] uri = CoreArgs.string(host, b, fn.display, 2, "namespace");
                return Boolean.valueOf(DomCore.xpathRegisterNamespace(h.xpath, prefix, uri));
            }
            case XP_QUERY: {
                byte[] expr = CoreArgs.string(host, a, fn.display, 1, "expression");
                XmlNode context = xpathContextNode(host, fn, b, h.xpath.document());
                boolean regNs = c == B1Callable.OMITTED
                        ? h.xpath.registersNodeNamespaces()
                        : CoreArgs.bool(host, c, fn.display, 3, "registerNodeNS");
                DomNodeList list = DomCore.xpathQuery(h.xpath, ctx.builtins().core.libxml, expr, context, regNs);
                B1XmlState.drainWarnings(ctx, fn.display);
                return list == null ? Boolean.FALSE : B1XmlState.wrapNodeList(ctx, list, h.xpath.document());
            }
            case XP_EVALUATE: {
                byte[] expr = CoreArgs.string(host, a, fn.display, 1, "expression");
                XmlNode context = xpathContextNode(host, fn, b, h.xpath.document());
                boolean regNs = c == B1Callable.OMITTED
                        ? h.xpath.registersNodeNamespaces()
                        : CoreArgs.bool(host, c, fn.display, 3, "registerNodeNS");
                XmlXPath.Result res = DomCore.xpathEvaluate(h.xpath, ctx.builtins().core.libxml, expr, context, regNs);
                B1XmlState.drainWarnings(ctx, fn.display);
                if (res == null) {
                    return Boolean.FALSE;
                }
                return switch (res) {
                    case XmlXPath.NodeSet set -> B1XmlState.wrapNodeList(ctx, DomNodeList.snapshot(set.nodes()), h.xpath.document());
                    case XmlXPath.NumberResult num -> Double.valueOf(num.value());
                    case XmlXPath.StringResult str -> B1Bytes.ofUtf8(str.value());
                    case XmlXPath.BooleanResult bool -> Boolean.valueOf(bool.value());
                };
            }
            case XP_REG_PHP_FUNCS: {
                h.phpFunctionsEnabled = true;
                if (a == B1Callable.OMITTED || a == null) {
                    h.allowedPhpFunctions = null;
                } else if (a instanceof B1Bytes || a instanceof String) {
                    if (h.allowedPhpFunctions == null) {
                        h.allowedPhpFunctions = new HashSet<>();
                    }
                    h.allowedPhpFunctions.add(pl.codeloom.php.ir.AsciiCase.lower(a.toString()));
                } else if (a instanceof B1Array arr) {
                    if (h.allowedPhpFunctions == null) {
                        h.allowedPhpFunctions = new HashSet<>();
                    }
                    for (int i = 0; i < arr.size(); i++) {
                        h.allowedPhpFunctions.add(pl.codeloom.php.ir.AsciiCase.lower(ctx.string(arr.valueAt(i))));
                    }
                } else {
                    throw CoreArgs.typeError(host, fn.display, 1, "restrict", "array|string|null", a);
                }
                installXPathBridge(ctx, h);
                return null;
            }
            case XP_REG_PHP_FUNC_NS: {
                String ns = XmlStrings.str(CoreArgs.string(host, a, fn.display, 1, "namespaceURI"));
                String name = XmlStrings.str(CoreArgs.string(host, b, fn.display, 2, "name"));
                if (!ctx.isCallable(c)) {
                    throw CoreArgs.typeError(host, fn.display, 3, "callable", "callable", c);
                }
                h.putNsFunction(ns, name, c);
                installXPathBridge(ctx, h);
                return null;
            }
            default:
                throw new IllegalStateException(fn.display);
        }
    }

    private static XmlNode xpathContextNode(B1CoreHost host, AuxMethod fn, Object arg, XmlDoc owner) {
        if (arg == B1Callable.OMITTED || arg == null) {
            return null;
        }
        if (!(arg instanceof B1InternalObject in && in.internal() instanceof B1XmlState.DomNodeHandle dh && dh.node != null)) {
            throw CoreArgs.typeError(host, fn.display, 2, "contextNode", "?DOMNode", arg);
        }
        XmlDoc nodeDoc = dh.node instanceof XmlDoc d ? d : dh.node.ownerDocument();
        if (nodeDoc != owner) {
            throw new DomException(DomException.WRONG_DOCUMENT_ERR);
        }
        return dh.node;
    }

    private static void installXPathBridge(B1RequestContext ctx, B1XmlState.DomXPathHandle h) {
        DomCore.xpathRegisterPhpFunctions(h.xpath, new B1XPathFunctions(ctx, h));
    }

    private static String xpathQuote(String s) {
        if (s.indexOf('\'') < 0) {
            return "'" + s + "'";
        }
        if (s.indexOf('"') < 0) {
            return "\"" + s + "\"";
        }
        StringBuilder sb = new StringBuilder("concat(");
        int len = s.length();
        int i = 0;
        boolean first = true;
        while (i < len) {
            int sq = s.indexOf('\'', i);
            int dq = s.indexOf('"', i);
            int nextSq = sq < 0 ? len : sq;
            int nextDq = dq < 0 ? len : dq;
            if (!first) {
                sb.append(',');
            }
            first = false;
            if (nextSq < nextDq) {
                sb.append('"').append(s, i, nextDq).append('"');
                i = nextDq;
            } else {
                sb.append('\'').append(s, i, nextSq).append('\'');
                i = nextSq;
            }
        }
        sb.append(')');
        return sb.toString();
    }

    /** Bridges {@code DOMXPath::registerPhpFunctions} and {@code registerPhpFunctionNS} to B1 callables. */
    private static final class B1XPathFunctions implements XmlXPath.Functions {
        private final B1RequestContext ctx;
        private final B1XmlState.DomXPathHandle handle;

        B1XPathFunctions(B1RequestContext ctx, B1XmlState.DomXPathHandle handle) {
            this.ctx = ctx;
            this.handle = handle;
        }

        @Override
        public Object apply(String namespaceUri, String name, List<Object> args) {
            Object callable = null;
            int argStart = 0;
            boolean asString = false;
            if (XmlXPath.PHP_NAMESPACE.equals(namespaceUri)
                    && ("function".equals(name) || "functionString".equals(name))) {
                if (!handle.phpFunctionsEnabled || args.isEmpty()) {
                    return null;
                }
                String fnName = String.valueOf(args.get(0));
                if (handle.allowedPhpFunctions != null
                        && !handle.allowedPhpFunctions.contains(pl.codeloom.php.ir.AsciiCase.lower(fnName))) {
                    ctx.diagnostic("Warning", "DOMXPath::evaluate(): Not allowed to call handler '" + fnName + "()'");
                    return null;
                }
                callable = B1Bytes.ofUtf8(fnName);
                argStart = 1;
                asString = "functionString".equals(name);
            } else if (handle.nsFunctions != null) {
                Map<String, Object> perNs = handle.nsFunctions.get(namespaceUri);
                if (perNs != null) {
                    callable = perNs.get(name);
                }
            }
            if (callable == null) {
                return null;
            }
            Object[] phpArgs = new Object[args.size() - argStart];
            try {
                for (int i = argStart; i < args.size(); i++) {
                    phpArgs[i - argStart] = toPhpArg(args.get(i), asString);
                }
                Object res = ctx.callInternal(callable, phpArgs);
                try {
                    return fromPhpResult(res);
                } finally {
                    B1Object.release(ctx, res);
                }
            } finally {
                for (Object a : phpArgs) {
                    B1Object.release(ctx, a);
                }
            }
        }

        private Object toPhpArg(Object v, boolean asString) {
            if (v instanceof Double d) {
                return asString ? B1Bytes.ofUtf8(XmlXPath.numberToString(d.doubleValue())) : d;
            }
            if (v instanceof Boolean b) {
                return asString ? B1Bytes.ofUtf8(b ? "true" : "false") : b;
            }
            if (v instanceof String s) {
                return B1Bytes.ofUtf8(s);
            }
            if (v instanceof List<?> nodes) {
                if (asString) {
                    if (nodes.isEmpty()) {
                        return B1Bytes.ofUtf8("");
                    }
                    XmlNode first = (XmlNode) nodes.get(0);
                    return B1Bytes.ofUtf8(first.textContent());
                }
                B1Array arr = new B1Array(nodes.size());
                for (Object item : nodes) {
                    B1InternalObject wrapped = B1XmlState.wrapDomNode(ctx, (XmlNode) item);
                    try {
                        arr.append(ctx, wrapped);
                    } finally {
                        B1Object.release(ctx, wrapped);
                    }
                }
                return arr;
            }
            return B1Bytes.ofUtf8("");
        }

        private Object fromPhpResult(Object res) {
            if (res == null) {
                return "";
            }
            if (res instanceof Boolean b) {
                return b;
            }
            if (res instanceof Long n) {
                return Double.valueOf(n.doubleValue());
            }
            if (res instanceof Double d) {
                return d;
            }
            if (res instanceof B1InternalObject in && in.internal() instanceof B1XmlState.DomNodeHandle dh && dh.node != null) {
                List<XmlNode> single = new ArrayList<>(1);
                single.add(dh.node);
                return single;
            }
            return ctx.string(res);
        }
    }
}
