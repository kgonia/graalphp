package pl.codeloom.php.builtins;

import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.strings.TruffleString;
import pl.codeloom.php.PhpContext;
import pl.codeloom.php.core.CoreArgs;
import pl.codeloom.php.core.PackCore;
import pl.codeloom.php.runtime.PhpNull;
import pl.codeloom.php.runtime.Str;

/** pack() and unpack(): Truffle PHP's parameters over the shared core's PackCore (ext/standard/pack.c). */
final class Pack {
    private Pack() {
    }

    /** pack(string $format, mixed ...$values). */
    @TruffleBoundary
    static TruffleString pack(PhpContext context, Object[] a) {
        Args.arity(a, "pack", 1, Integer.MAX_VALUE);
        TruffleCoreHost host = TruffleCoreHost.of(context);
        byte[] format = CoreArgs.string(host, Args.get(a, 0, PhpNull.NULL), "pack", 1, "format");
        Object[] values = new Object[Args.count(a) - 1];
        for (int i = 0; i < values.length; i++) {
            values[i] = Args.get(a, i + 1);
        }
        return Str.of(PackCore.pack(host, format, values));
    }

    /** unpack(string $format, string $string, int $offset = 0). */
    @TruffleBoundary
    static Object unpack(PhpContext context, Object[] a) {
        Args.arity(a, "unpack", 2, 3);
        TruffleCoreHost host = TruffleCoreHost.of(context);
        byte[] format = CoreArgs.string(host, Args.get(a, 0, PhpNull.NULL), "unpack", 1, "format");
        byte[] data = CoreArgs.string(host, Args.get(a, 1, PhpNull.NULL), "unpack", 2, "string");
        long offset = Args.has(a, 2) ? CoreArgs.integer(host, Args.get(a, 2), "unpack", 3, "offset") : 0;
        return PackCore.unpack(host, format, data, offset);
    }
}
