package pl.codeloom.php.core;

import java.util.Arrays;

/**
 * A stream context, as php-src's php_stream_context (main/streams/streams.c): options by wrapper, then by option
 * name, and the "stream-context" resource that names it. As php_stream_context_alloc, making one registers its
 * resource. The options are a host array the context alone owns and never hands out: stream_context_get_options()
 * returns a copy, and a wrapper's options are replaced, not written in place, so what a script holds never changes.
 *
 * <p>php-src stores the names with zend_hash_str_update, as C strings: a name ends at its first NUL byte, and a
 * numeric name stays a string key there; here keys are normalized as every array's are, so "80" becomes 80.
 */
public final class StreamContextCore {
    private final PhpHost host;
    public final PhpResource resource;
    private Object options;

    private StreamContextCore(PhpHost host) {
        this.host = host;
        this.options = host.newHash(0);
        this.resource = host.newResource("stream-context", this);
    }

    /** php_stream_context_alloc: a new context and its resource (owned by the caller). */
    public static StreamContextCore alloc(PhpHost host) {
        return new StreamContextCore(host);
    }

    /** php_stream_context_get_default: FG(default_context), made on first use; null with nocontext. */
    public static StreamContextCore defaultContext(PhpHost host, boolean nocontext) {
        if (nocontext) {
            return null;
        }
        StreamCore.State state = host.state().files;
        if (state.defaultContext == null) {
            state.defaultContext = alloc(host);
        }
        return state.defaultContext;
    }

    /**
     * php_stream_context_from_zval for a function's context parameter (Z_PARAM_RESOURCE_OR_NULL): the context
     * given, or the default one (none with nocontext).
     */
    public static StreamContextCore fromArgument(PhpHost host, Object value, String function, int index,
                                                 String parameter, boolean nocontext) {
        Object given = value == null ? null : host.deref(value);
        if (given == null || host.isNull(given)) {
            return defaultContext(host, nocontext);
        }
        if (!(given instanceof PhpResource resource)) {
            throw host.error("TypeError", function + "(): Argument #" + index + " ($" + parameter
                    + ") must be of type resource or null, " + CoreArgs.typeName(host, given) + " given");
        }
        if (resource.getHandle() instanceof StreamContextCore context) {
            return context;
        }
        throw host.error("TypeError", function + "(): supplied resource is not a valid Stream-Context resource");
    }

    /** php_stream_context_get_option: the option's value (borrowed), or null if it isn't set. */
    public Object option(String wrapper, String name) {
        if (options == null) {
            return null; // freed
        }
        Object wrapperOptions = host.get(options, key(host, wrapper.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        if (wrapperOptions == PhpHost.MISSING || !host.isArray(wrapperOptions)) {
            return null;
        }
        Object value = host.get(wrapperOptions, key(host, name.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        return value == PhpHost.MISSING ? null : value;
    }

    /** php_stream_context_set_option: the value (dereferenced) under the wrapper's options, made if missing. */
    public void setOption(byte[] wrapper, byte[] name, Object value) {
        Object stored = host.deref(value);
        if (holdsObject(stored)) {
            host.unmodeled("objects in stream context options");
        }
        if (options == null) {
            options = host.newHash(1); // a freed context set again
        }
        Object wrapperKey = key(host, wrapper);
        Object old = host.get(options, wrapperKey);
        Object replaced = host.newHash(old == PhpHost.MISSING || !host.isArray(old) ? 1 : host.size(old) + 1);
        if (old != PhpHost.MISSING && host.isArray(old)) {
            for (int p = host.first(old); p >= 0; p = host.next(old, p)) {
                host.put(replaced, host.keyAt(old, p), host.valueAt(old, p));
            }
        }
        host.put(replaced, key(host, name), stored);
        host.putOwned(options, wrapperKey, replaced);
    }

    /**
     * parse_context_options: each [wrapper => [option => value]]; int option names are skipped (and so is a
     * wrapper's list of options). php-src's ValueError for anything else.
     */
    public void setOptions(Object given) {
        for (int p = host.first(given); p >= 0; p = host.next(given, p)) {
            Object wrapper = host.keyAt(given, p);
            Object value = host.valueAt(given, p);
            if (wrapper instanceof Long || !host.isArray(value)) {
                throw host.error("ValueError", "Options should have the form [\"wrappername\"][\"optionname\"] = "
                        + "$value");
            }
            for (int q = host.first(value); q >= 0; q = host.next(value, q)) {
                Object name = host.keyAt(value, q);
                if (!(name instanceof Long)) {
                    setOption(host.bytes(wrapper), host.bytes(name), host.valueAt(value, q));
                }
            }
        }
    }

    /**
     * parse_context_params: "options" as parse_context_options. A "notification" callback is declined: no stream
     * here reports progress (php_stream_notify_*), and php-src checks it is callable.
     */
    public void setParams(Object params) {
        Object notification = host.get(params, host.string("notification".getBytes(java.nio.charset.StandardCharsets.US_ASCII)));
        if (notification != PhpHost.MISSING) {
            host.unmodeled("stream context notification callbacks");
        }
        Object given = host.get(params, host.string("options".getBytes(java.nio.charset.StandardCharsets.US_ASCII)));
        if (given != PhpHost.MISSING) {
            if (!host.isArray(given)) {
                throw host.error("TypeError", "Invalid stream/context parameter");
            }
            setOptions(given);
        }
    }

    /** stream_context_get_options(): a copy of the options, owned by the caller (their arrays are never written). */
    public Object options() {
        if (options == null) {
            return host.newHash(0); // freed
        }
        Object copy = host.newHash(host.size(options));
        for (int p = host.first(options); p >= 0; p = host.next(options, p)) {
            host.put(copy, host.keyAt(options, p), host.valueAt(options, p));
        }
        return copy;
    }

    /** php_stream_context_free: the options go (the host counts them); a second free does nothing. */
    void free() {
        Object held = options;
        if (held != null) {
            options = null;
            host.release(held);
        }
    }

    /** Whether an option's value holds an object, at any depth; an array met again (a cycle) is walked once. */
    private boolean holdsObject(Object value) {
        return holdsObject(value, java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>()));
    }

    private boolean holdsObject(Object value, java.util.Set<Object> walked) {
        Object given = host.deref(value);
        if (host.isObject(given)) {
            return true;
        }
        if (host.isArray(given) && walked.add(given)) {
            for (int p = host.first(given); p >= 0; p = host.next(given, p)) {
                if (holdsObject(host.valueAt(given, p), walked)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** A C string's key: the name up to its first NUL byte. */
    private static Object key(PhpHost host, byte[] name) {
        for (int i = 0; i < name.length; i++) {
            if (name[i] == 0) {
                return host.string(Arrays.copyOf(name, i));
            }
        }
        return host.string(name.clone());
    }

    // ---- the functions (ext/standard/streamsfuncs.c) ----

    /** stream_context_create(?array $options = null, ?array $params = null): the new context's resource. */
    public static Object create(PhpHost host, Object options, Object params) {
        StreamContextCore created = alloc(host);
        try {
            if (options != null) {
                created.setOptions(options);
            }
            if (params != null) {
                created.setParams(params);
            }
        } catch (RuntimeException | Error e) {
            PhpHost.propagate(host.released(created.resource, e));
        }
        return created.resource;
    }

    /**
     * decode_context_param: a context resource's context, or a stream's (one is made for a stream that has none);
     * php-src's TypeErrors otherwise.
     */
    public static StreamContextCore decode(PhpHost host, Object value, String function) {
        Object given = host.deref(value);
        if (!(given instanceof PhpResource resource)) {
            throw host.error("TypeError", function + "(): Argument #1 ($stream_or_context) must be of type "
                    + "resource, " + CoreArgs.typeName(host, given) + " given");
        }
        if (resource.getHandle() instanceof StreamContextCore context) {
            return context;
        }
        if (resource.getHandle() instanceof PhpStream stream) {
            host.unmodeled(function + "() of a stream");
            if (stream.context == null) {
                stream.context = alloc(host);
            }
            return stream.context;
        }
        throw host.error("TypeError", function + "(): Argument #1 ($stream_or_context) must be a valid "
                + "stream/context");
    }

    /** stream_context_get_default(?array $options = null): FG(default_context)'s resource (borrowed). */
    public static PhpResource getDefault(PhpHost host, Object options) {
        StreamContextCore target = defaultContext(host, false);
        if (options != null) {
            target.setOptions(options);
        }
        return target.resource;
    }

    /**
     * stream_context_set_option($context, $wrapper_or_options, $option_name = null, $value = <none>): hasValue
     * tells whether the fourth argument was passed, count the arguments given.
     */
    public static boolean setOption(PhpHost host, int count, Object context, Object wrapperOrOptions,
                                    Object optionName, boolean hasValue, Object value) {
        if (count == 2) {
            host.deprecated("Calling stream_context_set_option() with 2 arguments is deprecated, use "
                    + "stream_context_set_options() instead");
        }
        StreamContextCore target = decode(host, context, "stream_context_set_option");
        Object given = host.deref(wrapperOrOptions);
        Object name = optionName == null ? null : host.deref(optionName);
        boolean nameIsNull = name == null || host.isNull(name);
        if (host.isArray(given)) {
            if (!nameIsNull) {
                throw host.error("ValueError", "stream_context_set_option(): Argument #3 ($option_name) must be "
                        + "null when argument #2 ($wrapper_or_options) is an array");
            }
            if (hasValue) {
                throw host.error("ValueError", "stream_context_set_option(): Argument #4 ($value) cannot be "
                        + "provided when argument #2 ($wrapper_or_options) is an array");
            }
            target.setOptions(given);
            return true;
        }
        byte[] wrapper = host.toBytes(given);
        if (nameIsNull) {
            throw host.error("ValueError", "stream_context_set_option(): Argument #3 ($option_name) cannot be null "
                    + "when argument #2 ($wrapper_or_options) is a string");
        }
        if (!hasValue) {
            throw host.error("ValueError", "stream_context_set_option(): Argument #4 ($value) must be provided "
                    + "when argument #2 ($wrapper_or_options) is a string");
        }
        target.setOption(wrapper, host.toBytes(name), value);
        return true;
    }
}
