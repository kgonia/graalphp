package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.ir.AsciiCase;
import pl.codeloom.php.ir.IrUnit;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A request's class state beyond its class table: the autoloaders (spl_autoload_register), the evaluated class
 * constants and constant-expression defaults (zend_update_class_constants), and the called class a static call hands
 * to its callee (late static binding). Everything it holds is released at the request's end.
 */
final class B1ClassRuntime {
    private final B1RequestContext ctx;
    B1ClassRuntime(B1RequestContext ctx) { this.ctx = ctx; }

    // ------------------------------------------------------------------ lookup and autoload

    /** The registered autoloaders, each held (counted) until unregistered or the request ends. */
    final List<Object> autoloaders = new ArrayList<>();
    /** Classes being autoloaded (spl_autoload_call does not recurse into the same name). */
    private final Set<String> autoloading = new HashSet<>();

    /** Classes found by name as code wrote it (any case, a leading backslash): a class, once declared, stays for the
     * request, so a found name keeps its class until the request's class table is restored ({@link #forgetNames}). */
    private String[] nameKeys = new String[64];
    private B1RequestContext.ClassDef[] nameDefs = new B1RequestContext.ClassDef[64];
    private int nameCount;
    void forgetNames() {
        if (nameKeys.length > 1024) {
            nameKeys = new String[64];
            nameDefs = new B1RequestContext.ClassDef[64];
            nameCount = 0;
        } else if (nameCount != 0) {
            java.util.Arrays.fill(nameKeys, null);
            java.util.Arrays.fill(nameDefs, null);
            nameCount = 0;
        }
    }

    /** zend_lookup_class: a declared class, else (autoload) the class the autoloaders declare for it, else null. */
    B1RequestContext.ClassDef lookup(String name, boolean autoload) {
        String[] ks = nameKeys;
        int mask = ks.length - 1;
        int s = name.hashCode() & mask;
        for (String k; (k = ks[s]) != null; s = (s + 1) & mask) {
            if (k == name || k.equals(name)) return nameDefs[s];
        }
        B1RequestContext.ClassDef def = lookupSlow(name, autoload);
        if (def != null) cacheName(name, def);
        return def;
    }
    private void cacheName(String name, B1RequestContext.ClassDef def) {
        if ((nameCount + 1) * 2 > nameKeys.length) {
            int nextCap = nameKeys.length * 2;
            String[] nk = new String[nextCap];
            B1RequestContext.ClassDef[] nd = new B1RequestContext.ClassDef[nextCap];
            int nm = nextCap - 1;
            for (int i = 0; i < nameKeys.length; i++) {
                String k = nameKeys[i];
                if (k == null) continue;
                int at = k.hashCode() & nm;
                while (nk[at] != null) at = (at + 1) & nm;
                nk[at] = k;
                nd[at] = nameDefs[i];
            }
            nameKeys = nk;
            nameDefs = nd;
        }
        int mask = nameKeys.length - 1;
        int at = name.hashCode() & mask;
        for (String k; (k = nameKeys[at]) != null; at = (at + 1) & mask) {
            if (k == name || k.equals(name)) {
                nameDefs[at] = def;
                return;
            }
        }
        nameKeys[at] = name;
        nameDefs[at] = def;
        nameCount++;
    }
    private B1RequestContext.ClassDef lookupSlow(String name, boolean autoload) {
        String lower = AsciiCase.lower(name.startsWith("\\") ? name.substring(1) : name);
        B1RequestContext.ClassDef def = ctx.classDefinition(lower);
        if (def != null || !autoload || autoloaders.isEmpty()) return def;
        if (!validName(name) || !autoloading.add(lower)) return null;
        String requested = name.startsWith("\\") ? name.substring(1) : name;
        try {
            for (Object loader : List.copyOf(autoloaders)) {
                B1Bytes arg = B1Bytes.ofUtf8(requested);
                Object result = ctx.callInternal(loader, new Object[]{arg});
                B1Object.release(ctx, result);
                def = ctx.classDefinition(lower);
                if (def != null) return def;
            }
            return null;
        } finally { autoloading.remove(lower); }
    }
    private static boolean validName(String name) {
        if (name.isEmpty()) return false;
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (!(Character.isLetterOrDigit(c) || c == '_' || c == '\\' || c >= 0x80)) return false;
        }
        return true;
    }

    /** A class as code names it: self, parent and static resolve in the running scope; a name may autoload. */
    B1RequestContext.ClassDef reference(String name, boolean autoload) {
        switch (name) {
            case "self": return scopeClass("self");
            case "parent": {
                B1RequestContext.ClassDef parent = scopeClass("parent").parent();
                if (parent == null) throw ctx.error("Error", "Cannot access \"parent\" when current class scope has no parent");
                return parent;
            }
            case "static": {
                B1RequestContext.ClassDef called = calledOrNull();
                if (called == null) throw ctx.error("Error", "Cannot access \"static\" when no class scope is active");
                return called;
            }
            default: {
                B1RequestContext.ClassDef def = lookup(name, autoload);
                if (def == null) throw ctx.error("Error", "Class \"" + (name.startsWith("\\") ? name.substring(1) : name) + "\" not found");
                return def;
            }
        }
    }
    /** The running code's class (self). */
    B1RequestContext.ClassDef scopeClass(String keyword) {
        String scope = ctx.scope();
        B1RequestContext.ClassDef def = scope == null ? null : ctx.classDefinition(scope);
        if (def == null) throw ctx.error("Error", "Cannot access \"" + keyword + "\" when no class scope is active");
        return def;
    }
    /** The running call's called class (static), or null outside a class. */
    B1RequestContext.ClassDef calledOrNull() {
        B1Frame f = ctx.frame();
        if (f != null && f.called != null) return f.called;
        String scope = ctx.scope();
        return scope == null ? null : ctx.classDefinition(scope);
    }

    // ------------------------------------------------------------------ late static binding

    /** The called class the next entered frame takes ({@link #takeCalled}). */
    private B1RequestContext.ClassDef nextCalled;
    /** A static call's called class for its callee: the named class, or (self::, parent::, static::) the caller's
     * called class (ZEND_INIT_STATIC_METHOD_CALL); a non-static method called with $this gets $this's class. */
    void prepare(B1Callable fn, B1RequestContext.ClassDef named, String ref, B1Object receiver, B1Object self) {
        if (!fn.usesCalled) return;
        if (receiver != null) nextCalled = receiver.definition();
        else if (ref.equals("self") || ref.equals("parent") || ref.equals("static")) {
            B1RequestContext.ClassDef called = self != null ? self.definition() : calledOrNull();
            nextCalled = called != null && called.isA(named) ? called : named;
        } else nextCalled = named;
    }
    /** A callable's call (call_user_func, array callbacks, 'A::f' strings): its class is the called class. */
    void prepareCallable(B1Callable fn, B1RequestContext.ClassDef called) {
        if (fn.usesCalled) nextCalled = called;
    }
    /** Sets the called class for the next entered frame (used by B1StaticSite.prepare). */
    void setNextCalled(B1RequestContext.ClassDef called) { nextCalled = called; }
    /** The prologue of a function that reads its called class. */
    void takeCalled(B1Frame frame, B1Object self) {
        B1RequestContext.ClassDef c = self != null ? self.definition()
                : nextCalled == null && frame.closure != null ? frame.closure.called : nextCalled;
        frame.setCalled(c, self);
        nextCalled = null;
    }
    /** Consumes the called class prepared for a builtin static method (usesCalled = true), or fallbackLower. */
    B1RequestContext.ClassDef takeStaticCalled(B1Object self, String fallbackLower) {
        B1RequestContext.ClassDef c = nextCalled;
        nextCalled = null;
        if (self != null) return self.definition();
        if (c != null) return c;
        B1RequestContext.ClassDef active = calledOrNull();
        if (active != null && active.isA(fallbackLower)) return active;
        return ctx.classDefinition(fallbackLower);
    }

    // ------------------------------------------------------------------ constants and constant expressions

    /** Constants evaluated by this request (their declarations' values are UNEVALUATED). */
    private final IdentityHashMap<B1Linkage.ConstDef, Object> constants = new IdentityHashMap<>();
    private final Set<B1Linkage.ConstDef> evaluating = new HashSet<>();
    /** Property defaults (and static ones) evaluated by this request. */
    private final IdentityHashMap<B1Linkage.Deferred, Object> defaults = new IdentityHashMap<>();
    /** Per-request enum case singletons and backed-value lookup tables (released on request end). */
    private final IdentityHashMap<B1RequestContext.ClassDef, EnumTable> enumTables = new IdentityHashMap<>();

    private static final class EnumTable {
        final java.util.LinkedHashMap<String, B1Object> cases = new java.util.LinkedHashMap<>();
        java.util.HashMap<Object, B1Object> byValue;
        boolean validated;
    }

    /** Returns the per-request singleton for an enum case (borrowed). */
    B1Object enumCase(B1RequestContext.ClassDef def, String caseName, boolean validateAll) {
        EnumTable table = enumTables.computeIfAbsent(def, k -> new EnumTable());
        if (validateAll && def.isBackedEnum() && !table.validated) {
            validateBackedEnum(def, table);
        }
        B1Object existing = table.cases.get(caseName);
        if (existing != null) return existing;
        B1Linkage.EnumCaseDef found = null;
        for (B1Linkage.EnumCaseDef c : def.link().enumCases) {
            if (c.name().equals(caseName)) { found = c; break; }
        }
        if (found == null) throw ctx.error("Error", "Undefined constant " + def.name() + "::" + caseName);
        Object backing = evaluateEnumBacking(def, found);
        try {
            B1Object instance = ctx.allocateEnumCase(def, found.name(), backing);
            table.cases.put(found.name(), instance);
            return instance;
        } finally {
            if (!found.evaluated()) B1Object.release(ctx, backing);
        }
    }

    void registerRestoredEnum(B1Object obj) {
        B1RequestContext.ClassDef def = obj.definition;
        EnumTable table = enumTables.computeIfAbsent(def, k -> new EnumTable());
        String caseName = null;
        for (B1Linkage.EnumCaseDef c : def.link().enumCases) {
            if (c.name().equals(obj.read("name").toString())) { caseName = c.name(); break; }
        }
        if (caseName != null) {
            B1Object.retain(obj);
            table.cases.put(caseName, obj);
        }
    }

    private Object evaluateEnumBacking(B1RequestContext.ClassDef def, B1Linkage.EnumCaseDef c) {
        String backingType = def.backingType();
        if (backingType == null) return null;
        Object val = c.evaluated() ? c.value() : evaluate(c.expr(), def.lower());
        boolean ok = "int".equals(backingType) ? val instanceof Long
                : (val instanceof B1Bytes || val instanceof String);
        if (!ok) {
            String given = ctx.typeName(val);
            if (!c.evaluated()) B1Object.release(ctx, val);
            throw ctx.error("TypeError", "Enum case type " + given + " does not match enum backing type " + backingType);
        }
        return val;
    }

    private EnumTable validateBackedEnum(B1RequestContext.ClassDef def, EnumTable table) {
        if (table.validated) return table;
        String backingType = def.backingType();
        java.util.HashMap<Object, B1Object> map = new java.util.HashMap<>();
        for (B1Linkage.EnumCaseDef c : def.link().enumCases) {
            B1Object existing = table.cases.get(c.name());
            Object backing;
            if (existing != null) {
                backing = existing.read("value");
            } else {
                backing = evaluateEnumBacking(def, c);
            }
            Object key = "int".equals(backingType) ? backing
                    : new String(B1Bytes.bytes(backing), java.nio.charset.StandardCharsets.ISO_8859_1);
            B1Object duplicate = map.get(key);
            if (duplicate != null) {
                if (existing == null && !c.evaluated()) B1Object.release(ctx, backing);
                throw ctx.error("Error", "Duplicate value in enum " + def.name() + " for cases "
                        + duplicate.read("name") + " and " + c.name());
            }
            if (existing == null) {
                try {
                    existing = ctx.allocateEnumCase(def, c.name(), backing);
                    table.cases.put(c.name(), existing);
                } finally {
                    if (!c.evaluated()) B1Object.release(ctx, backing);
                }
            }
            map.put(key, existing);
        }
        table.byValue = map;
        table.validated = true;
        return table;
    }

    /** UnitEnum::cases(): returns a new array of all enum case singletons in declaration order (owned). */
    B1Array enumCases(B1RequestContext.ClassDef def) {
        List<B1Linkage.EnumCaseDef> list = def.link().enumCases;
        B1Array result = new B1Array(list.size());
        try {
            for (B1Linkage.EnumCaseDef c : list) {
                result.append(ctx, enumCase(def, c.name(), false));
            }
        } catch (Throwable ex) {
            B1Thrown.propagate(B1Thrown.released(ctx, result, ex));
            throw ex;
        }
        return result;
    }

    /** BackedEnum::from() and BackedEnum::tryFrom(): returns owned case singleton, or null (tryFrom), or throws. */
    B1Object enumFrom(B1RequestContext.ClassDef def, Object arg, boolean tryFrom) {
        String backing = def.backingType();
        boolean strict = ctx.strict();
        String fnName = def.name() + "::" + (tryFrom ? "tryFrom" : "from");
        Object key;
        B1Bytes strVal = null;
        if ("int".equals(backing)) {
            if (arg instanceof Long) {
                key = arg;
            } else if (!strict) {
                if (arg == null) {
                    ctx.diagnostic("Deprecated", fnName + "(): Passing null to parameter #1 ($value) of type string|int is deprecated");
                    key = B1Frame.L0;
                } else {
                    Object coerced = B1Frame.scalar(ctx, arg, "int", false);
                    if (coerced == null) {
                        throw ctx.error("TypeError", fnName + "(): Argument #1 ($value) must be of type int, "
                                + ctx.argumentType(arg) + " given");
                    }
                    key = coerced;
                }
            } else {
                throw ctx.error("TypeError", fnName + "(): Argument #1 ($value) must be of type int, "
                        + ctx.argumentType(arg) + " given");
            }
        } else {
            if (arg instanceof B1Bytes || arg instanceof String) {
                strVal = B1Bytes.of(B1Bytes.bytes(arg));
            } else if (!strict) {
                if (arg == null) {
                    ctx.diagnostic("Deprecated", fnName + "(): Passing null to parameter #1 ($value) of type string|int is deprecated");
                    strVal = B1Bytes.ofUtf8("0");
                } else {
                    Object coerced = (arg instanceof Long || arg instanceof Boolean || arg instanceof Double)
                            ? ctx.integer(arg) : null;
                    if (coerced != null) {
                        strVal = B1Bytes.ofLong(((Long) coerced).longValue());
                    } else {
                        if (arg instanceof Double d && d.isNaN()) {
                            ctx.diagnostic("Warning", "unexpected NAN value was coerced to string");
                        }
                        Object strCoerced = B1Frame.scalar(ctx, arg, "string", false);
                        if (strCoerced == null) {
                            throw ctx.error("TypeError", fnName + "(): Argument #1 ($value) must be of type string|int, "
                                    + ctx.argumentType(arg) + " given");
                        }
                        strVal = B1Bytes.of(B1Bytes.bytes(strCoerced));
                    }
                }
            } else {
                throw ctx.error("TypeError", fnName + "(): Argument #1 ($value) must be of type string, "
                        + ctx.argumentType(arg) + " given");
            }
            key = new String(strVal.raw(), java.nio.charset.StandardCharsets.ISO_8859_1);
        }
        EnumTable table = enumTables.computeIfAbsent(def, k -> new EnumTable());
        validateBackedEnum(def, table);
        B1Object found = table.byValue.get(key);
        if (found != null) return (B1Object) B1Object.retain(found);
        if (tryFrom) return null;
        String shown = "int".equals(backing) ? key.toString() : "\"" + strVal + "\"";
        throw ctx.error("ValueError", shown + " is not a valid backing value for enum " + def.name());
    }

    /** Class::NAME (borrowed), with the constant's visibility checked from the running scope. */
    Object constant(B1RequestContext.ClassDef def, String name) {
        B1Linkage.ConstDef c = def.link().constant(name);
        if (c == null) throw ctx.error("Error", "Undefined constant " + def.name() + "::" + name);
        if (c.visibility() != 1 && !visibleFrom(c.visibility(), c.owner(), ctx.scope()))
            throw ctx.error("Error", "Cannot access " + (c.visibility() == 4 ? "private" : "protected") + " constant "
                    + def.name() + "::" + name);
        deprecatedConstant(def, c);
        return value(c);
    }
    /** Whether this constant or enum case carries a #[\Deprecated] attribute or is DateTimeInterface::RFC7231. */
    boolean isDeprecatedConstant(B1RequestContext.ClassDef def, B1Linkage.ConstDef c) {
        if (c == B1Linkage.DATETIME_RFC7231) return true;
        java.util.Map<String, java.util.List<IrUnit.Attribute>> attributes = (c.owner() == def.lower() || c.owner().equals(def.lower()))
                ? def.link().constantAttributes : ctx.classDefinition(c.owner()).link().constantAttributes;
        if (attributes.isEmpty()) return false;
        java.util.List<IrUnit.Attribute> own = attributes.get(c.name());
        return own != null && IrUnit.Attribute.suffix(own, "deprecated") != null;
    }
    /** Evaluates a constant whose visibility has already been checked, reporting any #[\Deprecated] diagnostic. */
    Object constantChecked(B1RequestContext.ClassDef def, B1Linkage.ConstDef c) {
        deprecatedConstant(def, c);
        return value(c);
    }
    /** zend_deprecated_class_constant: a #[\Deprecated] class constant or enum case reports each fetch. */
    private void deprecatedConstant(B1RequestContext.ClassDef def, B1Linkage.ConstDef c) {
        java.util.Map<String, java.util.List<IrUnit.Attribute>> attributes = (c.owner() == def.lower() || c.owner().equals(def.lower()))
                ? def.link().constantAttributes : ctx.classDefinition(c.owner()).link().constantAttributes;
        if (attributes.isEmpty()) return;
        java.util.List<IrUnit.Attribute> own = attributes.get(c.name());
        String suffix = own == null ? null : IrUnit.Attribute.suffix(own, "deprecated");
        if (suffix != null) ctx.diagnostic("Deprecated", (c.isEnumCase() ? "Enum case " : "Constant ")
                + c.ownerName() + "::" + c.name() + " is deprecated" + suffix);
    }
    Object value(B1Linkage.ConstDef c) {
        if (c.isEnumCase()) return enumCase(ctx.classDefinition(c.owner()), c.name(), true);
        if (c == B1Linkage.DATETIME_RFC7231) {
            ctx.diagnostic("Deprecated",
                    "Constant DateTimeInterface::RFC7231 is deprecated since 8.5, as this format ignores the associated timezone and always uses GMT");
        }
        if (c.evaluated()) return checkedConstant(c, c.value());
        Object value = constants.get(c);
        if (value != null || constants.containsKey(c)) return value;
        if (!evaluating.add(c)) throw ctx.error("Error", "Cannot declare self-referencing constant " + c.ownerName() + "::" + c.name());
        try {
            value = evaluate(c.expr(), c.owner(), c.closureFunctions());
            try { value = checkedConstant(c, value); }
            catch (Throwable ex) { B1Thrown.propagate(B1Thrown.released(ctx, value, ex)); throw ex; }
        } finally { evaluating.remove(c); }
        constants.put(c, value);
        return value;
    }
    private Object checkedConstant(B1Linkage.ConstDef c, Object value) {
        if (c.type() == null) return value;
        Object checked = B1Types.accept(ctx, value, c.type(), true, c.owner());
        if (checked == B1Types.REJECT) throw ctx.error("TypeError", "Cannot assign " + ctx.typeName(value)
                + " to class constant " + c.ownerName() + "::" + c.name() + " of type " + c.type());
        return checked;
    }

    /** Classes whose constant-expression instance defaults this request has evaluated. */
    private final Set<B1RequestContext.ClassDef> defaultsReady = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
    /** zend_update_class_constants: a class's constant-expression instance defaults evaluate before its first object
     * is allocated (an object one creates takes the earlier id; an error leaves no object behind). */
    void updateDefaults(B1RequestContext.ClassDef cls) {
        if (defaultsReady.contains(cls)) return;
        for (B1RequestContext.Property p : cls.sites().declarations)
            if (p != null && p.initial() instanceof B1Linkage.Deferred) propertyDefault(p.initial());
        defaultsReady.add(cls);
    }

    /** A declared property's default: its value, or a constant expression's this request evaluated (borrowed). */
    Object propertyDefault(Object initial) {
        if (!(initial instanceof B1Linkage.Deferred d)) return initial;
        Object value = defaults.get(d);
        if (value != null || defaults.containsKey(d)) return value;
        value = evaluate(d.expr(), d.owner());
        defaults.put(d, value);
        return value;
    }

    /** A constant expression in the scope of the folded class owner (owned result). */
    Object evaluate(IrUnit.Expr e, String owner) { return evaluate(e, owner, null); }
    Object evaluate(IrUnit.Expr e, String owner, java.util.List<B1Callable> closureFunctions) {
        return switch (e) {
            case IrUnit.Literal(Object v) when v instanceof String s -> B1Bytes.ofUtf8(s);
            case IrUnit.Literal(Object v) when v instanceof byte[] b -> B1Bytes.of(b);
            case IrUnit.Literal(Object v) -> v;
            case IrUnit.Constant(String name, String fallback) -> B1Object.retain(fallback == null ? ctx.constant(name) : ctx.constant(name, fallback));
            case IrUnit.Closure(int id, List<IrUnit.Capture> captures) -> ctx.constClosure(id, owner, closureFunctions);
            case IrUnit.CallableConvert(IrUnit.Target target, pl.codeloom.php.ir.IrSourceSpan at) -> ctx.constCallableConvert(target, owner);
            case IrUnit.ClassConstant(IrUnit.Expr cls, String fixed, IrUnit.Expr dynamicName) -> {
                // Class::{expr} (zend_ast_evaluate): the name first, which must be a string
                String name = fixed;
                if (dynamicName != null) {
                    Object n = evaluate(dynamicName, owner, closureFunctions);
                    if (!(n instanceof B1Bytes || n instanceof String)) {
                        B1Object.release(ctx, n);
                        throw ctx.invalidClassConstantName(n);
                    }
                    name = n.toString();
                }
                String ref = (String) ((IrUnit.Literal) cls).value();
                B1RequestContext.ClassDef def = switch (ref) {
                    case "self" -> {
                        B1RequestContext.ClassDef self = owner == null ? null : ctx.classDefinition(owner);
                        if (self == null) throw ctx.error("Error", "Cannot access \"self\" when no class scope is active");
                        yield self;
                    }
                    case "parent" -> {
                        B1RequestContext.ClassDef self = owner == null ? null : ctx.classDefinition(owner);
                        if (self == null) throw ctx.error("Error", "Cannot access \"parent\" when no class scope is active");
                        B1RequestContext.ClassDef parent = self.parent();
                        if (parent == null) throw ctx.error("Error", "Cannot access \"parent\" when current class scope has no parent");
                        yield parent;
                    }
                    case "static" -> throw ctx.error("Error", "\"static::\" is not allowed in compile-time constants");
                    default -> reference(ref, true);
                };
                if (pl.codeloom.php.ir.AsciiCase.lower(name).equals("class")) yield def.nameBytes();
                B1Linkage.ConstDef c = def.link().constant(name);
                if (c == null) throw ctx.error("Error", "Undefined constant " + def.name() + "::" + name);
                if (c.visibility() != 1 && !visibleFrom(c.visibility(), c.owner(), owner))
                    throw ctx.error("Error", "Cannot access " + (c.visibility() == 4 ? "private" : "protected") + " constant "
                            + def.name() + "::" + name);
                deprecatedConstant(def, c);
                yield B1Object.retain(value(c));
            }
            case IrUnit.ArrayValue a -> {
                B1Array array = new B1Array(a.items().size());
                for (IrUnit.Item item : a.items()) {
                    Object value = evaluate(item.value(), owner, closureFunctions);
                    try {
                        if (item.unpack()) array.unpack(ctx, value);
                        else if (item.key() == null) array.append(ctx, value);
                        else {
                            Object key = evaluate(item.key(), owner, closureFunctions);
                            try { array.put(ctx, key, value); } finally { B1Object.release(ctx, key); }
                        }
                    } finally { B1Object.release(ctx, value); }
                }
                yield array;
            }
            case IrUnit.Binary b -> binary(b, owner, closureFunctions);
            case IrUnit.Not(IrUnit.Expr v) -> {
                Object value = evaluate(v, owner, closureFunctions);
                try { yield !B1RequestContext.truth(value); } finally { B1Object.release(ctx, value); }
            }
            case IrUnit.BitNot(IrUnit.Expr v) -> {
                Object value = evaluate(v, owner, closureFunctions);
                try { yield ctx.bitNot(value); } finally { B1Object.release(ctx, value); }
            }
            case IrUnit.ConstNew(String className, List<IrUnit.ConstArg> args, pl.codeloom.php.ir.IrSourceSpan at) -> {
                int n = args.size();
                if (n == 0) yield ctx.constNew0(className, owner);
                B1Object obj = ctx.constNewAlloc(className, owner);
                Object[] vals = new Object[n];
                String[] argNames = null;
                boolean[] unpacks = null;
                try {
                    for (int i = 0; i < n; i++) {
                        IrUnit.ConstArg a = args.get(i);
                        vals[i] = evaluate(a.value(), owner, closureFunctions);
                        if (a.name() != null) {
                            if (argNames == null) argNames = new String[n];
                            argNames[i] = a.name();
                        }
                        if (a.unpack()) {
                            if (unpacks == null) unpacks = new boolean[n];
                            unpacks[i] = true;
                        }
                    }
                } catch (Throwable ex) {
                    B1Thrown.propagate(ctx.releaseConstNewArgs(obj, vals, ex));
                    yield null;
                }
                yield ctx.constNewConstruct(obj, vals, argNames, unpacks);
            }
            case IrUnit.Property(IrUnit.Expr recv, String propName) -> {
                Object obj = evaluate(recv, owner, closureFunctions);
                try {
                    if (obj instanceof B1Object bo && !bo.definition().isEnum())
                        throw ctx.error("Error", "Fetching properties on non-enums in constant expressions is not allowed");
                    yield B1Object.retain(B1RequestContext.readProperty(obj, ctx, propName));
                } finally { B1Object.release(ctx, obj); }
            }
            case IrUnit.QuietProperty(IrUnit.Expr recv, String propName) -> {
                Object obj = evaluate(recv, owner, closureFunctions);
                try {
                    if (obj == null) yield null;
                    if (obj instanceof B1Object bo && !bo.definition().isEnum())
                        throw ctx.error("Error", "Fetching properties on non-enums in constant expressions is not allowed");
                    yield B1Object.retain(B1RequestContext.readProperty(obj, ctx, propName));
                } finally { B1Object.release(ctx, obj); }
            }
            case IrUnit.Choose(IrUnit.Expr test, IrUnit.Expr yes, IrUnit.Expr no) -> {
                Object t = evaluate(test, owner, closureFunctions);
                boolean truth;
                try { truth = B1RequestContext.truth(t); } finally { B1Object.release(ctx, t); }
                yield evaluate(truth ? yes : no, owner, closureFunctions);
            }
            case IrUnit.Dim(IrUnit.Expr base, IrUnit.Expr key, boolean quiet) -> {
                Object b = evaluate(base, owner, closureFunctions), k = evaluate(key, owner, closureFunctions);
                try { yield B1Object.retain(ctx.dim(b, k, false)); }
                finally { B1Object.release(ctx, b); B1Object.release(ctx, k); }
            }
            default -> throw new IllegalStateException("not a constant expression: " + e);
        };
    }
    private Object binary(IrUnit.Binary b, String owner, java.util.List<B1Callable> closureFunctions) {
        IrUnit.Operator op = b.op();
        Object left = evaluate(b.left(), owner, closureFunctions);
        try {
            switch (op) {
                case AND, OR -> {
                    boolean l = B1RequestContext.truth(left);
                    if (op == IrUnit.Operator.AND ? !l : l) return l;
                    Object right = evaluate(b.right(), owner, closureFunctions);
                    try { return B1RequestContext.truth(right); } finally { B1Object.release(ctx, right); }
                }
                case COALESCE, ELVIS -> {
                    if (op == IrUnit.Operator.COALESCE ? left != null : B1RequestContext.truth(left)) return B1Object.retain(left);
                    return evaluate(b.right(), owner, closureFunctions);
                }
                default -> {}
            }
            Object right = evaluate(b.right(), owner, closureFunctions);
            try {
                return switch (op) {
                    case IDENTICAL -> B1RequestContext.identical(left, right, true);
                    case NOT_IDENTICAL -> B1RequestContext.identical(left, right, false);
                    case LT, LE, GT, GE, EQ, NE -> ctx.compare(left, right, op.ordinal());
                    case SPACESHIP -> ctx.spaceship(left, right);
                    default -> ctx.arithmetic(op.ordinal(), left, right);
                };
            } finally { B1Object.release(ctx, right); }
        } finally { B1Object.release(ctx, left); }
    }

    /** Whether a member of this visibility declared by the folded class owner is visible from scope. */
    boolean visibleFrom(int visibility, String owner, String scope) {
        if (visibility == 1) return true;
        if (scope == null) return false;
        if (owner.equals(scope)) return true;
        if (visibility == 4) return false;
        B1RequestContext.ClassDef s = ctx.classDefinition(scope), o = ctx.classDefinition(owner);
        return s != null && o != null && (s.isA(o) || o.isA(s));
    }

    // ------------------------------------------------------------------ the request's end

    /** Releases what the request evaluated and registered (the request's end, restoreFrom). */
    Throwable release(Throwable pending) {
        List<Object> held = new ArrayList<>(constants.values());
        held.addAll(defaults.values());
        for (EnumTable table : enumTables.values()) held.addAll(table.cases.values());
        held.addAll(autoloaders);
        constants.clear();
        defaults.clear();
        defaultsReady.clear();
        enumTables.clear();
        autoloaders.clear();
        nextCalled = null;
        for (Object value : held) {
            try { B1Object.release(ctx, value); } catch (Throwable ex) { pending = B1Thrown.chain(ctx, ex, pending); }
        }
        return pending;
    }
    /** Whether the request holds evaluated values (Map.of() style check for the snapshot). */
    boolean holdsValues() { return !constants.isEmpty() || !defaults.isEmpty() || !enumTables.isEmpty(); }
    Map<B1Linkage.ConstDef, Object> evaluatedConstants() { return constants; }
}
