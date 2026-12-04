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

/** Shared array storage of {@code ArrayObject} and {@code ArrayIterator}. */
final class B1SplArrayState extends B1SplState {
    static final int STD_PROP_LIST = 1;
    static final int ARRAY_AS_PROPS = 2;
    static final int CHILD_ARRAYS_ONLY = 4;

    B1Array storage;
    int flags;
    /** Hash position of an ArrayIterator. ArrayObject leaves it at 0. */
    int index;
    String iteratorClass = "ArrayIterator";

    B1SplArrayState(B1RequestContext ctx) {
        super(ctx);
    }

    @Override
    public void heldValues(Consumer<Object> visit) {
        visit.accept(storage);
    }

    @Override
    public void close() {
        B1Array held = storage;
        storage = null;
        release(ctx, held);
    }

    @Override
    B1SplArrayState copy() {
        B1SplArrayState c = new B1SplArrayState(ctx);
        c.storage = B1SplArrays.copyArray(ctx, storage);
        c.flags = flags;
        // ArrayIterator's clone is a new iterator: PHP rewinds it instead of keeping the source position.
        c.index = 0;
        c.iteratorClass = iteratorClass;
        return c;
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
        for (int i = 0; i < items.size(); i++) {
            Item item = items.get(i);
            release(ctx, item.obj);
            release(ctx, item.info);
            item.obj = null;
            item.info = null;
        }
        items.clear();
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
        c.index = index;
        return c;
    }
}

/** {@code SplDoublyLinkedList} and its stack/queue subclasses. */
final class B1SplListState extends B1SplState {
    static final int IT_MODE_DELETE = 1;
    static final int IT_MODE_LIFO = 2;
    /** SplQueue's constructor mode. The bit is not DELETE or LIFO; iteration ignores it. */
    static final int IT_MODE_QUEUE = 4;
    /** SplStack's constructor mode: LIFO plus the queue bit above. */
    static final int IT_MODE_STACK = 6;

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
        for (int i = 0; i < values.size(); i++) release(ctx, values.get(i));
        values.clear();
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
        super.close();
        release(ctx, cb);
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
    final ArrayList<B1Object> iterators = new ArrayList<B1Object>();
    int index;

    B1SplAppendState(B1RequestContext ctx) {
        super(ctx);
    }

    @Override
    public void heldValues(Consumer<Object> visit) {
        for (int i = 0; i < iterators.size(); i++) visit.accept(iterators.get(i));
    }

    @Override
    public void close() {
        for (int i = 0; i < iterators.size(); i++) release(ctx, iterators.get(i));
        iterators.clear();
    }

    @Override
    B1SplAppendState copy() {
        B1SplAppendState c = new B1SplAppendState(ctx);
        for (int i = 0; i < iterators.size(); i++) c.iterators.add((B1Object) B1Object.retain(iterators.get(i)));
        c.index = index;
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
    static final int FRESH = 0;
    static final int YIELDED = 1;
    static final int KIDS = 2;
    static final int DONE = 3;

    static final class Level {
        B1Object it;
        int phase;

        Level(B1Object it, int phase) {
            this.it = it;
            this.phase = phase;
        }
    }

    B1Object root;
    final ArrayList<Level> stack = new ArrayList<Level>();
    int mode;
    /** Negative means unset: {@code getMaxDepth} is {@code false}. */
    int maxDepth = -1;
    boolean positioned;

    B1SplRecState(B1RequestContext ctx) {
        super(ctx);
    }

    int baseMode() {
        return mode & ~CATCH_GET_CHILD;
    }

    @Override
    public void heldValues(Consumer<Object> visit) {
        visit.accept(root);
        for (int i = 0; i < stack.size(); i++) visit.accept(stack.get(i).it);
    }

    @Override
    public void close() {
        clear();
        B1Object held = root;
        root = null;
        release(ctx, held);
    }

    void clear() {
        for (int i = 0; i < stack.size(); i++) release(ctx, stack.get(i).it);
        stack.clear();
        positioned = false;
    }

    @Override
    B1SplRecState copy() {
        B1SplRecState c = new B1SplRecState(ctx);
        c.root = (B1Object) B1Object.retain(root);
        c.mode = mode;
        c.maxDepth = maxDepth;
        return c;
    }
}

/** {@code SplFileInfo}. */
class B1SplFileState extends B1SplState {
    /** Path as constructed (not resolved). Directory iterators rewrite it to the current entry. */
    String path;
    String filename;

    B1SplFileState(B1RequestContext ctx, String path) {
        super(ctx);
        this.path = path;
        this.filename = B1SplFiles.baseName(path);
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
    int flags;
    int index;

    B1SplDirState(B1RequestContext ctx, String path, int flags) {
        super(ctx, path);
        this.directory = path;
        this.flags = flags;
    }

    @Override
    B1SplDirState copy() {
        B1SplDirState c = new B1SplDirState(ctx, directory, flags);
        c.names.addAll(names);
        c.index = index;
        c.path = path;
        c.filename = filename;
        return c;
    }
}
