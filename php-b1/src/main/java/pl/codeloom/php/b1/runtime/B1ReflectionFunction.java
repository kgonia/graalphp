package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.b1.runtime.B1RequestContext.ClassDef;
import pl.codeloom.php.ir.AsciiCase;
import pl.codeloom.php.ir.IrUnit;

import java.util.ArrayList;
import java.util.List;

final class B1ReflectionFunction extends B1Reflection {
    final B1Callable body;
    final ClassDef lookup;
    final B1Closure closure;
    private final B1ClassDecl.Sig signature;
    final List<IrUnit.Param> params;
    final int required, flags;
    final String result;

    private B1ReflectionFunction(String name, ClassDef owner, ClassDef lookup, B1Closure closure, B1Callable body,
            B1ClassDecl.Sig sig, B1Linkage.Abstract abs) {
        super(name, owner);
        this.lookup = lookup;
        this.closure = closure;
        this.body = body == null ? null : body.canonical();
        this.signature = sig;
        B1ReflectionSignature internal = body != null && body.declaredFile != null || sig != null && sig.at() != null
                ? null : B1ReflectionSignature.find((owner == null ? "" : owner.name() + "::") + name);
        params = internal != null ? internal.params() : sig != null ? sig.params() : abs != null ? abs.params() : parameters(body);
        result = internal != null ? internal.result() : sig != null ? sig.returnType()
                : abs != null ? abs.returnType() : body.returnType;
        int n = params.size();
        while (n > 0 && (params.get(n - 1).variadic() || params.get(n - 1).defaultValue() != null)) n--;
        required = internal != null ? internal.required() : body != null ? body.requiredParams : n;
        flags = internal != null && lookup != null ? internal.modifiers() : sig != null ? sig.flags() : abs != null ? abs.flags() | 64
                : body.visibility | (body.isStatic ? 16 : 0);
    }
    private static List<IrUnit.Param> parameters(B1Callable body) {
        if (!body.parameters.isEmpty() || body.arity() == 0) return body.parameters;
        List<IrUnit.Param> params = new ArrayList<>();
        for (int i = 0; i < body.arity(); i++) params.add(new IrUnit.Param(body.paramName(i), body.byRef(i), null,
                body.variadic && i == body.arity() - 1, null, null));
        return List.copyOf(params);
    }
    static B1ReflectionFunction function(B1RequestContext ctx, Object value) {
        B1Closure closure = value instanceof B1Closure c ? c : null;
        B1Callable body;
        if (closure != null) body = closure.body instanceof B1CalledCallable c ? c.target() : closure.body;
        else {
            String name = value.toString();
            String key = AsciiCase.lower(name.startsWith("\\") ? name.substring(1) : name);
            if (!ctx.hasFunction(key)) throw failure(ctx, "Function " + name + "() does not exist");
            body = B1RequestContext.function(ctx, key);
        }
        String display = body.display;
        if (!display.startsWith("{closure:") && display.contains("::")) display = display.substring(display.indexOf("::") + 2);
        // a closure's scope is its bound one (Closure::bind/bindTo may change it), not its declaring class's
        String bound = closure != null ? closure.scope : body.scope;
        ClassDef scope = bound == null ? null : ctx.classDefinition(bound);
        return new B1ReflectionFunction(display, scope, null, closure, body, null, null);
    }

    static B1ReflectionFunction method(B1RequestContext ctx, Object value, Object method) {
        if (method != null) {
            ClassDef cls = classOf(ctx, value);
            if (value instanceof B1Closure c && method.toString().equalsIgnoreCase("__invoke"))
                return closureMethod(cls, c);
            return method(ctx, cls, method.toString());
        }
        if (value instanceof B1Object || value instanceof B1Closure) throw ctx.error("ValueError",
                "ReflectionMethod::__construct(): Argument #2 ($method) cannot be null when argument #1 ($objectOrMethod) is an object");
        String text = value.toString();
        int sep = text.indexOf("::");
        if (sep < 0) throw failure(ctx, "ReflectionMethod::__construct(): Argument #1 ($objectOrMethod) must be a valid method name");
        return method(ctx, classOf(ctx, text.substring(0, sep)), text.substring(sep + 2));
    }
    static B1ReflectionFunction closureMethod(ClassDef cls, B1Closure closure) {
        B1Callable fn = closure.body instanceof B1CalledCallable c ? c.target() : closure.body;
        return new B1ReflectionFunction("__invoke", cls, cls, closure, fn, null, null);
    }
    static B1ReflectionFunction method(B1RequestContext ctx, ClassDef cls, String name) {
        String key = AsciiCase.lower(name);
        String spelling = cls.link().methodNames.get(key);
        if (spelling == null) throw failure(ctx, "Method " + cls.name() + "::" + name + "() does not exist");
        B1Callable body = cls.methods().get(key);
        B1ClassDecl.Sig sig = cls.signatures().get(key);
        B1Linkage.Abstract abs = cls.link().abstracts.get(key);
        String owner = body != null && body.scope != null ? body.scope : sig != null ? sig.owner()
                : abs != null ? AsciiCase.lower(abs.ownerName()) : cls.lower();
        ClassDef declaring = ctx.classDefinition(owner);
        if (declaring == null) declaring = cls;
        if (body != null && body.scope == null && sig == null) {
            // Several internal classes share a method table with their parent (e.g. the exception hierarchy).
            while (declaring.parent() != null && declaring.parent().methods().get(key) == body)
                declaring = declaring.parent();
        }
        if (declaring.link().decl == null) {
            B1ReflectionSignature nativeMethod = B1ReflectionSignature.find(declaring.name() + "::" + spelling);
            if (nativeMethod != null) spelling = nativeMethod.name().substring(nativeMethod.name().indexOf("::") + 2);
        }
        return new B1ReflectionFunction(spelling, declaring, cls, null, body, sig, abs);
    }

    static B1ReflectionParameter parameter(B1RequestContext ctx, Object callable, Object index) {
        B1ReflectionFunction fn;
        if (callable instanceof B1Array pair) {
            Object method = pair.get(1L);
            Object cls = pair.get(0L);
            if (pair.size() != 2 || cls == null || !(method instanceof String || method instanceof B1Bytes))
                throw failure(ctx, "Expected array($object, $method) or array($classname, $method)");
            fn = method(ctx, cls, method);
        } else if (callable instanceof B1Object obj) fn = method(ctx, obj.definition(), "__invoke");
        else if (callable instanceof String || callable instanceof B1Bytes || callable instanceof B1Closure) fn = function(ctx, callable);
        else throw failure(ctx, "ReflectionParameter::__construct(): Argument #1 ($function) must be a string, an array(class, method), or a callable object, " + ctx.typeName(callable) + " given");
        if (index instanceof Long offset) {
            if (offset >= 0 && offset < fn.params.size()) return new B1ReflectionParameter(fn, offset.intValue());
            throw failure(ctx, "The parameter specified by its offset could not be found");
        }
        for (int i = 0; i < fn.params.size(); i++)
            if (fn.params.get(i).name().equals(index.toString())) return new B1ReflectionParameter(fn, i);
        throw failure(ctx, "The parameter specified by its name could not be found");
    }

    boolean isInternal() {
        return (body == null || body.declaredFile == null) && (signature == null || signature.at() == null);
    }
    @Override String kind() { return lookup == null ? "ReflectionFunction" : "ReflectionMethod"; }
    @Override Object held() { return closure; }
    @Override int modifiers() { return closureInvocation() ? 1 : flags; }
    @Override int target() { return lookup == null ? 2 : 4; }
    @Override List<IrUnit.Attribute> attributes() {
        return signature != null ? signature.attributes() : body == null ? List.of() : body.attributes;
    }
    @Override Object query(B1RequestContext ctx, String op, Args args) {
        String file = body != null ? body.declaredFile : signature != null && signature.at() != null ? signature.at().file() : null;
        return switch (op) {
            case "__toString" -> bytes(format(ctx, ""));
            case "getFileName" -> file == null ? false : bytes(file);
            case "getStartLine" -> file == null ? false : (long)(body != null ? body.declaredLine : signature.at().line());
            case "getEndLine" -> file == null ? false : (long)(body != null ? body.endLine : signature.at().line());
            case "isInternal" -> file == null;
            case "isUserDefined" -> file != null;
            case "isClosure" -> lookup == null && closure != null;
            case "isAnonymous" -> closure != null && !closure.fake;
            case "isGenerator" -> body != null && body.generator;
            case "isVariadic" -> !params.isEmpty() && params.getLast().variadic();
            case "returnsReference" -> false;
            case "isDeprecated" -> IrUnit.Attribute.any(attributes(), "deprecated");
            case "getExtensionName" -> {
                String ext = file != null ? null : extensionOfFunction(body, declaring);
                yield ext == null ? false : bytes(ext);
            }
            case "getStaticVariables" -> staticVariables(ctx);
            case "hasReturnType" -> result != null;
            case "getReturnType" -> B1ReflectionType.of(ctx, result, declaring);
            case "hasTentativeReturnType" -> {
                if (file == null) throw ctx.unsupported(kind() + "::" + op);
                yield false;
            }
            case "getTentativeReturnType" -> {
                if (file == null) throw ctx.unsupported(kind() + "::" + op);
                yield null;
            }
            case "getNumberOfParameters" -> (long)params.size();
            case "getNumberOfRequiredParameters" -> (long)required;
            case "getParameters" -> {
                B1Array out = new B1Array(params.size());
                for (int i = 0; i < params.size(); i++) insert(ctx, out, null, new B1ReflectionParameter(this, i).object(ctx));
                yield out;
            }
            case "isConstructor" -> name.equalsIgnoreCase("__construct");
            case "isDestructor" -> name.equalsIgnoreCase("__destruct");
            case "hasPrototype" -> lookup.link().prototypes.containsKey(AsciiCase.lower(name));
            case "getPrototype" -> prototype(ctx).object(ctx);
            case "getClosureThis" -> closure == null ? null : B1Object.retain(closure.self);
            case "getClosureScopeClass" -> reflect(ctx, closure == null ? null : declaring);
            case "getClosureCalledClass" -> reflect(ctx, closure == null ? null : closure.self != null
                    ? closure.self.definition() : closure.called == null ? declaring : closure.called);
            case "getClosureUsedVariables" -> closure == null ? new B1Array(0) : closure.usedVariables(ctx);
            case "getClosure" -> {
                if (closureInvocation() && args.get(0) instanceof B1Closure c) yield B1Object.retain(c);
                if (lookup == null && closure != null) yield B1Object.retain(closure);
                B1Object receiver = receiver(ctx, op, args);
                yield new B1Closure(ctx, body, receiver, lookup, true);
            }
            case "invoke", "invokeArgs" -> {
                B1Closure invoked = closureInvocation() && args.get(0) instanceof B1Closure c ? c : null;
                // ReflectionMethod(Closure, 'bindTo'|'call')->invoke($closure, ...): that closure's own method
                B1Callable closureOp = lookup != null && lookup.lower().equals("closure") && args.get(0) instanceof B1Closure target
                        ? B1Reflection.closureMethod(ctx, target, AsciiCase.lower(name)) : null;
                B1Object receiver = closureOp != null ? null : invoked == null ? receiver(ctx, op, args) : invoked.self;
                int start = lookup == null ? 0 : 1;
                B1Array values = op.equals("invokeArgs") ? args.array(start) : args.pack(ctx, start);
                try {
                    if (lookup != null && body.isStatic) ctx.classRuntime.prepareCallable(body, lookup);
                    if (closureOp != null) yield ctx.callReflected(closureOp, null, null, values, null);
                    yield ctx.callReflected(invoked == null ? body : invoked.body, receiver,
                            invoked == null ? closure : invoked, values, null);
                } finally { values.release(ctx); }
            }
            default -> super.query(ctx, op, args);
        };
    }

    private boolean closureInvocation() {
        return lookup != null && lookup.lower().equals("closure") && name.equals("__invoke");
    }

    private B1Object receiver(B1RequestContext ctx, String op, Args args) {
        if (lookup == null) return closure == null ? null : closure.self;
        String display = declaring.name() + "::" + name + "()";
        if ((flags & 64) != 0) throw failure(ctx, "Trying to invoke abstract method " + display);
        if ((flags & 16) != 0) return null;
        if (args.get(0) == null) {
            if (op.equals("getClosure")) throw ctx.error("ValueError",
                    "ReflectionMethod::getClosure(): Argument #1 ($object) cannot be null for non-static methods");
            throw failure(ctx, "Trying to invoke non static method " + display + " without an object");
        }
        if (!(args.get(0) instanceof B1Object obj) || !obj.definition().isA(declaring))
            throw failure(ctx, "Given object is not an instance of the class this method was declared in");
        return obj;
    }
    private B1ReflectionFunction prototype(B1RequestContext ctx) {
        String key = AsciiCase.lower(name);
        String prototype = lookup.link().prototypes.get(key);
        if (prototype != null) return method(ctx, ctx.classDefinition(prototype), name);
        throw failure(ctx, "Method " + lookup.name() + "::" + name + " does not have a prototype");
    }

    private B1Array staticVariables(B1RequestContext ctx) {
        if (body == null || body.declaredFile == null) return new B1Array(0);
        B1Array result = closure != null && !closure.fake ? closure.usedVariables(ctx) : new B1Array(body.staticDecls.size());
        if (body.staticDecls.isEmpty()) return result;
        java.util.Map<String, B1Ref> live = closure != null && !closure.fake ? closure.liveStatics() : ctx.liveStaticVariables(body);
        try {
            for (B1Callable.StaticDecl decl : body.staticDecls) {
                B1Ref slot = live == null ? null : live.get(decl.name());
                if (slot != null) result.put(ctx, bytes(decl.name()), slot.reference() && slot.shared() ? slot : slot.get());
                else insert(ctx, result, decl.name(), decl.init() == null ? null : ctx.classRuntime.evaluate(decl.init(), body.scope));
            }
            return result;
        } catch (Throwable ex) { result.release(ctx); throw ex; }
    }

    String format(B1RequestContext ctx, String indent) {
        String file = body != null ? body.declaredFile : signature != null && signature.at() != null ? signature.at().file() : null;
        String header = lookup != null ? "Method" : closure != null ? "Closure" : "Function";
        String ext = file != null ? null : extensionOfFunction(body, declaring);
        StringBuilder tag = new StringBuilder(file != null ? "user" : ext == null ? "internal" : "internal:" + ext);
        if (lookup != null) {
            String key = AsciiCase.lower(name);
            if (declaring != lookup) tag.append(", inherits ").append(declaring.name());
            else if (lookup.parent() != null && lookup.parent().link().methodNames.containsKey(key)) {
                B1ReflectionFunction parentFn = method(ctx, lookup.parent(), name);
                if ((parentFn.modifiers() & 4) == 0) tag.append(", overwrites ").append(parentFn.declaring.name());
            }
            String proto = (declaring == lookup ? lookup : declaring).link().prototypes.get(key);
            if (proto != null) tag.append(", prototype ").append(ctx.classDefinition(proto).name());
            if (name.equalsIgnoreCase("__construct")) tag.append(", ctor");
        }
        int m = modifiers();
        String mods = lookup != null
                ? ((m & 64) != 0 ? "abstract " : "") + ((m & 32) != 0 ? "final " : "")
                  + ((m & 16) != 0 ? "static " : "") + visibilityName(m & 7) + " method " + name
                : (closure != null && !closure.fake && body != null && body.isStatic ? "static " : "") + "function " + name;
        StringBuilder sb = new StringBuilder(indent).append(header).append(" [ <").append(tag).append("> ")
                .append(mods).append(" ] {\n");
        if (file != null) {
            int start = body != null ? body.declaredLine : signature.at().line();
            int end = body != null ? body.endLine : signature.at().line();
            sb.append(indent).append("  @@ ").append(file).append(' ').append(start).append(" - ").append(end).append('\n');
        }
        if (closure != null && !closure.fake) {
            List<String> bound = closure.boundNames();
            if (!bound.isEmpty()) {
                sb.append('\n').append(indent).append("  - Bound Variables [").append(bound.size()).append("] {\n");
                for (int i = 0; i < bound.size(); i++)
                    sb.append(indent).append("      Variable #").append(i).append(" [ $").append(bound.get(i)).append(" ]\n");
                sb.append(indent).append("  }\n");
            }
        }
        if (!params.isEmpty() || result != null || file == null) {
            sb.append('\n').append(indent).append("  - Parameters [").append(params.size()).append("] {\n");
            for (int i = 0; i < params.size(); i++)
                sb.append(indent).append("    ").append(new B1ReflectionParameter(this, i).format(ctx)).append('\n');
            sb.append(indent).append("  }\n");
            if (result != null) sb.append(indent).append("  - Return [ ")
                    .append(B1ReflectionType.spelling(ctx, result, declaring)).append(" ]\n");
        }
        return sb.append(indent).append("}\n").toString();
    }
}
