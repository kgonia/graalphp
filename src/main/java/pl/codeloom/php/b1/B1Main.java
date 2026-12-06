package pl.codeloom.php.b1;

import pl.codeloom.php.b1.runtime.B1RequestContext;
import java.nio.file.Path;

/**
 * Runs a PHP script on the B1 runtime: {@code B1Main script.php [logical-name [budget [repetitions [args...]]]]}.
 *
 * <p>System properties: {@code -Db1.extended=true} lowers at the B1 language level;
 * {@code -Db1.xml.backend=java|libxml2|auto|<name>} selects the XML backend (default {@code java}).
 */
public final class B1Main {
    public static void main(String[] args) throws Exception {
        if (args.length == 0 || "--help".equals(args[0]) || "-h".equals(args[0])) {
            System.err.println("usage: B1Main [-Db1.extended=true] [-Db1.xml.backend=java|libxml2|auto|<name>] "
                    + "script.php [logical-name [budget [repetitions [args...]]]]");
            System.exit(args.length == 0 ? 2 : 0);
        }
        try { run(args); }
        catch (pl.codeloom.php.ir.PhpCompileFatal fatal) {
            System.out.write(fatal.diagnostic().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            System.exit(255);
        }
    }
    /** A script run under a logical name ("/fixtures/x.php"): includes from its logical directory read the real one. */
    private static void mapLogical(B1RequestContext ctx, Path path, String logical) throws java.io.IOException {
        int slash = logical.lastIndexOf('/');
        if (!logical.equals(path.toString()) && slash > 0)
            ctx.mapScriptDirectory(logical.substring(0, slash), path.toRealPath().getParent().toString());
    }
    /** The script's own arguments ($argv after the script): B1Main's arguments after the repetitions. */
    private static java.util.List<String> scriptArgs(String[] args) {
        return args.length > 4 ? java.util.List.of(args).subList(4, args.length) : java.util.List.of();
    }
    private static void run(String[] args) throws Exception {
        int repetitions = args.length > 3 ? Integer.parseInt(args[3]) : 1;
        B1CodeCache cache = repetitions > 1 ? new B1CodeCache() : null;
        B1RequestContext ctx = new B1RequestContext(System.out);
        if (cache != null) ctx.shareCode(cache);
        Path path = Path.of(args[0]);
        // php-src on POSIX names the script with "/" separators (a Windows host's backslashes become slashes)
        String logical = args.length > 1 ? args[1] : path.toString().replace(java.io.File.separatorChar, '/');
        byte[] source = java.nio.file.Files.readAllBytes(path);
        int budget = args.length > 2 ? Integer.parseInt(args[2]) : 7500;
        // -Db1.extended=true: B1's language level (PhpIrLowerer.lowerB1File), as B1BatchMain --extended runs it
        B1Compiler.CompiledFile file;
        if (Boolean.getBoolean("b1.extended")) {
            ctx.markIncluded(path.toRealPath().toString());
            mapLogical(ctx, path, logical);
            ctx.setArgv(logical, scriptArgs(args));
            file = B1Compiler.compileB1(pl.codeloom.php.ir.PhpIrLowerer.lowerB1File(logical, source,
                    ignored -> false, ignored -> false), ctx, budget);
        } else {
            file = B1Compiler.compile(pl.codeloom.php.ir.PhpIrLowerer.lowerFile(logical, source), ctx, budget);
        }
        for (int i = 0; i < repetitions; i++) {
            if (repetitions >= 4 && i == repetitions * 3 / 4) {
                System.err.println("STEADY " + java.lang.management.ManagementFactory.getRuntimeMXBean().getUptime());
            }
            if (i > 0) {
                ctx = new B1RequestContext(System.out);
                if (cache != null) ctx.shareCode(cache);
                if (Boolean.getBoolean("b1.extended")) {
                    ctx.markIncluded(path.toRealPath().toString());
                    mapLogical(ctx, path, logical);
                    ctx.setArgv(logical, scriptArgs(args));
                }
                file.install(ctx);
            }
            ctx.runCliScript(file.entry());
            if (ctx.gcRootCount() != 0) throw new IllegalStateException("GC roots survived shutdown: " + ctx.gcRootCount());
        }
        if (repetitions > 1) for (var method : file.methods())
            System.err.printf("METHOD %s %s %s %d%n",method.function(),method.hiddenClass(),method.method(),method.bytes());
        System.err.printf("B1Lint: %d hidden classes (%d eval), 0 violations; live destructibles: %d; outline helpers: %d; max Code: %d%n",
                ctx.lintedClasses(), ctx.lintedClasses() - file.lintedClasses(), ctx.liveDestructibleCount(),
                ctx.outlineHelpers(), ctx.largestMethod());
        // php_execute_script: exit()'s status, or 255 after an uncaught exception or a fatal error
        int status = ctx.exitStatus();
        if (status != 0) {
            System.out.flush();
            System.exit(status);
        }
    }
}
