package pl.codeloom.php.builtins;

import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.strings.TruffleString;
import pl.codeloom.php.PhpContext;
import pl.codeloom.php.core.PcreCore;
import pl.codeloom.php.runtime.Callables;
import pl.codeloom.php.runtime.Convert;
import pl.codeloom.php.runtime.NativeClock;
import pl.codeloom.php.runtime.PhpArray;
import pl.codeloom.php.runtime.PhpNull;
import pl.codeloom.php.runtime.PhpRef;
import pl.codeloom.php.runtime.Str;

/**
 * preg_* on Truffle PHP: zend_parse_parameters through Args, then the shared core's PCRE2 engine
 * ({@link PcreCore}, one per context, over the language's compiled patterns) does the work B1 shares.
 */
public final class PcreFunctions {
    private PcreFunctions() {
    }

    /** php.Debug's measurement hooks (PcreRecorder, NativeClock), or null when neither is on. */
    static final PcreCore.Probe PROBE = PcreRecorder.ENABLED || NativeClock.ENABLED ? new Probe() : null;

    private static final class Probe implements PcreCore.Probe {
        @Override
        public void match(Object regex, byte[] pattern, int options, boolean jit, byte[] subject, long start,
                          int matchOptions) {
            if (PcreRecorder.ENABLED) {
                PcreRecorder.match(regex, pattern, options, jit, subject, subject.length, start, matchOptions);
            }
        }

        @Override
        public boolean timed() {
            return NativeClock.ENABLED;
        }

        @Override
        public void matched(long nanos, long clockCost) {
            NativeClock.add(nanos, clockCost);
        }

        @Override
        public void compiled(long nanos) {
            NativeClock.addCompile(nanos);
        }
    }

    /** preg_replace_callback's targets: Callables' resolution, once per callback. */
    private static final class Callbacks implements PcreCore.Callbacks {
        private final PhpContext context;

        Callbacks(PhpContext context) {
            this.context = context;
        }

        @Override
        public Object resolve(Object callable) {
            return Callables.resolve(context, callable);
        }

        @Override
        public Object matched(Object target, Object groups) {
            return ((Callables.Target) target).call(groups);
        }
    }

    /** This context's engine: its pattern views and preg_last_error(). */
    private static PcreCore pcre(PhpContext context) {
        return context.builtinState().pcre(context);
    }

    /** Declares the preg_* functions; their state is the calling context's engine. */
    static void register(Registry r) {
        r.fn("preg_match", "001", (context, a) -> match(context, a, false));
        r.fn("preg_match_all", "001", (context, a) -> match(context, a, true));
        r.fn("preg_replace", "00001", (context, a) -> replace(context, a, "preg_replace", false));
        r.fn("preg_filter", "00001", (context, a) -> replace(context, a, "preg_filter", true));
        r.fn("preg_replace_callback", "00001", PcreFunctions::replaceCallback);
        r.fn("preg_replace_callback_array", "0001", PcreFunctions::replaceCallbackArray);
        r.fn("preg_split", PcreFunctions::split);
        r.fn("preg_quote", PcreFunctions::quote);
        r.fn("preg_grep", PcreFunctions::grep);
        r.fn("preg_last_error", (context, a) -> (long) pcre(context).lastError());
        r.fn("preg_last_error_msg", (context, a) -> Str.of(pcre(context).lastErrorMessage()));
    }

    static void registerDebug(Registry r) {
        r.fn("truffle_native_ns", a -> NativeClock.nanos());
        if (PcreRecorder.ENABLED) {
            r.fn("truffle_pcre_record", a -> {
                PcreRecorder.section(Str.java(Args.str(a, 0)));
                return PhpNull.NULL;
            });
        }
    }

    @TruffleBoundary
    private static Object match(PhpContext context, Object[] a, boolean global) {
        String function = global ? "preg_match_all" : "preg_match";
        TruffleString pattern = Args.string(context, a, 0, function, "pattern", false);
        byte[] subject = Str.readBytes(Args.string(context, a, 1, function, "subject", false));
        PhpRef matches = Args.has(a, 2) ? Args.ref(a, 2) : null;
        long flags = Args.has(a, 3) ? Args.integer(context, a, 3, function, "flags", "int") : 0;
        long offset = Args.has(a, 4) ? Args.integer(context, a, 4, function, "offset", "int") : 0;
        return pcre(context).match(pattern, subject, matches, flags, offset, global);
    }

    @TruffleBoundary
    private static Object replace(PhpContext context, Object[] a, String function, boolean filter) {
        Object pattern = Args.arrayOrString(context, a, 0, function, "pattern");
        Object replacement = Args.arrayOrString(context, a, 1, function, "replacement");
        Object subject = Args.arrayOrString(context, a, 2, function, "subject");
        long limit = Args.lng(a, 3, -1);
        PhpRef count = Args.has(a, 4) ? Args.ref(a, 4) : null;
        return pcre(context).replace(function, pattern, replacement, subject, limit, count, filter);
    }

    @TruffleBoundary
    private static Object replaceCallback(PhpContext context, Object[] a) {
        String function = "preg_replace_callback";
        Object pattern = Args.arrayOrString(context, a, 0, function, "pattern");
        // resolved once: every match calls the same target, whatever the callback calls in between
        Callables.Target target = Callables.parameter(context, Args.get(a, 1),
                new Callables.Parameter(function, 2, false));
        Object subject = Args.arrayOrString(context, a, 2, function, "subject");
        long limit = Args.lng(a, 3, -1);
        PhpRef count = Args.has(a, 4) ? Args.ref(a, 4) : null;
        long flags = Args.lng(a, 5, 0);
        return pcre(context).replaceCallback(pattern, new Callbacks(context), target, subject, limit, count, flags);
    }

    @TruffleBoundary
    private static Object replaceCallbackArray(PhpContext context, Object[] a) {
        String function = "preg_replace_callback_array";
        PhpArray patterns = Args.array(a, 0, function, "pattern");
        Object subject = Args.arrayOrString(context, a, 1, function, "subject");
        long limit = Args.has(a, 2) ? Args.integer(context, a, 2, function, "limit", "int") : -1;
        PhpRef count = Args.has(a, 3) ? Args.ref(a, 3) : null;
        long flags = Args.has(a, 4) ? Args.integer(context, a, 4, function, "flags", "int") : 0;
        return pcre(context).replaceCallbackArray(patterns, new Callbacks(context), subject, limit, count, flags);
    }

    @TruffleBoundary
    private static Object split(PhpContext context, Object[] a) {
        TruffleString pattern = Args.string(context, a, 0, "preg_split", "pattern", false);
        byte[] subject = Str.readBytes(Args.string(context, a, 1, "preg_split", "subject", false));
        return pcre(context).split(pattern, subject, Args.lng(a, 2, -1), Args.lng(a, 3, 0));
    }

    @TruffleBoundary
    private static Object quote(Object[] a) {
        Object delimiter = Args.get(a, 1);
        byte[] delim = delimiter == null || delimiter == PhpNull.NULL ? null : Str.readBytes(Convert.toStr(delimiter));
        return Str.of(PcreCore.quote(Str.readBytes(Args.str(a, 0)), delim));
    }

    @TruffleBoundary
    private static Object grep(PhpContext context, Object[] a) {
        TruffleString pattern = Args.string(context, a, 0, "preg_grep", "pattern", false);
        return pcre(context).grep(pattern, Args.array(a, 1, "preg_grep", "array"), Args.lng(a, 2, 0));
    }
}
