package pl.codeloom.php.b1.runtime;

/**
 * A generated function's code (B1Compiler links it), shared by the function's callable and that callable's copies (a
 * trait method bound into a class, an inherited method's access change). A lazily linked function's class is defined
 * when its stub ({@link B1LazyCallable}) is first called; a fast function's frame-based body for calls inside a fiber
 * when the first such call runs. Workers sharing a code cache link each once: the monitor of this object guards the
 * linking, and the results are published through volatile fields.
 */
public abstract class B1Code {
    private volatile B1Callable fiberBody;

    /** A callable of the function's class (defined now when it is not yet) with from's metadata: from is the stub
     * being linked. ctx is the request that links it (it counts the hidden classes it defines). */
    protected abstract B1Callable link(B1RequestContext ctx, B1Callable from);

    /** The function built on frames, a class of its own whose runAs runs that body for the function's callable. */
    protected abstract B1Callable linkFiberBody(B1RequestContext ctx);

    /** The frame-based body of the function's calls inside a fiber, linked by the first such call. */
    final B1Callable fiberBody(B1RequestContext ctx) {
        B1Callable body = fiberBody;
        if (body != null) return body;
        synchronized (this) {
            body = fiberBody;
            if (body == null) fiberBody = body = linkFiberBody(ctx);
            return body;
        }
    }
}
