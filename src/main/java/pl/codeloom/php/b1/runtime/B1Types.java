package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.ir.AsciiCase;

/**
 * Declared-type checks of parameters, return values and typed properties (zend_check_type): class and interface
 * types, self/parent/static, nullable and union types, with weak-mode scalar coercion
 * (zend_verify_weak_scalar_type_hint's int, float, string, bool preference order).
 */
final class B1Types {
    private B1Types() {}
    /** A value the type does not accept. */
    static final Object REJECT = new Object();

    /** A declared type as PHP shows it in a type error: self, parent and static name their classes, and iterable is Traversable|array. */
    static String display(B1RequestContext ctx, String type, String scope) {
        if (!type.contains("self") && !type.contains("parent") && !type.contains("static") && !type.contains("iterable")) return type;
        if (type.equals("?iterable")) return "Traversable|array|null";
        StringBuilder out = new StringBuilder();
        for (String part : type.split("[|]", -1)) {
            if (!out.isEmpty()) out.append('|');
            String bare = part.startsWith("?") ? part.substring(1) : part;
            boolean nullable = bare.length() < part.length();
            if (bare.equals("iterable")) {
                out.append("Traversable|array");
                if (nullable) out.append("|null");
                continue;
            }
            if (nullable) out.append('?');
            B1RequestContext.ClassDef self = scope == null ? null : ctx.classDefinition(scope);
            B1RequestContext.ClassDef resolved = switch (bare) {
                case "self" -> self;
                case "parent" -> self == null ? null : self.parent();
                case "static" -> self == null ? null : ctx.calledClassOrNull();
                default -> null;
            };
            out.append(resolved == null ? bare : resolved.name());
        }
        return out.toString();
    }

    /**
     * The value as the type accepts it (coerced in weak mode), or {@link #REJECT}. scope is the folded class self
     * names (null outside a class); static is the running call's called class.
     */
    static Object accept(B1RequestContext ctx, Object value, String type, boolean strict, String scope) {
        switch (type) {
            case "mixed": return value;
            case "int", "string", "array", "callable": {
                Object coerced = B1Frame.scalar(ctx, value, type, strict);
                return coerced == null ? REJECT : coerced;
            }
            default: break;
        }
        boolean nullable = type.startsWith("?");
        String body = nullable ? type.substring(1) : type;
        String[] parts = body.indexOf('|') >= 0 ? body.split("\\|") : new String[]{body};
        if (value == null) {
            if (nullable) return null;
            for (String p : parts) if (p.equals("null") || p.equals("mixed")) return null;
            return REJECT;
        }
        int mask = 0;
        for (String p : parts) {
            if (matches(ctx, value, p, scope)) return value;
            mask |= scalarBit(p);
        }
        if (mask == 0 || !(value instanceof Long || value instanceof Double || value instanceof Boolean
                || value instanceof B1Bytes || value instanceof String || value instanceof B1Object)) return REJECT;
        // int to float is allowed in strict mode too
        if ((mask & FLOAT) != 0 && value instanceof Long l) return (double) l;
        if (strict) return REJECT;
        return weak(ctx, value, mask);
    }

    private static final int INT = 1, FLOAT = 2, STRING = 4, BOOL = 8;
    private static int scalarBit(String part) {
        return switch (part) {
            case "int" -> INT;
            case "float" -> FLOAT;
            case "string" -> STRING;
            case "bool" -> BOOL;
            default -> 0;
        };
    }

    private static Object weak(B1RequestContext ctx, Object value, int mask) {
        boolean stringy = value instanceof B1Bytes || value instanceof String;
        if (value instanceof B1Object) {
            if ((mask & STRING) == 0) return REJECT;
            Object s = B1Frame.scalar(ctx, value, "string", false);
            return s == null ? REJECT : s;
        }
        if ((mask & INT) != 0) {
            if ((mask & FLOAT) != 0 && stringy) {
                Number n = pl.codeloom.php.ir.PhpNumericString.parse(B1Bytes.bytes(value), false);
                if (n != null) return n;
            } else {
                Object coerced = B1Frame.scalar(ctx, value, "int", false);
                if (coerced != null) return coerced;
            }
        }
        if ((mask & FLOAT) != 0) {
            if (value instanceof Long l) return (double) l;
            if (value instanceof Boolean b) return b ? 1.0 : 0.0;
            if (stringy) {
                Number n = pl.codeloom.php.ir.PhpNumericString.parse(B1Bytes.bytes(value), false);
                if (n != null) return n.doubleValue();
            }
        }
        if ((mask & STRING) != 0) return B1Bytes.of(ctx.stringBytes(value));
        if ((mask & BOOL) != 0) return B1RequestContext.truth(value);
        return REJECT;
    }

    /** Whether the value is of the type part as it is (no coercion). */
    private static boolean matches(B1RequestContext ctx, Object value, String part, String scope) {
        switch (part) {
            case "int": return value instanceof Long;
            case "float": return value instanceof Double;
            case "string": return value instanceof B1Bytes || value instanceof String;
            case "bool": return value instanceof Boolean;
            case "false": return Boolean.FALSE.equals(value);
            case "true": return Boolean.TRUE.equals(value);
            case "array": return value instanceof B1Array;
            case "callable": return ctx.isCallable(value);
            case "iterable": return value instanceof B1Array || value instanceof B1Object o && o.definition().isA("traversable");
            case "object": return value instanceof B1Object || value instanceof B1Closure;
            case "mixed": return true;
            case "null", "void": return value == null;
            case "self": {
                B1RequestContext.ClassDef self = scope == null ? null : ctx.classDefinition(scope);
                return self != null && value instanceof B1Object o && o.definition().isA(self);
            }
            case "parent": {
                B1RequestContext.ClassDef self = scope == null ? null : ctx.classDefinition(scope);
                B1RequestContext.ClassDef parent = self == null ? null : self.parent();
                return parent != null && value instanceof B1Object o && o.definition().isA(parent);
            }
            case "static": {
                B1RequestContext.ClassDef called = ctx.calledClassOrNull();
                return called != null && value instanceof B1Object o && o.definition().isA(called);
            }
            default: {
                String lower = AsciiCase.lower(part.startsWith("\\") ? part.substring(1) : part);
                if (value instanceof B1Closure) return lower.equals("closure");
                return value instanceof B1Object o && o.definition().isA(lower);
            }
        }
    }
}
