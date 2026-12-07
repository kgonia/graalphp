package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.b1.runtime.B1RequestContext.ClassDef;
import pl.codeloom.php.ir.AsciiCase;
import pl.codeloom.php.ir.IrUnit;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.List;

final class B1ReflectionAttribute extends B1Reflection {
    private final IrUnit.Attribute attribute;
    private final int location;
    private final boolean repeated;

    private B1ReflectionAttribute(IrUnit.Attribute attr, ClassDef scope, int target, boolean repeated) {
        super(attr.name(), scope);
        this.attribute = attr;
        this.location = target;
        this.repeated = repeated;
    }
    @Override String kind() { return "ReflectionAttribute"; }

    static B1Array select(B1RequestContext ctx, B1Reflection source, String display, Args args) {
        long flags = args.get(1) == null ? 0 : (Long)args.get(1);
        if (flags != 0 && flags != 2) throw ctx.error("ValueError", display
                + "(): Argument #2 ($flags) must be a valid attribute filter flag");
        String filter = args.get(0) == null ? null : args.text(0);
        ClassDef base = null;
        if (flags == 2 && filter != null) {
            base = ctx.classRuntime.lookup(filter, true);
            if (base == null) throw ctx.error("Error", "Class \"" + filter + "\" not found");
        }
        List<IrUnit.Attribute> list = source.attributes();
        String exact = filter == null ? null : AsciiCase.lower(filter);
        Map<String, Integer> counts = new HashMap<>();
        for (IrUnit.Attribute a : list) counts.merge(AsciiCase.lower(a.name()), 1, Integer::sum);
        B1Array result = new B1Array(list.size());
        try {
            for (IrUnit.Attribute a : list) {
                if (base != null) {
                    ClassDef actual = ctx.classRuntime.lookup(a.name(), true);
                    if (actual == null || !actual.isA(base)) continue;
                } else if (exact != null && !a.is(exact)) continue;
                boolean repeated = counts.get(AsciiCase.lower(a.name())) > 1;
                insert(ctx, result, null, new B1ReflectionAttribute(a, source.declaring, source.target(), repeated).object(ctx));
            }
            return result;
        } catch (Throwable ex) { result.release(ctx); throw ex; }
    }

    private B1Array arguments(B1RequestContext ctx) {
        B1Array values = new B1Array(0);
        try {
            for (IrUnit.AttributeArg arg : attribute.args()) {
                if (arg.declined() != null) throw ctx.unsupported("attribute argument " + arg.declined());
                insert(ctx, values, arg.name(), ctx.classRuntime.evaluate(arg.value(), declaring == null ? null : declaring.lower()));
            }
            return values;
        } catch (Throwable ex) { values.release(ctx); throw ex; }
    }
    @Override Object query(B1RequestContext ctx, String op, Args args) {
        return switch (op) {
            case "getArguments" -> arguments(ctx);
            case "getTarget" -> (long)location;
            case "isRepeated" -> repeated;
            case "newInstance" -> instantiate(ctx);
            case "__toString" -> bytes(format(ctx));
            default -> super.query(ctx, op, args);
        };
    }

    private String format(B1RequestContext ctx) {
        List<IrUnit.AttributeArg> args = attribute.args();
        if (args.isEmpty()) return "Attribute [ " + name + " ]\n";
        StringBuilder sb = new StringBuilder("Attribute [ ").append(name).append(" ] {\n  - Arguments [")
                .append(args.size()).append("] {\n");
        for (int i = 0; i < args.size(); i++) {
            IrUnit.AttributeArg arg = args.get(i);
            if (arg.declined() != null) throw ctx.unsupported("attribute argument " + arg.declined());
            String text = B1ReflectionParameter.constantText(arg.value());
            if (text == null) {
                Object val = ctx.classRuntime.evaluate(arg.value(), declaring == null ? null : declaring.lower());
                try { text = B1ReflectionParameter.formatValue(val, false); } finally { B1Object.release(ctx, val); }
            }
            sb.append("    Argument #").append(i).append(" [ ")
                    .append(arg.name() == null ? text : arg.name() + " = " + text).append(" ]\n");
        }
        return sb.append("  }\n}\n").toString();
    }

    private Object instantiate(B1RequestContext ctx) {
        ClassDef cls = ctx.classRuntime.lookup(name, true);
        if (cls == null) throw ctx.error("Error", "Attribute class \"" + name + "\" not found");
        int flags = builtinTargets(cls.lower());
        if (flags == 0) {
            IrUnit.Attribute marker = cls.link().decl == null ? null : cls.link().decl.attributes.stream()
                    .filter(a -> a.is("attribute")).findFirst().orElse(null);
            if (marker == null) throw ctx.error("Error", "Attempting to use non-attribute class \"" + name + "\" as attribute");
            flags = 127;
            if (!marker.args().isEmpty()) {
                Object value = ctx.classRuntime.evaluate(marker.args().getFirst().value(), cls.lower());
                try {
                    if (!(value instanceof Long n)) throw ctx.error("Error", "Attribute \"Attribute\" flags must be int");
                    flags = n.intValue();
                } finally { B1Object.release(ctx, value); }
            }
        }
        if ((flags & location) == 0) throw ctx.error("Error", "Attribute \"" + name + "\" cannot target "
                + targets(location) + " (allowed targets: " + targets(flags) + ")");
        if (repeated && (flags & 128) == 0) throw ctx.error("Error", "Attribute \"" + name + "\" must not be repeated");
        // a validator's error #[\DelayedTargetValidation] kept from compile time
        if (attribute.validationError() != null) throw ctx.error("Error", attribute.validationError());
        B1Array values = arguments(ctx);
        try { return B1ReflectionClass.construct(ctx, cls, values, attribute); } finally { values.release(ctx); }
    }

    static int builtinTargets(String lower) {
        return pl.codeloom.php.ir.PhpIrLowerer.internalAttributeTargets(lower);
    }

    private static String targets(int flags) {
        List<String> names = List.of("class", "function", "method", "property", "class constant", "parameter", "constant");
        List<String> selected = new ArrayList<>();
        for (int i = 0; i < names.size(); i++) if ((flags & (1 << i)) != 0) selected.add(names.get(i));
        return String.join(", ", selected);
    }
}
