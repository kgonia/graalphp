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
 * The unit stays reachable from here while its functions may still be linked: a code cache keeps it anyway (it
 * links the same unit again for another set of statement-bound classes).
 */
final class B1UnitCode {
    private final IrUnit unit;
    private final Set<Integer> statementBound;
    private final int budget;
    private final boolean eval, extended, strong;
    private final B1Symbols symbols;
    private final Set<Integer> plainFinalMethods;
    private final Map<Integer, Map<String, Integer>> ownPropSlots;
    private final AtomicInteger classes = new AtomicInteger(), helpers = new AtomicInteger(), maxCode = new AtomicInteger();
    /** Every defined class's method sizes, in definition order. Guarded by itself. */
    private final List<B1Compiler.MethodSize> sizes = new ArrayList<>();

    /** strong: the unit lives in a code cache (see {@link #options}). */
    B1UnitCode(IrUnit unit, Set<Integer> statementBound, int budget, boolean eval, boolean extended, boolean strong,
               B1Symbols symbols) {
        this.unit = unit;
        this.statementBound = statementBound;
        this.budget = budget;
        this.eval = eval;
        this.extended = extended;
        this.strong = strong;
        this.symbols = symbols;
        this.plainFinalMethods = plainFinalMethods(unit);
        this.ownPropSlots = ownPropSlots(unit);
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
        List<B1Callable> callables = new ArrayList<>();
        for (IrUnit.IrFunction function : unit.functions()) {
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
        private final IrUnit.IrFunction function;
        /** The class's constructor, bound to the parameter layout; set once the class is defined. Guarded by this. */
        private MethodHandle constructor;
        /** What linking computes about the function (see B1Callable.consumes, unreleasedParams). Guarded by this. */
        private boolean consumes;
        private BitSet unreleased;
        /** The class's run keeps CVs in JVM locals: its calls inside a fiber take the fiber body. Guarded by this. */
        private boolean fast;

        Function(IrUnit.IrFunction function) { this.function = function; }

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
                return callable;
            }
        }

        @Override protected B1Callable link(B1RequestContext ctx, B1Callable from) {
            synchronized (this) {
                if (constructor == null) define(ctx);
                B1Callable callable = instance();
                callable.adopt(from);
                callable.consumes = consumes;
                callable.unreleasedParams = unreleased;
                return callable;
            }
        }

        /** Emits and lints the fiber body of a fast function without defining it. */
        synchronized void checkFiberBody() {
            if (!fast) return;
            B1Cfg cfg = B1CfgLowerer.lower(function, statementBound);
            B1Lint.requireClean(B1ClassFileEmitter.fiberBody(cfg, budget, symbols, plainThis(), ownSlots()).bytes(), B1Lint.Kind.EMITTED);
        }

        @Override protected B1Callable linkFiberBody(B1RequestContext ctx) {
            B1Cfg cfg = B1CfgLowerer.lower(function, statementBound);
            B1ClassFileEmitter.Emission emission = B1ClassFileEmitter.fiberBody(cfg, budget, symbols, plainThis(), ownSlots());
            MethodHandles.Lookup lookup = define(ctx, emission);
            try {
                return (B1Callable) lookup.findConstructor(lookup.lookupClass(),
                        MethodType.methodType(void.class, boolean[].class, String[].class))
                        .invoke(byRef(), cfg.function().locals().toArray(String[]::new));
            } catch (RuntimeException | Error ex) { throw ex; }
            catch (Throwable ex) { throw new IllegalStateException("linking the fiber body of " + function.name(), ex); }
        }

        private B1Callable instance() {
            try { return (B1Callable) constructor.invoke(); }
            catch (RuntimeException | Error ex) { throw ex; }
            catch (Throwable ex) { throw new IllegalStateException("linking " + function.name(), ex); }
        }

        /** Emits, lints and defines the function's class; ctx (null when the unit is being linked) counts it. */
        private void define(B1RequestContext ctx) {
            B1Cfg cfg = B1CfgLowerer.lower(function, statementBound);
            boolean plainThis = plainThis();
            B1ClassFileEmitter.Emission emission = B1ClassFileEmitter.measured(cfg, budget, symbols, plainThis, ownSlots());
            MethodHandles.Lookup lookup = define(ctx, emission);
            boolean hasLeaf = false;
            for (java.lang.classfile.MethodModel method : java.lang.classfile.ClassFile.of().parse(emission.bytes()).methods()) {
                if (method.methodName().equalsString("runLeaf")) hasLeaf = true;
                if (method.methodName().equalsString("run")) fast = method.methodTypeSymbol().equals(B1ClassFileEmitter.RUN3);
            }
            B1Analysis.Facts facts = B1Analysis.facts(cfg);
            consumes = !(hasLeaf && B1Analysis.pureLeaf(cfg, facts, plainThis));
            BitSet unreleasedParams = B1Analysis.unreleasedParams(cfg, facts);
            unreleased = unreleasedParams.isEmpty() ? null : unreleasedParams;
            try {
                constructor = MethodHandles.insertArguments(lookup.findConstructor(lookup.lookupClass(),
                        MethodType.methodType(void.class, boolean[].class, String[].class)), 0,
                        byRef(), cfg.function().locals().toArray(String[]::new));
            } catch (ReflectiveOperationException ex) { throw new IllegalStateException("linking " + function.name(), ex); }
        }

        /** Lints and defines one emitted class of the function, and records it. */
        private MethodHandles.Lookup define(B1RequestContext ctx, B1ClassFileEmitter.Emission emission) {
            byte[] bytes = emission.bytes();
            B1Lint.requireClean(bytes, B1Lint.Kind.EMITTED);
            String dump = System.getProperty("b1.dump");
            if (dump != null && function.name().matches(dump)) {
                try { Files.write(Path.of(System.getProperty("java.io.tmpdir"), "b1dump-" + function.name().replaceAll("[^A-Za-z0-9_]","_") + ".class"), bytes); }
                catch (IOException ex) { throw new UncheckedIOException(ex); }
            }
            MethodHandles.Lookup lookup;
            try {
                lookup = B1Compiler.PROFILE_CLASSES ? B1Compiler.profileClass(bytes, emission.blobs())
                        : emission.blobs().isEmpty() ? MethodHandles.lookup().defineHiddenClass(bytes, false, options())
                        : MethodHandles.lookup().defineHiddenClassWithClassData(bytes, List.copyOf(emission.blobs()), false, options());
            } catch (IllegalAccessException ex) { throw new IllegalStateException("linking " + function.name(), ex); }
            String display = function.owner() == null ? function.name() : function.owner() + "::" + function.name();
            List<B1Compiler.MethodSize> methods = new ArrayList<>();
            for (java.lang.classfile.MethodModel method : java.lang.classfile.ClassFile.of().parse(bytes).methods())
                methods.add(new B1Compiler.MethodSize(display, lookup.lookupClass().getName(), method.methodName().stringValue(),
                        method.findAttribute(java.lang.classfile.Attributes.code()).orElseThrow().codeLength()));
            synchronized (sizes) { sizes.addAll(methods); }
            classes.incrementAndGet();
            helpers.addAndGet(emission.helpers());
            maxCode.accumulateAndGet(emission.maxCode(), Math::max);
            if (ctx != null) ctx.linked(1, emission.helpers(), emission.maxCode());
            return lookup;
        }

        private boolean plainThis() { return !function.closure() && plainFinalMethods.contains(function.id()); }
        private Map<String, Integer> ownSlots() {
            return !function.closure() ? ownPropSlots.getOrDefault(function.id(), Map.of()) : Map.of();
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
            callable.strictTypes = unit.strictTypes();
            callable.isStatic = f.isStatic();
            callable.returnsByRef = f.returnsByRef();
            callable.usesCalled = B1Analysis.usesCalledClass(f);
            callable.usesThis = B1Analysis.usesThis(f);
            callable.visibility = f.visibility();
            callable.access = f.visibility();
            callable.extendedLanguage = extended;
            B1Compiler.attributes(callable, f);
            callable.takesOwned = true;
        }
    }

    /** A unit a code cache keeps (B1CodeCache never drops one) has classes that live as long as the cache: defined
     * strong, they share their loader's data instead of one ClassLoaderData each. An eval()'s classes and those of
     * a unit linked without a cache stay weak, so the JVM unloads them with their unit. */
    private MethodHandles.Lookup.ClassOption[] options() {
        return strong ? new MethodHandles.Lookup.ClassOption[]{MethodHandles.Lookup.ClassOption.STRONG}
                : new MethodHandles.Lookup.ClassOption[0];
    }
    /** Whether the unit's hidden classes are defined strong (see {@link #options}). */
    boolean strong() { return strong; }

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
}
