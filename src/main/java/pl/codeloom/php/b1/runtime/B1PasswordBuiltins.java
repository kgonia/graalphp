package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.core.PasswordCore;

/**
 * password_hash() and its family and crypt() on B1: zend_parse_parameters through the shared CoreArgs, the bodies
 * the shared PasswordCore (Truffle PHP's PasswordFunctions runs the same ones). An argument whose conversion runs
 * PHP code (an object's __toString, an option's warning) has the arguments held meanwhile, as php-src's frame holds
 * them.
 */
final class B1PasswordBuiltins extends B1Module {
    private static final int HASH = 0, VERIFY = 1, NEEDS_REHASH = 2, GET_INFO = 3, ALGOS = 4, CRYPT = 5;

    static void register(B1BuiltinRegistry.Builder b) {
        B1PasswordBuiltins m = new B1PasswordBuiltins();
        b.add("password_hash", m, HASH);
        b.add("password_verify", m, VERIFY);
        b.add("password_needs_rehash", m, NEEDS_REHASH);
        b.add("password_get_info", m, GET_INFO);
        b.add("password_algos", m, ALGOS);
        b.add("crypt", m, CRYPT);
    }

    @Override protected Object run(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        if (fn.id == ALGOS) return PasswordCore.algos(host(ctx));
        Object[] held = hold(args.clone());
        Object result = null;
        Throwable pending = null;
        try {
            result = password(ctx, fn, args, held);
        } catch (Throwable ex) { pending = ex; }
        pending = release(ctx, held, pending);
        if (pending != null) throw abandon(ctx, result, pending);
        return result;
    }

    /** The builtin with its arguments held: each string parameter's object goes once converted. */
    private static Object password(B1RequestContext ctx, B1Builtin fn, Object[] args, Object[] held) {
        byte[] first = str(ctx, fn, args[0], 0);
        converted(ctx, held, 0);
        switch (fn.id) {
            case VERIFY, CRYPT: {
                byte[] second = str(ctx, fn, args[1], 1);
                converted(ctx, held, 1);
                return fn.id == VERIFY ? (Object) PasswordCore.verify(first, second)
                        : text(PasswordCore.crypt(first, second));
            }
            case GET_INFO: return PasswordCore.info(host(ctx), first);
            default: {
                PasswordCore.Algo algo = PasswordCore.algorithm(host(ctx), args[1], fn.name);
                converted(ctx, held, 1);
                B1Array options = has(args, 2) ? arr(ctx, fn, args[2], 2) : null;
                if (fn.id == NEEDS_REHASH) return PasswordCore.needsRehash(host(ctx), first, algo, options);
                if (algo == null) throw valueError(ctx, fn, 1, "must be a valid password hashing algorithm");
                return text(PasswordCore.hash(host(ctx), first, algo, options));
            }
        }
    }
}
