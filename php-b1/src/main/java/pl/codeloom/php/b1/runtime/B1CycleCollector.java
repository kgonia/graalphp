package pl.codeloom.php.b1.runtime;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * Bacon-Rajan trial deletion. Trial counts never change live owners while PHP destructors run.
 * <p>
 * zend_gc buffers every array and object dropped to a non-zero count. A node holding nothing counted that is no
 * WeakMap key has no edge, so it can't lie on a cycle: it isn't buffered, it only gets a stamp of where zend_gc
 * would have buffered it ({@link #scalarDropped}). A collection takes such a node as a root at its stamp when it
 * meets it in the graph, so the garbage keeps the order the full buffer gives it (destructors, freed handles). A
 * collection ends the stamps given before it, as zend_gc's run empties its buffer.
 * <p>
 * The graph phases keep a node's graph index in the node ({@link B1Counted#gcState}) and its trial count in arrays
 * reused from run to run: a run allocates no per-node objects.
 */
final class B1CycleCollector {
    /**
     * Automatic collection at this many possible roots. It stays fixed: when the collector runs is free to differ
     * from zend_gc, whose adaptive threshold (up to 1,000,000) would let a worker keep ~100 requests of garbage, and
     * a B1 root holds far more memory than a zval.
     */
    static final int THRESHOLD = 10_000;
    private static final int DONE = Integer.MIN_VALUE, QUEUED = Integer.MIN_VALUE + 1, ORDERED = Integer.MIN_VALUE + 2;
    /** Scratch arrays above this many slots are let go after a run. */
    private static final int KEEP = 1 << 16;

    /** Possible roots in insertion order. A removed root leaves a null hole that compaction reclaims. */
    private B1GcNode[] buffer = new B1GcNode[64];
    /** Each buffered root's stamp: its place in zend_gc's buffer. */
    private long[] stamps = new long[64];
    private int used, live;
    private boolean active;
    /** The last stamp given. */
    private long clock;
    /** The last stamp given before the current collection epoch: a node's stamp above it is this epoch's (read by
     * B1Object#drop, which skips a scalar node stamped already). */
    long epoch;
    /** The newest stamp buffered this epoch; whether a root came in with an older one (an earlier scalar drop). */
    private long newest;
    private boolean unordered;

    // A run's graph: node i, its stamp (0: none; a second pass keeps its state there), its trial count or mark.
    private B1GcNode[] nodes = new B1GcNode[64];
    private long[] saved = new long[64];
    private int[] marks = new int[64];
    private int[] queue = new int[64];
    private int size;
    /** The request whose run this is (WeakMap entries), and the stamps valid in its discovery. */
    private B1RequestContext running;
    private long validAfter;
    /** The WeakMap entries whose count a trial took back (only while weak objects exist). */
    private java.util.Set<B1WeakClasses.MapEntry> taken;

    private final Consumer<Object> reach = value -> {
        if (value instanceof B1GcNode child && index(child) < 0 && B1GcNode.count(child) > 0) {
            long state = B1GcNode.state(child);
            add(child, state > validAfter ? state : 0);
        }
    };
    private final BiConsumer<Object, B1WeakClasses.MapEntry> reachEntry = (other, entry) -> reach.accept(entry.value);
    private final Consumer<Object> decrement = value -> {
        int child = index(value);
        if (child >= 0) marks[child]--;
    };
    private final BiConsumer<Object, B1WeakClasses.MapEntry> takeEntry = (other, entry) -> {
        int child = index(entry.value);
        if (child >= 0 && taken.add(entry)) marks[child]--;
    };
    private int tail;
    private final Consumer<Object> enliven = value -> {
        int child = index(value);
        if (child >= 0 && marks[child] > QUEUED) { marks[child] = QUEUED; queue[tail++] = child; }
    };
    /** An entry's value is live through it once its other side (the map or the key) is: outside the graph, or done. */
    private final BiConsumer<Object, B1WeakClasses.MapEntry> enlivenEntry = (other, entry) -> {
        int peer = index(other);
        if (peer < 0 || marks[peer] == DONE) enliven.accept(entry.value);
    };
    private final Consumer<Object> order = value -> {
        int child = index(value);
        if (child >= 0 && marks[child] != DONE && marks[child] != ORDERED) { marks[child] = ORDERED; queue[tail++] = child; }
    };
    private final BiConsumer<Object, B1WeakClasses.MapEntry> orderEntry = (other, entry) -> order.accept(entry.value);

    /** A node's count dropped to count (> 0: a possible root), or it went (0). Callers check the node's state. */
    void dropped(B1RequestContext ctx, B1GcNode node, int count) {
        long state = B1GcNode.state(node);
        if (count <= 0) {
            if (state < 0) { buffer[(int) (-state - 1)] = null; live--; }
            B1GcNode.state(node, 0);
            return;
        }
        if (state < 0) return;
        long stamp = state > epoch ? state : ++clock;
        if (stamp < newest) unordered = true;
        else newest = stamp;
        if (used == buffer.length) {
            if (live < used / 2) {
                int to = 0;
                for (int i = 0; i < used; i++) {
                    B1GcNode n = buffer[i];
                    if (n == null) continue;
                    buffer[to] = n;
                    stamps[to] = stamps[i];
                    B1GcNode.state(n, -(to + 1));
                    to++;
                }
                Arrays.fill(buffer, to, used, null);
                used = to;
            } else {
                buffer = Arrays.copyOf(buffer, buffer.length * 2);
                stamps = Arrays.copyOf(stamps, buffer.length);
            }
        }
        buffer[used] = node;
        stamps[used] = stamp;
        B1GcNode.state(node, -(used + 1));
        used++;
        live++;
        if (live >= THRESHOLD && !active) collect(ctx);
    }

    /**
     * A node holding nothing counted (no WeakMap key either) dropped to a non-zero count: zend_gc would buffer it
     * here. It has no edge, so it only keeps the first such stamp of the epoch; a collection that meets it in the
     * graph roots it there.
     */
    void scalarDropped(B1Counted node) {
        long state = node.gcState;
        if (state >= 0 && state <= epoch) node.gcState = ++clock;
    }

    int rootCount() { return live; }

    String describeRoots(int limit) {
        StringBuilder sb = new StringBuilder("[");
        int shown = 0;
        for (int i = 0; i < used && shown < limit; i++) {
            B1GcNode node = buffer[i];
            if (node == null) continue;
            if (shown++ > 0) sb.append(", ");
            String kind = node instanceof B1Object obj ? obj.definition().name()
                    : node instanceof B1Array ? "B1Array"
                    : node instanceof B1Closure ? "B1Closure" : "B1Ref";
            sb.append(kind).append("(rc=").append(B1GcNode.count(node)).append(')');
        }
        if (live > shown) sb.append(", ... +").append(live - shown).append(" more");
        return sb.append(']').toString();
    }

    /** Index of value in the run's graph, or -1. */
    private int index(Object value) {
        if (!(value instanceof B1GcNode) || !(value instanceof B1Counted node)) return -1;
        long state = node.gcState;
        return state >= 0 && state < size && nodes[(int) state] == value ? (int) state : -1;
    }
    private void add(B1GcNode node, long stamp) {
        if (size == nodes.length) {
            int capacity = size * 2;
            nodes = Arrays.copyOf(nodes, capacity);
            saved = Arrays.copyOf(saved, capacity);
            marks = Arrays.copyOf(marks, capacity);
            queue = Arrays.copyOf(queue, capacity);
        }
        nodes[size] = node;
        saved[size] = stamp;
        B1GcNode.state(node, size);
        size++;
    }
    /** Ends a run's graph: its nodes get state (their saved one when restore), the scratch lets them go. */
    private void release(boolean restore) {
        for (int i = 0; i < size; i++) {
            B1GcNode.state(nodes[i], restore ? saved[i] : 0);
            nodes[i] = null;
        }
        size = 0;
        if (nodes.length > KEEP) {
            nodes = new B1GcNode[64];
            saved = new long[64];
            marks = new int[64];
            queue = new int[64];
        }
    }
    /** The stamps given so far end, as zend_gc's run empties its buffer. */
    private void endEpoch() {
        epoch = clock;
        newest = 0;
        unordered = false;
    }

    /**
     * Trial deletion over the graph: marks[i] ends DONE for a live node, else the node is garbage. A WeakMap entry's
     * value is an ephemeron: the entry's one count on it is taken back once (from the map or the key, whichever the
     * graph has), and it is live through the entry only when the map and the key both are; a map or key outside the
     * graph is live (zend_gc's black).
     */
    private void trial(int protection, boolean weak) {
        for (int i = 0; i < size; i++) marks[i] = B1GcNode.count(nodes[i]) - protection;
        for (int i = 0; i < size; i++) B1GcNode.edges(nodes[i], decrement);
        if (weak) {
            taken = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
            for (int i = 0; i < size; i++) B1WeakClasses.ephemerons(running, nodes[i], takeEntry);
            taken = null;
        }
        tail = 0;
        for (int i = 0; i < size; i++) if (marks[i] > 0) { marks[i] = QUEUED; queue[tail++] = i; }
        for (int head = 0; head < tail; head++) {
            int i = queue[head];
            marks[i] = DONE;
            B1GcNode.edges(nodes[i], enliven);
            // the entries whose other side is live already: their values are live (the fixed point of both orders)
            if (weak) B1WeakClasses.ephemerons(running, nodes[i], enlivenEntry);
        }
    }

    long collect(B1RequestContext ctx) {
        if (active) return 0;
        if (live == 0) { endEpoch(); return 0; }
        active = true;
        try {
            running = ctx;
            validAfter = epoch;
            for (int i = 0; i < used; i++) if (buffer[i] != null) add(buffer[i], stamps[i]);
            Arrays.fill(buffer, 0, used, null);
            used = live = 0;
            int roots = size;
            // the nodes reachable from the roots, breadth first; a WeakMap entry's value is reached from the map
            // and from the key alike (zend_gc's mark_grey of both)
            boolean weak = B1WeakClasses.active(ctx);
            for (int i = 0; i < size; i++) {
                B1GcNode.edges(nodes[i], reach);
                if (weak) B1WeakClasses.ephemerons(ctx, nodes[i], reachEntry);
            }
            trial(0, weak);
            ArrayList<B1GcNode> white = ordered(roots, weak);
            release(false);
            endEpoch();
            return collectWhite(ctx, white);
        } finally {
            active = false;
            running = null;
        }
    }

    /**
     * The garbage in the order zend_gc's buffer gives it: its roots in stamp order, then what they reach breadth
     * first. Without an earlier-stamped root in the garbage that is the graph's own order.
     */
    private ArrayList<B1GcNode> ordered(int roots, boolean weak) {
        int garbage = 0, rooted = 0;
        boolean reorder = unordered;
        for (int i = 0; i < size; i++) {
            if (marks[i] == DONE) continue;
            garbage++;
            if (saved[i] != 0) rooted++;
            if (i >= roots && saved[i] != 0) reorder = true;
        }
        ArrayList<B1GcNode> white = new ArrayList<>(garbage);
        if (!reorder) {
            for (int i = 0; i < size; i++) if (marks[i] != DONE) white.add(nodes[i]);
            return white;
        }
        int[] starts = new int[rooted];
        int n = 0;
        for (int i = 0; i < size; i++) if (marks[i] != DONE && saved[i] != 0) starts[n++] = i;
        sortByStamp(starts);
        tail = 0;
        for (int start : starts) { marks[start] = ORDERED; queue[tail++] = start; }
        for (int head = 0; head < tail; head++) {
            int i = queue[head];
            B1GcNode.edges(nodes[i], order);
            if (weak) B1WeakClasses.ephemerons(running, nodes[i], orderEntry);
        }
        for (int i = 0; i < tail; i++) white.add(nodes[queue[i]]);
        // every garbage node is reached from a garbage root; kept in graph order should one not be
        for (int i = 0; i < size; i++) if (marks[i] != DONE && marks[i] != ORDERED) white.add(nodes[i]);
        return white;
    }
    /** Sorts graph indices by their stamps (all distinct). */
    private void sortByStamp(int[] indices) {
        int[] scratch = new int[indices.length];
        for (int width = 1; width < indices.length; width *= 2) {
            for (int lo = 0; lo < indices.length; lo += 2 * width) {
                int mid = Math.min(lo + width, indices.length), hi = Math.min(lo + 2 * width, indices.length);
                int a = lo, b = mid, k = lo;
                while (a < mid && b < hi) scratch[k++] = saved[indices[a]] <= saved[indices[b]] ? indices[a++] : indices[b++];
                while (a < mid) scratch[k++] = indices[a++];
                while (b < hi) scratch[k++] = indices[b++];
            }
            System.arraycopy(scratch, 0, indices, 0, indices.length);
        }
    }

    /** Trial deletion over graph (in its order): the garbage among it, in that order. Node states are kept. */
    private ArrayList<B1GcNode> garbage(ArrayList<B1GcNode> graph, int protection) {
        for (B1GcNode node : graph) add(node, B1GcNode.state(node));
        trial(protection, B1WeakClasses.active(running));
        ArrayList<B1GcNode> result = new ArrayList<>();
        for (int i = 0; i < size; i++) if (marks[i] != DONE) result.add(nodes[i]);
        release(true);
        return result;
    }

    private long collectWhite(B1RequestContext ctx, ArrayList<B1GcNode> white) {
        // A destructor can sever peers' last edges while the batch is being visited.
        for (B1GcNode node : white) B1Object.retain(node);
        Throwable pending = null;
        long collected = 0;
        for (B1GcNode node : white) {
            if (node instanceof B1Object object) {
                try { object.destruct(ctx); }
                catch (Throwable ex) { pending = B1Thrown.chain(ctx,ex,pending); }
            }
        }
        // Remove the collector's protection from trial counts before testing for resurrection.
        ArrayList<B1GcNode> garbage = garbage(white, 1);
        // A pinned object keeps its scalar properties, references among them (typed or once referenced): those stay
        // bound until its unpinned() frees them. The references are cleared after every container, since one can
        // come before its object (a root of its own).
        java.util.Set<B1Ref> kept = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        boolean weak = B1WeakClasses.active(ctx);
        for (B1GcNode node : garbage) {
            try {
                switch (node) {
                    case B1Array array -> array.clear(ctx);
                    case B1Closure closure -> {
                        if (weak) B1WeakClasses.leaveMaps(ctx, closure);
                        closure.clear(ctx);
                    }
                    case B1Object object -> {
                        // free_obj's zend_weakrefs_notify: a garbage key leaves its WeakMaps, their values released
                        if (weak) B1WeakClasses.leaveMaps(ctx, object);
                        object.clearGarbage(ctx, kept);
                    }
                    case B1Ref ref -> { }
                }
            } catch (Throwable ex) { pending = B1Thrown.chain(ctx,ex,pending); }
            if (!(node instanceof B1Ref)) collected++;
        }
        for (B1GcNode node : garbage) {
            if (!(node instanceof B1Ref ref) || kept.contains(ref)) continue;
            try { ref.clear(ctx); }
            catch (Throwable ex) { pending = B1Thrown.chain(ctx,ex,pending); }
        }
        for (B1GcNode node : white) {
            try { B1Object.release(ctx,node); }
            catch (Throwable ex) { pending = B1Thrown.chain(ctx,ex,pending); }
        }
        B1Thrown.propagate(pending);
        return collected;
    }
}
