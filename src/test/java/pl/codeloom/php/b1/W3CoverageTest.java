package pl.codeloom.php.b1;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import pl.codeloom.php.b1.runtime.B1RequestContext;
import pl.codeloom.php.ir.PhpIrLowerer;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** W3-1: UnsupportedIr categories, the registered-builtin set, B1CoverageScanMain and B1BatchMain --extended/--jobs. */
class W3CoverageTest {
    private static String category(boolean b1, String php) {
        byte[] source = php.getBytes(StandardCharsets.UTF_8);
        try {
            if (b1) PhpIrLowerer.lowerB1File("t.php", source, name -> false, name -> false);
            else PhpIrLowerer.lowerFile("t.php", source);
            return "lowered";
        } catch (PhpIrLowerer.UnsupportedIr declined) {
            return declined.category();
        } catch (pl.codeloom.php.ir.PhpCompileFatal fatal) {
            return "compile_fatal";
        }
    }

    @Test void categoriesNameTheDeclinedFormWithoutIdentifiers() {
        // php, B1-level category, Truffle-level category
        String[][] cases = {
            {"<?php class A extends B {}", "lowered", "AST_CLASS(extends)"},
            {"<?php interface I {}", "lowered", "AST_CLASS(interface)"},
            {"<?php trait T {}", "lowered", "AST_CLASS(trait)"},
            {"<?php enum E {}", "AST_CLASS(enum)", "AST_CLASS(enum)"},
            {"<?php abstract class A {}", "lowered", "AST_CLASS(abstract)"},
            {"<?php $x = new class {};", "AST_CLASS(anonymous)", "AST_CLASS(anonymous)"},
            {"<?php class A implements Countable {}", "lowered", "AST_CLASS(implements)"},
            {"<?php namespace Foo; echo 1;", "AST_NAMESPACE", "AST_NAMESPACE"},
            {"<?php use Foo\\Bar;", "AST_USE", "AST_USE"},
            {"<?php echo $_SERVER['x'];", "special variable $_SERVER", "special variable $_SERVER"},
            {"<?php $a = 2 ** 3;", "AST_BINARY_OP(**)", "AST_BINARY_OP(**)"},
            {"<?php $a = 5 - 3;", "lowered", "AST_BINARY_OP(-)"},
            {"<?php $a = $b <=> $c;", "AST_BINARY_OP(<=>)", "AST_BINARY_OP(<=>)"},
            {"<?php echo @$x;", "AST_UNARY_OP(@)", "AST_UNARY_OP(@)"},
            {"<?php $x = (object)[];", "lowered", "AST_CAST(object)"},
            {"<?php function f() { return compact('a'); }", "AST_CALL(compact)", "AST_CALL(unknown function)"},
            {"<?php function f($x = PHP_EOL) {}", "lowered", "AST_CONST(default value)"},
            {"<?php class A { public $x = [1, M_PI]; }", "lowered", "AST_CONST(default value)"},
            {"<?php switch (1) { case $x: }", "AST_VAR(case label)", "AST_VAR(case label)"},
            {"<?php echo STDIN;", "AST_CONST(engine constant)", "AST_CONST"},
            {"<?php echo \\Foo\\BAR;", "AST_CONST(namespaced)", "AST_CONST"},
            {"<?php [$a, $b] = [1, 2];", "AST_ASSIGN(destructuring)", "AST_ASSIGN(destructuring)"},
            {"<?php if (true) { function f() {} }", "AST_FUNC_DECL(nested)", "AST_FUNC_DECL(nested)"},
            {"<?php function &f() { static $a; return $a; }", "AST_FUNC_DECL(return by reference)", "AST_FUNC_DECL(return by reference)"},
            {"<?php try {} catch (A | B $e) {}", "lowered", "AST_CATCH(several types)"},
            {"<?php try {} catch (InvalidArgumentException $e) {}", "lowered", "AST_CATCH(class)"},
            {"<?php echo match(1) { 1 => 2 };", "AST_MATCH", "AST_MATCH"},
            {"<?php $f = strlen(...);", "AST_CALLABLE_CONVERT", "AST_CALLABLE_CONVERT"},
            {"<?php class A { const X = 1; }", "lowered", "AST_CLASS_CONST_GROUP"},
            {"<?php class A { use T; }", "lowered", "AST_USE_TRAIT"},
            {"<?php class A { function __construct(private $x) {} }", "lowered", "AST_PARAM(promoted)"},
            {"<?php class A { public readonly int $x; }", "AST_PROP_GROUP(readonly)", "AST_PROP_GROUP(readonly)"},
            {"<?php class A { public int $x { get => 1; } }", "AST_PROP_ELEM(hooks)", "AST_PROP_ELEM(hooks)"},
            {"<?php class A { function __call($n, $a) {} }", "lowered", "AST_METHOD(__call)"},
            {"<?php function f(): bool { return true; }", "lowered", "AST_TYPE(bool)"},
            {"<?php function f(Foo $x) {}", "lowered", "AST_NAME(type)"},
            {"<?php $x = parent::foo();", "lowered", "AST_NAME(parent)"},
            {"<?php $x = static::foo();", "lowered", "AST_NAME(static)"},
            {"<?php $o->$m();", "AST_METHOD_CALL(dynamic method)", "AST_METHOD_CALL(dynamic method)"},
            {"<?php echo $$x;", "AST_VAR(dynamic name)", "AST_VAR(dynamic name)"},
            {"<?php function f() { return $this; }", "AST_VAR($this outside class)", "AST_VAR($this outside class)"},
            {"<?php $y = function() { static $z; };", "AST_STATIC(in closure)", "AST_STATIC"},
            {"<?php echo __NAMESPACE__;", "AST_MAGIC_CONST(__NAMESPACE__)", "AST_MAGIC_CONST(__NAMESPACE__)"},
            // Only the constants B1 lowers outside closures are declined "in closure"; the Truffle level declines __TRAIT__.
            {"<?php $f = function() { return __CLASS__; };", "AST_MAGIC_CONST(__CLASS__ in closure)", "AST_MAGIC_CONST(__CLASS__)"},
            {"<?php $f = function() { return __TRAIT__; };", "lowered", "AST_MAGIC_CONST(__TRAIT__)"},
            {"<?php $x = isset(A::$b);", "lowered", "AST_STATIC_PROP(isset)"},
            {"<?php $b->c **= 2;", "AST_ASSIGN_OP(**=)", "AST_ASSIGN_OP(**= on AST_PROP)"},
            {"<?php $a = ['x' => 1, ...$b];", "AST_UNPACK", "AST_UNPACK"},
            {"<?php declare(ticks=1);", "AST_DECLARE(ticks)", "AST_DECLARE(ticks)"},
            {"<?php echo `ls`;", "compile diagnostics(E_DEPRECATED)", "compile diagnostics(E_DEPRECATED)"},
            {"<?php /** doc */ function f() {}", "lowered", "AST_FUNC_DECL(doc comment)"},
        };
        List<String> wrong = new ArrayList<>();
        for (String[] c : cases) {
            String b1 = category(true, c[0]), truffle = category(false, c[0]);
            if (!b1.equals(c[1]) || !truffle.equals(c[2])) wrong.add(c[0] + " -> " + b1 + " / " + truffle);
        }
        assertEquals(List.of(), wrong);
    }

    @Test void messagesKeepKindAndLineAndAddTheNameInvolved() {
        var declined = assertThrows(PhpIrLowerer.UnsupportedIr.class, () -> PhpIrLowerer.lowerB1File("t.php",
                "<?php\n\necho STDIN;".getBytes(StandardCharsets.UTF_8), name -> false, name -> false));
        assertEquals("AST_CONST@3 (engine constant): STDIN", declined.getMessage());
        assertEquals("AST_CONST(engine constant)", declined.category());
        var plain = assertThrows(PhpIrLowerer.UnsupportedIr.class, () -> PhpIrLowerer.lowerB1File("t.php",
                "<?php\necho match(1) { 1 => 2 };".getBytes(StandardCharsets.UTF_8), name -> false, name -> false));
        assertEquals("AST_MATCH@2", plain.getMessage());
        // W3-4a lowers a class implementing an internal interface; linking it names the missing methods in the
        // interface's declaration order (php-src's), in every JVM.
        for (String[] c : new String[][]{{"Iterator", "5", "Iterator::current, Iterator::next, Iterator::key"},
                {"ArrayAccess", "4", "ArrayAccess::offsetExists, ArrayAccess::offsetGet, ArrayAccess::offsetSet"}}) {
            var ctx = new B1RequestContext(new ByteArrayOutputStream(), false);
            var fatal = assertThrows(pl.codeloom.php.ir.PhpCompileFatal.class, () -> ctx.runScript(B1Compiler.compileB1(
                    PhpIrLowerer.lowerB1File("t.php", ("<?php class A implements " + c[0] + " {}").getBytes(StandardCharsets.UTF_8),
                            name -> false, name -> false), ctx, 7500).entry()));
            assertEquals("Class A contains " + c[1] + " abstract methods and must therefore be declared abstract or implement"
                    + " the remaining methods (" + c[2] + ", ...)", fatal.getMessage());
        }
    }

    @Test void loweredCallsAreTheOnesTheLowererHandlesItself() {
        // Frame-sensitive at the B1 level, except in the forms the lowerer turns into its own IR.
        assertEquals("lowered", category(true, "<?php function f() { return func_get_args(); }"));
        assertEquals("AST_CALL(func_get_args)", category(true, "<?php function f() { return func_get_args(1); }"));
        assertEquals("lowered", category(true, "<?php call_user_func('f');"));
        // W3-4a: call_user_func with arguments forwards them; an unpacked or named argument is still declined.
        assertEquals("lowered", category(true, "<?php call_user_func('f', 1);"));
        assertEquals("AST_CALL(call_user_func)", category(true, "<?php call_user_func('f', ...$a);"));
        // Not in the Truffle-level builtin list: only its own lowering accepts it.
        assertEquals("lowered", category(false, "<?php function f() {} call_user_func_array('f', []);"));
        for (String name : List.of("func_get_args", "call_user_func", "call_user_func_array"))
            assertTrue(PhpIrLowerer.loweredCall(name), name);
        assertFalse(PhpIrLowerer.loweredCall("strlen"));
        assertTrue(PhpIrLowerer.frameSensitive("compact"));
        assertFalse(PhpIrLowerer.frameSensitive("strlen"));
    }

    @Test void registeredBuiltinsAreExactlyTheContextsBuiltinFunctions() throws Exception {
        var ctx = new B1RequestContext(new ByteArrayOutputStream(), false);
        Set<String> before = ctx.registeredBuiltins();
        assertTrue(before.containsAll(Set.of("strlen", "count", "sprintf", "var_dump", "array_map", "define", "defined")), before::toString);
        for (String name : before) {
            assertTrue(ctx.hasFunction(name), name);
            assertEquals(name, pl.codeloom.php.ir.AsciiCase.lower(name));
        }
        assertEquals(List.copyOf(new java.util.TreeSet<>(before)), List.copyOf(before));
        assertThrows(UnsupportedOperationException.class, () -> before.add("x"));
        // A declared PHP function is linked too, but it is not a builtin.
        B1Compiler.compileB1(PhpIrLowerer.lowerB1File("u.php", "<?php function user_fn() {}".getBytes(StandardCharsets.UTF_8),
                name -> false, name -> false), ctx, 7500);
        assertTrue(ctx.hasFunction("user_fn"));
        assertEquals(before, ctx.registeredBuiltins());
    }

    // ------------------------------------------------------------------ scanner

    private static void write(Path root, String name, String content) throws Exception {
        Path file = root.resolve(name);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private static String scan(Path out, String... args) throws Exception {
        List<String> all = new ArrayList<>(List.of(args));
        all.add("--out=" + out);
        B1CoverageScanMain.main(all.toArray(String[]::new));
        byte[] bytes = Files.readAllBytes(out);
        assertFalse(new String(bytes, StandardCharsets.UTF_8).contains("\r"));
        return new String(bytes, StandardCharsets.UTF_8);
    }

    @Test void scansAWordPressStyleTree(@TempDir Path dir) throws Exception {
        Path wp = dir.resolve("wp");
        write(wp, "index.php", "<?php echo wp_helper(); echo strlen('x'); echo soundex('a');");
        write(wp, "wp-includes/functions.php", "<?php function wp_helper() { return metaphone('a', 3); } function wp_other() { return acosh(1); }");
        write(wp, "wp-includes/ns.php", "<?php namespace Foo; function bar() { return metaphone('b', 2); } echo bar(); echo \\soundex('c'); echo Baz\\qux();");
        write(wp, "wp-includes/class-a.php", "<?php enum A { case X; function f() { return compact('x'); } }");
        write(wp, "wp-includes/class-c.php", "<?php enum C {}");
        write(wp, "wp-admin/broken.php", "<?php function (");
        write(wp, "wp-admin/fatal.php", "<?php function f() {} function F() {}");
        write(wp, "wp-content/plain.php", "<?php echo count([1]);");
        write(wp, "readme.txt", "not php");
        String report = scan(dir.resolve("wp.md"), "--wordpress=" + wp);
        assertEquals(report, scan(dir.resolve("again.md"), "--wordpress=" + wp));
        for (String row : List.of(
                "| files | 8 | |",
                "| `lowerB1File` lowered | 3 | 37.5% |",
                "| `lowerB1File` unsupported | 3 | 37.5% |",
                "| `lowerB1File` compile_fatal | 1 | 12.5% |",
                "| `lowerB1File` parse_error | 1 | 12.5% |",
                "| `lowerB1File` other_error | 0 | 0.0% |",
                "| lowered and `compileB1` clean | 3 | 37.5% |",
                "| lowered, compiled, no missing builtin call | 1 | 12.5% |",
                "| `wp-includes/` | 4 | 1 | 3 | 0 | 0 | 0 |",
                "| 1 | `AST_CLASS(enum)` | 2 | 66.7% | AST_CLASS@1 (enum) | `wp-includes/class-a.php` |",
                "| 2 | `AST_NAMESPACE` | 1 | 33.3% | AST_NAMESPACE@1 | `wp-includes/ns.php` |",
                // Sorted by files, then call sites, then name. wp_helper and bar are declared by the corpus.
                "| 1 | `metaphone()` | 2 | 2 | 1 |",
                "| 2 | `soundex()` | 2 | 2 | 1 |",
                "| 3 | `acosh()` | 1 | 1 | 1 |",
                "| 4 | `compact()` (frame-sensitive: declined as `AST_CALL(compact)`) | 1 | 1 | 0 |"))
            assertTrue(report.contains(row + "\n"), () -> row + "\n" + report);
        assertFalse(report.contains("wp_helper()"), report);
        // ns.php's bar() is Foo\bar, which it declares; Baz\qux() is Foo\Baz\qux, namespaced, so never a builtin.
        assertFalse(report.contains("`bar()`"), report);
        assertFalse(report.contains("qux"), report);
        assertFalse(report.contains("Internal errors"), report);
    }

    @Test void callsResolveAgainstTheNamespaceAndImportsInEffect(@TempDir Path dir) throws Exception {
        Path wp = dir.resolve("wp");
        // wp-includes/sodium_compat: a namespaced quoted_printable_encode() must not hide PHP's global one from the other files.
        write(wp, "sodium.php", "<?php namespace Sodium; function quoted_printable_encode($s) { return \\quoted_printable_encode($s); } "
                + "function quoted_printable_decode($s) { return quoted_printable_decode($s); }");
        write(wp, "global.php", "<?php echo quoted_printable_encode('a'); echo \\quoted_printable_decode('61');");
        write(wp, "other.php", "<?php namespace Other; echo quoted_printable_encode('a'); echo QUOTED_PRINTABLE_ENCODE('b');");
        // A same-namespace call reaches the namespace's function, by any spelling of its name.
        write(wp, "same.php", "<?php namespace Foo; function helper() {} helper(); namespace\\helper(); \\Foo\\HELPER(); Foo\\helper();");
        write(wp, "braced.php", "<?php namespace Bar { function soundex($s) { return $s; } echo soundex('a'); }"
                + " namespace { echo soundex('b'); echo namespace\\str_word_count('C'); }");
        write(wp, "imported.php", "<?php namespace Baz; use function Sodium\\quoted_printable_encode; use function Foo\\helper as h, ucfirst as up;"
                + " use Foo as F; echo quoted_printable_encode('x'); echo h(); echo up('x'); echo F\\helper(); echo F\\missing();"
                // Group uses: the statement's kind, else each element's.
                + " use function Foo\\{helper as g1}; use Foo\\{function helper as g2, const C}; echo g1(); echo g2();");
        String report = scan(dir.resolve("wp.md"), "--wordpress=" + wp);
        for (String row : List.of(
                // sodium.php's \quoted_printable_encode(), global.php and other.php (twice); not imported.php's Sodium\quoted_printable_encode.
                "| 1 | `quoted_printable_encode()` | 3 | 4 | 1 |",
                "| 2 | `quoted_printable_decode()` | 1 | 1 | 1 |",
                "| 3 | `soundex()` | 1 | 1 | 0 |",
                "| 4 | `str_word_count()` | 1 | 1 | 0 |"))
            assertTrue(report.contains(row + "\n"), () -> row + "\n" + report);
        assertTrue(report.contains("\n4 distinct missing functions; "), report);
        // up() is ucfirst(), which B1 registers; F\missing() is Foo\missing, namespaced and undeclared.
        assertFalse(report.contains("helper()") || report.contains("ucfirst") || report.contains("missing()"), report);
    }

    @Test void aCompileFatalWhileDeclaringIsTheUnitsOutcome(@TempDir Path dir) throws Exception {
        Path wp = dir.resolve("wp");
        // lowerB1File lowers it; compileB1 raises PHP's Cannot redeclare function strlen() when it links the function.
        write(wp, "strlen.php", "<?php function strlen() {}");
        write(wp, "ok.php", "<?php echo 1;");
        var fatal = assertThrows(pl.codeloom.php.ir.PhpCompileFatal.class, () -> B1Compiler.compileB1(PhpIrLowerer.lowerB1File(
                "strlen.php", "<?php function strlen() {}".getBytes(StandardCharsets.UTF_8), name -> false, name -> false),
                new B1RequestContext(new ByteArrayOutputStream(), false), 7500));
        assertTrue(fatal.getMessage().startsWith("Cannot redeclare function strlen()"), fatal.getMessage());
        String report = scan(dir.resolve("wp.md"), "--wordpress=" + wp);
        for (String row : List.of(
                "| `lowerB1File` lowered | 1 | 50.0% |",
                "| `lowerB1File` compile_fatal | 1 | 50.0% |",
                "| `lowerB1File` other_error | 0 | 0.0% |",
                "| lowered and `compileB1` clean | 1 | 50.0% |",
                "| lowered, compiled, no missing builtin call | 1 | 50.0% |",
                "| `(root)` | 2 | 1 | 0 | 1 | 0 | 0 |"))
            assertTrue(report.contains(row + "\n"), () -> row + "\n" + report);
        assertFalse(report.contains("Internal errors"), report);
    }

    @Test void scansAPhptTreeCountingSkippedAndIncludedFunctions(@TempDir Path dir) throws Exception {
        Path root = dir.resolve("phpt");
        var manifest = List.of("Zend/tests/a.php", "Zend/tests/b.php", "Zend/tests/c.php", "ext/standard/tests/d.php");
        write(root, "cases/cases.txt", String.join("\n", manifest) + "\n");
        write(root, "expected/results.txt", "Zend/tests/a.php\tran\t0\nZend/tests/b.php\tskip\t0\nZend/tests/c.php\tran\t255\n"
                + "ext/standard/tests/d.php\tran\t0\n");
        write(root, "cases/Zend/tests/a.php", "<?php require __DIR__ . '/a.inc'; echo helper(); echo soundex('x');");
        write(root, "cases/Zend/tests/a.inc", "<?php function helper() { return str_word_count('A'); }");
        write(root, "cases/Zend/tests/b.php", "<?php echo skipped_function();");
        write(root, "cases/Zend/tests/c.php", "<?php enum X {}");
        write(root, "cases/ext/standard/tests/d.php", "<?php echo metaphone('a', 2); echo helper();");
        String report = scan(dir.resolve("phpt.md"), "--phpt=" + root);
        for (String row : List.of(
                "| manifest cases | 4 | |", "| skipped (SKIPIF) | 1 | |", "| ran on PHP | 3 | |", "| scanned (runnable) | 3 | |",
                "| `lowerB1File` lowered | 2 | 66.7% |", "| `lowerB1File` unsupported | 1 | 33.3% |",
                "| `Zend/tests` | 2 | 1 | 1 | 0 | 0 | 0 |", "| `ext/standard/tests` | 1 | 1 | 0 | 0 | 0 | 0 |",
                "| 1 | `AST_CLASS(enum)` | 1 | 100.0% | AST_CLASS@1 (enum) | `Zend/tests/c.php` |",
                // helper() is declared for a.php by its include, not for d.php; a.inc's own calls are not a case's.
                "| 1 | `helper()` | 1 | 1 | 1 |"))
            assertTrue(report.contains(row + "\n"), () -> row + "\n" + report);
        assertTrue(report.contains("`metaphone()`") && report.contains("`soundex()`"), report);
        assertFalse(report.contains("skipped_function") || report.contains("str_word_count"), report);

        String selected = scan(dir.resolve("selected.md"), "--phpt=" + root, "--selector=ext/standard/tests");
        assertTrue(selected.contains("| manifest cases (selected) | 1 | |\n") && selected.contains("| scanned (runnable) | 1 | |\n"), selected);
        assertThrows(IllegalArgumentException.class, () -> B1CoverageScanMain.main(new String[]{"--phpt=" + root, "--selector=nope"}));
    }

    // ------------------------------------------------------------------ batch runner

    private static List<String> batch(Path root, String... options) throws Exception {
        String java = ProcessHandle.current().info().command().orElseThrow();
        List<String> command = new ArrayList<>(List.of(java, "-cp", System.getProperty("java.class.path"),
                B1BatchMain.class.getName(), root.toString(), "--timeout=20"));
        command.addAll(List.of(options));
        Process batch = new ProcessBuilder(command).redirectErrorStream(false).redirectError(ProcessBuilder.Redirect.DISCARD).start();
        String out;
        try (InputStream stdout = batch.getInputStream()) { out = new String(stdout.readAllBytes(), StandardCharsets.UTF_8); }
        assertEquals(0, batch.waitFor(), out);
        return out.lines().toList();
    }

    @Test @Timeout(240) void extendedJobsAndPrecheckClassifyLikeIsolatedChildren(@TempDir Path root) throws Exception {
        Map<String, String[]> cases = new java.util.LinkedHashMap<>();
        // name -> source, PHP's stdout, PHP's exit code
        cases.put("Zend/a/sub.php", new String[]{"<?php $a = 5 - 3; echo $a;", "2", "0"});
        cases.put("Zend/a/ok.php", new String[]{"<?php echo 'x';", "x", "0"});
        cases.put("Zend/a/skipped.php", new String[]{"<?php echo 'x';", "", "0"});
        cases.put("Zend/b/undefined.php", new String[]{"<?php echo 'a'; echo FOO;", "a", "255"});
        cases.put("Zend/b/diff.php", new String[]{"<?php echo 'x';", "x\n", "0"});
        cases.put("Zend/b/missing.php", new String[]{"<?php echo soundex('a');", "A000", "0"});
        // PHP's compile-time fatals: the lowering raises PhpCompileFatal and the parser ZendCompileError. The pre-check
        // leaves both to the child, which exits 255 before printing anything, as PHP does.
        cases.put("Zend/c/fatal.php", new String[]{"<?php echo 'a'; try { echo 'b'; }", "", "255"});
        cases.put("Zend/c/parse.php", new String[]{"<?php echo 'a'", "", "255"});
        List<String> results = new ArrayList<>();
        for (var c : cases.entrySet()) {
            write(root, "cases/" + c.getKey(), c.getValue()[0]);
            write(root, "expected/" + c.getKey() + ".out", c.getValue()[1]);
            results.add(c.getKey() + "\t" + (c.getKey().contains("skipped") ? "skip" : "ran") + "\t" + c.getValue()[2]);
        }
        Files.write(root.resolve("cases/cases.txt"), cases.keySet());
        Files.write(root.resolve("expected/results.txt"), results);

        String[] dirs = {"Zend/a", "Zend/b", "Zend/c"};
        List<String> fatals = List.of("pass\tZend/c/fatal.php", "pass\tZend/c/parse.php",
                "Zend/c pass=2 unsupported=0 diff=0 error=0 timeout=0");
        List<String> expected = new ArrayList<>(List.of("pass\tZend/a/sub.php", "pass\tZend/a/ok.php",
                "Zend/a pass=2 unsupported=0 diff=0 error=0 timeout=0",
                // The runtime declines the undefined constant; a missing builtin is PHP's undefined-function error.
                "unsupported\tZend/b/undefined.php", "diff\tZend/b/diff.php", "diff\tZend/b/missing.php",
                "Zend/b pass=0 unsupported=1 diff=2 error=0 timeout=0"));
        expected.addAll(fatals);
        expected.add("total pass=4 unsupported=1 diff=2 error=0 timeout=0");
        assertEquals(expected, batch(root, with("--extended", dirs)));
        var plain = batch(root, dirs);
        expected = new ArrayList<>(List.of("unsupported\tZend/a/sub.php", "pass\tZend/a/ok.php",
                "Zend/a pass=1 unsupported=1 diff=0 error=0 timeout=0",
                "unsupported\tZend/b/undefined.php", "diff\tZend/b/diff.php", "unsupported\tZend/b/missing.php",
                "Zend/b pass=0 unsupported=2 diff=1 error=0 timeout=0"));
        expected.addAll(fatals);
        expected.add("total pass=3 unsupported=3 diff=1 error=0 timeout=0");
        assertEquals(expected, plain);
        assertEquals(plain, batch(root, with("--no-precheck", dirs)));
        var extended = batch(root, with("--extended", with("--jobs=1", dirs)));
        assertEquals(extended, batch(root, with("--extended", with("--jobs=2", dirs))));
        assertEquals(extended, batch(root, with("--extended", with("--jobs=3", with("--no-precheck", dirs)))));
        var all = batch(root, "--extended", "--jobs=2", "--all");
        assertEquals(extended.subList(0, 2), all.subList(0, 2));
        assertEquals(extended.subList(7, 9), all.subList(5, 7));
        assertEquals("all pass=4 unsupported=1 diff=2 error=0 timeout=0", all.get(7));
    }

    private static String[] with(String first, String... rest) {
        List<String> all = new ArrayList<>(List.of(first));
        all.addAll(List.of(rest));
        return all.toArray(String[]::new);
    }

    @Test @Timeout(60) void childrenRunInTheCasesDirectory(@TempDir Path root) throws Exception {
        // tests/phpt/oracle.sh runs PHP from the case's directory, so a ./relative include starts there. The batch
        // runs with a relative phpt root and class path from another working directory.
        // From any other directory the include fails, which B1 declines (unsupported); with a relative class path
        // left as it is, the child JVM does not start (error).
        write(root, "phpt/cases/Zend/d/inc.php", "<?php include './inc.inc'; echo 'done';");
        write(root, "phpt/cases/Zend/d/inc.inc", "<?php echo 'included ';");
        write(root, "phpt/expected/Zend/d/inc.php.out", "included done");
        write(root, "phpt/cases/cases.txt", "Zend/d/inc.php\n");
        write(root, "phpt/expected/results.txt", "Zend/d/inc.php\tran\t0\n");
        String launcher = ProcessHandle.current().info().command().orElseThrow();
        List<String> relative = new ArrayList<>();
        for (String entry : System.getProperty("java.class.path").split(File.pathSeparator))
            relative.add(root.relativize(Path.of(entry).toAbsolutePath()).toString());
        Process batch = new ProcessBuilder(launcher, "-cp", String.join(File.pathSeparator, relative),
                B1BatchMain.class.getName(), "phpt", "--timeout=20", "--extended", "Zend/d").directory(root.toFile())
                .redirectError(ProcessBuilder.Redirect.DISCARD).start();
        String out;
        try (InputStream stdout = batch.getInputStream()) { out = new String(stdout.readAllBytes(), StandardCharsets.UTF_8); }
        assertEquals(0, batch.waitFor(), out);
        assertEquals(List.of("pass\tZend/d/inc.php", "Zend/d pass=1 unsupported=0 diff=0 error=0 timeout=0",
                "total pass=1 unsupported=0 diff=0 error=0 timeout=0"), out.lines().toList());
    }

    @Test void runnersPassTheRuntimeLint() throws Exception {
        for (Class<?> cls : List.of(B1BatchMain.class, B1CoverageScanMain.class)) {
            for (Class<?> each : withNested(cls)) {
                String resource = each.getName().substring(each.getName().lastIndexOf('.') + 1) + ".class";
                try (InputStream bytes = each.getResourceAsStream(resource)) {
                    assertNotNull(bytes, resource);
                    assertEquals(List.of(), B1Lint.inspect(bytes.readAllBytes(), B1Lint.Kind.RUNTIME), resource);
                }
            }
        }
    }
    private static List<Class<?>> withNested(Class<?> cls) {
        List<Class<?>> all = new ArrayList<>(List.of(cls));
        for (Class<?> nested : cls.getDeclaredClasses()) all.addAll(withNested(nested));
        return all;
    }
}
