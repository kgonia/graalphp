package pl.codeloom.php.b1.runtime;

/**
 * A callable as php-src keeps its zend_fcall_info_cache (register_shutdown_function, spl_autoload_register): a
 * relative one ('self::m', ['parent', 'm'], 'static::m') resolved where it was registered, to its function (with
 * the called scope) and its object. Called later from any scope, it calls the same method on the same object.
 * Counted: the object is held until the last holder releases it ({@link B1Object#release}).
 */
final class B1BoundCallable extends B1Counted {
    final B1Callable target;
    final B1Object self;
    int count = 1;

    /** An owned holder of a resolved callable; its object is retained. */
    B1BoundCallable(B1Callable target, B1Object self) {
        this.target = target;
        this.self = self;
        B1Object.retain(self);
    }

    /** The relative callable resolved (its deprecation emitted), owned; null when callback is not relative. */
    static B1BoundCallable resolved(B1RequestContext ctx, B1Builtin fn, Object callback, int index, boolean nullable) {
        B1RequestContext.ResolvedCallable relative = ctx.resolveRelativeCallable(fn, callback, index, nullable);
        return relative == null ? null : new B1BoundCallable(relative.target(), relative.self());
    }
}
