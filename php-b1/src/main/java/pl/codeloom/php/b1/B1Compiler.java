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
    /** A linked unit. It holds no request state, so several requests can install the same hidden classes. Its
     * functions' classes are defined when it is linked (eager) or by each function's first call (lazy), so the
     * statistics count the classes defined so far. */
    public static final class CompiledFile {
        private final B1Callable entry;
        private final B1UnitCode code;
        private final String path;
        private final Map<String,B1Callable> functions;
        private final List<B1ClassDecl> classes;
        private final B1Symbols symbols;
        private final List<IrUnit.Diagnostic> diagnostics;
        CompiledFile(B1Callable entry, B1UnitCode code, String path, Map<String,B1Callable> functions,
                     List<B1ClassDecl> classes, B1Symbols symbols, List<IrUnit.Diagnostic> diagnostics) {
            this.entry = entry;
            this.code = code;
            this.path = path;
            this.functions = functions;
            this.classes = classes;
            this.symbols = symbols;
            this.diagnostics = diagnostics;
        }
        public B1Callable entry() { return entry; }
        public String path() { return path; }
        public Map<String,B1Callable> functions() { return functions; }
        public List<B1ClassDecl> classes() { return classes; }
        public B1Symbols symbols() { return symbols; }
        public List<IrUnit.Diagnostic> diagnostics() { return diagnostics; }
        /** Hidden classes defined (each linted first) for the unit so far. */
        public int lintedClasses() { return code.classes(); }
        public int outlinedHelperCount() { return code.helpers(); }
        public int maxMethodBytes() { return code.maxCode(); }
        /** The defined classes' method sizes, in definition order. */
        public List<MethodSize> methods() { return code.sizes(); }
        /** Whether the unit's classes are defined strong (a cached unit's, not an eval()'s). */
        boolean strong() { return code.strong(); }
        public void install(B1RequestContext ctx) {
            ctx.useSymbols(symbols);
            ctx.install(path,entry,functions,classes,diagnostics);
            ctx.linked(code.classes(),code.helpers(),code.maxCode());
        }
    }
    public record MethodSize(String function, String hiddenClass, String method, int bytes) {}

    public static CompiledFile compile(Path file, B1RequestContext ctx) throws IOException {
        return compile(PhpIrLowerer.lowerFile(file.toString(), Files.readAllBytes(file)), ctx);
    }

    public static CompiledFile compile(IrUnit unit, B1RequestContext ctx) {
        return compile(unit, ctx, 7500);
    }
    /** Links the unit lazily: a function's class is defined by its first call (the file body's now). */
    public static CompiledFile compile(IrUnit unit, B1RequestContext ctx, int maxMethodBytes) {
        return compile(unit,ctx,maxMethodBytes,false,false,null,false);
    }
    /** A unit lowered at the B1 language level ({@link PhpIrLowerer#lowerB1File}); its evals keep that level. */
    public static CompiledFile compileB1(IrUnit unit, B1RequestContext ctx, int maxMethodBytes) {
        return compile(unit,ctx,maxMethodBytes,false,true,null,false);
    }
    /** {@link #compile(IrUnit, B1RequestContext, int)} with every function's class emitted, linted and defined
     * now (diagnostics: compile cleanliness, method sizes). Files it includes link as the context's cache does. */
    public static CompiledFile compileEager(IrUnit unit, B1RequestContext ctx, int maxMethodBytes) {
        return compile(unit,ctx,maxMethodBytes,false,false,null,true);
    }
    /** {@link #compileB1} with every function's class emitted, linted and defined now. */
    public static CompiledFile compileB1Eager(IrUnit unit, B1RequestContext ctx, int maxMethodBytes) {
        return compile(unit,ctx,maxMethodBytes,false,true,null,true);
    }

    public static Object eval(B1RequestContext ctx, byte[] code, IrSourceSpan callerSpan,
                              pl.codeloom.php.b1.runtime.B1Object self, int budget, boolean extended) {
        String path = callerSpan.file() + "(" + callerSpan.line() + ") : eval()'d code";
        byte[] source = java.util.Arrays.copyOf("<?php ".getBytes(StandardCharsets.US_ASCII),6 + code.length);
        System.arraycopy(code,0,source,6,code.length);
        try {
            IrUnit unit = extended ? PhpIrLowerer.lowerB1Eval(path,source,ctx::hasFunction,ctx::hasClass,self != null)
                    : PhpIrLowerer.lowerEval(path,source,ctx::hasFunction,ctx::hasClass,self != null);
            String key = ctx.codeCache() == null ? null : (self != null ? "this:" : "") + B1CodeCache.digest(source);
            return compile(unit,ctx,budget,true,extended,key,false).entry().invoke0(ctx,self);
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
        String realInclude = ctx.realIncludePath(path);
        B1CodeCache cache = ctx.codeCache();
        if (cache != null && !cache.validatesTimestamps()) {
            Path cachedReal = cache.cachedRealPath(realInclude);
            if (cachedReal != null) return loadReal(ctx, cachedReal, kind, budget, !ctx.atTopLevel(), self);
        }
        Path file = resolve(realInclude, new IrSourceSpan(ctx.realIncludePath(caller.file()), caller.line()));
        if (file == null) return ctx.includeFailed(path, kind);
        Path resolvedReal;
        try { resolvedReal = file.toRealPath(); }
        catch (IOException ex) { throw new UncheckedIOException(ex); }
        if (cache != null && !cache.validatesTimestamps() && isAbsolutePathString(realInclude)) {
            cache.cacheRealPath(realInclude, resolvedReal);
        }
        return loadReal(ctx, resolvedReal, kind, budget, !ctx.atTopLevel(), self);
    }

    private static boolean isAbsolutePathString(String p) {
        if (p.isEmpty()) return false;
        char c0 = p.charAt(0);
        if (java.io.File.separatorChar == '/') return c0 == '/';
        if (c0 == '\\' && p.length() >= 2 && p.charAt(1) == '\\') return true;
        return p.length() >= 3 && p.charAt(1) == ':' && (p.charAt(2) == '/' || p.charAt(2) == '\\');
    }

    /** Runs a script at the B1 language level like a CLI request would, without the request shutdown (the host
     * calls it). Linked through the context's code cache when it has one. Returns the script's owned result. */
    public static Object runScript(B1RequestContext ctx, Path file, int budget) {
        return load(ctx, file.toAbsolutePath(), 8, budget, false, null);
    }

    /**
     * Runs PHP source text no file stands for (an embedding host's, {@code pl.codeloom.php.b1.api.PhpContext#eval})
     * at the B1 language level, as a file named name would run: the text starts outside {@code <?php}, and name is its
     * __FILE__ and diagnostics' file. Linked through the context's code cache (keyed by the text's digest) when it has
     * one. Returns the code's owned result, without the request shutdown (the host calls it).
     */
    public static Object runSource(B1RequestContext ctx, String name, byte[] source, int budget) {
        IrUnit unit;
        try { unit = lowerFile(ctx, ctx.codeCache(), name, source); }
        catch (IOException ex) { throw new UncheckedIOException(ex); }
        String key = ctx.codeCache() == null ? null : B1CodeCache.digest(source);
        return ctx.execute(compile(unit, ctx, budget, false, true, key, false).entry());
    }

    /** Links only the named top-level declarations of an unmodified file ({@link PhpIrLowerer#lowerB1Declarations}). */
    public static CompiledFile linkDeclarations(B1RequestContext ctx, Path file, Set<String> names, int budget) {
        B1CodeCache cache = ctx.codeCache();
        try {
            Path path = file.toRealPath();
            String real = ctx.logicalPath(path.toString());
            if (cache == null) return compile(PhpIrLowerer.lowerB1Declarations(real,Files.readAllBytes(path),names),ctx,budget,false,true,null,false);
            B1CodeCache.Unit unit = cache.file("declarations " + new java.util.TreeSet<>(names) + '\0' + real + '\0' + path, path,
                    bytes -> PhpIrLowerer.lowerB1Declarations(real,bytes,names));
            return compile(unit.ir,ctx,budget,false,true,unit,false);
        } catch (IOException ex) { throw new UncheckedIOException(ex); }
    }

    private static Object load(B1RequestContext ctx, Path file, int kind, int budget, boolean scoped,
                               pl.codeloom.php.b1.runtime.B1Object self) {
        Path path;
        try { path = file.toRealPath(); }
        catch (IOException ex) { throw new UncheckedIOException(ex); }
        return loadReal(ctx, path, kind, budget, scoped, self);
    }

    private static Object loadReal(B1RequestContext ctx, Path path, int kind, int budget, boolean scoped,
                                   pl.codeloom.php.b1.runtime.B1Object self) {
        String real = path.toString();
        // *_once looks the resolved path up before the file is opened (zend_include_or_eval)
        boolean once = kind == 4 || kind == 16;
        if (once && ctx.wasIncluded(real)) return Boolean.TRUE;
        B1CodeCache cache = ctx.codeCache();
        String name = ctx.logicalPath(real); // __FILE__ and diagnostics: the logical name of a file under the script's
        IrUnit unit;
        Object source;
        try {
            if (cache == null) {
                unit = lowerFile(ctx,null,name,Files.readAllBytes(path));
                source = null;
            } else {
                // read only when the cached unit is not the file's any more (its size or modification time changed)
                String cacheKey = name.equals(real) ? real : name + '\0' + real;
                B1CodeCache.Unit cached = lowered(ctx,name,() -> cache.file(cacheKey,path,
                        bytes -> PhpIrLowerer.lowerB1File(name,bytes,ignored -> false,ignored -> false)));
                unit = cached.ir;
                source = cached;
            }
        } catch (IOException ex) { throw new UncheckedIOException(ex); }
        ctx.markIncluded(real);
        B1Callable entry = compile(unit,ctx,budget,false,true,source,false).entry();
        return scoped ? ctx.executeScoped(entry, self) : ctx.execute(entry);
    }

    /** What may throw an I/O error while it lowers. */
    private interface Lowering<T> { T get() throws IOException; }

    /**
     * A file's source lowered (through the code cache when there is one). A syntax error is compile_file's ParseError
     * (or CompileError), thrown where the file is loaded with the file's name and line, so a script can catch it and
     * an uncaught one is the request's fatal error. One php-src gives the running code's place (or that chains a
     * pending one) stays the parser's.
     */
    private static IrUnit lowerFile(B1RequestContext ctx, B1CodeCache cache, String name, byte[] bytes) throws IOException {
        return lowered(ctx,name,() -> cache == null ? PhpIrLowerer.lowerB1File(name,bytes,ctx::hasFunction,ctx::hasClass)
                : cache.unit(name,B1CodeCache.digest(bytes),() -> PhpIrLowerer.lowerB1File(name,bytes,ignored -> false,ignored -> false)));
    }
    /** lowering's result, a syntax error in it thrown as {@link #lowerFile} says. */
    private static <T> T lowered(B1RequestContext ctx, String name, Lowering<T> lowering) throws IOException {
        try {
            return lowering.get();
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
                IrUnit unit;
                try { unit = lowerFile(ctx,ctx.codeCache(),name,bytes); }
                catch (IOException ex) { throw new UncheckedIOException(ex); }
                String source = ctx.codeCache() == null ? null : B1CodeCache.digest(bytes);
                entry = compile(unit,ctx,budget,false,true,source,false).entry();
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

    /** Links the unit (through the context's code cache when sourceKey names its source: a cached file's
     * B1CodeCache.Unit, or a digest), lazily unless eager or the cache links eagerly (B1CodeCache.eager()), and
     * installs it. */
    private static CompiledFile compile(IrUnit unit, B1RequestContext ctx, int maxMethodBytes, boolean eval, boolean extended,
                                        Object sourceKey, boolean eager) {
        B1CodeCache cache = ctx.codeCache();
        B1CodeCache.Unit cachedUnit = sourceKey instanceof B1CodeCache.Unit u ? u : null;
        Set<Integer> statementBound = cachedUnit != null ? cachedUnit.classPlan.statementBound(ctx) : statementBound(unit, ctx);
        if (cache != null && cachedUnit != null && !eval) {
            B1CodeCache.FastCompiled fc = cachedUnit.fastCompiled;
            if (fc != null && fc.budget() == maxMethodBytes && fc.extended() == extended
                    && (fc.statementBound() == statementBound || fc.statementBound().equals(statementBound))) {
                cache.recordHit();
                CompiledFile hit = fc.file();
                hit.install(ctx);
                return hit;
            }
        }
        B1Symbols symbols = ctx.symbols();
        boolean lazy = !eager && (cache == null || !cache.linksEagerly());
        // a unit linked outside a cache (tests, the script a host compiles itself: B1Main's, B1BenchMain's) has every
        // class linted and its method sizes kept
        boolean uncached = cache == null || sourceKey == null;
        boolean lint = uncached || cache.lintsEmitted(), sizes = uncached || eager || cache.recordsMethodSizes();
        CompiledFile file;
        if (uncached) {
            file = link(unit,statementBound,maxMethodBytes,eval,extended,null,lint,sizes,symbols,lazy);
        } else {
            Set<Integer> immutableBound = Set.copyOf(statementBound);
            file = cache.linked(new B1CodeCache.Key(unit.file(),sourceKey,maxMethodBytes,eval,extended,immutableBound),
                    () -> link(unit,immutableBound,maxMethodBytes,eval,extended,eval ? null : cache.definer(),lint,sizes,symbols,lazy));
            if (cachedUnit != null && !eval && cachedUnit.fastCompiled == null) {
                cachedUnit.fastCompiled = new B1CodeCache.FastCompiled(maxMethodBytes, extended, immutableBound, file);
            }
        }
        file.install(ctx);
        return file;
    }

    /** Precomputed immutable class-binding plan for a cached IrUnit: avoids walking the AST and allocating HashSets
     * on every FPM include of the same file. */
    static final class ClassPlan {
        static final ClassPlan EMPTY = new ClassPlan(new Entry[0], Set.of(), false);
        private record Entry(int id, String lowerName, String lowerParent, boolean staticEligible, String[] sigTypes) {}

        private final Entry[] entries;
        private final Set<Integer> allIds;
        private final boolean anyStaticEligible;

        private ClassPlan(Entry[] entries, Set<Integer> allIds, boolean anyStaticEligible) {
            this.entries = entries;
            this.allIds = allIds;
            this.anyStaticEligible = anyStaticEligible;
        }

        static ClassPlan of(IrUnit unit) {
            List<IrUnit.IrClass> classes = unit.classes();
            if (classes.isEmpty()) return EMPTY;
            Set<Integer> nested = nestedDeclarations(unit, true);
            Set<String> seen = new HashSet<>();
            Entry[] entries = new Entry[classes.size()];
            Set<Integer> all = new HashSet<>(classes.size() * 2);
            boolean anyEligible = false;
            for (int i = 0; i < classes.size(); i++) {
                IrUnit.IrClass cls = classes.get(i);
                int id = cls.id();
                all.add(id);
                String name = lower(cls.name());
                boolean nestedOrAnon = nested.contains(id) || name.contains("@anonymous");
                boolean eligible = !nestedOrAnon && seen.add(name) && cls.interfaces().isEmpty() && cls.traits().isEmpty()
                        && (cls.flags() & IrUnit.IrClass.CLASS_ENUM) == 0
                        && cls.methods().stream().noneMatch(mid -> unit.functions().get(mid).name().equalsIgnoreCase("__toString"));
                String parent = eligible && cls.parent() != null ? lower(cls.parent()) : null;
                String[] sigTypes = parent != null ? collectSignatureTypes(cls) : null;
                if (eligible) anyEligible = true;
                entries[i] = new Entry(id, name, parent, eligible, sigTypes);
            }
            return new ClassPlan(entries, Set.copyOf(all), anyEligible);
        }

        Set<Integer> statementBound(B1RequestContext ctx) {
            int n = entries.length;
            if (n == 0) return Set.of();
            if (!anyStaticEligible) return allIds;
            if (n == 1) {
                Entry e = entries[0];
                if (!ctx.hasClass(e.lowerName) && (e.lowerParent == null || ctx.hasClass(e.lowerParent))) return Set.of();
                return allIds;
            }
            Set<Integer> bound = null;
            Set<String> hoisted = null;
            Set<String> deferredNames = null;
            for (int i = 0; i < n; i++) {
                Entry e = entries[i];
                boolean early = e.staticEligible && !ctx.hasClass(e.lowerName)
                        && (e.lowerParent == null || ctx.hasClass(e.lowerParent)
                            || (hoisted != null && hoisted.contains(e.lowerParent)))
                        && (e.sigTypes == null || deferredNames == null || !mentionsAny(e.sigTypes, deferredNames));
                if (early) {
                    if (hoisted == null) hoisted = new HashSet<>(n * 2);
                    hoisted.add(e.lowerName);
                } else {
                    if (bound == null) bound = new HashSet<>(n * 2);
                    if (deferredNames == null) deferredNames = new HashSet<>(n * 2);
                    bound.add(e.id);
                    deferredNames.add(e.lowerName);
                }
            }
            return bound == null ? Set.of() : bound;
        }

        private static String[] collectSignatureTypes(IrUnit.IrClass cls) {
            Set<String> types = null;
            for (IrUnit.MethodSignature sig : cls.signatures()) {
                types = addTypeNames(sig.returnType(), types);
                for (IrUnit.Param p : sig.params()) types = addTypeNames(p.type(), types);
            }
            return types == null ? null : types.toArray(new String[0]);
        }

        private static Set<String> addTypeNames(String type, Set<String> out) {
            if (type == null) return out;
            String body = type.startsWith("?") ? type.substring(1) : type;
            for (String part : body.split("[|&]", -1)) {
                String trimmed = part.trim();
                if (trimmed.startsWith("\\")) trimmed = trimmed.substring(1);
                if (!trimmed.isEmpty()) {
                    if (out == null) out = new HashSet<>();
                    out.add(lower(trimmed));
                }
            }
            return out;
        }

        private static boolean mentionsAny(String[] sigTypes, Set<String> deferredNames) {
            for (String t : sigTypes) if (deferredNames.contains(t)) return true;
            return false;
        }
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
    static MethodHandles.Lookup profileClass(byte[] bytes, List<byte[]> blobs) throws IllegalAccessException {
        var loader = new ClassLoader(B1Compiler.class.getClassLoader()) {
            Class<?> define() { return defineClass(null, bytes, 0, bytes.length); }
        };
        Class<?> cls = loader.define();
        B1LiteralBlob.PROFILE_DATA.put(cls, List.copyOf(blobs));
        return MethodHandles.privateLookupIn(cls, MethodHandles.lookup());
    }

    private static CompiledFile link(IrUnit unit, Set<Integer> statementBound, int maxMethodBytes, boolean eval, boolean extended,
                                     MethodHandles.Lookup definer, boolean lint, boolean sizes, B1Symbols symbols, boolean lazy) {
        B1UnitCode code = new B1UnitCode(unit, statementBound, maxMethodBytes, eval, extended, definer, lint, sizes, symbols);
        List<B1Callable> linked = code.callables(lazy);
        B1Callable[] siblings = linked.toArray(B1Callable[]::new);
        for (B1Callable callable : siblings) callable.siblings = siblings;
        Map<String, B1Callable> functions = new HashMap<>();
        // a function declared by a statement (in a block or a function body) is declared when that statement runs
        Set<Integer> declaredLater = nestedDeclarations(unit, false);
        for (IrUnit.IrFunction f : unit.functions()) {
            if (!f.fileBody() && !f.closure() && f.owner() == null && !declaredLater.contains(f.id()))
                functions.put(lower(f.name()).intern(), linked.get(f.id()));
        }
        List<B1ClassDecl> classes = new ArrayList<>();
        Map<Integer, B1ClassDecl> lateClasses = new HashMap<>();
        for (IrUnit.IrClass cls : unit.classes()) {
            B1ClassDecl template = template(unit, cls, linked);
            if (statementBound.contains(cls.id())) lateClasses.put(cls.id(), template);
            else classes.add(template);
        }
        // every body of the unit can declare one of its classes (a nested declaration in a function body)
        Map<Integer,B1ClassDecl> late = Map.copyOf(lateClasses);
        for (B1Callable callable : siblings) callable.statementClasses = late;
        return new CompiledFile(linked.getFirst(), code, unit.file(), Map.copyOf(functions), List.copyOf(classes), symbols,
                unit.diagnostics());
    }

    /** A function's attributes, parameter attributes and static variable declarations (descriptor metadata). */
    static void attributes(B1Callable callable, IrUnit.IrFunction function) {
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
            case IrUnit.ClassConstant(IrUnit.Expr cls, _, IrUnit.Expr d) -> d == null && cls instanceof IrUnit.Literal;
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
            IrUnit.Expr folded = folded(prop.initial());
            Object initial = literalTree(folded) ? B1LiteralBlob.propertyDefault(folded)
                    : new pl.codeloom.php.b1.runtime.B1Linkage.Deferred(prop.initial(), owner);
            props.add(new B1ClassDecl.Prop(prop.name(), prop.visibility(), prop.isStatic(), prop.type(), initial, prop.initialized(),
                    prop.attributes(), prop.isReadonly(), prop.access()));
        }
        List<pl.codeloom.php.b1.runtime.B1Linkage.ConstDef> constants = new ArrayList<>();
        Map<String, List<IrUnit.Attribute>> constantAttributes = new HashMap<>();
        for (IrUnit.ClassConst c : cls.constants()) {
            if (!c.attributes().isEmpty()) constantAttributes.put(c.name(), c.attributes());
            IrUnit.Expr folded = folded(c.value());
            Object value = literalTree(folded) ? B1LiteralBlob.propertyDefault(folded)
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
                        : literalTree(folded(ec.value())) ? B1LiteralBlob.propertyDefault(folded(ec.value()))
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
        B1ClassDecl decl = new B1ClassDecl(cls.name(), flags, cls.parent(), interfaces, cls.traits(), methods, signatures, props,
                constants, cls.at(), cls.allowDynamicProperties(), B1LiteralBlob::intern, cls.attributes(), constantAttributes,
                cls.backingType(), enumCases, cls.endLine(), promoted);
        decl.unitFunctions = linked;
        return decl;
    }

    /**
     * e with its concatenations of literals folded, as zend_compile's zend_try_ct_eval_binary_op folds them: __DIR__ .
     * '/x.php' (__DIR__ and __FILE__ are literals already), keys and values of an array (Composer's static $classMap).
     * Strings, integers, booleans and null concatenate as PHP converts them; a float's string form depends on the
     * precision setting, so a float operand is left to the request. e itself when nothing folds.
     */
    private static IrUnit.Expr folded(IrUnit.Expr e) {
        return switch (e) {
            case IrUnit.Binary(IrUnit.Operator op, IrUnit.Expr left, IrUnit.Expr right) when op == IrUnit.Operator.CONCAT -> {
                IrUnit.Expr l = folded(left), r = folded(right);
                byte[] a = l instanceof IrUnit.Literal(Object x) ? concatOperand(x) : null;
                byte[] b = r instanceof IrUnit.Literal(Object y) ? concatOperand(y) : null;
                if (a == null || b == null) yield e;
                byte[] joined = java.util.Arrays.copyOf(a, a.length + b.length);
                System.arraycopy(b, 0, joined, a.length, b.length);
                yield new IrUnit.Literal(joined);
            }
            case IrUnit.ArrayValue a -> {
                List<IrUnit.Item> items = new ArrayList<>(a.items().size());
                boolean changed = false;
                for (IrUnit.Item item : a.items()) {
                    IrUnit.Expr key = item.key() == null ? null : folded(item.key()), value = folded(item.value());
                    changed |= key != item.key() || value != item.value();
                    items.add(key == item.key() && value == item.value() ? item : new IrUnit.Item(key, value, item.unpack()));
                }
                yield changed ? new IrUnit.ArrayValue(items) : a;
            }
            default -> e;
        };
    }
    /** A concatenation operand's bytes, or null when folding it is left to the request. */
    private static byte[] concatOperand(Object value) {
        return switch (value) {
            case null -> new byte[0];
            case String s -> s.getBytes(StandardCharsets.UTF_8);
            case byte[] bytes -> bytes;
            case Long n -> Long.toString(n).getBytes(StandardCharsets.US_ASCII);
            case Boolean b -> b ? new byte[]{'1'} : new byte[0];
            default -> null;
        };
    }

    /** A literal value tree (scalars and arrays of them), which needs no request to evaluate. */
    private static boolean literalTree(IrUnit.Expr e) {
        return switch (e) {
            case IrUnit.Literal _ -> true;
            case IrUnit.ArrayValue a -> a.items().stream().allMatch(i -> !i.unpack()
                    && (i.key() == null || i.key() instanceof IrUnit.Literal && B1LiteralBlob.exactKey(i.key()))
                    && literalTree(i.value())) && B1LiteralBlob.validAppendKeys(a);
            default -> false;
        };
    }
}
