package pl.codeloom.php.builtins;

import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.strings.TruffleString;
import pl.codeloom.php.PhpContext;
import pl.codeloom.php.core.SprintfCore;
import pl.codeloom.php.runtime.PhpArray;
import pl.codeloom.php.runtime.Str;

/**
 * sprintf()-family argument parsing on Truffle PHP; the formatting is the shared core's {@link SprintfCore} (a port
 * of php-src's php_formatted_print), as B1's.
 */
final class Sprintf {
    private Sprintf() {
    }

    /** Formats with the format at argument formatIndex and the following arguments (sprintf, printf). */
    @TruffleBoundary
    static TruffleString format(Object[] a, int formatIndex, String function) {
        if (Args.count(a) <= formatIndex) {
            Args.arity(a, function, formatIndex + 1, Integer.MAX_VALUE);
        }
        TruffleString format = Args.string(pl.codeloom.php.PhpContext.get(null), a, formatIndex, function, "format",
                false);
        Object[] values = new Object[Math.max(0, Args.count(a) - formatIndex - 1)];
        for (int i = 0; i < values.length; i++) {
            values[i] = Args.get(a, formatIndex + 1 + i);
        }
        return Str.of(SprintfCore.format(TruffleCoreHost.AMBIENT, Str.readBytes(format), values, formatIndex + 1));
    }

    /** vsprintf, vprintf and vfprintf: the format at argument formatIndex, the values in the array after it. */
    @TruffleBoundary
    static TruffleString formatArray(PhpContext context, Object[] a, int formatIndex, String function) {
        Args.arity(a, function, formatIndex + 2, formatIndex + 2);
        TruffleString format = Args.string(context, a, formatIndex, function, "format", false);
        if (!(Args.get(a, formatIndex + 1) instanceof PhpArray args)) {
            throw Args.typeError(function, formatIndex + 2, "values", "array", Args.get(a, formatIndex + 1));
        }
        Object[] values = new Object[args.size()];
        int i = 0;
        for (int p = args.firstPosition(); p >= 0; p = args.nextPosition(p)) {
            values[i++] = args.valueAt(p);
        }
        return Str.of(SprintfCore.format(TruffleCoreHost.of(context), Str.readBytes(format), values, -1));
    }
}
