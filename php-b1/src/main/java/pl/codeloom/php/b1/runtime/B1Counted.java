package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.core.CountedValue;

/** Base class for B1 runtime values that carry PHP ownership (refcounted arrays, objects, refs, closures, cursors).
 * Extends {@link CountedValue} (shared with {@link pl.codeloom.php.core.PhpResource}) so HotSpot C2 compiles
 * {@code instanceof CountedValue} to a single primary-super check with zero secondary-supers scan on scalars
 * (Long, B1Bytes, Boolean, Double, null). */
public abstract class B1Counted extends CountedValue {
    /**
     * The node's place in its request's {@link B1CycleCollector} (shared by B1Array, B1Object, B1Closure, B1Ref):
     * {@code -(slot + 1)} while it is a possible root in the root buffer; a positive stamp once it was dropped to a
     * non-zero count holding nothing counted (where zend_gc would have buffered it), valid until the next collection;
     * 0 for neither. A collection's graph phases keep the node's graph index here meanwhile.
     */
    long gcState;
    B1Counted() {}
}
