package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.core.DateCore;

/** ext/date's request state on B1: the default timezone through the shared core's {@link DateCore}. */
final class B1DateBuiltins extends B1Module {
    private static final int TIMEZONE_GET = 0, TIMEZONE_SET = 1;

    static void register(B1BuiltinRegistry.Builder b) {
        B1DateBuiltins m = new B1DateBuiltins();
        b.add("date_default_timezone_get", m, TIMEZONE_GET);
        b.add("date_default_timezone_set", m, TIMEZONE_SET);
    }

    @Override protected Object run(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        switch (fn.id) {
            case TIMEZONE_GET: return ascii(DateCore.defaultZone(state(ctx).core).getId());
            case TIMEZONE_SET: return DateCore.setDefaultZone(host(ctx), state(ctx).core, str(ctx, fn, args[0], 0));
            default: throw new IllegalStateException(fn.name);
        }
    }
}
