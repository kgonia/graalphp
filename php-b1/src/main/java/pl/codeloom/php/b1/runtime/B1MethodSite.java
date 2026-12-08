package pl.codeloom.php.b1.runtime;

import java.lang.invoke.MethodHandles;
import pl.codeloom.php.ir.AsciiCase;

/**
 * Data-only ConstantDynamic 3-entry write-once polymorphic inline cache for statically named method calls ($obj->m(...)).
 * Shared across concurrent workers using a B1CodeCache: entries are immutable records published via JMM final-field
 * semantics and keyed by ClassDef identity (plus interned calling scope when non-public or shadowed). Once filled,
 * no field is written on misses, preventing cross-core cache-line bouncing on megamorphic sites.
 */
public final class B1MethodSite {
    /** Sentinel scope meaning "global / top-level scope (ctx.scope() == null)". Entry.scope == null means ANY_SCOPE. */
    @SuppressWarnings("StringOperationCanBeSimplified")
    private static final String GLOBAL_SCOPE = new String("");

    private record Entry(B1RequestContext.ClassDef cls, String scope, B1Callable fn) {}

    private Entry e0, e1, e2;
    private final String name;
    private final String lower;
    private final int symbol;

    private B1MethodSite(String name, int symbol) {
        this.name = name;
        this.lower = AsciiCase.lower(name);
        this.symbol = symbol;
    }

    public static B1MethodSite bootstrap(MethodHandles.Lookup lookup, String siteKey, Class<?> type,
                                         String name, int symbol) {
        return new B1MethodSite(name, symbol);
    }

    public B1Callable resolve(B1RequestContext ctx, Object rawRecv) {
        if (rawRecv instanceof B1Object obj) {
            B1RequestContext.ClassDef cls = obj.definition;
            Entry a = e0;
            if (a != null && a.cls == cls && (a.scope == null || a.scope == ctx.scope())) return a.fn;
            return resolveSlow(ctx, obj, cls);
        }
        return nonObject(ctx, rawRecv);
    }

    private B1Callable resolveSlow(B1RequestContext ctx, B1Object obj, B1RequestContext.ClassDef cls) {
        Entry a = e0;
        if (a != null && a.cls == cls && (a.scope == null || matchesScope(ctx, a.scope))) return a.fn;
        Entry b = e1;
        if (b != null && b.cls == cls && (b.scope == null || matchesScope(ctx, b.scope))) return b.fn;
        Entry c = e2;
        if (c != null && c.cls == cls && (c.scope == null || matchesScope(ctx, c.scope))) return c.fn;
        return miss(ctx, obj, cls);
    }

    private static boolean matchesScope(B1RequestContext ctx, String expected) {
        String scope = ctx.scope();
        if (scope == null) return expected == GLOBAL_SCOPE;
        return scope == expected || scope.equals(expected);
    }

    private B1Callable miss(B1RequestContext ctx, B1Object obj, B1RequestContext.ClassDef cls) {
        B1Callable target = cls.methodAt(ctx, lower, symbol);
        if (target != null && target.access == 1) {
            B1Callable cached = maybeSpecialize(ctx, obj, cls, target);
            cache(cls, null, cached);
            return cached;
        }
        B1Callable resolved = ctx.resolve(obj, lower, name, symbol).linked(ctx);
        B1Callable cached = maybeSpecialize(ctx, obj, cls, resolved);
        if (!(target == null && obj instanceof B1InternalObject)) {
            if (target == null && resolved instanceof B1MagicCall && !hasAncestorPrivate(cls, lower)) {
                cache(cls, null, cached);
            } else {
                String scope = ctx.scope();
                if (scope == null || isClassOrAncestor(cls, scope)) {
                    cache(cls, scope == null ? GLOBAL_SCOPE : scope.intern(), cached);
                }
            }
        }
        return cached;
    }

    private static B1Callable maybeSpecialize(B1RequestContext ctx, B1Object obj, B1RequestContext.ClassDef cls, B1Callable fn) {
        if (fn.isStatic || fn.returnsByRef || obj.getClass() != B1Object.class || fn instanceof B1LazyCallable) {
            return fn;
        }
        String prop = fn.trivialGetterProp;
        if (prop != null && fn.trivialGetterType != 0 && fn.arity() == 0) {
            int slot = resolveSlot(ctx, cls, prop, fn.scope);
            return slot >= 0 ? new B1GetterCallable(fn, slot, fn.trivialGetterType) : fn;
        }
        int kind = fn.trivialKind;
        if (kind == B1Callable.TRIVIAL_NONE) return fn;
        if (kind == B1Callable.TRIVIAL_CONST_LITERAL) return maybeConstLiteral(fn);
        if (kind == B1Callable.TRIVIAL_CONST_CLASS) return maybeConstClass(ctx, cls, fn);
        if (kind == B1Callable.TRIVIAL_SETTER_VOID || kind == B1Callable.TRIVIAL_SETTER_THIS) {
            return maybeSetter(ctx, cls, fn, kind == B1Callable.TRIVIAL_SETTER_THIS);
        }
        return fn;
    }

    private static B1Callable maybeConstLiteral(B1Callable fn) {
        if (fn.arity() != 0 || fn.trivialConstBox == null || fn.trivialConstBox.isEmpty()) return fn;
        Object val = fn.trivialConstBox.getFirst();
        if (val == null && "void".equals(fn.returnType)) {
            return new B1ConstGetterCallable(fn, null);
        }
        if (!constReturnMatches(fn.returnType, val)) return fn;
        return new B1ConstGetterCallable(fn, val);
    }

    private static B1Callable maybeConstClass(B1RequestContext ctx, B1RequestContext.ClassDef cls, B1Callable fn) {
        if (fn.arity() != 0) return fn;
        String constName = fn.trivialConstName;
        String ref = fn.trivialTarget;
        if (constName == null || ref == null) return fn;
        B1RequestContext.ClassDef targetDef;
        if ("static".equals(ref)) {
            targetDef = cls;
        } else if ("self".equals(ref)) {
            targetDef = findClassOnChain(cls, fn.scope);
        } else {
            return fn;
        }
        if (targetDef == null) return fn;
        Object val;
        if (AsciiCase.lower(constName).equals("class")) {
            val = B1Bytes.ofUtf8(targetDef.name()).sealed();
        } else {
            B1Linkage.ConstDef c = targetDef.link().constant(constName);
            if (c == null || !c.evaluated()) return fn;
            if (c.visibility() != 1 && !ctx.classRuntime.visibleFrom(c.visibility(), c.owner(), fn.scope)) {
                return fn;
            }
            if (isDeprecatedConst(ctx, targetDef, c)) return fn;
            val = c.value();
            if (c.type() != null && !constReturnMatches(c.type(), val)) return fn;
            if (!isImmutableConstValue(val)) return fn;
        }
        if (!constReturnMatches(fn.returnType, val)) return fn;
        return new B1ConstGetterCallable(fn, val);
    }

    private static B1Callable maybeSetter(B1RequestContext ctx, B1RequestContext.ClassDef cls, B1Callable fn, boolean returnsThis) {
        String prop = fn.trivialTarget;
        if (fn.arity() != 1 || fn.locals.length < 1 || fn.hasByRef || fn.variadic || fn.trivialParamType == 0
                || prop == null) {
            return fn;
        }
        if (cls.isReadonly() || cls.isEnum()) return fn;
        if (returnsThis) {
            if (!thisReturnMatches(cls, fn.returnType)) return fn;
        } else if (fn.returnType != null && !"void".equals(fn.returnType) && !constReturnMatches(fn.returnType, null)) {
            return fn;
        }
        int slot = resolveSlot(ctx, cls, prop, fn.scope);
        if (slot < 0) return fn;
        B1RequestContext.MethodSites layout = cls.sites();
        B1RequestContext.Property decl = layout.declarations[slot];
        if (decl != null && decl.isReadonly()) return fn;
        int propTypeKind;
        if (layout.inlineTyped[slot]) {
            propTypeKind = layout.typeKind[slot];
            if (propTypeKind == B1RequestContext.MethodSites.TYPE_OTHER) return fn;
        } else {
            if (decl != null && decl.type() != null) return fn;
            propTypeKind = B1RequestContext.MethodSites.TYPE_MIXED;
        }
        return new B1SetterCallable(fn, slot, fn.trivialParamType, propTypeKind, returnsThis);
    }

    private static B1RequestContext.ClassDef findClassOnChain(B1RequestContext.ClassDef cls, String scope) {
        if (scope == null) return null;
        for (B1RequestContext.ClassDef c = cls; c != null; c = c.parent()) {
            if (c.lower() == scope || c.lower().equals(scope)) return c;
        }
        return null;
    }

    private static boolean isDeprecatedConst(B1RequestContext ctx, B1RequestContext.ClassDef targetDef, B1Linkage.ConstDef c) {
        if (c.name().equals("RFC7231") && c.owner().equals("datetimeinterface")) return true;
        B1RequestContext.ClassDef ownerDef = (c.owner() == targetDef.lower() || c.owner().equals(targetDef.lower()))
                ? targetDef : ctx.classDefinition(c.owner());
        if (ownerDef == null) return true;
        java.util.Map<String, java.util.List<pl.codeloom.php.ir.IrUnit.Attribute>> attrs = ownerDef.link().constantAttributes;
        if (attrs.isEmpty()) return false;
        java.util.List<pl.codeloom.php.ir.IrUnit.Attribute> own = attrs.get(c.name());
        return own != null && pl.codeloom.php.ir.IrUnit.Attribute.any(own, "deprecated");
    }

    private static boolean isImmutableConstValue(Object val) {
        return val == null || val instanceof Boolean || val instanceof Long || val instanceof Double
                || val instanceof B1Bytes || (val instanceof B1Array a && a.frozen);
    }

    private static boolean constReturnMatches(String returnType, Object value) {
        if (returnType == null || returnType.equals("mixed")) return true;
        if (returnType.equals("void")) return false;
        if (returnType.startsWith("?")) {
            if (value == null) return true;
            return singleConstTypeMatches(returnType.substring(1), value);
        }
        if (returnType.indexOf('|') < 0) {
            return returnType.indexOf('&') < 0 && singleConstTypeMatches(returnType, value);
        }
        int start = 0;
        while (start <= returnType.length()) {
            int bar = returnType.indexOf('|', start);
            String part = bar < 0 ? returnType.substring(start) : returnType.substring(start, bar);
            if (part.indexOf('&') < 0 && singleConstTypeMatches(part, value)) return true;
            if (bar < 0) break;
            start = bar + 1;
        }
        return false;
    }

    private static boolean singleConstTypeMatches(String type, Object value) {
        if (type.isEmpty()) return false;
        String lower = AsciiCase.lower(type);
        if (lower.equals("mixed")) return true;
        if (value == null) return lower.equals("null");
        if (value instanceof Boolean b) return lower.equals("bool") || (b ? lower.equals("true") : lower.equals("false"));
        if (value instanceof Long) return lower.equals("int");
        if (value instanceof Double) return lower.equals("float");
        if (value instanceof B1Bytes) return lower.equals("string");
        if (value instanceof B1Array) return lower.equals("array") || lower.equals("iterable");
        return false;
    }

    private static boolean thisReturnMatches(B1RequestContext.ClassDef cls, String returnType) {
        if (returnType == null || returnType.equals("mixed") || returnType.equals("static")
                || returnType.equals("self") || returnType.equals("object")) {
            return true;
        }
        String body = returnType.startsWith("?") ? returnType.substring(1) : returnType;
        if (body.indexOf('&') >= 0) return false;
        if (body.indexOf('|') < 0) {
            return singleThisTypeMatches(cls, body);
        }
        int start = 0;
        while (start <= body.length()) {
            int bar = body.indexOf('|', start);
            String part = bar < 0 ? body.substring(start) : body.substring(start, bar);
            if (singleThisTypeMatches(cls, part)) return true;
            if (bar < 0) break;
            start = bar + 1;
        }
        return false;
    }

    private static boolean singleThisTypeMatches(B1RequestContext.ClassDef cls, String type) {
        if (type.isEmpty()) return false;
        if (type.charAt(0) == '\\') type = type.substring(1);
        String lower = AsciiCase.lower(type);
        if (lower.equals("mixed") || lower.equals("static") || lower.equals("self") || lower.equals("object")) {
            return true;
        }
        if (lower.equals("parent") || lower.equals("int") || lower.equals("float") || lower.equals("string")
                || lower.equals("bool") || lower.equals("array") || lower.equals("null") || lower.equals("void")
                || lower.equals("never") || lower.equals("true") || lower.equals("false") || lower.equals("callable")
                || lower.equals("iterable")) {
            return false;
        }
        return cls.isA(lower);
    }

    private static final int SHADOWED_PRIVATE = 8;

    private static int resolveSlot(B1RequestContext ctx, B1RequestContext.ClassDef cls, String prop, String scope) {
        B1RequestContext.MethodSites layout = cls.sites();
        int i = layout.slotOf(prop);
        if (i < 0) return -1;
        int access = layout.access[i];
        String type = cls.lower();
        if ((access & SHADOWED_PRIVATE) != 0 && scope != null && !scope.equals(type)) {
            for (int j = 0; j < layout.names.length; j++) {
                if (layout.visibility[j] == 4 && layout.names[j].equals(prop)) {
                    String jOwner = layout.owners[j] == null ? type : layout.owners[j];
                    if (jOwner.equals(scope)) {
                        i = j;
                        access = layout.access[i];
                        break;
                    }
                }
            }
        }
        if ((access & B1RequestContext.MethodSites.SPECIAL) != 0) return -1;
        int vis = access & 7;
        if (vis == 1) return i;
        String owner = layout.owners[i] == null ? type : layout.owners[i];
        if (owner.equals(scope)) return i;
        if (vis == 2 && scope != null) {
            String root = layout.roots[i] == null ? owner : layout.roots[i];
            if (ctx.classRuntime.visibleFrom(2, root, scope)) return i;
        }
        return -1;
    }

    private B1Callable nonObject(B1RequestContext ctx, Object rawRecv) {
        return ctx.resolveMethod(rawRecv, lower, name, symbol);
    }

    private void cache(B1RequestContext.ClassDef cls, String scope, B1Callable fn) {
        Entry a = e0;
        if (a == null) { e0 = new Entry(cls, scope, fn); return; }
        if (a.cls == cls && a.scope == scope) return;
        if (a.scope == scope && a.cls.lower().equals(cls.lower())) { e0 = new Entry(cls, scope, fn); return; }
        Entry b = e1;
        if (b == null) { e1 = new Entry(cls, scope, fn); return; }
        if (b.cls == cls && b.scope == scope) return;
        if (b.scope == scope && b.cls.lower().equals(cls.lower())) { e1 = new Entry(cls, scope, fn); return; }
        Entry c = e2;
        if (c == null || (c.scope == scope && c.cls != cls && c.cls.lower().equals(cls.lower()))) {
            e2 = new Entry(cls, scope, fn);
        }
    }

    private static boolean hasAncestorPrivate(B1RequestContext.ClassDef cls, String lower) {
        for (B1RequestContext.ClassDef p = cls.parent(); p != null; p = p.parent()) {
            B1Callable m = p.methods().get(lower);
            if (m != null && m.visibility == 4) return true;
        }
        return false;
    }

    private static boolean isClassOrAncestor(B1RequestContext.ClassDef cls, String scope) {
        for (B1RequestContext.ClassDef c = cls; c != null; c = c.parent()) {
            if (c.lower().equals(scope)) return true;
        }
        return false;
    }
}
