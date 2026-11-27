package pl.codeloom.php.b1;

import pl.codeloom.php.b1.runtime.B1RequestContext;
import pl.codeloom.php.b1.runtime.B1Thrown;
import pl.codeloom.php.ir.PhpCompileFatal;
import pl.codeloom.php.ir.PhpIrLowerer;
import pl.codeloom.php.parser.zend.ZendCompileError;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/** B1BatchMain phpt-root [--timeout=seconds] [--source-root=oracle-path] [--extended] [--jobs=N] [--no-precheck]
 * --all|directory|case.php|@case-list ...
 * Uses the extractor's manifest (excludes support files and SKIPIF scripts) and PHP's
 * oracle ledger. Each runnable case gets an isolated, forcibly terminable stock JVM, run from the case's directory
 * like tests/phpt/oracle.sh runs PHP.
 *
 * <p>--extended lowers at the B1 language level ({@link PhpIrLowerer#lowerB1File}, evals and includes at that level
 * too) and counts a construct the runtime declines ({@link B1RequestContext.Unsupported}) as unsupported; without it
 * cases lower with {@link PhpIrLowerer#lowerFile}. --jobs runs up to N cases at once; lines and summaries keep the
 * manifest order. A case whose lowering throws UnsupportedIr in this process is unsupported without a child JVM:
 * the child would lower the same bytes under the same name first and exit 77 before running anything. Every other
 * case (lowered, PhpCompileFatal, ZendCompileError, StackOverflowError) runs in its child; --no-precheck sends
 * every case there. */
public final class B1BatchMain {
    private static final int UNSUPPORTED = 77;
    private enum Outcome { pass, unsupported, diff, error, timeout }

    private record Plan(String label, List<String> names) {}

    /** This JVM's class path with every entry absolute, for children that run in their case's directory. */
    private static final String CLASS_PATH = absoluteClassPath();

    private static String absoluteClassPath() {
        List<String> entries = new ArrayList<>();
        // An empty entry is the working directory.
        for (String entry : System.getProperty("java.class.path").split(java.util.regex.Pattern.quote(File.pathSeparator),-1))
            entries.add(new File(entry).getAbsolutePath());
        return String.join(File.pathSeparator,entries);
    }

    public static void main(String[] args) throws Exception {
        if (args.length == 3 && args[0].equals("--worker")) { worker(Path.of(args[1]),args[2],false); return; }
        if (args.length == 4 && args[0].equals("--worker") && args[1].equals("--extended")) { worker(Path.of(args[2]),args[3],true); return; }
        if (args.length < 2) throw new IllegalArgumentException("Expected phpt root and case selectors");
        Path root = Path.of(args[0]);
        LinkedHashSet<String> selectors = new LinkedHashSet<>();
        int seconds = 10;
        int jobs = 1;
        boolean extended = false;
        boolean precheck = true;
        String sourceRoot = root.resolve("cases").toAbsolutePath().toString();
        for (String arg : Arrays.copyOfRange(args,1,args.length)) {
            if (arg.startsWith("--timeout=")) seconds = Integer.parseInt(arg.substring(10));
            else if (arg.startsWith("--source-root=")) sourceRoot = arg.substring(14);
            else if (arg.startsWith("--jobs=")) jobs = Integer.parseInt(arg.substring(7));
            else if (arg.equals("--extended")) extended = true;
            else if (arg.equals("--no-precheck")) precheck = false;
            else if (arg.startsWith("@")) selectors.addAll(Files.readAllLines(Path.of(arg.substring(1))));
            else selectors.add(arg);
        }
        if (seconds <= 0) throw new IllegalArgumentException("Timeout must be positive");
        if (jobs < 1) throw new IllegalArgumentException("--jobs must be at least 1");
        if (selectors.isEmpty()) throw new IllegalArgumentException("Expected case selectors");
        Map<String,String[]> ledger = new HashMap<>();
        for (String row : Files.readAllLines(root.resolve("expected/results.txt"))) {
            String[] fields = row.split("\t");
            ledger.put(fields[0],fields);
        }
        List<String> manifest = Files.readAllLines(root.resolve("cases/cases.txt"));
        // Plan every selector first, so a bad selector fails before anything runs and the pool sees all cases.
        Set<String> selected = new HashSet<>();
        List<Plan> plans = new ArrayList<>();
        for (String selector : selectors) {
            boolean all = selector.equals("--all");
            String prefix = all ? "all" : selector.replace('\\','/').replaceAll("/+$","");
            List<String> names = new ArrayList<>();
            boolean found = false;
            for (String name : manifest) {
                if (name.isEmpty() || !all && !name.equals(prefix) && !name.startsWith(prefix + "/")) continue;
                found = true;
                if (!selected.add(name)) continue;
                String[] row = ledger.get(name);
                if (row != null && row[1].equals("skip")) continue;
                names.add(name);
            }
            if (!found) throw new IllegalArgumentException("No extracted cases matching " + selector);
            plans.add(new Plan(prefix,names));
        }
        ExecutorService pool = Executors.newFixedThreadPool(jobs);
        try {
            List<List<Future<Outcome>>> results = new ArrayList<>();
            for (Plan plan : plans) {
                List<Future<Outcome>> futures = new ArrayList<>();
                for (String name : plan.names()) {
                    String[] row = ledger.get(name);
                    String logical = sourceRoot + "/" + name;
                    int timeout = seconds;
                    boolean b1 = extended, check = precheck;
                    futures.add(pool.submit(() -> row == null ? Outcome.error : row[1].equals("timeout") ? Outcome.timeout :
                            compare(root,name,logical,Integer.parseInt(row[2]),timeout,b1,check)));
                }
                results.add(futures);
            }
            EnumMap<Outcome,Integer> total = new EnumMap<>(Outcome.class);
            for (int p = 0; p < plans.size(); p++) {
                EnumMap<Outcome,Integer> counts = new EnumMap<>(Outcome.class);
                for (int i = 0; i < plans.get(p).names().size(); i++) {
                    Outcome result = await(results.get(p).get(i));
                    counts.merge(result,1,Integer::sum);
                    total.merge(result,1,Integer::sum);
                    System.out.println(result + "\t" + plans.get(p).names().get(i));
                }
                summary(plans.get(p).label(),counts);
            }
            summary("total",total);
        } finally { pool.shutdownNow(); }
    }
    private static Outcome await(Future<Outcome> result) throws Exception {
        try { return result.get(); }
        catch (ExecutionException failed) {
            if (failed.getCause() instanceof Exception cause) throw cause;
            throw failed;
        }
    }
    private static void summary(String label,EnumMap<Outcome,Integer> counts) {
        System.out.print(label);
        for (Outcome result : Outcome.values()) System.out.print(" " + result + "=" + counts.getOrDefault(result,0));
        System.out.println();
    }
    private static Outcome compare(Path root,String name,String logicalPath,int expectedExit,int seconds,boolean extended,
                                   boolean precheck) throws Exception {
        Path expected = root.resolve("expected").resolve(name + ".out");
        if (!Files.isRegularFile(expected)) return Outcome.error;
        Path source = root.resolve("cases").resolve(name).toAbsolutePath();
        if (precheck && declinedByLowering(source,logicalPath,extended)) return Outcome.unsupported;
        Path actual = Files.createTempFile("b1-phpt-", ".out");
        try {
            String java = ProcessHandle.current().info().command().orElseThrow();
            List<String> command = new ArrayList<>(List.of(java,"-Xmx192m","-cp",CLASS_PATH,
                    B1BatchMain.class.getName(),"--worker"));
            if (extended) command.add("--extended");
            command.add(source.toString());
            command.add(logicalPath);
            // tests/phpt/oracle.sh runs each case from its directory: relative paths start there.
            Process child = new ProcessBuilder(command).directory(source.getParent().toFile())
                    .redirectOutput(actual.toFile()).redirectError(ProcessBuilder.Redirect.INHERIT).start();
            try {
                if (!child.waitFor(seconds,TimeUnit.SECONDS)) return Outcome.timeout;
                int code = child.exitValue();
                if (code == UNSUPPORTED) return Outcome.unsupported;
                if (code != 0 && code != 255) return Outcome.error;
                return code == expectedExit && Files.mismatch(actual,expected) == -1 ? Outcome.pass : Outcome.diff;
            } finally {
                if (child.isAlive()) child.destroyForcibly().waitFor();
            }
        } finally { Files.deleteIfExists(actual); }
    }
    /** The worker's own lowering, run here: true only when it declines the case with UnsupportedIr, which the
     * worker would answer with exit 77 before running any PHP code. */
    private static boolean declinedByLowering(Path file,String logicalPath,boolean extended) {
        try {
            byte[] source = Files.readAllBytes(file);
            if (extended) PhpIrLowerer.lowerB1File(logicalPath,source,ignored -> false,ignored -> false);
            else PhpIrLowerer.lowerFile(logicalPath,source);
            return false;
        } catch (PhpIrLowerer.UnsupportedIr unsupported) { return true; }
        catch (IOException | RuntimeException | StackOverflowError childDecides) { return false; }
    }
    private static void worker(Path file,String logicalPath,boolean extended) throws IOException {
        try {
            // tests/phpt/oracle.sh uses display_errors=0. Keep program stdout binary clean.
            B1RequestContext ctx = new B1RequestContext(System.out,false);
            byte[] source = Files.readAllBytes(file);
            if (extended) {
                // PHP lists the main script among the included files (include_once/require_once of it are no-ops).
                ctx.markIncluded(file.toRealPath().toString());
                ctx.runScript(B1Compiler.compileB1(PhpIrLowerer.lowerB1File(logicalPath,source,ignored -> false,ignored -> false),ctx,7500).entry());
            } else ctx.runScript(B1Compiler.compile(PhpIrLowerer.lowerFile(logicalPath,source),ctx).entry());
        } catch (PhpIrLowerer.UnsupportedIr unsupported) { System.exit(UNSUPPORTED); }
        catch (B1RequestContext.Unsupported declined) {
            if (!extended) throw declined;
            System.exit(UNSUPPORTED);
        }
        catch (PhpCompileFatal | B1Thrown | ZendCompileError phpFatal) { System.exit(255); }
    }
}
