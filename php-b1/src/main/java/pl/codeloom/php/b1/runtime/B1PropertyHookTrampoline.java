package pl.codeloom.php.b1.runtime;

/**
 * zend_get_property_hook_trampoline: parent::$prop::get() / ::set($value) for a parent property without that hook.
 * It runs in the child's hook frame, so the property access is the hook's own: the backing value, read or written
 * as $this->prop does there (a set returns the value). Arguments are borrowed.
 */
final class B1PropertyHookTrampoline extends B1Callable {
    private final String property;
    private final boolean set;

    B1PropertyHookTrampoline(String owner, String property, boolean set, String scope) {
        super(set ? new boolean[1] : new boolean[0], set ? new String[]{"value"} : new String[0]);
        this.property = property;
        this.set = set;
        this.scope = scope;
        this.display = owner + "::$" + property + (set ? "::set" : "::get");
    }

    /** zend_wrong_parameters_none_error / zend_wrong_parameters_count_error. */
    private B1Thrown arity(B1RequestContext ctx, int given) {
        int expected = set ? 1 : 0;
        return ctx.error("ArgumentCountError", display + "() expects exactly " + expected + " argument"
                + (expected == 1 ? "" : "s") + ", " + given + " given");
    }
    private Object run(B1RequestContext ctx, B1Object self, Object value) {
        if (set) {
            self.write(ctx, property, value);
            return B1Object.retain(self.readSlow(ctx, property, true));
        }
        return B1Object.retain(self.readSlow(ctx, property, false));
    }
    @Override public Object invoke0(B1RequestContext ctx, B1Object self) {
        if (set) throw arity(ctx, 0);
        return run(ctx, self, null);
    }
    @Override public Object invoke1(B1RequestContext ctx, B1Object self, Object a) {
        if (!set) throw arity(ctx, 1);
        return run(ctx, self, a);
    }
    @Override public Object invoke2(B1RequestContext ctx, B1Object self, Object a, Object b) { throw arity(ctx, 2); }
    @Override public Object invoke3(B1RequestContext ctx, B1Object self, Object a, Object b, Object c) { throw arity(ctx, 3); }
    @Override public Object invoke(B1RequestContext ctx, B1Object self, Object[] args) {
        if (args.length == (set ? 1 : 0)) return set ? invoke1(ctx, self, args[0]) : invoke0(ctx, self);
        throw arity(ctx, args.length);
    }
}
