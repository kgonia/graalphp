package pl.codeloom.php.b1;

import pl.codeloom.php.b1.runtime.B1Callable;
import pl.codeloom.php.b1.runtime.B1Code;
import pl.codeloom.php.b1.runtime.B1LazyCallable;
import pl.codeloom.php.b1.runtime.B1RequestContext;
import pl.codeloom.php.ir.IrUnit;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static pl.codeloom.php.ir.AsciiCase.lower;

/**
 * A linked unit's functions and their hidden classes. A function's class is emitted, linted and defined when the
 * unit is linked (eager) or when the function is first called (lazy: its callable is a {@link B1LazyCallable} until
 * then); a fast function's fiber body when it is first called inside a fiber. Shared by every request context that
 * installs the unit (B1CodeCache), so the linking is thread-safe: each function's monitor guards its class, and
 * the statistics are atomic.
 * <p>
 * A function keeps its IR while it may still be linked: once its class is defined, only a fast function's fiber
 * body (emitted by its first call inside a fiber) still needs it. A code cache keeps the unit itself anyway (it
 * links the same unit again for another set of statement-bound classes).
 */
final class B1UnitCode {
    private final Set<Integer> statementBound;
    private final int budget;
    private final boolean eval, extended, strictTypes;
    /** Each emitted class is linted before it is defined; the defined classes' method sizes are kept. */
    private final boolean lint, recordSizes;
    /** The lookup the classes are defined strong with (their code cache's, B1CodeCache#definer), or null: weak. */
    private final MethodHandles.Lookup definer;
    private final B1Symbols symbols;
    private final Set<Integer> plainFinalMethods;
    /** Methods whose every run has their class as scope, to their class's and its parent's folded names (see
     * {@link #fixedScopeNames}). */
    private final Map<Integer, Set<String>> fixedScopeNames;
    private final Map<Integer, Set<String>> scalarMethodsByFunc;
    private final AtomicInteger classes = new AtomicInteger(), helpers = new AtomicInteger(), maxCode = new AtomicInteger();
    /** Every defined class's method sizes, in definition order, when recorded (recordSizes). Guarded by itself. */
    private final List<B1Compiler.MethodSize> sizes = new ArrayList<>();
    /** The unit's functions until {@link #callables} has made their codes (each keeps its own IR as long as it
     * needs it). */
    private List<IrUnit.IrFunction> functions;

    /** definer: the unit lives in a code cache, its classes are defined strong (see {@link #define}). */
    B1UnitCode(IrUnit unit, Set<Integer> statementBound, int budget, boolean eval, boolean extended,
               MethodHandles.Lookup definer, boolean lint, boolean recordSizes, B1Symbols symbols) {
        B1IrInliner.Result inlined = B1IrInliner.inline(unit);
        this.functions = inlined.functions();
        this.scalarMethodsByFunc = inlined.scalarMethodsByFunc();
        this.statementBound = statementBound;
        this.budget = budget;
        this.eval = eval;
        this.extended = extended;
        this.strictTypes = unit.strictTypes();
        this.definer = definer;
        this.lint = lint;
        this.recordSizes = recordSizes;
        this.symbols = symbols;
        this.plainFinalMethods = plainFinalMethods(unit);
        this.fixedScopeNames = fixedScopeNames(unit);
    }

    int classes() { return classes.get(); }
    int helpers() { return helpers.get(); }
    int maxCode() { return maxCode.get(); }
    List<B1Compiler.MethodSize> sizes() {
        synchronized (sizes) { return List.copyOf(sizes); }
    }

    /**
     * The unit's callables in function-id order: the file body's linked now, every other function's too when eager,
     * else a stub that links it on its first call. The caller completes them (siblings, statement classes).
     */
    List<B1Callable> callables(boolean lazy) {
        List<IrUnit.IrFunction> all = functions;
        if (all == null) throw new IllegalStateException("the unit's callables are made once");
        functions = null;
        List<B1Callable> callables = new ArrayList<>();
        for (IrUnit.IrFunction function : all) {
            Function code = new Function(function);
            if (lazy && !function.fileBody()) callables.add(code.stub());
            else {
                callables.add(code.linkNow());
                // eager linking checks every class the unit can need: a fast function's fiber body too (emitted and
                // linted now, defined by its first call inside a fiber)
                if (!lazy) code.checkFiberBody();
            }
        }
        return callables;
    }

    /** A function's code: its class (defined once), and its fiber body. */
    final class Function extends B1Code {
        /** The function's IR, until nothing can link from it any more. Guarded by this once the stub is published. */
        private IrUnit.IrFunction function;
        private final String name;
        /** The class's constructor, bound to the parameter layout; set once the class is defined. Guarded by this. */
        private MethodHandle constructor;
        /** What linking computes about the function (see B1Callable.consumes, unreleasedParams). Guarded by this. */
        private boolean consumes;
        private BitSet unreleased;
        /** The class's run keeps CVs in JVM locals: its calls inside a fiber take the fiber body. Guarded by this. */
        private boolean fast;

        Function(IrUnit.IrFunction function) { this.function = function; this.name = function.name(); }

        /** The function's stub: its metadata, its class defined by its first call. */
        B1Callable stub() {
            B1LazyCallable stub = new B1LazyCallable(this, byRef(), function.locals().toArray(String[]::new));
            describe(stub);
            // a caller moves its arguments to a call through the stub; the linked callable may be a pure leaf,
            // which then takes its frame path, as it does while a diagnostic can run PHP code
            stub.consumes = true;
            return stub;
        }

        /** The function's callable, its class defined now (eager linking, a file body). */
        B1Callable linkNow() {
            synchronized (this) {
                define(null);
                B1Callable callable = instance();
                describe(callable);
                callable.consumes = consumes;
                callable.unreleasedParams = unreleased;
                linked();
                return callable;
            }
        }

        @Override protected B1Callable link(B1RequestContext ctx, B1Callable from) {
            synchronized (this) {
                if (constructor == null) {
                    define(ctx);
                    linked();
                }
                B1Callable callable = instance();
                callable.adopt(from);
                callable.consumes = consumes;
                callable.unreleasedParams = unreleased;
                return callable;
            }
        }

        /** Emits and lints the fiber body of a fast function without defining it. */
        synchronized void checkFiberBody() {
            if (!fast || function == null) return;
            B1Cfg cfg = B1CfgLowerer.lower(function, statementBound);
            B1Lint.requireClean(B1ClassFileEmitter.fiberBody(cfg, budget, symbols, plainThis(), scopeNames()).bytes(), B1Lint.Kind.EMITTED);
        }

        @Override protected B1Callable linkFiberBody(B1RequestContext ctx) {
            B1Cfg cfg = B1CfgLowerer.lower(function, statementBound);
            B1ClassFileEmitter.Emission emission = B1ClassFileEmitter.fiberBody(cfg, budget, symbols, plainThis(), scopeNames());
            MethodHandles.Lookup lookup = define(ctx, emission);
            B1Callable body;
            try {
                body = (B1Callable) lookup.findConstructor(lookup.lookupClass(),
                        MethodType.methodType(void.class, boolean[].class, String[].class))
                        .invoke(byRef(), cfg.function().locals().toArray(String[]::new));
            } catch (RuntimeException | Error ex) { throw ex; }
            catch (Throwable ex) { throw new IllegalStateException("linking the fiber body of " + name, ex); }
            // linked once (B1Code.fiberBody): nothing links from the IR any more
            function = null;
            return body;
        }

        private B1Callable instance() {
            try { return (B1Callable) constructor.invoke(); }
            catch (RuntimeException | Error ex) { throw ex; }
            catch (Throwable ex) { throw new IllegalStateException("linking " + name, ex); }
        }

        /** Emits, lints and defines the function's class; ctx (null when the unit is being linked) counts it. The
         * analysis facts are computed once, for the emitter and for the callable's metadata. */
        private void define(B1RequestContext ctx) {
            B1Cfg cfg = B1CfgLowerer.lower(function, statementBound);
            boolean plainThis = plainThis();
            B1Analysis.Facts facts = B1Analysis.facts(cfg, scalarMethods());
            B1ClassFileEmitter.Emission emission = B1ClassFileEmitter.measured(cfg, budget, symbols, plainThis, facts, scopeNames());
            MethodHandles.Lookup lookup = define(ctx, emission);
            fast = emission.fast();
            consumes = !(emission.hasLeaf() && B1Analysis.pureLeaf(cfg, facts, plainThis));
            BitSet unreleasedParams = B1Analysis.unreleasedParams(cfg, facts);
            unreleased = unreleasedParams.isEmpty() ? null : unreleasedParams;
            try {
                constructor = MethodHandles.insertArguments(lookup.findConstructor(lookup.lookupClass(),
                        MethodType.methodType(void.class, boolean[].class, String[].class)), 0,
                        byRef(), cfg.function().locals().toArray(String[]::new));
            } catch (ReflectiveOperationException ex) { throw new IllegalStateException("linking " + name, ex); }
        }
        /** The class is defined and described: only a fast function's fiber body links from the IR later. */
        private void linked() {
            if (!fast) function = null;
        }

        /**
         * Lints (unless the unit's cache doesn't) and defines one emitted class of the function, and records it. A
         * cached unit's class is defined strong, from its cache's loader (B1CodeCache#definer): it lives as long as
         * the cache and shares the loader's data instead of one ClassLoaderData each. An eval()'s class and one of a
         * unit linked without a cache stay weak, so the JVM unloads them with their unit.
         */
        private MethodHandles.Lookup define(B1RequestContext ctx, B1ClassFileEmitter.Emission emission) {
            byte[] bytes = emission.bytes();
            String dump = System.getProperty("b1.dump");
            if (dump != null && name.matches(dump)) {
                try { Files.write(Path.of(System.getProperty("java.io.tmpdir"), "b1dump-" + name.replaceAll("[^A-Za-z0-9_]","_") + ".class"), bytes); }
                catch (IOException ex) { throw new UncheckedIOException(ex); }
            }
            if (lint) B1Lint.requireClean(bytes, B1Lint.Kind.EMITTED);
            MethodHandles.Lookup lookup;
            try {
                MethodHandles.Lookup from = definer != null ? definer : MethodHandles.lookup();
                MethodHandles.Lookup.ClassOption[] options = definer != null
                        ? new MethodHandles.Lookup.ClassOption[]{MethodHandles.Lookup.ClassOption.STRONG}
                        : new MethodHandles.Lookup.ClassOption[0];
                lookup = B1Compiler.PROFILE_CLASSES ? B1Compiler.profileClass(bytes, emission.blobs())
                        : emission.blobs().isEmpty() ? from.defineHiddenClass(bytes, false, options)
                        : from.defineHiddenClassWithClassData(bytes, List.copyOf(emission.blobs()), false, options);
            } catch (IllegalAccessException ex) { throw new IllegalStateException("linking " + name, ex); }
            if (recordSizes) {
                String display = function.owner() == null ? name : function.owner() + "::" + name;
                List<B1Compiler.MethodSize> methods = new ArrayList<>();
                String hidden = lookup.lookupClass().getName();
                for (int i = 0; i < emission.methodNames().length; i++)
                    methods.add(new B1Compiler.MethodSize(display, hidden, emission.methodNames()[i], emission.methodLengths()[i]));
                synchronized (sizes) { sizes.addAll(methods); }
            }
            classes.incrementAndGet();
            helpers.addAndGet(emission.helpers());
            maxCode.accumulateAndGet(emission.maxCode(), Math::max);
            if (ctx != null) ctx.linked(1, emission.helpers(), emission.maxCode());
            return lookup;
        }

        private boolean plainThis() { return !function.closure() && plainFinalMethods.contains(function.id()); }
        private Set<String> scopeNames() { return function.closure() ? null : fixedScopeNames.get(function.id()); }
        private Set<String> scalarMethods() {
            if (function.closure()) return Set.of();
            return scalarMethodsByFunc.getOrDefault(function.id(), Set.of());
        }
        private boolean[] byRef() {
            boolean[] refs = new boolean[function.params().size()];
            for (int i = 0; i < refs.length; i++) refs[i] = function.params().get(i).byRef();
            return refs;
        }

        /** The function's metadata, from its IR. */
        private void describe(B1Callable callable) {
            IrUnit.IrFunction f = function;
            callable.functionCode = this;
            callable.requiredParams = f.requiredParams();
            callable.parameters = f.params();
            callable.returnType = f.returnType();
            callable.endLine = f.endLine();
            callable.generator = f.generator();
            callable.display = f.owner() == null ? f.name() : f.owner() + "::" + f.name();
            callable.evalBody = eval && f.fileBody();
            // Interned: a private member's visibility test then succeeds on String identity.
            callable.scope = f.owner() == null ? null : lower(f.owner()).intern();
            callable.declaredFile = f.at().file();
            callable.declaredLine = f.at().line();
            callable.methodBudget = budget;
            callable.variadic = !f.params().isEmpty() && f.params().getLast().variadic();
            callable.refTail = callable.variadic && f.params().getLast().byRef();
            callable.strictTypes = strictTypes;
            callable.isStatic = f.isStatic();
            callable.returnsByRef = f.returnsByRef();
            callable.usesCalled = B1Analysis.usesCalledClass(f);
            callable.usesThis = B1Analysis.usesThis(f);
            callable.visibility = f.visibility();
            callable.access = f.visibility();
            callable.extendedLanguage = extended;
            B1Compiler.attributes(callable, f);
            callable.takesOwned = true;
            detectTrivialGetter(callable, f);
        }

        private static void detectTrivialGetter(B1Callable callable, IrUnit.IrFunction f) {
            if (f.owner() == null || f.closure() || f.generator() || f.isStatic() || f.returnsByRef()
                    || !f.params().isEmpty() || B1Analysis.propertyHook(f) || B1Analysis.callAttributed(f)) {
                return;
            }
            int typeKind = B1RequestContext.MethodSites.getterTypeKind(f.returnType());
            if (typeKind == 0) return;
            List<IrUnit.Statement> body = f.body();
            boolean validSize = body.size() == 1
                    || (body.size() == 2 && body.get(1) instanceof IrUnit.Region(_, IrUnit.Return(IrUnit.CheckedReturn(IrUnit.Expr v, boolean missing)), _, _)
                    && missing && v == null);
            if (!validSize || !(body.getFirst() instanceof IrUnit.Region(_, IrUnit.Return(IrUnit.Expr val), _, _))) {
                return;
            }
            if (val instanceof IrUnit.CheckedReturn(IrUnit.Expr inner, boolean ref)) {
                if (ref || inner == null) return;
                val = inner;
            }
            if (val instanceof IrUnit.Property(IrUnit.This _, String prop)) {
                callable.trivialGetterProp = prop;
                callable.trivialGetterType = typeKind;
            }
        }
    }

    /** Whether the unit's hidden classes are defined strong (see {@link Function#define}). */
    boolean strong() { return definer != null; }

    /**
     * Method IDs of the unit's classes that are no trait and not anonymous, to the folded names of the class and its
     * parent: such a method's code is its class's alone, so it runs with that class as scope (B1Callable.scope, its
     * owner folded) and self and parent name the same classes on every run. A trait's method runs as a copy in each
     * class using it (B1Callable.copyFor), a closure is rebound (Closure::bind, ::call), an anonymous class's
     * runtime name is not the one code wrote.
     */
    private static Map<Integer, Set<String>> fixedScopeNames(IrUnit unit) {
        Map<Integer, Set<String>> result = new HashMap<>();
        for (IrUnit.IrClass cls : unit.classes()) {
            if ((cls.flags() & IrUnit.IrClass.CLASS_TRAIT) != 0 || cls.name().contains("@anonymous")) continue;
            Set<String> names = new HashSet<>();
            names.add(lower(cls.name()));
            if (cls.parent() != null) names.add(lower(cls.parent().startsWith("\\") ? cls.parent().substring(1) : cls.parent()));
            Set<String> shared = Set.copyOf(names);
            for (int method : cls.methods()) result.put(method, shared);
        }
        return result;
    }

    /** Method IDs of final classes in this unit with no parent, traits, or __get: $this->prop in them cannot trigger __get. */
    private static Set<Integer> plainFinalMethods(IrUnit unit) {
        Set<Integer> result = new HashSet<>();
        for (IrUnit.IrClass cls : unit.classes()) {
            if ((cls.flags() & IrUnit.IrClass.CLASS_FINAL) == 0 || cls.parent() != null || !cls.traits().isEmpty()) continue;
            boolean hasGet = cls.properties().stream().anyMatch(prop -> prop.access() != null && prop.access().special());
            for (int id : cls.methods()) {
                if ("__get".equalsIgnoreCase(unit.functions().get(id).name())) { hasGet = true; break; }
            }
            if (!hasGet) result.addAll(cls.methods());
        }
        return result;
    }
}
