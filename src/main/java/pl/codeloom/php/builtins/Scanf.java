package pl.codeloom.php.builtins;

import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import pl.codeloom.php.core.ScanfCore;

/** sscanf() and fscanf(): Truffle PHP's arguments over the shared core's ScanfCore (php_sscanf_internal). */
final class Scanf {
    private Scanf() {
    }

    /**
     * Scans the string; the values go to the by-reference arguments from varStart on (the count of conversions is
     * returned, -1 if the string ended before the first), or, without them, into the returned array (null if the
     * string ended before the first).
     */
    @TruffleBoundary
    static Object scan(byte[] string, byte[] format, Object[] a, int varStart) {
        int numVars = Math.max(0, Args.count(a) - varStart);
        Object[] refs = new Object[numVars];
        for (int i = 0; i < numVars; i++) {
            refs[i] = Args.ref(a, varStart + i);
        }
        return ScanfCore.scan(TruffleCoreHost.AMBIENT, string, format, refs);
    }
}
