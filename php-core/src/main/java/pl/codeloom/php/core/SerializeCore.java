package pl.codeloom.php.core;

import pl.codeloom.php.ir.PhpFloatFormat;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * serialize() and unserialize(), as php-src's ext/standard/var.c (php_var_serialize_intern and the functions
 * around it) and var_unserializer.re ({@link Unserializer}): the shared core's, which Truffle PHP and B1 both call
 * through {@link PhpHost}. Nested arrays and objects are walked on explicit stacks, not the Java one, so the
 * nesting php-src allows (unserialize_max_depth, 4096 by default) fits any thread.
 *
 * <p>Ownership follows the host's counting: what the walk borrows while PHP code (a magic method) may run is held
 * ({@link PhpHost#hold}), as php-src's var_hash, call frames and property tables hold it, and given up in php-src's
 * order on every way out, a throw included.
 */
public final class SerializeCore {
    private SerializeCore() {
    }

    /** __PHP_Incomplete_Class's property holding the missing class's name (MAGIC_MEMBER). */
    public static final String MAGIC_MEMBER = "__PHP_Incomplete_Class_Name";
    /** PHP_IC_ENTRY's name. */
    public static final String INCOMPLETE_CLASS = "__PHP_Incomplete_Class";

    // ---- class traits (PhpHost#serialFlags) ----

    /** ZEND_ACC_NOT_SERIALIZABLE: Closure, Generator, an anonymous class, an internal handle class. */
    public static final int CLASS_NOT_SERIALIZABLE = 1;
    /** ZEND_ACC_ENUM. */
    public static final int CLASS_ENUM = 1 << 1;
    /** ce->__serialize. */
    public static final int CLASS_SERIALIZE = 1 << 2;
    /** ce->__unserialize. */
    public static final int CLASS_UNSERIALIZE = 1 << 3;
    /** ce->serialize / ce->unserialize: the class implements Serializable. */
    public static final int CLASS_SERIALIZABLE = 1 << 4;
    /** A __sleep method. */
    public static final int CLASS_SLEEP = 1 << 5;
    /** A __wakeup method. */
    public static final int CLASS_WAKEUP = 1 << 6;
    /** PHP_IC_ENTRY, __PHP_Incomplete_Class. */
    public static final int CLASS_INCOMPLETE = 1 << 7;
    /** ZEND_ACC_ALLOW_DYNAMIC_PROPERTIES (#[AllowDynamicProperties], stdClass). */
    public static final int CLASS_ALLOWS_DYNAMIC = 1 << 8;
    /** ZEND_ACC_NO_DYNAMIC_PROPERTIES (a readonly class). */
    public static final int CLASS_FORBIDS_DYNAMIC = 1 << 9;

    // ---- property slots (PhpHost#propertySlot) ----

    /** The key is a declared property's (the property table's entry is IS_INDIRECT). */
    public static final int SLOT_DECLARED = 1;
    /** A declared property with a type. */
    public static final int SLOT_TYPED = 1 << 1;
    /** The property holds a value (it is neither uninitialized nor unset). */
    public static final int SLOT_DEFINED = 1 << 2;

    /**
     * BG(serialize_lock), BG(serialize) and BG(unserialize), per request (CoreState#serialize): a serialize() or
     * unserialize() called while another runs (from Serializable::serialize() or ::unserialize()) shares its
     * numbering of values, unless a magic method (__serialize, __sleep, __unserialize, __wakeup), an autoloader or
     * unserialize_callback_func is running: those calls lock it.
     */
    public static final class State {
        int lock;
        SerializeData serializeData;
        int serializeLevel;
        Unserializer.Data unserializeData;
        int unserializeLevel;

        /** A new request's: no call under way. */
        public void reset() {
            lock = 0;
            serializeData = null;
            serializeLevel = 0;
            unserializeData = null;
            unserializeLevel = 0;
        }
    }

    /** serialize(): the value's representation, a new host string. */
    public static Object serialize(PhpHost host, Object value) {
        return Serializer.serialize(host, value);
    }

    /** unserialize($data, $options): options is the options array or null; the result is owned. */
    public static Object unserialize(PhpHost host, byte[] data, Object options) {
        return Unserializer.unserialize(host, data, options);
    }

    /**
     * PS_SERIALIZER_ENCODE_FUNC(php): name|value for each string key of the session array (held by the caller), the
     * values written with one numbering; live(key) reads the session variable as php_get_session_var does (the raw
     * element, or {@link PhpHost#MISSING}). A numeric key is skipped with php-src's warning; a name holding '|' ends
     * the encoding with its warning and null. function is php_error_docref's prefix for the warnings
     * ("session_encode(): ", "PHP Request Shutdown: ").
     */
    public static Object encodeSession(PhpHost host, Object vars, java.util.function.Function<Object, Object> live,
            String function) {
        return Serializer.encodeSession(host, vars, live, function);
    }

    /** PS_SERIALIZER_DECODE_FUNC(php): see {@link Unserializer#decodeSession}. */
    public static boolean decodeSession(PhpHost host, byte[] data,
            java.util.function.BiConsumer<byte[], Object> put) {
        return Unserializer.decodeSession(host, data, put);
    }

    /**
     * PS_SERIALIZER_DECODE_FUNC(php_serialize)'s read: the owned value (null for "N;"), or {@link PhpHost#MISSING} for
     * malformed data (no warning).
     */
    public static Object decodeWhole(PhpHost host, byte[] data) {
        return Unserializer.decodeWhole(host, data);
    }

    // ---- helpers both directions share ----

    /** A name as php-src's %s prints it: up to an anonymous class's NUL. */
    static String printed(String name) {
        int nul = name.indexOf('\0');
        return nul < 0 ? name : name.substring(0, nul);
    }

    /** Gives up a hold, chaining a destructor's throw onto pending; returns the throw to raise. */
    static Throwable unheld(PhpHost host, Object value, Throwable pending) {
        return host.unheld(value, pending);
    }

    /** A property-table key (ISO-8859-1 chars of the name's bytes) as bytes. */
    static byte[] keyBytes(String key) {
        return key.getBytes(StandardCharsets.ISO_8859_1);
    }

    /** PG(serialize_precision) as OnSetSerializePrecision took it (ZEND_ATOL of the setting). */
    static int serializePrecision(PhpHost host) {
        String value = host.ini("serialize_precision");
        return (int) atol(value == null ? "" : value);
    }

    /** ZEND_ATOL: strtol in base 10 (leading blanks, a sign, digits up to the first other character). */
    static long atol(String text) {
        int i = 0;
        int n = text.length();
        while (i < n && isBlank(text.charAt(i))) {
            i++;
        }
        boolean negative = false;
        if (i < n && (text.charAt(i) == '+' || text.charAt(i) == '-')) {
            negative = text.charAt(i) == '-';
            i++;
        }
        long value = 0;
        boolean overflow = false;
        for (; i < n && text.charAt(i) >= '0' && text.charAt(i) <= '9'; i++) {
            int digit = text.charAt(i) - '0';
            if (value > (Long.MAX_VALUE - digit) / 10) {
                overflow = true;
            }
            value = value * 10 + digit;
        }
        if (overflow) {
            return negative ? Long.MIN_VALUE : Long.MAX_VALUE;
        }
        return negative ? -value : value;
    }

    static boolean isBlank(int c) {
        return c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == 0x0B || c == '\f';
    }

    /**
     * zend_gcvt(value, serialize_precision, '.', 'E'): the shortest round-trip digits at -1 (zend_dtoa's mode 0),
     * else that many significant digits (mode 2, at least one). INF and NAN are cut to precision characters, as
     * zend_gcvt's snprintf cuts them.
     */
    public static String gcvt(double d, int precision) {
        if (!Double.isFinite(d)) {
            String text = Double.isNaN(d) ? "NAN" : d > 0 ? "INF" : "-INF";
            int limit = precision < 0 ? 17 : precision;
            return text.length() > limit ? text.substring(0, limit) : text;
        }
        if (precision < 0) {
            return PhpFloatFormat.doubleToRepr(d);
        }
        if (precision != 0) {
            return PhpFloatFormat.formatDouble(d, precision);
        }
        // zend_dtoa gives one digit (mode 2 with ndigits 0), which zend_gcvt lays out with ndigit 0: the E style
        // from the units digit up
        String digit;
        int decimalPoint;
        if (d == 0) {
            digit = "0";
            decimalPoint = 1;
        } else {
            BigDecimal rounded = new BigDecimal(Math.abs(d)).round(new MathContext(1, RoundingMode.HALF_EVEN));
            digit = rounded.unscaledValue().toString().substring(0, 1);
            decimalPoint = rounded.precision() - rounded.scale();
        }
        String sign = d < 0 || d == 0 && 1 / d < 0 ? "-" : "";
        if (decimalPoint > 0 || decimalPoint < -3) {
            int exponent = decimalPoint - 1;
            return sign + digit + ".0E" + (exponent < 0 ? "-" : "+") + Math.abs(exponent);
        }
        return sign + "0." + "0".repeat(-decimalPoint) + digit;
    }

    // ---- serialize ----

    /**
     * php_serialize_data: the values that may be met again (objects, and references something else also holds),
     * by identity, with the number serialize gave them, -1 for an object whose Serializable::serialize() returned
     * null; n counts every value written. A reference to an object counts as the object. Each value numbered is
     * held until the data is destroyed, in the order it was met (php-src's var_hash keeps it alive).
     */
    static final class SerializeData {
        /** Made when the first object or shared reference is met. */
        IdentityHashMap<Object, Long> seen;
        ArrayList<Object> held;
        long n;
    }

    /** php_var_serialize_init. */
    private static SerializeData serializeInit(State state) {
        if (state.lock > 0 || state.serializeLevel == 0) {
            SerializeData data = new SerializeData();
            if (state.lock == 0) {
                state.serializeData = data;
                state.serializeLevel = 1;
            }
            return data;
        }
        state.serializeLevel++;
        return state.serializeData;
    }

    /** php_var_serialize_destroy: the call that made the data frees it, the values it held in order. */
    private static Throwable serializeDestroy(PhpHost host, State state, SerializeData data, Throwable pending) {
        if (state.lock == 0) {
            if (--state.serializeLevel > 0) {
                return pending;
            }
            state.serializeData = null;
        }
        if (data.held != null) {
            for (Object value : data.held) {
                pending = unheld(host, value, pending);
            }
            data.held = null;
            data.seen = null;
        }
        return pending;
    }

    /**
     * An array or object being written: its keys and (stored) values, the closing brace pending, and what it holds
     * until then.
     */
    private static final class Frame {
        /** An array walked in place (an array value, held; or what __serialize returned, owned). */
        final Object array;
        int position;
        /** Otherwise the entries: key, value, key, value... (Long or String keys; each value held) */
        final Object[] entries;
        int next;
        /** An incomplete class's object: its first MAGIC_MEMBER property isn't written. */
        boolean skipClassName;
        /** Whether the values nested here can be met through another holder (php-src's in_rcn_array). */
        final boolean inRcn;
        /** array is an array value written as such (its element that is the array itself writes null). */
        final boolean isArray;
        /** The object whose __serialize or __sleep result this is, held; null otherwise. */
        Object object;
        /** __sleep's result, owned until the object is written (given up before the object); null otherwise. */
        Object sleep;
        /** __serialize's result, owned until the object is written (given up after the object); null otherwise. */
        Object result;

        Frame(PhpHost host, Object array, boolean inRcn, boolean isArray) {
            this.array = array;
            this.position = host.first(array);
            this.entries = null;
            this.inRcn = inRcn;
            this.isArray = isArray;
        }

        Frame(Object[] entries, boolean skipClassName, boolean inRcn) {
            this.array = null;
            this.entries = entries;
            this.skipClassName = skipClassName;
            this.inRcn = inRcn;
            this.isArray = false;
        }
    }

    private static final class Serializer {
        final PhpHost host;
        final State state;
        final SerializeData data;
        final ByteSink out = new ByteSink();
        final ArrayDeque<Frame> open = new ArrayDeque<>();
        final int precision;

        Serializer(PhpHost host, State state, SerializeData data) {
            this.host = host;
            this.state = state;
            this.data = data;
            this.precision = serializePrecision(host);
        }

        /**
         * PHP_FUNCTION(serialize): the argument is held as php-src's call frame holds it; after a throw the walk
         * stops, what it holds is given up, and the throw goes on.
         */
        static Object serialize(PhpHost host, Object argument) {
            Object value = host.deref(argument);
            State state = host.state().serialize;
            SerializeData data = serializeInit(state);
            Serializer serializer = new Serializer(host, state, data);
            host.hold(value);
            Throwable pending = null;
            try {
                serializer.run(value);
            } catch (RuntimeException | Error ex) {
                pending = ex;
            }
            pending = serializer.release(pending);
            pending = serializeDestroy(host, state, data, pending);
            pending = unheld(host, value, pending);
            PhpHost.propagate(pending);
            return host.string(serializer.out.toByteArray());
        }

        /** PS_SERIALIZER_ENCODE_FUNC(php): see {@link SerializeCore#encodeSession}. */
        static Object encodeSession(PhpHost host, Object vars, java.util.function.Function<Object, Object> live,
                String function) {
            State state = host.state().serialize;
            SerializeData data = serializeInit(state);
            Serializer serializer = new Serializer(host, state, data);
            boolean failed = false;
            Throwable pending = null;
            try {
                for (int p = host.first(vars); p >= 0; p = host.next(vars, p)) {
                    Object key = host.keyAt(vars, p);
                    if (key instanceof Long index) {
                        host.warning(function + "Skipping numeric key " + index);
                        continue;
                    }
                    Object struc = live.apply(key);
                    if (struc == PhpHost.MISSING) {
                        continue;
                    }
                    byte[] name = key instanceof String text ? keyBytes(text) : host.bytes(key);
                    serializer.out.write(name);
                    if (indexOf(name, (byte) '|') >= 0) {
                        failed = true;
                        host.warning(function + "Failed to write session data. Data contains invalid key \""
                                + cString(new String(name, StandardCharsets.ISO_8859_1)) + "\"");
                        break;
                    }
                    serializer.out.write('|');
                    serializer.run(serializer.unshared(struc));
                }
            } catch (RuntimeException | Error ex) {
                pending = ex;
            }
            pending = serializer.release(pending);
            pending = serializeDestroy(host, state, data, pending);
            PhpHost.propagate(pending);
            return failed ? null : host.string(serializer.out.toByteArray());
        }

        private static int indexOf(byte[] bytes, byte b) {
            for (int i = 0; i < bytes.length; i++) {
                if (bytes[i] == b) {
                    return i;
                }
            }
            return -1;
        }

        /** php_var_serialize_intern of the root, and of everything nested in it. */
        void run(Object root) {
            value(root, false, true);
            while (!open.isEmpty()) {
                Frame frame = open.peek();
                if (frame.array != null) {
                    int position = frame.position;
                    if (position < 0) {
                        close();
                        continue;
                    }
                    frame.position = host.next(frame.array, position);
                    key(host.keyAt(frame.array, position));
                    Object element = unshared(host.rawAt(frame.array, position));
                    if (frame.isArray && element == frame.array) {
                        // the array itself (through a reference only it holds): its own number, then null
                        data.n++;
                        out.ascii("N;");
                    } else {
                        value(element, frame.inRcn, false);
                    }
                } else {
                    Object[] entries = frame.entries;
                    if (frame.next >= entries.length) {
                        close();
                        continue;
                    }
                    Object key = entries[frame.next++];
                    Object element = entries[frame.next++];
                    if (frame.skipClassName && MAGIC_MEMBER.equals(key)) {
                        frame.skipClassName = false;
                        continue;
                    }
                    key(key);
                    value(unshared(element), frame.inRcn, false);
                }
            }
        }

        private void close() {
            out.write('}');
            PhpHost.propagate(release(open.pop(), null));
        }

        /** Gives up what the frames still open hold (a throw ended the walk), innermost first. */
        Throwable release(Throwable pending) {
            while (!open.isEmpty()) {
                pending = release(open.pop(), pending);
            }
            return pending;
        }

        /**
         * Gives up what a frame holds, in php-src's order: a walked array; or the values __sleep chose, __sleep's
         * result, then the object; or the object, then __serialize's result.
         */
        private Throwable release(Frame frame, Throwable pending) {
            if (frame.entries != null) {
                for (int i = 1; i < frame.entries.length; i += 2) {
                    pending = unheld(host, frame.entries[i], pending);
                }
            } else if (frame.object == null) {
                return unheld(host, frame.array, pending);
            }
            if (frame.sleep != null) {
                pending = host.released(frame.sleep, pending);
            }
            if (frame.object != null) {
                pending = unheld(host, frame.object, pending);
            }
            if (frame.result != null) {
                pending = host.released(frame.result, pending);
            }
            return pending;
        }

        /** A reference nothing else holds is written as its value (Z_REFCOUNT_P(data) == 1). */
        private Object unshared(Object element) {
            return host.isReference(element) && !host.isShared(element) ? host.deref(element) : element;
        }

        /**
         * php_add_var_hash: counts the value; an object, or a reference, met before gives its number (0 the first
         * time). An object only one holder counts, outside a shared array and without __serialize or __sleep, can't
         * be met again and isn't numbered (nor held).
         */
        private long number(Object value, boolean inRcn) {
            data.n++;
            boolean isRef = host.isReference(value);
            Object key = value;
            if (isRef) {
                Object referenced = host.deref(value);
                if (host.isObject(referenced)) {
                    key = referenced;
                }
            } else if (!host.isObject(value)) {
                return 0;
            } else if (!inRcn && !host.isShared(value)) {
                Object cls = host.classOf(value);
                // php_add_var_hash: only __serialize and __sleep may raise the refcount (an unshared Serializable
                // object isn't numbered: its serialize() calling serialize($this) writes it whole again, as PHP does)
                if (cls == null || (host.serialFlags(cls) & (CLASS_SERIALIZE | CLASS_SLEEP)) == 0) {
                    return 0;
                }
            }
            if (data.seen == null) {
                data.seen = new IdentityHashMap<>();
                data.held = new ArrayList<>();
            }
            Long seen = data.seen.get(key);
            if (seen != null) {
                // a reference is counted once
                if (isRef && seen != -1) {
                    data.n--;
                }
                return seen;
            }
            data.seen.put(key, data.n);
            host.hold(key);
            data.held.add(key);
            return 0;
        }

        private void key(Object key) {
            if (key instanceof Long index) {
                out.ascii("i:").writeLong(index).write(';');
            } else if (key instanceof String name) {
                string(keyBytes(name));
            } else {
                string(host.bytes(key));
            }
        }

        private void string(byte[] s) {
            out.ascii("s:").writeLong(s.length).ascii(":\"").write(s).ascii("\";");
        }

        private void className(byte[] name) {
            out.ascii("O:").writeLong(name.length).ascii(":\"").write(name).ascii("\":");
        }

        /** Writes a value: scalars at once, an array's or object's header (its elements follow from run). */
        private void value(Object struc, boolean inRcn, boolean isRoot) {
            long already = number(struc, inRcn);
            if (already == -1) {
                // a reference to an object whose serialization failed
                out.ascii("N;");
                return;
            }
            if (already > 0) {
                out.ascii(host.isReference(struc) ? "R:" : "r:").writeLong(already).write(';');
                return;
            }
            Object value = host.deref(struc);
            if (value instanceof Boolean b) {
                out.ascii(b ? "b:1;" : "b:0;");
            } else if (value == null || host.isNull(value)) {
                out.ascii("N;");
            } else if (value instanceof Long l) {
                out.ascii("i:").writeLong(l).write(';');
            } else if (value instanceof Double d) {
                out.ascii("d:").ascii(gcvt(d, precision)).write(';');
            } else if (host.isString(value)) {
                string(host.bytes(value));
            } else if (host.isArray(value)) {
                out.ascii("a:").writeLong(host.size(value)).ascii(":{");
                boolean nested = !isRoot && (inRcn || host.isShared(value));
                host.hold(value);
                open.push(new Frame(host, value, nested, true));
            } else if (host.isObject(value)) {
                object(value);
            } else {
                // a resource
                out.ascii("i:0;");
            }
        }

        private void object(Object object) {
            Object cls = host.classOf(object);
            int flags = cls == null ? CLASS_NOT_SERIALIZABLE : host.serialFlags(cls);
            String name = cls == null ? host.className(object) : host.classNameOf(cls);
            if ((flags & CLASS_NOT_SERIALIZABLE) != 0) {
                throw host.error("Exception", "Serialization of '" + printed(name) + "' is not allowed");
            }
            if ((flags & CLASS_ENUM) != 0) {
                // E:len:"Class:Case";
                byte[] text = concat((printed(name) + ":").getBytes(StandardCharsets.UTF_8),
                        host.bytes(host.deref(property(host.serialProperties(object), "name"))));
                out.ascii("E:").writeLong(text.length).ascii(":\"").write(text).ascii("\";");
                return;
            }
            if ((flags & CLASS_SERIALIZE) != 0) {
                magicSerialize(object, name);
                return;
            }
            if ((flags & CLASS_SERIALIZABLE) != 0) {
                custom(object, name);
                return;
            }
            boolean incomplete = (flags & CLASS_INCOMPLETE) != 0;
            if (!incomplete && (flags & CLASS_SLEEP) != 0) {
                sleep(object, name);
                return;
            }
            Object[] entries = writeClassName(object, name, incomplete, null);
            long count = entries.length / 2;
            if (count > 0 && incomplete) {
                count--;
            }
            out.writeLong(count).ascii(":{");
            open.push(new Frame(heldEntries(entries), incomplete, false));
        }

        /**
         * __serialize(): its array's entries written under the object's class name; the object is held while they
         * are, and the array (owned) is given up after it.
         */
        private void magicSerialize(Object object, String name) {
            host.hold(object);
            Object result;
            try {
                result = callLocked(object, "__serialize");
            } catch (RuntimeException | Error ex) {
                PhpHost.propagate(unheld(host, object, ex));
                throw ex;
            }
            Object array = host.deref(result);
            if (!host.isArray(array)) {
                Throwable pending = host.released(result, null);
                pending = unheld(host, object, pending == null
                        ? host.error("TypeError", printed(name) + "::__serialize() must return an array") : pending);
                PhpHost.propagate(pending);
            }
            writeClassName(object, name, false, new Object[0]);
            out.writeLong(host.size(array)).ascii(":{");
            Frame frame = new Frame(host, array, host.isShared(array), false);
            frame.object = object;
            frame.result = result;
            open.push(frame);
        }

        /**
         * The Serializable interface (zend_user_serialize): "C:len:"Class":datalen:{data}" with what serialize()
         * returns; null writes null, and the object's later occurrences are null too.
         */
        private void custom(Object object, String name) {
            Object result = host.callMagic(object, "serialize");
            Object payload = host.deref(result);
            byte[] bytes = host.isString(payload) ? host.bytes(payload).clone() : null;
            boolean isNull = payload == null || host.isNull(payload);
            PhpHost.propagate(host.released(result, null));
            if (bytes != null) {
                byte[] className = name.getBytes(StandardCharsets.UTF_8);
                out.ascii("C:").writeLong(className.length).ascii(":\"").write(className).ascii("\":");
                out.writeLong(bytes.length).ascii(":{").write(bytes).write('}');
                return;
            }
            if (data.seen != null && data.seen.containsKey(object)) {
                data.seen.put(object, -1L);
            }
            if (!isNull) {
                throw host.error("Exception", printed(name) + "::serialize() must return a string or NULL");
            }
            out.ascii("N;");
        }

        /**
         * __sleep(): the properties it names, each found under its name, then mangled as the object's class's
         * private property, then as a protected one (php_var_serialize_get_sleep_props), written as the object's;
         * a result that isn't an array warns and writes null.
         */
        private void sleep(Object object, String name) {
            host.hold(object);
            Object result;
            try {
                result = callLocked(object, "__sleep");
            } catch (RuntimeException | Error ex) {
                PhpHost.propagate(unheld(host, object, ex));
                throw ex;
            }
            Object names = host.deref(result);
            if (!host.isArray(names)) {
                Throwable pending = host.released(result, null);
                if (pending == null) {
                    try {
                        host.warning("serialize(): " + printed(name) + "::__sleep() should return an array only "
                                + "containing the names of instance-variables to serialize");
                        out.ascii("N;");
                    } catch (RuntimeException | Error ex) {
                        pending = ex;
                    }
                }
                PhpHost.propagate(unheld(host, object, pending));
                return;
            }
            Frame frame = new Frame(new Object[0], false, false);
            frame.object = object;
            frame.sleep = result;
            Object[] entries;
            try {
                entries = sleepProperties(object, name, names);
            } catch (RuntimeException | Error ex) {
                PhpHost.propagate(release(frame, ex));
                throw ex;
            }
            writeClassName(object, name, false, entries);
            out.writeLong(entries.length / 2).ascii(":{");
            Frame written = new Frame(entries, false, false);
            written.object = object;
            written.sleep = result;
            open.push(written);
        }

        /**
         * php_var_serialize_get_sleep_props: key, value (held)... of the properties __sleep named; a name that
         * isn't a string warns and converts (__toString may run: what is chosen so far stays held).
         */
        private Object[] sleepProperties(Object object, String className, Object names) {
            Object[] table = host.serialProperties(object);
            Map<String, Object> properties = new LinkedHashMap<>();
            for (int i = 0; i < table.length; i += 2) {
                // a host's null may be Java null: containsKey, not putIfAbsent, keeps the first of a name
                if (!properties.containsKey((String) table[i])) {
                    properties.put((String) table[i], table[i + 1]);
                }
            }
            Map<String, Object> chosen = new LinkedHashMap<>();
            String privatePrefix = "\0" + new String(className.getBytes(StandardCharsets.UTF_8),
                    StandardCharsets.ISO_8859_1) + "\0";
            String message = "serialize(): " + printed(className) + "::__sleep() should return an array only "
                    + "containing the names of instance-variables to serialize";
            host.hold(names);
            Throwable pending = null;
            try {
                for (int p = host.first(names); p >= 0; p = host.next(names, p)) {
                    Object nameValue = host.valueAt(names, p);
                    if (!host.isString(nameValue)) {
                        host.warning(message);
                    }
                    String name = new String(host.toBytes(nameValue), StandardCharsets.ISO_8859_1);
                    if (addSleepProperty(object, chosen, properties, name, name)
                            || addSleepProperty(object, chosen, properties, privatePrefix + name, name)
                            || addSleepProperty(object, chosen, properties, "\0*\0" + name, name)) {
                        continue;
                    }
                    host.warning("serialize(): \"" + cString(name) + "\" returned as member variable from "
                            + "__sleep() but does not exist");
                }
            } catch (RuntimeException | Error ex) {
                pending = ex;
            }
            Object[] entries = new Object[chosen.size() * 2];
            int i = 0;
            for (Map.Entry<String, Object> entry : chosen.entrySet()) {
                entries[i++] = entry.getKey();
                entries[i++] = entry.getValue();
            }
            if (pending != null) {
                for (int j = 1; j < entries.length; j += 2) {
                    pending = unheld(host, entries[j], pending);
                }
            }
            PhpHost.propagate(unheld(host, names, pending));
            return entries;
        }

        /**
         * php_var_serialize_try_add_sleep_prop: false if the object has no such property; an uninitialized typed
         * one is skipped; one named twice warns. A value chosen is held.
         */
        private boolean addSleepProperty(Object object, Map<String, Object> chosen, Map<String, Object> properties,
                                         String key, String name) {
            if (!properties.containsKey(key)) {
                int slot = host.propertySlot(object, key);
                return (slot & SLOT_DECLARED) != 0 && (slot & SLOT_DEFINED) == 0 && (slot & SLOT_TYPED) != 0;
            }
            if (chosen.containsKey(key)) {
                host.warning("serialize(): \"" + cString(name) + "\" is returned from __sleep() multiple times");
                return true;
            }
            Object value = properties.get(key);
            host.hold(value);
            chosen.put(key, value);
            return true;
        }

        /** A magic method, called with serialize locked: a serialize() it calls numbers its values apart. */
        private Object callLocked(Object object, String method) {
            state.lock++;
            try {
                return host.callMagic(object, method);
            } finally {
                state.lock--;
            }
        }

        /**
         * The entries of an object's properties, each value held for the walk (as the property table php-src walks
         * keeps them): a reference only the property holds is its value already, as the walk would read it.
         */
        private Object[] heldEntries(Object[] entries) {
            for (int i = 1; i < entries.length; i += 2) {
                Object value = unshared(entries[i]);
                entries[i] = value;
                host.hold(value);
            }
            return entries;
        }

        /**
         * php_var_serialize_class_name: "O:len:"Class":"; an incomplete class's object is written under the name
         * it was read with. Returns the object's property table (the entries given, when there are).
         */
        private Object[] writeClassName(Object object, String name, boolean incomplete, Object[] entries) {
            Object[] table = entries != null ? entries : host.serialProperties(object);
            if (incomplete) {
                // php_lookup_class_name: a string property (a reference to one isn't)
                Object magic = property(table, MAGIC_MEMBER);
                className(magic != null && host.isString(magic) ? host.bytes(magic)
                        : INCOMPLETE_CLASS.getBytes(StandardCharsets.US_ASCII));
            } else {
                className(name.getBytes(StandardCharsets.UTF_8));
            }
            return table;
        }
    }

    /** A property's value in a property table (key, value...), or null. */
    static Object property(Object[] table, String key) {
        for (int i = 0; i < table.length; i += 2) {
            if (key.equals(table[i])) {
                return table[i + 1];
            }
        }
        return null;
    }

    private static byte[] concat(byte[] a, byte[] b) {
        byte[] result = java.util.Arrays.copyOf(a, a.length + b.length);
        System.arraycopy(b, 0, result, a.length, b.length);
        return result;
    }

    /** A property-table key as %s prints it in a message: its bytes up to the first NUL, as UTF-8 text. */
    static String cString(String key) {
        int nul = key.indexOf('\0');
        String bytes = nul < 0 ? key : key.substring(0, nul);
        return new String(bytes.getBytes(StandardCharsets.ISO_8859_1), StandardCharsets.UTF_8);
    }
}
