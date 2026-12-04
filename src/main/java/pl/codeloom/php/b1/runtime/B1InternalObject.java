package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.core.HeldValues;

import java.util.function.Consumer;

/**
 * An instance of an internal class whose state is a builtin's own (a CurlHandle's easy handle, a mysqli link): what
 * php-src keeps in the object's C struct beside its zend_object. The shared core reaches the state through
 * {@link B1CoreHost#internal}; B1 code sees an ordinary object of the class. When the object is freed (its last
 * release, the cycle collector, or the request's shutdown) an {@link AutoCloseable} state is closed, as php-src's
 * free_obj handler frees the native handle; a state that holds PHP values ({@link HeldValues}: callbacks, a
 * CURLOPT_PRIVATE value) shows them to the cycle collector as php-src's get_gc handler does.
 */
public final class B1InternalObject extends B1Object {
    private Object internal;

    B1InternalObject(B1RequestContext ctx, long id, String type, B1RequestContext.ClassDef definition, Object internal) {
        super(ctx, id, type, definition);
        this.internal = internal;
        constructing = false;
    }

    /** The builtin's state (null once freed). */
    public Object internal() { return internal; }

    void clearReadonlySource() {
        if (internal instanceof B1DateState ds && ds.readonlySource != null) {
            ds.readonlySource = null;
            unguardReadonlySlots();
        }
    }

    @Override boolean allowDynamicProperties() {
        return !(internal instanceof B1RequestContext.SensitiveValueState);
    }

    /**
     * free_obj: closes the state once. Releasing the PHP values it holds can run a destructor, whose throw goes on
     * chained onto the pending one; any other close failure is the handle's own (php-src's free handlers never
     * throw). Returns the throw to raise.
     */
    Throwable freeInternal(B1RequestContext ctx, Throwable pending) {
        Object state = internal;
        internal = null;
        if (state instanceof AutoCloseable closeable) {
            try { closeable.close(); }
            catch (RuntimeException | Error ex) { pending = B1Thrown.chain(ctx, ex, pending); }
            catch (Exception ignored) { }
        }
        return pending;
    }

    /** The state goes first, then the properties: php-src's free_obj handlers end in zend_object_std_dtor. */
    @Override void clear(B1RequestContext ctx) {
        Throwable pending = freeInternal(ctx, null);
        try { super.clear(ctx); } catch (Throwable ex) { pending = B1Thrown.chain(ctx, ex, pending); }
        B1Thrown.propagate(pending);
    }

    @Override public void gcEdges(Consumer<Object> visit) {
        super.gcEdges(visit);
        if (internal instanceof HeldValues held) held.heldValues(visit);
    }
}
