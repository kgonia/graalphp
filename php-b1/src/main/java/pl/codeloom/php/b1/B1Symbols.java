package pl.codeloom.php.b1;

import java.util.Arrays;
import java.util.concurrent.ConcurrentHashMap;

/** Dense ids of folded symbol names (functions, methods, classes, properties, globals) for one code cache, or for
 * one request context without a cache. Linked hidden classes carry the ids of the registry they were emitted with,
 * and every context running them resolves those ids through its own tables. A registry lives as long as its cache
 * (or context): a retired cache takes its ids with it.
 * <p>Besides the shared name ids, a registry numbers a few kinds of call-site keys densely and separately (global
 * constant reads, class constant reads, static method calls, static property accesses, declared type texts), so the
 * per-request tables indexed by them stay as small as the code that uses them. Each id resolves back to its key: a
 * miss reads what it links from the registry, and the emitted call passes only the id.
 * <p>A class key names a class as code wrote it (self and parent too, for a static call). Its scope is null, or the
 * site's class scope when that is fixed: a method of a class that is no trait (not a closure, not an anonymous
 * class's), at a site naming self, parent or that class itself, where scope is that class, folded. Such a site runs
 * in that scope only, so its id is its own: the same self::NAME in two classes is two keys. */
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
    /** A class constant read, Class::NAME (cls as written, not static; scope the site's fixed scope, else null). */
    public record ClassConstantKey(String cls, String name, String scope) {
        public ClassConstantKey(String cls, String name) { this(cls, name, null); }
    }
    /** A static method call, Class::method() (cls and method as written, and the method folded; scope the site's
     * fixed scope, else null). */
    public record StaticMethodKey(String cls, String method, String lowerMethod, String scope) {
        public StaticMethodKey(String cls, String method, String lowerMethod) { this(cls, method, lowerMethod, null); }
    }
    /** A static property access, Class::$name (cls and the name as written, not static; scope the site's fixed
     * scope, else null). */
    public record StaticPropertyKey(String cls, String name, String scope) {}

    private final Keys constants = new Keys(), classConstants = new Keys(), staticMethods = new Keys(),
            staticProperties = new Keys(), types = new Keys();

    public int ofConstant(String name, String fallback) { return constants.of(new ConstantKey(name, fallback)); }
    public ConstantKey constant(int id) { return (ConstantKey) constants.key(id); }
    public int ofClassConstant(String cls, String name) { return ofClassConstant(cls, name, null); }
    public int ofClassConstant(String cls, String name, String scope) {
        return classConstants.of(new ClassConstantKey(cls, name, scope));
    }
    public ClassConstantKey classConstant(int id) { return (ClassConstantKey) classConstants.key(id); }
    public int ofStaticMethod(String cls, String method, String lowerMethod) {
        return ofStaticMethod(cls, method, lowerMethod, null);
    }
    public int ofStaticMethod(String cls, String method, String lowerMethod, String scope) {
        return staticMethods.of(new StaticMethodKey(cls, method, lowerMethod, scope));
    }
    public StaticMethodKey staticMethod(int id) { return (StaticMethodKey) staticMethods.key(id); }
    public int ofStaticProperty(String cls, String name, String scope) {
        return staticProperties.of(new StaticPropertyKey(cls, name, scope));
    }
    public StaticPropertyKey staticProperty(int id) { return (StaticPropertyKey) staticProperties.key(id); }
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
