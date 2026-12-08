package pl.codeloom.php.b1.runtime;

import java.lang.invoke.MethodHandles;
import pl.codeloom.php.ir.AsciiCase;

/**
 * Data-only ConstantDynamic write-once polymorphic inline cache for statically named method calls ($obj->m(...)).
 * Shared across concurrent workers using a B1CodeCache: entries are immutable records published via JMM final-field
 * semantics (plus a volatile copy-on-write overflow array capped at {@link #MAX_EXTRA}) and keyed by ClassDef
 * identity (plus interned calling scope when non-public or shadowed). Entries are never overwritten, preventing
 * cross-core cache-line bouncing across concurrent workers and on megamorphic sites.
 */
public final class B1MethodSite {
    /** Maximum overflow entries beyond e0/e1/e2 (16 total cached (ClassDef, scope) pairs per site). */
    private static final int MAX_EXTRA = 13;

    /**
     * Immutable cache entry. For public/ANY_SCOPE resolutions, {@code publicCls == cls} and {@code scope == null},
     * allowing the fast path to verify class identity and public visibility with a single pointer compare.
     * For scoped resolutions, {@code publicCls == null} and {@code scope} is {@code null} (global scope) or the
     * interned folded class name.
     */
    private record Entry(B1RequestContext.ClassDef publicCls, B1RequestContext.ClassDef cls, String scope, B1Callable fn) {}

    private static final Entry EMPTY = new Entry(null, null, null, null);

    private Entry e0 = EMPTY;
    private Entry e1 = EMPTY;
    private Entry e2 = EMPTY;
    private volatile Entry[] extra;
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
        if (rawRecv instanceof B1Object obj) return resolveObj(ctx, obj);
        return nonObject(ctx, rawRecv);
    }

    private B1Callable resolveObj(B1RequestContext ctx, B1Object obj) {
        Entry a = e0;
        if (a.publicCls == obj.definition) return a.fn;
        return resolveSlow(ctx, obj);
    }

    private B1Callable resolveSlow(B1RequestContext ctx, B1Object obj) {
        Entry a = e0;
        if (a.cls == obj.definition && a.scope == ctx.scope()) return a.fn;
        return resolvePoly(ctx, obj);
    }

    private B1Callable resolvePoly(B1RequestContext ctx, B1Object obj) {
        B1RequestContext.ClassDef cls = obj.definition;
        Entry a = e0;
        if (matches(a, ctx, cls)) return a.fn;
        Entry b = e1;
        if (matches(b, ctx, cls)) return b.fn;
        Entry c = e2;
        if (matches(c, ctx, cls)) return c.fn;
        Entry[] ex = extra;
        if (ex != null) {
            for (int i = 0; i < ex.length; i++) {
                Entry e = ex[i];
                if (matches(e, ctx, cls)) return e.fn;
            }
        }
        return miss(ctx, obj, cls);
    }

    private static boolean matches(Entry e, B1RequestContext ctx, B1RequestContext.ClassDef cls) {
        if (e.publicCls == cls) return true;
        if (e.cls != cls) return false;
        String scope = ctx.scope();
        String expected = e.scope;
        return scope == expected || (scope != null && scope.equals(expected));
    }

    private B1Callable miss(B1RequestContext ctx, B1Object obj, B1RequestContext.ClassDef cls) {
        B1Callable target = cls.methodAt(ctx, lower, symbol);
        if (target != null && target.access == 1) {
            B1Callable cached = maybeGetter(ctx, obj, cls, target);
            cache(cls, true, null, cached);
            return cached;
        }
        B1Callable resolved = ctx.resolve(obj, lower, name, symbol).linked(ctx);
        B1Callable cached = maybeGetter(ctx, obj, cls, resolved);
        if (!(target == null && obj instanceof B1InternalObject)) {
            if (target == null && resolved instanceof B1MagicCall && !hasAncestorPrivate(cls, lower)) {
                cache(cls, true, null, cached);
            } else {
                String scope = ctx.scope();
                if (scope == null || isClassOrAncestor(cls, scope)) {
                    cache(cls, false, scope, cached);
                }
            }
        }
        return cached;
    }

    private static B1Callable maybeGetter(B1RequestContext ctx, B1Object obj, B1RequestContext.ClassDef cls, B1Callable fn) {
        String prop = fn.trivialGetterProp;
        if (prop == null || fn.trivialGetterType == 0 || fn.isStatic || fn.arity() != 0 || fn.returnsByRef
                || obj.getClass() != B1Object.class || fn instanceof B1LazyCallable) {
            return fn;
        }
        int slot = resolveGetterSlot(ctx, cls, prop, fn.scope);
        return slot >= 0 ? new B1GetterCallable(fn, slot, fn.trivialGetterType) : fn;
    }

    private static final int SHADOWED_PRIVATE = 8;

    private static int resolveGetterSlot(B1RequestContext ctx, B1RequestContext.ClassDef cls, String prop, String scope) {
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

    private void cache(B1RequestContext.ClassDef cls, boolean anyScope, String scope, B1Callable fn) {
        Entry[] ex = extra;
        if (ex != null && ex.length >= MAX_EXTRA) return;
        cacheLocked(cls, anyScope, scope, fn);
    }

    private synchronized void cacheLocked(B1RequestContext.ClassDef cls, boolean anyScope, String scope, B1Callable fn) {
        String expectedScope = anyScope ? null : (scope == null ? null : scope.intern());
        if (sameKey(e0, cls, anyScope, expectedScope)) return;
        if (e0 == EMPTY) { e0 = new Entry(anyScope ? cls : null, cls, expectedScope, fn); return; }
        if (sameKey(e1, cls, anyScope, expectedScope)) return;
        if (e1 == EMPTY) { e1 = new Entry(anyScope ? cls : null, cls, expectedScope, fn); return; }
        if (sameKey(e2, cls, anyScope, expectedScope)) return;
        if (e2 == EMPTY) { e2 = new Entry(anyScope ? cls : null, cls, expectedScope, fn); return; }
        Entry[] cur = extra;
        int len = cur == null ? 0 : cur.length;
        for (int i = 0; i < len; i++) {
            if (sameKey(cur[i], cls, anyScope, expectedScope)) return;
        }
        if (len >= MAX_EXTRA) return;
        Entry[] next = cur == null ? new Entry[1] : java.util.Arrays.copyOf(cur, len + 1);
        next[len] = new Entry(anyScope ? cls : null, cls, expectedScope, fn);
        extra = next;
    }

    private static boolean sameKey(Entry e, B1RequestContext.ClassDef cls, boolean anyScope, String expectedScope) {
        return e.cls == cls && (e.publicCls != null) == anyScope && e.scope == expectedScope;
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
