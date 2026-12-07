package pl.codeloom.php.builtins;

import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.strings.TruffleString;
import pl.codeloom.php.PhpContext;
import pl.codeloom.php.core.CoreState;
import pl.codeloom.php.core.CurlCore;
import pl.codeloom.php.core.CurlState;
import pl.codeloom.php.core.CurlStream;
import pl.codeloom.php.core.PhpFileSystem;
import pl.codeloom.php.core.PhpHost;
import pl.codeloom.php.core.PhpResource;
import pl.codeloom.php.core.PhpStream;
import pl.codeloom.php.core.PhpStreams;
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
import pl.codeloom.php.runtime.Refcount;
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

    /**
     * The empty array the core hands out unchanged (preg_match's $matches when nothing matched): one frozen array,
     * as php-src's immutable empty array; a write through the slot that receives it copies it first, as it copies
     * a frozen literal `[]`.
     */
    private static final PhpArray EMPTY = frozenEmpty();

    private static PhpArray frozenEmpty() {
        PhpArray empty = new PhpArray();
        empty.freeze();
        return empty;
    }

    @Override
    public Object emptyArray() {
        return EMPTY;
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
        if (uncastable(value)) {
            warning("Object of class " + className(value) + " could not be converted to int");
            return 1;
        }
        if (value instanceof Double d && !(d >= -0x1p63 && d < 0x1p63)) {
            // zend_dval_to_lval: zend_oob_double_to_long_error's warning (PHP 8.5), "%.*H" at precision -1
            warning("The float " + Convert.doubleToRepr(d) + " is not representable as an int, cast occurred");
        }
        return Convert.toLong(value);
    }

    @Override
    @TruffleBoundary
    public double toDouble(Object value) {
        if (uncastable(value)) {
            warning("Object of class " + className(value) + " could not be converted to float");
            return 1;
        }
        return Convert.toDouble(value);
    }

    /** An object the standard cast_object handler can't convert to a number (zval_get_long's warning and 1). */
    private static boolean uncastable(Object value) {
        return value instanceof PhpObject o && o.getPhpClass().getHandlers() == null || value instanceof PhpClosure
                || value instanceof PhpGenerator;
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
        PhpContext c = context();
        if (c.isExceptionPending()) {
            ErrorFunctions.raiseWithPendingException(c, ErrorFunctions.E_WARNING, Str.of(message),
                    SourceLocation.current());
            return;
        }
        ErrorFunctions.raise(c, ErrorFunctions.E_WARNING, Str.of(message), SourceLocation.current());
    }

    @Override
    @TruffleBoundary
    public void warningWhilePending(String message) {
        ErrorFunctions.raiseWithPendingException(context(), ErrorFunctions.E_WARNING, Str.of(message),
                SourceLocation.current());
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
    @TruffleBoundary
    public RuntimeException error(String phpClass, byte[] message) {
        return new PhpError(phpClass, Str.of(message));
    }

    // ------------------------------------------------------------------ internal objects and resources

    @Override
    @TruffleBoundary
    public Object newInternalObject(String className, Object internal) {
        PhpObject object = context().getClass(className).instantiateInternal();
        object.setInternal(internal);
        return object;
    }

    @Override
    public Object internal(Object value) {
        return value instanceof PhpObject object ? object.getInternal() : null;
    }

    @Override
    @TruffleBoundary
    public PhpResource newResource(String type, Object handle) {
        return new PhpResource(context().nextResourceId(), type, handle);
    }

    @Override
    @TruffleBoundary
    public String ini(String name) {
        Ini ini = context().ini();
        if (!ini.isKnown(name)) {
            return null;
        }
        String value = ini.get(name);
        return value == null ? "" : value;
    }

    // ------------------------------------------------------------------ W3-3b extension seams (keep the markers)

    // W3-3b serialize

    @Override
    public Object rawAt(Object array, int position) {
        return ((PhpArray) array).rawAt(position);
    }

    @Override
    public boolean isReference(Object value) {
        return value instanceof PhpRef;
    }

    /** A reference's own count; arrays and objects count as shared (Truffle PHP numbers every object met). */
    @Override
    public boolean isShared(Object value) {
        return !(value instanceof PhpRef ref) || ref.isShared();
    }

    @Override
    @TruffleBoundary
    public void hold(Object value) {
        if (value instanceof PhpArray array) {
            array.addHolder();
        } else if (value instanceof PhpRef ref) {
            ref.bind();
        }
    }

    @Override
    @TruffleBoundary
    public Throwable unheld(Object value, Throwable pending) {
        if (value instanceof PhpArray array) {
            array.removeHolder();
        } else if (value instanceof PhpRef ref) {
            ref.unbind();
        }
        return pending;
    }

    /** zend_throw_exception while one is pending: the pending PHP exception becomes the newer one's previous. */
    @Override
    @TruffleBoundary
    public Throwable chained(Throwable next, Throwable previous) {
        if (next instanceof pl.codeloom.php.runtime.PhpThrowable newer
                && previous instanceof pl.codeloom.php.runtime.PhpThrowable older && newer != older) {
            // setPrevious makes both Throwable objects now, so an error not yet surfaced is placed first at the
            // builtin's call (its file and line), as it would be when it surfaced alone
            SourceLocation here = SourceLocation.current();
            if (next instanceof PhpError error) {
                error.placeIfUnplaced(here);
            }
            if (previous instanceof PhpError error) {
                error.placeIfUnplaced(here);
            }
            return newer.duringUnwind(older);
        }
        return PhpHost.super.chained(next, previous);
    }

    /** A destructor's throw on the release takes the pending one as its PHP previous ({@link #chained}). */
    @Override
    @TruffleBoundary
    public Throwable released(Object owned, Throwable pending) {
        try {
            release(owned);
        } catch (RuntimeException | Error ex) {
            return pending == null || pending == ex ? ex : chained(ex, pending);
        }
        return pending;
    }

    /**
     * Truffle counts holders when values are stored, not through {@link #retained}: a kept binding binds the
     * reference (or holds a plain value), so the variable's unset leaves its value alive.
     */
    @Override
    @TruffleBoundary
    public Object heldBinding(Object reference) {
        if (reference instanceof PhpRef ref) {
            ref.bind();
        } else {
            Refcount.hold(reference);
        }
        return reference;
    }

    /** The binding goes: the last one releases the value, a destructor's throw chained as {@link #released}'s. */
    @Override
    @TruffleBoundary
    public Throwable releasedBinding(Object held, Throwable pending) {
        try {
            if (held instanceof PhpRef ref) {
                ref.unbind();
            } else {
                Refcount.unhold(held);
            }
        } catch (RuntimeException | Error ex) {
            return pending == null || pending == ex ? ex : chained(ex, pending);
        }
        return pending;
    }

    /** A destructor's throw on the assignment takes the pending one as its PHP previous ({@link #chained}). */
    @Override
    @TruffleBoundary
    public Throwable assigned(Object reference, Object owned, Throwable pending) {
        try {
            assign(reference, owned);
        } catch (RuntimeException | Error ex) {
            return pending == null || pending == ex ? ex : chained(ex, pending);
        }
        return pending;
    }

    @Override
    public void exceptionPending(boolean pending) {
        context().exceptionPending(pending);
    }

    @Override
    public boolean exceptionPending() {
        return context().isExceptionPending();
    }

    /** A PHP exception the collector frees; anything else (an engine failure) still goes on. */
    @Override
    public Throwable cleared(Throwable thrown) {
        return thrown instanceof pl.codeloom.php.runtime.PhpThrowable ? null : thrown;
    }

    @Override
    @TruffleBoundary
    public Object newReference(Object owned) {
        PhpRef ref = new PhpRef(owned == null ? PhpNull.NULL : owned);
        if (owned instanceof PhpArray array) {
            array.removeHolder();
        }
        ref.bind();
        return ref;
    }

    @Override
    public Object classOf(Object object) {
        return object instanceof PhpObject o ? o.getPhpClass() : null;
    }

    @Override
    @TruffleBoundary
    public Object findClass(String name, boolean autoload) {
        if (autoload) {
            return context().findClassAutoloading(name);
        }
        pl.codeloom.php.runtime.PhpClass declared = context().findClass(Str.lower(name));
        return declared != null && !declared.getName().contains("@anonymous") ? declared : null;
    }

    @Override
    public String classNameOf(Object cls) {
        return ((pl.codeloom.php.runtime.PhpClass) cls).getName();
    }

    @Override
    @TruffleBoundary
    public int serialFlags(Object cls) {
        pl.codeloom.php.runtime.PhpClass c = (pl.codeloom.php.runtime.PhpClass) cls;
        int flags = pl.codeloom.php.core.SerializeCore.CLASS_ALLOWS_DYNAMIC;
        if (c.getHandlers() != null && c.getHandlers().notSerializable() || c.getName().contains("@anonymous")) {
            flags |= pl.codeloom.php.core.SerializeCore.CLASS_NOT_SERIALIZABLE;
        }
        if (c.isEnum()) {
            flags |= pl.codeloom.php.core.SerializeCore.CLASS_ENUM;
        }
        if (c.forbidsDynamicProperties()) {
            flags |= pl.codeloom.php.core.SerializeCore.CLASS_FORBIDS_DYNAMIC;
        }
        if (c.findMethod("__serialize") != null) {
            flags |= pl.codeloom.php.core.SerializeCore.CLASS_SERIALIZE;
        }
        if (c.findMethod("__unserialize") != null) {
            flags |= pl.codeloom.php.core.SerializeCore.CLASS_UNSERIALIZE;
        }
        if (c.isDeclaredSubclassOf("serializable")) {
            flags |= pl.codeloom.php.core.SerializeCore.CLASS_SERIALIZABLE;
        }
        if (c.findMethod("__sleep") != null) {
            flags |= pl.codeloom.php.core.SerializeCore.CLASS_SLEEP;
        }
        if (c.findMethod("__wakeup") != null) {
            flags |= pl.codeloom.php.core.SerializeCore.CLASS_WAKEUP;
        }
        if (c.getLowerName().equals("__php_incomplete_class")) {
            flags |= pl.codeloom.php.core.SerializeCore.CLASS_INCOMPLETE;
        }
        return flags;
    }

    @Override
    @TruffleBoundary
    public Object instantiate(Object cls) {
        return ((pl.codeloom.php.runtime.PhpClass) cls).instantiate();
    }

    @Override
    public boolean declaresProperties(Object cls) {
        return ((pl.codeloom.php.runtime.PhpClass) cls).hasPropertyInfo();
    }

    /** A static property's name is its own key: the object has no slot for it, the key becomes a dynamic one. */
    @Override
    @TruffleBoundary
    public String declaredKey(Object cls, String name) {
        pl.codeloom.php.runtime.PhpClass c = (pl.codeloom.php.runtime.PhpClass) cls;
        if (c.findProperty(name) != null) {
            return c.mangledName(name);
        }
        return c.isStaticProperty(name) ? name : null;
    }

    @Override
    @TruffleBoundary
    public String virtualProperty(Object cls, String name) {
        pl.codeloom.php.runtime.PhpClass c = (pl.codeloom.php.runtime.PhpClass) cls;
        pl.codeloom.php.runtime.PhpClass.Hooks hooks = c.findHooks(name);
        return hooks != null && hooks.virtual() ? c.declaringClassName(c.findProperty(name)) : null;
    }

    @Override
    @TruffleBoundary
    public Object enumCase(Object cls, String name) {
        pl.codeloom.php.runtime.PhpClass c = (pl.codeloom.php.runtime.PhpClass) cls;
        if (!c.constantNames().contains(name)) {
            return null;
        }
        return c.caseNames().contains(name) ? c.getConstant(name) : MISSING;
    }

    @Override
    @TruffleBoundary
    public Object[] serialProperties(Object object) {
        return object instanceof PhpObject o ? o.forSerialize().propertyTable() : NO_PROPERTIES;
    }

    @Override
    @TruffleBoundary
    public int propertySlot(Object object, String key) {
        PhpObject o = (PhpObject) object;
        pl.codeloom.php.runtime.PhpClass c = o.getPhpClass();
        String declared = c.propertyOfMangledName(key);
        if (declared != null) {
            pl.codeloom.php.runtime.PhpClass.PropertyDecl decl = c.findProperty(declared);
            return pl.codeloom.php.core.SerializeCore.SLOT_DECLARED | (decl.type() != null ? pl.codeloom.php.core.SerializeCore.SLOT_TYPED : 0)
                    | (o.getProperty(declared) != null ? pl.codeloom.php.core.SerializeCore.SLOT_DEFINED : 0);
        }
        return !c.isDeclaredProperty(key) && o.getProperty(key) != null ? pl.codeloom.php.core.SerializeCore.SLOT_DEFINED : 0;
    }

    /** The name under which the object keeps the property a property-table key names. */
    private static String propertyName(PhpObject object, String key) {
        pl.codeloom.php.runtime.PhpClass c = object.getPhpClass();
        String declared = c.propertyOfMangledName(key);
        return declared != null ? declared : key;
    }

    @Override
    @TruffleBoundary
    public Object slotValue(Object container, Object key) {
        Object value;
        if (container instanceof PhpArray array) {
            value = PhpRef.deref(array.getRaw(ArrayKey.of(key)));
        } else {
            PhpObject object = (PhpObject) container;
            value = PhpRef.deref(object.getProperty(propertyName(object, (String) key)));
        }
        return value == null ? MISSING : value;
    }

    @Override
    @TruffleBoundary
    public Object replaceSlot(Object container, Object key, Object value) {
        if (container instanceof PhpArray array) {
            Object normalized = ArrayKey.of(key);
            if (value instanceof PhpRef ref) {
                array.putRef(normalized, ref);
            } else {
                array.replace(normalized, value);
            }
            return MISSING;
        }
        PhpObject object = (PhpObject) container;
        String name = propertyName(object, (String) key);
        pl.codeloom.php.runtime.PhpClass.PropertyDecl decl = object.getPhpClass().findProperty(name);
        if (decl != null && decl.type() != null) {
            try {
                // zend_verify_prop_assignable_by_ref, strict
                decl.type().assign(PhpRef.deref(value), true, decl, null);
            } catch (PhpError error) {
                object.removeProperty(name);
                throw error;
            }
        }
        Object old = object.getProperty(name);
        if (value instanceof PhpArray array) {
            array.addHolder();
        } else if (value instanceof PhpRef ref) {
            ref.bind();
        }
        object.initProperty(name, value);
        if (old instanceof PhpArray array && old != value) {
            array.removeHolder();
        } else if (old instanceof PhpRef ref) {
            ref.unbind();
        }
        return MISSING;
    }

    @Override
    @TruffleBoundary
    public Object slotReference(Object container, Object key) {
        if (container instanceof PhpArray array) {
            return array.refAt(ArrayKey.of(key));
        }
        PhpObject object = (PhpObject) container;
        String name = propertyName(object, (String) key);
        Object old = object.getProperty(name);
        if (old instanceof PhpRef ref) {
            return ref;
        }
        PhpRef ref = new PhpRef(old == null ? PhpNull.NULL : old);
        if (old instanceof PhpArray array) {
            array.removeHolder();
        }
        ref.bind();
        object.setProperty(name, ref);
        return ref;
    }

    @Override
    @TruffleBoundary
    public Object callMagic(Object object, String name, Object... arguments) {
        return ((PhpObject) object).callMethod(pl.codeloom.php.core.Ascii.lower(name), arguments);
    }

    @Override
    @TruffleBoundary
    public String uncallableReason(Object callable) {
        return Callables.resolve(context(), callable) == null ? Callables.invalidReason(context(), callable) : null;
    }

    @Override
    @TruffleBoundary
    public void suppressDestructor(Object object) {
        if (object instanceof PhpObject o) {
            o.suppressDestructor();
        }
    }

    // W3-3b date

    // W3-3b files

    @Override
    @TruffleBoundary
    public PhpFileSystem files() {
        PhpContext context = context();
        return context.builtinState().files(context);
    }

    @Override
    @TruffleBoundary
    public void writeOutput(byte[] bytes) {
        context().write(Str.of(bytes));
    }

    /**
     * php://stdout and php://stderr: the Env's streams. What echo wrote goes out first; under php-cli, which writes
     * echo unbuffered, that holds for stderr too (under CGI stderr is the server's log, and flushing would send the
     * headers).
     */
    @Override
    @TruffleBoundary
    public boolean writeStandard(int fd, byte[] bytes, int offset, int length) {
        PhpContext context = context();
        try {
            if (fd == 1 || context.response() == null) {
                context.flush();
            }
            java.io.OutputStream out = fd == 1 ? context.getEnv().out() : context.getEnv().err();
            out.write(bytes, offset, length);
            out.flush();
            return true;
        } catch (java.io.IOException e) {
            return false;
        }
    }

    @Override
    @TruffleBoundary
    public int readStandardInput(byte[] into, int offset, int length) {
        try {
            return Math.max(context().getEnv().in().read(into, offset, length), 0);
        } catch (java.io.IOException e) {
            return -1;
        }
    }

    @Override
    @TruffleBoundary
    public byte[] requestBody() {
        return context().requestBody();
    }

    @Override
    @TruffleBoundary
    public boolean multibyteCtype() {
        return !state().system.locale(0).equals("C");
    }

    @Override
    @TruffleBoundary
    public void await(Object monitor) {
        com.oracle.truffle.api.TruffleSafepoint.setBlockedThreadInterruptible(null, Object::wait, monitor);
    }

    /** Truffle PHP keeps the approximations it always had. */
    @Override
    public void unmodeled(String what) {
    }

    // W3-3b mysqli
    @Override
    @TruffleBoundary
    public RuntimeException mysqliException(String message, long code, String sqlState) {
        PhpObject exception = context().findClassAutoloading("mysqli_sql_exception").instantiate();
        exception.setProperty("message", Str.of(message));
        exception.setProperty("sqlstate", Str.of(sqlState));
        exception.setProperty("code", code);
        return new pl.codeloom.php.runtime.PhpException(exception);
    }

    // W3-3b curl

    /** The direct upcalls (CurlCallbacks), which find the context's state by its userdata's base. */
    @Override
    public CurlState.Stubs curlStubs(CurlState state) {
        return CurlCallbacks.stubs(state);
    }

    /** The cleaner queues a handle's native part once its object is unreachable; the context frees it later. */
    @Override
    public void curlTrack(Object internal, Runnable unreachable) {
        CurlFunctions.CLEANER.register(internal, unreachable);
    }

    /** Truffle counts no holders: the callable resolved (Callables.Target) is all a handle keeps. */
    @Override
    @TruffleBoundary
    public Object curlCallable(Object value) {
        PhpContext context = context();
        Callables.Target target = Callables.resolve(context, value);
        return target != null ? CurlCore.Callback.of(target) : Callables.invalidReason(context, value);
    }

    @Override
    @TruffleBoundary
    public Object curlCall(Object call, Object... arguments) {
        Object result = PhpRef.deref(((Callables.Target) call).call(arguments));
        return result == null ? PhpNull.NULL : result;
    }

    @Override
    @TruffleBoundary
    public void curlOutput(byte[] bytes) {
        context().write(Str.of(bytes));
    }

    @Override
    public CurlStream curlStream(PhpResource resource) {
        return resource.getHandle() instanceof PhpStream stream ? new CurlFunctions.Stream(stream) : null;
    }

    /** A plain file stream joins the context's open streams, closed at its end if curl doesn't close it. */
    @Override
    @TruffleBoundary
    public CurlStream curlOpen(byte[] filename) {
        PhpContext context = context();
        PhpStream stream = FileFunctions.openStream(context, new String(filename,
                java.nio.charset.StandardCharsets.UTF_8), "rb");
        if (stream == null) {
            return null;
        }
        if (stream instanceof PhpStreams.Plain) {
            FileFunctions.track(context, stream);
        }
        return new CurlFunctions.Stream(stream);
    }

    /**
     * Whether the path lies in one of open_basedir's directories (each resolved as php_check_specific_open_basedir
     * does: its real path, and the file's, or the absolute path where none exists); a warning when it doesn't.
     */
    @Override
    @TruffleBoundary
    public boolean curlAllowedPath(byte[] path, String function) {
        String basedir = ini("open_basedir");
        if (basedir == null || basedir.isEmpty()) {
            return true;
        }
        String name = new String(path, java.nio.charset.StandardCharsets.UTF_8);
        String resolvedName = resolvePath(name);
        if (resolvedName != null) {
            for (String allowed : basedir.split(":")) {
                if (allowed.isEmpty()) {
                    continue;
                }
                String resolvedBase = resolvePath(allowed);
                if (resolvedBase == null) {
                    continue;
                }
                if (allowed.endsWith("/") && !resolvedBase.endsWith("/")) {
                    resolvedBase += "/";
                }
                if (resolvedName.equals(resolvedBase) || resolvedName.startsWith(resolvedBase.endsWith("/")
                        ? resolvedBase : resolvedBase + "/")
                        || (resolvedName + "/").equals(resolvedBase)) {
                    return true;
                }
            }
        }
        warning(function + "(): open_basedir restriction in effect. File(" + name
                + ") is not within the allowed path(s): (" + basedir + ")");
        return false;
    }

    private String resolvePath(String name) {
        try {
            java.nio.file.Path path = java.nio.file.Path.of(
                    context().getEnv().getPublicTruffleFile(name).getAbsoluteFile().getPath());
            java.nio.file.Path real = java.nio.file.Files.exists(path) ? path.toRealPath() : path.normalize();
            return real.toString().replace('\\', '/');
        } catch (java.io.IOException | RuntimeException e) {
            return null;
        }
    }

    @Override
    @TruffleBoundary
    public Object curlProperty(Object object, String name) {
        Object value = PhpRef.deref(((PhpObject) object).getProperty(name));
        return value == null ? PhpNull.NULL : value;
    }

    // W3-3b misc

    @Override
    @TruffleBoundary
    public Object[] accessibleProperties(Object object) {
        if (!(object instanceof PhpObject o)) {
            return NO_PROPERTIES;
        }
        // zend_std_get_properties initializes a lazy object
        PhpObject real = o.initialized();
        java.util.Set<String> visible = new java.util.HashSet<>(real.visiblePropertyNames(Callables.callerScope()));
        Object[] table = real.propertyTable();
        int n = 0;
        for (int i = 0; i < table.length; i += 2) {
            String name = (String) table[i];
            if (name.startsWith("\0")) {
                name = name.substring(name.indexOf('\0', 1) + 1);
            }
            if (visible.contains(name)) {
                table[n++] = name;
                table[n++] = table[i + 1];
            }
        }
        return n == table.length ? table : java.util.Arrays.copyOf(table, n);
    }

    // W3-3b random
    @Override
    public long uniqidMicros() {
        return pl.codeloom.php.runtime.WallClock.uniqidMicros();
    }

    @Override
    @TruffleBoundary
    public java.util.Map<String, String> environment() {
        return RuntimeFunctions.environment(context());
    }

    @Override
    @TruffleBoundary
    public String configuration(String name) {
        return context().ini().configuration().get(name);
    }

    @Override
    @TruffleBoundary
    public byte[] constantString(String name) {
        Object value = context().findConstant(name);
        return value == null ? null : Str.readBytes(Convert.toStr(value));
    }

    // W4 filter
    @Override
    @TruffleBoundary
    public pl.codeloom.php.core.PcreCore pcre() {
        PhpContext c = context();
        return c.builtinState().pcre(c);
    }

    @Override
    @TruffleBoundary
    public Object filterInput(int type) {
        FilterFunctions.Input input = context().builtinState().filterInput;
        return switch (type) {
            case 0 -> input.post;
            case 1 -> input.get;
            case 2 -> input.cookie;
            case 4 -> input.env;
            case 5 -> input.server();
            default -> null;
        };
    }

    @Override
    @TruffleBoundary
    public Object copyArray(Object array) {
        return ((PhpArray) array).copy();
    }

    @Override
    @TruffleBoundary
    public Object separateElementArray(Object container, Object key, Object rawElement) {
        if (rawElement instanceof PhpRef ref) {
            return ref.arrayForWrite();
        }
        return ((PhpArray) container).arrayForWrite(ArrayKey.of(key));
    }

    @Override
    public CoreState state() {
        return boundState != null ? boundState : context().builtinState().core;
    }
}
