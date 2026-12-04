package pl.codeloom.php.b1.runtime;

/** Owns the thrown zval until CATCH transfers it, or a newer exception links it as previous. */
public final class B1Thrown extends RuntimeException {
    public final B1Object exception;

    public B1Thrown(Object value) {
        super(null, null, true, false);
        if (!(value instanceof B1Object obj) || !throwable(obj))
            throw new IllegalStateException("Can only throw an Exception in this PHP subset");
        exception = (B1Object) B1Object.retain(obj);
    }

    public static B1Thrown from(B1RequestContext ctx, Object value) {
        if (value instanceof B1Object obj) {
            if (throwable(obj)) return new B1Thrown(obj);
            return ctx.error("Error", "Cannot throw objects that do not implement Throwable");
        }
        return ctx.error("Error", "Can only throw objects");
    }

    /** PHP 8 throw expression: always throws; Object return type keeps JVM verifier happy inside expressions. */
    public static Object raise(B1RequestContext ctx, Object value) {
        throw from(ctx, value);
    }

    /** Whether the object implements Throwable (its class extends Exception or Error). */
    static boolean throwable(B1Object obj) { return obj.definition().link().throwable; }
    static boolean throwable(String type) { return switch (type) {
        case "exception", "reflectionexception", "closedgeneratorexception", "jsonexception", "mysqli_sql_exception", "error", "typeerror", "argumentcounterror", "arithmeticerror", "divisionbyzeroerror", "valueerror", "fibererror", "parseerror", "compileerror", "unhandledmatcherror",
             "random\\randomerror", "random\\brokenrandomengineerror", "filter\\filterexception", "filter\\filterfailedexception" -> true;
        default -> false;
    }; }

    public static boolean matches(Throwable pending, String type) {
        return pending instanceof B1Thrown thrown && thrown.exception.definition().isA(type);
    }
    /** The built-in Throwable hierarchy: whether instances of the folded class {@code type} are {@code target}s. */
    static boolean subtype(String type, String target) {
        if (type.equals("reflectionexception")) return type.equals(target) || target.equals("exception") || target.equals("throwable");
        if (type.equals("mysqli_sql_exception"))
            return target.equals(type) || target.equals("runtimeexception") || target.equals("exception")
                    || target.equals("throwable");
        if (type.equals("filter\\filterfailedexception"))
            return target.equals(type) || target.equals("filter\\filterexception") || target.equals("exception")
                    || target.equals("throwable");
        if (type.equals("filter\\filterexception"))
            return target.equals(type) || target.equals("exception") || target.equals("throwable");
        return type.equals(target) || target.equals("throwable")
                || target.equals("exception") && (type.equals("closedgeneratorexception") || type.equals("jsonexception"))
                || target.equals("error") && !type.equals("exception") && !type.equals("closedgeneratorexception")
                        && !type.equals("jsonexception")
                || target.equals("compileerror") && type.equals("parseerror")
                || target.equals("arithmeticerror") && type.equals("divisionbyzeroerror")
                || target.equals("typeerror") && type.equals("argumentcounterror")
                || target.equals("random\\randomerror") && type.equals("random\\brokenrandomengineerror");
    }

    public static Throwable chain(B1RequestContext ctx, Throwable next, Throwable previous) {
        if (previous == null || previous == next) return next;
        if (next instanceof B1Thrown newer && previous instanceof B1Thrown older) {
            var tail = pl.codeloom.php.ir.PhpExceptionChain.appendPoint(newer.exception, older.exception,
                    obj -> (B1Object) obj.read("previous"));
            if (tail != null) tail.writeInternal(ctx, "previous", older.exception);
            B1Object.release(ctx, older.exception);
        } else {
            next.addSuppressed(previous);
        }
        return next;
    }

    /** Releases a held value after an operation, chaining a throw from a destructor onto the operation's own
     * pending throw (PHP sets the earlier exception as the newer one's previous). Returns the throw to propagate. */
    static Throwable released(B1RequestContext ctx, Object value, Throwable pending) {
        try { B1Object.release(ctx, value); }
        catch (Throwable ex) { return chain(ctx, ex, pending); }
        return pending;
    }

    static void propagate(Throwable t) {
        if (t instanceof RuntimeException ex) throw ex;
        if (t instanceof Error ex) throw ex;
        if (t != null) throw new IllegalStateException(t);
    }
}
