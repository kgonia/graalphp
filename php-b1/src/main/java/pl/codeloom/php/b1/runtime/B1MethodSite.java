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
            cache(cls, null, target);
            return target;
        }
        B1Callable resolved = ctx.resolve(obj, lower, name, symbol).linked(ctx);
        if (!(target == null && obj instanceof B1InternalObject)) {
            if (target == null && resolved instanceof B1MagicCall && !hasAncestorPrivate(cls, lower)) {
                cache(cls, null, resolved);
            } else {
                String scope = ctx.scope();
                if (scope == null || isClassOrAncestor(cls, scope)) {
                    cache(cls, scope == null ? GLOBAL_SCOPE : scope.intern(), resolved);
                }
            }
        }
        return resolved;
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
