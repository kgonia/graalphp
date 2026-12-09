package pl.codeloom.php.b1;

import java.util.Arrays;
import java.util.concurrent.ConcurrentHashMap;

/** Dense ids of folded symbol names (functions, methods, classes, properties, globals) for one code cache, or for
 * one request context without a cache. Linked hidden classes carry the ids of the registry they were emitted with,
 * and every context running them resolves those ids through its own tables. A registry lives as long as its cache
 * (or context): a retired cache takes its ids with it.
 * <p>Besides the shared name ids, a registry numbers a few kinds of call-site keys densely and separately (global
 * constant reads, literal class constant reads, literal static method calls, declared type texts), so the per-request
 * tables indexed by them stay as small as the code that uses them. Each id resolves back to its key: a miss reads
 * what it links from the registry, and the emitted call passes only the id. */
public final class B1Symbols {
    private final ConcurrentHashMap<String,Integer> ids = new ConcurrentHashMap<>();
    /** The folded name of each id (published whole after it is written: a reader with an id sees its name). */
    private volatile String[] names = new String[256];

    public int of(String folded) {
        Integer id = ids.get(folded);
        if (id != null) return id;
        synchronized (ids) {
            id = ids.get(folded);
            if (id != null) return id;
            int next = ids.size();
            String[] n = names;
            if (next >= n.length) n = Arrays.copyOf(n, next * 2);
            n[next] = folded;
            names = n;
            ids.put(folded, next);
            return next;
        }
    }
    public int size() { return ids.size(); }
    /** The folded name id stands for. */
    public String name(int id) { return names[id]; }

    /** A global constant read: name as code wrote it; fallback the global name an unqualified read in a namespace
     * falls back to, else null. */
    public record ConstantKey(String name, String fallback) {}
    /** A literal class constant read, Class::NAME (cls as written, not self, parent or static). */
    public record ClassConstantKey(String cls, String name) {}
    /** A literal static method call, Class::method() (cls and method as written, and the method folded). */
    public record StaticMethodKey(String cls, String method, String lowerMethod) {}

    private final Keys constants = new Keys(), classConstants = new Keys(), staticMethods = new Keys(), types = new Keys();

    public int ofConstant(String name, String fallback) { return constants.of(new ConstantKey(name, fallback)); }
    public ConstantKey constant(int id) { return (ConstantKey) constants.key(id); }
    public int ofClassConstant(String cls, String name) { return classConstants.of(new ClassConstantKey(cls, name)); }
    public ClassConstantKey classConstant(int id) { return (ClassConstantKey) classConstants.key(id); }
    public int ofStaticMethod(String cls, String method, String lowerMethod) {
        return staticMethods.of(new StaticMethodKey(cls, method, lowerMethod));
    }
    public StaticMethodKey staticMethod(int id) { return (StaticMethodKey) staticMethods.key(id); }
    /** A declared type's text (a parameter's, a return type). */
    public int ofType(String text) { return types.of(text); }
    public String type(int id) { return (String) types.key(id); }

    /** One kind's dense ids and their keys. */
    private static final class Keys {
        private final ConcurrentHashMap<Object,Integer> ids = new ConcurrentHashMap<>();
        private volatile Object[] keys = new Object[32];
        int of(Object key) {
            Integer id = ids.get(key);
            if (id != null) return id;
            synchronized (this) {
                id = ids.get(key);
                if (id != null) return id;
                int next = ids.size();
                Object[] k = keys;
                if (next >= k.length) k = Arrays.copyOf(k, next * 2);
                k[next] = key;
                keys = k;
                ids.put(key, next);
                return next;
            }
        }
        Object key(int id) { return keys[id]; }
    }
}
