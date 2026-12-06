package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.core.PhpResource;
import pl.codeloom.php.core.StreamCore;

/**
 * PHP's resource values on B1 (zend_resource, the shared core's {@link PhpResource}): counted as B1 counts its
 * values, freed (the stream closed) at the last release as zend_list_free does, and converted, dumped and compared
 * as php-src's type dispatch does it: "Resource id #5", int(5), always true, ordered by id.
 */
final class B1Resources {
    private B1Resources() {
    }

    /** A reference went (B1Object#release): at the last one the resource is freed, its stream closed. */
    static void released(B1RequestContext ctx, PhpResource resource) {
        if (resource.drop()) StreamCore.freeResource(ctx.builtins().host, resource);
    }

    /** (string) and echo: "Resource id #5", closed or not. */
    static String string(PhpResource resource) {
        return "Resource id #" + resource.getId();
    }

    /** gettype(). */
    static String typeName(PhpResource resource) {
        return resource.isClosed() ? "resource (closed)" : "resource";
    }

    /** get_debug_type(). */
    static String debugType(PhpResource resource) {
        return resource.isClosed() ? "resource (closed)" : "resource (" + resource.getType() + ")";
    }

    /** var_dump()'s line: a closed resource's type is "Unknown". */
    static String dump(PhpResource resource) {
        return "resource(" + resource.getId() + ") of type (" + resource.getType() + ")\n";
    }

    /** zend_use_resource_as_offset: an array offset warns and is the id. */
    static Object offset(B1RequestContext ctx, PhpResource resource) {
        int id = resource.getId();
        ctx.diagnostic("Warning", "Resource ID#" + id + " used as offset, casting to integer (" + id + ")");
        return (long) id;
    }

    /**
     * zend_compare with a resource on either side (and neither null, bool nor array, which compare first): both
     * sides as numbers, a resource as its id, a string as _zendi_convert_scalar_to_number_silent makes it (its
     * leading number, or 0). An object against a resource is not modelled.
     */
    static int compare(B1RequestContext ctx, Object a, Object b) {
        if (a instanceof B1Object || a instanceof B1Closure || b instanceof B1Object || b instanceof B1Closure)
            throw ctx.unsupported("comparison of an object with a resource");
        Number x = number(a), y = number(b);
        if (x instanceof Long && y instanceof Long) return Long.compare(x.longValue(), y.longValue());
        double d1 = x.doubleValue(), d2 = y.doubleValue();
        return d1 == d2 ? 0 : d1 < d2 ? -1 : 1;
    }

    private static Number number(Object value) {
        if (value instanceof PhpResource resource) return (long) resource.getId();
        if (value instanceof Number n) return n;
        Number parsed = pl.codeloom.php.ir.PhpNumericString.parse(B1Bytes.bytes(value), true);
        return parsed == null ? 0L : parsed;
    }
}
