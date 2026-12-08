package pl.codeloom.php.b1;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import pl.codeloom.php.b1.runtime.B1BootstrapSnapshot;
import pl.codeloom.php.b1.runtime.B1Object;
import pl.codeloom.php.b1.runtime.B1RequestContext;
import pl.codeloom.php.b1.runtime.B1Snapshot;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.zip.GZIPOutputStream;

/**
 * An HTTP server for PHP on the B1 runtime, on the JDK's {@code com.sun.net.httpserver} alone.
 *
 * <p>{@code B1HttpMain [--host=127.0.0.1] [--port=8080] [--threads=4] [--docroot=dir] [--mode=fpm|worker]
 * [--worker-script=path] [--budget=7500] [--gzip=true|false] [--server-name=name] [--close-after=N]
 * [--request-timeout-ms=N] [-d name=value...]}
 *
 * <p>Every worker owns one {@link B1RequestContext} and its output buffer. The workers wait in a bounded queue: a
 * request takes an idle one, runs on it, and gives it back. All workers share one {@link B1CodeCache}, so a file
 * is lowered and linked once for the whole server.
 * <ul>
 * <li>{@code --mode=fpm} (default): php-fpm's process model with php -S's request semantics. Before each request
 * the worker's context is restored from a clean {@link B1Snapshot}. The request runs the script its URL names, or
 * the document root's {@code index.php} front controller, and ends with php_request_shutdown. Its shutdown
 * functions, destructors and output buffers run, and its data is freed. The SAPI is php -S's ({@code cli-server},
 * as {@code HttpMain}'s), so everything a script sees or sends follows sapi/cli/php_cli_server.c, not
 * sapi/fpm. That is php_sapi_name() and PHP_SAPI {@code cli-server}, the vpath routing (PATH_INFO, PHP_SELF and
 * the parent {@code index.php} fallback), and the protocol number 101. With 101, {@code header('Location: ...')}
 * answers 302 after a POST where php-fpm answers 303. This is the SAPI the server is checked against, byte for
 * byte, with php:8.5.13-cli's {@code php -S}.</li>
 * <li>{@code --mode=worker}: a persistent worker, as Octane on FrankenPHP runs one. Each worker runs
 * {@code --worker-script} once. The script returns a PHP callable, which is then called for every request. Between
 * requests the worker resets the superglobals, php://input, the output, the response headers and the response
 * code. The objects the script booted stay, with their connections. Java knows no framework here: the script
 * adapts one in a few lines.</li>
 * </ul>
 *
 * <p>The response is what php -S (sapi/cli/php_cli_server.c) sends, with these differences:
 * <ul>
 * <li>The status line's code is the one a {@code header('HTTP/...')} line left, else {@code http_response_code()}.
 * The reason phrase is the JDK's.</li>
 * <li>Header names travel as the JDK spells them. HTTP header names are case-insensitive.</li>
 * <li>Without a Content-Type header the response gets PHP's default ({@code Content-type: text/html;
 * charset=UTF-8}), unless it is a 304 when the script ends (as php -S).</li>
 * <li>{@code --gzip=true} compresses the body when the request accepts gzip and the script set no
 * Content-Encoding. The response then carries {@code Content-Encoding: gzip} and {@code Vary: Accept-Encoding}.</li>
 * </ul>
 *
 * <p>Routing is php -S's:
 * <ul>
 * <li>An existing {@code .php} file runs; in worker mode the callable takes it.</li>
 * <li>Another existing file is served as is.</li>
 * <li>A directory runs its {@code index.php}.</li>
 * <li>Anything else runs the document root's {@code index.php}.</li>
 * </ul>
 * Files are judged by their real path. A path that leads out of the document root (by {@code ..} or a link) is
 * refused with 403.
 *
 * <p>The php.ini is php.ini-production's error setting, {@code display_errors=0}. An uncaught fatal error then
 * answers 500 and is logged to stderr. {@code -d} changes the setting.
 *
 * <p>Like php -S this is a test and development server. It listens on the loopback interface unless told
 * otherwise. A request body is read up to post_max_size's default, 8 MB, and a larger one is refused with 413.
 * multipart/form-data (file uploads) is not implemented: such a POST is refused with 501, never run with an empty
 * $_POST. {@link #start} changes no JVM-wide setting: a limit on the time to receive a request is the JDK server's
 * {@code -Dsun.net.httpserver.maxReqTime=SECONDS} on the java command line (none by default). The java command's
 * {@link #main} turns the JDK server's TCP_NODELAY on ({@code sun.net.httpserver.nodelay}) unless the command line
 * sets it: the server writes a response's headers and a body over its 8 KB buffer separately, and without it Nagle's
 * algorithm holds the body until the client's delayed ACK of the headers, 40 ms on Linux, on every keep-alive request.
 *
 * <p>{@code --request-timeout-ms=N} (none by default) supervises each PHP request with {@link B1ServerConcurrency}: the
 * request runs on a request thread of its own, which is interrupted N ms after it started. As php-fpm's
 * request_terminate_timeout, a request past its deadline answers 500 and its worker's context is replaced. B1 runs PHP
 * code to its end (only blocking Java code reacts to the interrupt), so the answer and the replacement come once the
 * request's code has ended; the worker serves nothing else meanwhile. Without the option a request runs on the HTTP
 * thread that received it, as before. The concurrency backend ({@link B1ServerConcurrency#backendName}) is logged at
 * startup.
 *
 * <p>SIGINT, SIGTERM or {@code --close-after=N} stops the server. Stopping drains every worker and shuts its
 * context down. The exit status is 0 only when no request failed inside the server and every context ended with
 * 0 live destructibles, 0 GC roots and 0 open PDO connections.
 */
public final class B1HttpMain {
    /** Content types of the static files served (php -S's table, in part). */
    private static final Map<String, String> TYPES = Map.ofEntries(Map.entry("css", "text/css; charset=UTF-8"),
            Map.entry("js", "text/javascript; charset=UTF-8"), Map.entry("json", "application/json"),
            Map.entry("png", "image/png"), Map.entry("jpg", "image/jpeg"), Map.entry("jpeg", "image/jpeg"),
            Map.entry("gif", "image/gif"), Map.entry("svg", "image/svg+xml"), Map.entry("ico", "image/vnd.microsoft.icon"),
            Map.entry("woff", "font/woff"), Map.entry("woff2", "font/woff2"), Map.entry("txt", "text/plain; charset=UTF-8"),
            Map.entry("html", "text/html; charset=UTF-8"), Map.entry("htm", "text/html; charset=UTF-8"),
            Map.entry("xml", "application/xml"), Map.entry("webp", "image/webp"), Map.entry("map", "application/json"));
    /** post_max_size's default (8M): a larger body is refused with 413. */
    private static final int MAX_BODY = 8 * 1024 * 1024;
    /** The JDK server's TCP_NODELAY switch, which {@link #main} defaults to true. */
    static final String NODELAY = "sun.net.httpserver.nodelay";
    /** In worker mode, a request that leaves more possible cycle roots than this collects them before it ends (as
     * Octane's CollectGarbage listener does): a worker then keeps about one request of cyclic garbage. */
    static final int WORKER_GC_ROOTS = 1_000;
    private static final String USAGE = "usage: B1HttpMain [--host=127.0.0.1] [--port=8080] [--threads=4] [--docroot=dir] "
            + "[--mode=fpm|worker|freeze] [--worker-script=path] [--bootstrap-script=path] [--resume-script=path] "
            + "[--budget=7500] [--gzip=true|false] [--server-name=name] "
            + "[--close-after=N] [--request-timeout-ms=N] [-d name=value...]";

    /** How requests run: php-fpm's fresh request each time, one booted worker per context, or bootstrap-once freeze. */
    public enum Mode { FPM, WORKER, FREEZE }

    /** The server's settings. ini holds php.ini settings every request starts from; requestTimeout is null for none. */
    public record Config(String host, int port, int threads, Path docroot, Mode mode, Path workerScript,
                         Path bootstrapScript, Path resumeScript, int budget,
                         boolean gzip, String serverName, int closeAfter, Map<String, String> ini, Duration requestTimeout) {
        public Config {
            if (threads < 1) throw new IllegalArgumentException("--threads must be at least 1");
            if (mode == Mode.WORKER && workerScript == null) throw new IllegalArgumentException("--mode=worker needs --worker-script");
            if (mode == Mode.FREEZE && bootstrapScript == null) throw new IllegalArgumentException("--mode=freeze needs --bootstrap-script");
            if (requestTimeout != null && (requestTimeout.isNegative() || requestTimeout.isZero()))
                throw new IllegalArgumentException("--request-timeout-ms must be positive");
            ini = Map.copyOf(ini);
        }

        /** Settings without a request timeout. */
        public Config(String host, int port, int threads, Path docroot, Mode mode, Path workerScript, int budget,
                      boolean gzip, String serverName, int closeAfter, Map<String, String> ini) {
            this(host, port, threads, docroot, mode, workerScript, null, null, budget, gzip, serverName, closeAfter, ini, null);
        }

        /** Parses B1HttpMain's command line. */
        public static Config parse(String[] args) {
            String host = "127.0.0.1";
            int port = 8080;
            int threads = 4;
            String docroot = ".";
            Mode mode = Mode.FPM;
            String workerScript = null;
            String bootstrapScript = null;
            String resumeScript = null;
            int budget = 7500;
            boolean gzip = false;
            String serverName = null;
            int closeAfter = 0;
            Duration requestTimeout = null;
            // php.ini-production's error display; -d changes it
            Map<String, String> ini = new LinkedHashMap<>();
            ini.put("display_errors", "0");
            for (int i = 0; i < args.length; i++) {
                String arg = args[i];
                String value = arg.substring(arg.indexOf('=') + 1);
                if (arg.startsWith("--host=")) host = value;
                else if (arg.startsWith("--port=")) port = Integer.parseInt(value);
                else if (arg.startsWith("--threads=")) threads = Integer.parseInt(value);
                else if (arg.startsWith("--docroot=")) docroot = value;
                else if (arg.startsWith("--mode=")) mode = Mode.valueOf(value.toUpperCase(Locale.ROOT));
                else if (arg.startsWith("--worker-script=")) workerScript = value;
                else if (arg.startsWith("--bootstrap-script=")) bootstrapScript = value;
                else if (arg.startsWith("--resume-script=")) resumeScript = value;
                else if (arg.startsWith("--budget=")) budget = Integer.parseInt(value);
                else if (arg.startsWith("--gzip=")) gzip = Boolean.parseBoolean(value);
                else if (arg.startsWith("--server-name=")) serverName = value;
                else if (arg.startsWith("--close-after=")) closeAfter = Integer.parseInt(value);
                else if (arg.startsWith("--request-timeout-ms=")) {
                    long ms = Long.parseLong(value);
                    if (ms < 1) throw new IllegalArgumentException("--request-timeout-ms must be positive: " + value);
                    requestTimeout = Duration.ofMillis(ms);
                }
                else if (arg.equals("-d") && i + 1 < args.length) putIni(ini, args[++i]);
                else if (arg.startsWith("-d") && arg.length() > 2) putIni(ini, arg.substring(2));
                else throw new IllegalArgumentException("unknown argument " + arg);
            }
            try {
                return new Config(host, port, threads, Path.of(docroot).toRealPath(), mode,
                        workerScript == null ? null : Path.of(workerScript).toRealPath(),
                        bootstrapScript == null ? null : Path.of(bootstrapScript).toRealPath(),
                        resumeScript == null ? null : Path.of(resumeScript).toRealPath(),
                        budget, gzip, serverName, closeAfter, ini, requestTimeout);
            } catch (IOException ex) {
                throw new IllegalArgumentException("no such file: " + ex.getMessage(), ex);
            }
        }

        private static void putIni(Map<String, String> ini, String setting) {
            int eq = setting.indexOf('=');
            if (eq <= 0) throw new IllegalArgumentException("-d needs name=value: " + setting);
            ini.put(setting.substring(0, eq).trim(), setting.substring(eq + 1).trim());
        }
    }

    /** What stopping the server found: requests served, failures inside the server, requests past
     * --request-timeout-ms, and what the contexts left. */
    public record Summary(long requests, long serverErrors, int workers, int liveDestructibles, int gcRoots,
                          int openPdoConnections, int workerRestarts, long requestTimeouts) {
        public boolean clean() {
            return serverErrors == 0 && liveDestructibles == 0 && gcRoots == 0 && openPdoConnections == 0;
        }

        @Override public String toString() {
            return "requests=" + requests + " serverErrors=" + serverErrors + " workers=" + workers
                    + " workerRestarts=" + workerRestarts + " requestTimeouts=" + requestTimeouts
                    + " liveDestructibles=" + liveDestructibles + " gcRoots=" + gcRoots
                    + " openPdoConnections=" + openPdoConnections;
        }
    }

    /**
     * One worker: a context, the buffer its output goes to, and in worker mode the booted callable. Only the thread
     * that took it from the idle queue touches it.
     */
    private static final class Worker {
        final int id;
        final ByteArrayOutputStream out = new ByteArrayOutputStream(1 << 16);
        B1RequestContext ctx;
        /** The worker script's callable (worker mode), owned. */
        Object handler;
        /** The context can't serve another request: it is replaced before the next one. */
        boolean broken;

        Worker(int id) { this.id = id; }
    }

    /** A response ready to send. */
    private record Response(int status, List<String[]> headers, byte[] body) {
    }

    private final Config config;
    /** Emitted classes are not linted again here unless -Db1.lint=true (B1CodeCache.server). */
    private final B1CodeCache cache = B1CodeCache.server();
    /** Compiled PCRE2 patterns shared by every worker of this server; freed after all workers retire. */
    private final pl.codeloom.php.core.PcreCore.Patterns pcrePatterns = new pl.codeloom.php.core.PcreCore.Patterns();
    private final B1Snapshot snapshot;
    /** The immutable bootstrap snapshot shared by all workers in freeze mode; null otherwise. */
    private final B1BootstrapSnapshot bootstrapSnapshot;
    private final ArrayBlockingQueue<Worker> idle;
    private final List<Worker> workers = new ArrayList<>();
    private final HttpServer http;
    private final ExecutorService pool;
    /** The PHP requests' supervisor with --request-timeout-ms, else null. */
    private final B1ServerConcurrency supervisor;
    private final AtomicLong requests = new AtomicLong();
    private final AtomicLong requestIds = new AtomicLong();
    private final AtomicLong requestTimeouts = new AtomicLong();
    private final AtomicLong serverErrors = new AtomicLong();
    private final AtomicInteger restarts = new AtomicInteger();
    private final AtomicInteger liveDestructibles = new AtomicInteger();
    private final AtomicInteger gcRoots = new AtomicInteger();
    private final AtomicInteger openPdoConnections = new AtomicInteger();
    private final AtomicBoolean closing = new AtomicBoolean();
    private final CountDownLatch closed = new CountDownLatch(1);
    private volatile Summary summary;

    private B1HttpMain(Config config) throws IOException {
        this.config = config;
        this.snapshot = config.mode() == Mode.FPM ? seed(config) : null;
        B1BootstrapSnapshot bsnap = null;
        try {
            bsnap = config.mode() == Mode.FREEZE ? bootstrap(config, cache, pcrePatterns) : null;
        } catch (RuntimeException | Error ex) {
            pcrePatterns.close();
            throw ex;
        }
        this.bootstrapSnapshot = bsnap;
        this.idle = new ArrayBlockingQueue<>(config.threads());
        this.supervisor = config.requestTimeout() == null ? null : new B1ServerConcurrency(config.threads());
        HttpServer server = null;
        try {
            for (int i = 0; i < config.threads(); i++) {
                Worker worker = new Worker(i);
                workers.add(worker);
                start(worker);
                idle.add(worker);
            }
            server = HttpServer.create(new InetSocketAddress(config.host(), config.port()), 128);
        } catch (IOException | RuntimeException | Error ex) {
            // the workers started so far are shut down before the failure is the caller's
            for (Worker worker : workers) {
                try { retire(worker); } catch (RuntimeException | Error retiring) { ex.addSuppressed(retiring); }
            }
            pcrePatterns.close();
            if (supervisor != null) supervisor.close();
            throw ex;
        }
        http = server;
        AtomicInteger threadIds = new AtomicInteger();
        ThreadFactory threads = task -> {
            Thread thread = new Thread(task, "b1-http-" + threadIds.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        };
        pool = Executors.newFixedThreadPool(config.threads(), threads);
        http.setExecutor(pool);
        http.createContext("/", this::exchange);
        http.start();
    }

    /** Starts a server; {@link #close} stops it. Port 0 listens on a free port ({@link #port}). */
    public static B1HttpMain start(Config config) throws IOException {
        return new B1HttpMain(config);
    }

    /** The port the server listens on. */
    public int port() { return http.getAddress().getPort(); }

    public static void main(String[] args) throws Exception {
        if (args.length > 0 && (args[0].equals("--help") || args[0].equals("-h"))) {
            System.out.println(USAGE);
            return;
        }
        // read once, when the JDK server's ServerConfig first loads: before start() creates the server
        if (System.getProperty(NODELAY) == null) System.setProperty(NODELAY, "true");
        Config config;
        try { config = Config.parse(args); }
        catch (IllegalArgumentException ex) {
            System.err.println(ex.getMessage());
            System.err.println(USAGE);
            System.exit(2);
            return;
        }
        B1HttpMain server = start(config);
        Thread hook = new Thread(server::close, "b1-http-shutdown");
        Runtime.getRuntime().addShutdownHook(hook);
        System.err.println("B1HttpMain listening on " + config.host() + ":" + server.port() + " (" + config.threads()
                + " workers, mode " + config.mode().name().toLowerCase(Locale.ROOT) + "), docroot " + config.docroot()
                + ", concurrency " + B1ServerConcurrency.backendName()
                + (config.requestTimeout() == null ? "" : ", request timeout " + config.requestTimeout().toMillis() + " ms"));
        server.closed.await();
        Summary result = server.summary;
        try { Runtime.getRuntime().removeShutdownHook(hook); } catch (IllegalStateException alreadyStopping) { return; }
        System.exit(result != null && result.clean() ? 0 : 1);
    }

    /**
     * Stops the server: no new connections, every worker drained (in-flight requests finish) and its context shut
     * down, then the summary. Idempotent; a second caller waits for the first.
     */
    public Summary close() {
        if (!closing.compareAndSet(false, true)) {
            try { closed.await(); } catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
            return summary;
        }
        try {
            http.stop(0);
            List<Worker> drained = new ArrayList<>();
            while (drained.size() < workers.size()) {
                Worker worker = idle.poll(60, TimeUnit.SECONDS);
                if (worker == null) {
                    System.err.println("B1HttpMain: a worker did not finish its request within 60 s");
                    serverErrors.incrementAndGet();
                    break;
                }
                drained.add(worker);
            }
            for (Worker worker : drained) retire(worker);
            if (supervisor != null) supervisor.close();
            // a request still reading its body finds no worker left: interrupted, it answers 503 (php())
            pool.shutdownNow();
            if (!pool.awaitTermination(10, TimeUnit.SECONDS))
                System.err.println("B1HttpMain: a request thread did not stop within 10 s");
            else if (drained.size() == workers.size())
                pcrePatterns.close();
            summary = new Summary(requests.get(), serverErrors.get(), workers.size(), liveDestructibles.get(), gcRoots.get(),
                    openPdoConnections.get(), restarts.get(), requestTimeouts.get());
            System.err.println("B1HttpMain stopped: " + summary);
            return summary;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            summary = new Summary(requests.get(), serverErrors.get() + 1, workers.size(), liveDestructibles.get(),
                    gcRoots.get(), openPdoConnections.get(), restarts.get(), requestTimeouts.get());
            return summary;
        } finally {
            closed.countDown();
        }
    }

    // ------------------------------------------------------------------ workers

    /** The clean image every php-fpm style request starts from: no data, the server's php.ini settings. */
    private static B1Snapshot seed(Config config) {
        B1RequestContext seed = new B1RequestContext(OutputStream.nullOutputStream());
        config.ini().forEach(seed::setIni);
        B1Snapshot image = seed.freezePureData();
        seed.shutdown();
        return image;
    }

    /** Runs the bootstrap script once and captures the full value graph as an immutable snapshot. */
    private static B1BootstrapSnapshot bootstrap(Config config, B1CodeCache cache,
                                                  pl.codeloom.php.core.PcreCore.Patterns pcrePatterns) {
        long start = System.nanoTime();
        ByteArrayOutputStream bootstrapOutput = new ByteArrayOutputStream();
        B1RequestContext ctx = new B1RequestContext(bootstrapOutput);
        try {
            ctx.shareCode(cache);
            ctx.sharePcrePatterns(pcrePatterns);
            config.ini().forEach(ctx::setIni);
            Path script = config.bootstrapScript();
            ctx.beginCliRequest();
            ctx.setWorkingDirectory(php(config.docroot()));
            Object result = ctx.runRequest(() -> B1Compiler.runScript(ctx, script, config.budget()));
            B1Object.release(ctx, result);
            if (bootstrapOutput.size() > 0)
                System.err.println("B1HttpMain freeze: bootstrap output: " + bootstrapOutput.toString(StandardCharsets.UTF_8));
            if (ctx.endedUncaught() || ctx.exitStatus() != 0)
                throw new IllegalStateException("bootstrap script " + script + " failed"
                        + (ctx.endedUncaught() ? " (uncaught exception or fatal error)" : " (exit " + ctx.exitStatus() + ")"));
            B1BootstrapSnapshot snap = ctx.freezeBootstrap();
            long elapsed = System.nanoTime() - start;
            System.err.println("B1HttpMain freeze: bootstrap in " + String.format(Locale.ROOT, "%.1f", elapsed / 1e6) + " ms, " + snap);
            return snap;
        } finally {
            ctx.shutdown();
        }
    }

    /** A fresh context for the worker; in worker mode, booted by the worker script. */
    private void start(Worker worker) {
        worker.out.reset();
        B1RequestContext ctx = new B1RequestContext(worker.out);
        ctx.shareCode(cache);
        ctx.sharePcrePatterns(pcrePatterns);
        ctx.useHttpSapi();
        ctx.setErrorLog(message -> System.err.println(logPrefix(worker) + message));
        worker.ctx = ctx;
        worker.broken = false;
        if (config.mode() == Mode.FPM || config.mode() == Mode.FREEZE) return;
        config.ini().forEach(ctx::setIni);
        Path script = config.workerScript();
        String scriptPath = php(script);
        Map<String, String> server = new LinkedHashMap<>();
        server.put("DOCUMENT_ROOT", php(config.docroot()));
        server.put("SCRIPT_NAME", "/" + script.getFileName());
        server.put("SCRIPT_FILENAME", scriptPath);
        server.put("PHP_SELF", "/" + script.getFileName());
        ctx.beginHttpRequest(server, System.getenv(), new byte[0], php(script.getParent()));
        Object handler = ctx.runRequest(() -> B1Compiler.runScript(ctx, script, config.budget()));
        ctx.finishWorkerBoot();
        if (worker.out.size() > 0) {
            System.err.println("B1HttpMain worker " + worker.id + " boot output: "
                    + worker.out.toString(StandardCharsets.UTF_8));
        }
        if (handler == null || ctx.endedUncaught() || ctx.exitStatus() != 0) {
            B1Object.release(ctx, handler);
            retire(worker);
            throw new IllegalStateException("worker script " + script + " did not return a value"
                    + (ctx.endedUncaught() ? " (uncaught exception or fatal error)" : ctx.exitStatus() != 0 ? " (exit " + ctx.exitStatus() + ")" : ""));
        }
        worker.handler = handler;
    }

    /** "[worker N] ", with the request's id where the concurrency backend binds one (JDK 28). */
    private static String logPrefix(Worker worker) {
        String request = B1ServerConcurrency.currentRequestId();
        return request == null ? "[worker " + worker.id + "] " : "[worker " + worker.id + " " + request + "] ";
    }

    /** Shuts a worker's context down and records what it left. */
    private void retire(Worker worker) {
        B1RequestContext ctx = worker.ctx;
        if (ctx == null) return;
        worker.ctx = null;
        worker.out.reset();
        try {
            if (worker.handler != null) {
                Object handler = worker.handler;
                worker.handler = null;
                B1Object.release(ctx, handler);
            }
            ctx.shutdown();
        } catch (RuntimeException | Error ex) {
            serverErrors.incrementAndGet();
            System.err.println("B1HttpMain worker " + worker.id + ": shutdown failed: " + ex);
            ex.printStackTrace();
        }
        if (worker.out.size() > 0) {
            System.err.println("B1HttpMain worker " + worker.id + " shutdown output: " + worker.out.toString(StandardCharsets.UTF_8));
            worker.out.reset();
        }
        liveDestructibles.addAndGet(ctx.liveDestructibleCount());
        gcRoots.addAndGet(ctx.gcRootCount());
        openPdoConnections.addAndGet(ctx.openPdoConnectionCount());
    }

    /** Replaces a broken worker's context with a fresh one. */
    private void restart(Worker worker) {
        restarts.incrementAndGet();
        retire(worker);
        start(worker);
    }

    // ------------------------------------------------------------------ requests

    private void exchange(HttpExchange exchange) {
        try (exchange) {
            Response response;
            try {
                response = route(exchange);
            } catch (RuntimeException | Error | IOException ex) {
                // a failure inside the server (StackOverflowError too): counted, logged, and answered with 500
                serverErrors.incrementAndGet();
                System.err.println("B1HttpMain: " + exchange.getRequestMethod() + " " + exchange.getRequestURI() + " failed: " + ex);
                ex.printStackTrace();
                response = plain(500, "Internal Server Error");
            }
            send(exchange, response);
        } catch (IOException | RuntimeException ex) {
            // the client went away while the response was sent
            System.err.println("B1HttpMain: sending " + exchange.getRequestURI() + " failed: " + ex);
        } finally {
            long served = requests.incrementAndGet();
            if (config.closeAfter() > 0 && served >= config.closeAfter() && !closing.get()) {
                Thread stopper = new Thread(this::close, "b1-http-close");
                stopper.start();
            }
        }
    }

    /**
     * php -S's routing (php_cli_server_request_translate_vpath): the longest existing prefix of the decoded path
     * names the target and the rest is PATH_INFO. A directory stands for its index.php (or index.html), and one
     * without either is 404. A .php file runs; any other file is served as is.
     */
    private Response route(HttpExchange exchange) throws IOException {
        URI uri = exchange.getRequestURI();
        String path = uri.getPath() == null || uri.getPath().isEmpty() ? "/" : uri.getPath();
        if (path.indexOf(0) >= 0 || !path.startsWith("/")) return plain(400, "Bad Request");
        Path docroot = config.docroot();
        String prefix = path;
        String pathInfo = "";
        while (true) {
            Path target;
            try {
                Path relative = docroot.getFileSystem().getPath(prefix.isEmpty() ? "" : prefix.substring(1));
                // a name with a root ("a:b" is drive A: on Windows) is no file under the document root
                if (relative.getRoot() != null) throw new InvalidPathException(prefix, "a root in a URL path");
                target = docroot.resolve(relative).normalize();
                if (!target.startsWith(docroot)) return plain(403, "Forbidden");
                if (Files.exists(target)) target = target.toRealPath();
            } catch (InvalidPathException ex) {
                // a name this file system can't hold (':' or '*' on Windows) names no file: php -S strips it into
                // PATH_INFO like any missing one. Unchecked for ".." (normalize() didn't run), such a path is refused.
                if (dotDotSegment(prefix)) return plain(403, "Forbidden");
                target = null;
            }
            if (target != null) {
                if (!target.startsWith(docroot)) return plain(403, "Forbidden");
                if (Files.isDirectory(target)) {
                    String base = prefix.endsWith("/") ? prefix : prefix + "/";
                    for (String index : List.of("index.php", "index.html")) {
                        Path file = target.resolve(index);
                        if (!Files.isRegularFile(file)) continue;
                        // the index file is judged by its real path too: a link out of the document root is refused
                        Path real = file.toRealPath();
                        if (!real.startsWith(docroot)) return plain(403, "Forbidden");
                        return serve(exchange, real, base + index, pathInfo);
                    }
                    return plain(404, "Not Found");
                }
                if (Files.isRegularFile(target)) return serve(exchange, target, prefix, pathInfo);
            }
            if (prefix.isEmpty()) return plain(404, "Not Found");
            int slash = prefix.lastIndexOf('/');
            pathInfo = prefix.substring(slash) + pathInfo;
            prefix = prefix.substring(0, slash);
        }
    }

    /** Whether a URL path has a ".." segment ('/' or '\' separated). */
    private static boolean dotDotSegment(String path) {
        for (String segment : path.split("[/\\\\]", -1)) if (segment.equals("..")) return true;
        return false;
    }

    /** A routed file: a .php script runs (on the worker's callable in worker mode); another file is sent as is. */
    private Response serve(HttpExchange exchange, Path file, String scriptName, String pathInfo) throws IOException {
        String name = file.getFileName().toString();
        int dot = name.lastIndexOf('.');
        String extension = dot < 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
        if (extension.equals("php")) return php(exchange, file, scriptName, pathInfo);
        String[] type = {"Content-Type", TYPES.getOrDefault(extension, "application/octet-stream")};
        // HEAD: php -S sends the file's Content-Length, and no body (send() keeps the header)
        if (exchange.getRequestMethod().equals("HEAD"))
            return new Response(200, List.of(type, new String[] {"Content-Length", Long.toString(Files.size(file))}), new byte[0]);
        return new Response(200, List.<String[]>of(type), Files.readAllBytes(file));
    }

    /** Runs a PHP request on an idle worker. */
    private Response php(HttpExchange exchange, Path script, String scriptName, String pathInfo) throws IOException {
        byte[] body = exchange.getRequestBody().readNBytes(MAX_BODY + 1);
        if (body.length > MAX_BODY) return plain(413, "Request Entity Too Large");
        String contentType = exchange.getRequestHeaders().getFirst("Content-Type");
        if (contentType != null && exchange.getRequestMethod().equals("POST")
                && contentType.toLowerCase(Locale.ROOT).startsWith("multipart/form-data")) {
            return plain(501, "multipart/form-data uploads are not implemented by B1HttpMain");
        }
        Map<String, String> server = serverVariables(exchange, script, scriptName, pathInfo, body.length);
        Worker worker;
        if (closing.get()) return plain(503, "Service Unavailable");
        try { worker = idle.take(); }
        catch (InterruptedException ex) {
            // close() has taken every worker and stops the request threads
            Thread.currentThread().interrupt();
            return plain(503, "Service Unavailable");
        }
        if (closing.get()) {
            // close() drains the workers: this one goes back to it unused
            idle.add(worker);
            return plain(503, "Service Unavailable");
        }
        try {
            if (worker.broken || worker.ctx == null) restart(worker);
            if (supervisor != null) return supervised(worker, script, server, body);
            return switch (config.mode()) {
                case FPM -> fpm(worker, script, server, body);
                case WORKER -> worker(worker, server, body);
                case FREEZE -> freeze(worker, script, server, body);
            };
        } catch (RuntimeException | Error ex) {
            // the context may be anywhere in its code (a StackOverflowError too): it is replaced before the next request,
            // and its session's file lock is let go now, so no other worker waits for it meanwhile
            worker.broken = true;
            release(worker);
            throw ex;
        } finally {
            idle.add(worker);
        }
    }

    /**
     * A request under --request-timeout-ms: it runs on a request thread of the supervisor, which interrupts it at the
     * deadline and returns once it has ended. A request past its deadline answers 500 and its worker is replaced
     * before the next request (php-fpm's request_terminate_timeout); a failure inside it is the server's, as unsupervised.
     */
    private Response supervised(Worker worker, Path script, Map<String, String> server, byte[] body) {
        String request = "request-" + requestIds.incrementAndGet();
        try {
            return supervisor.call(request, config.requestTimeout(), () -> switch (config.mode()) {
                case FPM -> fpm(worker, script, server, body);
                case WORKER -> worker(worker, server, body);
                case FREEZE -> freeze(worker, script, server, body);
            });
        } catch (TimeoutException ex) {
            requestTimeouts.incrementAndGet();
            worker.broken = true;
            release(worker);
            System.err.println("B1HttpMain worker " + worker.id + ": " + server.get("REQUEST_METHOD") + " " + server.get("REQUEST_URI")
                    + " exceeded --request-timeout-ms=" + config.requestTimeout().toMillis() + "; the worker is replaced");
            return plain(500, "Internal Server Error");
        } catch (ExecutionException ex) {
            Throwable cause = ex.getCause();
            if (cause instanceof RuntimeException failure) throw failure;
            if (cause instanceof Error failure) throw failure;
            throw new IllegalStateException(cause);
        } catch (InterruptedException ex) {
            // close() stops the request threads: the request ended (structured), its worker is replaced
            Thread.currentThread().interrupt();
            worker.broken = true;
            release(worker);
            return plain(503, "Service Unavailable");
        }
    }

    /** A broken worker's open session file and lock, let go before the worker is back in the idle queue. */
    private static void release(Worker worker) {
        B1RequestContext ctx = worker.ctx;
        if (ctx != null) ctx.releaseSession();
    }

    /** One php-fpm style request: the clean image, the script, php_request_shutdown. */
    private Response fpm(Worker worker, Path script, Map<String, String> server, byte[] body) {
        B1RequestContext ctx = worker.ctx;
        worker.out.reset();
        ctx.restoreFrom(snapshot);
        ctx.beginHttpRequest(server, System.getenv(), body, php(script.getParent()));
        Object result = ctx.runRequest(() -> B1Compiler.runScript(ctx, script, config.budget()));
        try { B1Object.release(ctx, result); }
        finally { ctx.finishRequest(); }
        Response response = response(ctx, worker.out);
        logFatal(ctx, server);
        int live = ctx.liveDestructibleCount(), roots = ctx.gcRootCount(), pdo = ctx.openPdoConnectionCount();
        if (live != 0 || roots != 0 || pdo != 0) {
            serverErrors.incrementAndGet();
            System.err.println("B1HttpMain worker " + worker.id + ": request " + server.get("REQUEST_URI") + " left "
                    + live + " live destructibles, " + roots + " GC roots, " + pdo + " open PDO connections"
                    + (roots > 0 ? " " + ctx.describeGcRoots(8) : ""));
            worker.broken = true;
        }
        return response;
    }

    /** One freeze-mode request: restore the bootstrap snapshot, then run the resume script (or the routed script). */
    private Response freeze(Worker worker, Path script, Map<String, String> server, byte[] body) {
        B1RequestContext ctx = worker.ctx;
        worker.out.reset();
        ctx.restoreBootstrap(bootstrapSnapshot);
        ctx.beginHttpRequest(server, System.getenv(), body, php(script.getParent()));
        Path target = config.resumeScript() != null ? config.resumeScript() : script;
        Object result = ctx.runRequest(() -> B1Compiler.runScript(ctx, target, config.budget()));
        try { B1Object.release(ctx, result); }
        finally { ctx.finishRequest(); }
        Response response = response(ctx, worker.out);
        logFatal(ctx, server);
        int live = ctx.liveDestructibleCount(), roots = ctx.gcRootCount(), pdo = ctx.openPdoConnectionCount();
        if (live != 0 || roots != 0 || pdo != 0) {
            serverErrors.incrementAndGet();
            System.err.println("B1HttpMain worker " + worker.id + ": freeze request " + server.get("REQUEST_URI") + " left "
                    + live + " live destructibles, " + roots + " GC roots, " + pdo + " open PDO connections"
                    + (roots > 0 ? " " + ctx.describeGcRoots(8) : ""));
            worker.broken = true;
        }
        return response;
    }

    /** One request on a booted worker: the callable runs with the request's superglobals. */
    private Response worker(Worker worker, Map<String, String> server, byte[] body) {
        B1RequestContext ctx = worker.ctx;
        worker.out.reset();
        ctx.beginHttpRequest(server, System.getenv(), body, null);
        Object handler = worker.handler;
        Object result = ctx.runRequest(() -> ctx.callHost(handler));
        try {
            B1Object.release(ctx, result);
            // the request's cycles go now, inside it (their destructors' output is its output, their throw its fatal),
            // rather than ~10,000 roots later
            if (ctx.gcRootCount() > WORKER_GC_ROOTS && !ctx.endedUncaught() && ctx.exitStatus() == 0)
                ctx.runRequest(() -> { ctx.collectCycles(); return null; });
        }
        finally { ctx.finishWorkerRequest(); }
        Response response = response(ctx, worker.out);
        logFatal(ctx, server);
        // exit() or an uncaught exception ends the worker script: it boots again, as FrankenPHP restarts it
        if (ctx.endedUncaught() || ctx.exitStatus() != 0) worker.broken = true;
        return response;
    }

    /** log_errors to stderr, in short: which request ended with an uncaught exception or a fatal error. */
    private static void logFatal(B1RequestContext ctx, Map<String, String> server) {
        if (!ctx.endedUncaught()) return;
        System.err.println("PHP Fatal error: uncaught exception or fatal error in " + server.get("REQUEST_METHOD") + " "
                + server.get("REQUEST_URI"));
    }

    /** The SAPI's response: its status, its header lines, the output. */
    private static Response response(B1RequestContext ctx, ByteArrayOutputStream out) {
        List<String[]> headers = new ArrayList<>();
        for (byte[] line : ctx.responseHeaderLines()) {
            String text = new String(line, StandardCharsets.ISO_8859_1);
            int colon = text.indexOf(':');
            if (colon <= 0) {
                System.err.println("B1HttpMain: header line without a name not sent: " + text);
                continue;
            }
            headers.add(new String[] {text.substring(0, colon), text.substring(colon + 1).strip()});
        }
        return new Response(ctx.responseStatus(), headers, out.toByteArray());
    }

    /** The CGI variables of a request, as php -S registers them ($_SERVER beside the environment). */
    private Map<String, String> serverVariables(HttpExchange exchange, Path script, String scriptName, String pathInfo,
                                                int length) {
        Map<String, String> server = new LinkedHashMap<>();
        URI uri = exchange.getRequestURI();
        String hostHeader = exchange.getRequestHeaders().getFirst("Host");
        String hostName = hostHeader == null ? config.host() : hostHeader.replaceFirst(":\\d+$", "");
        String rawQuery = uri.getRawQuery();
        server.put("DOCUMENT_ROOT", php(config.docroot()));
        server.put("REMOTE_ADDR", exchange.getRemoteAddress().getAddress().getHostAddress());
        server.put("REMOTE_PORT", Integer.toString(exchange.getRemoteAddress().getPort()));
        server.put("SERVER_SOFTWARE", "B1HttpMain");
        server.put("SERVER_PROTOCOL", exchange.getProtocol());
        server.put("SERVER_NAME", config.serverName() != null ? config.serverName() : hostName);
        server.put("SERVER_PORT", Integer.toString(port()));
        server.put("REQUEST_URI", uri.getRawPath() + (rawQuery == null ? "" : "?" + rawQuery));
        server.put("REQUEST_METHOD", exchange.getRequestMethod());
        server.put("SCRIPT_NAME", scriptName);
        server.put("SCRIPT_FILENAME", php(script));
        if (!pathInfo.isEmpty()) server.put("PATH_INFO", pathInfo);
        server.put("PHP_SELF", scriptName + pathInfo);
        if (rawQuery != null) server.put("QUERY_STRING", rawQuery);
        // the request's headers as HTTP_* (sorted: the JDK keeps no order), Content-Type and -Length also as CGI's
        TreeMap<String, String> headers = new TreeMap<>();
        for (Map.Entry<String, List<String>> header : exchange.getRequestHeaders().entrySet()) {
            String name = header.getKey().toUpperCase(Locale.ROOT).replace('-', '_');
            // a Proxy header would become HTTP_PROXY, which HTTP clients take as their proxy (httpoxy)
            if (name.equals("PROXY")) continue;
            headers.put(name, String.join(name.equals("COOKIE") ? "; " : ", ", header.getValue()));
        }
        String contentType = headers.get("CONTENT_TYPE");
        if (contentType != null) server.put("CONTENT_TYPE", contentType);
        if (headers.containsKey("CONTENT_LENGTH") || length > 0) server.put("CONTENT_LENGTH", Integer.toString(length));
        headers.forEach((name, value) -> server.put("HTTP_" + name, value));
        return server;
    }

    /** A host path as B1's PHP reports it ("/" separators). */
    private static String php(Path path) {
        return path.toString().replace(java.io.File.separatorChar, '/');
    }

    private static Response plain(int status, String text) {
        return new Response(status, List.<String[]>of(new String[] {"Content-Type", "text/plain; charset=UTF-8"}),
                text.getBytes(StandardCharsets.UTF_8));
    }

    private void send(HttpExchange exchange, Response response) throws IOException {
        Headers headers = exchange.getResponseHeaders();
        boolean encoded = false;
        boolean head = exchange.getRequestMethod().equals("HEAD");
        for (String[] header : response.headers()) {
            if (header[0].equalsIgnoreCase("Content-Encoding")) encoded = true;
            // the JDK sends its own Content-Length (but none for HEAD: the response's own goes, as php -S sends it),
            // Transfer-Encoding and Date
            if (header[0].equalsIgnoreCase("Content-Length") && !head || header[0].equalsIgnoreCase("Transfer-Encoding"))
                continue;
            try { headers.add(header[0], header[1]); }
            catch (IllegalArgumentException ex) {
                System.err.println("B1HttpMain: header not sent (" + ex.getMessage() + "): " + header[0]);
            }
        }
        int status = response.status();
        if (status < 100 || status > 999) {
            System.err.println("B1HttpMain: status " + status + " is not an HTTP status; answering 500");
            status = 500;
        }
        byte[] body = response.body();
        boolean noBody = head || status == 204 || status == 304 || status < 200;
        if (!noBody && config.gzip() && !encoded && body.length > 0 && acceptsGzip(exchange)) {
            ByteArrayOutputStream zipped = new ByteArrayOutputStream(body.length / 4 + 64);
            try (GZIPOutputStream gzip = new GZIPOutputStream(zipped)) {
                gzip.write(body);
            }
            body = zipped.toByteArray();
            headers.add("Content-Encoding", "gzip");
            headers.add("Vary", "Accept-Encoding");
        }
        if (noBody || body.length == 0) {
            exchange.sendResponseHeaders(status, -1);
            return;
        }
        exchange.sendResponseHeaders(status, body.length);
        try (OutputStream stream = exchange.getResponseBody()) {
            stream.write(body);
        }
    }

    /** Whether the request accepts gzip (its Accept-Encoding headers). */
    private static boolean acceptsGzip(HttpExchange exchange) {
        return acceptsGzip(exchange.getRequestHeaders().get("Accept-Encoding"));
    }

    /**
     * RFC 9110 §12.5.3 over Accept-Encoding values: gzip's own qvalue decides when gzip is named (gzip;q=0 refuses
     * it even beside *), else the * wildcard's; neither accepts nothing. The q parameter's name is case-insensitive
     * and may have whitespace around its '='; a malformed qvalue counts as 0. Package-private for the tests.
     */
    static boolean acceptsGzip(List<String> values) {
        if (values == null) return false;
        double gzipQ = -1, starQ = -1;
        for (String value : values) {
            for (String coding : value.split(",")) {
                String[] parts = coding.split(";");
                String name = parts[0].trim().toLowerCase(Locale.ROOT);
                boolean gzip = name.equals("gzip") || name.equals("x-gzip");
                if (!gzip && !name.equals("*")) continue;
                double q = 1;
                for (int i = 1; i < parts.length; i++) {
                    String parameter = parts[i];
                    int eq = parameter.indexOf('=');
                    if (eq < 0 || !parameter.substring(0, eq).trim().equalsIgnoreCase("q")) continue;
                    q = qvalue(parameter.substring(eq + 1).trim());
                }
                if (gzip) gzipQ = Math.max(gzipQ, q);
                else starQ = Math.max(starQ, q);
            }
        }
        return gzipQ >= 0 ? gzipQ > 0 : starQ > 0;
    }

    /** A qvalue: "0" to "1" with up to three decimals; anything else is 0 (not acceptable). */
    private static double qvalue(String text) {
        if (!text.matches("0(\\.\\d{0,3})?|1(\\.0{0,3})?")) return 0;
        return Double.parseDouble(text);
    }
}
