package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.b1.runtime.B1RequestContext.ClassDef;
import pl.codeloom.php.ir.AsciiCase;
import pl.codeloom.php.ir.IrUnit;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

final class B1ReflectionClass extends B1Reflection {
    final ClassDef cls;
    final Object instance;

    B1ReflectionClass(ClassDef cls, Object instance) {
        super(cls.name(), cls);
        this.cls = cls;
        this.instance = instance;
    }
    @Override String kind() { return instance == null ? "ReflectionClass" : "ReflectionObject"; }
    @Override Object held() { return instance; }
    @Override int target() { return 1; }
    @Override List<IrUnit.Attribute> attributes() {
        if (cls.link().decl != null) return cls.link().decl.attributes;
        int flags = B1ReflectionAttribute.builtinTargets(cls.lower());
        return flags == 0 ? List.of() : List.of(new IrUnit.Attribute("Attribute",
                List.of(new IrUnit.AttributeArg(null, new IrUnit.Literal((long)flags), null)), null));
    }
    @Override int modifiers() {
        return (cls.isAbstract() && !cls.isInterface() && !cls.isTrait() ? 64 : 0)
                | ((cls.link().flags & B1Linkage.FINAL) != 0 ? 32 : 0) | (cls.isReadonly() ? 65536 : 0);
    }
    @Override Object query(B1RequestContext ctx, String op, Args args) {
        B1Linkage link = cls.link();
        return switch (op) {
            case "__toString" -> bytes(format(ctx));
            case "isInterface" -> cls.isInterface();
            case "isTrait" -> cls.isTrait();
            case "isEnum" -> cls.isEnum();
            case "isReadOnly" -> cls.isReadonly();
            case "isAbstract" -> cls.isAbstract() || !link.abstracts.isEmpty();
            case "isAnonymous" -> name.contains("@anonymous\0");
            case "isIterable", "isIterateable" -> cls.isA("traversable") && !cls.isAbstract() && !cls.isInterface();
            case "isInternal" -> link.decl == null;
            case "isUserDefined" -> link.decl != null;
            case "getExtensionName" -> {
                String ext = extensionOfClass(cls);
                yield ext == null ? false : bytes(ext);
            }
            case "isInstantiable", "isCloneable" -> {
                B1Callable fn = cls.methods().get(op.equals("isCloneable") ? "__clone" : "__construct");
                yield !(cls.isAbstract() || cls.isInterface() || cls.isTrait() || fn != null && fn.visibility != 1
                        || cls.lower().equals("generator") || op.equals("isCloneable") && cls.link().throwable
                        || op.equals("isInstantiable") && cls.lower().equals("closure"));
            }
            case "getFileName" -> cls.declaration() == null ? false : bytes(cls.declaration().file());
            case "getStartLine" -> cls.declaration() == null ? false : (long)cls.declaration().line();
            case "getEndLine" -> link.decl == null ? false : (long)link.decl.endLine;
            case "getParentClass" -> cls.parent() == null ? false : reflect(ctx, cls.parent());
            case "isInstance" -> ctx.instanceOf(args.get(0), cls.lower());
            case "implementsInterface", "isSubclassOf" -> related(ctx, op, args.get(0));
            case "getInterfaces", "getInterfaceNames", "getTraits", "getTraitNames" -> relatedClasses(ctx, op);
            case "getConstructor" -> link.methodNames.containsKey("__construct")
                    ? B1ReflectionFunction.method(ctx, cls, "__construct").object(ctx) : null;
            case "hasMethod" -> link.methodNames.containsKey(AsciiCase.lower(args.text(0)));
            case "getMethod" -> getMethod(ctx, args.text(0)).object(ctx);
            case "getMethods" -> methods(ctx, args);
            case "hasProperty" -> property(ctx, args.text(0)) != null;
            case "getProperty" -> {
                B1ReflectionMember p = property(ctx, args.text(0));
                if (p == null) throw missing(ctx, args.text(0));
                yield p.object(ctx);
            }
            case "getProperties", "getStaticProperties", "getDefaultProperties" -> properties(ctx, op, args);
            case "getStaticPropertyValue", "setStaticPropertyValue" -> staticProperty(ctx, op, args);
            case "hasConstant" -> link.constants.containsKey(args.text(0));
            case "getConstant", "getReflectionConstant" -> {
                B1Linkage.ConstDef c = link.constants.get(args.text(0));
                if (c == null) {
                    if (op.equals("getConstant")) ctx.diagnostic("Deprecated", "ReflectionClass::getConstant() for a non-existent constant is deprecated, use ReflectionClass::hasConstant() to check if the constant exists");
                    yield false;
                }
                yield op.equals("getConstant") ? B1Object.retain(ctx.classRuntime.value(c))
                        : B1ReflectionMember.constant(ctx, cls, c.name()).object(ctx);
            }
            case "getConstants", "getReflectionConstants" -> constants(ctx, op, args);
            case "newInstance", "newInstanceArgs" -> {
                B1Array values = op.equals("newInstanceArgs") ? args.array(0) : args.pack(ctx, 0);
                try { yield construct(ctx, cls, values, null); } finally { values.release(ctx); }
            }
            case "newInstanceWithoutConstructor" -> {
                if (link.decl == null && (cls.lower().equals("closure") || cls.lower().equals("generator")
                        || cls.lower().equals("fiber") || (link.flags & B1Linkage.FINAL) != 0 && link.internalObject))
                    throw failure(ctx, "Class " + name + " is an internal class marked as final that cannot be instantiated without invoking its constructor");
                B1Object obj = ctx.allocate(cls.lower(), name);
                obj.constructing = false;
                yield obj;
            }
            default -> super.query(ctx, op, args);
        };
    }

    private boolean related(B1RequestContext ctx, String op, Object value) {
        boolean iface = op.equals("implementsInterface");
        ClassDef other;
        if (value instanceof B1Object obj && state(ctx, obj) instanceof B1ReflectionClass r) other = r.cls;
        else {
            other = ctx.classRuntime.lookup(value.toString(), true);
            if (other == null) throw failure(ctx, (iface ? "Interface" : "Class") + " \"" + value + "\" does not exist");
        }
        if (iface && !other.isInterface()) throw failure(ctx, other.name() + " is not an interface");
        return cls.isA(other) && (iface || cls != other);
    }
    private B1Array relatedClasses(B1RequestContext ctx, String op) {
        boolean names = op.endsWith("Names");
        List<String> items = op.startsWith("getTrait") ? cls.link().traitNames : cls.link().interfaceNames;
        B1Array result = new B1Array(items.size());
        for (String n : items) insert(ctx, result, names ? null : n, names ? bytes(n) : reflect(ctx, classOf(ctx, n)));
        return result;
    }
    private B1ReflectionFunction getMethod(B1RequestContext ctx, String name) {
        if (instance instanceof B1Closure c && name.equalsIgnoreCase("__invoke")) return B1ReflectionFunction.closureMethod(cls, c);
        return B1ReflectionFunction.method(ctx, cls, name);
    }
    private B1Array methods(B1RequestContext ctx, Args args) {
        B1Array result = new B1Array(0);
        for (String n : cls.link().methodNames.values()) {
            if (cls.lower().equals("closure") && instance == null && n.equals("__invoke")) continue;
            if (n.startsWith("$")) continue; // a property hook ($name::get) is no method of the class
            B1ReflectionFunction m = getMethod(ctx, n);
            if ((m.declaring == cls || (m.modifiers() & 4) == 0) && args.matches(m.modifiers()))
                insert(ctx, result, null, m.object(ctx));
        }
        return result;
    }
    private B1Array constants(B1RequestContext ctx, String op, Args args) {
        B1Array result = new B1Array(0);
        for (B1Linkage.ConstDef c : cls.link().constants.values()) {
            if (!args.matches(c.visibility() | (c.isFinal() ? 32 : 0))) continue;
            if (op.equals("getConstants")) result.put(ctx, bytes(c.name()), ctx.classRuntime.value(c));
            else insert(ctx, result, null, B1ReflectionMember.constant(ctx, cls, c.name()).object(ctx));
        }
        return result;
    }
    B1ReflectionMember property(B1RequestContext ctx, String n) {
        return B1ReflectionMember.find(ctx, cls, instance instanceof B1Object obj ? obj : null, n);
    }
    private B1Thrown missing(B1RequestContext ctx, String n) { return failure(ctx, "Property " + name + "::$" + n + " does not exist"); }
    private Object staticProperty(B1RequestContext ctx, String op, Args args) {
        String n = args.text(0);
        B1ReflectionMember p = property(ctx, n);
        if (p == null || !p.isStatic()) {
            if (op.equals("getStaticPropertyValue") && args.count > 1) return B1Object.retain(args.get(1));
            if (op.equals("setStaticPropertyValue")) throw failure(ctx, "Class " + name + " does not have a property named " + n);
            throw missing(ctx, n);
        }
        B1Ref slot = ctx.reflectedStatic(p.declaring, n);
        if (op.equals("getStaticPropertyValue")) return B1Object.retain(slot.readProperty(ctx));
        slot.setReflected(ctx, args.get(1));
        return null;
    }
    private B1Array properties(B1RequestContext ctx, String op, Args args) {
        Set<String> names = new LinkedHashSet<>();
        for (ClassDef d = cls; d != null; d = d.parent())
            names.addAll(d.link().decl == null ? d.props() : d.link().ownProperties);
        if (instance instanceof B1Object obj && op.equals("getProperties")) names.addAll(obj.dynamicNames());
        B1Array result = new B1Array(0);
        try {
            for (int pass = 0; pass < (op.equals("getDefaultProperties") ? 2 : 1); pass++) {
                for (String n : names) {
                    B1ReflectionMember p = property(ctx, n);
                    if (p == null) continue;
                    if (op.equals("getProperties")) {
                        if (args.matches(p.modifiers())) insert(ctx, result, null, p.object(ctx));
                    } else if (op.equals("getStaticProperties")) {
                        if (p.isStatic()) {
                            B1Ref ref = ctx.reflectedStatic(p.declaring, n);
                            if (ref.defined()) result.put(ctx, bytes(n), ref.get());
                        }
                    } else if (p.isStatic() == (pass == 0) && p.hasDefault())
                        result.put(ctx, bytes(n), ctx.classRuntime.propertyDefault(p.prop.initial()));
                }
            }
            return result;
        } catch (Throwable ex) { result.release(ctx); throw ex; }
    }

    static B1Object construct(B1RequestContext ctx, ClassDef cls, B1Array args, IrUnit.Attribute attribute) {
        B1Object obj = ctx.allocate(cls.lower(), cls.name());
        try {
            B1Callable ctor = cls.methods().get("__construct");
            if (attribute == null && ctor == null && args.size() != 0) throw failure(ctx, "Class " + cls.name()
                    + " does not have a constructor, so you cannot pass any constructor arguments");
            if (ctor != null) {
                if (attribute != null && ctor.visibility != 1)
                    throw ctx.error("Error", "Call to " + (ctor.visibility == 4 ? "private " : "protected ")
                            + cls.name() + "::__construct() from global scope");
                if (ctor.visibility != 1) throw failure(ctx, "Access to non-public constructor of class " + cls.name());
                Object result = ctx.callReflected(ctor, obj, null, args, attribute == null ? null : attribute.at());
                B1Object.release(ctx, result);
            }
            obj.constructing = false;
            return obj;
        } catch (Throwable ex) { B1Thrown.propagate(B1Thrown.released(ctx, obj, ex)); throw ex; }
    }

    private String format(B1RequestContext ctx) {
        B1Linkage link = cls.link();
        String title = instance != null ? "Object of class" : cls.isInterface() ? "Interface" : cls.isTrait() ? "Trait"
                : cls.isEnum() ? "Enum" : "Class";
        String ext = extensionOfClass(cls);
        String origin = link.decl != null ? "user" : ext == null ? "internal" : "internal:" + ext;
        boolean iterateable = !cls.isInterface() && !cls.isTrait() && cls.isA("traversable");
        int m = modifiers();
        String kw = cls.isInterface() ? "interface " : cls.isTrait() ? "trait " : cls.isEnum() ? "enum "
                : ((m & 64) != 0 || !link.abstracts.isEmpty() ? "abstract " : "")
                  + ((m & 32) != 0 ? "final " : "") + ((m & 65536) != 0 ? "readonly " : "") + "class ";
        StringBuilder head = new StringBuilder(title).append(" [ <").append(origin).append("> ")
                .append(iterateable ? "<iterateable> " : "").append(kw).append(name);
        if (cls.isBackedEnum()) head.append(": ").append(cls.backingType());
        if (cls.parent() != null) head.append(" extends ").append(cls.parent().name());
        if (!link.interfaceNames.isEmpty()) head.append(cls.isInterface() ? " extends " : " implements ")
                .append(String.join(", ", link.interfaceNames));
        head.append(" ] {\n");
        if (cls.declaration() != null && link.decl != null) {
            head.append("  @@ ").append(cls.declaration().file()).append(' ')
                    .append(cls.declaration().line()).append('-').append(link.decl.endLine).append('\n');
        }
        // _class_string: an enum's cases (if any) come in their own section (_enum_case_string), out of the constants
        int cases = 0;
        for (B1Linkage.ConstDef c : link.constants.values()) if (c.isEnumCase()) cases++;
        if (cls.isEnum() && cases > 0) {
            head.append("\n  - Enum cases [").append(cases).append("] {\n");
            for (B1Linkage.ConstDef c : link.constants.values()) {
                if (!c.isEnumCase()) continue;
                head.append("    Case ").append(c.name());
                if (cls.isBackedEnum() && ctx.classRuntime.value(c) instanceof B1Object item)
                    head.append(" = ").append(ctx.string(item.readSlow(ctx, "value", true)));
                head.append('\n');
            }
            head.append("  }\n");
        }
        head.append("\n  - Constants [").append(link.constants.size() - cases).append("] {\n");
        for (B1Linkage.ConstDef c : link.constants.values())
            if (!c.isEnumCase()) head.append("    ").append(B1ReflectionMember.constant(ctx, cls, c.name()).format(ctx));
        head.append("  }\n");
        Set<String> propNames = new LinkedHashSet<>();
        for (ClassDef d = cls; d != null; d = d.parent())
            propNames.addAll(d.link().decl == null ? d.props() : d.link().ownProperties);
        List<B1ReflectionMember> staticProps = new java.util.ArrayList<>(), instanceProps = new java.util.ArrayList<>();
        for (String pn : propNames) {
            B1ReflectionMember p = property(ctx, pn);
            if (p == null) continue;
            if (p.isStatic()) staticProps.add(p);
            else if (!p.dynamic) instanceProps.add(p);
        }
        List<B1ReflectionFunction> staticMethods = new java.util.ArrayList<>(), instanceMethods = new java.util.ArrayList<>();
        for (String mn : link.methodNames.values()) {
            if (cls.lower().equals("closure") && instance == null && mn.equals("__invoke")) continue;
            B1ReflectionFunction fn = getMethod(ctx, mn);
            if (fn.declaring != cls && (fn.modifiers() & 4) != 0) continue;
            if ((fn.modifiers() & 16) != 0) staticMethods.add(fn);
            else instanceMethods.add(fn);
        }
        head.append("\n  - Static properties [").append(staticProps.size()).append("] {\n");
        for (B1ReflectionMember p : staticProps) head.append("    ").append(p.format(ctx));
        head.append("  }\n");
        appendMethods(ctx, head, "Static methods", staticMethods);
        head.append("\n  - Properties [").append(instanceProps.size()).append("] {\n");
        for (B1ReflectionMember p : instanceProps) head.append("    ").append(p.format(ctx));
        head.append("  }\n");
        if (instance != null) {
            List<String> dyn = instance instanceof B1Object obj ? obj.dynamicNames() : List.of();
            head.append("\n  - Dynamic properties [").append(dyn.size()).append("] {\n");
            for (String dn : dyn) head.append("    Property [ <dynamic> public $").append(dn).append(" ]\n");
            head.append("  }\n");
        }
        appendMethods(ctx, head, "Methods", instanceMethods);
        return head.append("}\n").toString();
    }

    private static void appendMethods(B1RequestContext ctx, StringBuilder out, String label, List<B1ReflectionFunction> list) {
        out.append("\n  - ").append(label).append(" [").append(list.size()).append("] {\n");
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) out.append('\n');
            out.append(list.get(i).format(ctx, "    "));
        }
        out.append("  }\n");
    }
}
