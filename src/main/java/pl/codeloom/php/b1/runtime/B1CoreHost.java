package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.core.CoreState;
import pl.codeloom.php.core.CoreValues;
import pl.codeloom.php.core.PhpHost;

/**
 * B1's side of the shared builtin core's seam ({@link PhpHost}): B1Bytes (or Java String) strings, Java null,
 * counted B1Array and B1Object values, B1Thrown exceptions and the request's diagnostics. One per request; the
 * ownership calls map to B1Object.retain/release, so the core's arrays and callbacks keep B1's exact refcounts.
 */
public final class B1CoreHost implements PhpHost {
    private final B1RequestContext ctx;
    private final CoreState state;

    B1CoreHost(B1RequestContext ctx, CoreState state) {
        this.ctx = ctx;
        this.state = state;
    }

    // ------------------------------------------------------------------ scalars and strings

    @Override public Object nil() { return null; }
    @Override public boolean isNull(Object value) { return value == null; }
    @Override public boolean isString(Object value) { return value instanceof B1Bytes || value instanceof String; }
    @Override public byte[] bytes(Object string) { return string instanceof B1Bytes b ? b.raw() : B1Bytes.bytes(string); }
    @Override public Object string(byte[] owned) { return B1Bytes.wrap(owned); }

    // ------------------------------------------------------------------ arrays

    @Override public boolean isArray(Object value) { return value instanceof B1Array; }
    @Override public int size(Object array) { return ((B1Array) array).size(); }
    @Override public int first(Object array) { return ((B1Array) array).size() > 0 ? 0 : -1; }
    @Override public int next(Object array, int position) { return position + 1 < ((B1Array) array).size() ? position + 1 : -1; }
    @Override public Object keyAt(Object array, int position) { return ((B1Array) array).keyAt(position); }
    @Override public Object valueAt(Object array, int position) { return ((B1Array) array).valueAt(position); }
    @Override public Object get(Object array, Object key) {
        Object value = ((B1Array) array).getOrMissing(ctx.arrayKey(key));
        return value == B1Array.MISSING ? CoreValues.MISSING : value instanceof B1Ref ref ? ref.get() : value;
    }
    @Override public Object newArray(int capacity) { return new B1Array(Math.max(capacity, 0)); }
    @Override public void append(Object array, Object value) { ((B1Array) array).append(ctx, value); }
    @Override public void put(Object array, Object key, Object value) { ((B1Array) array).put(ctx, key, value); }
    @Override public void appendOwned(Object array, Object owned) {
        try { ((B1Array) array).append(ctx, owned); }
        finally { B1Object.release(ctx, owned); }
    }
    @Override public void putOwned(Object array, Object key, Object owned) {
        try { ((B1Array) array).put(ctx, key, owned); }
        finally { B1Object.release(ctx, owned); }
    }
    @Override public Object retained(Object borrowed) { return B1Object.retain(borrowed); }
    @Override public void release(Object owned) { B1Object.release(ctx, owned); }
    @Override public Throwable released(Object owned, Throwable pending) { return B1Thrown.released(ctx, owned, pending); }
    @Override public void copyElement(Object target, Object key, Object source, int position) {
        ((B1Array) target).put(ctx, key, ((B1Array) source).rawAt(position));
    }
    @Override public void assign(Object reference, Object owned) { B1Module.assign(ctx, reference, owned); }

    // ------------------------------------------------------------------ objects and callables

    @Override public boolean isObject(Object value) { return value instanceof B1Object || value instanceof B1Closure; }
    @Override public String className(Object object) { return ctx.typeName(object); }
    @Override public boolean instanceOf(Object object, String lowerClass) { return ctx.instanceOf(object, lowerClass); }
    @Override public Object newObject(String className) {
        B1Object obj = ctx.allocate(ctx.folded(className), className);
        obj.constructing = false;
        return obj;
    }
    @Override public Object objectProperties(Object object) {
        return object instanceof B1Object obj ? obj.publicProperties(ctx) : new B1Array(0);
    }
    @Override public Object[] propertyTable(Object object) {
        return object instanceof B1Object obj ? obj.propertyTable() : new Object[0];
    }
    /** B1 has no enums yet: declaring one is declined at lowering. */
    @Override public boolean isEnum(Object object) { return false; }
    @Override public Object enumValue(Object object) { return CoreValues.MISSING; }
    @Override public void setPropertyOwned(Object object, Object name, Object owned) {
        try { ((B1Object) object).write(ctx, ctx.string(name), owned); }
        finally { B1Object.release(ctx, owned); }
    }
    @Override public boolean hasToString(Object object) {
        return object instanceof B1Object obj && obj.method(ctx, "__tostring") != null;
    }
    @Override public boolean isCallable(Object value) { return ctx.isCallable(value); }
    @Override public Object callUser(Object callable, Object... arguments) { return ctx.callInternal(callable, arguments); }
    @Override public Object callMethod(Object object, String name) {
        B1Object obj = (B1Object) object;
        return ctx.callInternal(ctx.resolve(obj, ctx.folded(name), name), obj, new Object[0]);
    }

    // ------------------------------------------------------------------ conversions

    @Override public Object deref(Object value) { return value instanceof B1Ref ref ? ref.get() : value; }
    @Override public long toLong(Object value) { return (Long) ctx.castLong(value); }
    /** zval_get_double: an object warns and is 1.0 (B1's (float) cast declines objects). */
    @Override public double toDouble(Object value) {
        if (value instanceof B1Ref ref) value = ref.get();
        if (value instanceof B1Object || value instanceof B1Closure) {
            ctx.diagnostic("Warning", "Object of class " + ctx.typeName(value) + " could not be converted to float");
            return 1;
        }
        return (Double) ctx.convert(value, "float");
    }
    @Override public byte[] toBytes(Object value) { return ctx.stringBytes(value); }
    @Override public boolean strictTypes() { return ctx.strict(); }
    @Override public int compare(Object a, Object b) { return ctx.order(a, b); }
    @Override public boolean looseEquals(Object a, Object b) { return ctx.looseEquals(a, b); }
    @Override public boolean strictEquals(Object a, Object b) { return B1RequestContext.identicalTest(a, b); }

    // ------------------------------------------------------------------ diagnostics and errors

    @Override public void warning(String message) { ctx.diagnostic("Warning", message); }
    @Override public void notice(String message) { ctx.diagnostic("Notice", message); }
    @Override public void deprecated(String message) { ctx.diagnostic("Deprecated", message); }
    @Override public RuntimeException error(String phpClass, String message) { return ctx.error(phpClass, message); }
    @Override public RuntimeException error(String phpClass, String message, long code) {
        B1Thrown thrown = ctx.error(phpClass, message);
        thrown.exception.write(ctx, "code", code);
        return thrown;
    }

    @Override public CoreState state() { return state; }

    /** The request this host belongs to. */
    B1RequestContext context() { return ctx; }
}
