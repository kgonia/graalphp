package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.ir.AsciiCase;
import pl.codeloom.php.ir.IrUnit;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A request's class state beyond its class table: the autoloaders (spl_autoload_register), the evaluated class
 * constants and constant-expression defaults (zend_update_class_constants), and the called class a static call hands
 * to its callee (late static binding). Everything it holds is released at the request's end.
 */
final class B1ClassRuntime {
    private final B1RequestContext ctx;
    B1ClassRuntime(B1RequestContext ctx) { this.ctx = ctx; }

    // ------------------------------------------------------------------ lookup and autoload

    /** The registered autoloaders, each held (counted) until unregistered or the request ends. */
    final List<Object> autoloaders = new ArrayList<>();
    /** Classes being autoloaded (spl_autoload_call does not recurse into the same name). */
    private final Set<String> autoloading = new HashSet<>();

    /** zend_lookup_class: a declared class, else (autoload) the class the autoloaders declare for it, else null. */
    B1RequestContext.ClassDef lookup(String name, boolean autoload) {
        String lower = AsciiCase.lower(name.startsWith("\\") ? name.substring(1) : name);
        B1RequestContext.ClassDef def = ctx.classDefinition(lower);
        if (def != null || !autoload || autoloaders.isEmpty()) return def;
        if (!validName(name) || !autoloading.add(lower)) return null;
        String requested = name.startsWith("\\") ? name.substring(1) : name;
        try {
            for (Object loader : List.copyOf(autoloaders)) {
                B1Bytes arg = B1Bytes.ofUtf8(requested);
                Object result = ctx.callInternal(loader, new Object[]{arg});
                B1Object.release(ctx, result);
                def = ctx.classDefinition(lower);
                if (def != null) return def;
            }
            return null;
        } finally { autoloading.remove(lower); }
    }
    private static boolean validName(String name) {
        if (name.isEmpty()) return false;
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (!(Character.isLetterOrDigit(c) || c == '_' || c == '\\' || c >= 0x80)) return false;
        }
        return true;
    }

    /** A class as code names it: self, parent and static resolve in the running scope; a name may autoload. */
    B1RequestContext.ClassDef reference(String name, boolean autoload) {
        switch (name) {
            case "self": return scopeClass("self");
            case "parent": {
                B1RequestContext.ClassDef parent = scopeClass("parent").parent();
                if (parent == null) throw ctx.error("Error", "Cannot access \"parent\" when current class scope has no parent");
                return parent;
            }
            case "static": {
                B1RequestContext.ClassDef called = calledOrNull();
                if (called == null) throw ctx.error("Error", "Cannot access \"static\" when no class scope is active");
                return called;
            }
            default: {
                B1RequestContext.ClassDef def = lookup(name, autoload);
                if (def == null) throw ctx.error("Error", "Class \"" + (name.startsWith("\\") ? name.substring(1) : name) + "\" not found");
                return def;
            }
        }
    }
    /** The running code's class (self). */
    B1RequestContext.ClassDef scopeClass(String keyword) {
        String scope = ctx.scope();
        B1RequestContext.ClassDef def = scope == null ? null : ctx.classDefinition(scope);
        if (def == null) throw ctx.error("Error", "Cannot access \"" + keyword + "\" when no class scope is active");
        return def;
    }
    /** The running call's called class (static), or null outside a class. */
    B1RequestContext.ClassDef calledOrNull() {
        B1Frame f = ctx.frame();
        if (f != null && f.called != null) return f.called;
        String scope = ctx.scope();
        return scope == null ? null : ctx.classDefinition(scope);
    }

    // ------------------------------------------------------------------ late static binding

    /** The called class the next entered frame takes ({@link #takeCalled}). */
    private B1RequestContext.ClassDef nextCalled;
    /** A static call's called class for its callee: the named class, or (self::, parent::, static::) the caller's
     * called class (ZEND_INIT_STATIC_METHOD_CALL); a non-static method called with $this gets $this's class. */
    void prepare(B1Callable fn, B1RequestContext.ClassDef named, String ref, B1Object receiver, B1Object self) {
        if (!fn.usesCalled) return;
        if (receiver != null) nextCalled = receiver.definition();
        else if (ref.equals("self") || ref.equals("parent") || ref.equals("static")) {
            B1RequestContext.ClassDef called = self != null ? self.definition() : calledOrNull();
            nextCalled = called != null && called.isA(named) ? called : named;
        } else nextCalled = named;
    }
    /** A callable's call (call_user_func, array callbacks, 'A::f' strings): its class is the called class. */
    void prepareCallable(B1Callable fn, B1RequestContext.ClassDef called) {
        if (fn.usesCalled) nextCalled = called;
    }
    /** The prologue of a function that reads its called class. */
    void takeCalled(B1Frame frame, B1Object self) {
        frame.called = self != null ? self.definition()
                : nextCalled == null && frame.closure != null ? frame.closure.called : nextCalled;
        nextCalled = null;
    }
    /** Consumes the called class prepared for a builtin static method (usesCalled = true), or fallbackLower. */
    B1RequestContext.ClassDef takeStaticCalled(B1Object self, String fallbackLower) {
        B1RequestContext.ClassDef c = nextCalled;
        nextCalled = null;
        if (self != null) return self.definition();
        if (c != null) return c;
        B1RequestContext.ClassDef active = calledOrNull();
        if (active != null && active.isA(fallbackLower)) return active;
        return ctx.classDefinition(fallbackLower);
    }

    // ------------------------------------------------------------------ constants and constant expressions

    /** Constants evaluated by this request (their declarations' values are UNEVALUATED). */
    private final IdentityHashMap<B1Linkage.ConstDef, Object> constants = new IdentityHashMap<>();
    private final Set<B1Linkage.ConstDef> evaluating = new HashSet<>();
    /** Property defaults (and static ones) evaluated by this request. */
    private final IdentityHashMap<B1Linkage.Deferred, Object> defaults = new IdentityHashMap<>();

    /** Class::NAME (borrowed), with the constant's visibility checked from the running scope. */
    Object constant(B1RequestContext.ClassDef def, String name) {
        B1Linkage.ConstDef c = def.link().constants.get(name);
        if (c == null) throw ctx.error("Error", "Undefined constant " + def.name() + "::" + name);
        if (c.visibility() != 1 && !visibleFrom(c.visibility(), c.owner(), ctx.scope()))
            throw ctx.error("Error", "Cannot access " + (c.visibility() == 4 ? "private" : "protected") + " constant "
                    + def.name() + "::" + name);
        return value(c);
    }
    Object value(B1Linkage.ConstDef c) {
        if ("datetimeinterface".equals(c.owner()) && "RFC7231".equals(c.name())) {
            ctx.diagnostic("Deprecated",
                    "Constant DateTimeInterface::RFC7231 is deprecated since 8.5, as this format ignores the associated timezone and always uses GMT");
        }
        if (c.evaluated()) return c.value();
        Object value = constants.get(c);
        if (value != null || constants.containsKey(c)) return value;
        if (!evaluating.add(c)) throw ctx.error("Error", "Cannot declare self-referencing constant " + c.ownerName() + "::" + c.name());
        try {
            value = evaluate(c.expr(), c.owner());
        } finally { evaluating.remove(c); }
        constants.put(c, value);
        return value;
    }
    /** A declared property's default: its value, or a constant expression's this request evaluated (borrowed). */
    Object propertyDefault(Object initial) {
        if (!(initial instanceof B1Linkage.Deferred d)) return initial;
        Object value = defaults.get(d);
        if (value != null || defaults.containsKey(d)) return value;
        value = evaluate(d.expr(), d.owner());
        defaults.put(d, value);
        return value;
    }

    /** A constant expression in the scope of the folded class owner (owned result). */
    Object evaluate(IrUnit.Expr e, String owner) {
        return switch (e) {
            case IrUnit.Literal(Object v) when v instanceof String s -> B1Bytes.ofUtf8(s);
            case IrUnit.Literal(Object v) when v instanceof byte[] b -> B1Bytes.of(b);
            case IrUnit.Literal(Object v) -> v;
            case IrUnit.Constant(String name, String fallback) -> B1Object.retain(fallback == null ? ctx.constant(name) : ctx.constant(name, fallback));
            case IrUnit.ClassConstant(IrUnit.Expr cls, String name) -> {
                String ref = (String) ((IrUnit.Literal) cls).value();
                B1RequestContext.ClassDef def = switch (ref) {
                    case "self" -> ctx.classDefinition(owner);
                    case "parent" -> {
                        B1RequestContext.ClassDef parent = ctx.classDefinition(owner).parent();
                        if (parent == null) throw ctx.error("Error", "Cannot access \"parent\" when current class scope has no parent");
                        yield parent;
                    }
                    case "static" -> throw ctx.error("Error", "\"static::\" is not allowed in compile-time constants");
                    default -> reference(ref, true);
                };
                if (name.equals("class")) yield B1Bytes.ofUtf8(def.name());
                B1Linkage.ConstDef c = def.link().constants.get(name);
                if (c == null) throw ctx.error("Error", "Undefined constant " + def.name() + "::" + name);
                if (c.visibility() != 1 && !visibleFrom(c.visibility(), c.owner(), owner))
                    throw ctx.error("Error", "Cannot access " + (c.visibility() == 4 ? "private" : "protected") + " constant "
                            + def.name() + "::" + name);
                yield B1Object.retain(value(c));
            }
            case IrUnit.ArrayValue a -> {
                B1Array array = new B1Array(a.items().size());
                for (IrUnit.Item item : a.items()) {
                    Object value = evaluate(item.value(), owner);
                    try {
                        if (item.unpack()) array.unpack(ctx, value);
                        else if (item.key() == null) array.append(ctx, value);
                        else {
                            Object key = evaluate(item.key(), owner);
                            try { array.put(ctx, key, value); } finally { B1Object.release(ctx, key); }
                        }
                    } finally { B1Object.release(ctx, value); }
                }
                yield array;
            }
            case IrUnit.Binary b -> binary(b, owner);
            case IrUnit.Not(IrUnit.Expr v) -> {
                Object value = evaluate(v, owner);
                try { yield !B1RequestContext.truth(value); } finally { B1Object.release(ctx, value); }
            }
            case IrUnit.Choose(IrUnit.Expr test, IrUnit.Expr yes, IrUnit.Expr no) -> {
                Object t = evaluate(test, owner);
                boolean truth;
                try { truth = B1RequestContext.truth(t); } finally { B1Object.release(ctx, t); }
                yield evaluate(truth ? yes : no, owner);
            }
            case IrUnit.Dim(IrUnit.Expr base, IrUnit.Expr key, boolean quiet) -> {
                Object b = evaluate(base, owner), k = evaluate(key, owner);
                try { yield B1Object.retain(ctx.dim(b, k, false)); }
                finally { B1Object.release(ctx, b); B1Object.release(ctx, k); }
            }
            default -> throw new IllegalStateException("not a constant expression: " + e);
        };
    }
    private Object binary(IrUnit.Binary b, String owner) {
        IrUnit.Operator op = b.op();
        Object left = evaluate(b.left(), owner);
        try {
            switch (op) {
                case AND, OR -> {
                    boolean l = B1RequestContext.truth(left);
                    if (op == IrUnit.Operator.AND ? !l : l) return l;
                    Object right = evaluate(b.right(), owner);
                    try { return B1RequestContext.truth(right); } finally { B1Object.release(ctx, right); }
                }
                case COALESCE, ELVIS -> {
                    if (op == IrUnit.Operator.COALESCE ? left != null : B1RequestContext.truth(left)) return B1Object.retain(left);
                    return evaluate(b.right(), owner);
                }
                default -> {}
            }
            Object right = evaluate(b.right(), owner);
            try {
                return switch (op) {
                    case IDENTICAL -> B1RequestContext.identical(left, right, true);
                    case NOT_IDENTICAL -> B1RequestContext.identical(left, right, false);
                    case LT, LE, GT, GE, EQ, NE -> ctx.compare(left, right, op.ordinal());
                    case SPACESHIP -> ctx.spaceship(left, right);
                    default -> ctx.arithmetic(op.ordinal(), left, right);
                };
            } finally { B1Object.release(ctx, right); }
        } finally { B1Object.release(ctx, left); }
    }

    /** Whether a member of this visibility declared by the folded class owner is visible from scope. */
    boolean visibleFrom(int visibility, String owner, String scope) {
        if (visibility == 1) return true;
        if (scope == null) return false;
        if (owner.equals(scope)) return true;
        if (visibility == 4) return false;
        B1RequestContext.ClassDef s = ctx.classDefinition(scope), o = ctx.classDefinition(owner);
        return s != null && o != null && (s.isA(o) || o.isA(s));
    }

    // ------------------------------------------------------------------ the request's end

    /** Releases what the request evaluated and registered (the request's end, restoreFrom). */
    Throwable release(Throwable pending) {
        List<Object> held = new ArrayList<>(constants.values());
        held.addAll(defaults.values());
        held.addAll(autoloaders);
        constants.clear();
        defaults.clear();
        autoloaders.clear();
        nextCalled = null;
        for (Object value : held) {
            try { B1Object.release(ctx, value); } catch (Throwable ex) { pending = B1Thrown.chain(ctx, ex, pending); }
        }
        return pending;
    }
    /** Whether the request holds evaluated values (Map.of() style check for the snapshot). */
    boolean holdsValues() { return !constants.isEmpty() || !defaults.isEmpty(); }
    Map<B1Linkage.ConstDef, Object> evaluatedConstants() { return constants; }
}
