package pl.codeloom.php.builtins;

import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.strings.TruffleString;
import pl.codeloom.php.core.HtmlCore;
import pl.codeloom.php.runtime.PhpArray;
import pl.codeloom.php.runtime.Str;

/**
 * htmlspecialchars, htmlentities, their decoders and get_html_translation_table on Truffle PHP: the shared core's
 * {@link HtmlCore} (a port of ext/standard/html.c, B1's too) over the strings' bytes.
 */
final class Html {
    /** ENT_QUOTES | ENT_SUBSTITUTE | ENT_HTML401, the functions' default flags. */
    static final long DEFAULT_FLAGS = HtmlCore.DEFAULT_FLAGS;

    private Html() {
    }

    private static byte[] bytes(TruffleString hint) {
        return hint == null ? null : Str.readBytes(hint);
    }

    /** main.c's escape_html for a displayed error: ENT_COMPAT, retried substituting invalid bytes if it fails. */
    static TruffleString escapeForError(TruffleString message) {
        TruffleString escaped = escape(message, false, HtmlCore.ENT_HTML_QUOTE_DOUBLE, null, true);
        return Str.length(escaped) > 0 ? escaped
                : escape(message, false, HtmlCore.ENT_HTML_QUOTE_DOUBLE | HtmlCore.ENT_HTML_SUBSTITUTE_ERRORS, null,
                true);
    }

    /** htmlspecialchars (all false) and htmlentities (all true): php_escape_html_entities_ex. */
    @TruffleBoundary
    static TruffleString escape(TruffleString text, boolean all, long longFlags, TruffleString charsetHint,
                                boolean doubleEncode) {
        byte[] old = Str.readBytes(text);
        byte[] escaped = HtmlCore.escape(old, all, longFlags, bytes(charsetHint), doubleEncode);
        return escaped == old ? text : escaped.length == 0 ? Str.EMPTY : Str.of(escaped);
    }

    /** html_entity_decode (all) and htmlspecialchars_decode: php_unescape_html_entities. */
    @TruffleBoundary
    static TruffleString unescape(TruffleString text, boolean all, long longFlags, TruffleString charsetHint) {
        byte[] s = Str.readBytes(text);
        byte[] decoded = HtmlCore.unescape(s, all, longFlags, bytes(charsetHint));
        return decoded == s ? text : Str.of(decoded);
    }

    @TruffleBoundary
    static PhpArray translationTable(long table, long longFlags, TruffleString charsetHint) {
        return (PhpArray) HtmlCore.translationTable(TruffleCoreHost.AMBIENT, table, longFlags, bytes(charsetHint));
    }

    /** php_utf8_decode (utf8_decode()): Latin-1, '?' for an invalid sequence or a character above U+00FF. */
    static TruffleString utf8Decode(byte[] s) {
        return Str.of(HtmlCore.utf8Decode(s));
    }
}
