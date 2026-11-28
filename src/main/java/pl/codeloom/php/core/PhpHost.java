package pl.codeloom.php.core;

/**
 * A PHP runtime as the shared builtin core ({@code pl.codeloom.php.core}) sees it: the one seam between the
 * Truffle-free builtin bodies and the two backends that run them, Truffle PHP ({@code TruffleCoreHost}) and B1
 * ({@code B1CoreHost}). A host is bound to one request (one PHP context); the core keeps no state of its own and
 * reads the request's builtin state through {@link #state()}.
 *
 * <p>Values are the runtime's own. Integers, floats and booleans are {@code Long}, {@code Double} and
 * {@code Boolean} in both runtimes; strings, null, arrays, objects and references are whatever the host uses, and
 * the core only reaches them through this interface. PHP strings are bytes: {@link #bytes} reads them,
 * {@link #string(byte[])} makes them.
 *
 * <p>Ownership follows B1's counting (Truffle counts its own holders and ignores the calls that do not apply): the
 * core's arguments are borrowed; a value the core makes ({@link #string(byte[])}, {@link #newArray}, a callback's
 * result) is owned by the core until it hands it on. {@link #append} and {@link #put} store a borrowed value (the
 * array counts it), {@link #appendOwned} and {@link #putOwned} move an owned one in. A builtin's result is owned
 * by its caller: a borrowed value is returned through {@link #retained}.
 */
public interface PhpHost {
    /** What {@link #get} returns for an absent key: a present key can hold null. */
    Object MISSING = CoreValues.MISSING;

    // ------------------------------------------------------------------ scalars and strings

    /** PHP's null. */
    Object nil();

    boolean isNull(Object value);

    boolean isString(Object value);

    /** A string's bytes, for reading only (never write them, never keep them in a value). */
    byte[] bytes(Object string);

    /** A new PHP string; takes the array (the caller does not write it afterwards). */
    Object string(byte[] owned);

    /** A new PHP string holding a copy of a range. */
    default Object string(byte[] source, int offset, int length) {
        return string(java.util.Arrays.copyOfRange(source, offset, offset + length));
    }

    // ------------------------------------------------------------------ arrays

    boolean isArray(Object value);

    int size(Object array);

    /** The first position of an array's iteration order, or -1 when it is empty. */
    int first(Object array);

    /** The position after {@code position}, or -1 past the end. */
    int next(Object array, int position);

    /** The key at a position: a {@code Long}, or a host string. */
    Object keyAt(Object array, int position);

    /** The value at a position, dereferenced; borrowed. */
    Object valueAt(Object array, int position);

    /** The value of a key (a {@code Long} or a host string, normalized as PHP does), or {@link #MISSING}. */
    Object get(Object array, Object key);

    /** A new empty array, owned by the caller. */
    Object newArray(int capacity);

    /** A new empty array for about capacity entries under string keys (a hash from the start), owned. */
    default Object newHash(int capacity) {
        return newArray(capacity);
    }

    /** Appends a borrowed value: the array takes its own count. */
    void append(Object array, Object value);

    /** Stores a borrowed value under a key (normalized as PHP does: "1" is 1). */
    void put(Object array, Object key, Object value);

    /** Appends a value the caller owns: its ownership moves into the array. */
    void appendOwned(Object array, Object owned);

    /** Stores a value the caller owns under a key: its ownership moves into the array. */
    void putOwned(Object array, Object key, Object owned);

    /** A borrowed value handed out as an owned one (a builtin's result, a value stored by the caller). */
    Object retained(Object borrowed);

    /** Gives up an owned value the core no longer needs (a callback's result, a temporary array). */
    void release(Object owned);

    /**
     * Gives up an owned value after an operation whose own throw (or null) is pending: a throw from the release (a
     * destructor's) is chained onto it as PHP chains a destructor's exception (the pending one becomes its
     * previous). Returns the throw to raise, or null.
     */
    default Throwable released(Object owned, Throwable pending) {
        try {
            release(owned);
        } catch (RuntimeException | Error ex) {
            if (pending != null && pending != ex) {
                ex.addSuppressed(pending);
            }
            return ex;
        }
        return pending;
    }

    /** Raises a throw {@link #released} returned (nothing when null). */
    static void propagate(Throwable pending) {
        if (pending instanceof RuntimeException ex) {
            throw ex;
        }
        if (pending instanceof Error ex) {
            throw ex;
        }
        if (pending != null) {
            throw new IllegalStateException(pending);
        }
    }

    /**
     * Copies source's element at a position into target under key as zend_hash_update copies the zval: a
     * reference element stays the same reference.
     */
    void copyElement(Object target, Object key, Object source, int position);

    /** Assigns a value the caller owns to a by-reference argument (its old value is released). */
    void assign(Object reference, Object owned);

    // ------------------------------------------------------------------ objects and callables

    /** Objects, closures included. */
    boolean isObject(Object value);

    /** An object's class name as PHP spells it. */
    String className(Object object);

    /** Whether an object's class is or extends {@code lowerClass}, or implements the interface. */
    boolean instanceOf(Object object, String lowerClass);

    /** A new instance of a class without constructor arguments (stdClass for json_decode), owned. */
    Object newObject(String className);

    /**
     * An object's properties as get_object_vars() from outside the class sees them (public and dynamic ones, in
     * declaration order), as a new owned array.
     */
    Object objectProperties(Object object);

    /**
     * An object's properties as json_encode walks them (zend_get_properties_for): name (a String of the name's
     * bytes as ISO-8859-1 chars), raw value, name, raw value...; a protected or private one's name is mangled (it
     * starts with NUL). A lazy object is initialized first; a hooked property reads through its get hook. Closures
     * and generators have none.
     */
    Object[] propertyTable(Object object);

    /** Whether an object is an enum case. */
    boolean isEnum(Object object);

    /** A backed enum case's value (borrowed), or {@link #MISSING} for a pure enum's case. */
    Object enumValue(Object object);

    /** Sets a public (or dynamic) property to a value the caller owns. */
    void setPropertyOwned(Object object, Object name, Object owned);

    /** Whether an object converts to a string (its class has __toString). */
    boolean hasToString(Object object);

    /** Whether a value is a valid callable here (is_callable). */
    boolean isCallable(Object value);

    /** Calls a PHP callable as an internal function does (call_user_func); the result is owned. */
    Object callUser(Object callable, Object... arguments);

    /** Calls a public method of an object without arguments ($obj->name()); the result is owned. */
    Object callMethod(Object object, String name);

    // ------------------------------------------------------------------ conversions

    /** A value with its reference dropped (the value a reference holds; any other value itself). */
    Object deref(Object value);

    /** (int) of a value (zval_get_long: numeric prefixes, objects' 1 with their warning). */
    long toLong(Object value);

    /** (float) of a value (zval_get_double). */
    double toDouble(Object value);

    /** (string) of a value with PHP's conversion (an object's __toString, "Array" with its warning). */
    byte[] toBytes(Object value);

    /** Whether the calling code declared strict_types=1 (an internal call through a callback never does). */
    boolean strictTypes();

    /**
     * zendi_smart_str-style loose comparison ($a == $b, the <=> of sort()): negative, 0 or positive, as PHP 8's
     * zend_compare. Arrays compare by size then element-wise, objects by their properties.
     */
    int compare(Object a, Object b);

    /** $a == $b. */
    boolean looseEquals(Object a, Object b);

    /** $a === $b. */
    boolean strictEquals(Object a, Object b);

    // ------------------------------------------------------------------ diagnostics and errors

    /** Raises E_WARNING with the message (the host adds the location and honours error_reporting). */
    void warning(String message);

    /** Raises E_NOTICE. */
    void notice(String message);

    /** Raises E_DEPRECATED. */
    void deprecated(String message);

    /** A PHP exception of a built-in class (Error, TypeError, ValueError, JsonException...) to throw. */
    RuntimeException error(String phpClass, String message);

    /** A PHP exception with a code (JsonException's json_last_error() value). */
    RuntimeException error(String phpClass, String message, long code);

    // ------------------------------------------------------------------ request state

    /** The request's builtin state (json_last_error(), preg_last_error(), the timezone, ...). */
    CoreState state();
}
