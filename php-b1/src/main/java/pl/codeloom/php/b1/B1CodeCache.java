package pl.codeloom.php.b1;

import pl.codeloom.php.b1.runtime.B1RequestContext;
import pl.codeloom.php.core.xml.XmlBackend;
import pl.codeloom.php.ir.IrUnit;

import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Function;
import java.util.function.Supplier;

import static java.lang.classfile.ClassFile.ACC_FINAL;
import static java.lang.classfile.ClassFile.ACC_PUBLIC;
import static java.lang.classfile.ClassFile.ACC_STATIC;
import static java.lang.classfile.ClassFile.ACC_SUPER;

/** Hidden classes linked once and installed into every request context that shares this cache.
 * A linked unit carries no request state (see {@link B1Compiler.CompiledFile}); a key covers everything its
 * classfiles depend on: the exact source, the bytecode budget, the language level and which of its classes the
 * installing request already declares (those bind at their statement, like PHP's delayed early binding).
 * <p>
 * A file's source is its path, validated by the file's size and modification time as opcache's
 * validate_timestamps does ({@code -Db1.validateTimestamps=false}: never, once cached); its lowered unit
 * ({@link Unit}) stands for that source in the link keys. A source with no file (eval()'d code, a stream wrapper's)
 * is its SHA-256 digest. No source text is kept.
 * <p>
 * The cache also holds what every context sharing it can share: the built-in classes, linked once (contexts link
 * classes extending them once too), and the class loader its units' hidden classes are defined strong in, so they
 * go with the cache.
 */
public final class B1CodeCache {
    /** The link key of a unit; source is a {@link Unit} (identity) or a digest string. */
    record Key(String file, Object source, int budget, boolean eval, boolean extended, Set<Integer> statementBound) {}

    /** Cached default CompiledFile attached directly to a Unit to bypass Key allocation and map probe on hits. */
    record FastCompiled(int budget, boolean extended, Set<Integer> statementBound, B1Compiler.CompiledFile file) {}

    /** A file's lowered unit and the file's size and modification time (ns) it was read at. Equal by identity. */
    static final class Unit {
        final IrUnit ir;
        final long size, modified;
        final B1Compiler.ClassPlan classPlan;
        volatile FastCompiled fastCompiled;
        Unit(IrUnit ir, long size, long modified) {
            this.ir = ir;
            this.size = size;
            this.modified = modified;
            this.classPlan = B1Compiler.ClassPlan.of(ir);
        }
    }

    /** -Db1.validateTimestamps=false: a cached file is never checked again (opcache.validate_timestamps=0). */
    private static final boolean VALIDATE_TIMESTAMPS = !"false".equals(System.getProperty("b1.validateTimestamps"));
    /** -Db1.lint: lint every emitted class of a server cache too ({@link #server}). */
    private static final boolean LINT_PROPERTY = Boolean.getBoolean("b1.lint");
    /** -Db1.recordMethodSizes=true: keep the defined classes' method sizes in a lazy cache too. */
    private static final boolean RECORD_SIZES_PROPERTY = Boolean.getBoolean("b1.recordMethodSizes");

    private final ConcurrentHashMap<String, Unit> files = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, IrUnit> sources = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Key, B1Compiler.CompiledFile> linked = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Path> realPaths;
    private final LongAdder hits = new LongAdder();
    private final AtomicLong misses = new AtomicLong(), reads = new AtomicLong();
    private final B1Symbols symbols = new B1Symbols();
    private final boolean eager, lint, validateTimestamps;
    private volatile B1RequestContext.BuiltinClasses builtins;
    private volatile MethodHandles.Lookup definer;

    /** A cache whose units link lazily: a function's hidden class is defined by its first call. Each class is
     * linted (B1Lint) before it is defined. */
    public B1CodeCache() { this(false, true, VALIDATE_TIMESTAMPS); }
    private B1CodeCache(boolean eager, boolean lint, boolean validateTimestamps) {
        this.eager = eager;
        this.lint = lint;
        this.validateTimestamps = validateTimestamps;
        this.realPaths = validateTimestamps ? null : new ConcurrentHashMap<>();
    }
    /** A cache whose units define every function's hidden class when they link (method-size reports, B1BenchMain). */
    public static B1CodeCache eager() { return new B1CodeCache(true, true, VALIDATE_TIMESTAMPS); }
    /** A lazy cache for a server: its emitted classes are not linted again before they are defined (the emitter's
     * tests and CI lint them) unless {@code -Db1.lint=true}. */
    public static B1CodeCache server() { return new B1CodeCache(false, LINT_PROPERTY, VALIDATE_TIMESTAMPS); }
    /** A lazy cache for an embedding host (PhpEngine): whether each emitted class is linted before it is defined, and
     * whether a cached file is checked against its size and modification time (opcache.validate_timestamps). */
    public static B1CodeCache configured(boolean lint, boolean validateTimestamps) {
        return new B1CodeCache(false, lint, validateTimestamps);
    }
    boolean linksEagerly() { return eager; }
    /** Whether each emitted class is linted before it is defined. */
    boolean lintsEmitted() { return lint; }
    /** Whether cached files are stat'ed against disk on every include. */
    boolean validatesTimestamps() { return validateTimestamps; }
    /** Cached resolved real path for an absolute include path when timestamp validation is disabled. */
    Path cachedRealPath(String path) { return realPaths == null ? null : realPaths.get(path); }
    void cacheRealPath(String path, Path real) {
        if (realPaths != null && realPaths.size() < 65536) realPaths.putIfAbsent(path, real);
    }
    void recordHit() { hits.increment(); }
    /** Whether defined classes' method sizes are kept ({@link B1Compiler.CompiledFile#methods}). */
    boolean recordsMethodSizes() { return eager || RECORD_SIZES_PROPERTY; }
    /** Host-wide XML backend selected once per engine/cache ({@code -Db1.xml.backend}). */
    private final XmlBackend xmlBackend = XmlBackend.select();
    /** The symbol registry of every unit linked through this cache. */
    public B1Symbols symbols() { return symbols; }
    /** The XML backend shared by every request running against this cache. */
    public XmlBackend xmlBackend() { return xmlBackend; }

    /** The built-in classes every context sharing this cache uses, linked once. Immutable but for their
     * thread-safe caches, as the user classes contexts share are. */
    public B1RequestContext.BuiltinClasses builtinClasses() {
        B1RequestContext.BuiltinClasses shared = builtins;
        if (shared != null) return shared;
        synchronized (this) {
            if (builtins == null) builtins = B1RequestContext.BuiltinClasses.create();
            return builtins;
        }
    }

    /**
     * A file's unit, lowered from the file at real (with lower) unless the cached one is still the file's: the same
     * size and modification time, or any when timestamps are not validated. key names the file's unit (its logical
     * name and real path). The file is stat'ed before it is read: a change meanwhile shows at the next include.
     */
    Unit file(String key, Path real, Function<byte[], IrUnit> lower) throws IOException {
        Unit cached = files.get(key);
        if (cached != null && !validateTimestamps) return cached;
        BasicFileAttributes attributes = Files.readAttributes(real, BasicFileAttributes.class);
        long size = attributes.size(), modified = attributes.lastModifiedTime().to(TimeUnit.NANOSECONDS);
        if (cached != null && cached.size == size && cached.modified == modified) return cached;
        IOException[] failed = new IOException[1];
        Unit unit = files.compute(key, (ignored, current) -> {
            if (current != null && current.size == size && current.modified == modified) return current;
            byte[] bytes;
            try { bytes = Files.readAllBytes(real); }
            catch (IOException ex) { failed[0] = ex; return current; }
            reads.incrementAndGet();
            return new Unit(lower.apply(bytes), size, modified);
        });
        if (failed[0] != null) throw failed[0];
        return unit;
    }

    /** A unit of a source no file stands for, keyed by name and its digest. */
    IrUnit unit(String name, String digest, Supplier<IrUnit> lower) {
        return sources.computeIfAbsent(name + '\0' + digest, ignored -> lower.get());
    }

    /** The SHA-256 digest of bytes (hex), a source's key. */
    static String digest(byte[] bytes) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch (NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); }
    }
    static String digest(String text) { return digest(text.getBytes(StandardCharsets.UTF_8)); }

    B1Compiler.CompiledFile linked(Key key, Supplier<B1Compiler.CompiledFile> link) {
        B1Compiler.CompiledFile existing = linked.get(key);
        if (existing != null) { hits.increment(); return existing; }
        misses.incrementAndGet();
        return linked.computeIfAbsent(key, ignored -> link.get());
    }

    /**
     * The lookup this cache's units define their hidden classes with, strong: a class of a loader of its own, so
     * the classes share one ClassLoaderData (not one each), and they go when the cache does. The emitted classes are
     * in its package, pl.codeloom.php.b1, and reach only public members there (B1LiteralBlob's bootstraps) and in
     * the runtime's package, so a loader of their own runs them as the application's would.
     */
    MethodHandles.Lookup definer() {
        MethodHandles.Lookup lookup = definer;
        if (lookup != null) return lookup;
        synchronized (this) {
            if (definer == null) definer = generationLookup();
            return definer;
        }
    }
    private static MethodHandles.Lookup generationLookup() {
        ClassDesc anchor = ClassDesc.of("pl.codeloom.php.b1.B1Generation");
        ClassDesc lookupType = ClassDesc.of(MethodHandles.Lookup.class.getName());
        byte[] bytes = ClassFile.of().build(anchor, cb -> cb.withFlags(ACC_PUBLIC | ACC_FINAL | ACC_SUPER)
                .withMethodBody("lookup", MethodTypeDesc.of(lookupType), ACC_PUBLIC | ACC_STATIC, c -> c
                        .invokestatic(ClassDesc.of(MethodHandles.class.getName()), "lookup", MethodTypeDesc.of(lookupType))
                        .areturn()));
        Generation loader = new Generation(B1CodeCache.class.getClassLoader());
        try {
            Class<?> cls = loader.define(bytes);
            return (MethodHandles.Lookup) MethodHandles.publicLookup()
                    .findStatic(cls, "lookup", MethodType.methodType(MethodHandles.Lookup.class)).invoke();
        } catch (RuntimeException | Error ex) { throw ex; }
        catch (Throwable ex) { throw new IllegalStateException("defining the code cache's class loader", ex); }
    }
    /** The class loader of one code cache's hidden classes: its one class is the anchor they are defined from. */
    private static final class Generation extends ClassLoader {
        Generation(ClassLoader parent) { super("b1-code-cache", parent); }
        Class<?> define(byte[] bytes) { return defineClass("pl.codeloom.php.b1.B1Generation", bytes, 0, bytes.length); }
    }

    /** The linked units, for method-size reports. */
    public java.util.Collection<B1Compiler.CompiledFile> files() { return java.util.List.copyOf(linked.values()); }

    /** Linked units, reuses, and first links. */
    public long size() { return linked.size(); }
    public long hits() { return hits.sum(); }
    public long misses() { return misses.get(); }
    /** Source files read (and lowered) so far: a cached file that is still the same is not read again. */
    public long fileReads() { return reads.get(); }
    /** Hidden classes defined through this cache so far. */
    public long hiddenClasses() { return linked.values().stream().mapToLong(B1Compiler.CompiledFile::lintedClasses).sum(); }
}
