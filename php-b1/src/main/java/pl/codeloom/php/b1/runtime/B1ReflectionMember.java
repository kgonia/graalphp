package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.b1.runtime.B1RequestContext.ClassDef;
import pl.codeloom.php.b1.runtime.B1RequestContext.Property;
import pl.codeloom.php.ir.IrUnit;

import java.util.List;

final class B1ReflectionMember extends B1Reflection {
    final Property prop;
    final B1Linkage.ConstDef constant;
    final boolean dynamic;
    final int visibility;

    private B1ReflectionMember(String name, ClassDef declaring, Property prop, B1Linkage.ConstDef constant,
                               int visibility, boolean dynamic) {
        super(name, declaring);
        this.prop = prop;
        this.constant = constant;
        this.visibility = visibility;
        this.dynamic = dynamic;
    }
    static B1ReflectionMember constant(B1RequestContext ctx, ClassDef cls, String name) {
        B1Linkage.ConstDef c = cls.link().constants.get(name);
        if (c == null) throw failure(ctx, "Constant " + cls.name() + "::" + name + " does not exist");
        return new B1ReflectionMember(name, ctx.classDefinition(c.owner()), null, c, c.visibility(), false);
    }
    static B1ReflectionMember property(B1RequestContext ctx, Object value, String name) {
        ClassDef cls = classOf(ctx, value);
        B1ReflectionMember p = find(ctx, cls, value instanceof B1Object o ? o : null, name);
        if (p == null) throw failure(ctx, "Property " + cls.name() + "::$" + name + " does not exist");
        return p;
    }
    static B1ReflectionMember find(B1RequestContext ctx, ClassDef cls, B1Object obj, String name) {
        Property p = cls.properties().get(name);
        if (p != null && p.isStatic() && (p.visibility() != 4 || p.owner() == null || p.owner().equals(cls.lower())))
            return new B1ReflectionMember(name, p.owner() == null ? cls : ctx.classDefinition(p.owner()), p, null, p.visibility(), false);
        B1RequestContext.MethodSites sites = cls.sites();
        for (int i = sites.names.length - 1; i >= 0; i--) {
            if (!sites.names[i].equals(name)) continue;
            Property slot = sites.declarations[i];
            String ownerKey = sites.owners[i] == null && slot != null ? slot.owner() : sites.owners[i];
            ClassDef owner = ownerKey == null ? cls : ctx.classDefinition(ownerKey);
            if (owner == cls || sites.visibility[i] != 4)
                return new B1ReflectionMember(name, owner, sites.declarations[i], null, sites.visibility[i], false);
        }
        if (obj != null && obj.dynamicNames().contains(name))
            return new B1ReflectionMember(name, cls, null, null, 1, true);
        return null;
    }
    @Override String kind() { return constant == null ? "ReflectionProperty" : "ReflectionClassConstant"; }
    @Override int target() { return constant == null ? 8 : 16; }
    @Override List<IrUnit.Attribute> attributes() {
        if (declaring.link().decl == null) return List.of();
        return constant == null ? declaring.link().propertyAttributes.getOrDefault(name, List.of())
                : declaring.link().constantAttributes.getOrDefault(name, List.of());
    }
    boolean isStatic() { return prop != null && prop.isStatic(); }
    boolean hasDefault() { return prop != null && prop.initialized(); }
    @Override int modifiers() {
        if (constant != null) return visibility | (constant.isFinal() ? 32 : 0);
        IrUnit.PropertyAccess access = prop == null ? null : prop.access();
        int set = access == null ? 0 : access.setVisibility();
        if (set == 0 && prop != null && prop.isReadonly() && visibility == 1) set = 2;
        // ZEND_ACC_PROTECTED_SET / ZEND_ACC_PRIVATE_SET (private(set) implies final), ZEND_ACC_VIRTUAL
        return visibility | (isStatic() ? 16 : 0) | (prop != null && prop.isReadonly() ? 128 : 0)
                | (set == 2 ? 2048 : set == 4 ? 4096 | 32 : 0) | (access != null && access.virtual() ? 512 : 0)
                | (access != null && access.is(IrUnit.PropertyAccess.FINAL) ? 32 : 0)
                | (access != null && access.is(IrUnit.PropertyAccess.ABSTRACT) ? 64 : 0);
    }
    @Override Object query(B1RequestContext ctx, String op, Args args) {
        return switch (op) {
            case "__toString" -> bytes(format(ctx));
            case "getType", "getSettableType" -> constant != null ? null : B1ReflectionType.of(ctx, prop == null ? null : prop.type(), declaring);
            case "hasType" -> constant == null && prop != null && prop.type() != null;
            case "isReadOnly" -> prop != null && prop.isReadonly();
            case "isDefault" -> !dynamic;
            case "isDynamic" -> dynamic;
            case "isVirtual" -> prop != null && prop.access() != null && prop.access().virtual();
            case "hasHooks" -> prop != null && prop.access() != null && (prop.access().set() || prop.access().get()
                    || prop.access().is(IrUnit.PropertyAccess.ABSTRACT_GET) || prop.access().is(IrUnit.PropertyAccess.ABSTRACT_SET));
            case "isEnumCase" -> constant != null && constant.isEnumCase();
            case "getHooks" -> {
                // ReflectionProperty::getHooks: the hooks' methods by kind, get first
                B1Array hooks = new B1Array(2);
                IrUnit.PropertyAccess access = prop == null ? null : prop.access();
                try {
                    if (access != null && (access.get() || access.is(IrUnit.PropertyAccess.ABSTRACT_GET)))
                        insert(ctx, hooks, "get", B1ReflectionFunction.method(ctx, declaring, "$" + name + "::get").object(ctx));
                    if (access != null && (access.set() || access.is(IrUnit.PropertyAccess.ABSTRACT_SET)))
                        insert(ctx, hooks, "set", B1ReflectionFunction.method(ctx, declaring, "$" + name + "::set").object(ctx));
                } catch (Throwable ex) {
                    try { hooks.release(ctx); } catch (Throwable x) { ex = B1Thrown.chain(ctx, x, ex); }
                    B1Thrown.propagate(ex);
                }
                yield hooks;
            }
            case "isProtectedSet" -> (modifiers() & 2048) != 0;
            case "isPrivateSet" -> (modifiers() & 4096) != 0;
            case "isDeprecated" -> IrUnit.Attribute.any(attributes(), "deprecated");
            case "isPromoted" -> declaring.link().promoted.contains(name);
            case "hasDefaultValue" -> hasDefault();
            case "getDefaultValue" -> hasDefault() ? B1Object.retain(ctx.classRuntime.propertyDefault(prop.initial())) : null;
            case "getRawValue", "setRawValue" -> {
                if (isStatic()) throw failure(ctx, "May not use " + op + " on static properties");
                B1Ref ref = slot(ctx, op, args);
                boolean write = op.equals("setRawValue");
                if (prop != null && prop.access() != null && prop.access().virtual()) {
                    String property = declaring.name() + "::$" + name;
                    if (write && !prop.access().set()) throw ctx.error("Error", "Property " + property + " is read-only");
                    throw ctx.error("Error", "Must not " + (write ? "write to" : "read from") + " virtual property " + property);
                }
                if (!write) yield B1Object.retain(ref.readProperty(ctx));
                ref.setReflected(ctx, args.get(1));
                yield null;
            }
            case "getValue" -> {
                if (dynamic && args.get(0) instanceof B1Object obj && obj.definition().isA(declaring))
                    yield B1Object.retain(obj.readSlow(ctx, name, false));
                if (constant != null) yield B1Object.retain(ctx.classRuntime.value(constant));
                B1Ref ref = slot(ctx, op, args);
                if (isStatic() && !ref.defined()) throw ctx.error("Error", "Typed static property " + declaring.name()
                        + "::$" + name + " must not be accessed before initialization");
                yield B1Object.retain(ref.readProperty(ctx));
            }
            case "isInitialized" -> dynamic && args.get(0) instanceof B1Object obj && obj.definition().isA(declaring)
                    ? obj.dynamicNames().contains(name) : slot(ctx, op, args).defined();
            case "setValue" -> {
                if (isStatic() && args.count == 1) ctx.diagnostic("Deprecated",
                        "Calling ReflectionProperty::setValue() with a single argument is deprecated");
                if (!isStatic() && args.count == 1) throw ctx.error("ArgumentCountError",
                        "ReflectionProperty::setValue() expects exactly 2 arguments, 1 given");
                if (!isStatic() && !(args.get(0) instanceof B1Object || args.get(0) instanceof B1Closure))
                    throw ctx.error("TypeError", "ReflectionProperty::setValue(): Argument #1 ($objectOrValue) must be of type object, "
                            + ctx.typeName(args.get(0)) + " given");
                Object value = args.get(args.count - 1);
                if (!isStatic() && args.get(0) instanceof B1Object obj && !obj.definition().isA(declaring)) {
                    obj.write(ctx, name, value);
                } else slot(ctx, op, args).setReflected(ctx, value);
                yield null;
            }
            default -> super.query(ctx, op, args);
        };
    }
    private B1Ref slot(B1RequestContext ctx, String op, Args args) {
        if (isStatic()) return ctx.reflectedStatic(declaring, name);
        if (args.get(0) == null) throw ctx.error("TypeError", "ReflectionProperty::" + op
                + "(): Argument #1 ($object) must be provided for instance properties");
        if (!(args.get(0) instanceof B1Object obj) || !obj.definition().isA(declaring))
            throw failure(ctx, "Given object is not an instance of the class this property was declared in");
        B1Ref ref = obj.reflectedSlot(ctx, name, dynamic ? null : declaring.lower());
        if (ref == null) ref = obj.reflectedSlot(ctx, name, null);
        if (ref == null) return obj.property(ctx, name);
        return ref;
    }

    String format(B1RequestContext ctx) {
        if (constant != null) {
            Object val = ctx.classRuntime.value(constant);
            String vtype = val == null ? "null" : val instanceof Boolean ? "bool" : val instanceof Long ? "int"
                    : val instanceof Double ? "float" : val instanceof String || val instanceof B1Bytes ? "string"
                    : val instanceof B1Array ? "array" : val instanceof B1Closure ? "Closure" : ctx.typeName(val);
            String vstr = val instanceof B1Array ? "Array" : val instanceof B1Object || val instanceof B1Closure ? "Object" : ctx.string(val);
            return "Constant [ " + (constant.isFinal() ? "final " : "") + visibilityName(visibility) + " " + vtype + " "
                    + name + " ] { " + vstr + " }\n";
        }
        if (dynamic) return "Property [ <dynamic> public $" + name + " ]\n";
        String mods = String.join(" ", modifierList(modifiers()));
        String type = prop == null ? null : B1ReflectionType.spelling(ctx, prop.type(), declaring);
        String suffix = hasDefault()
                ? " = " + B1ReflectionParameter.formatValue(ctx.classRuntime.propertyDefault(prop.initial()), false) : "";
        return "Property [ " + mods + (type == null ? "" : " " + type) + " $" + name + suffix + " ]\n";
    }
}
