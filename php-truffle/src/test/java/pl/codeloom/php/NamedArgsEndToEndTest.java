package pl.codeloom.php;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.PolyglotException;
import org.graalvm.polyglot.Source;
import org.graalvm.polyglot.io.IOAccess;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Named arguments skipping earlier optional parameters (Laravel 13's ApplicationBuilder::withRouting). */
class NamedArgsEndToEndTest {
    @TempDir
    Path dir;

    private String run(String php) throws Exception {
        Path script = dir.resolve("t.php");
        Files.writeString(script, "<?php\n" + php);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (Context context = Context.newBuilder(PhpLanguage.ID).allowExperimentalOptions(true)
                .option("php.Parser", "java").arguments(PhpLanguage.ID, new String[] {script.toString()})
                .allowIO(IOAccess.ALL).allowNativeAccess(true).out(out).err(out).build()) {
            context.eval(Source.newBuilder(PhpLanguage.ID, script.toFile()).build());
        } catch (PolyglotException e) {
            if (!e.isExit()) {
                throw e;
            }
        }
        return out.toString(StandardCharsets.UTF_8);
    }

    private static final String ROUTING = """
            class B {
              public function withRouting(?Closure $using = null, array|string|null $web = null,
                  array|string|null $api = null, ?string $commands = null, string $apiPrefix = 'api',
                  ?callable $then = null): static {
                echo var_export($using, true), '|', var_export($web, true), '|', var_export($api, true), '|',
                  var_export($commands, true), '|', $apiPrefix, '|', $then === null ? 'null' : 'then', "\\n";
                return $this;
              }
            }
            """;

    @Test
    void skippedLeadingOptionalsKeepTheirDefaults() throws Exception {
        String out = run(ROUTING + "(new B)->withRouting(api: 'a.php', apiPrefix: 'x', commands: 'c.php',"
                + " then: fn() => 1);");
        assertEquals("NULL|NULL|'a.php'|'c.php'|x|then\n", out);
    }

    /** Laravel 13's shape: a static factory, the full signature, a chain, a closure in `then`. */
    @Test
    void laravelWithRoutingThroughAChain() throws Exception {
        String out = run("""
                namespace Lib;
                use Closure;
                class ApplicationBuilder {
                  public function withRouting(?Closure $using = null, array|string|null $web = null,
                      array|string|null $api = null, ?string $commands = null, ?string $channels = null,
                      ?string $pages = null, ?string $health = null, string $apiPrefix = 'api',
                      ?callable $then = null): static {
                    echo var_export($using, true), '|', var_export($web, true), '|', var_export($api, true), '|',
                      var_export($commands, true), '|', var_export($health, true), '|', $apiPrefix, '|',
                      $then === null ? 'null' : 'then', "\n";
                    return $this;
                  }
                }
                class Application {
                  public static function configure(?string $basePath = null) { return new ApplicationBuilder(); }
                }
                namespace App;
                use Lib\\Application;
                $b = Application::configure(basePath: '/x')
                  ->withRouting(
                    api: '/r/api.php',
                    apiPrefix: 'api',
                    commands: '/r/console.php',
                    then: function () { return 1; },
                  );
                echo get_class($b), "\n";
                """);
        assertEquals("NULL|NULL|'/r/api.php'|'/r/console.php'|NULL|api|then\nLib\\ApplicationBuilder\n", out);
    }

    /** The same site, called often enough to be compiled, and with a callee changing under it. */
    @Test
    void hotSiteKeepsBindingByName() throws Exception {
        String out = run(ROUTING + """
                class C extends B {
                  public function withRouting(?Closure $using = null, array|string|null $web = null,
                      array|string|null $api = null, ?string $commands = null, string $apiPrefix = 'api',
                      ?callable $then = null): static { return $this; }
                }
                ob_start();
                $n = 0;
                try {
                  for ($i = 0; $i < 3000; $i++) {
                    $o = $i % 7 === 0 ? new C : new B;
                    $o->withRouting(api: 'a', apiPrefix: 'x', commands: 'c', then: fn() => 1);
                    $n++;
                  }
                } catch (Throwable $e) { $all = ob_get_clean(); echo "i=$i ", $e->getMessage(), "\\n"; exit; }
                $all = ob_get_clean();
                echo $n, ' ', substr_count($all, "NULL|NULL|'a'|'c'|x|then\\n"), "\\n";
                """);
        assertEquals("3000 2571\n", out);
    }

    @Test
    void positionalThenNamed() throws Exception {
        String out = run(ROUTING + "(new B)->withRouting(null, web: 'w');");
        assertEquals("NULL|'w'|NULL|NULL|api|null\n", out);
    }

    @Test
    void functionDefaultsAndVariadic() throws Exception {
        String out = run("""
                function f($a, $b = 'B', $c = 'C', ...$rest) { echo "$a $b $c ", json_encode($rest), "\\n"; }
                f(1, c: 'x');
                f(a: 1, z: 2);
                try { f(1, a: 2); } catch (Error $e) { echo $e->getMessage(), "\\n"; }
                function g($a, $b = 2) { echo "$a $b\\n"; }
                try { g(1, c: 3); } catch (Error $e) { echo $e->getMessage(), "\\n"; }
                try { g(b: 3); } catch (Error $e) { echo get_class($e), ': ', $e->getMessage(), "\\n"; }
                """);
        assertEquals("""
                1 B x []
                1 B C {"z":2}
                Named parameter $a overwrites previous argument
                Unknown named parameter $c
                ArgumentCountError: g(): Argument #1 ($a) not passed
                """, out);
    }
}
