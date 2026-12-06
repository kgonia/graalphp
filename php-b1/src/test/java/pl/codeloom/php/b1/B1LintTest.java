package pl.codeloom.php.b1;

import org.junit.jupiter.api.Test;
import pl.codeloom.php.b1.runtime.B1Callable;
import pl.codeloom.php.b1.runtime.B1RequestContext;
import pl.codeloom.php.b1.runtime.HotPath;
import pl.codeloom.php.ir.PhpIrLowerer;

import java.lang.classfile.*;
import java.lang.constant.*;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.stream.Collectors;

import static java.lang.classfile.ClassFile.*;
import static java.lang.constant.ConstantDescs.*;
import static org.junit.jupiter.api.Assertions.*;

class B1LintTest {
    private static final ClassDesc SAMPLE = ClassDesc.of("sample.ArbitraryName");
    private static final ClassDesc BASE = ClassDesc.of(B1Callable.class.getName());
    private static final ClassDesc CTX = ClassDesc.of(B1RequestContext.class.getName());

    static final class BadRuntime {
        @HotPath(lookup = true)
        static Object[] dispatch(java.util.Map<String, Object> table, String name, long value) {
            return new Object[]{table.get(name), table.get(name), name.getBytes(StandardCharsets.UTF_8), value};
        }
    }

    @Test void hotRuntimeAnnotationsEnableTheDispatchAndLookupChecks() throws Exception {
        try (var bytes = BadRuntime.class.getResourceAsStream("B1LintTest$BadRuntime.class")) {
            assertNotNull(bytes);
            var violations = B1Lint.inspect(bytes.readAllBytes(), B1Lint.Kind.RUNTIME);
            assertEquals(Set.of("B1-04", "B1-05", "B1-06", "B1-07"), violations.stream()
                    .map(s -> s.substring(0, 5)).collect(Collectors.toSet()));
        }
    }

    interface AlternateCallable { Object apply(B1RequestContext context); }

    static class AlternativeDispatcher {
        static Object callSlice(AlternateCallable target, B1RequestContext context) { return target.apply(context); }
    }

    @Test void checksAlternativeCallableOwnersAndDispatchSignatures() throws Exception {
        try (var bytes = AlternativeDispatcher.class.getResourceAsStream("B1LintTest$AlternativeDispatcher.class")) {
            var errors = B1Lint.inspect(bytes.readAllBytes(), B1Lint.Kind.RUNTIME);
            assertTrue(errors.stream().anyMatch(e -> e.startsWith("B1-03")));
            assertTrue(errors.stream().anyMatch(e -> e.startsWith("B1-04") && e.contains("callSlice")));
        }
    }

    static class FunctionalDispatcher {
        @HotPath
        static Object hot(B1RequestContext ctx, java.util.function.Function<Object, Object> fn, Object arg) {
            return fn.apply(arg);
        }

        static Object cold(java.util.function.Function<Object, Object> fn, Object arg) { return fn.apply(arg); }
    }

    @Test void rejectsFunctionalInterfacesInEmittedCodeAndHotRuntimeMethods() throws Exception {
        try (var stream = FunctionalDispatcher.class.getResourceAsStream("B1LintTest$FunctionalDispatcher.class")) {
            byte[] bytes = stream.readAllBytes();
            var runtime = B1Lint.inspect(bytes, B1Lint.Kind.RUNTIME);
            assertTrue(runtime.stream().anyMatch(e -> e.startsWith("B1-03") && e.endsWith(".hot")));
            assertFalse(runtime.stream().anyMatch(e -> e.endsWith(".cold")));
            assertTrue(B1Lint.inspect(bytes, B1Lint.Kind.EMITTED).stream()
                    .anyMatch(e -> e.startsWith("B1-03") && e.endsWith(".cold")));
        }
    }

    @Test void rejectsNonvirtualCallableDispatch() {
        var object = ClassDesc.of("pl.codeloom.php.b1.runtime.B1Object");
        var signature = MethodTypeDesc.of(CD_Object, CTX, object, CD_Object);
        byte[] bytes = ClassFile.of().build(SAMPLE, cb -> cb.withSuperclass(BASE)
                .withMethodBody("run", signature, ACC_PUBLIC, c -> c.aload(0).aload(1).aload(2).aload(3)
                        .invokespecial(BASE, "invoke1", signature).areturn()));
        for (var kind : B1Lint.Kind.values())
            assertTrue(B1Lint.inspect(bytes, kind).stream().anyMatch(e -> e.startsWith("B1-03 nonvirtual")));
    }

    @Test void distinguishesPhpStringDataFromSymbolicTypes() {
        var php = "<?php echo 'com/oracle/truffle/api/Node'; echo 'java/lang/ThreadLocal';";
        var unit = PhpIrLowerer.lowerFile("literal.php", php.getBytes(StandardCharsets.UTF_8));
        B1Lint.requireClean(B1ClassFileEmitter.emit(B1CfgLowerer.lower(unit.functions().getFirst())), B1Lint.Kind.EMITTED);
        var node = ClassDesc.of("com.oracle.truffle.api.Node");
        byte[] symbolic = ClassFile.of().build(SAMPLE, cb -> cb.withSuperclass(BASE).withMethodBody("test",
                MethodTypeDesc.of(CD_void, CTX), ACC_STATIC, c -> c.aconst_null()
                        .invokevirtual(node, "method", MethodTypeDesc.of(CD_void)).return_()));
        assertTrue(B1Lint.inspect(symbolic, B1Lint.Kind.EMITTED).stream().anyMatch(e -> e.startsWith("B1-08")));
    }

    static final class IndirectLookup {
        static Object read(java.util.Map<String,Object> map,String key) { return map.get(key); }
    }

    static final class BadBridge {
        public Object invoke1(B1RequestContext ctx,pl.codeloom.php.b1.runtime.B1Object self,Object value) {
            return wrap(value);
        }
        private Object wrap(Object value) { return new Object[]{value}; }
        @HotPath(lookup = true)
        static Object lookup(B1RequestContext ctx,java.util.Map<String,Object> map,String key) {
            if (IndirectLookup.read(map,key) == null) return null;
            return IndirectLookup.read(map,key);
        }
    }

    @Test void followsDispatchAndLookupHelpers() throws Exception {
        try (var stream = BadBridge.class.getResourceAsStream("B1LintTest$BadBridge.class")) {
            var findings = B1Lint.inspect(stream.readAllBytes(),B1Lint.Kind.RUNTIME);
            assertTrue(findings.stream().anyMatch(f -> f.startsWith("B1-06")));
            assertTrue(findings.stream().anyMatch(f -> f.startsWith("B1-07")));
        }
    }

    @Test void checksDebugOnlyDescriptorsAndGenericSignatures() {
        for (boolean generic : new boolean[]{false,true}) {
            byte[] bytes = ClassFile.of().build(SAMPLE,cb -> cb.withMethodBody("sample",
                    MethodTypeDesc.of(CD_void,CD_Object),ACC_STATIC,c -> {
                Label from = c.newBoundLabel();
                c.nop();
                Label to = c.newBoundLabel();
                if (generic) c.localVariableType(0,"v",Signature.parseFrom("Ljava/util/List<Lcom/oracle/truffle/api/Node;>;"),from,to);
                else c.localVariable(0,"v",ClassDesc.of("com.oracle.truffle.api.Node"),from,to);
                c.return_();
            }));
            assertTrue(B1Lint.inspect(bytes,B1Lint.Kind.RUNTIME).stream().anyMatch(f -> f.startsWith("B1-08")));
        }
    }

    @Test void rejectsViolationsBeforeAnyClassIsDefined() {
        byte[] bytes = ClassFile.of().build(SAMPLE, cb -> {
            cb.withSuperclass(BASE);
            cb.withField("state", ClassDesc.of("com.oracle.truffle.api.nodes.Node").arrayType(), ACC_STATIC);
            cb.withMethodBody("wrong", MethodTypeDesc.of(CD_void), ACC_STATIC, c -> {
                for (int i = 0; i < 7500; i++) c.nop();
                c.aconst_null().aconst_null().aconst_null().invokeinterface(BASE, "invoke0",
                        MethodTypeDesc.of(CD_Object, CTX, ClassDesc.of("pl.codeloom.php.b1.runtime.B1Object"))).pop().return_();
            });
            cb.withMethodBody("<clinit>", MethodTypeDesc.of(CD_void), ACC_STATIC, c -> {
                for (int i = 0; i < 4000; i++) c.nop();
                c.return_();
            });
            var concat = ofCallsiteBootstrap(ClassDesc.of("java.lang.invoke.StringConcatFactory"), "makeConcat",
                    CD_CallSite);
            cb.withMethodBody("dynamic", MethodTypeDesc.of(CD_String, CTX), ACC_STATIC, c ->
                    c.invokedynamic(DynamicCallSiteDesc.of(concat, "concat", MethodTypeDesc.of(CD_String))).areturn());
        });
        var findings = B1Lint.inspect(bytes, B1Lint.Kind.EMITTED);
        assertEquals(Set.of("B1-01", "B1-02", "B1-03", "B1-04", "B1-08"), findings.stream()
                .map(s -> s.substring(0, 5)).collect(Collectors.toSet()));
        assertTrue(findings.stream().anyMatch(s -> s.contains("<clinit>") && s.contains("4001")));
        assertTrue(findings.stream().anyMatch(s -> s.contains("context parameter 0")));
        assertThrows(IllegalStateException.class, () -> B1Lint.requireClean(bytes, B1Lint.Kind.EMITTED));
    }

    @Test void permitsDynamicConstantsAndEmitsPrimitiveIntegerLocals() {
        byte[] condy = ClassFile.of().build(SAMPLE, cb -> cb.withSuperclass(BASE).withMethodBody("load",
                MethodTypeDesc.of(CD_Object, CTX), ACC_STATIC, c -> c.ldc(NULL).areturn()));
        assertDoesNotThrow(() -> B1Lint.requireClean(condy, B1Lint.Kind.EMITTED));

        var unit = PhpIrLowerer.lowerFile("integer.php", "<?php function f() { $x = 42; return $x; } echo f();"
                .getBytes(StandardCharsets.UTF_8));
        var bytes = B1ClassFileEmitter.emit(B1CfgLowerer.lower(unit.functions().get(1)));
        var instructions = ClassFile.of().parse(bytes).methods().stream().filter(m -> m.methodName().equalsString("run"))
                .findFirst().orElseThrow().code().orElseThrow().elementStream().filter(Instruction.class::isInstance)
                .map(Instruction.class::cast).map(Instruction::opcode).toList();
        assertTrue(instructions.contains(Opcode.LSTORE));
        assertTrue(instructions.contains(Opcode.LLOAD));
        assertDoesNotThrow(() -> B1Lint.requireClean(bytes, B1Lint.Kind.EMITTED));
    }

    static final class BadStaticAndVirtualThread {
        static final java.util.HashMap<String, Object> LEAK = new java.util.HashMap<>();
        static Thread spawn(Runnable r) { return Thread.ofVirtual().unstarted(r); }
    }

    @Test void enforcesB109ThroughB113() throws Exception {
        // B1-11 & B1-13 on runtime class
        try (var stream = BadStaticAndVirtualThread.class.getResourceAsStream("B1LintTest$BadStaticAndVirtualThread.class")) {
            assertNotNull(stream);
            var runtimeFindings = B1Lint.inspect(stream.readAllBytes(), B1Lint.Kind.RUNTIME);
            assertTrue(runtimeFindings.stream().anyMatch(f -> f.startsWith("B1-11")));
            assertTrue(runtimeFindings.stream().anyMatch(f -> f.startsWith("B1-13")));
        }
        // B1-09 (oversized inline string), B1-10 (outlined fragment calling leave/pushFrame), B1-12 (retained IR ref)
        var frame = ClassDesc.of("pl.codeloom.php.b1.runtime.B1Frame");
        var irUnit = ClassDesc.of("pl.codeloom.php.ir.IrUnit");
        byte[] badEmitted = ClassFile.of().build(SAMPLE, cb -> {
            cb.withSuperclass(BASE);
            cb.withField("retained", irUnit, ACC_PRIVATE | ACC_FINAL);
            cb.withMethodBody("fragment0", MethodTypeDesc.of(CD_Object, CTX, frame), ACC_PRIVATE | ACC_STATIC, c -> {
                c.ldc("x".repeat(16_385)).pop();
                c.aload(1).aconst_null().invokevirtual(frame, "leave", MethodTypeDesc.of(CD_void, CD_Object));
                c.aconst_null().areturn();
            });
        });
        var emittedFindings = B1Lint.inspect(badEmitted, B1Lint.Kind.EMITTED);
        assertTrue(emittedFindings.stream().anyMatch(f -> f.startsWith("B1-09")));
        assertTrue(emittedFindings.stream().anyMatch(f -> f.startsWith("B1-10")));
        assertTrue(emittedFindings.stream().anyMatch(f -> f.startsWith("B1-12")));
    }

    static final class BadW4Runtime {
        static final java.util.BitSet BITS = new java.util.BitSet();
        static final StringBuilder BUF = new StringBuilder();
        static void mutateGlobals() {
            java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("UTC"));
            java.util.Locale.setDefault(java.util.Locale.ROOT);
            System.setProperty("b1.test", "1");
        }
    }

    @Test void enforcesB108GraalvmB111ExtendedAndB114JvmGlobals() throws Exception {
        try (var stream = BadW4Runtime.class.getResourceAsStream("B1LintTest$BadW4Runtime.class")) {
            assertNotNull(stream);
            var findings = B1Lint.inspect(stream.readAllBytes(), B1Lint.Kind.RUNTIME);
            assertEquals(2, findings.stream().filter(f -> f.startsWith("B1-11")).count());
            assertEquals(3, findings.stream().filter(f -> f.startsWith("B1-14")).count());
        }
        var polyglot = ClassDesc.of("org.graalvm.polyglot.Context");
        byte[] graalRef = ClassFile.of().build(SAMPLE, cb -> cb.withSuperclass(BASE).withMethodBody("test",
                MethodTypeDesc.of(CD_void, CTX), ACC_STATIC, c -> c.aconst_null()
                        .invokevirtual(polyglot, "close", MethodTypeDesc.of(CD_void)).return_()));
        assertTrue(B1Lint.inspect(graalRef, B1Lint.Kind.EMITTED).stream().anyMatch(f -> f.startsWith("B1-08")));
    }

    static final class CaseMapping {
        static String lower(String s) { return s.toLowerCase(); }
        static String upper(String s) { return s.toUpperCase(); }
        static String rooted(String s) { return s.toLowerCase(java.util.Locale.ROOT) + s.toUpperCase(java.util.Locale.ROOT); }
    }

    @Test void rejectsDefaultLocaleCaseMappingEverywhere() throws Exception {
        byte[] bytes = classBytes(CaseMapping.class);
        for (var kind : B1Lint.Kind.values()) {
            var findings = B1Lint.inspect(bytes, kind);
            assertTrue(findings.stream().anyMatch(f -> f.startsWith("B1-05") && f.contains(".lower") && f.endsWith("toLowerCase()")));
            assertTrue(findings.stream().anyMatch(f -> f.startsWith("B1-05") && f.contains(".upper") && f.endsWith("toUpperCase()")));
            assertFalse(findings.stream().anyMatch(f -> f.startsWith("B1-05") && f.contains(".rooted")));
        }
    }

    static final class HotStrings {
        @HotPath
        static String concat(B1RequestContext ctx, String a, String b) { return a + "::" + b; }
        @HotPath
        static String[] split(B1RequestContext ctx, String a) { return a.split("\\|"); }
        @HotPath
        static char[] chars(B1RequestContext ctx, String a) { return a.toCharArray(); }
        @HotPath
        static Object collections(B1RequestContext ctx) {
            return new Object[]{new java.util.ArrayList<>(), new java.util.HashMap<>(), new java.util.HashSet<>()};
        }
        static Object cold(String a, String b) {
            return new java.util.ArrayList<>(java.util.List.of((a + b).split(","), a.toCharArray()));
        }
    }

    @Test void rejectsConcatenationSplitAndCollectionsOnHotPathsOnly() throws Exception {
        var findings = B1Lint.inspect(classBytes(HotStrings.class), B1Lint.Kind.RUNTIME);
        assertTrue(findings.stream().anyMatch(f -> f.startsWith("B1-05 string concatenation") && f.endsWith(".concat")));
        assertTrue(findings.stream().anyMatch(f -> f.startsWith("B1-05 String.split") && f.endsWith(".split")));
        assertTrue(findings.stream().anyMatch(f -> f.startsWith("B1-05 String.toCharArray") && f.endsWith(".chars")));
        assertEquals(Set.of("java/util/ArrayList", "java/util/HashMap", "java/util/HashSet"), findings.stream()
                .filter(f -> f.startsWith("B1-15 collection allocation") && f.contains(".collections:"))
                .map(f -> f.substring(f.lastIndexOf(' ') + 1)).collect(Collectors.toSet()));
        assertFalse(findings.stream().anyMatch(f -> f.contains(".cold")));
        assertFalse(findings.stream().anyMatch(f -> f.startsWith("B1-02")));
    }

    static final class FoldingLookup {
        @HotPath(lookup = true)
        static Object find(B1RequestContext ctx, java.util.Map<String, Object> table, String name) {
            return table.get(pl.codeloom.php.ir.AsciiCase.lower(name));
        }
    }

    @Test void rejectsCaseFoldingInsideLookups() throws Exception {
        var findings = B1Lint.inspect(classBytes(FoldingLookup.class), B1Lint.Kind.RUNTIME);
        assertTrue(findings.stream().anyMatch(f -> f.startsWith("B1-07 uncached name") && f.endsWith(".find")));
    }

    /** The real runtime, shared core, FFM layer and HTTP server, as verify-b1-standalone.ps1 lints them. */
    @Test void realRuntimeCoreFfiAndHttpServerClassesAreClean() throws Exception {
        // b1/ is php-b1's, core/ and ffi/ are php-core's: a class directory, or the module's jar in a reactor package
        var findings = new java.util.ArrayList<String>();
        int httpCount = 0;
        try (var b1 = openClassRoot(B1RequestContext.class);
             var core = openClassRoot(pl.codeloom.php.core.Resources.class)) {
            for (var dir : java.util.List.of("b1/runtime", "core", "ffi")) {
                try (var walk = java.nio.file.Files.walk((dir.startsWith("b1/") ? b1.root : core.root).resolve(dir))) {
                    for (var file : walk.filter(p -> p.toString().endsWith(".class")).toList()) {
                        findings.addAll(B1Lint.inspect(java.nio.file.Files.readAllBytes(file), B1Lint.Kind.RUNTIME));
                    }
                }
            }
            try (var http = java.nio.file.Files.newDirectoryStream(b1.root.resolve("b1"), "B1HttpMain*.class")) {
                for (var file : http) {
                    httpCount++;
                    findings.addAll(B1Lint.inspect(java.nio.file.Files.readAllBytes(file), B1Lint.Kind.RUNTIME));
                }
            }
        }
        assertTrue(httpCount > 0, "no B1HttpMain classes");
        assertEquals(java.util.List.of(), findings);
    }

    /**
     * W6-2's server boundary: the request supervisor (B1ServerConcurrency and its backends) and the public embedding
     * API (b1/api) keep the rules about state and the JVM: no Truffle/GraalVM (B1-08), no mutable statics or ambient
     * context (B1-04, B1-11), no virtual threads (B1-13), no JVM-global mutation (B1-14). The dispatch rules (B1-02,
     * B1-03, B1-04's context parameter, ...) are the runtime's hot paths', not a supervisor's of Callables. On JDK 28 the
     * Multi-Release JAR's versions/28 classes are linted as well; their one sanctioned finding is B1ServerConcurrency's
     * ScopedValue (B1-04 ambient context), which binds the request id at the server boundary, never in a request context.
     */
    @Test void serverBoundaryAndEmbeddingApiClassesAreClean() throws Exception {
        var findings = new java.util.ArrayList<String>();
        int count = 0;
        try (var b1 = openClassRoot(B1RequestContext.class)) {
            var files = new java.util.ArrayList<java.nio.file.Path>();
            for (String pattern : java.util.List.of("B1ServerConcurrency*.class", "B1RequestSupervisor*.class")) {
                try (var stream = java.nio.file.Files.newDirectoryStream(b1.root.resolve("b1"), pattern)) {
                    stream.forEach(files::add);
                }
            }
            try (var walk = java.nio.file.Files.walk(b1.root.resolve("b1/api"))) {
                walk.filter(p -> p.toString().endsWith(".class")).forEach(files::add);
            }
            // the class directory or the jar's root (b1.root is its pl/codeloom/php)
            var versioned = b1.root.getParent().getParent().getParent().resolve("META-INF/versions/28/pl/codeloom/php/b1");
            if (java.nio.file.Files.isDirectory(versioned)) {
                try (var stream = java.nio.file.Files.newDirectoryStream(versioned, "*.class")) { stream.forEach(files::add); }
            }
            for (var file : files) {
                count++;
                for (String finding : B1Lint.inspect(java.nio.file.Files.readAllBytes(file), B1Lint.Kind.RUNTIME)) {
                    boolean boundaryRule = finding.startsWith("B1-08") || finding.startsWith("B1-04 mutable static")
                            || finding.startsWith("B1-04 ambient context") || finding.startsWith("B1-11")
                            || finding.startsWith("B1-13") || finding.startsWith("B1-14");
                    if (!boundaryRule) continue;
                    boolean sanctioned = file.toString().replace('\\', '/').contains("META-INF/versions/28/")
                            && finding.equals("B1-04 ambient context in pl/codeloom/php/b1/B1ServerConcurrency");
                    if (!sanctioned) findings.add(finding);
                }
            }
        }
        assertTrue(count >= 6, "found only " + count + " classes");
        assertEquals(java.util.List.of(), findings);
    }

    record ClassRoot(java.nio.file.Path root, java.nio.file.FileSystem fs) implements AutoCloseable {
        @Override public void close() throws java.io.IOException { if (fs != null) fs.close(); }
    }

    /** The pl/codeloom/php directory of the class directory or jar that type was loaded from, closing any jar FS. */
    static ClassRoot openClassRoot(Class<?> type) throws Exception {
        var location = java.nio.file.Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI());
        if (java.nio.file.Files.isDirectory(location)) return new ClassRoot(location.resolve("pl/codeloom/php"), null);
        var fs = java.nio.file.FileSystems.newFileSystem(location);
        return new ClassRoot(fs.getPath("/pl/codeloom/php"), fs);
    }

    private static byte[] classBytes(Class<?> type) throws java.io.IOException {
        String name = type.getName();
        try (var in = type.getResourceAsStream(name.substring(name.lastIndexOf('.') + 1) + ".class")) {
            assertNotNull(in);
            return in.readAllBytes();
        }
    }
}
