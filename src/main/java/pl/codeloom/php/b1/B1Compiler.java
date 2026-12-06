package pl.codeloom.php.b1;

import pl.codeloom.php.b1.runtime.B1Callable;
import pl.codeloom.php.b1.runtime.B1ClassDecl;
import pl.codeloom.php.b1.runtime.B1RequestContext;
import pl.codeloom.php.ir.IrSourceSpan;
import pl.codeloom.php.ir.IrUnit;
import pl.codeloom.php.ir.PhpIrLowerer;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static pl.codeloom.php.ir.AsciiCase.lower;

/** Only the named vtable, its CV names and signature survive linking. */
public final class B1Compiler {
    private B1Compiler() {}
    /** A linked unit. It holds no request state, so several requests can install the same hidden classes. */
    public record CompiledFile(B1Callable entry, int lintedClasses, int outlinedHelperCount, int maxMethodBytes,
                               java.util.List<MethodSize> methods, String path, java.util.Map<String,B1Callable> functions,
                               java.util.List<B1ClassDecl> classes, B1Symbols symbols,
                               java.util.List<IrUnit.Diagnostic> diagnostics) {
        public void install(B1RequestContext ctx) {
            ctx.useSymbols(symbols);
            ctx.install(path,entry,functions,classes,diagnostics);
            ctx.linked(lintedClasses,outlinedHelperCount,maxMethodBytes);
        }
    }
    public record MethodSize(String function, String hiddenClass, String method, int bytes) {}

    public static CompiledFile compile(Path file, B1RequestContext ctx) throws IOException {
        return compile(PhpIrLowerer.lowerFile(file.toString(), Files.readAllBytes(file)), ctx);
    }

    public static CompiledFile compile(IrUnit unit, B1RequestContext ctx) {
        return compile(unit, ctx, 7500);
    }
    public static CompiledFile compile(IrUnit unit, B1RequestContext ctx, int maxMethodBytes) {
        return compile(unit,ctx,maxMethodBytes,false,false,null);
    }
    /** A unit lowered at the B1 language level ({@link PhpIrLowerer#lowerB1File}); its evals keep that level. */
    public static CompiledFile compileB1(IrUnit unit, B1RequestContext ctx, int maxMethodBytes) {
        return compile(unit,ctx,maxMethodBytes,false,true,null);
    }

    public static Object eval(B1RequestContext ctx, byte[] code, IrSourceSpan callerSpan,
                              pl.codeloom.php.b1.runtime.B1Object self, int budget, boolean extended) {
        String path = callerSpan.file() + "(" + callerSpan.line() + ") : eval()'d code";
        byte[] source = java.util.Arrays.copyOf("<?php ".getBytes(StandardCharsets.US_ASCII),6 + code.length);
        System.arraycopy(code,0,source,6,code.length);
        try {
            IrUnit unit = extended ? PhpIrLowerer.lowerB1Eval(path,source,ctx::hasFunction,ctx::hasClass,self != null)
                    : PhpIrLowerer.lowerEval(path,source,ctx::hasFunction,ctx::hasClass,self != null);
            String key = (self != null ? "this:" : "") + new String(source,StandardCharsets.ISO_8859_1);
            return compile(unit,ctx,budget,true,extended,key).entry().invoke0(ctx,self);
        } catch (pl.codeloom.php.parser.zend.ZendCompileError ex) {
            throw ctx.compileError(ex.className(),ex.messageBytes(),ex.atExecutedLine() ? callerSpan.file() : path,
                    ex.atExecutedLine() ? callerSpan.line() : ex.line());
        }
    }

    /** include/require[_once] (ZEND_INCLUDE_OR_EVAL flags 2, 4, 8, 16). Inside a function the file runs in the
     * including scope: its variables are the function's, and $this and the class scope are the caller's. A file that
     * cannot be opened warns; include then returns false, require throws. */
    public static Object include(B1RequestContext ctx, String path, int kind, IrSourceSpan caller, int budget,
                                 pl.codeloom.php.b1.runtime.B1Object self) {
        Object url = ctx.openUrlForInclude(path, kind);
        if (url != null) return url instanceof Boolean ? url : loadUrl(ctx, url, kind, budget, !ctx.atTopLevel(), self);
        Path file = resolve(ctx.realIncludePath(path), new IrSourceSpan(ctx.realIncludePath(caller.file()), caller.line()));
        if (file == null) return ctx.includeFailed(path, kind);
        return load(ctx, file, kind, budget, !ctx.atTopLevel(), self);
    }

    /** Runs a script at the B1 language level like a CLI request would, without the request shutdown (the host
     * calls it). Linked through the context's code cache when it has one. Returns the script's owned result. */
    public static Object runScript(B1RequestContext ctx, Path file, int budget) {
        return load(ctx, file.toAbsolutePath(), 8, budget, false, null);
    }

    /** Links only the named top-level declarations of an unmodified file ({@link PhpIrLowerer#lowerB1Declarations}). */
    public static CompiledFile linkDeclarations(B1RequestContext ctx, Path file, Set<String> names, int budget) {
        byte[] bytes;
        String real;
        try {
            real = ctx.logicalPath(file.toRealPath().toString());
            bytes = Files.readAllBytes(file);
        } catch (IOException ex) { throw new UncheckedIOException(ex); }
        String key = new java.util.TreeSet<>(names) + new String(bytes,StandardCharsets.ISO_8859_1);
        B1CodeCache cache = ctx.codeCache();
        IrUnit unit = cache == null ? PhpIrLowerer.lowerB1Declarations(real,bytes,names)
                : cache.unit(real,key,() -> PhpIrLowerer.lowerB1Declarations(real,bytes,names));
        return compile(unit,ctx,budget,false,true,key);
    }

    private static Object load(B1RequestContext ctx, Path file, int kind, int budget, boolean scoped,
                               pl.codeloom.php.b1.runtime.B1Object self) {
        String real;
        byte[] bytes;
        try {
            real = file.toRealPath().toString();
            bytes = Files.readAllBytes(file);
        } catch (IOException ex) { throw new UncheckedIOException(ex); }
        boolean once = kind == 4 || kind == 16;
        if (once && ctx.wasIncluded(real)) return Boolean.TRUE;
        B1CodeCache cache = ctx.codeCache();
        String source = new String(bytes,StandardCharsets.ISO_8859_1);
        String name = ctx.logicalPath(real); // __FILE__ and diagnostics: the logical name of a file under the script's
        IrUnit unit = lowerFile(ctx,cache,name,bytes,source);
        ctx.markIncluded(real);
        B1Callable entry = compile(unit,ctx,budget,false,true,source).entry();
        return scoped ? ctx.executeScoped(entry, self) : ctx.execute(entry);
    }

    /**
     * A file's source lowered (through the code cache when there is one). A syntax error is compile_file's ParseError
     * (or CompileError), thrown where the file is loaded with the file's name and line, so a script can catch it and
     * an uncaught one is the request's fatal error. One php-src gives the running code's place (or that chains a
     * pending one) stays the parser's.
     */
    private static IrUnit lowerFile(B1RequestContext ctx, B1CodeCache cache, String name, byte[] bytes, String source) {
        try {
            return cache == null ? PhpIrLowerer.lowerB1File(name,bytes,ctx::hasFunction,ctx::hasClass)
                    : cache.unit(name,source,() -> PhpIrLowerer.lowerB1File(name,bytes,ignored -> false,ignored -> false));
        } catch (pl.codeloom.php.parser.zend.ZendCompileError ex) {
            if (ex.atExecutedLine() || ex.previous() != null) throw ex;
            throw ctx.compileError(ex.className(),ex.messageBytes(),name,ex.line());
        }
    }

    /** A user wrapper's stream for include (zend_include_or_eval with a path php_resolve_path can't resolve): *_once
     * looks the opened name up only now, closing the stream if it was included already; else the source is read
     * (zend_stream_fixup) and compiled, and the stream closed before the file runs. */
    private static Object loadUrl(B1RequestContext ctx, Object opened, int kind, int budget, boolean scoped,
                                  pl.codeloom.php.b1.runtime.B1Object self) {
        String name = B1RequestContext.includedUrlName(opened);
        B1Callable entry;
        try {
            if ((kind == 4 || kind == 16) && ctx.wasIncludedUrl(name)) entry = null;
            else {
                ctx.markIncludedUrl(name);
                byte[] bytes = B1RequestContext.readIncludedUrl(opened);
                String source = new String(bytes,StandardCharsets.ISO_8859_1);
                IrUnit unit = lowerFile(ctx,ctx.codeCache(),name,bytes,source);
                entry = compile(unit,ctx,budget,false,true,source).entry();
            }
        } catch (Throwable ex) {
            // a read or compile failure leaves its exception pending: the stream goes without stream_close()
            B1RequestContext.abandonIncludedUrl(opened, ex);
            throw ex;
        }
        B1RequestContext.closeIncludedUrl(opened);
        if (entry == null) return Boolean.TRUE;
        return scoped ? ctx.executeScoped(entry, self) : ctx.execute(entry);
    }

    /** Absolute paths, then (like php_resolve_path without include_path entries other than ".") the working
     * directory and, for names not starting with ./ or ../, the including file's directory. */
    private static Path resolve(String path, IrSourceSpan caller) {
        try {
            Path p = Path.of(path);
            if (p.isAbsolute()) return Files.isRegularFile(p) ? p : null;
            Path fromCwd = Path.of("").toAbsolutePath().resolve(p);
            if (Files.isRegularFile(fromCwd)) return fromCwd;
            boolean explicit = path.startsWith("./") || path.startsWith("../") || path.startsWith(".\\") || path.startsWith("..\\");
            if (!explicit) {
                Path dir = Path.of(caller.file()).toAbsolutePath().getParent();
                if (dir != null && Files.isRegularFile(dir.resolve(p))) return dir.resolve(p);
            }
            return null;
        } catch (InvalidPathException ex) { return null; }
    }

    private static CompiledFile compile(IrUnit unit, B1RequestContext ctx, int maxMethodBytes, boolean eval, boolean extended,
                                        String sourceKey) {
        Set<Integer> statementBound = statementBound(unit, ctx);
        B1CodeCache cache = ctx.codeCache();
        B1Symbols symbols = ctx.symbols();
        CompiledFile file = cache == null || sourceKey == null ? link(unit,statementBound,maxMethodBytes,eval,extended,symbols)
                : cache.linked(new B1CodeCache.Key(unit.file(),sourceKey,maxMethodBytes,eval,extended,Set.copyOf(statementBound)),
                        () -> link(unit,statementBound,maxMethodBytes,eval,extended,symbols));
        file.install(ctx);
        return file;
    }

    /** Classes that bind at their declaration statement: duplicates, already-declared names, and __toString holders. */
    private static Set<Integer> statementBound(IrUnit unit, B1RequestContext ctx) {
        // zend_compile_class_decl's early binding: a top-level class without interfaces or traits (__toString adds
        // Stringable) binds before the file runs when its name is free and its parent is already declared (by an
        // earlier file, or earlier in this one); every other declaration binds when its statement runs.
        Set<Integer> statementBound = new HashSet<>();
        Set<String> hoisted = new HashSet<>();
        Set<String> seenClasses = new HashSet<>();
        Set<String> deferredNames = new HashSet<>();
        Set<Integer> nested = nestedDeclarations(unit, true);
        for (IrUnit.IrClass cls : unit.classes()) {
            String name = lower(cls.name());
            if (nested.contains(cls.id()) || name.contains("@anonymous")) { statementBound.add(cls.id()); deferredNames.add(name); continue; }
            boolean early = !ctx.hasClass(name) && seenClasses.add(name) && cls.interfaces().isEmpty() && cls.traits().isEmpty()
                    && (cls.flags() & IrUnit.IrClass.CLASS_ENUM) == 0
                    && cls.methods().stream().noneMatch(id -> unit.functions().get(id).name().equalsIgnoreCase("__toString"))
                    && (cls.parent() == null || ctx.hasClass(lower(cls.parent())) || hoisted.contains(lower(cls.parent())))
                    && (cls.parent() == null || !referencesDeferredType(cls, deferredNames));
            if (early) hoisted.add(name);
            else {
                statementBound.add(cls.id());
                deferredNames.add(name);
            }
        }
        return statementBound;
    }
    /** The classes (or functions) the unit declares by a statement that is not at the file's top level: in a block
     * (if (!function_exists(...)) function f() {}) or in a function body. Those are declared when the statement runs. */
    private static Set<Integer> nestedDeclarations(IrUnit unit, boolean classes) {
        Set<Integer> found = new HashSet<>();
        for (IrUnit.IrFunction f : unit.functions()) collectDeclarations(f.body(), !f.fileBody(), classes, found);
        return found;
    }
    private static void collectDeclarations(List<IrUnit.Statement> body, boolean nested, boolean classes, Set<Integer> found) {
        for (IrUnit.Statement s : body) switch (s) {
            case IrUnit.ClassDeclaration d -> { if (classes && nested) found.add(d.id()); }
            case IrUnit.FunctionDeclaration d -> { if (!classes) found.add(d.id()); }
            case IrUnit.Branch b -> { collectDeclarations(b.yes(), true, classes, found); collectDeclarations(b.no(), true, classes, found); }
            case IrUnit.Loop l -> { collectDeclarations(l.init(), true, classes, found); collectDeclarations(l.body(), true, classes, found);
                collectDeclarations(l.step(), true, classes, found); }
            case IrUnit.Each e -> collectDeclarations(e.body(), true, classes, found);
            case IrUnit.TryCatch t -> { collectDeclarations(t.body(), true, classes, found); collectDeclarations(t.handler(), true, classes, found); }
            case IrUnit.Finally t -> { collectDeclarations(t.body(), true, classes, found); collectDeclarations(t.cleanup(), true, classes, found); }
            default -> {}
        }
    }
    /** Whether a class's method signatures mention a class declared statement-bound earlier in the same unit. */
    private static boolean referencesDeferredType(IrUnit.IrClass cls, Set<String> deferredNames) {
        if (deferredNames.isEmpty()) return false;
        for (IrUnit.MethodSignature sig : cls.signatures()) {
            if (typeMentions(sig.returnType(), deferredNames)) return true;
            for (IrUnit.Param p : sig.params()) if (typeMentions(p.type(), deferredNames)) return true;
        }
        return false;
    }
    private static boolean typeMentions(String type, Set<String> names) {
        if (type == null) return false;
        String body = type.startsWith("?") ? type.substring(1) : type;
        for (String part : body.split("[|&]", -1)) {
            String trimmed = part.trim();
            if (trimmed.startsWith("\\")) trimmed = trimmed.substring(1);
            if (!trimmed.isEmpty() && names.contains(lower(trimmed))) return true;
        }
        return false;
    }

    /** -Db1.profileClasses=true (profiling only): generated classes become ordinary classes named after their PHP
     * function, each in its own loader, so profilers that skip hidden frames (JFR) attribute samples to them. */
    static final boolean PROFILE_CLASSES = Boolean.getBoolean("b1.profileClasses");
    private static MethodHandles.Lookup profileClass(byte[] bytes, List<byte[]> blobs) throws IllegalAccessException {
        var loader = new ClassLoader(B1Compiler.class.getClassLoader()) {
            Class<?> define() { return defineClass(null, bytes, 0, bytes.length); }
        };
        Class<?> cls = loader.define();
        B1LiteralBlob.PROFILE_DATA.put(cls, List.copyOf(blobs));
        return MethodHandles.privateLookupIn(cls, MethodHandles.lookup());
    }

    /** Method IDs of final classes in this unit with no parent, traits, or __get: $this->prop in them cannot trigger __get. */
    private static Set<Integer> plainFinalMethods(IrUnit unit) {
        Set<Integer> result = new HashSet<>();
        for (IrUnit.IrClass cls : unit.classes()) {
            if ((cls.flags() & IrUnit.IrClass.CLASS_FINAL) == 0 || cls.parent() != null || !cls.traits().isEmpty()) continue;
            boolean hasGet = cls.properties().stream().anyMatch(prop -> prop.access() != null);
            for (int id : cls.methods()) {
                if ("__get".equalsIgnoreCase(unit.functions().get(id).name())) { hasGet = true; break; }
            }
            if (!hasGet) result.addAll(cls.methods());
        }
        return result;
    }

    /** For methods of a class with no parent and no traits: maps each declared instance property name to its slot index. */
    private static Map<Integer, Map<String, Integer>> ownPropSlots(IrUnit unit) {
        Map<Integer, Map<String, Integer>> result = new HashMap<>();
        for (IrUnit.IrClass cls : unit.classes()) {
            if (cls.parent() != null || !cls.traits().isEmpty()) continue;
            Map<String, Integer> slots = new HashMap<>();
            int idx = 0;
            for (IrUnit.PropertyDef prop : cls.properties()) {
                if (!prop.isStatic()) {
                    if (prop.access() == null) slots.put(prop.name(), idx);
                    idx++;
                }
            }
            if (slots.isEmpty()) continue;
            Map<String, Integer> map = Map.copyOf(slots);
            for (int id : cls.methods()) result.put(id, map);
        }
        return result;
    }

    private static CompiledFile link(IrUnit unit, Set<Integer> statementBound, int maxMethodBytes, boolean eval, boolean extended,
                                     B1Symbols symbols) {
        Set<Integer> plainFinalMethods = plainFinalMethods(unit);
        Map<Integer, Map<String, Integer>> ownPropSlots = ownPropSlots(unit);
        int helpers = 0, max = 0;
        List<B1Callable> linked = new ArrayList<>();
        List<MethodSize> sizes = new ArrayList<>();
        for (IrUnit.IrFunction function : unit.functions()) {
            boolean plainThis = !function.closure() && plainFinalMethods.contains(function.id());
            Map<String, Integer> ownSlots = !function.closure() ? ownPropSlots.getOrDefault(function.id(), Map.of()) : Map.of();
            B1Cfg cfg = B1CfgLowerer.lower(function, statementBound);
            B1ClassFileEmitter.Emission emission = B1ClassFileEmitter.measured(
                    cfg, maxMethodBytes, symbols, plainThis, ownSlots);
            helpers += emission.helpers();
            max = Math.max(max,emission.maxCode());
            byte[] bytes = emission.bytes();
            B1Lint.requireClean(bytes, B1Lint.Kind.EMITTED);
            String dump = System.getProperty("b1.dump");
            if (dump != null && function.name().matches(dump)) {
                try { Files.write(Path.of(System.getProperty("java.io.tmpdir"), "b1dump-" + function.name().replaceAll("[^A-Za-z0-9_]","_") + ".class"), bytes); }
                catch (IOException ex) { throw new UncheckedIOException(ex); }
            }
            try {
                var lookup = PROFILE_CLASSES ? profileClass(bytes, emission.blobs())
                        : emission.blobs().isEmpty() ? MethodHandles.lookup().defineHiddenClass(bytes, false)
                        : MethodHandles.lookup().defineHiddenClassWithClassData(bytes, java.util.List.copyOf(emission.blobs()), false);
                var ctor = lookup.findConstructor(lookup.lookupClass(),
                        MethodType.methodType(void.class, boolean[].class, String[].class));
                boolean[] refs = new boolean[function.params().size()];
                for (int i = 0; i < refs.length; i++) refs[i] = function.params().get(i).byRef();
                B1Callable callable = (B1Callable)ctor.invoke(refs, cfg.function().locals().toArray(String[]::new));
                callable.requiredParams = function.requiredParams();
                callable.parameters = function.params();
                callable.returnType = function.returnType();
                callable.endLine = function.endLine();
                callable.generator = function.generator();
                callable.display = function.owner() == null ? function.name() : function.owner() + "::" + function.name();
                callable.evalBody = eval && function.fileBody();
                // Interned: a private member's visibility test then succeeds on String identity.
                callable.scope = function.owner() == null ? null : lower(function.owner()).intern();
                callable.declaredFile = function.at().file();
                callable.declaredLine = function.at().line();
                callable.methodBudget = maxMethodBytes;
                callable.variadic = !function.params().isEmpty() && function.params().getLast().variadic();
                callable.refTail = callable.variadic && function.params().getLast().byRef();
                callable.strictTypes = unit.strictTypes();
                callable.isStatic = function.isStatic();
                callable.returnsByRef = function.returnsByRef();
                callable.usesCalled = B1Analysis.usesCalledClass(function);
                callable.usesThis = B1Analysis.usesThis(function);
                callable.visibility = function.visibility();
                callable.access = function.visibility();
                callable.extendedLanguage = extended;
                attributes(callable, function);
                boolean hasLeaf = false;
                for (var method : java.lang.classfile.ClassFile.of().parse(bytes).methods()) {
                    String mname = method.methodName().stringValue();
                    if (mname.equals("runLeaf")) hasLeaf = true;
                    sizes.add(new MethodSize(callable.display, callable.getClass().getName(), mname,
                            method.findAttribute(java.lang.classfile.Attributes.code()).orElseThrow().codeLength()));
                }
                B1Analysis.Facts facts = B1Analysis.facts(cfg);
                callable.consumes = !(hasLeaf && B1Analysis.pureLeaf(cfg, facts, plainThis));
                callable.takesOwned = true;
                java.util.BitSet unreleased = B1Analysis.unreleasedParams(cfg, facts);
                callable.unreleasedParams = unreleased.isEmpty() ? null : unreleased;
                linked.add(callable);
            } catch (RuntimeException | Error ex) { throw ex; }
            catch (Throwable ex) { throw new IllegalStateException("linking " + function.name(), ex); }
        }
        var siblings = linked.toArray(B1Callable[]::new);
        for (var callable : siblings) callable.siblings = siblings;
        var functions = new HashMap<String, B1Callable>();
        // a function declared by a statement (in a block or a function body) is declared when that statement runs
        Set<Integer> declaredLater = nestedDeclarations(unit, false);
        for (var f : unit.functions()) {
            if (!f.fileBody() && !f.closure() && f.owner() == null && !declaredLater.contains(f.id()))
                functions.put(lower(f.name()).intern(), linked.get(f.id()));
        }
        List<B1ClassDecl> classes = new ArrayList<>();
        Map<Integer, B1ClassDecl> lateClasses = new HashMap<>();
        for (var cls : unit.classes()) {
            B1ClassDecl template = template(unit, cls, linked);
            if (statementBound.contains(cls.id())) lateClasses.put(cls.id(), template);
            else classes.add(template);
        }
        // every body of the unit can declare one of its classes (a nested declaration in a function body)
        java.util.Map<Integer,B1ClassDecl> late = java.util.Map.copyOf(lateClasses);
        for (B1Callable callable : siblings) callable.statementClasses = late;
        return new CompiledFile(linked.getFirst(), linked.size(), helpers, max, java.util.List.copyOf(sizes),
                unit.file(), java.util.Map.copyOf(functions), java.util.List.copyOf(classes), symbols, unit.diagnostics());
    }

    /** A function's attributes, parameter attributes and static variable declarations (descriptor metadata). */
    private static void attributes(B1Callable callable, IrUnit.IrFunction function) {
        callable.attributes = function.attributes();
        List<B1Callable.StaticDecl> statics = new ArrayList<>();
        collectStatics(function.body(), function.locals(), statics);
        if (!statics.isEmpty()) callable.staticDecls = List.copyOf(statics);
        boolean any = false;
        for (IrUnit.Param p : function.params()) any |= !p.attributes().isEmpty();
        if (!any) return;
        List<List<IrUnit.Attribute>> params = new ArrayList<>();
        java.util.BitSet sensitive = new java.util.BitSet();
        for (int i = 0; i < function.params().size(); i++) {
            List<IrUnit.Attribute> attributes = function.params().get(i).attributes();
            params.add(attributes);
            if (IrUnit.Attribute.any(attributes, "sensitiveparameter")) sensitive.set(i);
        }
        callable.paramAttributes = List.copyOf(params);
        callable.sensitiveParams = sensitive.isEmpty() ? null : sensitive;
    }
    private static void collectStatics(List<IrUnit.Statement> body, List<String> locals, List<B1Callable.StaticDecl> out) {
        for (IrUnit.Statement s : body) switch (s) {
            case IrUnit.Region r -> {
                if (r.action() instanceof IrUnit.StaticVar sv)
                    out.add(new B1Callable.StaticDecl(locals.get(sv.local()), constantStaticInit(sv.init()) ? sv.init() : null));
            }
            case IrUnit.Branch b -> { collectStatics(b.yes(), locals, out); collectStatics(b.no(), locals, out); }
            case IrUnit.Loop l -> {
                collectStatics(l.init(), locals, out);
                collectStatics(l.body(), locals, out);
                collectStatics(l.step(), locals, out);
            }
            case IrUnit.Each e -> collectStatics(e.body(), locals, out);
            case IrUnit.TryCatch t -> { collectStatics(t.body(), locals, out); collectStatics(t.handler(), locals, out); }
            case IrUnit.Finally f -> { collectStatics(f.body(), locals, out); collectStatics(f.cleanup(), locals, out); }
            default -> {}
        }
    }
    private static boolean constantStaticInit(IrUnit.Expr e) {
        return switch (e) {
            case null -> false;
            case IrUnit.Literal _, IrUnit.Constant _ -> true;
            case IrUnit.ClassConstant(IrUnit.Expr cls, _) -> cls instanceof IrUnit.Literal;
            case IrUnit.ArrayValue a -> a.items().stream().allMatch(i ->
                    (i.key() == null || constantStaticInit(i.key())) && constantStaticInit(i.value()));
            case IrUnit.Binary b -> constantStaticInit(b.left()) && constantStaticInit(b.right());
            case IrUnit.Not n -> constantStaticInit(n.value());
            case IrUnit.Choose c -> constantStaticInit(c.test()) && constantStaticInit(c.yes()) && constantStaticInit(c.no());
            case IrUnit.Dim d -> constantStaticInit(d.base()) && constantStaticInit(d.key());
            default -> false;
        };
    }

    /** A class declaration's template: its own methods, signatures, properties and constants. */
    private static B1ClassDecl template(IrUnit unit, IrUnit.IrClass cls, List<B1Callable> linked) {
        String owner = lower(cls.name()).intern();
        java.util.LinkedHashMap<String, B1Callable> methods = new java.util.LinkedHashMap<>();
        for (int id : cls.methods()) methods.put(lower(unit.functions().get(id).name()).intern(), linked.get(id));
        java.util.LinkedHashMap<String, B1ClassDecl.Sig> signatures = new java.util.LinkedHashMap<>();
        if (cls.signatures().isEmpty()) {
            // a unit lowered without signatures (the Truffle level): its methods as declared
            for (int id : cls.methods()) {
                IrUnit.IrFunction fn = unit.functions().get(id);
                signatures.put(lower(fn.name()).intern(), new B1ClassDecl.Sig(fn.name(), fn.visibility() | (fn.isStatic() ? 16 : 0),
                        fn.params(), fn.returnType(), fn.at(), false, owner));
            }
        } else for (IrUnit.MethodSignature sig : cls.signatures()) {
            signatures.put(lower(sig.name()).intern(), new B1ClassDecl.Sig(sig.name(),
                    (sig.flags() & 0xffff) | (sig.flags() & IrUnit.MethodSignature.RETURNS_BY_REF), sig.params(),
                    sig.returnType(), sig.at(), (sig.flags() & IrUnit.MethodSignature.TENTATIVE_OK) != 0, owner,
                    (sig.flags() & IrUnit.MethodSignature.OVERRIDE) != 0, sig.attributes()));
        }
        List<B1ClassDecl.Prop> props = new ArrayList<>();
        for (IrUnit.PropertyDef prop : cls.properties()) {
            Object initial = literalTree(prop.initial()) ? B1LiteralBlob.propertyDefault(prop.initial())
                    : new pl.codeloom.php.b1.runtime.B1Linkage.Deferred(prop.initial(), owner);
            props.add(new B1ClassDecl.Prop(prop.name(), prop.visibility(), prop.isStatic(), prop.type(), initial, prop.initialized(),
                    prop.attributes(), prop.isReadonly(), prop.access()));
        }
        List<pl.codeloom.php.b1.runtime.B1Linkage.ConstDef> constants = new ArrayList<>();
        Map<String, List<IrUnit.Attribute>> constantAttributes = new HashMap<>();
        for (IrUnit.ClassConst c : cls.constants()) {
            if (!c.attributes().isEmpty()) constantAttributes.put(c.name(), c.attributes());
            Object value = literalTree(c.value()) ? B1LiteralBlob.propertyDefault(c.value())
                    : pl.codeloom.php.b1.runtime.B1Linkage.UNEVALUATED;
            constants.add(new pl.codeloom.php.b1.runtime.B1Linkage.ConstDef(c.name(), owner, cls.name(), c.visibility(),
                    c.isFinal(), value, c.value(), c.type()));
        }
        int flags = ((cls.flags() & IrUnit.IrClass.CLASS_ABSTRACT) != 0 ? pl.codeloom.php.b1.runtime.B1Linkage.ABSTRACT : 0)
                | ((cls.flags() & IrUnit.IrClass.CLASS_FINAL) != 0 ? pl.codeloom.php.b1.runtime.B1Linkage.FINAL : 0)
                | ((cls.flags() & IrUnit.IrClass.CLASS_INTERFACE) != 0 ? pl.codeloom.php.b1.runtime.B1Linkage.INTERFACE : 0)
                | ((cls.flags() & IrUnit.IrClass.CLASS_TRAIT) != 0 ? pl.codeloom.php.b1.runtime.B1Linkage.TRAIT : 0)
                | ((cls.flags() & IrUnit.IrClass.CLASS_READONLY) != 0 ? pl.codeloom.php.b1.runtime.B1Linkage.READONLY : 0)
                | ((cls.flags() & IrUnit.IrClass.CLASS_ENUM) != 0 ? pl.codeloom.php.b1.runtime.B1Linkage.ENUM : 0);
        boolean isEnum = (flags & pl.codeloom.php.b1.runtime.B1Linkage.ENUM) != 0;
        List<pl.codeloom.php.b1.runtime.B1Linkage.EnumCaseDef> enumCases = List.of();
        // zend_compile_class_decl: a class or interface declaring __toString implements Stringable
        List<String> interfaces = cls.interfaces();
        if ((flags & pl.codeloom.php.b1.runtime.B1Linkage.TRAIT) == 0 && signatures.containsKey("__tostring")
                && interfaces.stream().noneMatch(i -> lower(i.startsWith("\\") ? i.substring(1) : i).equals("stringable"))) {
            interfaces = new ArrayList<>(interfaces);
            interfaces.add("Stringable");
        }
        if (isEnum) {
            interfaces = new ArrayList<>(interfaces);
            interfaces.add("UnitEnum");
            if (cls.backingType() != null) interfaces.add("BackedEnum");
            props.add(new B1ClassDecl.Prop("name", 1, false, "string", null, false, List.of(), true));
            if (cls.backingType() != null) {
                props.add(new B1ClassDecl.Prop("value", 1, false, cls.backingType(), null, false, List.of(), true));
            }
            methods.put("cases", B1RequestContext.enumMethod(cls.name(), owner, "cases"));
            signatures.put("cases", new B1ClassDecl.Sig("cases", 1 | 16, List.of(), "array", cls.at(), false, owner));
            if (cls.backingType() != null) {
                List<IrUnit.Param> valueParam = List.of(new IrUnit.Param("value", false, "int|string", false, null, cls.at()));
                methods.put("from", B1RequestContext.enumMethod(cls.name(), owner, "from"));
                signatures.put("from", new B1ClassDecl.Sig("from", 1 | 16, valueParam, "static", cls.at(), false, owner));
                methods.put("tryfrom", B1RequestContext.enumMethod(cls.name(), owner, "tryFrom"));
                signatures.put("tryfrom", new B1ClassDecl.Sig("tryFrom", 1 | 16, valueParam, "?static", cls.at(), false, owner));
            }
            List<pl.codeloom.php.b1.runtime.B1Linkage.EnumCaseDef> casesList = new ArrayList<>();
            for (IrUnit.EnumCase ec : cls.enumCases()) {
                if (!ec.attributes().isEmpty()) constantAttributes.put(ec.name(), ec.attributes());
                Object val = ec.value() == null ? null
                        : literalTree(ec.value()) ? B1LiteralBlob.propertyDefault(ec.value())
                        : pl.codeloom.php.b1.runtime.B1Linkage.UNEVALUATED;
                casesList.add(new pl.codeloom.php.b1.runtime.B1Linkage.EnumCaseDef(ec.name(), val, ec.value(), ec.attributes()));
                constants.add(new pl.codeloom.php.b1.runtime.B1Linkage.ConstDef(ec.name(), owner, cls.name(), 1, false,
                        pl.codeloom.php.b1.runtime.B1Linkage.ENUM_CASE, null));
            }
            enumCases = List.copyOf(casesList);
        }
        // A promoted property's name and its parameter's name come from the same AST_PARAM token.
        // Distinct declarations on the same source line can have equal spellings.
        java.util.Set<String> promoted = new java.util.HashSet<>();
        B1Callable constructor = methods.get("__construct");
        if (constructor != null) {
            for (IrUnit.PropertyDef p : cls.properties())
                for (IrUnit.Param param : constructor.parameters)
                    if (p.name() == param.name() && java.util.Objects.equals(p.at(), param.at())) promoted.add(p.name());
        }
        return new B1ClassDecl(cls.name(), flags, cls.parent(), interfaces, cls.traits(), methods, signatures, props,
                constants, cls.at(), cls.allowDynamicProperties(), B1LiteralBlob::intern, cls.attributes(), constantAttributes,
                cls.backingType(), enumCases, cls.endLine(), promoted);
    }

    /** A literal value tree (scalars and arrays of them), which needs no request to evaluate. */
    private static boolean literalTree(IrUnit.Expr e) {
        return switch (e) {
            case IrUnit.Literal _ -> true;
            case IrUnit.ArrayValue a -> a.items().stream().allMatch(i -> (i.key() == null || i.key() instanceof IrUnit.Literal)
                    && literalTree(i.value()));
            default -> false;
        };
    }
}
