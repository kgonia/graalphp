package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.core.HeldValues;

import java.util.ArrayList;
import java.util.function.Consumer;

/**
 * Native state of a B1 SPL object (php-src's object handlers, not declared properties). {@code ctx} is the request
 * that owns the values so {@code free_obj} can release them. A copy is a separate state for {@code clone}.
 */
abstract class B1SplState implements HeldValues, AutoCloseable {
    final B1RequestContext ctx;

    B1SplState(B1RequestContext ctx) {
        this.ctx = ctx;
    }

    abstract B1SplState copy();

    B1SplState copyFor(B1InternalObject source, B1RequestContext.ClassDef cls) {
        return copy();
    }

    @Override
    public void heldValues(Consumer<Object> visit) {
    }

    @Override
    public void close() {
    }

    static void release(B1RequestContext ctx, Object value) {
        B1Object.release(ctx, value);
    }
}

/**
 * Backing state of {@code ArrayObject} and {@code ArrayIterator}: either an owned {@link B1Array} ({@code storage}),
 * another {@code ArrayObject}/{@code ArrayIterator} whose storage is shared indirectly ({@code other}, php-src's
 * {@code SPL_ARRAY_USE_OTHER}), or a plain {@link B1Object} whose public properties back the container
 * ({@code backingObject}).
 */
final class B1SplArrayState extends B1SplState {
    static final int STD_PROP_LIST = 1;
    static final int ARRAY_AS_PROPS = 2;
    static final int CHILD_ARRAYS_ONLY = 4;

    B1Array storage;
    B1InternalObject other;
    B1Object backingObject;
    int flags;
    /** Hash position of an ArrayIterator. ArrayObject leaves it at 0. */
    int index;
    String iteratorClass = "ArrayIterator";

    B1SplArrayState(B1RequestContext ctx) {
        super(ctx);
    }

    boolean initialized() {
        return storage != null || other != null || backingObject != null;
    }

    /** Follows {@code SPL_ARRAY_USE_OTHER} indirection to the owning array/object state. */
    B1SplArrayState root() {
        B1SplArrayState cur = this;
        int guard = 0;
        while (cur.other != null && cur.other.internal() instanceof B1SplArrayState next && guard++ < 64) {
            cur = next;
        }
        return cur;
    }

    /** Ensures the root {@link B1Array} is unshared and mutable before in-place mutation. */
    B1Array writableStorage(B1RequestContext ctx) {
        B1SplArrayState r = root();
        if (r.storage == null) return null;
        if (!r.storage.unique()) {
            B1Array copy = r.storage.writable();
            r.storage.release(ctx);
            r.storage = copy;
        }
        return r.storage;
    }

    @Override
    public void heldValues(Consumer<Object> visit) {
        visit.accept(storage);
        visit.accept(other);
        visit.accept(backingObject);
    }

    @Override
    public void close() {
        B1Array heldStorage = storage;
        B1InternalObject heldOther = other;
        B1Object heldObj = backingObject;
        storage = null;
        other = null;
        backingObject = null;
        Throwable pending = null;
        try {
            release(ctx, heldStorage);
        } catch (Throwable ex) {
            pending = ex;
        }
        try {
            release(ctx, heldOther);
        } catch (Throwable ex) {
            pending = B1Thrown.chain(ctx, ex, pending);
        }
        try {
            release(ctx, heldObj);
        } catch (Throwable ex) {
            pending = B1Thrown.chain(ctx, ex, pending);
        }
        B1Thrown.propagate(pending);
    }

    @Override
    B1SplArrayState copy() {
        return copyFor(null, null);
    }

    @Override
    B1SplArrayState copyFor(B1InternalObject source, B1RequestContext.ClassDef cls) {
        B1SplArrayState c = new B1SplArrayState(ctx);
        c.flags = flags;
        c.iteratorClass = iteratorClass;
        if (source != null && cls != null && cls.isA("arrayiterator")) {
            // php-src spl_array_object_clone: ArrayIterator shares the source's storage (USE_OTHER) and rewinds.
            c.other = (B1InternalObject) B1Object.retain(source);
            c.index = 0;
            return c;
        }
        B1SplArrayState r = root();
        if (r.backingObject != null) {
            c.backingObject = (B1Object) B1Object.retain(r.backingObject);
        } else if (r.storage != null) {
            c.storage = B1SplArrays.copyArray(ctx, r.storage);
        } else {
            c.storage = new B1Array(0);
        }
        c.index = 0;
        return c;
    }
}

/** By-reference {@code foreach ($ao as &$v)} cursor over an {@code ArrayObject} or {@code ArrayIterator}. */
final class B1SplArrayRefCursor extends B1Counted {
    final B1InternalObject holder;
    private final B1SplArrayState state;
    private final boolean syncIndex;
    private B1PropertyRefCursor propCursor;
    private int pos;
    private Object lastKey;

    B1SplArrayRefCursor(B1RequestContext ctx, B1InternalObject holder, B1SplArrayState state, boolean syncIndex) {
        this.holder = (B1InternalObject) B1Object.retain(holder);
        this.state = state;
        this.syncIndex = syncIndex;
        if (syncIndex) state.index = 0;
        B1SplArrayState r = state.root();
        if (r.backingObject != null) {
            this.propCursor = new B1PropertyRefCursor(ctx, r.backingObject);
        }
    }

    B1Ref next(B1RequestContext ctx) {
        if (propCursor != null) {
            B1Ref ref = propCursor.next(ctx);
            if (ref != null) lastKey = propCursor.name();
            return ref;
        }
        B1Array array = state.writableStorage(ctx);
        if (array == null || pos >= array.size()) return null;
        Object k = array.keyAt(pos++);
        if (syncIndex) state.index = pos;
        lastKey = k;
        return array.reference(ctx, k);
    }

    Object key() {
        return lastKey;
    }

    void visit(Consumer<Object> visit) {
        visit.accept(holder);
        if (propCursor != null) visit.accept(propCursor.object);
    }

    void release(B1RequestContext ctx) {
        Throwable pending = null;
        if (propCursor != null) {
            try {
                B1Object.release(ctx, propCursor.object);
            } catch (Throwable ex) {
                pending = ex;
            }
            propCursor = null;
        }
        try {
            B1Object.release(ctx, holder);
        } catch (Throwable ex) {
            pending = B1Thrown.chain(ctx, ex, pending);
        }
        B1Thrown.propagate(pending);
    }
}

/** {@code SplObjectStorage}: insertion-ordered object to info, keyed by {@code getHash}. */
final class B1SplObjectState extends B1SplState {
    static final class Item {
        Object obj;
        Object info;
        String hash;
    }

    final ArrayList<Item> items = new ArrayList<Item>();
    int index;

    B1SplObjectState(B1RequestContext ctx) {
        super(ctx);
    }

    @Override
    public void heldValues(Consumer<Object> visit) {
        for (int i = 0; i < items.size(); i++) {
            Item item = items.get(i);
            visit.accept(item.obj);
            visit.accept(item.info);
        }
    }

    @Override
    public void close() {
        Throwable pending = null;
        for (int i = 0; i < items.size(); i++) {
            Item item = items.get(i);
            Object o = item.obj;
            Object inf = item.info;
            item.obj = null;
            item.info = null;
            try {
                release(ctx, o);
            } catch (Throwable ex) {
                pending = B1Thrown.chain(ctx, ex, pending);
            }
            try {
                release(ctx, inf);
            } catch (Throwable ex) {
                pending = B1Thrown.chain(ctx, ex, pending);
            }
        }
        items.clear();
        B1Thrown.propagate(pending);
    }

    @Override
    B1SplObjectState copy() {
        B1SplObjectState c = new B1SplObjectState(ctx);
        for (int i = 0; i < items.size(); i++) {
            Item item = items.get(i);
            Item n = new Item();
            n.obj = B1Object.retain(item.obj);
            n.info = B1Object.retain(item.info);
            n.hash = item.hash;
            c.items.add(n);
        }
        c.index = 0;
        return c;
    }
}

/** {@code SplDoublyLinkedList} and its stack/queue subclasses. */
final class B1SplListState extends B1SplState {
    static final int IT_MODE_DELETE = 1;
    static final int IT_MODE_LIFO = 2;
    /** Frozen LIFO/FIFO direction bit set by SplQueue and SplStack. */
    static final int IT_MODE_FIX = 4;
    static final int IT_MODE_QUEUE = IT_MODE_FIX;
    static final int IT_MODE_STACK = IT_MODE_LIFO | IT_MODE_FIX;

    final ArrayList<Object> values = new ArrayList<Object>();
    int mode;
    int index;

    B1SplListState(B1RequestContext ctx, int mode) {
        super(ctx);
        this.mode = mode;
    }

    boolean lifo() {
        return (mode & IT_MODE_LIFO) != 0;
    }

    boolean delete() {
        return (mode & IT_MODE_DELETE) != 0;
    }

    @Override
    public void heldValues(Consumer<Object> visit) {
        for (int i = 0; i < values.size(); i++) visit.accept(values.get(i));
    }

    @Override
    public void close() {
        Throwable pending = null;
        for (int i = values.size() - 1; i >= 0; i--) {
            Object val = values.get(i);
            try {
                release(ctx, val);
            } catch (Throwable ex) {
                pending = B1Thrown.chain(ctx, ex, pending);
            }
        }
        values.clear();
        B1Thrown.propagate(pending);
    }

    @Override
    B1SplListState copy() {
        B1SplListState c = new B1SplListState(ctx, mode);
        for (int i = 0; i < values.size(); i++) c.values.add(B1Object.retain(values.get(i)));
        c.index = index;
        return c;
    }
}

/** An iterator that wraps another ({@code IteratorIterator} and subclasses). */
class B1SplIterState extends B1SplState {
    B1Object inner;

    B1SplIterState(B1RequestContext ctx) {
        super(ctx);
    }

    @Override
    public void heldValues(Consumer<Object> visit) {
        visit.accept(inner);
    }

    @Override
    public void close() {
        B1Object held = inner;
        inner = null;
        release(ctx, held);
    }

    @Override
    B1SplIterState copy() {
        B1SplIterState c = new B1SplIterState(ctx);
        c.inner = (B1Object) B1Object.retain(inner);
        return c;
    }
}

/**
 * {@code RegexIterator} and {@code RecursiveRegexIterator} (spl_dual_it's u.regex): the pattern, mode and flags, and
 * the element accept() made in GET_MATCH, ALL_MATCHES, SPLIT or REPLACE mode, which current() (or with USE_KEY
 * and REPLACE, key()) returns in place of the inner iterator's until the next rewind or next.
 */
final class B1SplRegexState extends B1SplIterState {
    static final int MATCH = 0, GET_MATCH = 1, ALL_MATCHES = 2, SPLIT = 3, REPLACE = 4;
    static final long USE_KEY = 1, INVERT_MATCH = 2;
    B1Bytes regex;
    long mode, flags, pregFlags;
    /** pregFlags apply (php-src's use_flags: five constructor arguments, or setPregFlags()). */
    boolean useFlags;
    boolean hasCurrent, hasKey;
    Object current, key;

    B1SplRegexState(B1RequestContext ctx) {
        super(ctx);
    }

    /** spl_dual_it_fetch's fresh element: what accept() made is dropped. */
    void clearMade() {
        Object c = hasCurrent ? current : null, k = hasKey ? key : null;
        hasCurrent = hasKey = false;
        current = key = null;
        Throwable pending = null;
        try { release(ctx, c); } catch (Throwable ex) { pending = ex; }
        try { release(ctx, k); } catch (Throwable ex) { pending = B1Thrown.chain(ctx, ex, pending); }
        B1Thrown.propagate(pending);
    }

    @Override
    public void heldValues(Consumer<Object> visit) {
        super.heldValues(visit);
        if (hasCurrent) visit.accept(current);
        if (hasKey) visit.accept(key);
    }

    @Override
    public void close() {
        Throwable pending = null;
        try { clearMade(); } catch (Throwable ex) { pending = ex; }
        try { super.close(); } catch (Throwable ex) { pending = B1Thrown.chain(ctx, ex, pending); }
        B1Thrown.propagate(pending);
    }

    @Override
    B1SplRegexState copy() {
        B1SplRegexState c = new B1SplRegexState(ctx);
        c.inner = (B1Object) B1Object.retain(inner);
        c.regex = regex;
        c.mode = mode;
        c.flags = flags;
        c.pregFlags = pregFlags;
        c.useFlags = useFlags;
        c.hasCurrent = hasCurrent;
        c.current = B1Object.retain(current);
        c.hasKey = hasKey;
        c.key = B1Object.retain(key);
        return c;
    }
}

/** {@code CallbackFilterIterator}: the wrapped iterator plus its predicate. */
final class B1SplCallbackState extends B1SplIterState {
    Object callback;

    B1SplCallbackState(B1RequestContext ctx) {
        super(ctx);
    }

    @Override
    public void heldValues(Consumer<Object> visit) {
        super.heldValues(visit);
        visit.accept(callback);
    }

    @Override
    public void close() {
        Object cb = callback;
        callback = null;
        Throwable pending = null;
        try {
            super.close();
        } catch (Throwable ex) {
            pending = ex;
        }
        try {
            release(ctx, cb);
        } catch (Throwable ex) {
            pending = B1Thrown.chain(ctx, ex, pending);
        }
        B1Thrown.propagate(pending);
    }

    @Override
    B1SplCallbackState copy() {
        B1SplCallbackState c = new B1SplCallbackState(ctx);
        c.inner = (B1Object) B1Object.retain(inner);
        c.callback = B1Object.retain(callback);
        return c;
    }
}

/** {@code AppendIterator}. */
final class B1SplAppendState extends B1SplState {
    /** Backing ArrayIterator exposed by {@code getArrayIterator()}. */
    B1InternalObject arrayIter;
    final ArrayList<B1Object> iterators = new ArrayList<B1Object>();
    int index;
    boolean valid;

    B1SplAppendState(B1RequestContext ctx) {
        super(ctx);
    }

    @Override
    public void heldValues(Consumer<Object> visit) {
        visit.accept(arrayIter);
        for (int i = 0; i < iterators.size(); i++) visit.accept(iterators.get(i));
    }

    @Override
    public void close() {
        B1InternalObject ai = arrayIter;
        arrayIter = null;
        Throwable pending = null;
        try {
            release(ctx, ai);
        } catch (Throwable ex) {
            pending = ex;
        }
        for (int i = 0; i < iterators.size(); i++) {
            try {
                release(ctx, iterators.get(i));
            } catch (Throwable ex) {
                pending = B1Thrown.chain(ctx, ex, pending);
            }
        }
        iterators.clear();
        B1Thrown.propagate(pending);
    }

    @Override
    B1SplAppendState copy() {
        B1SplAppendState c = new B1SplAppendState(ctx);
        for (int i = 0; i < iterators.size(); i++) c.iterators.add((B1Object) B1Object.retain(iterators.get(i)));
        c.index = index;
        c.valid = valid;
        return c;
    }
}

/** {@code LimitIterator}. */
final class B1SplLimitState extends B1SplIterState {
    int offset;
    int limit = -1;
    int position;

    B1SplLimitState(B1RequestContext ctx) {
        super(ctx);
    }

    @Override
    B1SplLimitState copy() {
        B1SplLimitState c = new B1SplLimitState(ctx);
        c.inner = (B1Object) B1Object.retain(inner);
        c.offset = offset;
        c.limit = limit;
        c.position = position;
        return c;
    }
}

/** {@code RecursiveIteratorIterator}. */
final class B1SplRecState extends B1SplState {
    static final int LEAVES_ONLY = 0;
    static final int SELF_FIRST = 1;
    static final int CHILD_FIRST = 2;
    static final int CATCH_GET_CHILD = 16;

    static final int RS_NEXT = 0;
    static final int RS_TEST = 1;
    static final int RS_SELF = 2;
    static final int RS_CHILD = 3;
    static final int RS_START = 4;

    static final class Level {
        B1Object it;
        int state;

        Level(B1Object it, int state) {
            this.it = it;
            this.state = state;
        }
    }

    B1Object root;
    final ArrayList<Level> stack = new ArrayList<Level>();
    int mode;
    int flags;
    /** Negative means unset: {@code getMaxDepth} is {@code false}. */
    int maxDepth = -1;
    boolean positioned;
    boolean inIteration;

    B1SplRecState(B1RequestContext ctx) {
        super(ctx);
    }

    B1Object currentSub() {
        return stack.isEmpty() ? root : stack.get(stack.size() - 1).it;
    }

    @Override
    public void heldValues(Consumer<Object> visit) {
        visit.accept(root);
        for (int i = 0; i < stack.size(); i++) visit.accept(stack.get(i).it);
    }

    @Override
    public void close() {
        Throwable pending = null;
        try {
            clear();
        } catch (Throwable ex) {
            pending = ex;
        }
        B1Object held = root;
        root = null;
        try {
            release(ctx, held);
        } catch (Throwable ex) {
            pending = B1Thrown.chain(ctx, ex, pending);
        }
        B1Thrown.propagate(pending);
    }

    void clear() {
        Throwable pending = null;
        for (int i = stack.size() - 1; i >= 0; i--) {
            try {
                release(ctx, stack.get(i).it);
            } catch (Throwable ex) {
                pending = B1Thrown.chain(ctx, ex, pending);
            }
        }
        stack.clear();
        positioned = false;
        inIteration = false;
        B1Thrown.propagate(pending);
    }

    @Override
    B1SplRecState copy() {
        B1SplRecState c = new B1SplRecState(ctx);
        c.root = (B1Object) B1Object.retain(root);
        c.mode = mode;
        c.flags = flags;
        c.maxDepth = maxDepth;
        return c;
    }
}

/** {@code SplFileInfo}. */
class B1SplFileState extends B1SplState {
    /** Path as constructed (trailing slashes stripped). Directory iterators rewrite it to the current entry. */
    String path;
    String filename;

    B1SplFileState(B1RequestContext ctx, String path) {
        super(ctx);
        String stripped = B1SplFiles.stripTrailingSlash(path);
        this.path = stripped;
        this.filename = B1SplFiles.baseName(stripped);
    }

    @Override
    B1SplFileState copy() {
        B1SplFileState c = new B1SplFileState(ctx, path);
        c.filename = filename;
        return c;
    }
}

/** {@code DirectoryIterator} and its filesystem subclasses. */
final class B1SplDirState extends B1SplFileState {
    final ArrayList<String> names = new ArrayList<String>();
    String directory;
    String subPath = "";
    int flags;
    int index;
    boolean opened;

    B1SplDirState(B1RequestContext ctx, String path, int flags) {
        super(ctx, path);
        this.directory = B1SplFiles.stripTrailingSlash(path);
        this.flags = flags;
    }

    @Override
    B1SplDirState copy() {
        B1SplDirState c = new B1SplDirState(ctx, directory, flags);
        c.names.addAll(names);
        c.subPath = subPath;
        c.index = index;
        c.opened = opened;
        c.path = path;
        c.filename = filename;
        return c;
    }
}
