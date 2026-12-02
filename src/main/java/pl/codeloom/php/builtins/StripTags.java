package pl.codeloom.php.builtins;

import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.strings.TruffleString;
import pl.codeloom.php.PhpContext;
import pl.codeloom.php.core.CoreArgs;
import pl.codeloom.php.core.StripTagsCore;
import pl.codeloom.php.runtime.PhpArray;
import pl.codeloom.php.runtime.PhpNull;
import pl.codeloom.php.runtime.Str;

/** strip_tags(): Truffle PHP's parameters over the shared core's StripTagsCore (php_strip_tags_ex). */
final class StripTags {
    private StripTags() {
    }

    /** strip_tags(string $string, array|string|null $allowed_tags = null). */
    @TruffleBoundary
    static TruffleString stripTags(PhpContext context, Object[] a) {
        TruffleCoreHost host = TruffleCoreHost.of(context);
        byte[] text = CoreArgs.string(host, Args.get(a, 0, PhpNull.NULL), "strip_tags", 1, "string");
        Object allowed = Args.get(a, 1, PhpNull.NULL);
        byte[] allow = allowed instanceof PhpArray ? StripTagsCore.allowList(host, allowed)
                : allowed == PhpNull.NULL ? null
                : CoreArgs.string(host, allowed, "strip_tags", 2, "allowed_tags", "array|string|null");
        return Str.of(StripTagsCore.strip(text, allow, false));
    }

    /** FILTER_SANITIZE_STRING's php_strip_tags_ex: no allowed tags, a '&lt;' before white space starts a tag. */
    @TruffleBoundary
    static TruffleString stripForFilter(TruffleString text) {
        return Str.of(StripTagsCore.strip(Str.readBytes(text), null, true));
    }
}
