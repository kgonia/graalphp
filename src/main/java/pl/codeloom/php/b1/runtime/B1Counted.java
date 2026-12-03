package pl.codeloom.php.b1.runtime;

/** Base class for B1 runtime values that carry PHP ownership (refcounted arrays, objects, refs, closures, cursors).
 * Being a concrete abstract superclass (not an interface) lets HotSpot C2 compile {@code instanceof B1Counted} to a
 * single primary-super check with zero secondary-supers scan on scalars (Long, B1Bytes, Boolean, Double, null). */
public abstract class B1Counted {
    /** Cycle-collector membership and root-buffer index (shared by B1Array, B1Object, B1Closure, B1Ref). */
    boolean inGcRoots;
    int gcSlot = -1;
    B1Counted() {}
}
