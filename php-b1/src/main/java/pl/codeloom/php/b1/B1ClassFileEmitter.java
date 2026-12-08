package pl.codeloom.php.b1;

import java.lang.classfile.ClassFile;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.Label;
import java.lang.constant.ClassDesc;
import java.lang.constant.DirectMethodHandleDesc;
import java.lang.constant.MethodTypeDesc;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import pl.codeloom.php.b1.B1BytecodeEmit.Fragments;
import pl.codeloom.php.b1.B1BytecodeEmit.Mode;
import pl.codeloom.php.b1.B1CfgLayout.LineStores;

import static java.lang.classfile.ClassFile.*;
import static java.lang.constant.ConstantDescs.*;

/** Emits a function's CFG as one class extending B1Callable. It assembles the methods; B1Analysis decides the
 * slot strategy of each body (frames, JVM locals, a leaf entered without a frame), B1CfgLayout orders the blocks
 * and outlines oversized functions (B1-01), and B1BytecodeEmit writes each method body. The generated class
 * carries no reference to compiler data. */
final class B1ClassFileEmitter {
    private B1ClassFileEmitter() {}

    static ClassDesc runtime(String name) { return ClassDesc.of("pl.codeloom.php.b1.runtime." + name); }
    static final ClassDesc CALLABLE = runtime("B1Callable"), CTX = runtime("B1RequestContext");
    static final ClassDesc FRAME = runtime("B1Frame"), OBJ = runtime("B1Object"), THROWN = runtime("B1Thrown"), EXIT = runtime("B1Exit");
    static final ClassDesc ARRAY = runtime("B1Array"), CLOSURE = runtime("B1Closure"), REF = runtime("B1Ref"), BYTES = runtime("B1Bytes");
    static final ClassDesc METHOD_SITE = runtime("B1MethodSite"), PROP_SITE = runtime("B1PropSite");
    static final ClassDesc STATIC_SITE = runtime("B1StaticSite"), CONST_SITE = runtime("B1ConstSite");
    static ClassDesc simpleTypeDesc(String type) {
        return switch (type) {
            case "int" -> CD_Long;
            case "float" -> CD_Double;
            case "string" -> BYTES;
            case "bool" -> CD_Boolean;
            case "array" -> ARRAY;
            default -> throw new IllegalArgumentException("not a simple type: " + type);
        };
    }
    static final DirectMethodHandleDesc LITERAL_BOOTSTRAP = ofConstantBootstrap(
            ClassDesc.of(B1LiteralBlob.class.getName()), "bootstrap", CD_Object, CD_int);
    static final DirectMethodHandleDesc TEXT_BOOTSTRAP = ofConstantBootstrap(
            ClassDesc.of(B1LiteralBlob.class.getName()), "text", CD_Object, CD_String);
    static final DirectMethodHandleDesc TEXTS_BOOTSTRAP = ofConstantBootstrap(
            ClassDesc.of(B1LiteralBlob.class.getName()), "texts", CD_Object, CD_int);
    static final DirectMethodHandleDesc SLOT_SETS_BOOTSTRAP = ofConstantBootstrap(
            ClassDesc.of(B1LiteralBlob.class.getName()), "slotSets", CD_Object, CD_int);
    static final DirectMethodHandleDesc METHOD_SITES_BOOTSTRAP = ofConstantBootstrap(
            ClassDesc.of(B1LiteralBlob.class.getName()), "methodSites", CD_Object, CD_int);
    static final DirectMethodHandleDesc PROP_SITES_BOOTSTRAP = ofConstantBootstrap(
            ClassDesc.of(B1LiteralBlob.class.getName()), "propSites", CD_Object, CD_int);
    static final DirectMethodHandleDesc STATIC_SITES_BOOTSTRAP = ofConstantBootstrap(
            ClassDesc.of(B1LiteralBlob.class.getName()), "staticSites", CD_Object, CD_int);
    static final DirectMethodHandleDesc CONST_SITES_BOOTSTRAP = ofConstantBootstrap(
            ClassDesc.of(B1LiteralBlob.class.getName()), "constSites", CD_Object, CD_int);
    static final DirectMethodHandleDesc INDICES_BOOTSTRAP = ofConstantBootstrap(
            ClassDesc.of(B1LiteralBlob.class.getName()), "indices", CD_Object, CD_int);
    static final DirectMethodHandleDesc METHOD_SITE_BOOTSTRAP = ofConstantBootstrap(
            METHOD_SITE, "bootstrap", METHOD_SITE, CD_String, CD_int);
    static final DirectMethodHandleDesc PROP_SITE_BOOTSTRAP = ofConstantBootstrap(
            PROP_SITE, "bootstrap", PROP_SITE, CD_String, CD_int);
    static final DirectMethodHandleDesc STATIC_SITE_BOOTSTRAP = ofConstantBootstrap(
            STATIC_SITE, "bootstrap", STATIC_SITE, CD_String, CD_String, CD_int, CD_int);
    static final DirectMethodHandleDesc CONST_SITE_BOOTSTRAP = ofConstantBootstrap(
            CONST_SITE, "bootstrap", CONST_SITE, CD_String, CD_String, CD_int);
    static final ClassDesc INTS = CD_int.arrayType();
    static final ClassDesc ARGS = CD_Object.arrayType(), BOOLS = CD_boolean.arrayType(), NAMES = CD_String.arrayType();
    /** run(ctx, self, callable, argv, arg0, arg1): generator and fiber-body run. */
    static final MethodTypeDesc RUN = sig(CD_Object, CTX, OBJ, CALLABLE, ARGS, CD_Object, CD_Object);
    /** run with three fixed arguments (invoke3): used by fast and non-generator frame functions. */
    static final MethodTypeDesc RUN3 = sig(CD_Object, CTX, OBJ, CALLABLE, ARGS, CD_Object, CD_Object, CD_Object);
    /** An outlined region (2 fixed args): run's arguments and the frame; returns the next block's pc. */
    static final MethodTypeDesc STEP = sig(CD_int, CTX, OBJ, CALLABLE, ARGS, CD_Object, CD_Object, FRAME);
    /** An outlined region (3 fixed args): RUN3's arguments and the frame; returns the next block's pc. */
    static final MethodTypeDesc STEP3 = sig(CD_int, CTX, OBJ, CALLABLE, ARGS, CD_Object, CD_Object, CD_Object, FRAME);
    /** A fragment helper computing one value (2 fixed args). */
    static final MethodTypeDesc VALUE = STEP.changeReturnType(CD_Object);
    /** A fragment helper computing one value (3 fixed args). */
    static final MethodTypeDesc VALUE3 = STEP3.changeReturnType(CD_Object);
    private static final MethodTypeDesc CTOR = sig(CD_void, BOOLS, NAMES);

    static MethodTypeDesc sig(ClassDesc ret, ClassDesc... args) { return MethodTypeDesc.of(ret, args); }

    /** B1Callable.invokeN(ctx, self, arg0..argN-1). */
    static MethodTypeDesc fixed(int n) {
        ClassDesc[] args = new ClassDesc[n + 2];
        Arrays.fill(args, CD_Object);
        args[0] = CTX;
        args[1] = OBJ;
        return sig(CD_Object, args);
    }

    /** An outline region: the blocks first..end-1, emitted as method fragmentBlock{first}. */
    record Chunk(int first, int end) {}
    /**
     * An emitted class: its bytes and class data, its outline helper count and longest method, whether it has a
     * leaf entry (runLeaf) and whether its run keeps CVs in JVM locals (fast), and its methods' names and code
     * lengths (in class order), all read from the one parse that measured it.
     */
    record Emission(byte[] bytes, List<byte[]> blobs, int helpers, int maxCode, boolean hasLeaf, boolean fast,
                    String[] methodNames, int[] methodLengths) {}
    /** See {@link B1CfgLayout#LEAF_INLINE_LIMIT}. */
    static final int LEAF_INLINE_LIMIT = B1CfgLayout.LEAF_INLINE_LIMIT;

    static byte[] emit(B1Cfg cfg) {
        return emit(cfg, new ArrayList<>());
    }
    static byte[] emit(B1Cfg cfg, List<byte[]> blobs) {
        return build(cfg, blobs, List.of(), Set.of(), new B1Symbols(), false, false, false, 0, false,
                B1CfgLayout.grain(7500), false, false, facts(cfg, null)).bytes();
    }

    static Emission measured(B1Cfg cfg, int limit) { return measured(cfg, limit, new B1Symbols(), false); }
    static Emission measured(B1Cfg cfg, int limit, B1Symbols symbols) { return measured(cfg, limit, symbols, false); }
    static Emission measured(B1Cfg cfg, int limit, B1Symbols symbols, boolean plainThis) {
        return measured(cfg, limit, symbols, plainThis, null);
    }
    /** The class with every method within limit bytes (B1-01), outlined as B1CfgLayout.outline partitions it. facts
     * are B1Analysis.facts(cfg) when the caller has them (null: computed once, by the first build that needs them). */
    static Emission measured(B1Cfg cfg, int limit, B1Symbols symbols, boolean plainThis, B1Analysis.Facts facts) {
        java.util.function.Supplier<B1Analysis.Facts> known = facts(cfg, facts);
        return B1CfgLayout.outline(cfg, limit, (chunks, fragmented, noLeaf, noCold, leafPad, grain, pooled, blobs) ->
                build(cfg, blobs, chunks, fragmented, symbols, false, noLeaf, noCold, leafPad, plainThis, grain, pooled, false, known));
    }
    /** facts, or B1Analysis.facts(cfg) computed by the first call. */
    private static java.util.function.Supplier<B1Analysis.Facts> facts(B1Cfg cfg, B1Analysis.Facts facts) {
        B1Analysis.Facts[] memo = {facts};
        return () -> memo[0] != null ? memo[0] : (memo[0] = B1Analysis.facts(cfg));
    }

    /**
     * A fast function's fiber body: the function built on frames (no fast run, no leaf), outlined like any frame
     * function, with runAs, which runs that body for the fast function's own callable. A parked fiber holds the
     * call's frame, whose CVs and temporaries the cycle collector must see (B1Callable.runInFiber); only the calls
     * made inside a fiber need it, so it is a class of its own, linked when the first such call runs.
     */
    static Emission fiberBody(B1Cfg cfg, int limit, B1Symbols symbols, boolean plainThis) {
        return B1CfgLayout.outline(cfg, limit, (chunks, fragmented, noLeaf, noCold, leafPad, grain, pooled, blobs) ->
                build(cfg, blobs, chunks, fragmented, symbols, true, true, noCold, 0, plainThis, grain, pooled, true,
                        () -> B1Analysis.Facts.NONE));
    }

    private static final AtomicInteger PROFILE_SEQ = new AtomicInteger();

    /**
     * A class's pooled string literals: one condy (the B1Bytes[] decoded from its class data) instead of one condy,
     * one String and one Utf8 constant per literal. Only a class whose constant pool would grow past
     * {@link B1CfgLayout#TEXT_POOL_CP} pools (B1-09): a pooled literal is an array element, which the JIT does not
     * fold as it folds a condy, so small (hot) functions keep theirs.
     */
    static final class Texts {
        /** The class-data index of the table, reserved before any method is emitted. */
        final int blob;
        /** The class-data index of the pooled slot-index sets (the call sites' argument slots), likewise reserved. */
        final int slotBlob;
        final List<String> list = new ArrayList<>();
        final java.util.Map<String, Integer> index = new java.util.HashMap<>();
        final List<int[]> slotSets = new ArrayList<>();
        final java.util.Map<String, Integer> slotIndex = new java.util.HashMap<>();
        /** The class-data indices of the pooled method, property, static-call and class-constant sites, likewise reserved. */
        final int methodBlob, propBlob, staticBlob, constBlob;
        final List<String> methodNames = new ArrayList<>(), propNames = new ArrayList<>();
        final List<Integer> methodSymbols = new ArrayList<>(), propSymbols = new ArrayList<>();
        final java.util.Map<String, Integer> methodIndex = new java.util.HashMap<>(), propIndex = new java.util.HashMap<>();
        final List<String> staticClasses = new ArrayList<>(), staticMethods = new ArrayList<>();
        final List<Integer> staticClassSymbols = new ArrayList<>(), staticMethodSymbols = new ArrayList<>();
        final java.util.Map<String, Integer> staticIndex = new java.util.HashMap<>();
        final List<String> constClasses = new ArrayList<>(), constNames = new ArrayList<>();
        final List<Integer> constClassSymbols = new ArrayList<>();
        final java.util.Map<String, Integer> constIndex = new java.util.HashMap<>();
        Texts(List<byte[]> blobs) {
            blob = blobs.size();
            slotBlob = blob + 1;
            methodBlob = blob + 2;
            propBlob = blob + 3;
            staticBlob = blob + 4;
            constBlob = blob + 5;
            for (int i = 0; i < 6; i++) blobs.add(null); // filled once every method is emitted
        }
        int methodSite(String name, int symbol) {
            return methodIndex.computeIfAbsent(name, k -> { methodNames.add(k); methodSymbols.add(symbol); return methodNames.size() - 1; });
        }
        int propSite(String name, int symbol) {
            return propIndex.computeIfAbsent(name, k -> { propNames.add(k); propSymbols.add(symbol); return propNames.size() - 1; });
        }
        int staticSite(String cls, String method, int clsSymbol, int methodSymbol) {
            return staticIndex.computeIfAbsent(cls + "\0" + method, k -> {
                staticClasses.add(cls);
                staticMethods.add(method);
                staticClassSymbols.add(clsSymbol);
                staticMethodSymbols.add(methodSymbol);
                return staticClasses.size() - 1;
            });
        }
        int constSite(String cls, String name, int clsSymbol) {
            return constIndex.computeIfAbsent(cls + "\0" + name, k -> {
                constClasses.add(cls);
                constNames.add(name);
                constClassSymbols.add(clsSymbol);
                return constClasses.size() - 1;
            });
        }
        int slotSet(int[] slots) {
            return slotIndex.computeIfAbsent(java.util.Arrays.toString(slots), t -> { slotSets.add(slots); return slotSets.size() - 1; });
        }
        int of(String text) {
            return index.computeIfAbsent(text, t -> { list.add(t); return list.size() - 1; });
        }
    }

    private static B1CfgLayout.Built build(B1Cfg cfg, List<byte[]> blobs, List<Chunk> chunks, Set<Integer> fragmented, B1Symbols symbols,
                                           boolean noFast, boolean noLeaf, boolean noCold, int leafPad, boolean plainThis,
                                           int grain, boolean pooled, boolean fiberBody, java.util.function.Supplier<B1Analysis.Facts> known) {
        ClassDesc cls = ClassDesc.of(B1Compiler.PROFILE_CLASSES ? "pl.codeloom.php.b1.P" + PROFILE_SEQ.incrementAndGet() + "_"
                + (cfg.function().owner() == null ? "" : cfg.function().owner() + "__") + cfg.function().name().replaceAll("[^A-Za-z0-9_]", "_")
                : "pl.codeloom.php.b1.Compiled" + cfg.function().id());
        Texts texts = null;
        if (pooled) {
            texts = new Texts(blobs);
        }
        boolean threeArgs = !fiberBody && !cfg.function().generator();
        boolean fast = !noFast && chunks.isEmpty() && B1Analysis.fastEligible(cfg);
        Fragments fragments = new Fragments(cls, fragmented, symbols, leafPad, plainThis, noCold, grain, texts, threeArgs);
        byte[] bytes = ClassFile.of().build(cls, cb -> {
            cb.withFlags(ACC_FINAL | ACC_SUPER).withSuperclass(CALLABLE);
            cb.withMethodBody("<init>", CTOR, ACC_PUBLIC, c ->
                    c.aload(0).aload(1).aload(2).invokespecial(CALLABLE, "<init>", CTOR).return_());
            String dispatch = chunks.isEmpty() ? (cfg.function().generator() ? "resumeBody" : null) : B1CfgLayout.dispatcher(cb, cls, chunks, threeArgs);
            MethodTypeDesc run = threeArgs ? RUN3 : RUN;
            MethodTypeDesc stepSig = threeArgs ? STEP3 : STEP;
            int fixedArgs = threeArgs ? 3 : 2;
            boolean leaf = fast && !noLeaf && fragmented.isEmpty() && B1Analysis.leafEligible(cfg);
            B1Analysis.Facts facts = !fiberBody && B1Analysis.factsEligible(cfg) ? known.get() : B1Analysis.Facts.NONE;
            int params = cfg.function().params().size();
            int required = cfg.function().requiredParams();
            cb.withMethodBody("invoke", sig(CD_Object, CTX, OBJ, ARGS), ACC_PUBLIC, c -> {
                c.aload(1).aload(2).aload(0).aload(3);
                for (int i = 0; i < fixedArgs; i++) c.aconst_null();
                c.invokestatic(cls, "run", run).areturn();
            });
            for (int n = 0; n <= fixedArgs; n++) {
                int arity = n;
                cb.withMethodBody("invoke" + arity, fixed(arity), ACC_PUBLIC, c -> {
                    if (leaf && arity >= required && arity <= params) {
                        // Positional arguments matching simple types: enter leaf directly without a frame.
                        Label ordinary = c.newLabel();
                        for (int i = 0; i < arity; i++) {
                            String pType = cfg.function().params().get(i).type();
                            if (pType != null) c.aload(3 + i).instanceOf(simpleTypeDesc(pType)).ifeq(ordinary);
                            else c.aload(3 + i).invokestatic(CALLABLE,"positional",sig(CD_boolean,CD_Object)).ifeq(ordinary);
                        }
                        c.aload(1).aload(2).aload(0).aconst_null();
                        for (int i = 0; i < fixedArgs; i++) { if (i < arity) c.aload(3 + i); else c.getstatic(CALLABLE,"OMITTED",CD_Object); }
                        c.invokestatic(cls, "runLeaf", run).areturn();
                        c.labelBinding(ordinary);
                    }
                    c.aload(1).aload(2).aload(0).aconst_null();
                    for (int i = 0; i < fixedArgs; i++) { if (i < arity) c.aload(3 + i); else c.getstatic(CALLABLE,"OMITTED",CD_Object); }
                    c.invokestatic(cls, "run", run).areturn();
                });
            }
            Chunk whole = new Chunk(1,cfg.blocks().size());
            if (cfg.function().generator() && chunks.isEmpty()) {
                cb.withMethodBody(dispatch,STEP,ACC_PRIVATE | ACC_STATIC,c -> body(c,cls,cfg,blobs,whole,fragments,Mode.FRAME,
                        B1Analysis.Facts.NONE,b -> b.emit(cls,null)));
            }
            if (cfg.function().generator()) {
                cb.withMethodBody("resumeFrame",sig(CD_int,CTX,OBJ,FRAME),ACC_PUBLIC,c ->
                    c.aload(1).aload(2).aload(0).aconst_null().aconst_null().aconst_null().aload(3)
                            .invokestatic(cls,dispatch,STEP).ireturn());
            }
            cb.withMethodBody("run", run, ACC_PRIVATE | ACC_STATIC, c -> body(c,cls,cfg,blobs,null,fragments,
                    fast ? Mode.JVM_LOCAL : Mode.FRAME,facts,b -> b.emit(cls,dispatch)));
            // A fast function's calls inside a fiber run its fiber body (fiberBody), a class of its own: its runAs
            // runs this class's frame-based run for the fast function's callable.
            if (fiberBody) cb.withMethodBody("runAs", sig(CD_Object, CTX, OBJ, CALLABLE, ARGS, CD_Object, CD_Object), ACC_PUBLIC,
                    c -> c.aload(1).aload(2).aload(3).aload(4).aload(5).aload(6).invokestatic(cls, "run", RUN).areturn());
            if (leaf) cb.withMethodBody("runLeaf", RUN3, ACC_PRIVATE | ACC_STATIC, c -> body(c,cls,cfg,blobs,null,fragments,
                    Mode.LEAF,facts,b -> b.emit(cls,null)));
            for (Chunk chunk : chunks) cb.withMethodBody("fragmentBlock" + chunk.first(), stepSig, ACC_PRIVATE | ACC_STATIC,
                    c -> body(c,cls,cfg,blobs,chunk,fragments,Mode.FRAME,facts,b -> b.emit(cls,null)));
            // Helpers can add helpers while they are emitted.
            for (int i = 0; i < fragments.methods.size(); i++) {
                Fragments.Helper method = fragments.methods.get(i);
                cb.withMethodBody(method.name(),method.signature(),ACC_PRIVATE | ACC_STATIC,c -> {
                    if (method.cold() != null) {
                        LineStores lines = new LineStores(cls);
                        c.transforming(lines, in -> method.cold().accept(in, lines));
                    } else {
                        body(c,cls,cfg,blobs,new Chunk(0,0),fragments,Mode.FRAME,facts,body -> {
                            body.fragment = true;
                            method.emit().accept(body);
                        });
                    }
                });
            }
        });
        if (texts != null) {
            blobs.set(texts.blob, B1LiteralBlob.encodeTexts(texts.list));
            blobs.set(texts.slotBlob, B1LiteralBlob.encodeSlotSets(texts.slotSets));
            blobs.set(texts.methodBlob, B1LiteralBlob.encodeSites(texts.methodNames, texts.methodSymbols));
            blobs.set(texts.propBlob, B1LiteralBlob.encodeSites(texts.propNames, texts.propSymbols));
            blobs.set(texts.staticBlob, B1LiteralBlob.encodeStaticSites(texts.staticClasses, texts.staticMethods,
                    texts.staticClassSymbols, texts.staticMethodSymbols));
            blobs.set(texts.constBlob, B1LiteralBlob.encodeConstSites(texts.constClasses, texts.constNames,
                    texts.constClassSymbols));
        }
        return new B1CfgLayout.Built(bytes, fast);
    }

    /** Emits one method body through its line-store transform (see {@link LineStores}). */
    private static void body(CodeBuilder outer, ClassDesc cls, B1Cfg cfg, List<byte[]> blobs, Chunk chunk, Fragments fragments,
                             Mode mode, B1Analysis.Facts facts, Consumer<B1BytecodeEmit> emit) {
        LineStores lines = new LineStores(cls);
        outer.transforming(lines, in -> emit.accept(new B1BytecodeEmit(cfg, in, lines, blobs, chunk, fragments, mode, facts)));
    }
}
