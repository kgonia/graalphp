package pl.codeloom.php.b1;

import org.junit.jupiter.api.Test;
import pl.codeloom.php.b1.runtime.B1Callable;
import pl.codeloom.php.b1.runtime.B1ClassDecl;
import pl.codeloom.php.b1.runtime.B1Object;
import pl.codeloom.php.b1.runtime.B1RequestContext;
import pl.codeloom.php.b1.runtime.B1Snapshot;
import pl.codeloom.php.ir.IrUnit;
import pl.codeloom.php.ir.PhpCompileFatal;
import pl.codeloom.php.ir.PhpIrLowerer;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Milestone B1 W4-1: PHP 8 attributes at B1's language level. Every declaration target takes #[...] attributes,
 * their names resolved through the namespace and use imports and their arguments kept unevaluated as descriptor
 * metadata for W4-6's Reflection. The fixtures (src/test/resources/b1/w4_1_*.php) print PHP 8.5.13's output byte
 * for byte (their .stdout comes from the reference container): the compile-time checks of zend_compile_attributes
 * (argument lists, internal attributes' targets, repetition, the #[\Attribute] and #[\AllowDynamicProperties]
 * validators), #[\Override] at compile and link time, #[\ReturnTypeWillChange], #[\AllowDynamicProperties] and
 * #[\SensitiveParameter] in traces. Each runs at method budgets 7500 and 220.
 */
class W4AttributesTest {
    private static final Path FIXTURES = Path.of("src/test/resources/b1");

    private static String run(String name, boolean[] fatal, int budget) throws IOException {
        byte[] source = Files.readAllBytes(FIXTURES.resolve(name + ".php"));
        var out = new ByteArrayOutputStream();
        var ctx = new B1RequestContext(out);
        ctx.mapScriptDirectory("/fixtures", FIXTURES.toRealPath().toString());
        ctx.markIncluded(FIXTURES.resolve(name + ".php").toRealPath().toString());
        try {
            var unit = PhpIrLowerer.lowerB1File("/fixtures/" + name + ".php", source, f -> false, c -> false);
            ctx.runCliScript(B1Compiler.compileB1(unit, ctx, budget).entry());
            fatal[0] = ctx.endedUncaught();
        } catch (PhpCompileFatal compileFatal) {
            out.write(compileFatal.diagnostic().getBytes(StandardCharsets.UTF_8));
            fatal[0] = true;
            return out.toString(StandardCharsets.UTF_8);
        }
        assertEquals(0, ctx.liveDestructibleCount(), name);
        assertEquals(0, ctx.gcRootCount(), name);
        return out.toString(StandardCharsets.UTF_8);
    }

    private static void fixture(String name) throws IOException {
        for (int budget : new int[]{7500, 220}) {
            boolean[] fatal = new boolean[1];
            assertEquals(Files.readString(FIXTURES.resolve(name + ".stdout")), run(name, fatal, budget), name + " budget " + budget);
            assertEquals(name.startsWith("w4_1_fatal_"), fatal[0], name + ": ends in a fatal error, budget " + budget);
        }
    }

    // ---------------------------------------------------------------- fixtures (byte-identical to PHP 8.5.13)

    /** Classes, interfaces, traits, anonymous classes, methods, properties, constants, functions, closures, arrow
     * functions and (promoted) parameters with namespaced, imported, grouped and unknown attributes and positional,
     * named and never-evaluated arguments; #[\Override] satisfied by parents, interfaces, abstract trait methods,
     * Stringable and Exception; #[\ReturnTypeWillChange] on ArrayAccess; #[\AllowDynamicProperties]. */
    @Test void attributesOnEveryTargetMatchPhp() throws IOException { fixture("w4_1_attributes"); }

    /** #[\SensitiveParameter] arguments (variadic, method, static, closure) are SensitiveParameterValue objects in
     * getTrace() and getTraceAsString(), with PHP's object ids and destructor timing; the class itself. */
    @Test void sensitiveParametersAreMaskedInTraces() throws IOException { fixture("w4_1_fatal_sensitive_trace"); }

    /** zend_inheritance_check_override: at compile time for a class with no parent, interfaces or traits (even one
     * declared in a function), else when it links; private parents and plain constructors do not count, abstract
     * prototypes do; trait methods, properties and promoted properties; the abstract-method check comes first. */
    @Test void overrideFatalsMatchPhp() throws IOException {
        for (String name : new String[]{"compile", "link", "trait", "ctor", "property", "abstract_first"})
            fixture("w4_1_fatal_override_" + name);
    }

    /** zend_compile_attributes' compile errors: arguments (positional after named, duplicate names, unpacking,
     * non-constant expressions), internal attributes' targets and repetition, and the validators. */
    @Test void compileTimeAttributeChecksMatchPhp() throws IOException {
        for (String name : new String[]{"target", "target_param", "target_const", "repeated", "dynamic_interface",
                "dynamic_trait", "attribute_abstract", "args_positional", "args_duplicate", "args_invalid",
                "args_variable", "args_unpack"}) fixture("w4_1_fatal_" + name);
    }

    // ---------------------------------------------------------------- descriptors

    private static IrUnit lower(String source) {
        return PhpIrLowerer.lowerB1File("/fixtures/attributes.php", source.getBytes(StandardCharsets.UTF_8), f -> false, c -> false);
    }
    /** A class of the unit, declared before it runs or by its statement. */
    private static B1ClassDecl declared(B1Compiler.CompiledFile compiled, String name) {
        java.util.stream.Stream<B1ClassDecl> all = java.util.stream.Stream.concat(compiled.classes().stream(),
                compiled.entry().statementClasses.values().stream());
        return all.filter(c -> c.name.equals(name)).findFirst().orElseThrow(() -> new AssertionError("no class " + name));
    }
    private static List<String> names(List<IrUnit.Attribute> attributes) {
        return attributes.stream().map(IrUnit.Attribute::name).toList();
    }

    /** B1ClassDecl and B1Callable keep every target's attributes with PHP's resolved names for W4-6's Reflection. */
    @Test void descriptorsKeepResolvedAttributeNames() throws IOException {
        byte[] source = Files.readAllBytes(FIXTURES.resolve("w4_1_attributes.php"));
        IrUnit unit = PhpIrLowerer.lowerB1File("/fixtures/w4_1_attributes.php", source, f -> false, c -> false);
        var ctx = new B1RequestContext(new ByteArrayOutputStream());
        B1Compiler.CompiledFile compiled = B1Compiler.compileB1(unit, ctx, 7500);
        B1ClassDecl user = declared(compiled, "App\\Models\\User");
        assertEquals(List.of("App\\Attributes\\Table", "App\\Attributes\\Fillable", "AllowDynamicProperties",
                "App\\Models\\UnknownMarker"), names(user.attributes));
        IrUnit.Attribute table = user.attributes.getFirst();
        assertEquals(2, table.args().size());
        assertNull(table.args().get(0).name());
        assertEquals(new IrUnit.Literal("users"), table.args().get(0).value());
        assertEquals("primary", table.args().get(1).name());
        // never evaluated: an undefined constant, a missing class's constant and new of a missing class
        IrUnit.Attribute unknown = user.attributes.get(3);
        assertEquals(5, unknown.args().size());
        assertInstanceOf(IrUnit.Constant.class, unknown.args().get(1).value());
        assertInstanceOf(IrUnit.ClassConstant.class, unknown.args().get(2).value());
        assertNull(unknown.args().get(3).value());
        assertEquals("AST_NEW(constant expression)", unknown.args().get(3).declined());
        assertEquals(List.of("App\\Attributes\\Constant"), names(user.constantAttributes.get("LIMIT")));
        assertEquals(List.of("App\\Attributes\\Constant"), names(user.constantAttributes.get("OTHER")));
        assertEquals(List.of("App\\Attributes\\Column", "App\\Attributes\\Hidden"), names(user.properties().get(0).attributes()));
        assertEquals(List.of("App\\Attributes\\Column", "App\\Attributes\\Hidden"), names(user.properties().get(1).attributes()));
        assertEquals(List.of("Override"), names(user.properties().get(2).attributes()));
        // a promoted parameter's attributes are its property's too
        B1ClassDecl.Prop password = user.properties().stream().filter(p -> p.name().equals("password")).findFirst().orElseThrow();
        assertEquals(List.of("SensitiveParameter", "App\\Attributes\\Secret"), names(password.attributes()));
        B1ClassDecl.Sig offsetGet = user.signature("offsetget");
        assertEquals(List.of("ReturnTypeWillChange", "Override"), names(offsetGet.attributes()));
        assertTrue(offsetGet.tentativeOk());
        assertTrue(offsetGet.override());
        B1ClassDecl.Sig describe = user.signature("describe");
        assertEquals(List.of("SensitiveParameter"), names(describe.params().getFirst().attributes()));
        // abstract interface methods keep theirs, parameters included
        B1ClassDecl hasName = declared(compiled, "App\\Models\\HasName");
        assertEquals(List.of("App\\Attributes\\Contract"), names(hasName.attributes));
        assertEquals(List.of("App\\Attributes\\Doc"), names(hasName.signature("name").attributes()));
        assertEquals(List.of("App\\Attributes\\Arg"), names(hasName.signature("name").params().getFirst().attributes()));

        B1Callable home = compiled.functions().get("app\\models\\home");
        assertEquals(List.of("App\\Attributes\\Route"), names(home.attributes));
        assertEquals(List.of(List.of("App\\Attributes\\Query"), List.of("SensitiveParameter")),
                home.paramAttributes.stream().map(W4AttributesTest::names).toList());
        assertEquals(java.util.BitSet.valueOf(new long[]{2}), home.sensitiveParams);
        B1Callable ctor = null, arrow = null;
        for (B1Callable fn : compiled.entry().siblings) {
            if (fn.display.equals("App\\Models\\User::__construct")) ctor = fn;
            if (fn.display.startsWith("{closure:") && fn.attributes.stream().anyMatch(a -> a.name().endsWith("Pure"))
                    && arrow == null) arrow = fn;
        }
        assertNotNull(ctor);
        assertEquals(java.util.BitSet.valueOf(new long[]{1}), ctor.sensitiveParams);
        assertNotNull(arrow);
        assertEquals(List.of("App\\Attributes\\Pure"), names(arrow.attributes));
        // a function without attributes carries none
        assertTrue(compiled.entry().attributes.isEmpty());
        assertNull(compiled.entry().sensitiveParams);
    }

    @Test void argumentFormsB1DoesNotLowerStayUnevaluated() {
        IrUnit unit = lower("""
                <?php
                #[Meta(PHP_INT_MAX, STREAM_CRYPTO_METHOD_TLS_CLIENT, a: [1, 2], b: new Foo(self::X), c: -1, d: ~1)]
                class C { const X = 1; }
                """);
        List<IrUnit.AttributeArg> args = unit.classes().getFirst().attributes().getFirst().args();
        assertEquals(new IrUnit.Literal(Long.MAX_VALUE), args.get(0).value());
        assertNull(args.get(1).value());
        assertEquals("AST_CONST(engine constant)", args.get(1).declined());
        assertInstanceOf(IrUnit.ArrayValue.class, args.get(2).value());
        assertNull(args.get(3).value());
        assertEquals("AST_NEW(constant expression)", args.get(3).declined());
        assertEquals(List.of("a", "b", "c", "d"), args.subList(2, 6).stream().map(IrUnit.AttributeArg::name).toList());
    }

    /** #[\Deprecated], #[\NoDiscard] and #[\DelayedTargetValidation] change what code does (a deprecation per call,
     * a warning for an unused result, run-time target checks), which B1 does not implement: the unit is declined. A
     * namespaced attribute of the same short name is a user attribute. */
    @Test void behaviouralAttributesB1DoesNotImplementDecline() {
        for (String attribute : new String[]{"\\Deprecated", "NoDiscard", "\\DelayedTargetValidation"}) {
            var declined = assertThrows(PhpIrLowerer.UnsupportedIr.class,
                    () -> lower("<?php\n#[" + attribute + "]\nfunction f() {}\n"));
            assertEquals("AST_ATTRIBUTE(" + attribute.replace("\\", "").toLowerCase() + ")", declined.category());
        }
        IrUnit unit = lower("<?php\nnamespace N;\n#[Deprecated] #[NoDiscard]\nfunction f() { return 1; }\nf();\n");
        assertEquals(List.of("N\\Deprecated", "N\\NoDiscard"), names(unit.functions().get(1).attributes()));
        // closures and casts in constant expressions (PHP 8.5) are not classified: declined
        var closure = assertThrows(PhpIrLowerer.UnsupportedIr.class,
                () -> lower("<?php\n#[A(static function () {})]\nfunction f() {}\n"));
        assertEquals("AST_CLOSURE(attribute argument)", closure.category());
    }

    /** The Truffle level (lowerFile) is unchanged: any attribute still declines its declaration. */
    @Test void truffleLevelStillDeclinesAttributes() {
        byte[] cls = "<?php\n#[AllowDynamicProperties]\nclass C {}\n".getBytes(StandardCharsets.UTF_8);
        assertEquals("AST_CLASS(attributes)", assertThrows(PhpIrLowerer.UnsupportedIr.class,
                () -> PhpIrLowerer.lowerFile("/t.php", cls)).category());
        byte[] param = "<?php\nfunction f(#[SensitiveParameter] $p) {}\n".getBytes(StandardCharsets.UTF_8);
        assertEquals("AST_PARAM(attributes)", assertThrows(PhpIrLowerer.UnsupportedIr.class,
                () -> PhpIrLowerer.lowerFile("/t.php", param)).category());
        byte[] plain = "<?php\nfunction f($p) { return $p; }\n".getBytes(StandardCharsets.UTF_8);
        IrUnit unit = PhpIrLowerer.lowerFile("/t.php", plain);
        assertTrue(unit.functions().get(1).attributes().isEmpty());
        assertTrue(unit.functions().get(1).params().getFirst().attributes().isEmpty());
    }

    // ---------------------------------------------------------------- multi-request reuse

    /** One compiled unit serves three requests restored from a B1Snapshot: the attribute metadata is immutable and
     * shared, the link-time checks and trace masking run per request. */
    @Test void compiledAttributesServeThreeSnapshotRequests() throws Exception {
        String expected = Files.readString(FIXTURES.resolve("w4_1_attributes.stdout"));
        byte[] source = Files.readAllBytes(FIXTURES.resolve("w4_1_attributes.php"));
        Path seed = Files.createTempFile("w4-1-seed-", ".php");
        try {
            Files.writeString(seed, "<?php define('SEEDED', 1);", StandardCharsets.UTF_8);
            var base = new B1RequestContext(new ByteArrayOutputStream());
            B1Object.release(base, B1Compiler.runScript(base, seed, 7500));
            B1Snapshot snapshot = base.freezePureData();
            base.shutdown();
            B1Compiler.CompiledFile compiled = null;
            List<IrUnit.Attribute> first = null;
            for (int request = 1; request <= 3; request++) {
                var out = new ByteArrayOutputStream();
                var ctx = new B1RequestContext(out);
                ctx.restoreFrom(snapshot);
                if (compiled == null) compiled = B1Compiler.compileB1(PhpIrLowerer.lowerB1File(
                        "/fixtures/w4_1_attributes.php", source, f -> false, c -> false), ctx, 7500);
                else compiled.install(ctx);
                ctx.runCliScript(compiled.entry());
                assertEquals(expected, out.toString(StandardCharsets.UTF_8), "request " + request);
                assertEquals(0, ctx.liveDestructibleCount(), "request " + request);
                ctx.shutdown();
                B1ClassDecl user = declared(compiled, "App\\Models\\User");
                if (first == null) first = user.attributes;
                assertSame(first, user.attributes, "request " + request + " shares the metadata");
            }
        } finally {
            Files.deleteIfExists(seed);
        }
    }

    /** A link-time #[\Override] fatal and a masked trace repeat identically in each of three requests. */
    @Test void linkFatalsAndMaskingRepeatPerRequest() throws IOException {
        for (String name : new String[]{"w4_1_fatal_override_link", "w4_1_fatal_sensitive_trace"}) {
            String expected = Files.readString(FIXTURES.resolve(name + ".stdout"));
            byte[] source = Files.readAllBytes(FIXTURES.resolve(name + ".php"));
            B1Compiler.CompiledFile compiled = null;
            for (int request = 1; request <= 3; request++) {
                var out = new ByteArrayOutputStream();
                var ctx = new B1RequestContext(out);
                if (compiled == null) compiled = B1Compiler.compileB1(PhpIrLowerer.lowerB1File(
                        "/fixtures/" + name + ".php", source, f -> false, c -> false), ctx, 220);
                else compiled.install(ctx);
                try {
                    ctx.runCliScript(compiled.entry());
                    assertTrue(ctx.endedUncaught(), name + " request " + request);
                } catch (PhpCompileFatal linkFatal) {
                    out.write(linkFatal.diagnostic().getBytes(StandardCharsets.UTF_8));
                }
                assertEquals(expected, out.toString(StandardCharsets.UTF_8), name + " request " + request);
            }
        }
    }

    // ---------------------------------------------------------------- W4-1 round-1 oracle regressions (P1-1..P1-7, P2-1..P2-5)

    private static String runInline(String scriptPath, String source, boolean[] fatal, int budget) throws IOException {
        var out = new ByteArrayOutputStream();
        var ctx = new B1RequestContext(out);
        try {
            var unit = PhpIrLowerer.lowerB1File(scriptPath, source.getBytes(StandardCharsets.UTF_8), f -> false, c -> false);
            ctx.runCliScript(B1Compiler.compileB1(unit, ctx, budget).entry());
            fatal[0] = ctx.endedUncaught();
        } catch (PhpCompileFatal compileFatal) {
            out.write(compileFatal.diagnostic().getBytes(StandardCharsets.UTF_8));
            fatal[0] = true;
            return out.toString(StandardCharsets.UTF_8);
        }
        assertEquals(0, ctx.liveDestructibleCount(), scriptPath);
        assertEquals(0, ctx.gcRootCount(), scriptPath);
        return out.toString(StandardCharsets.UTF_8);
    }

    private static void assertInlineOracle(String name, String source, String expectedStdout, boolean expectFatal) throws IOException {
        String path = "/fixtures/" + name + ".php";
        for (int budget : new int[]{7500, 220}) {
            boolean[] fatal = new boolean[1];
            assertEquals(expectedStdout, runInline(path, source, fatal, budget), name + " budget " + budget);
            assertEquals(expectFatal, fatal[0], name + " fatal budget " + budget);
        }
    }

    /** P1-1 + P2-1..P2-3: SensitiveParameterValue hides its payload from (array), var_export, var_dump, print_r and
     * get_object_vars, keeps exact D17 refcounting and cycle collection, is final, readonly on re-init, and denies
     * serialize()/unserialize() with catchable PHP Exception. */
    @Test void sensitiveParameterValueHidesPayloadAndEnforcesFinalReadonlyNoSerialize() throws IOException {
        String source = """
                <?php
                class D {
                    public function __construct(public string $tag) {}
                    public function __destruct() { echo "dtor:$this->tag\\n"; }
                }
                $v = new SensitiveParameterValue('secret');
                echo 'cast=', count((array)$v), "\\n";
                echo 'vars=', count(get_object_vars($v)), "\\n";
                echo 'export=', var_export($v, true), "\\n";
                var_dump($v);
                print_r($v);
                echo 'exists=', property_exists($v, 'value') ? '1' : '0', "\\n";
                echo 'isset=', isset($v->value) ? '1' : '0', "\\n";
                echo 'get=', $v->getValue(), "\\n";
                try { $v->__construct('other'); } catch (Error $e) { echo 'reinit=', get_class($e), ':', $e->getMessage(), "\\n"; }
                $vn = new SensitiveParameterValue(null);
                try { $vn->__construct('x'); } catch (Error $e) { echo 'reinit_null=', get_class($e), ':', $e->getMessage(), "\\n"; }
                try { serialize($v); } catch (Exception $e) { echo 'ser=', get_class($e), ':', $e->getMessage(), "\\n"; }
                try { unserialize('O:23:"SensitiveParameterValue":0:{}'); } catch (Exception $e) { echo 'unser=', get_class($e), ':', $e->getMessage(), "\\n"; }
                $c = clone $v;
                echo 'clone=', $c->getValue(), ' eq=', ($v == $c ? '1' : '0'), ' neq=', ($v == new SensitiveParameterValue('other') ? '1' : '0'), "\\n";
                $w = new SensitiveParameterValue(new D('wrapped'));
                echo "before_unset\\n";
                unset($w);
                echo "after_unset\\n";
                $cyc = new stdClass();
                $cyc->d = new D('cycle');
                $cyc->w = new SensitiveParameterValue($cyc);
                unset($cyc);
                gc_collect_cycles();
                echo "after_gc\\n";
                """;
        String expected = """
                cast=0
                vars=0
                export=\\SensitiveParameterValue::__set_state(array(
                ))
                object(SensitiveParameterValue)#1 (0) {
                }
                SensitiveParameterValue Object
                (
                )
                exists=1
                isset=0
                get=secret
                reinit=Error:Cannot modify readonly property SensitiveParameterValue::$value
                reinit_null=Error:Cannot modify readonly property SensitiveParameterValue::$value
                ser=Exception:Serialization of 'SensitiveParameterValue' is not allowed
                unser=Exception:Unserialization of 'SensitiveParameterValue' is not allowed
                clone=secret eq=1 neq=0
                before_unset
                dtor:wrapped
                after_unset
                dtor:cycle
                after_gc
                """;
        assertInlineOracle("spv_behavior", source, expected, false);
        // P2-1: final class cannot be subclassed
        assertInlineOracle("spv_final", "<?php\nclass C extends SensitiveParameterValue {}\n",
                "\nFatal error: Class C cannot extend final class SensitiveParameterValue in /fixtures/spv_final.php on line 2\nStack trace:\n#0 {main}\n",
                true);
    }

    /** P1-2: Literal ternary and short-circuit operators fold before rejecting unreachable operands in attributes. */
    @Test void unreachableAttributeOperandsFoldBeforeValidation() throws IOException {
        String valid = """
                <?php
                #[Meta(true ? 1 : $x, false ? $x : 2, 3 ?: $x, false && $x, true || doSomething(), 4 ?? $x, (1 + 1) ? 5 : static::X)]
                class C {}
                echo "OK\\n";
                """;
        assertInlineOracle("dead_fold_ok", valid, "OK\n", false);
        IrUnit unit = lower(valid);
        List<IrUnit.AttributeArg> args = unit.classes().getFirst().attributes().getFirst().args();
        assertEquals(List.of(1L, 2L, 3L, false, true, 4L, 5L),
                args.stream().map(a -> ((IrUnit.Literal) a.value()).value()).toList());
        for (String bad : new String[]{"0 ?: $x", "true && $x", "false || $x", "null ?? $x"}) {
            assertInlineOracle("dead_fold_bad", "<?php\n#[Meta(" + bad + ")]\nclass C {}\n",
                    "\nFatal error: Constant expression contains invalid operations in /fixtures/dead_fold_bad.php on line 3\nStack trace:\n#0 {main}\n",
                    true);
        }
    }

    /** P1-3: static::X, static::class, new static(), empty dim [], anonymous class, match, throw, and interpolated
     * strings in attribute arguments emit PHP 8.5.13's exact compile fatals. */
    @Test void invalidConstantAttributeArgsEmitPhpCompileFatals() throws IOException {
        String[][] cases = {
                {"static_const", "#[Meta(static::X)] class C {}", "\"static::\" is not allowed in compile-time constants"},
                {"static_class", "#[Meta(static::class)] class C {}", "static::class cannot be used for compile-time class name resolution"},
                {"new_static", "#[Meta(new static())] class C {}", "\"static\" is not allowed in compile-time constants"},
                {"dim_const", "#[Meta(C::X[])] class C {}", "Cannot use [] for reading"},
                {"dim_arr", "#[Meta([1][])] class C {}", "Cannot use [] for reading"},
                {"new_anon", "#[Meta(new class {})] class C {}", "Cannot use anonymous class in constant expression"},
                {"match_expr", "#[Meta(match (1) { 1 => 2 })] class C {}", "Constant expression contains invalid operations"},
                {"throw_expr", "#[Meta(throw new Exception())] class C {}", "Constant expression contains invalid operations"},
                {"interpol", "#[Meta(\"Hello $name\")] class C {}", "Constant expression contains invalid operations"},
                {"arrow_fn", "#[Meta(fn() => 1)] class C {}", "Constant expression contains invalid operations"},
        };
        for (String[] c : cases) {
            assertInlineOracle(c[0], "<?php\n" + c[1] + "\n",
                    "\nFatal error: " + c[2] + " in /fixtures/" + c[0] + ".php on line 2\nStack trace:\n#0 {main}\n",
                    true);
        }
    }

    /** P1-4: Trait properties (instance, static, nested) preserve #[Override] and fail when no parent property exists. */
    @Test void traitPropertyOverridePreservedForInstanceStaticAndNestedTraits() throws IOException {
        assertInlineOracle("trait_prop_inst", "<?php\ntrait T { #[Override] public $x; }\nclass C { use T; }\n",
                "\nFatal error: C::$x has #[\\Override] attribute, but no matching parent property exists in /fixtures/trait_prop_inst.php on line 3\nStack trace:\n#0 {main}\n",
                true);
        assertInlineOracle("trait_prop_stat", "<?php\ntrait T { #[Override] public static $x; }\nclass C { use T; }\n",
                "\nFatal error: C::$x has #[\\Override] attribute, but no matching parent property exists in /fixtures/trait_prop_stat.php on line 3\nStack trace:\n#0 {main}\n",
                true);
        assertInlineOracle("trait_prop_nested", "<?php\ntrait T1 { #[Override] public $x; }\ntrait T2 { use T1; }\nclass C { use T2; }\n",
                "\nFatal error: C::$x has #[\\Override] attribute, but no matching parent property exists in /fixtures/trait_prop_nested.php on line 4\nStack trace:\n#0 {main}\n",
                true);
        assertInlineOracle("trait_prop_valid",
                "<?php\nclass P { public $x; public static $s; }\ntrait T { #[Override] public $x; #[Override] public static $s; }\nclass C extends P { use T; }\necho \"OK\\n\";\n",
                "OK\n", false);
    }

    /** P1-5: Two traits (abstract requirement + #[Override] concrete method) satisfy #[Override] in either order. */
    @Test void twoTraitsSatisfyMethodOverrideInEitherOrder() throws IOException {
        String rt = "<?php\ntrait R { abstract function f(); }\ntrait T { #[Override] function f() {} }\nclass C { use R, T; }\necho \"OK\\n\";\n";
        String tr = "<?php\ntrait R { abstract function f(); }\ntrait T { #[Override] function f() {} }\nclass C { use T, R; }\necho \"OK\\n\";\n";
        String nested = "<?php\ntrait R { abstract function f(); }\ntrait T { #[Override] function f() {} }\ntrait U { use T, R; }\nclass C { use U; }\necho \"OK\\n\";\n";
        assertInlineOracle("trait_req_rt", rt, "OK\n", false);
        assertInlineOracle("trait_req_tr", tr, "OK\n", false);
        assertInlineOracle("trait_req_nested", nested, "OK\n", false);
    }

    /** P1-6: Concrete parent implementing an interface constructor preserves the prototype for child #[Override]. */
    @Test void concreteParentPreservesInterfaceConstructorPrototype() throws IOException {
        String direct = "<?php\ninterface I { function __construct(); }\nclass A implements I { function __construct() {} }\nclass C extends A { #[Override] function __construct() {} }\necho \"OK\\n\";\n";
        String inherited = "<?php\nclass A { function __construct() {} }\ninterface I { function __construct(); }\nclass B extends A implements I {}\nclass C extends B { #[Override] function __construct() {} }\necho \"OK\\n\";\n";
        String threeLevel = "<?php\ninterface I { function __construct(); }\nclass A implements I { function __construct() {} }\nclass B extends A { function __construct() {} }\nclass C extends B { #[Override] function __construct() {} }\necho \"OK\\n\";\n";
        assertInlineOracle("ctor_iface_direct", direct, "OK\n", false);
        assertInlineOracle("ctor_iface_inherited", inherited, "OK\n", false);
        assertInlineOracle("ctor_iface_three", threeLevel, "OK\n", false);
    }

    /** P1-7 + P2-4: Anonymous and regular class attributes resolve parent::class in their own extends context, and
     * literal attribute names self and parent are accepted and preserved. */
    @Test void classAttributesResolveOwnParentAndAcceptSelfParentNames() throws IOException {
        String source = """
                <?php
                namespace App;
                class P {}
                class Q {}
                #[Meta(parent::class, self::class, __CLASS__)]
                class Regular extends Q {}
                class Host extends P {
                    public function make() {
                        return new #[Meta(parent::class, self::class, __CLASS__)] class extends Q {};
                    }
                }
                #[self] #[SELF] #[parent] #[Parent]
                class Named extends Q {}
                echo "OK\\n";
                """;
        assertInlineOracle("meta_parent_self", source, "OK\n", false);
        IrUnit unit = lower(source);
        IrUnit.IrClass regular = unit.classes().stream().filter(c -> c.name().equals("App\\Regular")).findFirst().orElseThrow();
        assertEquals(List.of("App\\Q", "App\\Regular", "App\\Regular"),
                regular.attributes().getFirst().args().stream().map(a -> ((IrUnit.Literal) a.value()).value()).toList());
        IrUnit.IrClass anon = unit.classes().stream().filter(c -> c.name().startsWith("App\\Q@anonymous")).findFirst().orElseThrow();
        assertEquals(List.of("App\\Q", anon.name(), anon.name()),
                anon.attributes().getFirst().args().stream().map(a -> ((IrUnit.Literal) a.value()).value()).toList());
        IrUnit.IrClass named = unit.classes().stream().filter(c -> c.name().equals("App\\Named")).findFirst().orElseThrow();
        assertEquals(List.of("self", "SELF", "parent", "Parent"), names(named.attributes()));
    }

    /** P2-5: Anonymous class #[Override] fatals format the class name as P@anonymous / class@anonymous without NUL suffix. */
    @Test void anonymousClassOverrideFatalFormatsNameCleanly() throws IOException {
        assertInlineOracle("anon_link_m", "<?php\nclass P {}\n$o = new class extends P { #[Override] function nope() {} };\n",
                "\nFatal error: P@anonymous::nope() has #[\\Override] attribute, but no matching parent method exists in /fixtures/anon_link_m.php on line 3\nStack trace:\n#0 {main}\n",
                true);
        assertInlineOracle("anon_link_p", "<?php\nclass P {}\n$o = new class extends P { #[Override] public $x; };\n",
                "\nFatal error: P@anonymous::$x has #[\\Override] attribute, but no matching parent property exists in /fixtures/anon_link_p.php on line 3\nStack trace:\n#0 {main}\n",
                true);
        assertInlineOracle("anon_compile_m", "<?php\n$o = new class { #[Override] function nope() {} };\n",
                "\nFatal error: class@anonymous::nope() has #[\\Override] attribute, but no matching parent method exists in /fixtures/anon_compile_m.php on line 2\nStack trace:\n#0 {main}\n",
                true);
        assertInlineOracle("anon_compile_p", "<?php\n$o = new class { #[Override] public $x; };\n",
                "\nFatal error: class@anonymous::$x has #[\\Override] attribute, but no matching parent property exists in /fixtures/anon_compile_p.php on line 2\nStack trace:\n#0 {main}\n",
                true);
    }

    /** R2 P1-1: Attribute constant folding compares literal arrays by content and keeps integer arithmetic as Long. */
    @Test void attributeConstantFoldingArrayIdentityAndIntArithmetic() throws IOException {
        assertInlineOracle("r2_arr_ident_dead", "<?php\n#[Meta(([1] === [2]) ? $x : 7)] class C {}\necho \"OK\\n\";\n", "OK\n", false);
        assertInlineOracle("r2_arr_ident_live", "<?php\n#[Meta(([1] === [2]) ? 7 : $x)] class C {}\necho \"OK\\n\";\n",
                "\nFatal error: Constant expression contains invalid operations in /fixtures/r2_arr_ident_live.php on line 2\nStack trace:\n#0 {main}\n", true);
        assertInlineOracle("r2_arr_lazy", "<?php\n#[Meta([MISSING] ? 7 : $x)] class C {}\necho \"OK\\n\";\n",
                "\nFatal error: Constant expression contains invalid operations in /fixtures/r2_arr_lazy.php on line 2\nStack trace:\n#0 {main}\n", true);
        assertInlineOracle("r2_arr_dim", "<?php\n#[Meta([1][0] ? 7 : $x)] class C {}\necho \"OK\\n\";\n", "OK\n", false);
        assertInlineOracle("r2_sum_ident", "<?php\n#[Meta(((1 + 1) === 2) ? 7 : $x)] class C {}\necho \"OK\\n\";\n", "OK\n", false);
        assertInlineOracle("r2_nested_sum", "<?php\n#[Meta(((1 + 1) + 1) ? 7 : $x)] class C {}\necho \"OK\\n\";\n", "OK\n", false);
        assertInlineOracle("r2_int_div", "<?php\n#[Meta((4 / 2) ? 7 : $x)] class C {}\necho \"OK\\n\";\n", "OK\n", false);
        assertInlineOracle("r2_int_shift", "<?php\n#[Meta((1 << 2) ? 7 : $x)] class C {}\necho \"OK\\n\";\n", "OK\n", false);

        IrUnit arrUnit = lower("<?php\n#[Meta(([1] === [2]) ? 11 : 22)] class C {}\n");
        IrUnit.AttributeArg arrArg = arrUnit.classes().getFirst().attributes().getFirst().args().getFirst();
        assertNull(arrArg.declined());
        assertEquals(new IrUnit.Literal(22L), arrArg.value());

        IrUnit sumUnit = lower("<?php\n#[Meta(((1 + 1) === 2) ? 11 : 22)] class C {}\n");
        IrUnit.AttributeArg sumArg = sumUnit.classes().getFirst().attributes().getFirst().args().getFirst();
        assertNull(sumArg.declined());
        assertEquals(new IrUnit.Literal(11L), sumArg.value());

        IrUnit divUnit = lower("<?php\n#[Meta((4 / 2) ? 7 : $x)] class C {}\n");
        IrUnit.AttributeArg divArg = divUnit.classes().getFirst().attributes().getFirst().args().getFirst();
        assertNull(divArg.declined());
        assertEquals(new IrUnit.Literal(7L), divArg.value());
    }

    /** R2 P1-2: Nested attribute arguments fold constant short-circuits in constExpr without visiting dead branches. */
    @Test void nestedAttributeArgumentFoldsShortCircuitsInDescriptor() throws IOException {
        String nested = "<?php\n#[Meta([true ? 7 : $x])] class C {}\necho \"OK\\n\";\n";
        assertInlineOracle("r2_nested_arr", nested, "OK\n", false);
        IrUnit unit = lower(nested);
        IrUnit.AttributeArg arg = unit.classes().getFirst().attributes().getFirst().args().getFirst();
        assertNull(arg.declined());
        assertEquals(new IrUnit.ArrayValue(List.of(new IrUnit.Item(null, new IrUnit.Literal(7L)))), arg.value());

        String shortCircuits = "<?php\n#[Meta([false && $x, true || $y, 5 ?? $z, null ?? 9])] class C {}\necho \"OK\\n\";\n";
        assertInlineOracle("r2_nested_sc", shortCircuits, "OK\n", false);
        IrUnit scUnit = lower(shortCircuits);
        IrUnit.AttributeArg scArg = scUnit.classes().getFirst().attributes().getFirst().args().getFirst();
        assertNull(scArg.declined());
        assertEquals(new IrUnit.ArrayValue(List.of(
                new IrUnit.Item(null, new IrUnit.Literal(Boolean.FALSE)),
                new IrUnit.Item(null, new IrUnit.Literal(Boolean.TRUE)),
                new IrUnit.Item(null, new IrUnit.Literal(5L)),
                new IrUnit.Item(null, new IrUnit.Literal(9L)))), scArg.value());

        String guarded = "<?php\n#[Meta(MISSING ? (true ? 1 : $x) : 2)] class C {}\necho \"OK\\n\";\n";
        assertInlineOracle("r2_guard_nested", guarded, "OK\n", false);
        IrUnit gUnit = lower(guarded);
        IrUnit.AttributeArg gArg = gUnit.classes().getFirst().attributes().getFirst().args().getFirst();
        assertNull(gArg.declined());
        assertTrue(gArg.value() instanceof IrUnit.Choose ch && ch.yes().equals(new IrUnit.Literal(1L)) && ch.no().equals(new IrUnit.Literal(2L)));
    }

    /** R2 P1-3: Child constructors are checked against an inherited interface prototype for signature and visibility. */
    @Test void childConstructorCheckedAgainstInheritedInterfacePrototype() throws IOException {
        assertInlineOracle("r2_ctor_type",
                "<?php\ninterface I { function __construct(int $x); } class A implements I { function __construct(int $x) {} } class C extends A { #[Override] function __construct(string $x) {} }\necho \"OK\\n\";\n",
                "\nFatal error: Declaration of C::__construct(string $x) must be compatible with I::__construct(int $x) in /fixtures/r2_ctor_type.php on line 2\nStack trace:\n#0 {main}\n", true);
        assertInlineOracle("r2_ctor_control",
                "<?php\ninterface I { function __construct(int $x); } class A implements I { function __construct(int $x) {} } class C extends A { function __construct(string $x) {} }\necho \"OK\\n\";\n",
                "\nFatal error: Declaration of C::__construct(string $x) must be compatible with I::__construct(int $x) in /fixtures/r2_ctor_control.php on line 2\nStack trace:\n#0 {main}\n", true);
        assertInlineOracle("r2_ctor_arity",
                "<?php\ninterface I { function __construct(); } class A implements I { function __construct() {} } class C extends A { #[Override] function __construct($x) {} }\necho \"OK\\n\";\n",
                "\nFatal error: Declaration of C::__construct($x) must be compatible with I::__construct() in /fixtures/r2_ctor_arity.php on line 2\nStack trace:\n#0 {main}\n", true);
        assertInlineOracle("r2_ctor_private",
                "<?php\ninterface I { function __construct(); } class A implements I { function __construct() {} } class B extends A { #[Override] protected function __construct() {} }\necho \"OK\\n\";\n",
                "\nFatal error: Access level to B::__construct() must be public (as in class I) in /fixtures/r2_ctor_private.php on line 2\nStack trace:\n#0 {main}\n", true);
        assertInlineOracle("r2_ctor_relax",
                "<?php\ninterface I { function __construct(int $x); } class A implements I { function __construct($x) {} } class C extends A { #[Override] function __construct(int $x) {} }\necho \"OK\\n\";\n",
                "OK\n", false);
    }

    /** R2 P2-1: SensitiveParameterValue forbids dynamic properties. */
    @Test void sensitiveParameterValueForbidsDynamicProperties() throws IOException {
        assertInlineOracle("r2_wrapper_dynamic",
                "<?php\n$a = new SensitiveParameterValue(1); try { $a->x = 1; echo count((array)$a), \"\\n\"; } catch (Error $e) { echo $e->getMessage(), \"\\n\"; }\necho \"OK\\n\";\n",
                "Cannot create dynamic property SensitiveParameterValue::$x\nOK\n", false);
    }

    /** R3 P1-1 & P1-2: Implicit array keys follow PHP nNextFreeElement (negative keys, PHP_INT_MAX overflow) and
     * fractional float keys do not fold. */
    @Test void attributeConstantFoldingNegativeOverflowAndFractionalArrayKeys() throws IOException {
        String negDesc = "<?php\n#[Meta(([-3 => 1, 2] === [-3 => 1, -2 => 2]) ? 11 : 22)] class C {}\necho \"OK\\n\";\n";
        assertInlineOracle("r3_negkey_desc", negDesc, "OK\n", false);
        IrUnit negUnit = lower(negDesc);
        IrUnit.AttributeArg negArg = negUnit.classes().getFirst().attributes().getFirst().args().getFirst();
        assertNull(negArg.declined());
        assertEquals(new IrUnit.Literal(11L), negArg.value());

        assertInlineOracle("r3_negkey_live",
                "<?php\n#[Meta(([-3 => 1, 2] === [-3 => 1, -2 => 2]) ? 11 : $x)] class C {}\necho \"OK\\n\";\n",
                "OK\n", false);

        String overflow = "<?php\n#[Meta(([9223372036854775807 => 1, 2] === [9223372036854775807 => 2]) ? 11 : 22)] class C {}\necho \"OK\\n\";\n";
        assertInlineOracle("r3_overflow_lazy", overflow, "OK\n", false);
        IrUnit ovUnit = lower(overflow);
        IrUnit.AttributeArg ovArg = ovUnit.classes().getFirst().attributes().getFirst().args().getFirst();
        assertNull(ovArg.declined());
        assertTrue(ovArg.value() instanceof IrUnit.Choose, "PHP_INT_MAX append must not fold");

        assertInlineOracle("r3_overflow_guard",
                "<?php\n#[Meta([9223372036854775807 => 1, 2] ? 7 : $x)] class C {}\necho \"OK\\n\";\n",
                "\nFatal error: Constant expression contains invalid operations in /fixtures/r3_overflow_guard.php on line 2\nStack trace:\n#0 {main}\n", true);

        assertInlineOracle("r3_float_key",
                "<?php\n#[Meta([1.5 => 1] ? 7 : $x)] class C {}\necho \"OK\\n\";\n",
                "\nFatal error: Constant expression contains invalid operations in /fixtures/r3_float_key.php on line 2\nStack trace:\n#0 {main}\n", true);
    }

    /** R3 P1-3: Float and mixed int/float arithmetic fold in attribute constant expressions, guarding division by zero. */
    @Test void attributeConstantFoldingFloatAndMixedArithmetic() throws IOException {
        String floatGuard = "<?php\n#[Meta(((1.5 + 0.5) === 2.0) ? 11 : $x)] class C {}\necho \"OK\\n\";\n";
        assertInlineOracle("r3_float_guard", floatGuard, "OK\n", false);
        IrUnit fgUnit = lower(floatGuard);
        IrUnit.AttributeArg fgArg = fgUnit.classes().getFirst().attributes().getFirst().args().getFirst();
        assertNull(fgArg.declined());
        assertEquals(new IrUnit.Literal(11L), fgArg.value());

        String mixedGuard = "<?php\n#[Meta(((1 + 1.0) === 2.0) ? 11 : $x)] class C {}\necho \"OK\\n\";\n";
        assertInlineOracle("r3_mixed_guard", mixedGuard, "OK\n", false);
        IrUnit mgUnit = lower(mixedGuard);
        IrUnit.AttributeArg mgArg = mgUnit.classes().getFirst().attributes().getFirst().args().getFirst();
        assertNull(mgArg.declined());
        assertEquals(new IrUnit.Literal(11L), mgArg.value());

        assertInlineOracle("r3_float_ops",
                "<?php\n#[Meta((((2.5 - 0.5) === 2.0) && ((1.5 * 2) === 3.0) && ((3.0 / 2) === 1.5)) ? 11 : $x)] class C {}\necho \"OK\\n\";\n",
                "OK\n", false);
        assertInlineOracle("r3_float_div0",
                "<?php\n#[Meta((1.0 / 0.0) ? 7 : $x)] class C {}\necho \"OK\\n\";\n",
                "\nFatal error: Constant expression contains invalid operations in /fixtures/r3_float_div0.php on line 2\nStack trace:\n#0 {main}\n", true);
    }

    /** R3 P1-4 & P1-5: Concrete parent with two constructor interfaces uses the last interface prototype, and
     * protected->public->protected constructor visibility narrowing fails requiring public (naming prototype owner). */
    @Test void concreteParentTwoConstructorInterfacesAndVisibilityNarrowing() throws IOException {
        assertInlineOracle("r3_ctor_two_ij_int",
                "<?php\ninterface I { function __construct(int $x); } interface J { function __construct(string $x); } class A implements I, J { function __construct($x) {} } class C extends A { #[Override] function __construct(int $x) {} }\necho \"OK\\n\";\n",
                "\nFatal error: Declaration of C::__construct(int $x) must be compatible with J::__construct(string $x) in /fixtures/r3_ctor_two_ij_int.php on line 2\nStack trace:\n#0 {main}\n", true);
        assertInlineOracle("r3_ctor_two_ij_str",
                "<?php\ninterface I { function __construct(int $x); } interface J { function __construct(string $x); } class A implements I, J { function __construct($x) {} } class C extends A { #[Override] function __construct(string $x) {} }\necho \"OK\\n\";\n",
                "OK\n", false);
        assertInlineOracle("r3_ctor_two_ji_int",
                "<?php\ninterface I { function __construct(int $x); } interface J { function __construct(string $x); } class A implements J, I { function __construct($x) {} } class C extends A { #[Override] function __construct(int $x) {} }\necho \"OK\\n\";\n",
                "OK\n", false);
        assertInlineOracle("r3_ctor_two_ji_str",
                "<?php\ninterface I { function __construct(int $x); } interface J { function __construct(string $x); } class A implements J, I { function __construct($x) {} } class C extends A { #[Override] function __construct(string $x) {} }\necho \"OK\\n\";\n",
                "\nFatal error: Declaration of C::__construct(string $x) must be compatible with I::__construct(int $x) in /fixtures/r3_ctor_two_ji_str.php on line 2\nStack trace:\n#0 {main}\n", true);
        assertInlineOracle("r3_ctor_relaxed_access",
                "<?php\nabstract class X { abstract protected function __construct(int $x); } class A extends X { public function __construct($x) {} } class C extends A { #[Override] protected function __construct(int $x) {} }\necho \"OK\\n\";\n",
                "\nFatal error: Access level to C::__construct() must be public (as in class X) in /fixtures/r3_ctor_relaxed_access.php on line 2\nStack trace:\n#0 {main}\n", true);
    }

    /** R4 P1: Derived interface constructor prototype is not overwritten by its superseded ancestor, and a subclass
     * repeating a parent-implemented interface preserves the parent's effective constructor prototype. */
    @Test void derivedAndRepeatedInterfaceConstructorPrototypesMatchPhp() throws IOException {
        assertInlineOracle("r4_derived_int",
                "<?php\ninterface I { function __construct(int $x); } interface J extends I { function __construct($x); } class B implements J { function __construct($x) {} } class C extends B { #[Override] function __construct(int $x) {} }\necho \"OK\\n\";\n",
                "\nFatal error: Declaration of C::__construct(int $x) must be compatible with J::__construct($x) in /fixtures/r4_derived_int.php on line 2\nStack trace:\n#0 {main}\n", true);
        assertInlineOracle("r4_derived_string",
                "<?php\ninterface I { function __construct(int $x); } interface J extends I { function __construct($x); } class B implements J { function __construct($x) {} } class C extends B { #[Override] function __construct(string $x) {} }\necho \"OK\\n\";\n",
                "\nFatal error: Declaration of C::__construct(string $x) must be compatible with J::__construct($x) in /fixtures/r4_derived_string.php on line 2\nStack trace:\n#0 {main}\n", true);
        assertInlineOracle("r4_repeat_int",
                "<?php\ninterface I { function __construct(int $x); } interface J { function __construct(string $x); } class A implements I, J { function __construct($x) {} } class B extends A implements I {} class C extends B { #[Override] function __construct(int $x) {} }\necho \"OK\\n\";\n",
                "\nFatal error: Declaration of C::__construct(int $x) must be compatible with J::__construct(string $x) in /fixtures/r4_repeat_int.php on line 2\nStack trace:\n#0 {main}\n", true);
        assertInlineOracle("r4_repeat_string",
                "<?php\ninterface I { function __construct(int $x); } interface J { function __construct(string $x); } class A implements I, J { function __construct($x) {} } class B extends A implements I {} class C extends B { #[Override] function __construct(string $x) {} }\necho \"OK\\n\";\n",
                "OK\n", false);
    }
}
