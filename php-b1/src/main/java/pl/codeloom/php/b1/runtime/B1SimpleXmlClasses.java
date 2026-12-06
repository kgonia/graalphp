package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.core.CoreArgs;
import pl.codeloom.php.core.xml.SimpleXmlCore;
import pl.codeloom.php.core.xml.SimpleXmlIterator;
import pl.codeloom.php.core.xml.SxeRef;
import pl.codeloom.php.core.xml.XmlDoc;
import pl.codeloom.php.core.xml.XmlNode;
import pl.codeloom.php.core.xml.XmlStrings;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Class definitions, methods, property/dimension handlers, casts, comparisons, cloning and property-table conversion
 * for {@code SimpleXMLElement} and {@code SimpleXMLIterator}.
 */
final class B1SimpleXmlClasses {
    private B1SimpleXmlClasses() {
    }

    private static final int CONSTRUCT = 1, AS_XML = 2, XPATH = 3, REGISTER_XPATH_NS = 4, GET_NS = 5, GET_DOC_NS = 6,
            CHILDREN = 7, ATTRIBUTES = 8, ADD_CHILD = 9, ADD_ATTR = 10, GET_NAME = 11, TO_STRING = 12,
            DEBUG_INFO = 13, COUNT = 14, REWIND = 15, VALID = 16, CURRENT = 17, KEY = 18, NEXT = 19,
            HAS_CHILDREN = 20, GET_CHILDREN = 21;

    static void installClasses(Map<String, B1RequestContext.ClassDef> into) {
        B1RequestContext.ClassDef stringable = into.get("stringable");
        B1RequestContext.ClassDef countable = into.get("countable");
        B1RequestContext.ClassDef recIter = into.get("recursiveiterator");

        Map<String, B1Callable> m = new LinkedHashMap<>();
        Map<String, String> names = new LinkedHashMap<>();
        add(m, names, "__construct", CONSTRUCT, 1, "data", "options", "dataIsURL", "namespaceOrPrefix", "isPrefix");
        add(m, names, "asXML", AS_XML, 0, "filename");
        add(m, names, "saveXML", AS_XML, 0, "filename");
        add(m, names, "xpath", XPATH, 1, "expression");
        add(m, names, "registerXPathNamespace", REGISTER_XPATH_NS, 2, "prefix", "namespace");
        add(m, names, "getNamespaces", GET_NS, 0, "recursive");
        add(m, names, "getDocNamespaces", GET_DOC_NS, 0, "recursive", "fromRoot");
        add(m, names, "children", CHILDREN, 0, "namespaceOrPrefix", "isPrefix");
        add(m, names, "attributes", ATTRIBUTES, 0, "namespaceOrPrefix", "isPrefix");
        add(m, names, "addChild", ADD_CHILD, 1, "qualifiedName", "value", "namespace");
        add(m, names, "addAttribute", ADD_ATTR, 2, "qualifiedName", "value", "namespace");
        add(m, names, "getName", GET_NAME, 0);
        add(m, names, "__toString", TO_STRING, 0);
        add(m, names, "__debugInfo", DEBUG_INFO, 0);
        add(m, names, "count", COUNT, 0);
        add(m, names, "rewind", REWIND, 0);
        add(m, names, "valid", VALID, 0);
        add(m, names, "current", CURRENT, 0);
        add(m, names, "key", KEY, 0);
        add(m, names, "next", NEXT, 0);
        add(m, names, "hasChildren", HAS_CHILDREN, 0);
        add(m, names, "getChildren", GET_CHILDREN, 0);

        B1RequestContext.ClassDef sxe = B1Linkage.builtinSubClass("SimpleXMLElement", null,
                List.of(stringable, countable, recIter), m, names, Map.of(), List.of(), 0);
        into.put("simplexmlelement", sxe);
        into.put("simplexmliterator", B1Linkage.builtinSubClass("SimpleXMLIterator", sxe, List.of(),
                Map.of(), Map.of(), Map.of(), List.of(), 0));
    }

    private static void add(Map<String, B1Callable> map, Map<String, String> names, String method, int id, int min,
            String... params) {
        String lower = pl.codeloom.php.ir.AsciiCase.lower(method);
        map.put(lower, new SxeMethod("SimpleXMLElement::" + method, id, min, params));
        names.put(lower, method);
    }

    /** Zero-allocating fixed-arity callable for SimpleXMLElement methods (B1Lint B1-06 clean). */
    private static final class SxeMethod extends B1Callable {
        private final int id;
        private final int min;

        SxeMethod(String display, int id, int min, String... params) {
            super(new boolean[params.length], params);
            this.display = display;
            this.id = id;
            this.min = min;
            this.requiredParams = min;
        }

        @Override
        public Object invoke0(B1RequestContext ctx, B1Object self) {
            return exec(ctx, self, 0, OMITTED, OMITTED, OMITTED, OMITTED, OMITTED);
        }

        @Override
        public Object invoke1(B1RequestContext ctx, B1Object self, Object a) {
            return exec(ctx, self, 1, a, OMITTED, OMITTED, OMITTED, OMITTED);
        }

        @Override
        public Object invoke2(B1RequestContext ctx, B1Object self, Object a, Object b) {
            return exec(ctx, self, 2, a, b, OMITTED, OMITTED, OMITTED);
        }

        @Override
        public Object invoke3(B1RequestContext ctx, B1Object self, Object a, Object b, Object c) {
            return exec(ctx, self, 3, a, b, c, OMITTED, OMITTED);
        }

        @Override
        public Object invoke(B1RequestContext ctx, B1Object self, Object[] args) {
            if (args.length > arity()) {
                throw arityError(ctx, args.length);
            }
            return exec(ctx, self, args.length,
                    args.length > 0 ? args[0] : OMITTED,
                    args.length > 1 ? args[1] : OMITTED,
                    args.length > 2 ? args[2] : OMITTED,
                    args.length > 3 ? args[3] : OMITTED,
                    args.length > 4 ? args[4] : OMITTED);
        }

        private B1Thrown arityError(B1RequestContext ctx, int count) {
            int max = arity();
            int expected = count < min ? min : max;
            String limit = min == max ? "exactly" : count < min ? "at least" : "at most";
            return ctx.error("ArgumentCountError", display + "() expects " + limit + " " + expected + " argument"
                    + (expected == 1 ? "" : "s") + ", " + count + " given");
        }

        private Object exec(B1RequestContext ctx, B1Object self, int count,
                Object a, Object b, Object c, Object d, Object e) {
            if (count < min || count > arity()) {
                throw arityError(ctx, count);
            }
            try {
                if (id == CONSTRUCT) {
                    return construct(ctx, self, this, a, b, c, d, e);
                }
                if (id >= REWIND) {
                    return execIter(ctx, self, id);
                }
                return execMethod(ctx, self, this, a, b, c);
            } catch (RuntimeException ex) {
                throw B1XmlState.mapException(ctx, display, ex);
            }
        }
    }

    private static Object construct(B1RequestContext ctx, B1Object self, SxeMethod fn,
            Object a, Object b, Object c, Object d, Object e) {
        B1CoreHost host = ctx.builtins().host;
        byte[] data = CoreArgs.string(host, a, fn.display, 1, "data");
        long opts = b == B1Callable.OMITTED ? 0L : CoreArgs.integer(host, b, fn.display, 2, "options");
        boolean dataIsUrl = c != B1Callable.OMITTED && CoreArgs.bool(host, c, fn.display, 3, "dataIsURL");
        String ns = d == B1Callable.OMITTED ? "" : XmlStrings.str(CoreArgs.string(host, d, fn.display, 4, "namespaceOrPrefix"));
        boolean isPrefix = e != B1Callable.OMITTED && CoreArgs.bool(host, e, fn.display, 5, "isPrefix");

        byte[] source = data;
        String uri = null;
        if (dataIsUrl) {
            uri = XmlStrings.str(data);
            source = B1XmlState.readFileBytes(ctx, fn.display, data);
        }
        SxeRef ref;
        try {
            ref = SimpleXmlCore.construct(ctx.xmlBackend(), ctx.builtins().core.libxml,
                    source, opts, dataIsUrl, uri, ns, isPrefix);
        } finally {
            B1XmlState.drainSimpleXmlWarnings(ctx, fn.display, source);
        }
        XmlDoc doc = ref.node() == null ? null : ref.node().ownerDocument();
        B1XmlState.DocRef docRef = ctx.builtins().xml.docRefFor(ctx, doc);
        ((B1InternalObject) self).setInternal(new B1XmlState.SxeHandle(ref, docRef, self.definition().name()));
        return null;
    }

    private static Object execMethod(B1RequestContext ctx, B1Object self, SxeMethod fn, Object a, Object b, Object c) {
        B1CoreHost host = ctx.builtins().host;
        B1XmlState.SxeHandle h = B1XmlState.requireSxe(ctx, self);
        switch (fn.id) {
            case AS_XML: {
                byte[] filename = a == B1Callable.OMITTED || a == null
                        ? null : CoreArgs.string(host, a, fn.display, 1, "filename", "?string");
                byte[] xml = SimpleXmlCore.asXml(ctx.xmlBackend(), h.ref);
                if (xml == null) {
                    return Boolean.FALSE;
                }
                if (filename != null) {
                    Long written = B1XmlState.writeFileBytes(ctx, fn.display, filename, xml);
                    return Boolean.valueOf(written != null);
                }
                return B1Bytes.wrap(xml);
            }
            case XPATH: {
                byte[] expr = CoreArgs.string(host, a, fn.display, 1, "expression");
                SimpleXmlCore.WarningSink sink = msg -> ctx.diagnostic("Warning", fn.display + "(): " + msg);
                SimpleXmlCore.XPathResult res = SimpleXmlCore.xpathResult(
                        h.ref, h.xpathNamespaces, ctx.builtins().core.libxml, sink, expr);
                B1XmlState.drainWarnings(ctx, fn.display);
                if (res instanceof SimpleXmlCore.XPathResult.Null) {
                    return null;
                }
                if (res instanceof SimpleXmlCore.XPathResult.False) {
                    return Boolean.FALSE;
                }
                SimpleXmlCore.XPathResult.Nodes nodes = (SimpleXmlCore.XPathResult.Nodes) res;
                B1Array out = new B1Array(nodes.nodes().size());
                for (SxeRef r : nodes.nodes()) {
                    B1InternalObject w = B1XmlState.wrapSxe(ctx, r, h.className);
                    try {
                        out.append(ctx, w);
                    } finally {
                        B1Object.release(ctx, w);
                    }
                }
                return out;
            }
            case REGISTER_XPATH_NS: {
                byte[] prefix = CoreArgs.string(host, a, fn.display, 1, "prefix");
                byte[] uri = CoreArgs.string(host, b, fn.display, 2, "namespace");
                return Boolean.valueOf(SimpleXmlCore.registerXPathNamespace(h.xpathNamespaces(), prefix, uri));
            }
            case GET_NS: {
                boolean rec = a != B1Callable.OMITTED && CoreArgs.bool(host, a, fn.display, 1, "recursive");
                return mapToArray(ctx, SimpleXmlCore.getNamespaces(h.ref, rec));
            }
            case GET_DOC_NS: {
                boolean rec = a != B1Callable.OMITTED && CoreArgs.bool(host, a, fn.display, 1, "recursive");
                boolean fromRoot = b == B1Callable.OMITTED || CoreArgs.bool(host, b, fn.display, 2, "fromRoot");
                if (h.ref.node() == null) {
                    return Boolean.FALSE;
                }
                return mapToArray(ctx, SimpleXmlCore.getDocNamespaces(h.ref, rec, fromRoot));
            }
            case CHILDREN: {
                String ns = a == B1Callable.OMITTED || a == null
                        ? null : XmlStrings.str(CoreArgs.string(host, a, fn.display, 1, "namespaceOrPrefix", "?string"));
                boolean isPrefix = b != B1Callable.OMITTED && CoreArgs.bool(host, b, fn.display, 2, "isPrefix");
                return B1XmlState.wrapSxe(ctx, SimpleXmlCore.children(h.ref, ns, isPrefix), h.className);
            }
            case ATTRIBUTES: {
                String ns = a == B1Callable.OMITTED || a == null
                        ? null : XmlStrings.str(CoreArgs.string(host, a, fn.display, 1, "namespaceOrPrefix", "?string"));
                boolean isPrefix = b != B1Callable.OMITTED && CoreArgs.bool(host, b, fn.display, 2, "isPrefix");
                return B1XmlState.wrapSxe(ctx, SimpleXmlCore.attributes(h.ref, ns, isPrefix), h.className);
            }
            case ADD_CHILD: {
                byte[] qname = CoreArgs.string(host, a, fn.display, 1, "qualifiedName");
                byte[] val = b == B1Callable.OMITTED || b == null
                        ? null : CoreArgs.string(host, b, fn.display, 2, "value", "?string");
                byte[] ns = c == B1Callable.OMITTED || c == null
                        ? null : CoreArgs.string(host, c, fn.display, 3, "namespace", "?string");
                SimpleXmlCore.WarningSink sink = msg -> ctx.diagnostic("Warning", fn.display + "(): " + msg);
                SxeRef created = SimpleXmlCore.addChild(h.ref, ctx.builtins().core.libxml, sink, qname, val, ns);
                B1XmlState.drainWarnings(ctx, fn.display);
                return B1XmlState.wrapSxe(ctx, created, h.className);
            }
            case ADD_ATTR: {
                byte[] qname = CoreArgs.string(host, a, fn.display, 1, "qualifiedName");
                byte[] val = CoreArgs.string(host, b, fn.display, 2, "value");
                byte[] ns = c == B1Callable.OMITTED || c == null
                        ? null : CoreArgs.string(host, c, fn.display, 3, "namespace", "?string");
                SimpleXmlCore.WarningSink sink = msg -> ctx.diagnostic("Warning", fn.display + "(): " + msg);
                SimpleXmlCore.addAttribute(h.ref, sink, qname, val, ns);
                return null;
            }
            case GET_NAME:
                return B1Bytes.wrap(SimpleXmlCore.getName(h.ref));
            case TO_STRING:
                return B1Bytes.wrap(SimpleXmlCore.stringValue(h.ref));
            case DEBUG_INFO:
                return propertyArray(ctx, h);
            case COUNT:
                return Long.valueOf(SimpleXmlCore.count(h.ref));
            default:
                throw new IllegalStateException(fn.display);
        }
    }

    private static Object execIter(B1RequestContext ctx, B1Object self, int id) {
        B1XmlState.SxeHandle h = B1XmlState.requireSxe(ctx, self);
        SimpleXmlIterator cursor = h.cursor();
        switch (id) {
            case REWIND:
                cursor.rewind();
                return null;
            case VALID:
                return Boolean.valueOf(cursor.valid());
            case CURRENT:
                return B1XmlState.wrapSxe(ctx, cursor.current(), h.className);
            case KEY:
                return B1Bytes.wrap(cursor.key());
            case NEXT:
                cursor.next();
                return null;
            case HAS_CHILDREN:
                return Boolean.valueOf(cursor.hasChildren());
            case GET_CHILDREN: {
                SimpleXmlIterator sub = cursor.getChildren();
                return sub == null ? null : B1XmlState.wrapSxe(ctx, sub.ref(), h.className);
            }
            default:
                throw new IllegalStateException("sxe iter op " + id);
        }
    }

    private static B1Array mapToArray(B1RequestContext ctx, Map<String, String> map) {
        B1Array out = new B1Array(map.size());
        for (Map.Entry<String, String> e : map.entrySet()) {
            out.put(ctx, B1Bytes.ofUtf8(e.getKey()), B1Bytes.ofUtf8(e.getValue()));
        }
        return out;
    }

    // ---------------------------------------------------------------- property-table view (var_dump / print_r / (array) / json_encode)

    /** Converts {@link SimpleXmlCore#propertyTable(SxeRef)} into a borrowed property-table array for json_encode. */
    static Object[] propertyTable(B1RequestContext ctx, B1XmlState.SxeHandle h) {
        B1Array props = ctx.keep(propertyArray(ctx, h));
        Object[] table = new Object[props.size() * 2];
        for (int i = 0; i < props.size(); i++) {
            Object k = props.keyAt(i);
            table[2 * i] = k instanceof Long n ? Long.toString(n.longValue())
                    : new String(B1Bytes.bytes(k), java.nio.charset.StandardCharsets.ISO_8859_1);
            table[2 * i + 1] = props.rawAt(i);
        }
        return table;
    }

    /** Converts {@link SimpleXmlCore#propertyTable(SxeRef)} into an owned {@link B1Array}. */
    static B1Array propertyArray(B1RequestContext ctx, B1XmlState.SxeHandle h) {
        List<SimpleXmlCore.PropEntry> entries = SimpleXmlCore.propertyTable(h.ref);
        B1Array out = new B1Array(entries.size());
        for (SimpleXmlCore.PropEntry entry : entries) {
            Object val = convertPropValue(ctx, entry.value(), h.className);
            try {
                if (entry.key() instanceof Integer idx) {
                    out.put(ctx, Long.valueOf(idx.longValue()), val);
                } else {
                    out.put(ctx, B1Bytes.ofUtf8(String.valueOf(entry.key())), val);
                }
            } finally {
                B1Object.release(ctx, val);
            }
        }
        return out;
    }

    private static Object convertPropValue(B1RequestContext ctx, SimpleXmlCore.PropValue val, String className) {
        if (val instanceof SimpleXmlCore.PropValue.Text t) {
            return B1Bytes.wrap(t.value());
        }
        if (val instanceof SimpleXmlCore.PropValue.Attrs a) {
            B1Array arr = new B1Array(a.attributes().size());
            for (Map.Entry<String, byte[]> e : a.attributes().entrySet()) {
                arr.put(ctx, B1Bytes.ofUtf8(e.getKey()), B1Bytes.wrap(e.getValue()));
            }
            return arr;
        }
        if (val instanceof SimpleXmlCore.PropValue.Element el) {
            return B1XmlState.wrapSxe(ctx, el.ref(), className);
        }
        SimpleXmlCore.PropValue.ListValue list = (SimpleXmlCore.PropValue.ListValue) val;
        B1Array arr = new B1Array(list.items().size());
        for (SimpleXmlCore.PropValue item : list.items()) {
            Object v = convertPropValue(ctx, item, className);
            try {
                arr.append(ctx, v);
            } finally {
                B1Object.release(ctx, v);
            }
        }
        return arr;
    }

    // ---------------------------------------------------------------- property & dimension handlers

    static Object readProperty(B1RequestContext ctx, B1InternalObject self, String name, boolean quiet) {
        B1XmlState.SxeHandle h = B1XmlState.requireSxe(ctx, self);
        byte[] nameBytes = XmlStrings.bytes(name);
        if (quiet && !SimpleXmlCore.propIsset(h.ref, nameBytes)) {
            return null;
        }
        SxeRef prop = SimpleXmlCore.propertyGet(h.ref, nameBytes);
        return ctx.keep(B1XmlState.wrapSxe(ctx, prop, h.className));
    }

    static Object readPropertyForWrite(B1RequestContext ctx, B1InternalObject self, String name) {
        B1XmlState.SxeHandle h = B1XmlState.requireSxe(ctx, self);
        SxeRef prop = SimpleXmlCore.propertyGetForWrite(h.ref, XmlStrings.bytes(name));
        return ctx.keep(B1XmlState.wrapSxe(ctx, prop, h.className));
    }

    static boolean hasProperty(B1RequestContext ctx, B1InternalObject self, String name, boolean empty) {
        B1XmlState.SxeHandle h = B1XmlState.requireSxe(ctx, self);
        byte[] nameBytes = XmlStrings.bytes(name);
        return empty ? !SimpleXmlCore.propEmpty(h.ref, nameBytes) : SimpleXmlCore.propIsset(h.ref, nameBytes);
    }

    static void writeProperty(B1RequestContext ctx, B1InternalObject self, String name, Object value) {
        B1XmlState.SxeHandle h = B1XmlState.requireSxe(ctx, self);
        Object coerced = coerceForCore(ctx, value, false);
        SimpleXmlCore.WarningSink sink = msg -> ctx.diagnostic("Warning", msg);
        try {
            SimpleXmlCore.propertySet(h.ref, sink, XmlStrings.bytes(name), coerced);
        } catch (RuntimeException ex) {
            throw B1XmlState.mapException(ctx, self.definition().name(), ex);
        }
    }

    static void unsetProperty(B1RequestContext ctx, B1InternalObject self, String name) {
        B1XmlState.SxeHandle h = B1XmlState.requireSxe(ctx, self);
        SimpleXmlCore.propertyUnset(h.ref, XmlStrings.bytes(name));
    }

    /** Returns an owned temporary B1Ref holding the child-list wrapper for {@code $sxe->name[] = $v} / {@code $sxe->name[0] = $v}. */
    static B1Ref propertyPlace(B1RequestContext ctx, B1InternalObject self, String name) {
        B1XmlState.SxeHandle h = B1XmlState.requireSxe(ctx, self);
        SxeRef prop = SimpleXmlCore.propertyGet(h.ref, XmlStrings.bytes(name));
        B1InternalObject wrapped = B1XmlState.wrapSxe(ctx, prop, h.className);
        B1Ref temp = new B1Ref();
        temp.adopt(wrapped);
        return ctx.keep(temp);
    }

    static Object readDim(B1RequestContext ctx, B1InternalObject self, Object key, boolean quiet) {
        B1XmlState.SxeHandle h = B1XmlState.requireSxe(ctx, self);
        SxeRef found;
        if (key instanceof Long n) {
            found = SimpleXmlCore.dimGetInt(h.ref, n.longValue());
        } else if (key instanceof B1Bytes || key instanceof String) {
            found = SimpleXmlCore.dimGetKey(h.ref, B1Bytes.bytes(key));
        } else if (key instanceof Boolean b) {
            found = SimpleXmlCore.dimGetInt(h.ref, b ? 1L : 0L);
        } else if (key instanceof Double d) {
            found = SimpleXmlCore.dimGetInt(h.ref, (long) d.doubleValue());
        } else {
            found = SimpleXmlCore.dimGetKey(h.ref, ctx.stringBytes(key));
        }
        return found == null ? null : ctx.keep(B1XmlState.wrapSxe(ctx, found, h.className));
    }

    static boolean issetDim(B1RequestContext ctx, B1InternalObject self, Object key) {
        B1XmlState.SxeHandle h = B1XmlState.requireSxe(ctx, self);
        if (key instanceof Long n) {
            return SimpleXmlCore.dimIssetInt(h.ref, n.longValue());
        }
        if (key instanceof B1Bytes || key instanceof String) {
            return SimpleXmlCore.dimIssetKey(h.ref, B1Bytes.bytes(key));
        }
        if (key instanceof Boolean b) {
            return SimpleXmlCore.dimIssetInt(h.ref, b ? 1L : 0L);
        }
        if (key instanceof Double d) {
            return SimpleXmlCore.dimIssetInt(h.ref, (long) d.doubleValue());
        }
        return SimpleXmlCore.dimIssetKey(h.ref, ctx.stringBytes(key));
    }

    static void writeDim(B1RequestContext ctx, B1InternalObject self, Object key, Object value) {
        B1XmlState.SxeHandle h = B1XmlState.requireSxe(ctx, self);
        SimpleXmlCore.WarningSink sink = msg -> ctx.diagnostic("Warning", msg);
        try {
            if (key == null) {
                Object coerced = coerceForCore(ctx, value, false);
                SimpleXmlCore.propertyAppend(h.ref, coerced);
            } else if (key instanceof Long n) {
                Object coerced = coerceForCore(ctx, value, false);
                SimpleXmlCore.dimSetInt(h.ref, sink, n.longValue(), coerced);
            } else if (key instanceof B1Bytes || key instanceof String) {
                Object coerced = coerceForCore(ctx, value, true);
                SimpleXmlCore.dimSetKey(h.ref, sink, B1Bytes.bytes(key), coerced);
            } else if (key instanceof Boolean b) {
                Object coerced = coerceForCore(ctx, value, false);
                SimpleXmlCore.dimSetInt(h.ref, sink, b ? 1L : 0L, coerced);
            } else if (key instanceof Double d) {
                Object coerced = coerceForCore(ctx, value, false);
                SimpleXmlCore.dimSetInt(h.ref, sink, (long) d.doubleValue(), coerced);
            } else {
                Object coerced = coerceForCore(ctx, value, true);
                SimpleXmlCore.dimSetKey(h.ref, sink, ctx.stringBytes(key), coerced);
            }
        } catch (RuntimeException ex) {
            throw B1XmlState.mapException(ctx, self.definition().name(), ex);
        }
    }

    static void unsetDim(B1RequestContext ctx, B1InternalObject self, Object key) {
        B1XmlState.SxeHandle h = B1XmlState.requireSxe(ctx, self);
        if (key instanceof Long n) {
            SimpleXmlCore.dimUnsetInt(h.ref, n.longValue());
        } else if (key instanceof B1Bytes || key instanceof String) {
            SimpleXmlCore.dimUnsetKey(h.ref, B1Bytes.bytes(key));
        } else if (key instanceof Boolean b) {
            SimpleXmlCore.dimUnsetInt(h.ref, b ? 1L : 0L);
        } else if (key instanceof Double d) {
            SimpleXmlCore.dimUnsetInt(h.ref, (long) d.doubleValue());
        } else {
            SimpleXmlCore.dimUnsetKey(h.ref, ctx.stringBytes(key));
        }
    }

    static Object readDimForWrite(B1RequestContext ctx, B1InternalObject self, Object key) {
        B1XmlState.SxeHandle h = B1XmlState.requireSxe(ctx, self);
        SimpleXmlCore.WarningSink sink = msg -> ctx.diagnostic("Warning", msg);
        SxeRef found;
        if (key instanceof Long n) {
            found = SimpleXmlCore.dimGetIntForWrite(h.ref, sink, n.longValue());
        } else if (key instanceof B1Bytes || key instanceof String) {
            found = SimpleXmlCore.dimGetKey(h.ref, B1Bytes.bytes(key));
        } else if (key instanceof Boolean b) {
            found = SimpleXmlCore.dimGetIntForWrite(h.ref, sink, b ? 1L : 0L);
        } else if (key instanceof Double d) {
            found = SimpleXmlCore.dimGetIntForWrite(h.ref, sink, (long) d.doubleValue());
        } else {
            found = SimpleXmlCore.dimGetKey(h.ref, ctx.stringBytes(key));
        }
        return found == null ? null : ctx.keep(B1XmlState.wrapSxe(ctx, found, h.className));
    }

    static B1Ref dimPlace(B1RequestContext ctx, B1InternalObject self, Object key) {
        Object got = readDimForWrite(ctx, self, key);
        B1Ref temp = new B1Ref();
        temp.adopt(B1Object.retain(got));
        return ctx.keep(temp);
    }

    private static Object coerceForCore(B1RequestContext ctx, Object value, boolean attr) {
        if (value == null || value instanceof Boolean || value instanceof Long || value instanceof Double
                || value instanceof String) {
            return value;
        }
        if (value instanceof B1Bytes b) {
            return b.raw();
        }
        if (value instanceof B1InternalObject in && in.internal() instanceof B1XmlState.SxeHandle sh && sh.ref != null) {
            return sh.ref;
        }
        if (value instanceof B1Object obj && obj.method(ctx, "__tostring") != null) {
            return ctx.stringBytes(obj);
        }
        String target = attr ? "attribute" : "properties";
        throw ctx.error("TypeError", "It's not possible to assign a complex type to " + target + ", "
                + ctx.typeName(value) + " given");
    }

    // ---------------------------------------------------------------- casts, comparisons & clone

    static boolean boolCast(B1XmlState.SxeHandle h) {
        return h != null && SimpleXmlCore.boolValue(h.ref);
    }

    static long intCast(B1XmlState.SxeHandle h) {
        return h == null ? 0L : SimpleXmlCore.intValue(h.ref);
    }

    static double floatCast(B1XmlState.SxeHandle h) {
        return h == null ? 0.0 : SimpleXmlCore.floatValue(h.ref);
    }

    static int compare(B1RequestContext ctx, Object a, Object b) {
        boolean aSxe = a instanceof B1InternalObject ia && ia.internal() instanceof B1XmlState.SxeHandle;
        boolean bSxe = b instanceof B1InternalObject ib && ib.internal() instanceof B1XmlState.SxeHandle;
        if (aSxe && bSxe) {
            B1XmlState.SxeHandle ha = (B1XmlState.SxeHandle) ((B1InternalObject) a).internal();
            B1XmlState.SxeHandle hb = (B1XmlState.SxeHandle) ((B1InternalObject) b).internal();
            return SimpleXmlCore.compareRefs(ha.ref, hb.ref);
        }
        B1XmlState.SxeHandle h = (B1XmlState.SxeHandle) ((B1InternalObject) (aSxe ? a : b)).internal();
        Object other = aSxe ? b : a;
        Object casted;
        if (other instanceof Boolean) {
            casted = Boolean.valueOf(SimpleXmlCore.boolValue(h.ref));
        } else if (other instanceof B1Bytes || other instanceof String) {
            casted = B1Bytes.wrap(SimpleXmlCore.stringValue(h.ref));
        } else if (other instanceof Long) {
            casted = Long.valueOf(SimpleXmlCore.intValue(h.ref));
        } else if (other instanceof Double) {
            casted = Double.valueOf(SimpleXmlCore.floatValue(h.ref));
        } else {
            return aSxe ? 1 : -1;
        }
        return aSxe ? ctx.order(casted, other) : ctx.order(other, casted);
    }

    /** clone $sxe: deep-clones the underlying node into a standalone XmlDoc. */
    static B1InternalObject cloneSxe(B1RequestContext ctx, B1InternalObject self) {
        B1XmlState.SxeHandle h = B1XmlState.requireSxe(ctx, self);
        XmlNode node = SimpleXmlCore.firstNode(h.ref);
        if (node == null) {
            return B1XmlState.wrapSxe(ctx, h.ref, h.className);
        }
        XmlDoc freshDoc = new XmlDoc();
        XmlDoc origDoc = node.ownerDocument();
        if (origDoc != null) {
            freshDoc.version = origDoc.version;
            freshDoc.encoding = origDoc.encoding;
            freshDoc.xmlEncoding = origDoc.xmlEncoding;
            freshDoc.standalone = origDoc.standalone;
        }
        XmlNode cloned = node.copy(freshDoc, true);
        if (cloned.type() == XmlNode.ELEMENT) {
            freshDoc.appendChild(cloned);
        }
        SxeRef clonedRef = SxeRef.of(cloned, h.ref.ns(), h.ref.isPrefix());
        return B1XmlState.wrapSxe(ctx, clonedRef, h.className);
    }
}
