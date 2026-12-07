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

    /** An empty array that the core will never mutate (only hand to the caller or assign); may be shared/frozen. */
    default Object emptyArray() {
        return newArray(0);
    }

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

    /**
     * A by-reference argument a builtin keeps after it returns (mysqli_stmt's bound variables, php-src's
     * Z_ADDREF of the reference): the reference counts as a holder until {@link #releasedBinding} gives it up, so
     * unsetting the variable it came from frees nothing. Default: {@link #retained}.
     */
    default Object heldBinding(Object reference) {
        return retained(reference);
    }

    /** Gives up a {@link #heldBinding}, as {@link #released} gives up an owned value. Default: {@link #released}. */
    default Throwable releasedBinding(Object held, Throwable pending) {
        return released(held, pending);
    }

    /**
     * zend_throw_exception while EG(exception) is set: the newer throw goes on, the pending one (or null) as its
     * previous, as {@link #released} chains a destructor's. Returns the throw to raise.
     */
    default Throwable chained(Throwable next, Throwable previous) {
        if (previous != null && previous != next) {
            next.addSuppressed(previous);
        }
        return next;
    }

    /**
     * zend_clear_exception: a PHP throw the core caught and won't raise is given up (its object freed). Returns
     * what to raise instead: null, a destructor's throw from that release, or the throw itself when it isn't a PHP
     * exception (an engine failure, a construct the host declines), which no builtin may swallow.
     */
    default Throwable cleared(Throwable thrown) {
        return null;
    }

    /**
     * A builtin that goes on with a throw held (php-src's EG(exception) set: fputcsv's fields, file_put_contents'
     * array) says so (true) and when it raised or gave it up (false); the calls nest. Meanwhile zend_call_function
     * calls nothing, so an output handler a diagnostic would run fails as php-src's does: it is disabled and its
     * buffer passed by, never called.
     */
    default void exceptionPending(boolean pending) {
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

    /**
     * zend_parse_arg_str_weak (or pack()'s in-place try_convert_to_string) converted the object argument argNumber
     * (1-based) of the builtin named function: php-src's call frame releases the object there and keeps the string,
     * so its destructor runs now when the frame owned the last reference. Default: nothing (the host's caller keeps
     * the arguments until the call returns).
     */
    default void argumentConverted(Object object, String function, int argNumber) {
    }

    /**
     * Whether a PHP exception is pending while the builtin goes on (EG(exception) in php-src: a destructor threw when
     * a conversion released an argument), for the diagnostics php-src skips then. Default: never.
     */
    default boolean exceptionPending() {
        return false;
    }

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

    /**
     * E_WARNING raised while a builtin holds a pending throw (php_error_docref with EG(exception) set): a user error
     * handler isn't called (zend_call_function calls none), so the warning isn't shown; without one it is shown as
     * {@link #warning} shows it. The default is for a host without user error handlers.
     */
    default void warningWhilePending(String message) {
        warning(message);
    }

    /** Raises E_NOTICE. */
    void notice(String message);

    /** Raises E_DEPRECATED. */
    void deprecated(String message);

    /** A PHP exception of a built-in class (Error, TypeError, ValueError, JsonException...) to throw. */
    RuntimeException error(String phpClass, String message);

    /** A PHP exception with a code (JsonException's json_last_error() value). */
    RuntimeException error(String phpClass, String message, long code);

    /**
     * A PHP exception whose message is a byte string (one quoting bytes of a PHP string): getMessage() gives these
     * bytes, whether they are UTF-8 or not.
     */
    RuntimeException error(String phpClass, byte[] message);

    // ------------------------------------------------------------------ internal objects and resources

    /**
     * A new instance of an internal class (CurlHandle, mysqli, ...) carrying a builtin's own state, owned; no
     * constructor runs. When the object is freed, an internal that is {@link AutoCloseable} is closed (B1 frees
     * at the last release, Truffle PHP when the JVM collects it).
     */
    Object newInternalObject(String className, Object internal);

    /** The state an internal object carries ({@link #newInternalObject}'s), or null for any other value. */
    Object internal(Object value);

    /** A new resource (a stream, a directory handle, a stream context) with the request's next id; owned. */
    PhpResource newResource(String type, Object handle);

    /**
     * The request's value of a php.ini setting the core reads (serialize_precision, unserialize_max_depth,
     * date.timezone, ...); null when PHP has no such setting. B1 declines (Unsupported) a setting it doesn't model.
     */
    String ini(String name);

    // ------------------------------------------------------------------ W3-3b extension seams
    // Each extension adds its host operations below its own marker (keep the markers; insert directly after one).

    // W3-3b serialize
    // serialize() and unserialize() (SerializeCore): values as stored, holders, classes, properties by their
    // property-table key (php-src's mangled name, as propertyTable spells it), and slots (an array element or a
    // property) that unserialize() fills and turns into references.

    /** An array element as stored: a reference element is the host's reference itself, not its value (borrowed). */
    Object rawAt(Object array, int position);

    /** Whether a stored value is a reference ($a[0] = &$x, a property bound by reference). */
    boolean isReference(Object value);

    /** Whether a stored array element is a PHP reference (Z_TYPE_P == IS_REFERENCE, not an internal slot box). */
    default boolean isPhpReference(Object element) {
        return isReference(element);
    }

    /**
     * Whether more than one holder counts a value (an array, an object or a reference: php-src's refcount above 1;
     * an immutable array is always shared). A host that doesn't count holders says true.
     */
    boolean isShared(Object value);

    /**
     * Holds a borrowed value while the core walks it and PHP code may run (a magic method), as php-src's
     * Z_ADDREF: a write to a held array copies it, and clearing the variable it came from frees nothing.
     * {@link #unheld} gives it up.
     */
    void hold(Object value);

    /**
     * Gives up a {@link #hold} after an operation whose own throw (or null) is pending: the value may be freed now,
     * and a destructor's throw is chained onto the pending one as {@link #released} chains it. Returns the throw to
     * raise, or null.
     */
    Throwable unheld(Object value, Throwable pending);

    /** A new reference holding a value the caller owns (ZVAL_NEW_REF); the caller owns the reference. */
    Object newReference(Object owned);

    /** An object's class (an opaque handle), or null for a closure or a generator, which serialize() refuses. */
    Object classOf(Object object);

    /**
     * zend_lookup_class: a declared (linked, not anonymous) class by name, any case; when autoload is set the
     * autoloaders run for a class that isn't declared yet. Null when there is none.
     */
    Object findClass(String name, boolean autoload);

    /** A class's name as declared. */
    String classNameOf(Object cls);

    /** What serialize() and unserialize() ask of a class: SerializeCore's CLASS_* bits. */
    int serialFlags(Object cls);

    /** object_init_ex: a new object of the class without its constructor, owned (php-src's Error if it can't be). */
    Object instantiate(Object cls);

    /** Whether the class declares any property, static ones included (zend_hash_num_elements(&ce->properties_info)). */
    boolean declaresProperties(Object cls);

    /**
     * The property-table key (php-src's mangled name) of the property the class declares as name, static ones
     * included (properties_info), or null when it declares none.
     */
    String declaredKey(Object cls, String name);

    /** The name of the class declaring name as a virtual (hooked, unbacked) property, or null for any other name. */
    String virtualProperty(Object cls, String name);

    /** An enum's case by name (borrowed); null when the enum has no such constant, MISSING for one that isn't a case. */
    Object enumCase(Object cls, String name);

    /**
     * zend_get_properties_for(ZEND_PROP_PURPOSE_SERIALIZE): an object's property-table keys and values as stored
     * (a reference stays one), key, value...; an uninitialized property isn't there.
     */
    Object[] serialProperties(Object object);

    /** An object's property by property-table key: SerializeCore's SLOT_* bits, 0 when the object has none. */
    int propertySlot(Object object, String key);

    /**
     * A slot's value, dereferenced, or MISSING when there is none: an array's element (key a Long or a host string)
     * or an object's property (key its property-table key; an uninitialized one is MISSING).
     */
    Object slotValue(Object container, Object key);

    /**
     * Stores a borrowed value into a slot, replacing what it holds (the slot doesn't write through a reference
     * it held, as unserialize() fills a slot); a reference stored becomes the slot's. A new property-table key adds
     * a dynamic property. A typed property checks the value as zend_verify_prop_assignable_by_ref in strict mode
     * (its TypeError leaves the property uninitialized). Returns the value the slot held when the caller now owns
     * it (to free it later), else MISSING.
     */
    Object replaceSlot(Object container, Object key, Object value);

    /** ZVAL_MAKE_REF of a slot: it becomes a reference unless it holds one; the reference (borrowed). */
    Object slotReference(Object container, Object key);

    /** Calls a method whatever its visibility, as the engine calls a magic method; borrowed arguments, result owned. */
    Object callMagic(Object object, String name, Object... arguments);

    /** zend_is_callable_error's reason a value can't be called here ("function "f" not found or ..."), or null. */
    String uncallableReason(Object callable);

    /** GC_ADD_FLAGS(obj, IS_OBJ_DESTRUCTOR_CALLED): the object's destructor won't run. */
    void suppressDestructor(Object object);

    // W3-3b date

    // W3-3b files
    /** The request's file system: the plain-files wrapper (FileCore, StreamCore) reaches files through it. */
    PhpFileSystem files();

    /** php://output, fpassthru, readfile: bytes through the output layer (the output buffers, then the SAPI). */
    void writeOutput(byte[] bytes);

    /**
     * php://stdout (fd 1) or php://stderr (fd 2): past the output buffers, as php-cli's write(2) (what echo wrote
     * goes out first); false when the write failed.
     */
    boolean writeStandard(int fd, byte[] bytes, int offset, int length);

    /** php://stdin: read(2) on fd 0: the count read, 0 at the end, -1 on an error. */
    int readStandardInput(byte[] into, int offset, int length);

    /** php://input: the request body (empty under the CLI). */
    byte[] requestBody();

    /** Whether LC_CTYPE is a UTF-8 locale (php_mblen reads multibyte characters); php-cli starts in C.UTF-8. */
    boolean multibyteCtype();

    /** Object.wait on a monitor the caller holds (flock() waiting for another holder), interruptibly. */
    void await(Object monitor);

    /**
     * A corner the core approximates instead of modelling exactly (an unsupported wrapper, the include path, ...):
     * B1 declines it (its Unsupported); Truffle PHP goes on with the approximation it always had.
     */
    void unmodeled(String what);

    // W3-3b mysqli
    /**
     * A mysqli_sql_exception to throw (php_mysqli_throw_sql_exception: made without its constructor, the message,
     * the code and the sqlstate set).
     */
    RuntimeException mysqliException(String message, long code, String sqlState);

    // W3-3b curl
    /**
     * ext/curl: the upcall stubs the request's handles give libcurl (CurlState.Stubs), made at its first handle. B1
     * binds them to the state; Truffle PHP's are direct upcalls a native image compiles, which find the state by the
     * userdata's high bits.
     */
    CurlState.Stubs curlStubs(CurlState state);

    /**
     * ext/curl: what frees a handle's native part when its object is freed without a last release (curl_free_obj).
     * Truffle PHP queues it (unreachable) when the JVM collects the object, for the request's thread to free; B1
     * frees at the object's last release (its internal is closed), so it does nothing here.
     */
    void curlTrack(Object internal, Runnable unreachable);

    /**
     * ext/curl's callable options (php_curl_set_callable_handler: zend_is_callable_ex, then zend_fcc_addref): a
     * {@link CurlCore.Callback} counting the bound object and the closure while a handle keeps it, or the String
     * reason php-src's TypeError gives when the value isn't callable. Runs no PHP code.
     */
    Object curlCallable(Object value);

    /** Calls a {@link CurlCore.Callback}'s call as from an internal function; arguments borrowed, result owned. */
    Object curlCall(Object call, Object... arguments);

    /** PHPWRITE: bytes to the request's output, through its output buffers (CURLOPT_RETURNTRANSFER off). */
    void curlOutput(byte[] bytes);

    /** The stream behind a resource, for CURLOPT_FILE and its kin; null when the resource is not a stream. */
    CurlStream curlStream(PhpResource resource);

    /** php_stream_open_wrapper(name, "rb"): a CURLFile part's file, or null when it can't be opened. */
    CurlStream curlOpen(byte[] filename);

    /** php_check_open_basedir: whether open_basedir allows the path, with php-src's warning when it doesn't. */
    boolean curlAllowedPath(byte[] path, String function);

    /** zend_read_property of a public property (a CURLFile's), dereferenced and borrowed; null when it has none. */
    Object curlProperty(Object object, String name);

    // W3-3b misc

    /**
     * The properties of an object the calling code's scope may access (zend_check_property_access over its property
     * table, as php_url_encode_hash_ex walks it), in table order: name (a String of the unmangled name's bytes as
     * ISO-8859-1 chars), raw value, name, raw value...; an uninitialized one isn't there. Closures have none.
     */
    Object[] accessibleProperties(Object object);

    /**
     * {@link #assign} after an operation whose own throw (or null) is pending, as php-src's ZEND_TRY_ASSIGN_REF_*
     * goes on after the old value's destructor threw: that throw is chained onto the pending one as {@link #released}
     * chains it. Returns the throw to raise, or null.
     */
    default Throwable assigned(Object reference, Object owned, Throwable pending) {
        try {
            assign(reference, owned);
        } catch (RuntimeException | Error ex) {
            if (pending != null && pending != ex) {
                ex.addSuppressed(pending);
            }
            return ex;
        }
        return pending;
    }

    // W3-3b random
    /**
     * uniqid()'s clock: gettimeofday() in microseconds, read again until it differs from the last uniqid()'s
     * (php-src's prev_tv). B1 keeps the last one per request; Truffle PHP per process, one JVM serving every request.
     */
    default long uniqidMicros() {
        return state().random.uniqidMicros();
    }

    /** The environment getenv() and setlocale("") read: the process's (Truffle PHP: as putenv() changed it). */
    java.util.Map<String, String> environment();

    /** A php.ini directive the configuration sets (cfg_get_entry: php.ini and -d), or null. */
    String configuration(String name);

    /** A defined constant's value as a string (zend_get_constant, then convert_to_string), or null when undefined. */
    byte[] constantString(String name);

    // W4 filter
    /** The request's PCRE2 engine (for FILTER_VALIDATE_REGEXP and FILTER_VALIDATE_EMAIL). */
    PcreCore pcre();

    /**
     * php_filter_get_storage: the request's input array for an INPUT_* source (0 POST, 1 GET, 2 COOKIE, 4 ENV,
     * 5 SERVER), borrowed, or null when no variables were registered for it.
     */
    Object filterInput(int type);

    /** ZVAL_DUP of an array: a new owned shallow copy whose shared reference elements stay references. */
    Object copyArray(Object array);

    /**
     * SEPARATE_ARRAY for php_zval_filter_recursive: separates the array held by rawElement (directly at key in
     * container, or through a reference element) when shared or frozen, and returns the borrowed writable array.
     */
    Object separateElementArray(Object container, Object key, Object rawElement);

    // ------------------------------------------------------------------ request state

    /** The request's builtin state (json_last_error(), preg_last_error(), the timezone, ...). */
    CoreState state();
}
