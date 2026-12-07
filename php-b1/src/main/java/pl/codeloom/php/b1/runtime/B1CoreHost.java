package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.core.CoreState;
import pl.codeloom.php.core.CoreValues;
import pl.codeloom.php.core.PhpFileSystem;
import pl.codeloom.php.core.PhpHost;
import pl.codeloom.php.core.PhpResource;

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
    @Override public Object string(byte[] source, int offset, int length) {
        if (length == 0) return B1Bytes.EMPTY;
        if (length == 1) return B1Bytes.single(source[offset]);
        return B1Bytes.wrap(java.util.Arrays.copyOfRange(source, offset, offset + length));
    }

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
    @Override public Object newArray(int capacity) {
        if (capacity <= 4) return ctx.borrowSmallArray();
        return new B1Array(capacity);
    }
    @Override public Object emptyArray() { return B1Array.EMPTY_FROZEN; }
    @Override public Object newHash(int capacity) { return B1Array.hashed(capacity); }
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
    @Override public Throwable chained(Throwable next, Throwable previous) { return B1Thrown.chain(ctx, next, previous); }
    @Override public void exceptionPending(boolean pending) { ctx.builtinState().pendingExceptions += pending ? 1 : -1; }
    @Override public Throwable cleared(Throwable thrown) {
        return thrown instanceof B1Thrown php ? B1Thrown.released(ctx, php.exception, null) : thrown;
    }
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
        if (object instanceof B1InternalObject in && in.internal() instanceof B1SplArrayState spl) {
            return B1SplProps.jsonTable(ctx, in, spl);
        }
        if (object instanceof B1InternalObject in && in.internal() instanceof B1XmlState.SxeHandle sxe) {
            return B1SimpleXmlClasses.propertyTable(ctx, sxe);
        }
        return object instanceof B1Object obj ? obj.jsonPropertyTable(ctx) : new Object[0];
    }
    @Override public boolean isEnum(Object object) { return object instanceof B1Object obj && obj.definition().isEnum(); }
    @Override public Object enumValue(Object object) {
        if (object instanceof B1Object obj && obj.definition().isBackedEnum()) return obj.read("value");
        return CoreValues.MISSING;
    }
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
    /** zval_get_double: an object warns and is 1.0 (B1's (float) cast declines objects; SimpleXML casts its text). */
    @Override public double toDouble(Object value) {
        if (value instanceof B1Ref ref) value = ref.get();
        if (value instanceof B1InternalObject obj && obj.internal() instanceof B1XmlState.SxeHandle sxe) {
            return B1SimpleXmlClasses.floatCast(sxe);
        }
        if (value instanceof B1Object || value instanceof B1Closure) {
            ctx.diagnostic("Warning", "Object of class " + ctx.typeName(value) + " could not be converted to float");
            return 1;
        }
        return (Double) ctx.convert(value, "float");
    }
    @Override public byte[] toBytes(Object value) {
        // a destructor's pending throw: zend_call_function runs no __toString, the conversion ends the builtin
        if (value instanceof B1Object) ctx.raisePending();
        return ctx.stringBytes(value);
    }
    @Override public void argumentConverted(Object object, String function, int argNumber) {
        ctx.argumentConverted(function, argNumber - 1, object);
    }
    @Override public boolean exceptionPending() {
        return (ctx.argFrame != null && ctx.argFrame.pending() != null) || ctx.builtinState().pendingExceptions > 0;
    }
    @Override public boolean strictTypes() { return ctx.strict(); }
    @Override public int compare(Object a, Object b) { return ctx.order(a, b); }
    @Override public boolean looseEquals(Object a, Object b) { return ctx.looseEquals(a, b); }
    @Override public boolean strictEquals(Object a, Object b) { return B1RequestContext.identicalTest(a, b); }

    // ------------------------------------------------------------------ diagnostics and errors

    @Override public void warning(String message) {
        if (exceptionPending()) warningWhilePending(message);
        else ctx.diagnostic("Warning", message);
    }
    @Override public void warningWhilePending(String message) {
        if (!ctx.hasErrorHandler(pl.codeloom.php.core.ErrorLevels.E_WARNING)) ctx.diagnostic("Warning", message);
    }
    @Override public void notice(String message) { ctx.diagnostic("Notice", message); }
    @Override public void deprecated(String message) { ctx.diagnostic("Deprecated", message); }
    @Override public RuntimeException error(String phpClass, String message) { return ctx.error(phpClass, message); }
    @Override public RuntimeException error(String phpClass, String message, long code) {
        B1Thrown thrown = ctx.error(phpClass, message);
        thrown.exception.write(ctx, "code", code);
        return thrown;
    }
    @Override public RuntimeException error(String phpClass, byte[] message) {
        B1Thrown thrown = ctx.error(phpClass, "");
        thrown.exception.write(ctx, "message", B1Bytes.of(message));
        return thrown;
    }

    // ------------------------------------------------------------------ internal objects and resources

    @Override public Object newInternalObject(String className, Object internal) { return ctx.allocateInternal(className, internal); }
    @Override public Object internal(Object value) { return value instanceof B1InternalObject obj ? obj.internal() : null; }
    @Override public PhpResource newResource(String type, Object handle) {
        return new PhpResource(ctx.builtins().nextResourceId++, type, handle);
    }

    @Override public String ini(String name) { return ctx.iniValue(name); }

    // ------------------------------------------------------------------ W3-3b extension seams (keep the markers)

    // W3-3b serialize

    /** serialize()'s view of Closure: a class B1 knows without a definition (its objects are B1Closures). */
    private static final Object CLOSURE_CLASS = new Object();

    @Override public Object rawAt(Object array, int position) { return ((B1Array) array).rawAt(position); }
    @Override public boolean isReference(Object value) { return value instanceof B1Ref; }
    @Override public boolean isPhpReference(Object element) {
        return element instanceof B1Ref ref && ref.reference() && ref.shared();
    }
    /** A slot's box is a reference once something else binds it too; a frozen literal array is always shared. */
    @Override public boolean isShared(Object value) {
        if (value instanceof B1Ref ref) return ref.reference() && ref.shared();
        if (value instanceof B1Array array) return array.frozen() || array.gcCount() > 1;
        if (value instanceof B1Object obj) return obj.gcCount() > 1;
        return value instanceof B1Closure closure && closure.gcCount() > 1;
    }
    @Override public void hold(Object value) { B1Object.retain(value); }
    @Override public Throwable unheld(Object value, Throwable pending) { return B1Thrown.released(ctx, value, pending); }
    @Override public Object newReference(Object owned) {
        B1Ref ref = new B1Ref();
        ref.adopt(owned);
        ref.markReference(ctx);
        return ref;
    }
    @Override public Object classOf(Object object) { return object instanceof B1Object obj ? obj.definition() : null; }
    /**
     * A declared class, or Closure, or (autoload) one the request's autoloaders declare (zend_lookup_class). A
     * built-in class of the reference PHP that B1 doesn't define declines.
     */
    @Override public Object findClass(String name, boolean autoload) {
        String lower = ctx.folded(name);
        if (lower.equals("closure")) return CLOSURE_CLASS;
        B1RequestContext.ClassDef def = ctx.classDefinition(lower);
        if (def != null) return def;
        if (B1SerializeBuiltins.builtinClass(lower)) throw ctx.unsupported("unserialize() of the built-in class " + name);
        return autoload ? ctx.classRuntime.lookup(name, true) : null;
    }
    @Override public String classNameOf(Object cls) {
        return cls == CLOSURE_CLASS ? "Closure" : ((B1RequestContext.ClassDef) cls).name();
    }
    /**
     * User classes, stdClass and __PHP_Incomplete_Class; Closure, Generator, Fiber and Reflection objects refuse
     * serialization. B1's exception classes (whose properties aren't php-src's) and the extensions' internal classes
     * decline.
     */
    @Override public int serialFlags(Object cls) {
        if (cls == CLOSURE_CLASS) return pl.codeloom.php.core.SerializeCore.CLASS_NOT_SERIALIZABLE;
        B1RequestContext.ClassDef def = (B1RequestContext.ClassDef) cls;
        String lower = ctx.folded(def.name());
        if (lower.equals("closure") || lower.equals("generator") || lower.equals("fiber")
                || lower.equals("sensitiveparametervalue") || B1Reflection.internalLayout(def.link().ancestors)
                || lower.equals("weakmap") || lower.equals("weakreference") || lower.equals("random\\engine\\secure")
                || lower.equals("pdorow") || def.isA("pdo") || def.isA("pdostatement")
                || lower.equals("opensslasymmetrickey") || lower.equals("opensslcertificate")
                || lower.equals("opensslcertificatesigningrequest")
                || lower.equals("deflatecontext") || lower.equals("inflatecontext"))
            return pl.codeloom.php.core.SerializeCore.CLASS_NOT_SERIALIZABLE;
        if (lower.equals("hashcontext"))
            return pl.codeloom.php.core.SerializeCore.CLASS_SERIALIZE | pl.codeloom.php.core.SerializeCore.CLASS_UNSERIALIZE;
        if (def.isEnum()) return pl.codeloom.php.core.SerializeCore.CLASS_ENUM;
        boolean incomplete = lower.equals("__php_incomplete_class");
        boolean dateBuiltin = B1DateClasses.isSerializableDateBuiltin(lower);
        if (def.declaration() == null && !incomplete && !lower.equals("stdclass") && !dateBuiltin
                && !def.methods().containsKey("__serialize"))
            throw ctx.unsupported("serialize() and unserialize() of " + def.name() + " objects");
        int flags = incomplete ? pl.codeloom.php.core.SerializeCore.CLASS_INCOMPLETE : 0;
        if (incomplete || lower.equals("stdclass") || def.allowDynamicProperties())
            flags |= pl.codeloom.php.core.SerializeCore.CLASS_ALLOWS_DYNAMIC;
        if (def.isReadonly()) flags |= pl.codeloom.php.core.SerializeCore.CLASS_FORBIDS_DYNAMIC;
        if (def.methods().containsKey("__serialize")) flags |= pl.codeloom.php.core.SerializeCore.CLASS_SERIALIZE;
        if (def.methods().containsKey("__unserialize")) flags |= pl.codeloom.php.core.SerializeCore.CLASS_UNSERIALIZE;
        if (def.methods().containsKey("__sleep")) flags |= pl.codeloom.php.core.SerializeCore.CLASS_SLEEP;
        if (def.methods().containsKey("__wakeup")) flags |= pl.codeloom.php.core.SerializeCore.CLASS_WAKEUP;
        if (def.interfaces().contains("serializable")) flags |= pl.codeloom.php.core.SerializeCore.CLASS_SERIALIZABLE;
        return flags;
    }
    /**
     * The class definition unserialize()'s incomplete objects carry: __PHP_Incomplete_Class without the constructor
     * that declines {@code new}, so a call of any method, __construct() too, finds none and meets the incomplete
     * handler (php-src's get_method throws before the arguments are evaluated).
     */
    private B1RequestContext.ClassDef incompleteObjects;
    private B1RequestContext.ClassDef incompleteObjects() {
        if (incompleteObjects == null) incompleteObjects = new B1RequestContext.ClassDef(
                pl.codeloom.php.core.SerializeCore.INCOMPLETE_CLASS, java.util.List.of(), java.util.Map.of());
        return incompleteObjects;
    }
    @Override public Object instantiate(Object cls) {
        B1RequestContext.ClassDef def = (B1RequestContext.ClassDef) cls;
        String lower = ctx.folded(def.name());
        if (lower.equals("__php_incomplete_class")) return new B1IncompleteObject(ctx, ctx.acquireObjectId(), lower, incompleteObjects());
        if (lower.equals("hashcontext"))
            return ctx.allocateInternal("HashContext", pl.codeloom.php.core.HashCore.Context.blank());
        B1Object obj = ctx.allocate(lower, def.name());
        obj.constructing = false;
        return obj;
    }
    @Override public boolean declaresProperties(Object cls) {
        if (cls == CLOSURE_CLASS) return false;
        B1RequestContext.ClassDef def = (B1RequestContext.ClassDef) cls;
        return def.sites().names.length > 0 || !def.properties().isEmpty();
    }
    /** A property's key in the class's property table: the mangling of the slot the name reaches (its last one,
     * the class's own or an inherited visible one); a static one's name declines. */
    @Override public String declaredKey(Object cls, String name) {
        if (cls == CLOSURE_CLASS) return null;
        B1RequestContext.ClassDef def = (B1RequestContext.ClassDef) cls;
        String property = new String(name.getBytes(java.nio.charset.StandardCharsets.ISO_8859_1), java.nio.charset.StandardCharsets.UTF_8);
        B1RequestContext.MethodSites layout = def.sites();
        int i = layout.slotOf(property);
        if (i < 0) {
            B1RequestContext.Property declared = def.properties().get(property);
            if (declared != null && declared.isStatic()) throw ctx.unsupported("unserialize() of a static property's name");
            return null;
        }
        int visibility = layout.visibility[i];
        String owner = layout.ownerNames[i] == null ? def.name() : layout.ownerNames[i];
        if (visibility == 4 && layout.owners[i] != null && !layout.owners[i].equals(def.lower())) return null;
        return visibility == 1 ? name : visibility == 2 ? "\0*\0" + name : "\0" + new String(
                owner.getBytes(java.nio.charset.StandardCharsets.UTF_8), java.nio.charset.StandardCharsets.ISO_8859_1) + "\0" + name;
    }
    /** B1 has no property hooks. */
    @Override public String virtualProperty(Object cls, String name) { return null; }
    @Override public Object enumCase(Object cls, String name) {
        B1RequestContext.ClassDef def = (B1RequestContext.ClassDef) cls;
        B1Linkage.ConstDef c = def.link().constant(name);
        if (c == null) return null;
        if (!c.isEnumCase()) return MISSING;
        return ctx.classRuntime.enumCase(def, name, true);
    }
    @Override public Object[] serialProperties(Object object) {
        return object instanceof B1Object obj ? obj.propertyTable(ctx) : new Object[0];
    }
    @Override public int propertySlot(Object object, String key) { return ((B1Object) object).serialSlot(key); }
    @Override public Object slotValue(Object container, Object key) {
        if (container instanceof B1Array array) {
            Object value = array.getOrMissing(ctx.arrayKey(key));
            return value == B1Array.MISSING ? MISSING : value;
        }
        return ((B1Object) container).serialValue((String) key);
    }
    /** An array's element is replaced, not written through (putInit); a value it held that counts is the caller's. */
    @Override public Object replaceSlot(Object container, Object key, Object value) {
        if (container instanceof B1Array array) {
            Object canonical = ctx.arrayKey(key);
            if (!array.contains(canonical)) {
                array.put(ctx, canonical, value);
                return MISSING;
            }
            Object old = array.getOrMissing(canonical);
            Object displaced = old == null || old instanceof Long || old instanceof B1Bytes || old instanceof Boolean
                    || old instanceof Double || old instanceof String ? MISSING : B1Object.retain(old);
            array.putInit(ctx, canonical, value);
            return displaced;
        }
        return ((B1Object) container).serialReplace(ctx, (String) key, value);
    }
    @Override public Object slotReference(Object container, Object key) {
        if (container instanceof B1Array array) {
            B1Ref ref = array.reference(ctx, ctx.arrayKey(key));
            ref.markReference(ctx);
            return ref;
        }
        return ((B1Object) container).serialReference(ctx, (String) key);
    }
    @Override public Object callMagic(Object object, String name, Object... arguments) {
        B1Object obj = (B1Object) object;
        B1Callable fn = obj.method(ctx, ctx.folded(name));
        if (fn == null) throw obj.undefinedMethod(ctx, name);
        return ctx.callInternal(fn, obj, arguments);
    }
    /** zend_is_callable_ex's reason a callable is not callable here ("Class::method" too), or null. */
    @Override public String uncallableReason(Object callable) {
        // 'self::m' and the like resolve in the caller's scope, with their deprecation
        Object relative = ctx.relativeCallable(callable);
        if (relative != null) return relative instanceof String reason ? reason : null;
        return B1ArrayBuiltins.check(ctx, callable) instanceof String reason ? reason : null;
    }
    @Override public void suppressDestructor(Object object) {
        if (object instanceof B1Object obj) obj.suppressDestructor(ctx);
    }

    // W3-3b date

    // W3-3b files
    @Override public PhpFileSystem files() { return ctx.builtins().files; }
    @Override public void writeOutput(byte[] bytes) { ctx.echo(B1Bytes.wrap(bytes)); }
    /** php-cli's fd 1 is the SAPI's output (past the buffers, after what echo wrote); fd 2 the process's stderr. */
    @Override public boolean writeStandard(int fd, byte[] bytes, int offset, int length) {
        try {
            if (fd == 1) ctx.write(java.util.Arrays.copyOfRange(bytes, offset, offset + length));
            else {
                System.err.write(bytes, offset, length);
                System.err.flush();
            }
            return true;
        } catch (java.io.UncheckedIOException e) { return false; }
    }
    @Override public int readStandardInput(byte[] into, int offset, int length) {
        try { return Math.max(System.in.read(into, offset, length), 0); }
        catch (java.io.IOException e) { return -1; }
    }
    /** php://input: the web SAPI request's body (B1RequestContext#beginHttpRequest); the CLI has none. */
    @Override public byte[] requestBody() { return ctx.builtins().requestBody; }
    /** LC_CTYPE as setlocale() left it: php-cli starts in C.UTF-8, and only "C" is single-byte. */
    @Override public boolean multibyteCtype() { return !state.system.locale(0).equals("C"); }
    @Override public void await(Object monitor) {
        try { monitor.wait(); }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw ctx.unsupported("an interrupted flock() wait");
        }
    }
    @Override public void unmodeled(String what) { throw ctx.unsupported(what); }

    // W3-3b mysqli
    @Override public RuntimeException mysqliException(String message, long code, String sqlState) {
        B1Thrown thrown = ctx.error("mysqli_sql_exception", message);
        thrown.exception.write(ctx, "code", code);
        thrown.exception.write(ctx, "sqlstate", B1Bytes.ofUtf8(sqlState));
        return thrown;
    }

    // W3-3b curl

    /** Upcall stubs bound to the request's own state: no registry, nothing static (B1-04). */
    @Override public pl.codeloom.php.core.CurlState.Stubs curlStubs(pl.codeloom.php.core.CurlState curl) {
        return pl.codeloom.php.core.CurlUpcalls.bound(curl);
    }
    /** A handle's native part is freed at its object's last release (B1InternalObject closes the internal). */
    @Override public void curlTrack(Object internal, Runnable unreachable) { }
    @Override public Object curlCallable(Object value) { return B1CurlBuiltins.callable(ctx, value); }
    @Override public Object curlCall(Object call, Object... arguments) {
        return ((B1Module.Checked) call).call(ctx, arguments);
    }
    @Override public void curlOutput(byte[] bytes) { ctx.echo(B1Bytes.wrap(bytes)); }
    /** A stream resource of the request (CURLOPT_FILE and its kin) through the shared stream layer. */
    @Override public pl.codeloom.php.core.CurlStream curlStream(PhpResource resource) {
        if (resource.getHandle() instanceof pl.codeloom.php.core.CurlStream stream) return stream;
        if (resource.getHandle() instanceof pl.codeloom.php.core.PhpStream stream) return new B1CurlStream(stream);
        return null;
    }
    /** A CURLFile part's file: php_stream_open_wrapper(name, "rb") of the shared stream layer, quietly. */
    @Override public pl.codeloom.php.core.CurlStream curlOpen(byte[] filename) {
        pl.codeloom.php.core.PhpStream opened = pl.codeloom.php.core.CurlPhpStream.openPart(this, filename);
        return opened == null ? null : new B1CurlStream(opened);
    }
    /**
     * A stream as ext/curl uses it on B1. CURLOPT_STDERR's FILE* over a PHP stream (fopencookie, whose cookie
     * functions would be a process-wide upcall registry) is declined.
     */
    private final class B1CurlStream extends pl.codeloom.php.core.CurlPhpStream {
        B1CurlStream(pl.codeloom.php.core.PhpStream stream) { super(B1CoreHost.this, stream); }
        @Override public Stdio stdio() { throw ctx.unsupported("CURLOPT_STDERR (a FILE* over a PHP stream)"); }
    }
    @Override public boolean curlAllowedPath(byte[] path, String function) {
        if (ctx.iniValue("open_basedir").isEmpty()) return true;
        throw ctx.unsupported(function + "() under open_basedir");
    }
    @Override public Object curlProperty(Object object, String name) {
        return object instanceof B1Object obj ? obj.read(name) : null;
    }

    // W3-3b misc

    /** B1 has no inheritance: a protected or private property is accessible from its own class's scope only. */
    @Override public Object[] accessibleProperties(Object object) {
        if (!(object instanceof B1Object obj)) return new Object[0];
        Object[] table = obj.propertyTable(ctx);
        boolean inScope = obj.type.equals(ctx.scope());
        int n = 0;
        for (int i = 0; i < table.length; i += 2) {
            String name = (String) table[i];
            if (name.startsWith("\0")) {
                if (!inScope) continue;
                name = name.substring(name.indexOf('\0', 1) + 1);
            }
            table[n++] = name;
            table[n++] = table[i + 1];
        }
        return n == table.length ? table : java.util.Arrays.copyOf(table, n);
    }
    @Override public Throwable assigned(Object reference, Object owned, Throwable pending) {
        try { B1Module.assign(ctx, reference, owned); }
        catch (Throwable ex) { return B1Thrown.chain(ctx, ex, pending); }
        return pending;
    }

    // W3-3b random
    /** B1 reads the process's environment (it has no putenv()). */
    @Override public java.util.Map<String, String> environment() { return System.getenv(); }
    /** php-cli without a php.ini, as the reference image runs it: no directive is configured. */
    @Override public String configuration(String name) { return null; }
    /** B1 stops on an engine constant it doesn't model (defined()). */
    @Override public byte[] constantString(String name) {
        if (!ctx.defined(name)) return null;
        Object value = ctx.constantByName(name);
        try { return ctx.stringBytes(value); }
        finally { B1Object.release(ctx, value); }
    }

    // W4 filter
    @Override public pl.codeloom.php.core.PcreCore pcre() { return ctx.builtins().pcre(); }
    @Override public Object filterInput(int type) { return ctx.builtins().filterInput(ctx, type); }
    @Override public Object copyArray(Object array) {
        B1Array a = (B1Array) array;
        a.retain();
        try { return a.writable(); }
        finally { a.release(ctx); }
    }
    @Override public Object separateElementArray(Object container, Object key, Object rawElement) {
        if (rawElement instanceof B1Ref ref) return ref.writable(ctx);
        B1Array arr = (B1Array) rawElement;
        if (arr.unique()) return arr;
        B1Array sep = arr.writable();
        try { ((B1Array) container).put(ctx, key, sep); }
        finally { sep.release(ctx); }
        return sep;
    }

    @Override public CoreState state() { return state; }

    /** The request this host belongs to. */
    B1RequestContext context() { return ctx; }
}
