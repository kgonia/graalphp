package pl.codeloom.php.builtins;

import pl.codeloom.php.PhpContext;
import pl.codeloom.php.core.CoreState;
import pl.codeloom.php.core.RecursionGuard;
import pl.codeloom.php.runtime.PhpArray;
import pl.codeloom.php.runtime.PhpThrowable;
import pl.codeloom.php.runtime.SourceLocation;
import pl.codeloom.php.runtime.Str;

/**
 * The built-ins' per-context state: the ini settings, error handling's, pattern caches and preg_last_error(),
 * json_last_error(), the mbstring substitute character. A context owns one; the built-in functions themselves are language-level.
 */
public final class BuiltinState {
    final Ini ini;
    final ErrorFunctions.State errors = new ErrorFunctions.State();
    /** The shared builtin core's state of this context (pl.codeloom.php.core): json, pcre, the recursion marks. */
    final CoreState core = new CoreState(value -> value instanceof PhpArray array && array.isFrozen());
    /** The recursion marks on the arrays and objects var_dump, print_r, var_export and json_encode are inside. */
    final RecursionGuard recursion = core.recursion;
    /** The core's view of this context, made on first use. */
    private TruffleCoreHost host;
    final WeakReferences.State weakReferences = new WeakReferences.State();
    /** PG(have_called_openlog): php_syslog opens the log once a request. */
    boolean calledOpenlog;
    /** The environment once putenv() changed it (null before: the process's). */
    java.util.Map<String, String> environment;
    /** The context's file system for the shared file and stream builtins (its Env's), made on first use. */
    private TruffleFileSystem files;
    /** The request's input as ext/filter keeps it (filter_input()). */
    final FilterFunctions.Input filterInput = new FilterFunctions.Input();
    /** The default filter that failed while the SAPI registered the request's variables, else 0: no script runs. */
    long startupFailure;
    /** ext/openssl's error queues and random source; a context is one request, so each request starts empty. */
    private OpenSslFunctions.State openssl;

    /** cgi: the SAPI, whose defaults php.ini starts from; ini: the php.Ini option's settings. */
    public BuiltinState(boolean cgi, java.util.Map<String, String> ini) {
        this.ini = new Ini(cgi, ini);
        // php frees a stream nothing refers to; here an unreachable stream's channel is closed by the JDK's cleaner,
        // and what is still open closes (releasing its flock()s) when the context is finalized
        core.files.trackWeakly();
    }

    /** This context's file system (its Env's TruffleFiles). */
    TruffleFileSystem files(PhpContext context) {
        TruffleFileSystem made = files;
        if (made == null) {
            made = new TruffleFileSystem(context.getEnv());
            files = made;
        }
        return made;
    }

    /** This context's PCRE2 engine (the shared core's, over the language's compiled patterns). */
    pl.codeloom.php.core.PcreCore pcre(PhpContext context) {
        return core.pcre(host(context), context.getLanguage().pcrePatterns(), PcreFunctions.PROBE);
    }

    /** This context's ext/openssl state, made on first use. */
    OpenSslFunctions.State openssl() {
        OpenSslFunctions.State made = openssl;
        if (made == null) {
            made = new OpenSslFunctions.State();
            openssl = made;
        }
        return made;
    }

    /** The shared core's state of this context. */
    public CoreState core() {
        return core;
    }

    /** This context's shared-core host. */
    TruffleCoreHost host(PhpContext context) {
        TruffleCoreHost made = host;
        if (made == null) {
            made = new TruffleCoreHost(context, core);
            host = made;
        }
        return made;
    }

    public Ini ini() {
        return ini;
    }

    public ErrorFunctions.State errors() {
        return errors;
    }

    /**
     * $_SERVER and $_ENV as the SAPI made them, kept for filter_input() (cgi: the CGI SAPI's); the $_SERVER to install,
     * its input variables through filter.default.
     */
    public PhpArray requestGlobals(PhpContext context, PhpArray server, PhpArray env, boolean cgi) {
        filterInput.globals(server, env, cgi);
        return FilterFunctions.registeredArray(context, server, filterInput::serverInput);
    }

    /**
     * The errors of the module startup php-cli would display before the script: the deprecation of filter.default
     * (UpdateDefaultFilter's, for a filter other than unsafe_raw).
     */
    public void startupErrors(PhpContext context, boolean cgi) {
        if (!cgi && ini.defaultFilter() != FilterFunctions.DEFAULT) {
            ErrorFunctions.raise(context, ErrorFunctions.E_DEPRECATED,
                    Str.of("The filter.default ini setting is deprecated"), SourceLocation.UNKNOWN);
        }
    }

    /** The exception that ends the request before the script runs (startupError), once. */
    public PhpThrowable takeStartupError() {
        long filter = startupFailure;
        startupFailure = 0;
        return filter == 0 ? null : FilterFunctions.startupError(filter);
    }

    /** Closes what the context left open. */
    public void close() {
        // ext/curl's handles go first, while the streams they write to are open (core.close() is idempotent)
        core.curl.close();
        core.close(); // the streams still open, then the native memory
    }
}
