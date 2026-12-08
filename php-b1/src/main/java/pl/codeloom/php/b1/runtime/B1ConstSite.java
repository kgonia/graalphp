package pl.codeloom.php.b1.runtime;

import java.lang.invoke.MethodHandles;

/**
 * Data-only ConstantDynamic write-once polymorphic inline cache for statically named class constant accesses
 * (Class::CONST, self::CONST, parent::CONST, static::CONST, $obj::CONST, and self/parent/static::class).
 * Shared across concurrent workers using a B1CodeCache: entries are immutable records published via JMM final-field
 * semantics and keyed by ClassDef identity (plus calling scope when protected/private). Only strictly immutable,
 * uncounted, non-deprecated literal values (null, Long, Double, Boolean, sealed B1Bytes, pure frozen B1Array) are
 * cached directly; enum cases, unevaluated per-request expressions, and #[\Deprecated] constants cache only the
 * resolved ConstDef after visibility verification so per-request evaluation, enum singletons, and deprecation
 * diagnostics remain 100% exact.
 */
public final class B1ConstSite {
    /** Sentinel scope meaning "global / top-level scope (ctx.scope() == null)". Entry.scope == null means ANY_SCOPE. */
    @SuppressWarnings("StringOperationCanBeSimplified")
    private static final String GLOBAL_SCOPE = new String("");

    /** Sentinel value when constDef != null indicating a #[\Deprecated] constant or DateTimeInterface::RFC7231. */
    private static final Object DEPRECATED_CONST = new Object();

    private static final int KIND_NAMED = 0;
    private static final int KIND_SELF = 1;
    private static final int KIND_PARENT = 2;
    private static final int KIND_STATIC = 3;
    private static final int KIND_DYNAMIC = 4;

    private static final int OVERFLOW_SIZE = 64;
    private static final int OVERFLOW_MASK = OVERFLOW_SIZE - 1;

    private record Entry(
            B1RequestContext.ClassDef cls,
            String scope,
            B1RequestContext.ClassDef scopeDef,
            Object value,
            B1Linkage.ConstDef constDef) {}

    private Entry e0, e1, e2, e3;
    private volatile Entry[] overflow;

    private final int kind;
    private final boolean isClassName;
    private final String cls;
    private final String name;
    private final int clsSymbol;

    private B1ConstSite(String cls, String name, int clsSymbol) {
        this.cls = cls;
        this.name = name;
        this.clsSymbol = clsSymbol;
        this.isClassName = name.equals("class");
        if (cls.isEmpty()) this.kind = KIND_DYNAMIC;
        else if (cls.equals("self")) this.kind = KIND_SELF;
        else if (cls.equals("parent")) this.kind = KIND_PARENT;
        else if (cls.equals("static")) this.kind = KIND_STATIC;
        else this.kind = KIND_NAMED;
    }

    public static B1ConstSite bootstrap(MethodHandles.Lookup lookup, String siteKey, Class<?> type,
                                        String cls, String name, int clsSymbol) {
        return new B1ConstSite(cls, name, clsSymbol);
    }

    /** Reads Class::CONST, self::CONST, parent::CONST, static::CONST, or self/parent/static::class (borrowed). */
    public Object read(B1RequestContext ctx) {
        if (isClassName) {
            return readClassName(ctx);
        }
        B1RequestContext.ClassDef def = resolveClass(ctx);
        Entry a = e0;
        if (a != null && a.cls == def && a.constDef == null
                && (a.scope == null || (a.scopeDef == null && a.scope == ctx.scope()))) {
            return a.value;
        }
        return readSlow(ctx, def);
    }

    /** Reads $obj::CONST or $clsName::CONST for a statically named non-class constant (borrowed). */
    public Object readDynamic(B1RequestContext ctx, Object rawCls) {
        B1RequestContext.ClassDef def;
        if (rawCls instanceof B1Object obj) def = obj.definition;
        else if (rawCls instanceof B1Bytes bytes) def = ctx.classAtBytesOrLoad(bytes);
        else if (rawCls instanceof String s) def = ctx.classRuntime.reference(s, true);
        else throw ctx.error("Error", "Class name must be a valid object or a string");
        Entry a = e0;
        if (a != null && a.cls == def && a.constDef == null
                && (a.scope == null || (a.scopeDef == null && a.scope == ctx.scope()))) {
            return a.value;
        }
        return readSlow(ctx, def);
    }

    private B1Bytes readClassName(B1RequestContext ctx) {
        if (kind == KIND_STATIC) {
            B1RequestContext.ClassDef called = ctx.classRuntime.calledOrNull();
            if (called == null) throw ctx.error("Error", "Cannot use \"static\" in the global scope");
            return called.nameBytes();
        }
        if (kind == KIND_NAMED) {
            return ctx.classAtOrLoad(cls, clsSymbol).nameBytes();
        }
        B1RequestContext.ClassDef scopeDef = resolveScopeClassForClassName(ctx);
        if (kind == KIND_SELF) return scopeDef.nameBytes();
        B1RequestContext.ClassDef parent = scopeDef.parent();
        if (parent == null) throw ctx.error("Error", "Cannot use \"parent\" when current class scope has no parent");
        return parent.nameBytes();
    }

    private B1RequestContext.ClassDef resolveScopeClassForClassName(B1RequestContext ctx) {
        String scope = ctx.scope();
        if (scope == null) throw ctx.error("Error", "Cannot use \"" + cls + "\" in the global scope");
        if (clsSymbol >= 0) {
            B1RequestContext.ClassDef cached = ctx.classAtIfPresent(clsSymbol);
            if (cached != null && cached.lower() == scope) return cached;
        }
        B1RequestContext.ClassDef def = ctx.classDefinition(scope);
        if (def == null) throw ctx.error("Error", "Cannot use \"" + cls + "\" in the global scope");
        if (clsSymbol >= 0 && ctx.symbols().of(def.lower()) == clsSymbol) {
            ctx.cacheClassAt(clsSymbol, def);
        }
        return def;
    }

    private B1RequestContext.ClassDef resolveClass(B1RequestContext ctx) {
        if (kind == KIND_NAMED) {
            return ctx.classAtOrLoad(cls, clsSymbol);
        }
        return resolveRelativeClass(ctx);
    }

    private B1RequestContext.ClassDef resolveRelativeClass(B1RequestContext ctx) {
        if (kind == KIND_STATIC) {
            B1RequestContext.ClassDef called = ctx.classRuntime.calledOrNull();
            if (called == null) throw ctx.error("Error", "Cannot access \"static\" when no class scope is active");
            return called;
        }
        B1RequestContext.ClassDef scopeDef = resolveScopeClass(ctx, kind == KIND_SELF ? "self" : "parent");
        if (kind == KIND_SELF) return scopeDef;
        B1RequestContext.ClassDef parent = scopeDef.parent();
        if (parent == null) throw ctx.error("Error", "Cannot access \"parent\" when current class scope has no parent");
        return parent;
    }

    private B1RequestContext.ClassDef resolveScopeClass(B1RequestContext ctx, String keyword) {
        if (clsSymbol >= 0) {
            String scope = ctx.scope();
            if (scope != null) {
                B1RequestContext.ClassDef cached = ctx.classAtIfPresent(clsSymbol);
                if (cached != null && cached.lower() == scope) return cached;
            }
        }
        return resolveScopeClassSlow(ctx, keyword);
    }

    private B1RequestContext.ClassDef resolveScopeClassSlow(B1RequestContext ctx, String keyword) {
        B1RequestContext.ClassDef def = ctx.classRuntime.scopeClass(keyword);
        if (clsSymbol >= 0 && ctx.symbols().of(def.lower()) == clsSymbol) {
            ctx.cacheClassAt(clsSymbol, def);
        }
        return def;
    }

    private Object readSlow(B1RequestContext ctx, B1RequestContext.ClassDef def) {
        Entry a = e0;
        if (a != null && matches(ctx, a, def)) return entryValue(ctx, def, a);
        Entry b = e1;
        if (b != null && matches(ctx, b, def)) return entryValue(ctx, def, b);
        Entry c = e2;
        if (c != null && matches(ctx, c, def)) return entryValue(ctx, def, c);
        Entry d = e3;
        if (d != null && matches(ctx, d, def)) return entryValue(ctx, def, d);
        Entry[] tab = overflow;
        if (tab != null) {
            int start = System.identityHashCode(def) & OVERFLOW_MASK;
            for (int probe = 0; probe < 4; probe++) {
                Entry e = tab[(start + probe) & OVERFLOW_MASK];
                if (e == null) break;
                if (matches(ctx, e, def)) return entryValue(ctx, def, e);
            }
        }
        return miss(ctx, def);
    }

    private static boolean matches(B1RequestContext ctx, Entry e, B1RequestContext.ClassDef def) {
        if (e.cls != def) return false;
        return e.scope == null || matchesScope(ctx, e.scope, e.scopeDef);
    }

    private static boolean matchesScope(B1RequestContext ctx, String expected, B1RequestContext.ClassDef expectedDef) {
        String scope = ctx.scope();
        if (scope == null) return expected == GLOBAL_SCOPE;
        if (scope != expected && !scope.equals(expected)) return false;
        return expectedDef == null || ctx.classDefinition(scope) == expectedDef;
    }

    private static Object entryValue(B1RequestContext ctx, B1RequestContext.ClassDef def, Entry e) {
        if (e.constDef == null) return e.value;
        if (e.value == DEPRECATED_CONST) return ctx.classRuntime.constantChecked(def, e.constDef);
        return ctx.classRuntime.value(e.constDef);
    }

    private Object miss(B1RequestContext ctx, B1RequestContext.ClassDef def) {
        B1Linkage.ConstDef c = def.link().constant(name);
        if (c == null) throw ctx.error("Error", "Undefined constant " + def.name() + "::" + name);
        if (c.visibility() != 1 && !ctx.classRuntime.visibleFrom(c.visibility(), c.owner(), ctx.scope())) {
            throw ctx.error("Error", "Cannot access " + (c.visibility() == 4 ? "private" : "protected") + " constant "
                    + def.name() + "::" + name);
        }
        boolean deprecated = ctx.classRuntime.isDeprecatedConstant(def, c);
        Object val = ctx.classRuntime.constantChecked(def, c);
        String scopeKey;
        B1RequestContext.ClassDef scopeDef;
        if (c.visibility() == 1) {
            scopeKey = null;
            scopeDef = null;
        } else {
            String scope = ctx.scope();
            scopeKey = scope == null ? GLOBAL_SCOPE : scope.intern();
            scopeDef = (scope == null || isClassOrAncestor(def, scope)) ? null : ctx.classDefinition(scope);
        }
        if (!deprecated && c.evaluated() && isCacheableValue(val)
                && (c.type() == null || !c.type().contains("callable"))) {
            Object cachedVal = val instanceof B1Bytes b ? b.sealed() : val;
            cache(def, scopeKey, scopeDef, cachedVal, null);
        } else {
            cache(def, scopeKey, scopeDef, deprecated ? DEPRECATED_CONST : null, c);
        }
        return val;
    }

    private static boolean isCacheableValue(Object val) {
        return val == null || val instanceof Long || val instanceof Double || val instanceof Boolean
                || val instanceof B1Bytes || (val instanceof B1Array a && a.isFrozen() && !a.sharedValues());
    }

    private void cache(B1RequestContext.ClassDef cls, String scope, B1RequestContext.ClassDef scopeDef,
                       Object value, B1Linkage.ConstDef constDef) {
        Entry a = e0;
        if (a == null) { e0 = new Entry(cls, scope, scopeDef, value, constDef); return; }
        if (sameKey(a, cls, scope, scopeDef)) return;
        Entry b = e1;
        if (b == null) { e1 = new Entry(cls, scope, scopeDef, value, constDef); return; }
        if (sameKey(b, cls, scope, scopeDef)) return;
        Entry c = e2;
        if (c == null) { e2 = new Entry(cls, scope, scopeDef, value, constDef); return; }
        if (sameKey(c, cls, scope, scopeDef)) return;
        Entry d = e3;
        if (d == null) { e3 = new Entry(cls, scope, scopeDef, value, constDef); return; }
        if (sameKey(d, cls, scope, scopeDef)) return;
        cacheOverflow(cls, scope, scopeDef, value, constDef);
    }

    private void cacheOverflow(B1RequestContext.ClassDef cls, String scope, B1RequestContext.ClassDef scopeDef,
                               Object value, B1Linkage.ConstDef constDef) {
        Entry[] tab = overflow;
        if (tab == null) tab = initOverflow();
        int start = System.identityHashCode(cls) & OVERFLOW_MASK;
        for (int probe = 0; probe < 4; probe++) {
            int idx = (start + probe) & OVERFLOW_MASK;
            Entry cur = tab[idx];
            if (cur == null) {
                tab[idx] = new Entry(cls, scope, scopeDef, value, constDef);
                return;
            }
            if (sameKey(cur, cls, scope, scopeDef)) return;
        }
    }

    private synchronized Entry[] initOverflow() {
        Entry[] tab = overflow;
        if (tab == null) {
            tab = new Entry[OVERFLOW_SIZE];
            overflow = tab;
        }
        return tab;
    }

    private static boolean sameKey(Entry e, B1RequestContext.ClassDef cls, String scope,
                                   B1RequestContext.ClassDef scopeDef) {
        return e.cls == cls && e.scope == scope && e.scopeDef == scopeDef;
    }

    private static boolean isClassOrAncestor(B1RequestContext.ClassDef cls, String scope) {
        for (B1RequestContext.ClassDef c = cls; c != null; c = c.parent()) {
            if (c.lower().equals(scope)) return true;
        }
        return false;
    }
}
