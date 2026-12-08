package pl.codeloom.php.b1.runtime;

import java.lang.invoke.MethodHandles;
import pl.codeloom.php.ir.AsciiCase;

/**
 * Data-only ConstantDynamic write-once polymorphic inline cache for statically named static method calls
 * (Class::m(...), self::m(...), parent::m(...), static::m(...), $cls::m(...)).
 * Shared across concurrent workers using a B1CodeCache: entries are immutable records published via JMM final-field
 * semantics and keyed by ClassDef identity (plus calling scope when non-public or shadowed, and self-compatibility
 * mode when the class defines __call). Uses 4 inline write-once slots (covering 4 concurrent workers with distinct
 * ClassDefs without overflow) plus a lazily-initialized 32-slot write-once overflow table for polymorphic static::
 * sites (e.g. Facade::__callStatic / static::getFacadeAccessor). Once filled, no field is written and no Entry is
 * allocated on misses, preventing cross-core cache-line bouncing.
 */
public final class B1StaticSite {
    /** Sentinel scope meaning "global / top-level scope (ctx.scope() == null)". Entry.scope == null means ANY_SCOPE. */
    @SuppressWarnings("StringOperationCanBeSimplified")
    private static final String GLOBAL_SCOPE = new String("");

    private static final int KIND_NAMED = 0;
    private static final int KIND_SELF = 1;
    private static final int KIND_PARENT = 2;
    private static final int KIND_STATIC = 3;
    private static final int KIND_DYNAMIC = 4;

    private static final byte SELF_ANY = 0;
    private static final byte SELF_NOT_IS_A = 1;
    private static final byte SELF_IS_A = 2;

    private static final int OVERFLOW_SIZE = 64;
    private static final int OVERFLOW_MASK = OVERFLOW_SIZE - 1;

    private record Entry(
            B1RequestContext.ClassDef cls,
            String scope,
            B1RequestContext.ClassDef scopeDef,
            byte selfMode,
            B1Callable fn) {}

    private Entry e0, e1, e2, e3;
    private volatile Entry[] overflow;

    private final int kind;
    private final String cls;
    private final String method;
    private final String lowerMethod;
    private final B1Bytes methodBytes;
    private final int clsSymbol;
    private final int methodSymbol;

    private B1StaticSite(String cls, String method, int clsSymbol, int methodSymbol) {
        this.cls = cls;
        this.method = method;
        this.lowerMethod = AsciiCase.lower(method);
        this.methodBytes = B1Bytes.ofUtf8(method);
        this.clsSymbol = clsSymbol;
        this.methodSymbol = methodSymbol;
        if (cls.isEmpty()) this.kind = KIND_DYNAMIC;
        else if (cls.equals("self")) this.kind = KIND_SELF;
        else if (cls.equals("parent")) this.kind = KIND_PARENT;
        else if (cls.equals("static")) this.kind = KIND_STATIC;
        else this.kind = KIND_NAMED;
    }

    public static B1StaticSite bootstrap(MethodHandles.Lookup lookup, String siteKey, Class<?> type,
                                         String cls, String method, int clsSymbol, int methodSymbol) {
        return new B1StaticSite(cls, method, clsSymbol, methodSymbol);
    }

    /** Resolves Class::method(...), self::method(...), parent::method(...), or static::method(...). */
    public B1Callable resolve(B1RequestContext ctx, B1Object self) {
        B1RequestContext.ClassDef def = resolveClass(ctx);
        Entry a = e0;
        if (a != null && a.cls == def && a.selfMode == SELF_ANY
                && (a.scope == null || (a.scopeDef == null && a.scope == ctx.scope()))) {
            return a.fn;
        }
        return resolveSlow(ctx, def, self);
    }

    /** Resolves $cls::method(...) where $cls is an object or class-name string. */
    public B1Callable resolveDynamic(B1RequestContext ctx, Object rawCls, B1Object self) {
        B1RequestContext.ClassDef def = resolveDynamicClass(ctx, rawCls);
        Entry a = e0;
        if (a != null && a.cls == def && a.selfMode == SELF_ANY
                && (a.scope == null || (a.scopeDef == null && a.scope == ctx.scope()))) {
            return a.fn;
        }
        return resolveSlow(ctx, def, self);
    }

    /** ZEND_INIT_STATIC_METHOD_CALL's receiver: null when static, else $this if compatible with this site's class. */
    public B1Object receiver(B1RequestContext ctx, B1Callable fn, B1Object self) {
        if (fn.isStatic) return null;
        return nonStaticReceiver(ctx, fn, self);
    }

    private B1Object nonStaticReceiver(B1RequestContext ctx, B1Callable fn, B1Object self) {
        if (self != null && self.definition().isA(resolveClassNoAutoload(ctx))) return self;
        throw ctx.error("Error", "Non-static method " + fn.display + "() cannot be called statically");
    }

    /** Prepares the callee's called class (late static binding) right before invocation, when fn.usesCalled. */
    public void prepare(B1RequestContext ctx, B1Callable fn, B1Object receiver, B1Object self) {
        if (!fn.usesCalled) return;
        prepareSlow(ctx, receiver, self);
    }

    private void prepareSlow(B1RequestContext ctx, B1Object receiver, B1Object self) {
        if (receiver != null) {
            ctx.classRuntime.setNextCalled(receiver.definition());
            return;
        }
        B1RequestContext.ClassDef named = resolveClassNoAutoload(ctx);
        if (kind == KIND_NAMED) {
            ctx.classRuntime.setNextCalled(named);
            return;
        }
        B1RequestContext.ClassDef called = self != null ? self.definition() : ctx.classRuntime.calledOrNull();
        ctx.classRuntime.setNextCalled(called != null && called.isA(named) ? called : named);
    }

    private B1RequestContext.ClassDef resolveClass(B1RequestContext ctx) {
        if (kind == KIND_NAMED) {
            return ctx.classAtOrLoad(cls, clsSymbol);
        }
        return resolveRelativeClass(ctx);
    }

    private B1RequestContext.ClassDef resolveClassNoAutoload(B1RequestContext ctx) {
        if (kind == KIND_NAMED) {
            B1RequestContext.ClassDef cached = ctx.classAtIfPresent(clsSymbol);
            if (cached != null) return cached;
            return ctx.classRuntime.reference(cls, false);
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

    private static B1RequestContext.ClassDef resolveDynamicClass(B1RequestContext ctx, Object rawCls) {
        if (rawCls instanceof B1Object obj) return obj.definition;
        if (rawCls instanceof B1Bytes bytes) return ctx.classAtBytesOrLoad(bytes);
        return ctx.dynamicClass(rawCls);
    }

    private B1Callable resolveSlow(B1RequestContext ctx, B1RequestContext.ClassDef def, B1Object self) {
        Entry a = e0;
        if (a != null && matches(ctx, a, def, self)) return a.fn;
        Entry b = e1;
        if (b != null && matches(ctx, b, def, self)) return b.fn;
        Entry c = e2;
        if (c != null && matches(ctx, c, def, self)) return c.fn;
        Entry d = e3;
        if (d != null && matches(ctx, d, def, self)) return d.fn;
        Entry[] tab = overflow;
        if (tab != null) {
            int start = System.identityHashCode(def) & OVERFLOW_MASK;
            for (int probe = 0; probe < 4; probe++) {
                Entry e = tab[(start + probe) & OVERFLOW_MASK];
                if (e == null) break;
                if (matches(ctx, e, def, self)) return e.fn;
            }
        }
        return miss(ctx, def, self);
    }

    private static boolean matches(B1RequestContext ctx, Entry e, B1RequestContext.ClassDef def, B1Object self) {
        if (e.cls != def) return false;
        if (e.scope != null && !matchesScope(ctx, e.scope, e.scopeDef)) return false;
        if (e.selfMode == SELF_ANY) return true;
        if (e.selfMode == SELF_IS_A) return self != null && self.definition().isA(def);
        return self == null || !self.definition().isA(def);
    }

    private static boolean matchesScope(B1RequestContext ctx, String expected, B1RequestContext.ClassDef expectedDef) {
        String scope = ctx.scope();
        if (scope == null) return expected == GLOBAL_SCOPE;
        if (scope != expected && !scope.equals(expected)) return false;
        return expectedDef == null || ctx.classDefinition(scope) == expectedDef;
    }

    private B1Callable miss(B1RequestContext ctx, B1RequestContext.ClassDef def, B1Object self) {
        B1Callable target = def.methodAt(ctx, lowerMethod, methodSymbol);
        if (target != null && target.visibility == 1) {
            cache(def, null, null, SELF_ANY, target);
            return target;
        }
        if (target != null && ctx.callableFromScopeOf(target)) {
            String scope = ctx.scope();
            String scopeKey = scope == null ? GLOBAL_SCOPE : scope.intern();
            B1RequestContext.ClassDef scopeDef = (scope == null || isClassOrAncestor(def, scope))
                    ? null : ctx.classDefinition(scope);
            cache(def, scopeKey, scopeDef, SELF_ANY, target);
            return target;
        }
        if (target == null) {
            B1Linkage.Abstract abs = def.link().abstracts.get(lowerMethod);
            if (abs != null) {
                throw ctx.error("Error", "Cannot call abstract method " + abs.ownerName() + "::" + abs.name() + "()");
            }
        }
        boolean hasCall = def.magic(B1Linkage.MAGIC_CALL);
        if (hasCall && self != null && self.definition().isA(def)) {
            B1Callable call = def.method(ctx, "__call");
            if (call != null) {
                B1Callable magic = new B1MagicCall(call.linked(ctx), method, methodBytes, false);
                cacheScoped(ctx, def, target == null, SELF_IS_A, magic);
                return magic;
            }
        }
        if (def.magic(B1Linkage.MAGIC_CALL_STATIC)) {
            B1Callable callStatic = def.method(ctx, "__callstatic");
            if (callStatic != null) {
                B1Callable magic = new B1MagicCall(callStatic.linked(ctx), method, methodBytes, true);
                byte mode = hasCall ? SELF_NOT_IS_A : SELF_ANY;
                cacheScoped(ctx, def, target == null, mode, magic);
                return magic;
            }
        }
        if (target == null) {
            throw ctx.error("Error", "Call to undefined method " + def.name() + "::" + method + "()");
        }
        ctx.visibleError(target);
        return target;
    }

    private void cacheScoped(B1RequestContext ctx, B1RequestContext.ClassDef def, boolean anyScope,
                             byte selfMode, B1Callable fn) {
        if (anyScope) {
            cache(def, null, null, selfMode, fn);
            return;
        }
        String scope = ctx.scope();
        String scopeKey = scope == null ? GLOBAL_SCOPE : scope.intern();
        B1RequestContext.ClassDef scopeDef = (scope == null || isClassOrAncestor(def, scope))
                ? null : ctx.classDefinition(scope);
        cache(def, scopeKey, scopeDef, selfMode, fn);
    }

    private void cache(B1RequestContext.ClassDef cls, String scope, B1RequestContext.ClassDef scopeDef,
                       byte selfMode, B1Callable fn) {
        Entry a = e0;
        if (a == null) { e0 = new Entry(cls, scope, scopeDef, selfMode, fn); return; }
        if (sameKey(a, cls, scope, scopeDef, selfMode)) return;
        Entry b = e1;
        if (b == null) { e1 = new Entry(cls, scope, scopeDef, selfMode, fn); return; }
        if (sameKey(b, cls, scope, scopeDef, selfMode)) return;
        Entry c = e2;
        if (c == null) { e2 = new Entry(cls, scope, scopeDef, selfMode, fn); return; }
        if (sameKey(c, cls, scope, scopeDef, selfMode)) return;
        Entry d = e3;
        if (d == null) { e3 = new Entry(cls, scope, scopeDef, selfMode, fn); return; }
        if (sameKey(d, cls, scope, scopeDef, selfMode)) return;
        cacheOverflow(cls, scope, scopeDef, selfMode, fn);
    }

    private void cacheOverflow(B1RequestContext.ClassDef cls, String scope, B1RequestContext.ClassDef scopeDef,
                               byte selfMode, B1Callable fn) {
        Entry[] tab = overflow;
        if (tab == null) tab = initOverflow();
        int start = System.identityHashCode(cls) & OVERFLOW_MASK;
        for (int probe = 0; probe < 4; probe++) {
            int idx = (start + probe) & OVERFLOW_MASK;
            Entry cur = tab[idx];
            if (cur == null) {
                tab[idx] = new Entry(cls, scope, scopeDef, selfMode, fn);
                return;
            }
            if (sameKey(cur, cls, scope, scopeDef, selfMode)) return;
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
                                   B1RequestContext.ClassDef scopeDef, byte selfMode) {
        return e.cls == cls && e.scope == scope && e.scopeDef == scopeDef && e.selfMode == selfMode;
    }

    private static boolean isClassOrAncestor(B1RequestContext.ClassDef cls, String scope) {
        for (B1RequestContext.ClassDef c = cls; c != null; c = c.parent()) {
            if (c.lower().equals(scope)) return true;
        }
        return false;
    }
}
