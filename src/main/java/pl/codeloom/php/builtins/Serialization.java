package pl.codeloom.php.builtins;

import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.strings.TruffleString;
import pl.codeloom.php.PhpContext;
import pl.codeloom.php.core.SerializeCore;
import pl.codeloom.php.runtime.PhpArray;
import pl.codeloom.php.runtime.Str;

/** serialize() and unserialize() on Truffle PHP: the shared core's {@link SerializeCore}, B1's too. */
final class Serialization {
    private Serialization() {
    }

    @TruffleBoundary
    static TruffleString serialize(PhpContext context, Object value) {
        return (TruffleString) SerializeCore.serialize(TruffleCoreHost.of(context), value);
    }

    /** options is the options array, or null. */
    @TruffleBoundary
    static Object unserialize(PhpContext context, TruffleString input, PhpArray options) {
        return SerializeCore.unserialize(TruffleCoreHost.of(context), Str.readBytes(input), options);
    }

    /** zend_gcvt(value, precision, '.', 'E') as serialize() writes floats ({@link SerializeCore#gcvt}). */
    static String gcvt(double d, int precision) {
        return SerializeCore.gcvt(d, precision);
    }
}
