package pl.codeloom.php.builtins;

import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import pl.codeloom.php.PhpContext;
import pl.codeloom.php.core.CoreArgs;
import pl.codeloom.php.core.PasswordCore;
import pl.codeloom.php.runtime.PhpNull;
import pl.codeloom.php.runtime.Str;

/**
 * password_hash() and its family and crypt(): Truffle PHP's parameters over the shared core's PasswordCore
 * (ext/standard/password.c with libargon2, crypt.c).
 */
final class PasswordFunctions {
    private PasswordFunctions() {
    }

    static void register(Registry r) {
        r.fn("password_hash", PasswordFunctions::hash);
        r.fn("password_verify", (PhpContext context, Object[] a) -> {
            TruffleCoreHost host = TruffleCoreHost.of(context);
            return PasswordCore.verify(string(host, a, 0, "password_verify", "password"),
                    string(host, a, 1, "password_verify", "hash"));
        });
        r.fn("password_needs_rehash", (PhpContext context, Object[] a) -> {
            TruffleCoreHost host = TruffleCoreHost.of(context);
            byte[] hash = string(host, a, 0, "password_needs_rehash", "hash");
            PasswordCore.Algo algo = PasswordCore.algorithm(host, Args.get(a, 1, PhpNull.NULL),
                    "password_needs_rehash");
            return PasswordCore.needsRehash(host, hash, algo, options(host, a, "password_needs_rehash"));
        });
        r.fn("password_get_info", (PhpContext context, Object[] a) -> {
            TruffleCoreHost host = TruffleCoreHost.of(context);
            return PasswordCore.info(host, string(host, a, 0, "password_get_info", "hash"));
        });
        r.fn("password_algos", (PhpContext context, Object[] a) -> PasswordCore.algos(TruffleCoreHost.of(context)));
        r.fn("crypt", (PhpContext context, Object[] a) -> {
            TruffleCoreHost host = TruffleCoreHost.of(context);
            return Str.of(PasswordCore.crypt(string(host, a, 0, "crypt", "string"), string(host, a, 1, "crypt",
                    "salt")));
        });
    }

    private static byte[] string(TruffleCoreHost host, Object[] a, int index, String function, String name) {
        return CoreArgs.string(host, Args.get(a, index, PhpNull.NULL), function, index + 1, name);
    }

    private static Object options(TruffleCoreHost host, Object[] a, String function) {
        return Args.has(a, 2) ? CoreArgs.array(host, Args.get(a, 2), function, 3, "options") : null;
    }

    @TruffleBoundary
    private static Object hash(PhpContext context, Object[] a) {
        TruffleCoreHost host = TruffleCoreHost.of(context);
        byte[] password = string(host, a, 0, "password_hash", "password");
        PasswordCore.Algo algo = PasswordCore.algorithm(host, Args.get(a, 1, PhpNull.NULL), "password_hash");
        Object options = options(host, a, "password_hash");
        if (algo == null) {
            throw CoreArgs.valueError(host, "password_hash", 2, "algo", "must be a valid password hashing algorithm");
        }
        return Str.of(PasswordCore.hash(host, password, algo, options));
    }
}
