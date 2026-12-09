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

    /** A declared type as PHP shows it in a type error: self, parent and static name their classes, iterable is
     * Traversable|array, and union types follow zend_type_to_string_resolved's canonical order. */
    static String display(B1RequestContext ctx, String type, String scope) {
        return display(ctx, type, scope, false);
    }

    /** Reflection preserves static and standalone iterable, but uses the same canonical union ordering. */
    static String reflectionName(B1RequestContext ctx, String type, String scope) {
        return type == null ? null : display(ctx, type, scope, true);
    }
    private static String display(B1RequestContext ctx, String type, String scope, boolean reflection) {
        if (reflection && (type.equals("iterable") || type.equals("?iterable") || type.equals("static")
                || type.equals("?static"))) return type;
        if (type.indexOf('|') < 0 && !type.contains("self") && !type.contains("parent") && !type.contains("static") && !type.contains("iterable"))
            return type;
        if (type.equals("?iterable")) return "Traversable|array|null";
        boolean nullable = type.startsWith("?");
        String body = nullable ? type.substring(1) : type;
        if (body.indexOf('|') < 0) {
            if (body.equals("iterable")) return nullable ? "Traversable|array|null" : "Traversable|array";
            String resolved = resolveTypeName(ctx, body, scope);
            return nullable ? "?" + resolved : resolved;
        }
        java.util.List<String> classes = new java.util.ArrayList<>();
        boolean hasStatic = false, hasCallable = false, hasObject = false, hasArray = false, hasString = false,
                hasInt = false, hasFloat = false, hasBool = false, hasFalse = false, hasTrue = false,
                hasVoid = false, hasNever = false, hasMixed = false;
        for (String raw : body.split("[|]", -1)) {
            String part = raw.startsWith("?") ? raw.substring(1) : raw;
            if (part.length() < raw.length()) nullable = true;
            switch (part) {
                case "null" -> nullable = true;
                case "mixed" -> hasMixed = true;
                case "iterable" -> { if (!classes.contains("Traversable")) classes.add("Traversable"); hasArray = true; }
                case "callable" -> hasCallable = true;
                case "object" -> hasObject = true;
                case "array" -> hasArray = true;
                case "string" -> hasString = true;
                case "int" -> hasInt = true;
                case "float" -> hasFloat = true;
                case "bool" -> hasBool = true;
                case "false" -> hasFalse = true;
                case "true" -> hasTrue = true;
                case "void" -> hasVoid = true;
                case "never" -> hasNever = true;
                case "static" -> hasStatic = true;
                default -> {
                    String resolved = resolveTypeName(ctx, part, scope);
                    if (!classes.contains(resolved)) classes.add(resolved);
                }
            }
        }
        if (hasMixed) return "mixed";
        if (hasTrue && hasFalse) { hasBool = true; hasTrue = false; hasFalse = false; }
        java.util.List<String> parts = new java.util.ArrayList<>(classes);
        if (hasStatic) parts.add(reflection ? "static" : resolveTypeName(ctx, "static", scope));
        if (hasCallable) parts.add("callable");
        if (hasObject) parts.add("object");
        if (hasArray) parts.add("array");
        if (hasString) parts.add("string");
        if (hasInt) parts.add("int");
        if (hasFloat) parts.add("float");
        if (hasBool) parts.add("bool");
        else if (hasFalse) parts.add("false");
        else if (hasTrue) parts.add("true");
        if (hasVoid) parts.add("void");
        if (hasNever) parts.add("never");
        if (parts.isEmpty()) return nullable ? "null" : type;
        if (nullable) {
            return parts.size() == 1 && !(reflection && parts.getFirst().contains("&"))
                    ? "?" + parts.getFirst() : String.join("|", parts) + "|null";
        }
        return String.join("|", parts);
    }

    private static String resolveTypeName(B1RequestContext ctx, String bare, String scope) {
        B1RequestContext.ClassDef self = scope == null ? null : ctx.classDefinition(scope);
        B1RequestContext.ClassDef resolved = switch (bare) {
            case "self" -> self;
            case "parent" -> self == null ? null : self.parent();
            case "static" -> self == null ? null : ctx.calledClassOrNull();
            default -> null;
        };
        String name = resolved == null ? bare : resolved.name();
        int nul = name.indexOf('\0');
        return nul >= 0 ? name.substring(0, nul) : name;
    }

    /**
     * The value as the type accepts it (coerced in weak mode), or {@link #REJECT}. scope is the folded class self
     * names (null outside a class); static is the running call's called class.
     */
    @HotPath
    static Object accept(B1RequestContext ctx, Object value, String type, boolean strict, String scope) {
        switch (type) {
            case "mixed": return value;
            case "int", "string", "array", "callable": {
                Object coerced = B1Frame.scalar(ctx, value, type, strict);
                return coerced == null ? REJECT : coerced;
            }
            default: break;
        }
        return accept(ctx, value, ctx.parsedType(type), strict, scope);
    }
    /**
     * {@link #accept} of a type parsed already (a call site's, by its type id: no lookup by the type's text), in
     * zend_check_type's order: a member that takes the value's kind as it is (ZEND_TYPE_CONTAINS_CODE: int, float,
     * string, bool/true/false, array/iterable, object) accepts it before anything else is tested; an object (or a
     * closure) is then tested against the class members, as instanceof tests them ({@link
     * B1RequestContext#instanceOfAt}, by symbol id), and the members decided by name; any other value against
     * callable (zend_is_callable, which may autoload, runs only then); last, scalar coercion.
     */
    @HotPath
    static Object accept(B1RequestContext ctx, Object value, Parsed parsed, boolean strict, String scope) {
        if (parsed.mixed) return value;
        String scalar = parsed.scalar;
        if (scalar != null) {
            Object coerced = B1Frame.scalar(ctx, value, scalar, strict);
            return coerced == null ? REJECT : coerced;
        }
        if (value == null) return parsed.acceptsNull ? null : REJECT;
        // kind() only when an exact member can take the value: a class, ?Class or self type has none
        int exact = parsed.exact;
        if (exact != 0 && (exact & kind(value)) != 0) return value;
        if (value instanceof B1Object || value instanceof B1Closure) {
            if (objectMember(ctx, value, parsed, scope)) return value;
        } else if ((parsed.named & CALLABLE) != 0 && ctx.isCallable(value)) return value;
        int mask = parsed.mask;
        if (mask == 0 || !(value instanceof Long || value instanceof Double || value instanceof Boolean
                || value instanceof B1Bytes || value instanceof String || value instanceof B1Object)) return REJECT;
        // int to float is allowed in strict mode too
        if ((mask & FLOAT) != 0 && value instanceof Long l) return (double) l;
        if (strict) return REJECT;
        return weak(ctx, value, mask);
    }

    /** The kind of a value (not null) as a type's exact members take it ({@link Parsed#exact}). */
    private static int kind(Object value) {
        if (value instanceof B1Bytes || value instanceof String) return K_STRING;
        if (value instanceof Long) return K_INT;
        if (value instanceof B1Object || value instanceof B1Closure) return K_OBJECT;
        if (value instanceof Boolean b) return b ? K_TRUE : K_FALSE;
        if (value instanceof B1Array) return K_ARRAY;
        if (value instanceof Double) return K_FLOAT;
        return K_OTHER;
    }
    /** An object or a closure that no exact member takes: of a class member, else of a member decided by name. */
    private static boolean objectMember(B1RequestContext ctx, Object value, Parsed parsed, String scope) {
        int single = parsed.singleClass;
        if (single >= 0) return B1RequestContext.instanceOfAt(ctx, value, single);
        for (int symbol : parsed.classSymbols) if (B1RequestContext.instanceOfAt(ctx, value, symbol)) return true;
        return parsed.named != 0 && namedMember(ctx, value, parsed, scope);
    }
    /** The members {@link #matches} decides by name (an intersection, self, parent, iterable, callable, static) for
     * an object or a closure: none has a side effect there, so their order does not matter. */
    private static boolean namedMember(B1RequestContext ctx, Object value, Parsed parsed, String scope) {
        int named = parsed.named;
        if ((named & INTERSECTION) != 0)
            for (String part : parsed.intersections) if (matchesIntersection(ctx, value, part, scope)) return true;
        if ((named & SELF) != 0 && matches(ctx, value, "self", scope)) return true;
        if ((named & PARENT) != 0 && matches(ctx, value, "parent", scope)) return true;
        if ((named & ITERABLE) != 0 && matches(ctx, value, "iterable", scope)) return true;
        if ((named & CALLABLE) != 0 && ctx.isCallable(value)) return true;
        return (named & STATIC) != 0 && matches(ctx, value, "static", scope);
    }

    /** An intersection type (A&B, or (A&B) inside a DNF union): the value is of every member. */
    private static boolean matchesIntersection(B1RequestContext ctx, Object value, String part, String scope) {
        String intersection = part.startsWith("(") ? part.substring(1, part.length() - 1) : part;
        for (String member : intersection.split("&")) if (!matches(ctx, value, member, scope)) return false;
        return true;
    }

    /** Scalar coercion bits ({@link Parsed#mask}). */
    private static final int INT = 1, FLOAT = 2, STRING = 4, BOOL = 8;
    /** Value kinds an exact member takes as they are ({@link Parsed#exact}, {@link #kind}); K_OTHER: a resource. */
    private static final int K_INT = 1, K_FLOAT = 2, K_STRING = 4, K_TRUE = 8, K_FALSE = 16, K_ARRAY = 32,
            K_OBJECT = 64, K_OTHER = 128;
    /** Members decided by name for an object ({@link Parsed#named}); callable for any value. */
    private static final int INTERSECTION = 1, SELF = 2, PARENT = 4, ITERABLE = 8, CALLABLE = 16, STATIC = 32;

    /**
     * A declared type parsed once (a context keeps one per type text, {@link B1RequestContext#parsedType}, and per
     * type id, {@link B1RequestContext#parsedTypeAt}): its text, whether it accepts null, the value kinds its
     * keyword members take as they are (exact: int, float, string, bool, true, false, array and iterable, object;
     * mixed takes every kind), the symbol ids of its plain class members in the context's registry (their class
     * table slots; singleClass the one when it is the only member an object can still match, else -1), the members
     * {@link #matches} decides by name (named; the intersections as written), and its scalar members' coercion bits.
     * Immutable.
     */
    static final class Parsed {
        final String text;
        /** The whole type is int, string, array or callable (B1Frame.scalar decides it), else null. */
        final String scalar;
        final boolean mixed, never;
        final boolean acceptsNull;
        final int mask;
        final int exact;
        final int[] classSymbols;
        final int singleClass;
        final int named;
        final String[] intersections;
        Parsed(String type, pl.codeloom.php.b1.B1Symbols registry) {
            text = type;
            scalar = switch (type) {
                case "int" -> "int";
                case "string" -> "string";
                case "array" -> "array";
                case "callable" -> "callable";
                default -> null;
            };
            mixed = type.equals("mixed");
            never = type.equals("never");
            boolean nullable = type.startsWith("?");
            String body = nullable ? type.substring(1) : type;
            String[] parts = body.indexOf('|') >= 0 ? body.split("\\|") : new String[]{body};
            int bits = 0, kinds = 0, byName = 0, classes = 0, intersected = 0;
            int[] symbols = new int[parts.length];
            String[] intersecting = new String[parts.length];
            for (String p : parts) {
                if (p.equals("null") || p.equals("mixed")) nullable = true;
                bits |= scalarBit(p);
                if (p.indexOf('&') >= 0) {
                    byName |= INTERSECTION;
                    intersecting[intersected++] = p;
                } else if (keyword(p)) {
                    kinds |= exactKinds(p);
                    byName |= namedBit(p);
                } else symbols[classes++] = registry.of(AsciiCase.lower(p.startsWith("\\") ? p.substring(1) : p));
            }
            acceptsNull = nullable;
            mask = bits;
            exact = kinds;
            named = byName;
            classSymbols = java.util.Arrays.copyOf(symbols, classes);
            singleClass = classes == 1 && byName == 0 ? symbols[0] : -1;
            intersections = java.util.Arrays.copyOf(intersecting, intersected);
        }
        /** The value kinds a keyword member takes as they are. */
        private static int exactKinds(String part) {
            return switch (part) {
                case "int" -> K_INT;
                case "float" -> K_FLOAT;
                case "string" -> K_STRING;
                case "bool" -> K_TRUE | K_FALSE;
                case "true" -> K_TRUE;
                case "false" -> K_FALSE;
                case "array", "iterable" -> K_ARRAY;
                case "object" -> K_OBJECT;
                case "mixed" -> K_INT | K_FLOAT | K_STRING | K_TRUE | K_FALSE | K_ARRAY | K_OBJECT | K_OTHER;
                default -> 0;
            };
        }
        /** A keyword member {@link #matches} decides by name for an object (callable for any value). */
        private static int namedBit(String part) {
            return switch (part) {
                case "self" -> SELF;
                case "parent" -> PARENT;
                case "iterable" -> ITERABLE;
                case "callable" -> CALLABLE;
                case "static" -> STATIC;
                default -> 0;
            };
        }
        /** The members {@link #matches} decides by name (every other one names a class). */
        private static boolean keyword(String part) {
            return switch (part) {
                case "int", "float", "string", "bool", "false", "true", "array", "callable", "iterable", "object",
                     "mixed", "null", "void", "never", "self", "parent", "static" -> true;
                default -> false;
            };
        }
    }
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
    @HotPath
    private static boolean matches(B1RequestContext ctx, Object value, String part, String scope) {
        if (part.indexOf('&') >= 0) return matchesIntersection(ctx, value, part, scope);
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
                return ctx.instanceOf(value, lower);
            }
        }
    }
}
