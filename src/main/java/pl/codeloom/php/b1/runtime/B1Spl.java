package pl.codeloom.php.b1.runtime;

/** Shared argument and call helpers for the SPL internal classes. */
final class B1Spl {
    private B1Spl() {
    }

    static String who(Object self) {
        return self instanceof B1Object obj ? obj.definition().name() : "SPL";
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

    static Object call0(B1RequestContext ctx, B1Object obj, String name) {
        return obj.method(ctx, name).invoke0(ctx, obj);
    }

    static boolean truth(B1RequestContext ctx, Object owned) {
        boolean result = B1RequestContext.truth(owned instanceof B1Ref ref ? ref.get() : owned);
        B1Object.release(ctx, owned);
        return result;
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
