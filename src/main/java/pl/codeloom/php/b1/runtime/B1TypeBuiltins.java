package pl.codeloom.php.b1.runtime;

/** ext/standard/type.c and var.c's type functions on B1: the is_* tests, gettype, get_debug_type and the casts. */
final class B1TypeBuiltins extends B1Module {
    private static final int IS_NULL = 0, IS_BOOL = 1, IS_INT = 2, IS_INTEGER = 3, IS_LONG = 4, IS_FLOAT = 5,
            IS_DOUBLE = 6, IS_STRING = 7, IS_ARRAY = 8, IS_OBJECT = 9, IS_NUMERIC = 10, IS_SCALAR = 11,
            IS_ITERABLE = 12, IS_COUNTABLE = 13, IS_RESOURCE = 14, GETTYPE = 15, GET_DEBUG_TYPE = 16, INTVAL = 17,
            FLOATVAL = 18, DOUBLEVAL = 19, STRVAL = 20, BOOLVAL = 21;

    static void register(B1BuiltinRegistry.Builder b) {
        B1TypeBuiltins m = new B1TypeBuiltins();
        b.add("is_null", m, IS_NULL, B1BuiltinRegistry.INTRINSIC);
        b.add("is_bool", m, IS_BOOL);
        b.add("is_int", m, IS_INT, B1BuiltinRegistry.INTRINSIC);
        b.add("is_integer", m, IS_INTEGER);
        b.add("is_long", m, IS_LONG);
        b.add("is_float", m, IS_FLOAT);
        b.add("is_double", m, IS_DOUBLE);
        b.add("is_string", m, IS_STRING, B1BuiltinRegistry.INTRINSIC);
        b.add("is_array", m, IS_ARRAY, B1BuiltinRegistry.INTRINSIC);
        b.add("is_object", m, IS_OBJECT, B1BuiltinRegistry.INTRINSIC);
        b.add("is_numeric", m, IS_NUMERIC);
        b.add("is_scalar", m, IS_SCALAR);
        b.add("is_iterable", m, IS_ITERABLE);
        b.add("is_countable", m, IS_COUNTABLE);
        b.add("is_resource", m, IS_RESOURCE);
        b.add("gettype", m, GETTYPE);
        b.add("get_debug_type", m, GET_DEBUG_TYPE);
        b.add("intval", m, INTVAL);
        b.add("floatval", m, FLOATVAL);
        b.add("doubleval", m, DOUBLEVAL);
        b.add("strval", m, STRVAL);
        b.add("boolval", m, BOOLVAL);
    }

    @Override protected Object run1(B1RequestContext ctx, B1Builtin fn, Object a) {
        return switch (fn.id) {
            case IS_NULL -> a == null;
            case IS_BOOL -> a instanceof Boolean;
            case IS_INT, IS_INTEGER, IS_LONG -> a instanceof Long;
            case IS_FLOAT, IS_DOUBLE -> a instanceof Double;
            case IS_STRING -> a instanceof B1Bytes || a instanceof String;
            case IS_ARRAY -> a instanceof B1Array;
            case IS_OBJECT -> a instanceof B1Object || a instanceof B1Closure;
            case IS_NUMERIC -> a instanceof Long || a instanceof Double
                    || (a instanceof B1Bytes || a instanceof String) && pl.codeloom.php.ir.PhpNumericString.parse(B1Bytes.bytes(a), false) != null;
            case IS_SCALAR -> a instanceof Long || a instanceof Double || a instanceof Boolean || a instanceof B1Bytes || a instanceof String;
            case IS_ITERABLE -> a instanceof B1Array || a instanceof B1Generator || a instanceof B1Object obj && ctx.instanceOf(obj, "traversable");
            case IS_COUNTABLE -> a instanceof B1Array || a instanceof B1Object obj && ctx.instanceOf(obj, "countable");
            case IS_RESOURCE -> a instanceof pl.codeloom.php.core.PhpResource r && !r.isClosed();
            case GETTYPE -> ascii(switch (a) {
                case null -> "NULL";
                case Boolean flag -> "boolean";
                case Long n -> "integer";
                case Double d -> "double";
                case B1Array array -> "array";
                case B1Object obj -> "object";
                case B1Closure closure -> "object";
                case pl.codeloom.php.core.PhpResource r -> B1Resources.typeName(r);
                default -> "string";
            });
            case GET_DEBUG_TYPE -> ascii(switch (a) {
                case null -> "null";
                case Boolean flag -> "bool";
                case Long n -> "int";
                case Double d -> "float";
                case B1Array array -> "array";
                case B1Object obj -> ctx.typeName(obj);
                case B1Closure closure -> "Closure";
                case pl.codeloom.php.core.PhpResource r -> B1Resources.debugType(r);
                default -> "string";
            });
            case INTVAL -> ctx.castLong(a);
            case FLOATVAL, DOUBLEVAL -> ctx.convert(a, "float");
            case STRVAL -> B1Bytes.of(ctx.stringBytes(a));
            case BOOLVAL -> B1RequestContext.truth(a);
            default -> throw new IllegalStateException(fn.name);
        };
    }

    @Override protected Object run2(B1RequestContext ctx, B1Builtin fn, Object a, Object b) {
        if (fn.id != INTVAL) return run(ctx, fn, new Object[] {a, b});
        long base = lng(ctx, fn, b, 1);
        if (base != 10 && (a instanceof String || a instanceof B1Bytes))
            return pl.codeloom.php.ir.PhpNumericString.parseBase(B1Bytes.bytes(a), (int) base);
        return ctx.castLong(a);
    }

    @Override protected Object run(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        if (args.length == 2) return run2(ctx, fn, args[0], args[1]);
        return run1(ctx, fn, args[0]);
    }
}
