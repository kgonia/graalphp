package pl.codeloom.php.b1;

import java.lang.classfile.Attributes;
import java.lang.classfile.ClassBuilder;
import java.lang.classfile.ClassFile;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeTransform;
import java.lang.classfile.Instruction;
import java.lang.classfile.Label;
import java.lang.classfile.MethodModel;
import java.lang.classfile.instruction.BranchInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.LabelTarget;
import java.lang.classfile.instruction.LookupSwitchInstruction;
import java.lang.classfile.instruction.ReturnInstruction;
import java.lang.classfile.instruction.TableSwitchInstruction;
import java.lang.classfile.instruction.ThrowInstruction;
import java.lang.constant.ClassDesc;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import pl.codeloom.php.b1.B1ClassFileEmitter.Chunk;
import pl.codeloom.php.b1.B1ClassFileEmitter.Emission;

import static java.lang.classfile.ClassFile.ACC_PRIVATE;
import static java.lang.classfile.ClassFile.ACC_STATIC;
import static java.lang.constant.ConstantDescs.*;
import static pl.codeloom.php.b1.B1ClassFileEmitter.*;

/** Where a function's code goes: the order of its blocks inside a method, the exception-table ranges, the lazy
 * line stores, and (B1-01) the partition of an oversized function into outlined region methods. */
final class B1CfgLayout {
    private B1CfgLayout() {}

    // ---------------------------------------------------------------- block order

    /** The blocks of a method (a chunk's, or all) with each one's normal successor placed right after it where
     * possible, so the edge falls through instead of jumping. */
    static List<B1Cfg.Block> emissionOrder(B1Cfg cfg, Chunk chunk) {
        List<B1Cfg.Block> blocks = cfg.blocks();
        boolean[] placed = new boolean[blocks.size()];
        List<B1Cfg.Block> order = new ArrayList<>();
        for (B1Cfg.Block first : blocks.reversed()) {
            for (B1Cfg.Block block = first; block != null && !placed[block.label()] && inChunk(chunk, block.label());
                 block = block.normal() >= 0 ? blocks.get(block.normal()) : null) {
                placed[block.label()] = true;
                order.add(block);
            }
        }
        return order;
    }

    static boolean inChunk(Chunk chunk, int label) { return chunk == null || label >= chunk.first() && label < chunk.end(); }

    /** Static count of the jumps that can reach each block (an overestimate only makes fewer labels transparent). */
    static int[] incoming(B1Cfg cfg) {
        int[] count = new int[cfg.blocks().size()];
        count[cfg.entry()]++;
        for (B1Cfg.Block block : cfg.blocks()) {
            if (block.normal() >= 0) count[block.normal()]++;
            if (block.exceptional() >= 0) count[block.exceptional()] += 2;
            switch (block.op()) {
                case B1Cfg.TestBranch(_, int no) -> count[no]++;
                case B1Cfg.NextEach(_, int end) -> count[end]++;
                case B1Cfg.Resume(List<Integer> targets) -> { for (int t : targets) count[t] += 2; }
                case B1Cfg.Suspend(int continuation) -> count[continuation] += 2;
                case B1Cfg.YieldPoint _, B1Cfg.Receive _, B1Cfg.ResolveClass _, B1Cfg.ResolveCall _, B1Cfg.SendCall _, B1Cfg.InvokeCall _,
                     B1Cfg.InitArray _, B1Cfg.AddArrayItem _,
                     B1Cfg.Enter _, B1Cfg.Execute _, B1Cfg.Declare _, B1Cfg.DeclareFunction _, B1Cfg.Cleanup _, B1Cfg.Catch _, B1Cfg.StartEach _,
                     B1Cfg.Pass _, B1Cfg.Cancel _, B1Cfg.Leave _ -> {}
            }
        }
        return count;
    }

    // ---------------------------------------------------------------- exception ranges

    /** How a block takes part in the exception table. */
    enum Protection {
        /** An empty block: it can neither throw nor end a range. */
        NEUTRAL,
        /** It runs outside every range (leaving the function, resuming a finally's suspended exit). */
        UNPROTECTED,
        /** It unwinds to its exceptional successor. */
        PROTECTED
    }

    static Protection protection(B1Cfg.Op op) {
        return switch (op) {
            case B1Cfg.Pass _ -> Protection.NEUTRAL;
            case B1Cfg.Leave _, B1Cfg.Resume _ -> Protection.UNPROTECTED;
            case B1Cfg.YieldPoint _, B1Cfg.Receive _, B1Cfg.ResolveClass _, B1Cfg.ResolveCall _, B1Cfg.SendCall _, B1Cfg.InvokeCall _,
                 B1Cfg.InitArray _, B1Cfg.AddArrayItem _,
                 B1Cfg.Enter _, B1Cfg.Execute _, B1Cfg.Declare _, B1Cfg.DeclareFunction _, B1Cfg.Cleanup _, B1Cfg.Catch _, B1Cfg.TestBranch _,
                 B1Cfg.StartEach _, B1Cfg.NextEach _, B1Cfg.Suspend _, B1Cfg.Cancel _ -> Protection.PROTECTED;
        };
    }

    /** Adjacent blocks unwinding to the same handler share one exception-table range. Each handler label stores
     * the throwable into the pending local and jumps to its block (emitted by the body after all blocks). */
    static final class Ranges {
        private final CodeBuilder c;
        private final LineStores lines;
        final Label[] handlers;
        private Label start, end;
        private int target = -1;

        Ranges(CodeBuilder c, LineStores lines, int blocks) {
            this.c = c;
            this.lines = lines;
            handlers = new Label[blocks];
        }

        /** Before a block's label is bound: an unprotected block ends the open range, a protected one with
         * another handler starts a new one. */
        void enter(B1Cfg.Block block, Label label) {
            switch (protection(block.op())) {
                case UNPROTECTED -> close();
                case NEUTRAL -> {}
                case PROTECTED -> {
                    if (target != block.exceptional()) {
                        close();
                        start = label;
                        target = block.exceptional();
                    }
                }
            }
        }

        /** After a block that completed normally: a protected one extends the open range over its code (an empty
         * range is invalid, so a block that emitted nothing gets a nop). */
        void extend(B1Cfg.Block block, int emittedBefore) {
            if (protection(block.op()) != Protection.PROTECTED || block.exceptional() < 0) return;
            if (lines.emitted == emittedBefore) c.nop();
            end = c.newBoundLabel();
            lines.transparent.add(end);
            int handler = block.exceptional();
            if (handlers[handler] == null) handlers[handler] = c.newLabel();
        }

        void close() {
            if (start != null && end != null) c.exceptionCatchAll(start, end, handlers[target]);
            start = end = null;
            target = -1;
        }
    }

    // ---------------------------------------------------------------- line stores

    /** Lazy line stores. PHP observes the current line only from inside a call (diagnostics, traces, a callee's
     * "called in" location, destructors), so line(n) only records it and the store is emitted before the next
     * call that can observe it. Every control transfer and merge point also stores a pending line, so at each
     * label the line holds exactly what eager stores would have left there. Where the line lives (frame.line, or
     * the context for a leaf without a frame) is the slot strategy's {@link #sink}. */
    static final class LineStores implements CodeTransform {
        static final int NONE = Integer.MIN_VALUE;
        interface Sink { void store(CodeBuilder b, int line); }
        final ClassDesc cls;
        Sink sink;
        boolean active;
        /** The line the current line slot holds here (NONE: unknown), and the line it should hold (NONE: it does). */
        int known = NONE, want = NONE;
        /** Labels that are no merge points: block starts reached only by fall-through, ends of exception ranges. */
        final Set<Label> transparent = Collections.newSetFromMap(new IdentityHashMap<>());
        /** Instructions emitted so far (an exception range must not be empty). */
        int emitted;
        LineStores(ClassDesc cls) { this.cls = cls; }

        void flush(CodeBuilder b) {
            if (!active || want == NONE) return;
            if (want != known) {
                sink.store(b, want);
                known = want;
            }
            want = NONE;
        }

        @Override public void accept(CodeBuilder b, CodeElement e) {
            if (e instanceof Instruction) emitted++;
            switch (e) {
                case LabelTarget t -> {
                    if (!transparent.contains(t.label())) {
                        flush(b);
                        known = NONE;
                    }
                    b.with(e);
                }
                case InvokeInstruction i -> {
                    if (!pure(i)) flush(b);
                    b.with(e);
                    // A helper of this class (fragment, region, fiber body) can store lines of its own.
                    if (i.owner().asSymbol().equals(cls)) known = NONE;
                }
                case BranchInstruction ignored -> { flush(b); b.with(e); }
                case TableSwitchInstruction ignored -> { flush(b); b.with(e); }
                case LookupSwitchInstruction ignored -> { flush(b); b.with(e); }
                case ReturnInstruction ignored -> { flush(b); b.with(e); }
                case ThrowInstruction ignored -> { flush(b); b.with(e); }
                default -> b.with(e);
            }
        }

        /** Runtime calls that can neither report, throw a PHP error, nor run PHP code. */
        private static final Set<String> PURE = Set.of("java/lang/Long.valueOf", "java/lang/Double.valueOf",
                "java/lang/Boolean.valueOf", "java/util/Objects.nonNull", "java/util/Objects.isNull",
                "pl/codeloom/php/b1/runtime/B1Object.retain", "pl/codeloom/php/b1/runtime/B1Frame.quiet",
                "pl/codeloom/php/b1/runtime/B1Frame.box", "pl/codeloom/php/b1/runtime/B1Frame.putTemp",
                "pl/codeloom/php/b1/runtime/B1Frame.forgetTemp", "pl/codeloom/php/b1/runtime/B1Frame.readDefined",
                "pl/codeloom/php/b1/runtime/B1Frame.writeScalar", "pl/codeloom/php/b1/runtime/B1Frame.assignScalar",
                "pl/codeloom/php/b1/runtime/B1Frame.writePlainFirst", "pl/codeloom/php/b1/runtime/B1Frame.supplied",
                "pl/codeloom/php/b1/runtime/B1RequestContext.truth",
                "pl/codeloom/php/b1/runtime/B1RequestContext.identicalTest", "pl/codeloom/php/b1/runtime/B1Builtins.isString",
                "pl/codeloom/php/b1/runtime/B1Builtins.isObject", "pl/codeloom/php/b1/runtime/B1RequestContext.inFiber",
                "pl/codeloom/php/b1/runtime/B1RequestContext.keptMark", "java/lang/Math.sqrt",
                "pl/codeloom/php/b1/runtime/B1RequestContext.leafArgument", "pl/codeloom/php/b1/runtime/B1RequestContext.leafMirror",
                "pl/codeloom/php/b1/runtime/B1Callable.positional");

        private static boolean pure(InvokeInstruction i) {
            String key = i.owner().asInternalName() + "." + i.name().stringValue();
            // The static B1Frame.temp(Object,boolean) counts a value; the instance temp(int) only reads a slot.
            if (key.equals("pl/codeloom/php/b1/runtime/B1Frame.temp")) return true;
            return PURE.contains(key);
        }
    }

    // ---------------------------------------------------------------- B1-01 outlining

    /** C2 inlines a hot callee of up to FreqInlineSize (325) bytecodes into its caller. A leaf body inlined into
     * a large caller gets what is left of the caller's inlining budget (DesiredMethodLimit), and its own runtime
     * helpers then stay calls: spectralnorm's k0_A ran twice as slow inlined into k0_Av as compiled alone. A
     * shorter leaf body is padded (with unreachable code) to this size, so it always compiles as its own unit. */
    static final int LEAF_INLINE_LIMIT = 326;

    /** How coarsely a fragmented block packs its helpers at first: a value of at most this many IR nodes stays
     * inline, and an array literal's range helpers add this many items each (B1BytecodeEmit#light). Halved while a
     * helper, or a fragmented block, exceeds the budget, down to 0 (every value its own helper, items in pairs), so
     * a long literal packs into few helpers instead of one per value (each costs the class a MethodRef, a
     * NameAndType and a Utf8: B1-09). A smaller budget starts finer (7,500 bytes: 64). */
    static final int FRAGMENT_GRAIN = 64;

    /** The grain a fragmented block starts from under a budget of limit bytes. */
    static int grain(int limit) {
        return FRAGMENT_GRAIN * limit / 7500;
    }
    /** A class whose constant pool grows past this many entries pools its string literals (B1ClassFileEmitter.Texts),
     * well within B1Lint's 2,000 (B1-09). */
    static final int TEXT_POOL_CP = 1_024;

    // A first-pass method above the classfile u2 limit has no parsable Code attribute.
    // JDK 25 reports the measured length and the failing method while writing Code.
    private static final Pattern CODE_OVERFLOW = Pattern.compile(
            "^Code length ([0-9]+) is outside the allowed range in (runLeaf|run|resumeBody|coldBranch[0-9]+|fragmentBlock([0-9]+)|fragment[0-9]+)\\(");

    /** One build's emitted bytes and whether its run method uses JVM-local CVs (Mode.JVM_LOCAL). */
    record Built(byte[] bytes, boolean fast) {}

    /** Builds the class for one partition: the chunks outlined as fragmentBlock methods, the blocks fragmented
     * at value boundaries, whether the leaf entry is given up, the cold-branch outlining mode/budget, the leaf's
     * padding, the items per array range helper, and whether string literals are pooled. */
    interface Build {
        Built build(List<Chunk> chunks, Set<Integer> fragmented, boolean noLeaf, boolean noCold,
                    int coldBudget, int coldRunBytes, int leafPad, int grain, boolean pooled, List<byte[]> blobs);
    }

    /** Builds the class, measures every method and repartitions until each fits the budget: an oversized fastEligible
     * run first shrinks via generalized cold-branch outlining to stay in Mode.JVM_LOCAL, and if it still exceeds
     * limit it falls back to chunked Mode.FRAME (run or a generator's resumeBody becomes one region, an oversized
     * region is halved, a single oversized block is fragmented at value boundaries, and a fast function whose leaf
     * body does not fit gives it up). A leaf body shorter than LEAF_INLINE_LIMIT is padded to it. A class past
     * TEXT_POOL_CP constants is built again with its string literals pooled. */
    static Emission outline(B1Cfg cfg, int limit, Build build) {
        return outline(cfg, limit, true, build);
    }

    static Emission outline(B1Cfg cfg, int limit, boolean allowColdShrink, Build build) {
        try { return layout(cfg, limit, allowColdShrink, build); }
        catch (StackOverflowError deep) { return onDeepStack(() -> layout(cfg, limit, allowColdShrink, build)); }
    }

    /** Stack of the thread a deeply nested function (a 1,000-call fluent chain) is emitted on. Reserved, not
     * committed: only a function that overflowed the caller's stack pays for the thread. */
    private static final long DEEP_STACK_BYTES = 1L << 30;

    /** Runs the emission on a thread of its own with a stack that fits any chain the parser accepts. */
    static <T> T onDeepStack(java.util.function.Supplier<T> task) {
        Object[] outcome = new Object[1];
        Thread worker = new Thread(null, () -> {
            try { outcome[0] = task.get(); } catch (Throwable failure) { outcome[0] = failure; }
        }, "b1-deep-emit", DEEP_STACK_BYTES);
        worker.start();
        try { worker.join(); }
        catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while emitting a deeply nested function", interrupted);
        }
        if (outcome[0] instanceof RuntimeException failure) throw failure;
        if (outcome[0] instanceof Error failure) throw failure;
        @SuppressWarnings("unchecked") T result = (T) outcome[0];
        return result;
    }

    private static Emission layout(B1Cfg cfg, int limit, boolean allowColdShrink, Build build) {
        if (limit <= 0 || limit > 7500) throw new IllegalArgumentException("Invalid bytecode budget " + limit);
        List<Chunk> chunks = new ArrayList<>();
        Set<Integer> fragmented = new HashSet<>();
        boolean noLeaf = false, noCold = limit <= LEAF_INLINE_LIMIT;
        int coldBudget = 0, coldRunBytes = 0, coldAttempts = 0;
        int leafPad = 0, grain = grain(limit);
        boolean pooled = false;
        boolean fastEligible = allowColdShrink && B1Analysis.fastEligible(cfg);
        while (true) {
            List<byte[]> blobs = new ArrayList<>();
            Built built;
            try { built = build.build(chunks, fragmented, noLeaf, noCold, coldBudget, coldRunBytes, leafPad, grain, pooled, blobs); }
            catch (IllegalArgumentException ex) {
                Matcher match = CODE_OVERFLOW.matcher(String.valueOf(ex.getMessage()));
                if (!match.find()) throw ex;
                if (match.group(2).equals("runLeaf")) noLeaf = true;
                else if (match.group(2).startsWith("coldBranch")) {
                    if (coldBudget > 0 && coldAttempts < 4 && coldBudget > Math.max(180, limit / 5)) {
                        coldAttempts++;
                        coldBudget = Math.max(180, coldBudget * 2 / 3);
                    } else {
                        noCold = true;
                        coldBudget = 0;
                    }
                } else if (chunks.isEmpty() && match.group(2).equals("run") && fastEligible && !noCold
                        && !Boolean.getBoolean("b1.noColdOutline") && coldAttempts < 4
                        && (coldBudget == 0 || coldBudget > Math.max(180, limit / 5))) {
                    if (coldRunBytes == 0) coldRunBytes = Integer.parseInt(match.group(1));
                    coldAttempts++;
                    coldBudget = coldBudget == 0 ? Math.max(200, limit * 3 / 4) : Math.max(180, coldBudget * 2 / 3);
                } else if (chunks.isEmpty()) {
                    noCold = true;
                    coldBudget = 0;
                    chunks.add(new Chunk(1,cfg.blocks().size()));
                } else if (match.group(3) != null && split(chunks, fragmented, Integer.parseInt(match.group(3)))) continue;
                else if (match.group(2).startsWith("fragment") && grain > 0) grain /= 2;
                else if (match.group(3) != null) throw overflow("CFG block " + match.group(3), Integer.parseInt(match.group(1)), limit);
                else throw ex;
                continue;
            }
            byte[] bytes = built.bytes();
            // one parse measures the build: the leaf's padding, the constant pool, every method's length
            java.lang.classfile.ClassModel model = ClassFile.of().parse(bytes);
            List<MethodModel> methods = model.methods();
            int count = methods.size();
            String[] names = new String[count];
            int[] lengths = new int[count];
            int leaf = 0;
            for (int i = 0; i < count; i++) {
                MethodModel method = methods.get(i);
                names[i] = method.methodName().stringValue();
                lengths[i] = method.findAttribute(Attributes.code()).orElseThrow().codeLength();
                if (names[i].equals("runLeaf")) leaf = lengths[i];
            }
            if (leafPad == 0 && leaf > 0 && leaf < LEAF_INLINE_LIMIT) { leafPad = LEAF_INLINE_LIMIT - leaf; continue; }
            if (!pooled && model.constantPool().size() > TEXT_POOL_CP) { pooled = true; continue; }
            if (pooled && model.constantPool().size() > 2000 && coldBudget > 0 && chunks.isEmpty()) {
                noCold = true;
                coldBudget = 0;
                chunks.add(new Chunk(1, cfg.blocks().size()));
                continue;
            }
            List<Chunk> next = new ArrayList<>(chunks);
            boolean retry = false, coarse = false;
            boolean leafTooBig = false, runTooBig = false, coldTooBig = false, hasColdMethod = false;
            int max = 0, helpers = 0, runLen = 0, maxColdLen = 0;
            for (int i = 0; i < count; i++) {
                int length = lengths[i];
                String name = names[i];
                if (name.startsWith("fragment")) helpers++;
                if (name.startsWith("coldBranch")) { hasColdMethod = true; maxColdLen = Math.max(maxColdLen, length); }
                if (name.equals("run")) runLen = length;
                max = Math.max(max,length);
                if (length <= limit) continue;
                if (name.equals("runLeaf")) { leafTooBig = true; noLeaf = true; retry = true; }
                else if (name.startsWith("coldBranch")) coldTooBig = true;
                else if (chunks.isEmpty() && name.equals("run") && built.fast()) runTooBig = true;
                else if (chunks.isEmpty() && (name.equals("run") || name.equals("resumeBody"))) next.add(new Chunk(1,cfg.blocks().size()));
                else if (name.startsWith("fragmentBlock")) {
                    String block = name.substring("fragmentBlock".length());
                    if (!split(next, fragmented, Integer.parseInt(block))) {
                        if (grain == 0) throw overflow("CFG block " + block, length, limit);
                        coarse = true;
                    }
                } else if (name.startsWith("fragment") && grain > 0) coarse = true;
                else throw overflow(name, length, limit);
            }
            if (max <= limit) return new Emission(bytes, blobs, helpers, max, leaf > 0, built.fast(), names, lengths);
            if (!leafTooBig && (runTooBig || coldTooBig)) {
                if (coldTooBig && coldBudget == 0 && !runTooBig && limit < 1000) {
                    noCold = true;
                    retry = true;
                } else if (allowColdShrink && !noCold && !Boolean.getBoolean("b1.noColdOutline") && built.fast()) {
                    if (coldAttempts == 0) {
                        coldRunBytes = Math.max(runLen, runLen + maxColdLen);
                        coldBudget = Math.max(200, limit * 3 / 4);
                        coldAttempts = 1;
                        retry = true;
                    } else if (hasColdMethod && coldAttempts < 4 && coldBudget > Math.max(180, limit / 5)) {
                        coldAttempts++;
                        coldBudget = Math.max(180, coldBudget * 2 / 3);
                        retry = true;
                    } else {
                        noCold = true;
                        coldBudget = 0;
                        next.add(new Chunk(1, cfg.blocks().size()));
                    }
                } else {
                    noCold = true;
                    coldBudget = 0;
                    next.add(new Chunk(1, cfg.blocks().size()));
                }
            }
            if (coarse) grain /= 2;
            if (!retry) chunks = next;
        }
    }

    private static IllegalArgumentException overflow(String what, int length, int limit) {
        return new IllegalArgumentException(what + " requires " + length + " bytes (budget " + limit + ")");
    }

    /** Halves the region starting at block start; a region of one block is fragmented instead (once). False when
     * the region is one fragmented block already: only a finer grain makes it smaller. */
    static boolean split(List<Chunk> chunks, Set<Integer> fragmented, int start) {
        for (int i = 0; i < chunks.size(); i++) {
            Chunk chunk = chunks.get(i);
            if (chunk.first() != start) continue;
            int mid = (start + chunk.end()) >>> 1;
            if (mid == start) return fragmented.add(start);
            chunks.set(i,new Chunk(start,mid));
            chunks.add(i + 1,new Chunk(mid,chunk.end()));
            return true;
        }
        throw new IllegalStateException("Unknown outline region " + start);
    }

    /** The method that runs the region holding frame.pc: a binary search over the chunks' first blocks. */
    static String dispatcher(ClassBuilder cb, ClassDesc cls, List<Chunk> chunks, boolean threeArgs) {
        if (chunks.size() == 1) return "fragmentBlock" + chunks.getFirst().first();
        int mid = chunks.size() / 2;
        String left = dispatcher(cb, cls, chunks.subList(0,mid), threeArgs);
        String right = dispatcher(cb, cls, chunks.subList(mid,chunks.size()), threeArgs);
        String name = "dispatchRegion" + chunks.get(mid).first();
        int frameSlot = threeArgs ? 7 : 6;
        cb.withMethodBody(name, threeArgs ? STEP3 : STEP, ACC_PRIVATE | ACC_STATIC, c -> {
            Label upper = c.newLabel();
            c.aload(frameSlot).getfield(FRAME,"pc",CD_int).loadConstant(chunks.get(mid).first()).if_icmpge(upper);
            step(c, cls, left, frameSlot, threeArgs); c.ireturn().labelBinding(upper);
            step(c, cls, right, frameSlot, threeArgs); c.ireturn();
        });
        return name;
    }

    /** Calls a region method with run's arguments and the frame; it returns the pc of the next block to run. */
    static void step(CodeBuilder c, ClassDesc cls, String name, int frame, boolean threeArgs) {
        int runParams = threeArgs ? 7 : 6;
        for (int i = 0; i < runParams; i++) c.aload(i);
        c.aload(frame).invokestatic(cls, name, threeArgs ? STEP3 : STEP);
    }
}
