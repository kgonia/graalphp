package pl.codeloom.php.builtins;

import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import pl.codeloom.php.PhpContext;
import pl.codeloom.php.core.JsonCore;
import pl.codeloom.php.runtime.ByteBuilder;
import pl.codeloom.php.runtime.Convert;
import pl.codeloom.php.runtime.PhpNull;
import pl.codeloom.php.runtime.Str;

/**
 * json_encode/json_decode on Truffle PHP: Args parses, the shared core's {@link JsonCore} (ext/json's error codes,
 * number rules and escaping, the context's json_last_error()) does the rest, as it does for B1.
 */
final class JsonFunctions {
    private JsonFunctions() {
    }

    static void register(Registry r) {
        r.fn("json_decode", JsonFunctions::decode);
        r.fn("json_encode", JsonFunctions::encode);
        r.fn("json_last_error", (context, a) -> {
            Args.arity(a, "json_last_error", 0, 0);
            return JsonCore.lastError(TruffleCoreHost.of(context));
        });
        r.fn("json_last_error_msg", (context, a) -> {
            Args.arity(a, "json_last_error_msg", 0, 0);
            return Str.of(JsonCore.lastErrorMessage(TruffleCoreHost.of(context)));
        });
    }

    @TruffleBoundary
    private static Object decode(PhpContext context, Object[] a) {
        byte[] json = Str.readBytes(Args.str(a, 0));
        Object assoc = Args.get(a, 1, PhpNull.NULL);
        long depth = Args.lng(a, 2, 512);
        long flags = Args.lng(a, 3, 0);
        return JsonCore.decode(TruffleCoreHost.of(context), json, assoc == PhpNull.NULL ? null : Convert.toBool(assoc),
                depth, flags);
    }

    @TruffleBoundary
    private static Object encode(PhpContext context, Object[] a) {
        return JsonCore.encode(TruffleCoreHost.of(context), Args.get(a, 0), Args.lng(a, 1, 0), Args.lng(a, 2, 512));
    }

    /** Strict UTF-8 for mbstring's ByteBuilder output: the shared core's {@link pl.codeloom.php.core.Utf8}. */
    static final class Utf8 {
        private Utf8() {
        }

        static int sequenceLength(byte[] s, int i) {
            return pl.codeloom.php.core.Utf8.sequenceLength(s, i);
        }

        static int decode(byte[] s, int i, int length) {
            return pl.codeloom.php.core.Utf8.decode(s, i, length);
        }

        static void encode(ByteBuilder out, int cp) {
            if (cp < 0x80) {
                out.write(cp);
            } else if (cp < 0x800) {
                out.write(0xC0 | (cp >> 6));
                out.write(0x80 | (cp & 0x3F));
            } else if (cp < 0x10000) {
                out.write(0xE0 | (cp >> 12));
                out.write(0x80 | ((cp >> 6) & 0x3F));
                out.write(0x80 | (cp & 0x3F));
            } else {
                out.write(0xF0 | (cp >> 18));
                out.write(0x80 | ((cp >> 12) & 0x3F));
                out.write(0x80 | ((cp >> 6) & 0x3F));
                out.write(0x80 | (cp & 0x3F));
            }
        }
    }
}
