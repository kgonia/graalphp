package pl.codeloom.php.b1;

import pl.codeloom.php.b1.runtime.B1RequestContext;
import java.nio.file.Path;

public final class B1Main {
    public static void main(String[] args) throws Exception {
        try { run(args); }
        catch (pl.codeloom.php.ir.PhpCompileFatal fatal) {
            System.out.write(fatal.diagnostic().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            System.exit(255);
        }
    }
    private static void run(String[] args) throws Exception {
        int repetitions = args.length > 3 ? Integer.parseInt(args[3]) : 1;
        B1RequestContext ctx = new B1RequestContext(System.out);
        Path path = Path.of(args[0]);
        String logical = args.length > 1 ? args[1] : path.toString();
        byte[] source = java.nio.file.Files.readAllBytes(path);
        int budget = args.length > 2 ? Integer.parseInt(args[2]) : 7500;
        // -Db1.extended=true: B1's language level (PhpIrLowerer.lowerB1File), as B1BatchMain --extended runs it
        B1Compiler.CompiledFile file;
        if (Boolean.getBoolean("b1.extended")) {
            ctx.markIncluded(path.toRealPath().toString());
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
                file.install(ctx);
            }
            ctx.runScript(file.entry());
            if (ctx.gcRootCount() != 0) throw new IllegalStateException("GC roots survived shutdown: " + ctx.gcRootCount());
        }
        if (repetitions > 1) for (var method : file.methods())
            System.err.printf("METHOD %s %s %s %d%n",method.function(),method.hiddenClass(),method.method(),method.bytes());
        System.err.printf("B1Lint: %d hidden classes (%d eval), 0 violations; live destructibles: %d; outline helpers: %d; max Code: %d%n",
                ctx.lintedClasses(), ctx.lintedClasses() - file.lintedClasses(), ctx.liveDestructibleCount(),
                ctx.outlineHelpers(), ctx.largestMethod());
    }
}
