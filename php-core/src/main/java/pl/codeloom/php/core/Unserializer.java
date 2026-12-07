package pl.codeloom.php.core;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiConsumer;

import static pl.codeloom.php.core.SerializeCore.CLASS_ALLOWS_DYNAMIC;
import static pl.codeloom.php.core.SerializeCore.CLASS_ENUM;
import static pl.codeloom.php.core.SerializeCore.CLASS_FORBIDS_DYNAMIC;
import static pl.codeloom.php.core.SerializeCore.CLASS_INCOMPLETE;
import static pl.codeloom.php.core.SerializeCore.CLASS_NOT_SERIALIZABLE;
import static pl.codeloom.php.core.SerializeCore.CLASS_SERIALIZABLE;
import static pl.codeloom.php.core.SerializeCore.CLASS_UNSERIALIZE;
import static pl.codeloom.php.core.SerializeCore.CLASS_WAKEUP;
import static pl.codeloom.php.core.SerializeCore.MAGIC_MEMBER;
import static pl.codeloom.php.core.SerializeCore.SLOT_DECLARED;
import static pl.codeloom.php.core.SerializeCore.State;
import static pl.codeloom.php.core.SerializeCore.cString;
import static pl.codeloom.php.core.SerializeCore.printed;

/**
 * unserialize(): php-src's php_unserialize_with_options and var_unserializer.re (its scanner and
 * php_var_unserialize_internal). Each rule leaves p where php-src's leaves *p, which the "Error at offset" warning
 * reports; bytes past the input read as the NUL php-src's strings end with. What it reads into goes straight into
 * the slots (an array's element, an object's property, the call's {@link Root}) php-src fills, so references
 * ({@code R:}) alias them and back-references ({@code r:}) reach the object in them.
 */
final class Unserializer {
    /** HT_MAX_SIZE (64-bit): no array or object holds more elements. */
    private static final long HT_MAX_SIZE = 0x40000000L;

    /** var_dtor_hash flags: the entry's __wakeup() is due; its __unserialize() with the next entry's data is due. */
    private static final int WAKEUP = 1;
    private static final int UNSERIALIZE = 2;

    /**
     * php_unserialize_data. The slots values were read into, in order (var_push), which R:n and r:n name: a
     * container (an array, an object, or a call's {@link Root}) and the key in it (an array key, a property-table
     * key); a failed unserialize() forbids its slots (container null) to the calls sharing the data. The dtor
     * entries (var_dtor_hash) are owned until the data is destroyed: values a duplicate key replaced, the objects
     * whose __wakeup() or __unserialize() (with its data, the next entry) is due, a nested call's result.
     */
    static final class Data {
        Object[] containers = new Object[16];
        Object[] keys = new Object[16];
        int used;
        final ArrayList<Object> dtor = new ArrayList<>();
        int[] dtorFlags = new int[8];
        /** allowed_classes: null for all, else the allowed names in lower case. */
        Set<String> allowedClasses;
        long maxDepth;
        long curDepth;

        void push(Object container, Object key) {
            if (used == containers.length) {
                containers = Arrays.copyOf(containers, used * 2);
                keys = Arrays.copyOf(keys, used * 2);
            }
            containers[used] = container;
            keys[used++] = key;
        }

        /** php_var_unserialize's failure: the slots from first on can't be referred to any more. */
        void forbid(int first) {
            Arrays.fill(containers, first, used, null);
        }

        /** var_tmp_var: an owned value freed (or called) when the data is destroyed. */
        void dtor(Object owned, int flag) {
            int index = dtor.size();
            if (index == dtorFlags.length) {
                dtorFlags = Arrays.copyOf(dtorFlags, index * 2);
            }
            dtorFlags[index] = flag;
            dtor.add(owned);
        }
    }

    /** The slot a call's value is read into (its return_value; a nested call's is a dtor entry). Owns its value. */
    static final class Root {
        Object value;
    }

    private Unserializer() {
    }

    /** php_var_unserialize_init. */
    private static Data init(PhpHost host, State state) {
        if (state.lock > 0 || state.unserializeLevel == 0) {
            Data data = new Data();
            data.maxDepth = maxDepthSetting(host);
            if (state.lock == 0) {
                state.unserializeData = data;
                state.unserializeLevel = 1;
            }
            return data;
        }
        state.unserializeLevel++;
        return state.unserializeData;
    }

    /** php_var_unserialize_destroy: the call that made the data destroys it. */
    private static Throwable destroy(PhpHost host, State state, Data data, Throwable pending) {
        if (state.lock == 0) {
            if (--state.unserializeLevel > 0) {
                return pending;
            }
            state.unserializeData = null;
        }
        return varDestroy(host, state, data, pending);
    }

    /**
     * var_destroy: the delayed __wakeup() and __unserialize() calls in order, each entry freed after its turn. Once
     * a call fails (or an exception is under way, when zend_call_function calls nothing) no further one is made,
     * and the objects that miss theirs won't run their destructors.
     */
    private static Throwable varDestroy(PhpHost host, State state, Data data, Throwable pending) {
        ArrayList<Object> dtor = data.dtor;
        boolean failed = pending != null;
        for (int i = 0; i < dtor.size(); i++) {
            Object entry = dtor.get(i);
            int flag = data.dtorFlags[i];
            if (flag == WAKEUP || flag == UNSERIALIZE) {
                if (!failed) {
                    state.lock++;
                    try {
                        Object result = flag == WAKEUP ? host.callMagic(entry, "__wakeup")
                                : host.callMagic(entry, "__unserialize", dtor.get(i + 1));
                        pending = host.released(result, pending);
                    } catch (RuntimeException | Error ex) {
                        pending = ex;
                    } finally {
                        state.lock--;
                    }
                    if (pending != null) {
                        failed = true;
                        host.suppressDestructor(entry);
                    }
                } else {
                    host.suppressDestructor(entry);
                }
            }
            dtor.set(i, null);
            pending = free(host, entry, pending);
        }
        dtor.clear();
        return pending;
    }

    /** Frees an owned dtor entry (a nested call's root: its value). */
    private static Throwable free(PhpHost host, Object entry, Throwable pending) {
        if (entry instanceof Root root) {
            Object value = root.value;
            root.value = null;
            return host.isReference(value) ? host.unheld(value, pending) : host.released(value, pending);
        }
        return host.released(entry, pending);
    }

    /**
     * php_unserialize_with_options: false for empty data, and for malformed data with a warning saying where; data
     * after the value only warns. The options apply to this call (a nested call without them keeps the outer
     * call's allowed_classes). A failed call frees what it read (an outermost call at once, a nested one with its
     * data) and its objects that missed __wakeup() or __unserialize() won't run their destructors.
     */
    static Object unserialize(PhpHost host, byte[] buf, Object options) {
        if (buf.length == 0) {
            return Boolean.FALSE;
        }
        State state = host.state().serialize;
        Data data = init(host, state);
        Set<String> previousAllowed = data.allowedClasses;
        long previousMaxDepth = data.maxDepth;
        long previousCurDepth = data.curDepth;
        boolean nested = state.unserializeLevel > 1;
        Root root = new Root();
        boolean read = false;
        Throwable pending = null;
        try {
            if (options != null) {
                applyOptions(host, data, options);
            }
            if (nested) {
                // a nested call reads into a dtor entry, freed with the outer call's data
                data.dtor(root, 0);
            }
            int first = data.used;
            Reader reader = new Reader(host, state, data, buf);
            try {
                read = reader.read(root);
            } catch (RuntimeException | Error ex) {
                pending = ex;
            }
            if (!read) {
                data.forbid(first);
                reader.unwind();
                if (pending == null && !host.exceptionPending()) {
                    host.warning("unserialize(): Error at offset " + reader.p + " of " + buf.length + " bytes");
                }
            } else if (reader.p < buf.length) {
                host.warning("unserialize(): Extra data starting at offset " + reader.p + " of " + buf.length
                        + " bytes");
            }
        } catch (RuntimeException | Error ex) {
            pending = ex;
        }
        data.allowedClasses = previousAllowed;
        data.maxDepth = previousMaxDepth;
        data.curDepth = previousCurDepth;
        Object result = Boolean.FALSE;
        if (!read && !nested) {
            // an outermost call frees what it read before its data (zval_ptr_dtor(return_value))
            pending = free(host, root, pending);
        } else if (read && nested) {
            // ZVAL_COPY of the tmp var: a reference stays one until the unwrap after the delayed calls
            result = host.retained(root.value);
        }
        pending = destroy(host, state, data, pending);
        if (read && nested && host.isReference(result)) {
            // a locked call (an autoloader's) owns fresh data: its __wakeup() may assign the reference first
            Object reference = result;
            result = host.retained(host.deref(reference));
            pending = host.released(reference, pending);
        } else if (read && !nested) {
            // the value, as a value (zend_unwrap_reference, after the delayed calls)
            Object value = root.value;
            root.value = null;
            if (host.isReference(value)) {
                result = host.retained(host.deref(value));
                pending = host.unheld(value, pending);
            } else {
                result = value;
            }
        }
        if (pending != null) {
            PhpHost.propagate(host.released(result, pending));
        }
        return result;
    }

    /**
     * PS_SERIALIZER_DECODE_FUNC(php): name|value pairs read with one numbering of values (php_var_unserialize into a
     * var_tmp_var each, no warning for malformed data). php_session_normalize_vars hands each value read (owned, a
     * reference when R: made it one) to put under its name, in the order the names first appear (a name met again
     * replaces its value and keeps its place, as zend_hash_update), before the delayed __wakeup() and __unserialize()
     * calls. Returns false when a name has no '|' or a value is malformed (the pairs before it are put).
     */
    static boolean decodeSession(PhpHost host, byte[] buf, BiConsumer<byte[], Object> put) {
        State state = host.state().serialize;
        Data data = init(host, state);
        LinkedHashMap<String, Root> vars = new LinkedHashMap<>();
        boolean ok = true;
        Throwable pending = null;
        try {
            int p = 0;
            while (p < buf.length) {
                int q = p;
                while (buf[q] != '|') {
                    if (++q >= buf.length) {
                        ok = false;
                        break;
                    }
                }
                if (!ok) {
                    break;
                }
                String name = new String(buf, p, q - p, StandardCharsets.ISO_8859_1);
                Root root = new Root();
                data.dtor(root, 0);
                int first = data.used;
                Reader reader = new Reader(host, state, data, buf);
                reader.p = q + 1;
                boolean read = false;
                try {
                    read = reader.read(root);
                } catch (RuntimeException | Error ex) {
                    pending = ex;
                }
                if (!read) {
                    data.forbid(first);
                    reader.unwind();
                    ok = false;
                    break;
                }
                vars.put(name, root);
                p = reader.p;
            }
        } catch (RuntimeException | Error ex) {
            pending = ex;
        }
        for (Map.Entry<String, Root> var : vars.entrySet()) {
            Root root = var.getValue();
            Object value = root.value;
            root.value = null;
            try {
                put.accept(var.getKey().getBytes(StandardCharsets.ISO_8859_1), value);
            } catch (RuntimeException | Error ex) {
                pending = host.chained(ex, pending);
            }
        }
        pending = destroy(host, state, data, pending);
        PhpHost.propagate(pending);
        return ok;
    }

    /**
     * PS_SERIALIZER_DECODE_FUNC(php_serialize)'s php_var_unserialize: the value (owned; null for "N;") or
     * {@link PhpHost#MISSING} when the data is malformed, without unserialize()'s warnings.
     */
    static Object decodeWhole(PhpHost host, byte[] buf) {
        State state = host.state().serialize;
        Data data = init(host, state);
        Root root = new Root();
        boolean read = false;
        Throwable pending = null;
        boolean nested = state.unserializeLevel > 1;
        try {
            if (nested) {
                data.dtor(root, 0);
            }
            int first = data.used;
            Reader reader = new Reader(host, state, data, buf);
            try {
                read = reader.read(root);
            } catch (RuntimeException | Error ex) {
                pending = ex;
            }
            if (!read) {
                data.forbid(first);
                reader.unwind();
            }
        } catch (RuntimeException | Error ex) {
            pending = ex;
        }
        Object result = null;
        if (!read && !nested) {
            pending = free(host, root, pending);
        } else if (read && nested) {
            result = host.retained(root.value);
        }
        pending = destroy(host, state, data, pending);
        if (read && nested && host.isReference(result)) {
            Object reference = result;
            result = host.retained(host.deref(reference));
            pending = host.released(reference, pending);
        } else if (read && !nested) {
            Object value = root.value;
            root.value = null;
            if (host.isReference(value)) {
                result = host.retained(host.deref(value));
                pending = host.unheld(value, pending);
            } else {
                result = value;
            }
        }
        if (pending != null) {
            PhpHost.propagate(host.released(result, pending));
        }
        return read ? result : PhpHost.MISSING;
    }

    /** The allowed_classes and max_depth options, checked as php_unserialize_with_options checks them. */
    private static void applyOptions(PhpHost host, Data data, Object options) {
        Object classes = host.get(options, host.string("allowed_classes".getBytes(StandardCharsets.US_ASCII)));
        boolean present = classes != PhpHost.MISSING;
        if (present && !host.isArray(classes) && !(classes instanceof Boolean)) {
            throw host.error("TypeError", "unserialize(): Option \"allowed_classes\" must be of type array|bool, "
                    + CoreArgs.valueName(host, classes) + " given");
        }
        Set<String> allowed = null;
        if (present && (host.isArray(classes) || Boolean.FALSE.equals(classes))) {
            allowed = new HashSet<>();
        }
        if (present && host.isArray(classes)) {
            // held while an entry's __toString() runs: clearing the option's variable frees nothing under the walk
            host.hold(classes);
            Throwable pending = null;
            try {
                for (int p = host.first(classes); p >= 0; p = host.next(classes, p)) {
                    Object entry = host.valueAt(classes, p);
                    if (!host.isString(entry) && !host.isObject(entry)) {
                        throw host.error("TypeError", "unserialize(): Option \"allowed_classes\" must be an array "
                                + "of class names, " + CoreArgs.valueName(host, entry) + " given");
                    }
                    byte[] name = host.isString(entry) ? host.bytes(entry) : host.toBytes(entry);
                    if (!isValidClassName(name, 0, name.length)) {
                        throw host.error("ValueError", "unserialize(): Option \"allowed_classes\" must be an array "
                                + "of class names, \"" + cText(name) + "\" given");
                    }
                    allowed.add(lowerKey(name, 0, name.length));
                }
            } catch (RuntimeException | Error ex) {
                pending = ex;
            }
            PhpHost.propagate(host.unheld(classes, pending));
        }
        data.allowedClasses = allowed;
        Object depth = host.get(options, host.string("max_depth".getBytes(StandardCharsets.US_ASCII)));
        if (depth != PhpHost.MISSING) {
            if (!(depth instanceof Long maxDepth)) {
                throw host.error("TypeError", "unserialize(): Option \"max_depth\" must be of type int, "
                        + CoreArgs.valueName(host, depth) + " given");
            }
            if (maxDepth < 0) {
                throw host.error("ValueError", "unserialize(): Option \"max_depth\" must be greater than or equal "
                        + "to 0");
            }
            data.maxDepth = maxDepth;
            // a nested call with its own max_depth counts from zero
            data.curDepth = 0;
        }
    }

    /** BG(unserialize_max_depth): OnUpdateLong's zend_ini_parse_quantity of the setting (its value, not its warning). */
    private static long maxDepthSetting(PhpHost host) {
        String value = host.ini("unserialize_max_depth");
        return IniQuantity.parse(value == null ? "" : value);
    }

    /** zend_is_valid_class_name: 0-9 a-z A-Z _ \ and the bytes 0x80-0xff. */
    static boolean isValidClassName(byte[] s, int from, int to) {
        for (int i = from; i < to; i++) {
            int c = s[i] & 0xFF;
            if (!(c >= '0' && c <= '9' || c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c == '_' || c == '\\'
                    || c >= 0x80)) {
                return false;
            }
        }
        return true;
    }

    /** zend_string_tolower of the bytes, as ISO-8859-1 chars. */
    private static String lowerKey(byte[] s, int from, int to) {
        char[] chars = new char[to - from];
        for (int i = from; i < to; i++) {
            int c = s[i] & 0xFF;
            chars[i - from] = (char) (c >= 'A' && c <= 'Z' ? c + 32 : c);
        }
        return new String(chars);
    }

    /** Bytes as %s prints them in a message: up to the first NUL, as UTF-8 text. */
    private static String cText(byte[] s) {
        int length = 0;
        while (length < s.length && s[length] != 0) {
            length++;
        }
        return new String(s, 0, length, StandardCharsets.UTF_8);
    }

    /** An array or object being read: its elements come as key, value, key, value... */
    private static final class Container {
        static final int ARRAY = 0;
        /** An object's properties (process_nested_object_data). */
        static final int OBJECT = 1;
        /** The data array of an object with __unserialize(), owned until the object is read. */
        static final int DATA = 2;

        final int kind;
        final Object array;
        final Object object;
        final Object cls;
        /** OBJECT: the class has __wakeup(), called once the outermost call is done. */
        final boolean wakeup;
        /** The elements still to read. */
        long elements;
        /** A value was just read into this container: the next element must follow a ';' or '}'. */
        boolean check;

        Container(int kind, Object array, Object object, Object cls, boolean wakeup, long elements) {
            this.kind = kind;
            this.array = array;
            this.object = object;
            this.cls = cls;
            this.wakeup = wakeup;
            this.elements = elements;
        }
    }

    /** var_unserializer.re's scanner and php_var_unserialize_internal over one call's bytes. */
    static final class Reader {
        static final int FAIL = 0;
        static final int OK = 1;
        /** The value is an array or object whose elements follow: a Container was opened for them. */
        static final int OPENED = 2;
        /** What a key that didn't parse reads as. */
        static final Object NO_KEY = new Object();

        final PhpHost host;
        final State state;
        final Data data;
        final byte[] s;
        final int max;
        int p;
        final ArrayDeque<Container> frames = new ArrayDeque<>();

        Reader(PhpHost host, State state, Data data, byte[] s) {
            this.host = host;
            this.state = state;
            this.data = data;
            this.s = s;
            this.max = s.length;
        }

        private int at(int i) {
            return i >= 0 && i < max ? s[i] & 0xFF : 0;
        }

        /** php_var_unserialize: the value at p into root, with everything nested in it; false if malformed. */
        boolean read(Root root) {
            int result = value(root, null);
            while (result != FAIL) {
                Container top = frames.peek();
                if (top == null) {
                    return true;
                }
                if (top.check) {
                    top.check = false;
                    if (top.elements > 0 && at(p - 1) != ';' && at(p - 1) != '}') {
                        p--;
                        return false;
                    }
                }
                if (top.elements == 0) {
                    // process_nested_*_data is done, then finish_nested_data
                    data.curDepth--;
                    if (!finishNested()) {
                        return false;
                    }
                    frames.pop();
                    if (top.kind == Container.DATA) {
                        data.dtor(host.retained(top.object), UNSERIALIZE);
                        data.dtor(top.array, 0);
                    } else if (top.wakeup) {
                        data.dtor(host.retained(top.object), WAKEUP);
                    }
                    Container parent = frames.peek();
                    if (parent != null) {
                        parent.check = true;
                    }
                    continue;
                }
                top.elements--;
                result = element(top);
                if (result == OK) {
                    top.check = true;
                }
            }
            return false;
        }

        /**
         * The containers still open when the call failed, innermost first, as php-src's object_common gives them
         * up: an object with __unserialize() won't run its destructor and its data goes to the dtor entries; one
         * with __wakeup() won't run its destructor either.
         */
        void unwind() {
            for (Iterator<Container> it = frames.iterator(); it.hasNext();) {
                Container frame = it.next();
                if (frame.kind == Container.DATA) {
                    host.suppressDestructor(frame.object);
                    data.dtor(frame.array, 0);
                } else if (frame.wakeup) {
                    host.suppressDestructor(frame.object);
                }
            }
            frames.clear();
        }

        private boolean finishNested() {
            if (p >= max || s[p] != '}') {
                return false;
            }
            p++;
            return true;
        }

        /** process_nested_*_data's start: the depth limit. */
        private boolean enterDepth() {
            if (data.maxDepth > 0 && data.curDepth >= data.maxDepth) {
                host.warning("unserialize(): Maximum depth of " + data.maxDepth + " exceeded. The depth limit can be "
                        + "changed using the max_depth unserialize() option or the unserialize_max_depth ini setting");
                return false;
            }
            data.curDepth++;
            return true;
        }

        /** One element of the container: its key, then its value into the slot the key names. */
        private int element(Container frame) {
            Object key = key();
            if (key == NO_KEY) {
                return FAIL;
            }
            if (frame.kind != Container.OBJECT) {
                // ZEND_HANDLE_NUMERIC: "5" is the element 5, the same slot
                return value(frame.array, key instanceof Long ? key : numericKey(key));
            }
            String name = key instanceof Long index ? Long.toString(index)
                    : new String(host.bytes(key), StandardCharsets.ISO_8859_1);
            String property = propertyKey(frame, name);
            return property == null ? FAIL : value(frame.object, property);
        }

        /** _zend_handle_numeric_str_ex: a string key that is a canonical decimal integer as that Long, else itself. */
        private Object numericKey(Object key) {
            byte[] b = host.bytes(key);
            int n = b.length;
            if (n == 0 || n > 20) {
                return key;
            }
            int i = b[0] == '-' ? 1 : 0;
            if (i == n || b[i] < '0' || b[i] > '9' || b[i] == '0' && (n - i > 1 || i == 1)) {
                return key;
            }
            long value = 0;
            for (int j = i; j < n; j++) {
                int digit = b[j] - '0';
                if (digit < 0 || digit > 9) {
                    return key;
                }
                if (value > (Long.MAX_VALUE - digit) / 10) {
                    // only "-9223372036854775808" goes past the positive range
                    return i == 1 && j == n - 1 && value == 922337203685477580L && digit == 8 ? Long.MIN_VALUE : key;
                }
                value = value * 10 + digit;
            }
            return i == 1 ? -value : value;
        }

        // ---- object properties ----

        /**
         * process_nested_object_data's slot for a serialized key: the object's own (declared, or an existing dynamic
         * one), else the declared property is_property_visibility_changed renames it to, else a new dynamic property
         * (php-src's Error for a class that forbids them, the deprecation for one that doesn't allow them); null
         * when the key can't be used (a broken mangled name, a virtual property).
         */
        private String propertyKey(Container frame, String key) {
            int slot = host.propertySlot(frame.object, key);
            if ((slot & SLOT_DECLARED) != 0) {
                return key;
            }
            String renamed = visibilityChanged(frame.cls, key);
            if (renamed == null) {
                return null;
            }
            if (renamed != key || slot != 0) {
                // a declared property under another visibility, or an existing dynamic property overridden
                return renamed;
            }
            int flags = host.serialFlags(frame.cls);
            String className = printed(host.classNameOf(frame.cls));
            if ((flags & CLASS_FORBIDS_DYNAMIC) != 0) {
                throw host.error("Error", "Cannot create dynamic property " + className + "::$"
                        + cString(unmangled(key)));
            }
            if ((flags & CLASS_ALLOWS_DYNAMIC) == 0) {
                host.deprecated("Creation of dynamic property " + className + "::$" + cString(unmangled(key))
                        + " is deprecated");
            }
            return key;
        }

        /**
         * is_property_visibility_changed: the key itself when the class declares no property it names, else the
         * declared property's key (the same String when it is the key); null (with php-src's notice or warning)
         * for a broken mangled name or a virtual property.
         */
        private String visibilityChanged(Object cls, String key) {
            if (!host.declaresProperties(cls)) {
                return key;
            }
            String className = null;
            String property = key;
            if (!key.isEmpty() && key.charAt(0) == '\0') {
                int length = key.length();
                if (length < 3 || key.charAt(1) == '\0') {
                    host.notice("Illegal member variable name");
                    return null;
                }
                int classLength = strnlen(key, 1, length - 2);
                if (classLength >= length - 2 || key.charAt(classLength + 1) != '\0') {
                    host.notice("Corrupt member variable name");
                    return null;
                }
                className = key.substring(1, 1 + classLength);
                int anonymousLength = strnlen(key, classLength + 2, length - classLength - 2);
                if (classLength + anonymousLength + 2 != length) {
                    classLength += anonymousLength + 1;
                }
                property = key.substring(classLength + 2);
            }
            String declared = null;
            if (className == null || className.equals("*") || asciiEqualsIgnoreCase(className,
                    new String(printed(host.classNameOf(cls)).getBytes(StandardCharsets.UTF_8),
                            StandardCharsets.ISO_8859_1))) {
                declared = host.declaredKey(cls, property);
            }
            if (declared == null) {
                return key;
            }
            String owner = host.virtualProperty(cls, property);
            if (owner != null) {
                host.warning("unserialize(): Cannot unserialize value for virtual property " + printed(owner) + "::$"
                        + cString(key));
                return null;
            }
            return declared.equals(key) ? key : declared;
        }

        /** zend_get_unmangled_property_name: a mangled key's property name (a broken one notices, and is the key). */
        private String unmangled(String key) {
            if (key.isEmpty() || key.charAt(0) != '\0') {
                return key;
            }
            int length = key.length();
            if (length < 3 || key.charAt(1) == '\0') {
                host.notice("Illegal member variable name");
                return key;
            }
            int classLength = strnlen(key, 1, length - 2);
            if (classLength >= length - 2 || key.charAt(classLength + 1) != '\0') {
                host.notice("Corrupt member variable name");
                return key;
            }
            int anonymousLength = strnlen(key, classLength + 2, length - classLength - 2);
            if (classLength + anonymousLength + 2 != length) {
                classLength += anonymousLength + 1;
            }
            return key.substring(classLength + 2);
        }

        /** strcasecmp's equality: ASCII letters in either case. */
        private static boolean asciiEqualsIgnoreCase(String a, String b) {
            if (a.length() != b.length()) {
                return false;
            }
            for (int i = 0; i < a.length(); i++) {
                char x = a.charAt(i);
                char y = b.charAt(i);
                int lowerX = x >= 'A' && x <= 'Z' ? x + 32 : x;
                int lowerY = y >= 'A' && y <= 'Z' ? y + 32 : y;
                if (lowerX != lowerY) {
                    return false;
                }
            }
            return true;
        }

        /** strnlen(key + from, limit): the chars before a NUL, at most limit. */
        private static int strnlen(String key, int from, int limit) {
            int n = 0;
            while (n < limit && from + n < key.length() && key.charAt(from + n) != '\0') {
                n++;
            }
            return n;
        }

        // ---- slots ----

        /**
         * Stores a value into a slot: owned (a value read: its ownership moves into the slot) or borrowed (a
         * back-reference's, a reference). A value the slot held goes to the dtor entries (var_push_dtor_value).
         */
        private void store(Object container, Object key, Object value, boolean owned) {
            if (container instanceof Root root) {
                Object old = root.value;
                root.value = owned ? value : host.retained(value);
                PhpHost.propagate(host.released(old, null));
                return;
            }
            Object displaced;
            try {
                displaced = host.replaceSlot(container, key, value);
            } catch (RuntimeException | Error ex) {
                if (owned) {
                    PhpHost.propagate(host.released(value, ex));
                }
                throw ex;
            }
            if (owned) {
                PhpHost.propagate(host.released(value, null));
            }
            if (displaced != PhpHost.MISSING) {
                data.dtor(displaced, 0);
            }
        }

        /** A slot's value as stored. */
        private Object raw(Object container, Object key) {
            if (container instanceof Root root) {
                return root.value;
            }
            Object value = host.slotValue(container, key);
            return value == PhpHost.MISSING ? host.nil() : value;
        }

        /** ZVAL_NEW_REF on a slot: the reference it holds, made if it holds a value. */
        private Object makeRef(Object container, Object key) {
            if (container instanceof Root root) {
                Object value = root.value;
                if (host.isReference(value)) {
                    return value;
                }
                Object ref = host.newReference(value == null ? host.nil() : value);
                root.value = ref;
                return ref;
            }
            return host.slotReference(container, key);
        }

        // ---- php_var_unserialize_internal ----

        /** The value at p, read into the slot (pushed first, unless it is an R:). */
        private int value(Object container, Object key) {
            int start = p;
            if (start >= max) {
                return FAIL;
            }
            int type = s[start] & 0xFF;
            if (type != 'R') {
                data.push(container, key);
            }
            switch (type) {
                case 'R':
                case 'r':
                    return reference(container, key, start, type == 'R');
                case 'a':
                    return array(container, key, start);
                case 'O':
                case 'C':
                    return object(container, key, start, type == 'C');
                case 'E':
                    return enumCase(container, key, start);
                case '}':
                    unexpectedEnd();
                    return FAIL;
                default: {
                    Object scalar = scalar(start);
                    if (scalar == NO_KEY) {
                        return FAIL;
                    }
                    store(container, key, scalar, true);
                    return OK;
                }
            }
        }

        /** An array or object key: the rules without var_hash, which fail for anything but a scalar. */
        private Object key() {
            int start = p;
            if (start >= max) {
                return NO_KEY;
            }
            switch (s[start]) {
                case 'R':
                case 'r': {
                    int end = uivToken(start, ';');
                    if (end >= 0) {
                        p = end;
                    }
                    return NO_KEY;
                }
                case 'a': {
                    int end = uivToken(start, ':');
                    if (end >= 0 && at(end) == '{') {
                        parseIv(start + 2);
                        p = end + 1;
                    }
                    return NO_KEY;
                }
                case '}':
                    unexpectedEnd();
                    return NO_KEY;
                default: {
                    Object key = scalar(start);
                    return key == NO_KEY || key instanceof Long || host.isString(key) ? key : NO_KEY;
                }
            }
        }

        private void unexpectedEnd() {
            host.warning("unserialize(): Unexpected end of serialized data");
        }

        /** The end of `X:` uiv followed by the byte after, or -1 if that doesn't match. */
        private int uivToken(int start, char after) {
            if (at(start + 1) != ':') {
                return -1;
            }
            int end = digitsEnd(start + 2);
            return end > start + 2 && at(end) == after ? end + 1 : -1;
        }

        /** The end of `X:` uiv `:"`, or -1 if that doesn't match. */
        private int quotedToken(int start) {
            int end = uivToken(start, ':');
            return end >= 0 && at(end) == '"' ? end + 1 : -1;
        }

        private int digitsEnd(int i) {
            while (at(i) >= '0' && at(i) <= '9') {
                i++;
            }
            return i;
        }

        /** parse_uiv: the digits as a size_t (wrapping as it does). */
        private long parseUiv(int i) {
            long result = 0;
            while (at(i) >= '0' && at(i) <= '9') {
                result = result * 10 + (at(i) - '0');
                i++;
            }
            return result;
        }

        private long parseIv(int i) {
            return parseIv2(i, null);
        }

        /**
         * parse_iv2: an optionally signed decimal, leading zeros skipped; out of range warns and gives the
         * nearest bound. end[0] receives where the digits end.
         */
        private long parseIv2(int i, int[] end) {
            boolean negative = false;
            if (at(i) == '-') {
                negative = true;
                i++;
            } else if (at(i) == '+') {
                i++;
            }
            while (at(i) == '0') {
                i++;
            }
            int start = i;
            long result = 0;
            while (at(i) >= '0' && at(i) <= '9') {
                result = result * 10 + (at(i) - '0');
                i++;
            }
            if (end != null) {
                end[0] = i;
            }
            long limit = negative ? Long.MIN_VALUE : Long.MAX_VALUE;
            if (i - start > 19 || Long.compareUnsigned(result, limit) > 0) {
                host.warning("unserialize(): Numerical result out of range");
                return negative ? Long.MIN_VALUE : Long.MAX_VALUE;
            }
            return negative ? -result : result;
        }

        /** N, b, i, d, s and S; NO_KEY (p unchanged) for anything else, or what doesn't match a rule. */
        private Object scalar(int start) {
            switch (at(start)) {
                case 'N':
                    if (at(start + 1) == ';') {
                        p = start + 2;
                        return host.nil();
                    }
                    return NO_KEY;
                case 'b':
                    if (at(start + 1) == ':' && (at(start + 2) == '0' || at(start + 2) == '1')
                            && at(start + 3) == ';') {
                        p = start + 4;
                        return at(start + 2) == '1';
                    }
                    return NO_KEY;
                case 'i': {
                    if (at(start + 1) != ':') {
                        return NO_KEY;
                    }
                    int digits = at(start + 2) == '+' || at(start + 2) == '-' ? start + 3 : start + 2;
                    int end = digitsEnd(digits);
                    if (end == digits || at(end) != ';') {
                        return NO_KEY;
                    }
                    p = end + 1;
                    return parseIv(start + 2);
                }
                case 'd':
                    return floating(start);
                case 's':
                    return string(start);
                case 'S':
                    return escapedString(start);
                default:
                    return NO_KEY;
            }
        }

        /** "d:" ("NAN" | "-"? "INF") ";" and "d:" (iv | nv | nvexp) ";", read by zend_strtod. */
        private Object floating(int start) {
            if (at(start + 1) != ':') {
                return NO_KEY;
            }
            int i = start + 2;
            if (at(i) == 'N' && at(i + 1) == 'A' && at(i + 2) == 'N' && at(i + 3) == ';') {
                p = i + 4;
                return Double.NaN;
            }
            int inf = at(i) == '-' ? i + 1 : i;
            if (at(inf) == 'I' && at(inf + 1) == 'N' && at(inf + 2) == 'F' && at(inf + 3) == ';') {
                p = inf + 4;
                return inf == i ? Double.POSITIVE_INFINITY : Double.NEGATIVE_INFINITY;
            }
            int j = at(i) == '+' || at(i) == '-' ? i + 1 : i;
            int intEnd = digitsEnd(j);
            int k = intEnd;
            if (at(k) == '.') {
                int fractionEnd = digitsEnd(k + 1);
                if (intEnd == j && fractionEnd == k + 1) {
                    return NO_KEY;
                }
                k = fractionEnd;
            } else if (intEnd == j) {
                return NO_KEY;
            }
            if (at(k) == 'e' || at(k) == 'E') {
                int e = at(k + 1) == '+' || at(k + 1) == '-' ? k + 2 : k + 1;
                int exponentEnd = digitsEnd(e);
                if (exponentEnd > e) {
                    k = exponentEnd;
                }
            }
            if (at(k) != ';') {
                return NO_KEY;
            }
            p = k + 1;
            return Double.parseDouble(new String(s, i, k - i, StandardCharsets.ISO_8859_1));
        }

        private Object string(int start) {
            int cursor = quotedToken(start);
            if (cursor < 0) {
                return NO_KEY;
            }
            long length = parseUiv(start + 2);
            if (Long.compareUnsigned(max - cursor, length) < 0) {
                p = start + 2;
                return NO_KEY;
            }
            int from = cursor;
            cursor += (int) length;
            if (at(cursor) != '"') {
                p = cursor;
                return NO_KEY;
            }
            if (at(cursor + 1) != ';') {
                p = cursor + 1;
                return NO_KEY;
            }
            p = cursor + 2;
            return host.string(s, from, (int) length);
        }

        /** "S:": a string whose bytes may be written as \xx (unserialize_str); deprecated. */
        private Object escapedString(int start) {
            int cursor = quotedToken(start);
            if (cursor < 0) {
                return NO_KEY;
            }
            long length = parseUiv(start + 2);
            if (Long.compareUnsigned(max - cursor, length) < 0) {
                p = start + 2;
                return NO_KEY;
            }
            byte[] bytes = new byte[(int) length];
            for (int i = 0; i < length; i++) {
                if (cursor >= max) {
                    return NO_KEY;
                }
                if (s[cursor] != '\\') {
                    bytes[i] = s[cursor];
                } else {
                    int ch = 0;
                    for (int j = 0; j < 2; j++) {
                        cursor++;
                        int digit = Character.digit(at(cursor), 16);
                        if (digit < 0) {
                            return NO_KEY;
                        }
                        ch = (ch << 4) + digit;
                    }
                    bytes[i] = (byte) ch;
                }
                cursor++;
            }
            if (at(cursor) != '"') {
                p = cursor;
                return NO_KEY;
            }
            if (at(cursor + 1) != ';') {
                p = cursor + 1;
                return NO_KEY;
            }
            p = cursor + 2;
            host.deprecated("unserialize(): Unserializing the 'S' format is deprecated");
            return host.string(bytes);
        }

        /** "R:" uiv ";" (the slot becomes a reference to the one named) and "r:" uiv ";" (the object there). */
        private int reference(Object container, Object key, int start, boolean isRef) {
            int end = uivToken(start, ';');
            if (end < 0) {
                return FAIL;
            }
            p = end;
            long id = parseUiv(start + 2) - 1;
            if (id < 0 || id >= data.used || data.containers[(int) id] == null) {
                return FAIL;
            }
            Object referred = data.containers[(int) id];
            Object referredKey = data.keys[(int) id];
            if (referred == container && Objects.equals(referredKey, key)) {
                return FAIL;
            }
            if (isRef) {
                store(container, key, makeRef(referred, referredKey), false);
                return OK;
            }
            Object value = host.deref(raw(referred, referredKey));
            if (!host.isObject(value)) {
                return FAIL;
            }
            store(container, key, value, false);
            return OK;
        }

        /** "a:" uiv ":" "{": the array, its elements read through a Container. */
        private int array(Object container, Object key, int start) {
            int end = uivToken(start, ':');
            if (end < 0 || at(end) != '{') {
                return FAIL;
            }
            long elements = parseIv(start + 2);
            p = end + 1;
            if (elements < 0 || elements >= HT_MAX_SIZE || elements > (max - p) / 2) {
                return FAIL;
            }
            Object array = host.newArray((int) elements);
            store(container, key, array, true);
            if (elements == 0) {
                return finishNested() ? OK : FAIL;
            }
            if (!enterDepth()) {
                return FAIL;
            }
            frames.push(new Container(Container.ARRAY, array, null, null, false, elements));
            return OPENED;
        }

        /** object ":" uiv ":" ["]: an O: object (its properties, or its __unserialize data, follow) or a C: one. */
        private int object(Object container, Object key, int start, boolean custom) {
            int cursor = quotedToken(start);
            if (cursor < 0) {
                return FAIL;
            }
            long length = parseUiv(start + 2);
            if (Long.compareUnsigned(max - cursor, length) < 0 || length == 0) {
                p = start + 2;
                return FAIL;
            }
            int name = cursor;
            cursor += (int) length;
            if (at(cursor) != '"') {
                p = cursor;
                return FAIL;
            }
            if (at(cursor + 1) != ':') {
                p = cursor + 1;
                return FAIL;
            }
            if (s[name] == 0 || s[name] == '\\') {
                // runtime definition keys, and names starting with a namespace separator
                return FAIL;
            }
            byte[] nameBytes = Arrays.copyOfRange(s, name, cursor);
            Object cls = findClass(nameBytes);
            if (cls == null) {
                return FAIL;
            }
            int flags = host.serialFlags(cls);
            boolean incomplete = (flags & CLASS_INCOMPLETE) != 0;
            p = cursor;
            if ((flags & CLASS_NOT_SERIALIZABLE) != 0) {
                throw host.error("Exception", "Unserialization of '" + printed(host.classNameOf(cls))
                        + "' is not allowed");
            }
            if (custom) {
                return custom(container, key, cls, flags, nameBytes);
            }
            if (p >= max - 2) {
                host.warning("Bad unserialize data");
                return FAIL;
            }
            int[] end = new int[1];
            long elements = parseIv2(p + 2, end);
            p = end[0];
            if (elements < 0 || elements > (max - cursor) / 2) {
                return FAIL;
            }
            cursor = p;
            if (at(cursor) != ':') {
                return FAIL;
            }
            if (at(cursor + 1) != '{') {
                p = cursor + 1;
                return FAIL;
            }
            p += 2;
            boolean hasUnserialize = !incomplete && (flags & CLASS_UNSERIALIZE) != 0;
            if ((flags & CLASS_SERIALIZABLE) != 0 && !hasUnserialize) {
                host.warning("Erroneous data format for unserializing '" + printed(host.classNameOf(cls)) + "'");
                return FAIL;
            }
            Object object = host.instantiate(cls);
            store(container, key, object, true);
            if (incomplete) {
                store(object, MAGIC_MEMBER, host.string(nameBytes), true);
            }
            return objectCommon(object, cls, flags, elements, hasUnserialize);
        }

        /**
         * The class an O: or C: names: declared, autoloaded, or defined by unserialize_callback_func;
         * __PHP_Incomplete_Class for one that isn't, or that allowed_classes leaves out; null (with p unchanged)
         * for a name no class can have.
         */
        private Object findClass(byte[] name) {
            String lower = lowerKey(name, 0, name.length);
            if (data.allowedClasses != null && !data.allowedClasses.contains(lower)) {
                return isValidClassName(name, 0, name.length) ? incompleteClass() : null;
            }
            String className = new String(name, StandardCharsets.UTF_8);
            Object declared = host.findClass(className, false);
            if (declared != null) {
                return declared;
            }
            if (!isValidClassName(name, 0, name.length)) {
                return null;
            }
            Object cls = lookup(className);
            if (cls != null) {
                return cls;
            }
            String callback = host.ini("unserialize_callback_func");
            if (callback == null || callback.isEmpty()) {
                return incompleteClass();
            }
            Object function = host.string(callback.getBytes(StandardCharsets.UTF_8));
            String reason = host.uncallableReason(function);
            if (reason != null) {
                // zend_call_function's error for a callable it can't call
                throw host.error("Error", "Invalid callback " + callback + ", " + reason);
            }
            state.lock++;
            try {
                PhpHost.propagate(host.released(host.callUser(function, host.string(name)), null));
            } finally {
                state.lock--;
            }
            cls = lookup(className);
            if (cls == null) {
                host.warning("unserialize(): Function " + callback + "() hasn't defined the class it was called for");
                return incompleteClass();
            }
            return cls;
        }

        /** zend_lookup_class, locked: an autoloader's serialize() or unserialize() runs apart. */
        private Object lookup(String className) {
            state.lock++;
            try {
                return host.findClass(className, true);
            } finally {
                state.lock--;
            }
        }

        private Object incompleteClass() {
            return host.findClass(SerializeCore.INCOMPLETE_CLASS, false);
        }

        /**
         * object_common: the properties (or the __unserialize data) read through a Container; __wakeup() or
         * __unserialize() is called once the outermost unserialize() is done.
         */
        private int objectCommon(Object object, Object cls, int flags, long elements, boolean hasUnserialize) {
            int kind;
            Object array = null;
            boolean wakeup = false;
            if (hasUnserialize) {
                if (elements >= HT_MAX_SIZE) {
                    return FAIL;
                }
                kind = Container.DATA;
                array = host.newHash((int) elements);
            } else {
                kind = Container.OBJECT;
                wakeup = (flags & CLASS_INCOMPLETE) == 0 && (flags & CLASS_WAKEUP) != 0;
                if (elements >= HT_MAX_SIZE - host.serialProperties(object).length / 2) {
                    return FAIL;
                }
            }
            Container frame = new Container(kind, array, object, cls, wakeup, elements);
            if (!enterDepth()) {
                frames.push(frame);
                return FAIL;
            }
            frames.push(frame);
            if (elements == 0) {
                data.curDepth--;
                if (!finishNested()) {
                    return FAIL;
                }
                frames.pop();
                if (hasUnserialize) {
                    data.dtor(host.retained(object), UNSERIALIZE);
                    data.dtor(array, 0);
                } else if (wakeup) {
                    data.dtor(host.retained(object), WAKEUP);
                }
                return OK;
            }
            return OPENED;
        }

        /**
         * object_custom, for C:len:"Class":datalen:{data}: Serializable::unserialize() gets the data at once (and
         * may call unserialize() on it, which shares this call's numbering); a class without it is made empty.
         */
        private int custom(Object container, Object key, Object cls, int flags, byte[] name) {
            int[] end = new int[1];
            long length = parseIv2(p + 2, end);
            p = end[0];
            if (max - p < 2 || at(p) != ':') {
                return FAIL;
            }
            if (at(p + 1) != '{') {
                p += 1;
                return FAIL;
            }
            p += 2;
            if (length < 0 || max - p <= length) {
                host.warning("Insufficient data for unserializing - " + length + " required, " + (max - p)
                        + " present");
                return FAIL;
            }
            int payload = p;
            if (at(payload + (int) length) != '}') {
                p += (int) length;
                return FAIL;
            }
            Object object;
            if ((flags & CLASS_SERIALIZABLE) == 0) {
                host.warning("Class " + printed(host.classNameOf(cls)) + " has no unserializer");
                object = host.instantiate(cls);
                store(container, key, object, true);
            } else {
                object = host.instantiate(cls);
                store(container, key, object, true);
                PhpHost.propagate(host.released(host.callMagic(object, "unserialize",
                        host.string(s, payload, (int) length)), null));
            }
            p = payload + (int) length + 1;
            if ((flags & CLASS_INCOMPLETE) != 0) {
                store(object, MAGIC_MEMBER, host.string(name), true);
            }
            return OK;
        }

        /** "E:" uiv ":" ["]: an enum's case. */
        private int enumCase(Object container, Object key, int start) {
            int cursor = quotedToken(start);
            if (cursor < 0) {
                return FAIL;
            }
            long length = parseUiv(start + 2);
            if (Long.compareUnsigned(max - cursor, length) < 0 || length == 0) {
                p = start + 2;
                return FAIL;
            }
            int from = cursor;
            cursor += (int) length;
            if (at(cursor) != '"') {
                p = cursor;
                return FAIL;
            }
            if (at(cursor + 1) != ';') {
                p = cursor + 1;
                return FAIL;
            }
            int colon = -1;
            for (int i = from; i < cursor; i++) {
                if (s[i] == ':') {
                    colon = i;
                    break;
                }
            }
            if (colon < 0) {
                host.warning("unserialize(): Invalid enum name '" + cText(Arrays.copyOfRange(s, from, cursor))
                        + "' (missing colon)");
                return FAIL;
            }
            if (!isValidClassName(s, from, colon)) {
                return FAIL;
            }
            String enumName = new String(s, from, colon - from, StandardCharsets.UTF_8);
            Object cls = lookup(enumName);
            if (cls == null) {
                host.warning("unserialize(): Class '" + cText(Arrays.copyOfRange(s, from, colon)) + "' not found");
                return FAIL;
            }
            if ((host.serialFlags(cls) & CLASS_ENUM) == 0) {
                host.warning("unserialize(): Class '" + cText(Arrays.copyOfRange(s, from, colon))
                        + "' is not an enum");
                return FAIL;
            }
            p = cursor + 2;
            String caseName = new String(s, colon + 1, cursor - colon - 1, StandardCharsets.UTF_8);
            Object value = host.enumCase(cls, caseName);
            if (value == null) {
                host.warning("unserialize(): Undefined constant " + enumName + "::" + caseName);
                return FAIL;
            }
            if (value == PhpHost.MISSING) {
                host.warning("unserialize(): " + enumName + "::" + caseName + " is not an enum case");
                return FAIL;
            }
            store(container, key, value, false);
            return OK;
        }
    }
}
