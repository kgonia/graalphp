package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.b1.runtime.B1RequestContext.ClassDef;
import pl.codeloom.php.core.HeldValues;
import pl.codeloom.php.ir.AsciiCase;
import pl.codeloom.php.ir.IrUnit;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/** Internal ext/reflection objects. Descriptors are shared, PHP values are held by individual objects. */
abstract class B1Reflection {
    final String name;
    final ClassDef declaring;

    B1Reflection(String name, ClassDef declaring) {
        this.name = name;
        this.declaring = declaring;
    }

    static boolean internalLayout(Set<String> ancestors) {
        return ancestors.contains("reflectionclass") || ancestors.contains("reflectionfunctionabstract")
                || ancestors.contains("reflectionparameter") || ancestors.contains("reflectiontype")
                || ancestors.contains("reflectionproperty") || ancestors.contains("reflectionclassconstant")
                || ancestors.contains("reflectionattribute");
    }

    static void install(Map<String, ClassDef> classes) {
        ClassDef stringable = classes.get("stringable");
        ClassDef reflector = B1Linkage.builtinSubInterface("Reflector", List.of(stringable), new String[0][]);
        classes.put(reflector.lower(), reflector);
        define(classes, "Closure", null, List.of(), List.of(), Map.of(), B1Linkage.FINAL,
                "__construct bind bindTo call fromCallable getCurrent __invoke");
        define(classes, "Reflection", null, List.of(), List.of(), Map.of(), 0, "getModifierNames");
        List<ClassDef> reflects = List.of(stringable, reflector);
        List<String> named = List.of("name"), member = List.of("name", "class");
        Map<String, Object> access = Map.of("IS_PUBLIC", 1L, "IS_PROTECTED", 2L, "IS_PRIVATE", 4L, "IS_FINAL", 32L);
        ClassDef type = define(classes, "ReflectionType", null, List.of(stringable), List.of(), Map.of(), B1Linkage.ABSTRACT,
                "__clone allowsNull __toString");
        define(classes, "ReflectionNamedType", type, List.of(), List.of(), Map.of(), 0, "getName isBuiltin");
        for (String n : List.of("ReflectionUnionType", "ReflectionIntersectionType"))
            define(classes, n, type, List.of(), List.of(), Map.of(), 0, "getTypes");
        define(classes, "ReflectionAttribute", null, reflects, named, Map.of("IS_INSTANCEOF", 2L), 0,
                "__clone __construct getName getArguments getTarget isRepeated newInstance __toString");
        Map<String, Object> flags = Map.of("TARGET_CLASS", 1L, "TARGET_FUNCTION", 2L, "TARGET_METHOD", 4L,
                "TARGET_PROPERTY", 8L, "TARGET_CLASS_CONSTANT", 16L, "TARGET_PARAMETER", 32L,
                "TARGET_CONSTANT", 64L, "TARGET_ALL", 127L, "IS_REPEATABLE", 128L);
        define(classes, "Attribute", null, List.of(), List.of("flags"), flags, B1Linkage.FINAL, "__construct");
        for (String marker : List.of("AllowDynamicProperties", "Override", "ReturnTypeWillChange", "SensitiveParameter",
                "DelayedTargetValidation"))
            define(classes, marker, null, List.of(), List.of(), Map.of(), B1Linkage.FINAL, "__construct");
        define(classes, "Deprecated", null, List.of(), List.of("message", "since"), Map.of(), B1Linkage.FINAL, "__construct");
        define(classes, "NoDiscard", null, List.of(), List.of("message"), Map.of(), B1Linkage.FINAL, "__construct");
        define(classes, "ReflectionParameter", null, reflects, named, Map.of(), 0,
                "__clone __construct getName getPosition getType hasType isOptional isDefaultValueAvailable getDefaultValue "
                + "isDefaultValueConstant getDefaultValueConstantName allowsNull isPassedByReference isVariadic isPromoted "
                + "getDeclaringFunction getDeclaringClass getAttributes __toString");
        ClassDef function = define(classes, "ReflectionFunctionAbstract", null, List.of(reflector), named, Map.of(),
                B1Linkage.ABSTRACT, "__clone getName getShortName getNamespaceName inNamespace getNumberOfParameters "
                + "getNumberOfRequiredParameters getParameters getReturnType hasReturnType isVariadic isClosure isGenerator "
                + "isInternal isUserDefined isStatic getFileName getStartLine getEndLine getClosureThis getClosureScopeClass "
                + "getClosureCalledClass getClosureUsedVariables getAttributes getDocComment getStaticVariables returnsReference "
                + "isDeprecated getExtension getExtensionName hasTentativeReturnType getTentativeReturnType");
        define(classes, "ReflectionFunction", function, List.of(), named, Map.of(), 0,
                "__construct __toString invoke invokeArgs getClosure isAnonymous isDisabled");
        Map<String, Object> methods = new LinkedHashMap<>(access);
        methods.put("IS_ABSTRACT", 64L);
        methods.put("IS_STATIC", 16L);
        define(classes, "ReflectionMethod", function, List.of(), member, methods, 0,
                "__construct __toString isPublic isProtected isPrivate isAbstract isFinal isConstructor isDestructor getModifiers "
                + "getDeclaringClass getPrototype hasPrototype invoke invokeArgs getClosure setAccessible createFromMethodName");
        Map<String, Object> properties = new LinkedHashMap<>(methods);
        properties.putAll(Map.of("IS_READONLY", 128L, "IS_PROTECTED_SET", 2048L, "IS_PRIVATE_SET", 4096L, "IS_VIRTUAL", 512L));
        define(classes, "ReflectionProperty", null, reflects, member, properties, 0,
                "__clone __construct __toString getName getValue setValue isInitialized hasDefaultValue getDefaultValue getType "
                + "getSettableType hasType isPublic isProtected isPrivate isPrivateSet isProtectedSet isStatic isReadOnly isFinal "
                + "isAbstract isDynamic isVirtual isPromoted isDefault getModifiers getDeclaringClass getDocComment hasHooks "
                + "getHooks getMangledName getRawValue setRawValue setRawValueWithoutLazyInitialization skipLazyInitialization "
                + "isLazy setAccessible getAttributes");
        define(classes, "ReflectionClassConstant", null, reflects, member, access, 0,
                "__clone __construct __toString getName getValue isPublic isProtected isPrivate isFinal getModifiers "
                + "getDeclaringClass getDocComment isEnumCase isDeprecated hasType getType getAttributes");
        ClassDef cls = define(classes, "ReflectionClass", null, reflects, named, Map.of("IS_IMPLICIT_ABSTRACT", 16L,
                "IS_EXPLICIT_ABSTRACT", 64L, "IS_FINAL", 32L, "IS_READONLY", 65536L), 0,
                "__clone __construct __toString getName getShortName getNamespaceName inNamespace isInternal isUserDefined "
                + "isAbstract isFinal isInterface isTrait isEnum isReadOnly isInstantiable isCloneable isAnonymous isIterable "
                + "isIterateable isSubclassOf implementsInterface isInstance getParentClass getInterfaces getInterfaceNames "
                + "getTraits getTraitNames getTraitAliases getConstructor hasMethod getMethod getMethods hasProperty getProperty "
                + "getProperties hasConstant getConstant getConstants getReflectionConstant getReflectionConstants "
                + "getDefaultProperties getStaticProperties getStaticPropertyValue setStaticPropertyValue newInstance "
                + "newInstanceArgs newInstanceWithoutConstructor newLazyGhost newLazyProxy resetAsLazyGhost resetAsLazyProxy "
                + "initializeLazyObject isUninitializedLazyObject markLazyObjectAsInitialized getLazyInitializer getFileName "
                + "getStartLine getEndLine getDocComment getExtension getExtensionName getModifiers getAttributes");
        define(classes, "ReflectionObject", cls, List.of(), named, Map.of(), 0, "__construct");
        define(classes, "ReflectionEnum", cls, List.of(), named, Map.of(), 0,
                "__construct hasCase getCase getCases isBacked getBackingType");
    }

    private static ClassDef define(Map<String, ClassDef> classes, String name, ClassDef parent, List<ClassDef> ifaces,
            List<String> props, Map<String, Object> constants, int flags, String operations) {
        Map<String, B1Callable> methods = new LinkedHashMap<>();
        Map<String, String> names = new LinkedHashMap<>();
        for (String op : operations.split(" ")) {
            String lower = AsciiCase.lower(op);
            Method fn = new Method(name, op, B1ReflectionSignature.find(name + "::" + op));
            methods.put(lower, fn);
            names.put(lower, op);
        }
        List<String> inheritedInterfaces = parent == null ? List.of() : parent.link().interfaceNames.reversed();
        ClassDef def = B1Linkage.builtinSubClass(name, parent, ifaces, methods, names, constants, props, flags, inheritedInterfaces);
        if (!props.isEmpty()) {
            Map<String, B1RequestContext.Property> properties = new LinkedHashMap<>();
            List<B1Linkage.Slot> slots = new java.util.ArrayList<>(props.size());
            // #[Deprecated] and #[NoDiscard]: public readonly ?string $message (and $since)
            boolean attributeText = name.equals("Deprecated") || name.equals("NoDiscard");
            for (String prop : props) {
                B1RequestContext.Property inherited = parent == null ? null : parent.properties().get(prop);
                properties.put(prop, inherited == null ? new B1RequestContext.Property(prop.equals("flags") ? "int"
                        : attributeText ? "?string" : "string", false, false, null, def.lower(), 1, attributeText) : inherited);
                B1RequestContext.Property p = properties.get(prop);
                String ownerName = inherited == null ? name : classes.get(p.owner()).name();
                slots.add(new B1Linkage.Slot(prop, 1, p.owner(), ownerName, p.owner(), p, false));
            }
            def = new ClassDef(name, props, def.methods(), Map.of(), properties, null, def.interfaces(), false,
                    new B1RequestContext.MethodSites(slots, java.util.function.UnaryOperator.identity(), def.methods()), def.link());
        }
        classes.put(def.lower(), def);
        return def;
    }

    static final class Args {
        final int count;
        private Object a, b;
        private final Object[] tail;
        Args(int count, Object a, Object b, Object[] tail) {
            this.count = count;
            this.a = a;
            this.b = b;
            this.tail = tail;
        }
        Object get(int i) {
            if (i >= count) return null;
            Object v = i == 0 ? a : i == 1 ? b : tail[i];
            return v == B1Callable.OMITTED ? null : v;
        }
        String text(int i) { return get(i).toString(); }
        boolean matches(int flags) { return get(0) == null || (((Number)get(0)).intValue() & flags) != 0; }
        B1Array array(int i) { return get(i) == null ? new B1Array(0) : (B1Array) B1Object.retain(get(i)); }
        B1Array pack(B1RequestContext ctx, int first) {
            B1Array values = new B1Array(0);
            for (int i = first; i < count; i++) values.append(ctx, get(i));
            B1Array extras = ctx.nextNamedExtras;
            if (extras != null) {
                ctx.nextNamedExtras = null;
                try {
                    for (int i = 0; i < extras.size(); i++) values.put(ctx, extras.keyAt(i), extras.rawAt(i));
                } finally { extras.release(ctx); }
            }
            return values;
        }
    }

    private static final class Method extends B1Callable {
        final String cls, op;
        Method(String cls, String op, B1ReflectionSignature sig) {
            super(new boolean[sig.params().size()], sig.params().stream().map(IrUnit.Param::name).toArray(String[]::new));
            this.cls = cls;
            this.op = op;
            scope = AsciiCase.lower(cls);
            display = cls + "::" + op;
            parameters = sig.params();
            returnType = sig.result();
            requiredParams = sig.required();
            variadic = !parameters.isEmpty() && parameters.getLast().variadic();
            isStatic = op.equals("createFromMethodName") || op.equals("getModifierNames") || cls.equals("Closure")
                    && (op.equals("bind") || op.equals("fromCallable") || op.equals("getCurrent"));
            visibility = op.equals("__clone") || (cls.equals("ReflectionAttribute") || cls.equals("Closure")) && op.equals("__construct") ? 4 : 1;
            access = visibility;
        }
        @Override public Object invoke0(B1RequestContext ctx, B1Object self) {
            return execute(ctx, self, new Args(0, null, null, null));
        }
        @Override public Object invoke1(B1RequestContext ctx, B1Object self, Object a) {
            return execute(ctx, self, new Args(1, a, null, null));
        }
        @Override public Object invoke2(B1RequestContext ctx, B1Object self, Object a, Object b) {
            return execute(ctx, self, new Args(2, a, b, null));
        }
        @Override public Object invoke(B1RequestContext ctx, B1Object self, Object[] args) {
            return execute(ctx, self, new Args(args.length, args.length > 0 ? args[0] : null,
                    args.length > 1 ? args[1] : null, args));
        }
        /** $closure->bindTo / $closure->call resolved on a closure (also as [$closure, 'bindTo'] callables). */
        private B1Closure receiver;
        Method on(B1Closure closure) {
            try {
                Method copy = (Method) clone();
                copy.receiver = closure;
                return copy;
            } catch (CloneNotSupportedException e) {
                throw new IllegalStateException(e);
            }
        }
        private Object execute(B1RequestContext ctx, B1Object self, Args args) {
            B1Closure boundReceiver = receiver;
            boolean instanceOp = cls.equals("Closure") && (op.equals("bindTo") || op.equals("call"));
            if (instanceOp && ctx.frame() != null) {
                // a direct $closure->bindTo() call hands the closure over in nextClosure: consume it either way
                B1Closure next = ctx.frame().nextClosure;
                ctx.frame().nextClosure = null;
                if (boundReceiver == null) boundReceiver = next;
            }
            if (instanceOp && boundReceiver == null) throw ctx.unsupported(display + "() without its Closure");
            if (args.count < requiredParams || !variadic && args.count > arity()) {
                int n = args.count < requiredParams ? requiredParams : arity();
                String limit = requiredParams == arity() && !variadic ? "exactly" : args.count < requiredParams ? "at least" : "at most";
                throw ctx.error("ArgumentCountError", display + "() expects " + limit + " " + n + " argument"
                        + (n == 1 ? "" : "s") + ", " + args.count + " given");
            }
            for (int i = 0; i < Math.min(args.count, arity()); i++) {
                if (i < requiredParams && (i == 0 ? args.a : i == 1 ? args.b : args.get(i)) == OMITTED)
                    throw ctx.error("ArgumentCountError", display + "(): Argument #" + (i + 1) + " ($"
                            + paramName(i) + ") not passed");
                String type = parameters.get(i).type();
                if (type == null || type.equals("mixed")) continue;
                Object raw = i == 0 ? args.a : i == 1 ? args.b : args.get(i);
                if (raw == OMITTED) continue;
                Object val = B1Types.accept(ctx, raw, type, ctx.strict(), null);
                if (val == B1Types.REJECT) throw ctx.error("TypeError", display + "(): Argument #" + (i + 1)
                        + " ($" + paramName(i) + ") must be of type " + type + ", " + ctx.argumentType(raw) + " given");
                if (i == 0) args.a = val;
                else if (i == 1) args.b = val;
            }
            if (cls.equals("Closure")) {
                if (op.equals("bind") || op.equals("bindTo")) {
                    int i = op.equals("bind") ? 1 : 0;
                    B1Closure source = i == 1 ? (B1Closure) args.get(0) : boundReceiver;
                    if (args.get(i) instanceof B1Closure) throw ctx.unsupported("binding a Closure object as $this");
                    return source.rebind(ctx, (B1Object) args.get(i), args.count > i + 1 ? args.get(i + 1) : "static");
                }
                if (op.equals("call")) return call(ctx, boundReceiver, args);
                if (op.equals("fromCallable")) return ctx.callableConvertDynamic(args.get(0));
                if (op.equals("getCurrent") && ctx.frame() != null && ctx.frame().closure != null)
                    return B1Object.retain(ctx.frame().closure);
                throw ctx.unsupported(display);
            }
            if (cls.equals("Attribute")) {
                self.writeInternal(ctx, "flags", args.count == 0 ? 127L : args.get(0));
                return null;
            }
            if (cls.equals("Deprecated") || cls.equals("NoDiscard")) {
                // Deprecated::__construct(?string $message = null, ?string $since = null), NoDiscard's ($message)
                self.writeInternal(ctx, "message", args.count > 0 ? args.get(0) : null);
                if (cls.equals("Deprecated")) self.writeInternal(ctx, "since", args.count > 1 ? args.get(1) : null);
                return null;
            }
            if (cls.equals("SensitiveParameter") || cls.equals("ReturnTypeWillChange") || cls.equals("Override")
                    || cls.equals("AllowDynamicProperties") || cls.equals("DelayedTargetValidation")) return null;
            if (cls.equals("Reflection")) return modifierNames(ctx, (Long) args.get(0));
            if (isStatic) return B1ReflectionFunction.method(ctx, args.get(0), null).object(ctx);
            if (op.equals("__construct")) {
                B1Reflection state = switch (cls) {
                    case "ReflectionClass", "ReflectionObject" -> new B1ReflectionClass(classOf(ctx, args.get(0)),
                            cls.equals("ReflectionObject") ? args.get(0) : null);
                    case "ReflectionEnum" -> {
                        ClassDef c = classOf(ctx, args.get(0));
                        throw failure(ctx, "Class \"" + c.name() + "\" is not an enum");
                    }
                    case "ReflectionFunction" -> B1ReflectionFunction.function(ctx, args.get(0));
                    case "ReflectionMethod" -> {
                        if (args.count == 1) ctx.diagnostic("Deprecated", "Calling ReflectionMethod::__construct() with 1 argument is deprecated, use ReflectionMethod::createFromMethodName() instead");
                        yield B1ReflectionFunction.method(ctx, args.get(0), args.get(1));
                    }
                    case "ReflectionParameter" -> B1ReflectionFunction.parameter(ctx, args.get(0), args.get(1));
                    case "ReflectionProperty" -> B1ReflectionMember.property(ctx, args.get(0), args.text(1));
                    case "ReflectionClassConstant" -> B1ReflectionMember.constant(ctx, classOf(ctx, args.get(0)), args.text(1));
                    default -> throw failure(ctx, "Cannot directly construct " + cls);
                };
                state.attach(ctx, (B1InternalObject)self);
                return null;
            }
            B1Reflection state = state(ctx, self);
            if (op.equals("getAttributes")) return B1ReflectionAttribute.select(ctx, state, display, args);
            if (op.equals("setAccessible")) {
                ctx.diagnostic("Deprecated", "Method " + display + "() is deprecated since 8.5, as it has no effect since PHP 8.1");
                return null;
            }
            return state.query(ctx, op, args);
        }
    }

    /** Resolves $closure->bindTo / ->call (any case) to the Closure method bound to that closure, else null. */
    static B1Callable closureMethod(B1RequestContext ctx, B1Closure closure, String lowerName) {
        if (!lowerName.equals("bindto") && !lowerName.equals("call")) return null;
        return ((Method) ctx.classDefinition("closure").methods().get(lowerName)).on(closure);
    }

    /** Closure::call(): the closure bound to $newThis and its class for this one call (zend_valid_closure_binding). */
    private static Object call(B1RequestContext ctx, B1Closure source, Args args) {
        Object newThis = args.get(0);
        if (newThis instanceof B1Closure) throw ctx.unsupported("binding a Closure object as $this");
        B1Object target = (B1Object) newThis;
        B1Closure bound = source.rebound(ctx, target);
        if (bound == null) return null;
        Object[] values = new Object[args.count - 1];
        for (int i = 1; i < args.count; i++) values[i - 1] = args.get(i);
        try { return ctx.callClosure(bound, values); }
        finally { B1Object.release(ctx, bound); }
    }

    static final class Payload implements HeldValues, AutoCloseable {
        final B1Reflection state;
        final B1RequestContext ctx;
        final Object held;
        Payload(B1RequestContext ctx, B1Reflection state) {
            this.ctx = ctx;
            this.state = state;
            held = B1Object.retain(state.held());
        }
        @Override public void heldValues(Consumer<Object> visit) { if (held != null) visit.accept(held); }
        @Override public void close() { B1Object.release(ctx, held); }
    }

    static B1Reflection state(B1RequestContext ctx, B1Object self) {
        if (self instanceof B1InternalObject obj && obj.internal() instanceof Payload p) return p.state;
        throw ctx.error("Error", "Internal error: Failed to retrieve the reflection object");
    }
    abstract String kind();
    Object held() { return null; }
    B1InternalObject object(B1RequestContext ctx) {
        B1InternalObject obj = ctx.allocateInternal(kind(), null);
        attach(ctx, obj);
        return obj;
    }
    private void attach(B1RequestContext ctx, B1InternalObject obj) {
        Object old = obj.internal();
        obj.setInternal(new Payload(ctx, this));
        if (obj.has("name")) obj.reflectedSlot(ctx, "name", null).setSerializedProperty(ctx, bytes(name));
        if (obj.has("class") && declaring != null) obj.reflectedSlot(ctx, "class", null).setSerializedProperty(ctx, bytes(declaring.name()));
        if (old instanceof Payload p) p.close();
    }

    List<IrUnit.Attribute> attributes() { return List.of(); }
    int target() { return 0; }
    int modifiers() { return 0; }
    Object query(B1RequestContext ctx, String op, Args args) {
        int sep = name.startsWith("{closure:") ? -1 : name.lastIndexOf('\\');
        return switch (op) {
            case "getName" -> bytes(name);
            case "getShortName" -> bytes(name.substring(sep + 1));
            case "getNamespaceName" -> bytes(sep < 0 ? "" : name.substring(0, sep));
            case "inNamespace" -> sep >= 0;
            case "getDeclaringClass" -> reflect(ctx, declaring);
            case "getModifiers" -> (long)modifiers();
            case "isPublic" -> (modifiers() & 1) != 0;
            case "isProtected" -> (modifiers() & 2) != 0;
            case "isPrivate" -> (modifiers() & 4) != 0;
            case "isStatic" -> (modifiers() & 16) != 0;
            case "isFinal" -> (modifiers() & 32) != 0;
            case "isAbstract" -> (modifiers() & 64) != 0;
            case "getDocComment" -> false;
            default -> throw ctx.unsupported(kind() + "::" + op);
        };
    }

    static String visibilityName(int v) {
        return v == 4 ? "private" : v == 2 ? "protected" : "public";
    }
    static List<String> modifierList(long m) {
        List<String> out = new java.util.ArrayList<>(4);
        if ((m & 64) != 0) out.add("abstract");
        if ((m & 32) != 0) out.add("final");
        if ((m & 512) != 0) out.add("virtual");
        switch ((int) (m & 7)) {
            case 1 -> out.add("public");
            case 2 -> out.add("protected");
            case 4 -> out.add("private");
        }
        switch ((int) (m & 6144)) {
            case 2048 -> out.add("protected(set)");
            case 4096 -> out.add("private(set)");
        }
        if ((m & 16) != 0) out.add("static");
        if ((m & (128 | 65536)) != 0) out.add("readonly");
        return out;
    }
    static B1Array modifierNames(B1RequestContext ctx, long m) {
        List<String> list = modifierList(m);
        B1Array out = new B1Array(list.size());
        for (String s : list) out.append(ctx, bytes(s));
        return out;
    }
    static String extensionOfClass(ClassDef cls) {
        if (cls.link().decl != null) return null;
        String lower = cls.lower();
        if (lower.equals("reflector") || lower.startsWith("reflection")) return "Reflection";
        return switch (lower) {
            case "logicexception", "badfunctioncallexception", "badmethodcallexception", "domainexception",
                 "invalidargumentexception", "lengthexception", "outofrangeexception", "runtimeexception",
                 "outofboundsexception", "overflowexception", "rangeexception", "underflowexception",
                 "unexpectedvalueexception" -> "SPL";
            case "jsonexception", "jsonserializable" -> "json";
            case "__php_incomplete_class" -> "standard";
            case "hashcontext" -> "hash";
            case "deflatecontext", "inflatecontext" -> "zlib";
            case "opensslasymmetrickey", "opensslcertificate", "opensslcertificatesigningrequest" -> "openssl";
            case "simplexmlelement" -> "SimpleXML";
            default -> lower.startsWith("dom") ? "dom" : lower.startsWith("mysqli") ? "mysqli"
                    : lower.startsWith("curl") ? "curl" : lower.startsWith("random\\") ? "random"
                    : lower.startsWith("filter\\") ? "filter" : lower.startsWith("date") ? "date" : "Core";
        };
    }
    static String extensionOfFunction(B1Callable body, ClassDef declaring) {
        if (declaring != null) return extensionOfClass(declaring);
        if (!(body instanceof B1Builtin b)) return "Core";
        // gzread, gzwrite, ... are ext/zlib's aliases of the file functions
        if (b.module instanceof B1ZlibBuiltins || b.name.startsWith("gz")) return "zlib";
        if (b.module instanceof B1OpenSslBuiltins) return "openssl";
        if (b.module instanceof B1SessionBuiltins) return "session";
        // php -S's own functions
        if (b.name.equals("getallheaders") || b.name.equals("apache_request_headers")
                || b.name.equals("apache_response_headers")) return "cli_server";
        if (b.name.equals("get_defined_constants") || b.name.equals("get_loaded_extensions")) return "Core";
        if (b.name.startsWith("spl_") || b.name.startsWith("class_implements") || b.name.startsWith("class_parents")
                || b.name.startsWith("class_uses") || b.name.startsWith("iterator_")) return "SPL";
        if (b.module instanceof B1ClassBuiltins || b.name.equals("strlen") || b.name.equals("strcmp")
                || b.name.equals("strncmp") || b.name.equals("strcasecmp") || b.name.equals("strncasecmp")
                || b.name.equals("get_resource_type") || b.name.equals("get_resource_id")) return "Core";
        if (b.module instanceof B1CoreBuiltins) {
            return switch (b.name) {
                case "var_dump", "phpversion", "php_sapi_name", "call_user_func", "ini_get", "ini_set",
                     "set_time_limit", "header", "headers_sent", "http_response_code", "headers_list",
                     "header_remove", "ignore_user_abort", "register_shutdown_function" -> "standard";
                default -> "Core";
            };
        }
        if (b.module instanceof B1PcreBuiltins) return "pcre";
        if (b.module instanceof B1JsonBuiltins) return "json";
        if (b.module instanceof B1MbBuiltins) return "mbstring";
        if (b.module instanceof B1DateBuiltins) return "date";
        if (b.module instanceof B1MysqliBuiltins) return "mysqli";
        if (b.module instanceof B1CurlBuiltins) return "curl";
        if (b.module instanceof B1RandomBuiltins) return "random";
        if (b.module instanceof B1FilterBuiltins) return "filter";
        if (b.module instanceof B1HashBuiltins) return b.name.startsWith("hash") ? "hash" : "standard";
        return b.name.startsWith("ctype_") ? "ctype" : b.name.startsWith("libxml_") ? "libxml"
                : b.name.startsWith("simplexml_") ? "SimpleXML" : b.name.startsWith("dom_") ? "dom" : "standard";
    }

    static ClassDef classOf(B1RequestContext ctx, Object value) {
        if (value instanceof B1Object obj) return obj.definition();
        String name = value instanceof B1Closure ? "Closure" : value.toString();
        ClassDef cls = ctx.classRuntime.lookup(name, true);
        if (cls == null) throw failure(ctx, "Class \"" + name + "\" does not exist");
        return cls;
    }
    static Object reflect(B1RequestContext ctx, ClassDef def) {
        return def == null ? null : new B1ReflectionClass(def, null).object(ctx);
    }
    static B1Bytes bytes(String value) { return B1Bytes.ofUtf8(value); }
    static B1Thrown failure(B1RequestContext ctx, String message) { return ctx.error("ReflectionException", message); }
    static void insert(B1RequestContext ctx, B1Array result, String key, Object owned) {
        try {
            if (key == null) result.append(ctx, owned);
            else result.put(ctx, bytes(key), owned);
        } finally { B1Object.release(ctx, owned); }
    }
}
