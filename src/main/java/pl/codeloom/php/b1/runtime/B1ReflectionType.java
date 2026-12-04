package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.b1.runtime.B1RequestContext.ClassDef;

import java.util.Set;

final class B1ReflectionType extends B1Reflection {
    private static final Set<String> BUILTIN = Set.of("int", "float", "string", "bool", "array", "callable",
            "iterable", "object", "mixed", "void", "null", "never", "false", "true");
    private final String text;

    private B1ReflectionType(String text) {
        super(text.startsWith("?") ? text.substring(1) : text, null);
        this.text = text;
    }
    static String spelling(B1RequestContext ctx, String type, ClassDef scope) {
        return B1Types.reflectionName(ctx, type, scope == null ? null : scope.lower());
    }
    static Object of(B1RequestContext ctx, String type, ClassDef scope) {
        return type == null ? null : new B1ReflectionType(spelling(ctx, type, scope)).object(ctx);
    }
    static boolean nullable(String text) {
        return text == null || text.startsWith("?") || text.equals("mixed") || text.equals("null")
                || java.util.Arrays.asList(text.split("\\|")).contains("null");
    }
    @Override String kind() {
        return text.contains("|") ? "ReflectionUnionType" : text.contains("&") ? "ReflectionIntersectionType" : "ReflectionNamedType";
    }
    @Override Object query(B1RequestContext ctx, String op, Args args) {
        return switch (op) {
            case "allowsNull" -> nullable(text);
            case "__toString" -> bytes(text);
            case "isBuiltin" -> BUILTIN.contains(name);
            case "getTypes" -> {
                B1Array result = new B1Array(0);
                for (String part : text.split(text.contains("|") ? "\\|" : "&")) {
                    String bare = part.startsWith("(") ? part.substring(1, part.length() - 1) : part;
                    insert(ctx, result, null, new B1ReflectionType(bare).object(ctx));
                }
                yield result;
            }
            default -> super.query(ctx, op, args);
        };
    }
}
