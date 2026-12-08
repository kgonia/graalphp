package pl.codeloom.php.b1.runtime;

/** Named vtable for cross-hidden-class calls. The receiver is separate from positional PHP parameters. */
public abstract class B1Callable implements Cloneable {
    public static final Object OMITTED = new Object();
    private final boolean[] byRef;
    public boolean strictTypes, isStatic, evalBody, variadic, returnsByRef;
    /** True when any parameter (declared or variadic tail) is taken by reference. */
    public boolean hasByRef;
    public int methodBudget, requiredParams;
    /** 1 public, 2 protected, 4 private (ZEND_ACC_* bits). */
    public int visibility = 1;
    /** visibility, with 8 added when a parent's private method of the same name exists (ZEND_ACC_CHANGED). */
    public int access = 1;
    /** The unit was lowered at the B1 language level; its evals are too. */
    public boolean extendedLanguage;
    public String declaredFile, scope, root;
    /** The prototype's declaring root class (zend_get_function_root_class) for protected access checks. */
    String root() { return root != null ? root : scope; }
    public int declaredLine, endLine;
    public java.util.List<pl.codeloom.php.ir.IrUnit.Param> parameters = java.util.List.of();
    public String returnType;
    public boolean generator;
    public B1Callable[] siblings;
    public java.util.Map<Integer,B1ClassDecl> statementClasses = java.util.Map.of();
    public String display;
    /** Non-null for trivial 0-arg 1-property getters ({@code return $this->prop;}): property name and TYPE_* kind. */
    public String trivialGetterProp;
    public int trivialGetterType;
    /** Trivial method specialization kind for {@link B1MethodSite}: literal/const 0-arg getters and 1-arg setters. */
    public static final int TRIVIAL_NONE = 0, TRIVIAL_CONST_LITERAL = 1, TRIVIAL_CONST_CLASS = 2,
            TRIVIAL_SETTER_VOID = 3, TRIVIAL_SETTER_THIS = 4;
    public int trivialKind;
    /** Class ref "self"/"static" (TRIVIAL_CONST_CLASS) or target property name (TRIVIAL_SETTER_*). */
    public String trivialTarget;
    /** Class constant name for TRIVIAL_CONST_CLASS. */
    public String trivialConstName;
    /** Single-element list holding the immutable value (including null) for TRIVIAL_CONST_LITERAL. */
    public java.util.List<Object> trivialConstBox = java.util.List.of();
    /** Simple parameter TYPE_* kind for TRIVIAL_SETTER_*. */
    public int trivialParamType;
    /** Immutable cached backtrace metadata (file, function, optional class) safely published across workers. */
    record TraceMeta(B1Bytes file, B1Bytes func, B1Bytes cls) {}
    private static final B1Bytes EVAL_BYTES = B1Bytes.ofUtf8("eval").sealed();
    private volatile TraceMeta traceMeta;

    TraceMeta traceMeta() {
        TraceMeta m = traceMeta;
        if (m != null) return m;
        B1Bytes file = declaredFile == null ? null : B1Bytes.ofUtf8(declaredFile).sealed();
        B1Bytes func;
        B1Bytes cls = null;
        if (evalBody) {
            func = EVAL_BYTES;
        } else {
            String fn = display;
            if (fn == null) {
                func = null;
            } else {
                int sep = fn.startsWith("{closure:") ? -1 : fn.indexOf("::");
                if (sep >= 0) {
                    cls = B1Bytes.ofUtf8(fn.substring(0, sep)).sealed();
                    func = B1Bytes.ofUtf8(fn.substring(sep + 2)).sealed();
                } else {
                    func = B1Bytes.ofUtf8(fn).sealed();
                }
            }
        }
        m = new TraceMeta(file, func, cls);
        traceMeta = m;
        return m;
    }
    /** Generated callables and builtins take ownership of arguments a moving caller passes (see
     * B1RequestContext.moved); a call site php-src compiles frameless does not hand them to a builtin. */
    public boolean consumes;
    /** A borrowing call site's test: consumes, or a diagnostic can run PHP code. A pure leaf then takes its frame
     * path (B1RequestContext.enterLeaf), where that code could release the caller's holder of an argument, so the
     * caller moves its arguments to it. */
    public final boolean consumes(B1RequestContext ctx) { return consumes || ctx.diagnosticsRunCode(); }
    /** The callee takes over arguments whose only holder is the caller's send temporary (a new object, a call's
     * result): every generated callable and builtin. A pure leaf (consumes=false) then refuses its leaf entry and
     * its frame path owns them, so a write to the parameter releases the value where php-src's callee does. */
    public boolean takesOwned;
    /** The parameters whose CVs a fast body's leave does not release (B1Analysis.unreleasedParams); null when none.
     * After a failing parameter check the frame releases them with the others, in CV order (B1Frame.checkFast). */
    public java.util.BitSet unreleasedParams;
    /** The function reads its called class (static::, new static, get_called_class(), forwarding self:: and
     * parent:: calls): static calls hand it over ({@link B1RequestContext#prepareStatic}). */
    public boolean usesCalled;
    /** The body reads $this (ZEND_ACC_USES_THIS): a closure bound to an object cannot be unbound. */
    public boolean usesThis;
    /** The function's own #[...] attributes and each parameter's (empty when none has any): descriptor metadata
     * for Reflection, which no call reads. */
    public java.util.List<pl.codeloom.php.ir.IrUnit.Attribute> attributes = java.util.List.of();
    public java.util.List<java.util.List<pl.codeloom.php.ir.IrUnit.Attribute>> paramAttributes = java.util.List.of();
    /** Static variables declared in the function body in AST order (init null when omitted or dynamic). */
    public record StaticDecl(String name, pl.codeloom.php.ir.IrUnit.Expr init) {}
    public java.util.List<StaticDecl> staticDecls = java.util.List.of();
    /** The #[\SensitiveParameter] parameters (null: none): a trace shows their arguments as SensitiveParameterValue;
     * past the declared parameters, the variadic one's. */
    public java.util.BitSet sensitiveParams;
    /** The function's generated code (B1Compiler): its class when it is linked lazily, its fiber body. Null for
     * builtins and wrappers. Shared by copies. */
    public B1Code functionCode;
    /** For the callable a lazily linked function's stub linked: that stub, which PHP sees. Null otherwise. */
    B1Callable origin;
    /** The callable PHP sees for this one: a lazily linked function's stub ({@link B1LazyCallable}) for the callable
     * it linked, else this. Tables, closures and Reflection hold it. */
    public final B1Callable canonical() {
        B1Callable stub = origin;
        return stub != null ? stub : this;
    }
    /** Whether a and b are one function as PHP sees it: a frame runs a lazily linked function's linked callable,
     * while tables, closures and Reflection hold its stub. */
    static boolean same(B1Callable a, B1Callable b) {
        return a == b || a != null && b != null && a.canonical() == b.canonical();
    }
    /** The callable whose code runs for this one: itself, or a lazily linked function's callable (linked now when
     * it is not yet). A call site that caches its resolution keeps this. */
    public B1Callable linked(B1RequestContext ctx) { return this; }
    /** The linked callable, or null while a lazily linked function is not linked. */
    B1Callable linkedOrNull() { return this; }
    /** Takes from's metadata: every field but the parameter layout (the constructor's), what linking computes
     * ({@link #consumes}, {@link #unreleasedParams}) and {@link #origin}. A lazily linked function's callable takes
     * its stub's this way (B1Compiler). */
    public final void adopt(B1Callable from) {
        strictTypes = from.strictTypes;
        isStatic = from.isStatic;
        evalBody = from.evalBody;
        variadic = from.variadic;
        returnsByRef = from.returnsByRef;
        hasByRef = from.hasByRef;
        methodBudget = from.methodBudget;
        requiredParams = from.requiredParams;
        visibility = from.visibility;
        access = from.access;
        extendedLanguage = from.extendedLanguage;
        declaredFile = from.declaredFile;
        scope = from.scope;
        root = from.root;
        declaredLine = from.declaredLine;
        endLine = from.endLine;
        parameters = from.parameters;
        returnType = from.returnType;
        generator = from.generator;
        siblings = from.siblings;
        statementClasses = from.statementClasses;
        display = from.display;
        takesOwned = from.takesOwned;
        usesCalled = from.usesCalled;
        usesThis = from.usesThis;
        attributes = from.attributes;
        paramAttributes = from.paramAttributes;
        staticDecls = from.staticDecls;
        sensitiveParams = from.sensitiveParams;
        refTail = from.refTail;
        functionCode = from.functionCode;
        trivialGetterProp = from.trivialGetterProp;
        trivialGetterType = from.trivialGetterType;
        trivialKind = from.trivialKind;
        trivialTarget = from.trivialTarget;
        trivialConstName = from.trivialConstName;
        trivialConstBox = from.trivialConstBox;
        trivialParamType = from.trivialParamType;
        traceMeta = null;
    }

    @HotPath
    public final Object callSlice(B1RequestContext ctx, B1Object self, B1Array args, int offset, int length) {
        if (hasByRef) return callSliceByRef(ctx, self, args, offset, length);
        return switch (length) {
            case 0 -> invoke0(ctx, self);
            case 1 -> invoke1(ctx, self, args.valueAt(offset));
            case 2 -> invoke2(ctx, self, args.valueAt(offset), args.valueAt(offset + 1));
            case 3 -> invoke3(ctx, self, args.valueAt(offset), args.valueAt(offset + 1), args.valueAt(offset + 2));
            default -> callSliceMany(ctx, self, args, offset, length);
        };
    }
    private Object callSliceMany(B1RequestContext ctx, B1Object self, B1Array args, int offset, int length) {
        Object[] result = new Object[length];
        for (int i = 0; i < length; i++) result[i] = args.valueAt(offset + i);
        return invoke(ctx, self, result);
    }
    /** Emits by-reference warnings when call_user_func passes positional values to a by-ref callee. */
    final void warnByRefValues(B1RequestContext ctx, int count) {
        for (int i = 0; i < count; i++) {
            if (byRef(i)) {
                ctx.diagnostic("Warning", display + "(): Argument #" + (i + 1) + paramLabel(i)
                        + " must be passed by reference, value given");
            }
        }
    }
    private Object callSliceByRef(B1RequestContext ctx, B1Object self, B1Array args, int offset, int length) {
        return switch (length) {
            case 0 -> invoke0(ctx, self);
            case 1 -> invoke1(ctx, self, forwarded(ctx,args,offset,0));
            case 2 -> invoke2(ctx, self, forwarded(ctx,args,offset,0), forwarded(ctx,args,offset+1,1));
            case 3 -> invoke3(ctx, self, forwarded(ctx,args,offset,0), forwarded(ctx,args,offset+1,1), forwarded(ctx,args,offset+2,2));
            default -> invoke(ctx, self, arguments(ctx,args, offset, length));
        };
    }
    Object named(B1RequestContext ctx, B1Object self, B1Array args, int start, int count) {
        if (variadic || isMagicCall()) return namedViaCollector(ctx, self, args, start, count);
        if (count > 2) return namedMany(ctx,self,args,start,count);
        int first = position(ctx,args.keyAt(start),0);
        Object a = forwarded(ctx,args,start,first);
        int second = -1;
        Object b = OMITTED;
        if (count == 2) {
            Object key = args.keyAt(start+1);
            if (!(key instanceof B1Bytes) && args.keyAt(start) instanceof B1Bytes) throw positionalAfterNamed(ctx);
            second = position(ctx,key,1);
            if (second == first) throw duplicate(ctx,key);
            b = forwarded(ctx,args,start+1,second);
        }
        if (Math.max(first,second) > 1) return sparse(ctx,self,new ShortNamed(first,a,second,b));
        if (count == 1 && first == 0) return invoke1(ctx,self,a);
        return first == 0 ? invoke2(ctx,self,a,b) : invoke2(ctx,self,b,a);
    }

    record ShortNamed(int first,Object a,int second,Object b) {
        int count() { return Math.max(first,second)+1; }
        Object at(int i) { return i == first ? a : i == second ? b : OMITTED; }
    }
    Object sparse(B1RequestContext ctx,B1Object self,ShortNamed args) { return invoke1(ctx,self,args); }

    private int position(B1RequestContext ctx,Object key,int index) {
        if (!(key instanceof B1Bytes string)) return index;
        String name = string.toString();
        for (int i = 0; i < arity(); i++) if (locals[i].equals(name)) return i;
        throw ctx.error("Error","Unknown named parameter $" + name);
    }
    private B1Thrown positionalAfterNamed(B1RequestContext ctx) {
        return ctx.error("Error","Cannot use positional argument after named argument");
    }
    private B1Thrown duplicate(B1RequestContext ctx,Object key) {
        return ctx.error("Error","Named parameter $" + key + " overwrites previous argument");
    }
    private Object namedMany(B1RequestContext ctx,B1Object self,B1Array args,int start,int count) {
        return invoke(ctx,self,namedArguments(ctx,args,start,count));
    }
    /** Variadic or __call/__callStatic target invoked via call_user_func_array with string keys. */
    private Object namedViaCollector(B1RequestContext ctx, B1Object self, B1Array args, int start, int count) {
        B1ArgCollector col = B1ArgCollector.acquire(ctx, this, false);
        try {
            col.unpackSlice(ctx, args, start, count);
            return col.invoke(ctx, self, null, ctx.frame(), false, false, null, null);
        } catch (Throwable ex) {
            col.unwind(ctx, ex);
            B1Thrown.propagate(ex);
            return null;
        }
    }
    /** The positional arguments of an array's range whose string keys name parameters (OMITTED: skipped), with
     * named()'s errors and by-reference warnings. */
    final Object[] namedArguments(B1RequestContext ctx,B1Array args,int start,int count) {
        Object[] values = new Object[Math.max(arity(),count)];
        java.util.Arrays.fill(values,OMITTED);
        int highest = 0;
        boolean named = false;
        for (int i = 0; i < count; i++) {
            Object key = args.keyAt(start+i);
            if (key instanceof B1Bytes) named = true;
            else if (named) throw positionalAfterNamed(ctx);
            int pos = position(ctx,key,i);
            if (values[pos] != OMITTED) throw duplicate(ctx,key);
            values[pos] = forwarded(ctx,args,start+i,pos);
            highest = Math.max(highest,pos+1);
        }
        return java.util.Arrays.copyOf(values,highest);
    }
    final Object forwarded(B1RequestContext ctx,B1Array args,int offset,int param) {
        if (hasByRef && byRef(param)) {
            if (args.rawAt(offset) instanceof B1Ref ref && ref.reference()) return ref;
            ctx.diagnostic("Warning",display + "(): Argument #" + (param+1) + paramLabel(param)
                    + " must be passed by reference, value given");
        }
        return args.valueAt(offset);
    }
    private Object[] arguments(B1RequestContext ctx,B1Array args, int offset, int length) {
        Object[] result = new Object[length];
        for (int i = 0; i < length; i++) result[i] = forwarded(ctx,args,offset+i,i);
        return result;
    }
    final String[] locals;
    protected B1Callable(boolean[] byRef, String[] locals) {
        this.byRef = byRef.clone();
        this.locals = locals.clone();
        boolean anyRef = false;
        for (boolean r : byRef) if (r) { anyRef = true; break; }
        this.hasByRef = anyRef;
    }
    boolean isMagicCall() { return false; }
    final int arity() { return byRef.length; }
    /** Arguments past the declared parameters are by reference too (a builtin's or user function's &...$vars). */
    public boolean refTail;
    /** A parameter's name in messages; past the declared ones, the variadic parameter's. */
    public final String paramName(int index) { return index < byRef.length ? locals[index] : locals[byRef.length - 1]; }
    /** Formatted parameter label for by-reference diagnostics: empty for a variadic parameter, else " ($name)". */
    final String paramLabel(int index) {
        return variadic && index >= byRef.length - 1 ? "" : " ($" + paramName(index) + ")";
    }
    /** A positional argument a leaf call can take as it is (no skipped parameter, no named arguments). */
    public static boolean positional(Object argument) { return argument != OMITTED && !(argument instanceof ShortNamed); }
    public final boolean byRef(int index) { return index < byRef.length ? byRef[index] : refTail; }

    public Object invokeFrameless1(B1RequestContext ctx,B1Object self,Object a) { return invoke1(ctx,self,a); }
    public Object invokeFrameless2(B1RequestContext ctx,B1Object self,Object a,Object b) { return invoke2(ctx,self,a,b); }

    public int resumeFrame(B1RequestContext ctx,B1Object self,B1Frame frame) { throw new IllegalStateException("Not a generator"); }

    /** A fast function's call inside a fiber (its fast run's prologue): a parked fiber holds the call's frame, whose
     * CVs and temporaries the cycle collector must see, so the call runs the function's frame-based body, a class of
     * its own linked by the first such call ({@link B1Code#fiberBody}). Three fixed arguments go as an array. */
    public final Object runInFiber(B1RequestContext ctx, B1Object self, Object[] argv, Object a, Object b, Object c) {
        B1Callable body = functionCode.fiberBody(ctx);
        if (argv == null && c != OMITTED) return body.runAs(ctx, self, this, new Object[]{a, b, c}, null, null);
        return body.runAs(ctx, self, this, argv, a, b);
    }
    /** A fiber body's frame-based run for callable (B1ClassFileEmitter.fiberBody). */
    public Object runAs(B1RequestContext ctx, B1Object self, B1Callable callable, Object[] argv, Object a, Object b) {
        throw new IllegalStateException("Not a fiber body");
    }

    /** A trait method bound into a class: the same code with the using class as its scope (zend_add_trait_method). */
    public B1Callable copyFor(String scope, String display, int visibility, boolean isStatic) {
        try {
            B1Callable copy = (B1Callable) super.clone();
            copy.traceMeta = null;
            copy.scope = scope;
            copy.root = scope;
            copy.display = display;
            copy.visibility = visibility;
            copy.access = visibility;
            copy.isStatic = isStatic;
            copy.origin = null;
            return copy;
        } catch (CloneNotSupportedException e) {
            throw new IllegalStateException(e);
        }
    }

    /** A copy with updated inheritance metadata (ZEND_ACC_CHANGED access bit and prototype root class). */
    public B1Callable withInheritance(int access, String root) {
        try {
            B1Callable copy = (B1Callable) super.clone();
            copy.access = access;
            copy.root = root;
            copy.origin = null;
            return copy;
        } catch (CloneNotSupportedException e) {
            throw new IllegalStateException(e);
        }
    }

    public abstract Object invoke0(B1RequestContext ctx, B1Object self);
    public abstract Object invoke1(B1RequestContext ctx, B1Object self, Object a);
    public abstract Object invoke2(B1RequestContext ctx, B1Object self, Object a, Object b);
    public abstract Object invoke(B1RequestContext ctx, B1Object self, Object[] args);
    /** Three positional arguments. Generated fast functions take them without an argument array. */
    public Object invoke3(B1RequestContext ctx, B1Object self, Object a, Object b, Object c) {
        return invoke(ctx, self, new Object[]{a, b, c});
    }
}
