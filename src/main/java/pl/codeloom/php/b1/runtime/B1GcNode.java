package pl.codeloom.php.b1.runtime;

import java.util.function.Consumer;

/** The shadow RC graph includes reference cells. Two bindings share one edge to their value. */
sealed interface B1GcNode permits B1Array, B1Closure, B1Object, B1Ref {
    static void markRoot(B1GcNode node, boolean inGcRoots) {
        ((B1Counted) node).inGcRoots = inGcRoots;
    }
    static int slot(B1GcNode node) {
        return ((B1Counted) node).gcSlot;
    }
    static void slot(B1GcNode node, int slot) {
        ((B1Counted) node).gcSlot = slot;
    }
    static int count(B1GcNode node) {
        if (node instanceof B1Array a) return a.gcCount();
        if (node instanceof B1Object o) return o.gcCount();
        if (node instanceof B1Closure c) return c.gcCount();
        return ((B1Ref) node).gcCount();
    }
    static void edges(B1GcNode node, Consumer<Object> visit) {
        if (node instanceof B1Array a) a.gcEdges(visit);
        else if (node instanceof B1Object o) o.gcEdges(visit);
        else if (node instanceof B1Closure c) c.gcEdges(visit);
        else visit.accept(((B1Ref) node).get());
    }
}
