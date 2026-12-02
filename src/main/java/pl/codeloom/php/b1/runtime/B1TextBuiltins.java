package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.core.CoreArgs;
import pl.codeloom.php.core.ScanfCore;
import pl.codeloom.php.core.StripTagsCore;

import java.util.Arrays;

/**
 * strip_tags() and sscanf() on B1: zend_parse_parameters through the shared CoreArgs, the bodies the shared
 * StripTagsCore and ScanfCore (Truffle PHP's StripTags and Scanf run the same ones). An argument whose conversion
 * runs PHP code (an object's __toString, an array element's, a deprecation's handler) has the arguments held
 * meanwhile, as php-src's frame holds them.
 */
final class B1TextBuiltins extends B1Module {
    private static final int STRIP_TAGS = 0, SSCANF = 1;

    static void register(B1BuiltinRegistry.Builder b) {
        B1TextBuiltins m = new B1TextBuiltins();
        b.add("strip_tags", m, STRIP_TAGS);
        b.add("sscanf", m, SSCANF);
    }

    private static boolean isText(Object value) {
        return value instanceof B1Bytes || value instanceof String;
    }

    @Override protected Object run(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        return switch (fn.id) {
            case STRIP_TAGS -> stripTags(ctx, fn, args);
            case SSCANF -> sscanf(ctx, fn, args);
            default -> throw new IllegalStateException(fn.name);
        };
    }

    /** strip_tags(string $string, array|string|null $allowed_tags = null). */
    private static Object stripTags(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        Object allowed = has(args, 1) ? args[1] : null;
        if (isText(args[0]) && (allowed == null || isText(allowed)))
            return text(StripTagsCore.strip(B1Bytes.bytes(args[0]), allowed == null ? null : B1Bytes.bytes(allowed), false));
        Object[] held = hold(args[0], allowed);
        Object result = null;
        Throwable pending = null;
        try {
            byte[] text = str(ctx, fn, args[0], 0);
            converted(ctx, held, 0);
            byte[] allow = null;
            if (allowed instanceof B1Array tags) allow = StripTagsCore.allowList(host(ctx), tags);
            else if (allowed != null) {
                allow = CoreArgs.string(host(ctx), allowed, fn.name, 2, fn.paramName(1), "array|string|null");
                converted(ctx, held, 1);
            }
            result = text(StripTagsCore.strip(text, allow, false));
        } catch (Throwable ex) { pending = ex; }
        B1Thrown.propagate(release(ctx, held, pending));
        return result;
    }

    /** sscanf(string $string, string $format, mixed &...$vars): the variables are the by-reference tail. */
    private static Object sscanf(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        Object[] refs = Arrays.copyOfRange(args, 2, args.length);
        if (isText(args[0]) && isText(args[1]))
            return ScanfCore.scan(host(ctx), B1Bytes.bytes(args[0]), B1Bytes.bytes(args[1]), refs);
        Object[] held = hold(args[0], args[1]);
        Object result = null;
        Throwable pending = null;
        try {
            byte[] string = str(ctx, fn, args[0], 0);
            converted(ctx, held, 0);
            byte[] format = str(ctx, fn, args[1], 1);
            converted(ctx, held, 1);
            result = ScanfCore.scan(host(ctx), string, format, refs);
        } catch (Throwable ex) { pending = ex; }
        pending = release(ctx, held, pending);
        if (pending != null) throw abandon(ctx, result, pending);
        return result;
    }
}
