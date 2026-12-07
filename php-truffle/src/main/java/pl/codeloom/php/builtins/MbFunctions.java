package pl.codeloom.php.builtins;

import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.strings.TruffleString;
import pl.codeloom.php.PhpContext;
import pl.codeloom.php.core.CoreState;
import pl.codeloom.php.core.MbCore;
import pl.codeloom.php.runtime.Convert;
import pl.codeloom.php.runtime.PhpError;
import pl.codeloom.php.runtime.PhpNull;
import pl.codeloom.php.runtime.Str;

/**
 * The mbstring functions WordPress calls, for UTF-8 (plus ASCII): Args parses, the shared core's {@link MbCore}
 * (B1's too) decodes, with the context's mb_substitute_character().
 */
final class MbFunctions {
    private MbFunctions() {
    }

    private static CoreState state(PhpContext context) {
        return context.builtinState().core;
    }

    static void register(Registry r) {
        r.fn("mb_check_encoding", (context, a) -> checkEncoding(context, Args.get(a, 0), encoding(context, a, 1)));
        r.fn("mb_substr", (context, a) -> substr(Args.str(a, 0), Args.lng(a, 1, 0), StringFunctions.lengthArg(a, 2),
                encoding(context, a, 3)));
        r.fn("mb_strlen", (context, a) -> strlen(Args.str(a, 0), encoding(context, a, 1)));
        r.fn("mb_strtolower", (context, a) -> changeCase(state(context), Args.str(a, 0), encoding(context, a, 1),
                false));
        r.fn("mb_strtoupper", (context, a) -> changeCase(state(context), Args.str(a, 0), encoding(context, a, 1),
                true));
        r.fn("mb_scrub", (context, a) -> scrub(state(context), Args.str(a, 0), encoding(context, a, 1)));
        r.fn("mb_ord", (context, a) -> ord(context, Args.str(a, 0), encoding(context, a, 1)));
        r.fn("mb_chr", (context, a) -> chr(Args.lng(a, 0, 0), encoding(context, a, 1)));
        r.fn("mb_internal_encoding", MbFunctions::internalEncoding);
        r.fn("mb_substitute_character", MbFunctions::substituteCharacter);
    }

    /** mb_internal_encoding(): the request's (CoreState), or set it for every omitted $encoding from now on. */
    @TruffleBoundary
    private static Object internalEncoding(PhpContext context, Object[] a) {
        CoreState state = state(context);
        if (Args.get(a, 0, PhpNull.NULL) == PhpNull.NULL) {
            return Str.of(state.mbInternalEncoding);
        }
        state.mbInternalEncoding = encoding(context, a, 0);
        return true;
    }

    @TruffleBoundary
    private static Object substituteCharacter(PhpContext context, Object[] a) {
        CoreState state = state(context);
        if (!Args.has(a, 0) || Args.get(a, 0) == PhpNull.NULL) {
            Object current = MbCore.substitute(state);
            return current == null ? Str.of("none") : current;
        }
        Object value = Args.get(a, 0);
        if (value instanceof TruffleString s) {
            String name = Str.lower(Str.java(s));
            if (name.equals("none")) {
                state.mbSubstitute = -1;
                return true;
            }
            throw new PhpError("mb_substitute_character(\"" + name + "\") is not supported");
        }
        MbCore.substitute(TruffleCoreHost.of(context), state, Convert.toLong(value));
        return true;
    }

    /** The encoding argument, normalized: "UTF-8" or "ASCII"; null (or omitted) is mb_internal_encoding()'s. */
    private static String encoding(PhpContext context, Object[] a, int index) {
        Object value = Args.get(a, index, PhpNull.NULL);
        if (value == PhpNull.NULL) {
            return state(context).mbInternalEncoding;
        }
        String name = Str.upper(Str.java(Convert.toStr(value)));
        String encoding = MbCore.encoding(name);
        if (encoding == null) {
            throw new PhpError("mbstring encoding " + name + " is not supported");
        }
        return encoding;
    }

    @TruffleBoundary
    private static Object checkEncoding(PhpContext context, Object value, String encoding) {
        return MbCore.checkEncoding(TruffleCoreHost.of(context), value, encoding);
    }

    @TruffleBoundary
    private static long strlen(TruffleString text, String encoding) {
        return MbCore.strlen(Str.readBytes(text), encoding);
    }

    @TruffleBoundary
    private static TruffleString substr(TruffleString text, long start, Long length, String encoding) {
        if (encoding.equals(MbCore.ASCII)) {
            return StringFunctions.substr(text, start, length);
        }
        byte[] s = Str.readBytes(text);
        // the range packed in a long (from << 32 | to): no int[] per call
        long range = MbCore.substrRangePacked(s, start, length, encoding);
        int from = (int) (range >>> 32);
        int to = (int) range;
        if (from == 0 && to == s.length) {
            return text; // the whole string: the immutable TruffleString itself, no copy
        }
        return Str.of(s, from, to - from);
    }

    @TruffleBoundary
    private static TruffleString scrub(CoreState state, TruffleString text, String encoding) {
        return Str.of(MbCore.scrub(state, Str.readBytes(text), encoding));
    }

    @TruffleBoundary
    private static TruffleString changeCase(CoreState state, TruffleString text, String encoding, boolean upper) {
        return Str.of(MbCore.changeCase(state, Str.readBytes(text), encoding, upper));
    }

    @TruffleBoundary
    private static Object ord(PhpContext context, TruffleString text, String encoding) {
        return MbCore.ord(TruffleCoreHost.of(context), Str.readBytes(text), encoding);
    }

    @TruffleBoundary
    private static Object chr(long cp, String encoding) {
        byte[] character = MbCore.chr(cp, encoding);
        return character == null ? Boolean.FALSE : Str.of(character);
    }
}
