package pl.codeloom.php.b1.runtime;

/** Shared argument and call helpers for the SPL internal classes. */
final class B1Spl {
    private B1Spl() {
    }

    static String who(Object self) {
        return self instanceof B1Object obj ? obj.definition().name() : "SPL";
    }

    /** Attaches or replaces an SPL object's native state, closing any pre-existing state from create_object. */
    static void setState(Object self, B1SplState state) {
        B1InternalObject in = (B1InternalObject) self;
        Object old = in.internal();
        in.setInternal(state);
        if (old instanceof B1SplState prev && prev != state) {
            prev.close();
        }
    }

    static long lng(B1RequestContext ctx, Object value, long dflt) {
        if (value == B1Callable.OMITTED || value == null) return dflt;
        return ctx.castLongPrimitive(value);
    }

    static String str(B1RequestContext ctx, Object value) {
        if (value instanceof B1Bytes bytes) return bytes.toString();
        if (value instanceof String text) return text;
        if (value == null) return "";
        return ctx.string(value);
    }

    /**
     * Calls a 0-arg method on {@code obj} as an internal engine caller so any outer PHP caller's outgoing send slots
     * and strict_types flag are isolated.
     */
    static Object call0(B1RequestContext ctx, B1Object obj, String name) {
        if (ctx.argFrame != null && ctx.argFrame.pending() != null) return null;
        B1Callable fn = obj.method(ctx, name);
        B1Frame caller = ctx.frame();
        if (caller == null) return fn.invoke0(ctx, obj);
        boolean previous = caller.internalCall;
        caller.internalCall = true;
        try {
            return fn.invoke0(ctx, obj);
        } finally {
            caller.internalCall = previous;
        }
    }

    /**
     * Calls a 1-arg method on {@code obj} as an internal engine caller (borrowed argument {@code a}, owned result).
     */
    static Object call1(B1RequestContext ctx, B1Object obj, String name, Object a) {
        if (ctx.argFrame != null && ctx.argFrame.pending() != null) return null;
        B1Callable fn = obj.method(ctx, name);
        B1Frame caller = ctx.frame();
        if (caller == null) return fn.invoke1(ctx, obj, a);
        boolean previous = caller.internalCall;
        caller.internalCall = true;
        try {
            return fn.invoke1(ctx, obj, a);
        } finally {
            caller.internalCall = previous;
        }
    }

    /**
     * Calls a 2-arg method on {@code obj} as an internal engine caller (borrowed arguments, owned result).
     */
    static Object call2(B1RequestContext ctx, B1Object obj, String name, Object a, Object b) {
        if (ctx.argFrame != null && ctx.argFrame.pending() != null) return null;
        B1Callable fn = obj.method(ctx, name);
        B1Frame caller = ctx.frame();
        if (caller == null) return fn.invoke2(ctx, obj, a, b);
        boolean previous = caller.internalCall;
        caller.internalCall = true;
        try {
            return fn.invoke2(ctx, obj, a, b);
        } finally {
            caller.internalCall = previous;
        }
    }

    static boolean truth(B1RequestContext ctx, Object owned) {
        boolean result = B1RequestContext.truth(owned instanceof B1Ref ref ? ref.get() : owned);
        B1Object.release(ctx, owned);
        return result;
    }

    /** Copies an object's declared and dynamic properties into an owned PHP array (for __debugInfo / __serialize). */
    static B1Array memberProperties(B1RequestContext ctx, B1Object obj) {
        Object[] table = obj.propertyTable(ctx);
        B1Array out = new B1Array(table.length / 2);
        for (int i = 0; i < table.length; i += 2) {
            String rawKey = (String) table[i];
            B1Bytes key = B1Bytes.wrap(rawKey.getBytes(java.nio.charset.StandardCharsets.ISO_8859_1));
            Object val = table[i + 1];
            if (val instanceof B1Ref ref) val = ref.get();
            out.put(ctx, key, val);
        }
        return out;
    }

    /** Restores member properties from the properties array of __unserialize(). */
    static void restoreMemberProperties(B1RequestContext ctx, B1Object obj, B1Array props) {
        for (int i = 0; i < props.size(); i++) {
            Object k = props.keyAt(i);
            String key = k instanceof Long n ? Long.toString(n.longValue())
                    : new String(B1Bytes.bytes(k), java.nio.charset.StandardCharsets.ISO_8859_1);
            Object val = props.valueAt(i);
            int slot = obj.serialSlot(key);
            if (slot >= 0) {
                Object old = obj.serialReplace(ctx, key, val);
                if (old != pl.codeloom.php.core.CoreValues.MISSING) B1Object.release(ctx, old);
            } else {
                obj.writeNamed(ctx, k instanceof Long n ? B1Bytes.ofLong(n.longValue()) : k, val);
            }
        }
    }

    static B1Object iteratorArg(B1RequestContext ctx, String display, String param, Object arg) {
        if (arg instanceof B1Object obj && ctx.instanceOf(obj, "iterator")) {
            B1Object.retain(obj);
            return obj;
        }
        throw ctx.error("TypeError", display + "(): Argument #1 ($" + param + ") must be of type Iterator, "
                + ctx.typeName(arg) + " given");
    }

    /** IteratorIterator's constructor: unwrap IteratorAggregate until an Iterator remains. */
    static B1Object unwrap(B1RequestContext ctx, String display, Object arg) {
        if (!(arg instanceof B1Object first) || !ctx.instanceOf(first, "traversable")) {
            throw ctx.error("TypeError", display + "(): Argument #1 ($iterator) must be of type Traversable, "
                    + ctx.typeName(arg) + " given");
        }
        B1Object obj = (B1Object) B1Object.retain(first);
        while (!ctx.instanceOf(obj, "iterator") && ctx.instanceOf(obj, "iteratoraggregate")) {
            Object next;
            try {
                next = call0(ctx, obj, "getiterator");
            } catch (Throwable ex) {
                B1Thrown.propagate(B1Thrown.released(ctx, obj, ex));
                return null;
            }
            B1Object.release(ctx, obj);
            if (!(next instanceof B1Object child) || !ctx.instanceOf(child, "traversable")) {
                B1Object.release(ctx, next);
                throw ctx.error("Exception", "Objects returned by " + display
                        + "::getIterator() must be traversable or implement interface Iterator");
            }
            obj = child;
        }
        if (!ctx.instanceOf(obj, "iterator")) {
            String name = obj.definition().name();
            B1Object.release(ctx, obj);
            throw ctx.error("TypeError", display + "::__construct(): Argument #1 ($iterator) must be of type Iterator, "
                    + name + " given");
        }
        return obj;
    }
}
