package pl.codeloom.php.b1.runtime;

import java.lang.invoke.MethodHandles;
import java.util.Objects;
import pl.codeloom.php.ir.AsciiCase;

/**
 * 24-byte data-only ConstantDynamic 2-entry polymorphic inline cache for statically named method calls ($obj->m(...)).
 * Shared across concurrent workers using a B1CodeCache: entries are immutable records published via JMM final-field
 * semantics and keyed by ClassDef identity (plus calling scope when non-public or shadowed).
 */
public final class B1MethodSite {
    /** Sentinel scope meaning "resolved identically from every calling scope (skip ctx.scope())". */
    @SuppressWarnings("StringOperationCanBeSimplified")
    private static final String ANY_SCOPE = new String("");

    private record Entry(B1RequestContext.ClassDef cls, String scope, B1Callable fn) {}

    private Entry e0, e1;
    private int misses;
    private final String name;
    private final int symbol;

    private B1MethodSite(String name, int symbol) {
        this.name = name;
        this.symbol = symbol;
    }

    public static B1MethodSite bootstrap(MethodHandles.Lookup lookup, String siteKey, Class<?> type,
                                         String name, int symbol) {
        return new B1MethodSite(name, symbol);
    }

    public B1Callable resolve(B1RequestContext ctx, Object rawRecv) {
        if (rawRecv instanceof B1Object obj) {
            B1RequestContext.ClassDef cls = obj.definition();
            Entry a = e0;
            if (a != null && a.cls == cls && (a.scope == ANY_SCOPE || matchesScope(ctx, a.scope))) return a.fn;
            Entry b = e1;
            if (b != null && b.cls == cls && (b.scope == ANY_SCOPE || matchesScope(ctx, b.scope))) return b.fn;
            return miss(ctx, obj, cls);
        }
        return nonObject(ctx, rawRecv);
    }

    private static boolean matchesScope(B1RequestContext ctx, String expected) {
        String scope = ctx.scope();
        return scope == expected || (scope != null && scope.equals(expected));
    }

    private B1Callable miss(B1RequestContext ctx, B1Object obj, B1RequestContext.ClassDef cls) {
        String lower = AsciiCase.lower(name);
        B1Callable target = cls.methodAt(ctx, lower, symbol);
        if (target != null && target.access == 1) {
            cache(cls, ANY_SCOPE, target);
            return target;
        }
        B1Callable resolved = ctx.resolve(obj, lower, name, symbol).linked(ctx);
        if (!(target == null && obj instanceof B1InternalObject)) {
            if (target == null && resolved instanceof B1MagicCall && !hasAncestorPrivate(cls, lower)) {
                cache(cls, ANY_SCOPE, resolved);
            } else {
                String scope = ctx.scope();
                if (scope == null || isClassOrAncestor(cls, scope)) {
                    cache(cls, scope, resolved);
                }
            }
        }
        return resolved;
    }

    private B1Callable nonObject(B1RequestContext ctx, Object rawRecv) {
        return ctx.resolveMethod(rawRecv, AsciiCase.lower(name), name, symbol);
    }

    private void cache(B1RequestContext.ClassDef cls, String scope, B1Callable fn) {
        Entry a = e0;
        if (a == null) { e0 = new Entry(cls, scope, fn); return; }
        Entry b = e1;
        if (b == null) {
            if (!(a.cls == cls && Objects.equals(a.scope, scope))) e1 = new Entry(cls, scope, fn);
            return;
        }
        if ((++misses & 63) == 0 && !(a.cls == cls && Objects.equals(a.scope, scope))
                && !(b.cls == cls && Objects.equals(b.scope, scope))) {
            e0 = b;
            e1 = new Entry(cls, scope, fn);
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
