package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.ir.IrUnit;

import java.util.ArrayList;
import java.util.List;

final class B1ReflectionParameter extends B1Reflection {
    private final B1ReflectionFunction fn;
    private final int position;
    private final IrUnit.Param param;

    B1ReflectionParameter(B1ReflectionFunction fn, int position) {
        super(fn.params.get(position).name(), fn.declaring);
        this.fn = fn;
        this.position = position;
        this.param = fn.params.get(position);
    }
    @Override String kind() { return "ReflectionParameter"; }
    @Override Object held() { return fn.held(); }
    @Override int target() { return 32; }
    @Override List<IrUnit.Attribute> attributes() { return param.attributes(); }
    @Override Object query(B1RequestContext ctx, String op, Args args) {
        return switch (op) {
            case "getPosition" -> (long)position;
            case "getType" -> B1ReflectionType.of(ctx, param.type(), declaring);
            case "hasType" -> param.type() != null;
            case "isOptional" -> position >= fn.required;
            case "isDefaultValueAvailable" -> available();
            case "getDefaultValue" -> ctx.classRuntime.evaluate(defaultExpr(ctx), declaring == null ? null : declaring.lower());
            case "isDefaultValueConstant" -> constantName(defaultExpr(ctx)) != null;
            case "getDefaultValueConstantName" -> {
                String constant = constantName(defaultExpr(ctx));
                yield constant == null ? null : bytes(constant);
            }
            case "allowsNull" -> B1ReflectionType.nullable(param.type());
            case "isPassedByReference" -> param.byRef();
            case "isVariadic" -> param.variadic();
            case "isPromoted" -> declaring != null && fn.name.equalsIgnoreCase("__construct")
                    && declaring.link().promoted.contains(name);
            case "getDeclaringFunction" -> fn.closure != null && fn.closure.fake && declaring != null
                    ? B1ReflectionFunction.method(ctx, declaring, fn.name).object(ctx) : fn.object(ctx);
            case "__toString" -> bytes(format(ctx));
            default -> super.query(ctx, op, args);
        };
    }
    String format(B1RequestContext ctx) {
        String type = B1ReflectionType.spelling(ctx, param.type(), declaring);
        String suffix = "";
        if (available()) {
            String text = constantText(param.defaultValue());
            if (text == null) {
                Object value = ctx.classRuntime.evaluate(param.defaultValue(), declaring == null ? null : declaring.lower());
                try { text = formatValue(value, fn.isInternal()); } finally { B1Object.release(ctx, value); }
            }
            suffix = " = " + text;
        }
        return "Parameter #" + position + " [ <" + (position >= fn.required ? "optional" : "required") + "> "
                + (type == null ? "" : type + " ") + (param.byRef() ? "&" : "") + (param.variadic() ? "..." : "")
                + "$" + name + suffix + " ]";
    }
    private boolean available() { return position >= fn.required && param.defaultValue() != null; }
    private IrUnit.Expr defaultExpr(B1RequestContext ctx) {
        if (!available()) throw failure(ctx, "Internal error: Failed to retrieve the default value");
        return param.defaultValue();
    }
    private static String constantName(IrUnit.Expr expr) {
        return switch (expr) {
            case IrUnit.Constant(String n, String fallback) -> n;
            case IrUnit.ClassConstant(IrUnit.Literal(Object cls), String n, IrUnit.Expr d) when d == null -> cls + "::" + n;
            default -> null;
        };
    }
    static String constantText(IrUnit.Expr expr) {
        return switch (expr) {
            case IrUnit.Constant(String n, String fallback) -> n;
            case IrUnit.ClassConstant(IrUnit.Literal(Object cls), String n, IrUnit.Expr d) when d == null -> {
                String c = cls.toString();
                yield (c.indexOf('\\') >= 0 && !c.startsWith("\\") ? "\\" + c : c) + "::" + n;
            }
            default -> null;
        };
    }
    static String formatValue(Object value, boolean internal) {
        if (value == null) return internal ? "null" : "NULL";
        if (value instanceof B1Array a) {
            List<String> entries = new ArrayList<>();
            for (int i = 0; i < a.size(); i++) entries.add(formatValue(a.keyAt(i), internal) + " => " + formatValue(a.valueAt(i), internal));
            return "[" + String.join(", ", entries) + "]";
        }
        if (value instanceof String || value instanceof B1Bytes)
            return internal ? "\"" + value + "\"" : "'" + value + "'";
        return value.toString();
    }
}
