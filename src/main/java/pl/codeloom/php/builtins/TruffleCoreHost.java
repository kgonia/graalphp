package pl.codeloom.php.builtins;

import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.strings.TruffleString;
import pl.codeloom.php.PhpContext;
import pl.codeloom.php.core.CoreState;
import pl.codeloom.php.core.PhpHost;
import pl.codeloom.php.runtime.ArrayKey;
import pl.codeloom.php.runtime.Callables;
import pl.codeloom.php.runtime.Convert;
import pl.codeloom.php.runtime.PhpArray;
import pl.codeloom.php.runtime.PhpClosure;
import pl.codeloom.php.runtime.PhpError;
import pl.codeloom.php.runtime.PhpGenerator;
import pl.codeloom.php.runtime.PhpNull;
import pl.codeloom.php.runtime.PhpObject;
import pl.codeloom.php.runtime.PhpRef;
import pl.codeloom.php.runtime.SourceLocation;
import pl.codeloom.php.runtime.Str;

/**
 * Truffle PHP's side of the shared builtin core's seam ({@link PhpHost}): TruffleString strings, PhpNull,
 * PhpArray and PhpObject values, PhpError exceptions and ErrorFunctions' diagnostics. One per context (its
 * BuiltinState holds it). Truffle counts array holders itself, so the ownership calls are plain stores; builtins
 * run behind their call target's TruffleBoundary, and so does every method here.
 */
public final class TruffleCoreHost implements PhpHost {
    /**
     * The host of whichever context calls: its value operations need no context, and the diagnostics, callbacks
     * and state look the calling context up when they run (the core reaches those on its slow paths only), so a
     * builtin needs no context lookup on its fast path.
     */
    public static final TruffleCoreHost AMBIENT = new TruffleCoreHost(null, null);

    private final PhpContext bound;
    private final CoreState boundState;

    TruffleCoreHost(PhpContext context, CoreState state) {
        this.bound = context;
        this.boundState = state;
    }

    private PhpContext context() {
        return bound != null ? bound : PhpContext.get(null);
    }

    /** The calling context's host. */
    public static TruffleCoreHost of(PhpContext context) {
        return context.builtinState().host(context);
    }

    // ------------------------------------------------------------------ scalars and strings

    @Override
    public Object nil() {
        return PhpNull.NULL;
    }

    @Override
    public boolean isNull(Object value) {
        return value == PhpNull.NULL || value == null;
    }

    @Override
    public boolean isString(Object value) {
        return value instanceof TruffleString;
    }

    @Override
    @TruffleBoundary
    public byte[] bytes(Object string) {
        return Str.readBytes((TruffleString) string);
    }

    @Override
    @TruffleBoundary
    public Object string(byte[] owned) {
        return owned.length == 0 ? Str.EMPTY : owned.length == 1 ? Str.singleByte(owned[0] & 0xFF) : Str.of(owned);
    }

    @Override
    @TruffleBoundary
    public Object string(byte[] source, int offset, int length) {
        return length == 0 ? Str.EMPTY : Str.of(source, offset, length);
    }

    // ------------------------------------------------------------------ arrays

    @Override
    public boolean isArray(Object value) {
        return value instanceof PhpArray;
    }

    @Override
    public int size(Object array) {
        return ((PhpArray) array).size();
    }

    @Override
    public int first(Object array) {
        return ((PhpArray) array).firstPosition();
    }

    @Override
    public int next(Object array, int position) {
        return ((PhpArray) array).nextPosition(position);
    }

    @Override
    public Object keyAt(Object array, int position) {
        return ((PhpArray) array).keyAt(position);
    }

    @Override
    public Object valueAt(Object array, int position) {
        return ((PhpArray) array).valueAt(position);
    }

    @Override
    @TruffleBoundary
    public Object get(Object array, Object key) {
        PhpArray a = (PhpArray) array;
        Object normalized = ArrayKey.of(key);
        return a.containsKey(normalized) ? PhpRef.deref(a.get(normalized)) : MISSING;
    }

    @Override
    public Object newArray(int capacity) {
        return capacity <= 0 ? new PhpArray() : PhpArray.ofCapacity(capacity);
    }

    @Override
    public Object newHash(int capacity) {
        return PhpArray.ofHashCapacity(capacity);
    }

    @Override
    @TruffleBoundary
    public void append(Object array, Object value) {
        ((PhpArray) array).append(value);
    }

    @Override
    @TruffleBoundary
    public void put(Object array, Object key, Object value) {
        ((PhpArray) array).put(ArrayKey.of(key), value);
    }

    @Override
    public void appendOwned(Object array, Object owned) {
        append(array, owned);
    }

    @Override
    public void putOwned(Object array, Object key, Object owned) {
        put(array, key, owned);
    }

    @Override
    public Object retained(Object borrowed) {
        return borrowed;
    }

    @Override
    public void release(Object owned) {
        // Truffle counts holders when values are stored
    }

    @Override
    @TruffleBoundary
    public void copyElement(Object target, Object key, Object source, int position) {
        ((PhpArray) target).putCopied(key, ((PhpArray) source).copiedAt(position));
    }

    @Override
    @TruffleBoundary
    public void assign(Object reference, Object owned) {
        ((PhpRef) reference).set(owned);
    }

    // ------------------------------------------------------------------ objects and callables

    @Override
    public boolean isObject(Object value) {
        return value instanceof PhpObject || value instanceof PhpClosure || value instanceof PhpGenerator;
    }

    @Override
    public String className(Object object) {
        return object instanceof PhpObject o ? o.getPhpClass().getName()
                : object instanceof PhpGenerator ? "Generator" : "Closure";
    }

    @Override
    @TruffleBoundary
    public boolean instanceOf(Object object, String lowerClass) {
        if (object instanceof PhpClosure) {
            return lowerClass.equals("closure");
        }
        if (object instanceof PhpGenerator) {
            return lowerClass.equals("generator") || lowerClass.equals("iterator") || lowerClass.equals("traversable");
        }
        return object instanceof PhpObject o && o.getPhpClass().isSubclassOf(lowerClass);
    }

    @Override
    @TruffleBoundary
    public Object newObject(String className) {
        return context().getClass(className).instantiate();
    }

    @Override
    @TruffleBoundary
    public Object objectProperties(Object object) {
        return object instanceof PhpObject o ? o.visibleProperties(null) : new PhpArray();
    }

    private static final Object[] NO_PROPERTIES = new Object[0];

    @Override
    @TruffleBoundary
    public Object[] propertyTable(Object object) {
        if (!(object instanceof PhpObject o)) {
            return NO_PROPERTIES;
        }
        PhpObject real = o.initialized();
        return real.getPhpClass().hasHooks() ? real.readableProperties(true).toArray() : real.propertyTable();
    }

    @Override
    public boolean isEnum(Object object) {
        return object instanceof PhpObject o && o.getPhpClass().isEnum();
    }

    @Override
    @TruffleBoundary
    public Object enumValue(Object object) {
        PhpObject o = (PhpObject) object;
        return o.getPhpClass().backingType() == null ? MISSING : o.getProperty("value");
    }

    @Override
    @TruffleBoundary
    public void setPropertyOwned(Object object, Object name, Object owned) {
        // a property holds an array as a holder does (PhpObject.setProperty doesn't count it)
        if (owned instanceof PhpArray nested) {
            nested.addHolder();
        }
        ((PhpObject) object).setProperty(Str.key(Convert.toStr(name)), owned);
    }

    @Override
    @TruffleBoundary
    public boolean hasToString(Object object) {
        return object instanceof PhpObject o && o.getPhpClass().findMethod("__tostring") != null;
    }

    @Override
    @TruffleBoundary
    public boolean isCallable(Object value) {
        return Callables.resolve(context(), value) != null;
    }

    @Override
    @TruffleBoundary
    public Object callUser(Object callable, Object... arguments) {
        return Callables.call(context(), callable, arguments);
    }

    @Override
    @TruffleBoundary
    public Object callMethod(Object object, String name) {
        if (object instanceof PhpObject o) {
            return o.callMethod(pl.codeloom.php.core.Ascii.lower(name));
        }
        return Callables.call(context(), PhpArray.list(object, Str.of(name)));
    }

    // ------------------------------------------------------------------ conversions

    @Override
    public Object deref(Object value) {
        return PhpRef.deref(value);
    }

    @Override
    @TruffleBoundary
    public long toLong(Object value) {
        return Convert.toLong(value);
    }

    @Override
    @TruffleBoundary
    public double toDouble(Object value) {
        return Convert.toDouble(value);
    }

    @Override
    @TruffleBoundary
    public byte[] toBytes(Object value) {
        return Str.readBytes(Convert.toStr(value));
    }

    @Override
    public boolean strictTypes() {
        // Truffle PHP's builtins parse their arguments in coercive mode (Args)
        return false;
    }

    @Override
    @TruffleBoundary
    public int compare(Object a, Object b) {
        return Convert.compare(a, b);
    }

    @Override
    @TruffleBoundary
    public boolean looseEquals(Object a, Object b) {
        return Convert.looseEquals(a, b);
    }

    @Override
    @TruffleBoundary
    public boolean strictEquals(Object a, Object b) {
        return Convert.strictEquals(a, b);
    }

    // ------------------------------------------------------------------ diagnostics and errors

    @Override
    @TruffleBoundary
    public void warning(String message) {
        ErrorFunctions.raise(context(), ErrorFunctions.E_WARNING, Str.of(message), SourceLocation.current());
    }

    @Override
    @TruffleBoundary
    public void notice(String message) {
        ErrorFunctions.raise(context(), ErrorFunctions.E_NOTICE, Str.of(message), SourceLocation.current());
    }

    @Override
    @TruffleBoundary
    public void deprecated(String message) {
        ErrorFunctions.raise(context(), ErrorFunctions.E_DEPRECATED, Str.of(message), SourceLocation.current());
    }

    @Override
    public RuntimeException error(String phpClass, String message) {
        return new PhpError(phpClass, message);
    }

    @Override
    public RuntimeException error(String phpClass, String message, long code) {
        return new PhpError(phpClass, message, code);
    }

    @Override
    public CoreState state() {
        return boundState != null ? boundState : context().builtinState().core;
    }
}
