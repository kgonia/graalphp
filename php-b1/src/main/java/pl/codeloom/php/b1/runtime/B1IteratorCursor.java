package pl.codeloom.php.b1.runtime;

/**
 * A foreach over a user Iterator (php-src's zend_user_iterator): rewind() at the reset, then per step next()
 * (after the first), valid() and current(); key() only when the loop names a key. The cursor owns the iterator
 * and the last current() and key() results, which the loop borrows.
 */
final class B1IteratorCursor extends B1Counted {
    final B1Object iterator;
    private final B1SplListState listState;
    private final int listMode;
    private int listIndex;
    /** The object handle php-src's zend_iterator_init takes for the iterator (freed after the iterated object). */
    private final long handle;
    private boolean started;
    Object current, key;
    /** A foreach over an object whose class has get hooks ({@link #ofHooked}): the position of its next property. */
    private final boolean hooked;
    private int hookedPos;
    private Object hookedKey;

    /** Takes ownership of subject: its properties are read one per step, from the first. */
    private B1IteratorCursor(B1RequestContext ctx, B1Object subject, boolean hooked) {
        this.iterator = subject;
        this.hooked = hooked;
        handle = ctx.acquireObjectId();
        listState = null;
        listMode = 0;
    }
    /** FE_RESET of a plain object whose class has get hooks (zend_hooked_object_get_iterator), else null. */
    static Object ofHooked(B1RequestContext ctx, B1Object subject) {
        if (!subject.hookedIteration()) return null;
        return new B1IteratorCursor(ctx, (B1Object) B1Object.retain(subject), true);
    }

    /** Takes ownership of iterator and calls its rewind(). */
    private B1IteratorCursor(B1RequestContext ctx, B1Object iterator) {
        this.iterator = iterator;
        this.hooked = false;
        handle = ctx.acquireObjectId();
        if (iterator instanceof B1InternalObject in && B1SplLists.hasNativeListIter(ctx, in)) {
            this.listState = (B1SplListState) in.internal();
            this.listMode = listState.mode;
            this.listIndex = (listMode & B1SplListState.IT_MODE_LIFO) != 0 ? listState.values.size() - 1 : 0;
            return;
        }
        this.listState = null;
        this.listMode = 0;
        try { method(ctx, "rewind"); }
        catch (Throwable ex) { B1Thrown.propagate(after(ctx, ex, release(ctx))); }
    }

    /** FE_RESET of an object PHP iterates through its class: a generator, an Iterator, or an IteratorAggregate
     * whose getIterator() chain ends in one. Returns the cursor, which owns what it iterates. */
    static Object of(B1RequestContext ctx, B1Object subject) {
        B1Object it = (B1Object) B1Object.retain(subject);
        while (!(it instanceof B1Generator) && !ctx.instanceOf(it, "iterator") && ctx.instanceOf(it, "iteratoraggregate")) {
            B1Callable getIterator = it.method(ctx, "getiterator");
            Object next;
            try { next = getIterator.invoke0(ctx, it); }
            catch (Throwable ex) { B1Thrown.propagate(after(ctx, ex, releasing(ctx, it))); return null; }
            String owner = it.definition().name();
            B1Object.release(ctx, it);
            if (next instanceof B1Ref ref) {
                Object value = B1Object.retain(ref.get());
                ref.unbind(ctx);
                next = value;
            }
            if (!(next instanceof B1Object obj && ctx.instanceOf(obj, "traversable"))) {
                B1Object.release(ctx, next);
                throw ctx.error("Exception", "Objects returned by " + owner
                        + "::getIterator() must be traversable or implement interface Iterator");
            }
            it = obj;
        }
        if (it instanceof B1Generator gen) {
            try { return new B1Generator.Cursor(ctx, gen); } finally { B1Object.release(ctx, gen); }
        }
        if (!ctx.instanceOf(it, "iterator")) {
            B1Object.release(ctx, it);
            throw ctx.unsupported("foreach over an internal Traversable class");
        }
        return new B1IteratorCursor(ctx, it);
    }
    /** The failure of a call, with what releasing its operands threw after it. */
    private static Throwable after(B1RequestContext ctx, Throwable failure, Throwable later) {
        return later == null ? failure : B1Thrown.chain(ctx, later, failure);
    }
    private static Throwable releasing(B1RequestContext ctx, Object value) {
        try { B1Object.release(ctx, value); return null; } catch (Throwable ex) { return ex; }
    }

    /** FE_FETCH: moves to the next element; false at the end. */
    boolean advance(B1RequestContext ctx) { return advance(ctx, true); }
    /** Moves to the next element, fetching current() only when asked (spl_iterator_apply does not). */
    private boolean advance(B1RequestContext ctx, boolean fetch) {
        drop(ctx);
        if (hooked) {
            Object[] entry = iterator.hookedEntry(ctx, hookedPos);
            if (entry == null) return false;
            hookedPos = (Integer) entry[0];
            hookedKey = entry[1];
            if (fetch) current = B1Object.retain(entry[2]);
            return true;
        }
        if (listState != null) {
            boolean lifo = (listMode & B1SplListState.IT_MODE_LIFO) != 0;
            boolean del = (listMode & B1SplListState.IT_MODE_DELETE) != 0;
            if (started) {
                if (del) {
                    if (listIndex >= 0 && listIndex < listState.values.size()) {
                        Object removed = listState.values.remove(listIndex);
                        if (lifo) listIndex = listState.values.size() - 1;
                        B1Object.release(ctx, removed);
                    }
                } else {
                    listIndex += lifo ? -1 : 1;
                }
            }
            started = true;
            if (listIndex < 0 || listIndex >= listState.values.size()) return false;
            if (fetch) current = B1Object.retain(listState.values.get(listIndex));
            return true;
        }
        if (started) method(ctx, "next");
        started = true;
        Object valid = method(ctx, "valid");
        try { if (!B1RequestContext.truth(plain(valid))) return false; }
        finally { B1Object.release(ctx, valid); }
        if (fetch) current = method(ctx, "current");
        return true;
    }
    /** spl_iterator_apply's step over a cursor of {@link #of}: no current() call; false at the end. */
    static boolean skip(B1RequestContext ctx, Object cursor) {
        if (cursor instanceof B1IteratorCursor it) return it.advance(ctx, false);
        return B1Frame.nextValue(ctx, cursor) != B1Frame.UNDEF;
    }
    /** The current element, borrowed. */
    Object value() { return plain(current); }
    /** The current key, borrowed (null when key() returns nothing). */
    Object key(B1RequestContext ctx) {
        if (hooked) return hookedKey;
        if (listState != null) return Long.valueOf(listIndex);
        Object old = key;
        key = null;
        B1Object.release(ctx, old);
        key = method(ctx, "key");
        return plain(key);
    }

    /** One of the Iterator methods; the result is owned. */
    private Object method(B1RequestContext ctx, String name) { return iterator.method(ctx, name).invoke0(ctx, iterator); }
    private static Object plain(Object value) { return value instanceof B1Ref ref ? ref.get() : value; }
    private void drop(B1RequestContext ctx) {
        Object c = current, k = key;
        current = key = null;
        try { B1Object.release(ctx, c); } finally { B1Object.release(ctx, k); }
    }
    /** FE_FREE: the cursor's values, then the iterator, then its handle. Returns what a release threw, or null. */
    Throwable release(B1RequestContext ctx) {
        Throwable pending = null;
        try { drop(ctx); } catch (Throwable ex) { pending = ex; }
        try { B1Object.release(ctx, iterator); } catch (Throwable ex) { pending = B1Thrown.chain(ctx, ex, pending); }
        ctx.releaseObjectId(handle);
        return pending;
    }
}
