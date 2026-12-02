package pl.codeloom.php.builtins;

import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import pl.codeloom.php.PhpContext;
import pl.codeloom.php.core.IniCore;

/** parse_ini_string() and parse_ini_file() on Truffle PHP: the shared core's {@link IniCore}. */
final class IniParser {
    private IniParser() {
    }

    static final int NORMAL = IniCore.NORMAL;

    /** zend_parse_ini_string (filename null) or zend_parse_ini_file: the settings, or false after a warning. */
    @TruffleBoundary
    static Object parse(PhpContext context, byte[] text, boolean sections, long mode, String filename) {
        return IniCore.parse(TruffleCoreHost.of(context), text, sections, mode, filename);
    }
}
