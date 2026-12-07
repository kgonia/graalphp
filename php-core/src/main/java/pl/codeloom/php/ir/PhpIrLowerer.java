package pl.codeloom.php.ir;

import pl.codeloom.php.parser.Ast;
import pl.codeloom.php.parser.JumpChecks;
import pl.codeloom.php.parser.Names;
import pl.codeloom.php.parser.zend.ZendParser;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static pl.codeloom.php.ir.IrUnit.*;
import static pl.codeloom.php.parser.zend.derived.ZendConstants.ZEND_ACC_ABSTRACT;
import static pl.codeloom.php.parser.zend.derived.ZendConstants.ZEND_ACC_ANON_CLASS;
import static pl.codeloom.php.parser.zend.derived.ZendConstants.ZEND_ACC_ENUM;
import static pl.codeloom.php.parser.zend.derived.ZendConstants.ZEND_ACC_EXPLICIT_ABSTRACT_CLASS;
import static pl.codeloom.php.parser.zend.derived.ZendConstants.ZEND_ACC_FINAL;
import static pl.codeloom.php.parser.zend.derived.ZendConstants.ZEND_ACC_GENERATOR;
import static pl.codeloom.php.parser.zend.derived.ZendConstants.ZEND_ACC_INTERFACE;
import static pl.codeloom.php.parser.zend.derived.ZendConstants.ZEND_ACC_READONLY;
import static pl.codeloom.php.parser.zend.derived.ZendConstants.ZEND_ACC_READONLY_CLASS;
import static pl.codeloom.php.parser.zend.derived.ZendConstants.ZEND_ACC_RETURN_REFERENCE;
import static pl.codeloom.php.parser.zend.derived.ZendConstants.ZEND_ACC_TRAIT;

/** The first file-level subset. A declined declaration or body declines the entire unit before publication. */
public final class PhpIrLowerer {
    public static final class UnsupportedIr extends RuntimeException {
        private final String category;
        UnsupportedIr(String reason) { this(reason, reason); }
        UnsupportedIr(String category, String message) {
            super(message, null, false, false);
            this.category = category;
        }
        /** What was declined, free of names, literals and lines, so declines count by category across files: the
         * php-ast kind and the declined form of it (AST_CLASS(extends), AST_BINARY_OP(**), AST_CALL(compact)), or a
         * whole-unit reason (compile diagnostics(E_DEPRECATED), special variable $_SERVER). The message adds the
         * line and, where it helps, the name involved. */
        public String category() { return category; }
    }

    private final String file;
    private boolean evalThis;
    /** B1's language level: the Truffle subset plus constructs only the B1 backend implements. The Truffle
     * entry points keep it off, so their IR coverage (and therefore their behaviour) is unchanged. */
    private boolean extended;
    /** With {@link #lowerB1Declarations}: the folded names of the top-level declarations to link. */
    private Set<String> keep;
    private final List<IrFunction> functions = new ArrayList<>();
    private final List<IrClass> classes = new ArrayList<>();
    private final List<Diagnostic> diagnostics = new ArrayList<>();
    private final Set<String> functionNames = new HashSet<>();
    private final Set<String> classNames = new HashSet<>();

    private final java.util.function.Predicate<String> externalFunction, externalClass;

    private PhpIrLowerer(String file, java.util.function.Predicate<String> externalFunction,
                         java.util.function.Predicate<String> externalClass) {
        this.file = file;
        this.externalFunction = externalFunction;
        this.externalClass = externalClass;
    }

    /** Operands PHP fetches lazily (delayed oplines): CVs, $this, literals and property/dimension chains of them.
     * Evaluating anything else first and using it later needs a temporary that owns it. */
    public static boolean delayable(Expr e) {
        return switch (e) {
            case Read ignored -> true;
            case QuietRead ignored -> true;
            case This ignored -> true;
            case Literal ignored -> true;
            case Property p -> delayable(p.receiver());
            case Dim d -> delayable(d.base()) && delayable(d.key());
            case LoadTemp ignored -> true;
            // A dimension chain whose computed keys are already held: the keys run first, the fetch is delayed.
            // An expression-context destructuring ([$a] = $rhs as a value, destructureExpr) yields its held source
            // after unpacking, side effects PHP runs where the expression stands: never delayed.
            case Prepared p -> !(p.result() instanceof LoadTemp) && delayable(p.result());
            default -> false;
        };
    }
    public static IrUnit lowerFile(String file, byte[] source) {
        return lowerFile(file, source, ignored -> false, ignored -> false);
    }

    public static IrUnit lowerFile(String file, byte[] source, java.util.function.Predicate<String> functions,
                                   java.util.function.Predicate<String> classes) {
        return lowerEval(file,source,functions,classes,false);
    }

    public static IrUnit lowerEval(String file,byte[] source,java.util.function.Predicate<String> functions,
                                   java.util.function.Predicate<String> classes,boolean hasThis) {
        var parsed = ZendParser.parse(source);
        try {
            declineDiagnostics(parsed);
        } catch (JumpChecks.Failure failure) {
            throw new PhpCompileFatal(failure.getMessage(),new IrSourceSpan(file,failure.line),"#0 {main}");
        }
        var lowerer = new PhpIrLowerer(file,functions,classes);
        lowerer.evalThis = hasThis;
        return lowerer.unit(parsed.ast());
    }

    /** B1 language level for a whole file. Unknown functions and classes resolve at run time. */
    public static IrUnit lowerB1File(String file, byte[] source, java.util.function.Predicate<String> functions,
                                     java.util.function.Predicate<String> classes) {
        return lowerB1(file,source,functions,classes,false,null,true);
    }
    public static IrUnit lowerB1Eval(String file, byte[] source, java.util.function.Predicate<String> functions,
                                     java.util.function.Predicate<String> classes, boolean hasThis) {
        return lowerB1(file,source,functions,classes,hasThis,null,false);
    }
    /** Links only the named top-level function and class declarations of an unmodified file. Its statements and
     * other declarations are not part of the unit; calling one of those raises PHP's undefined-function error. */
    public static IrUnit lowerB1Declarations(String file, byte[] source, Set<String> names) {
        Set<String> folded = new HashSet<>();
        for (String name : names) folded.add(AsciiCase.lower(name));
        return lowerB1(file,source,ignored -> false,ignored -> false,false,folded,true);
    }
    private static IrUnit lowerB1(String file, byte[] source, java.util.function.Predicate<String> functions,
                                  java.util.function.Predicate<String> classes, boolean hasThis, Set<String> keep, boolean fileMode) {
        ZendParser.Result parsed = fileMode ? ZendParser.parseFile(source) : ZendParser.parse(source);
        try {
            declineDiagnostics(parsed);
        } catch (JumpChecks.Failure failure) {
            throw new PhpCompileFatal(failure.getMessage(),new IrSourceSpan(file,failure.line),"#0 {main}");
        }
        PhpIrLowerer lowerer = new PhpIrLowerer(file,functions,classes);
        lowerer.evalThis = hasThis;
        lowerer.extended = true;
        lowerer.keep = keep;
        return lowerer.unit(parsed.ast());
    }

    /** A unit with compile-time diagnostics (deprecations, warnings) is declined: the backends do not replay them. */
    private static void declineDiagnostics(ZendParser.Result parsed) {
        List<pl.codeloom.php.parser.zend.CompilerGlobals.Diagnostic> found = parsed.diagnostics();
        if (found.isEmpty()) found = JumpChecks.file(parsed.ast());
        if (found.isEmpty()) return;
        pl.codeloom.php.parser.zend.CompilerGlobals.Diagnostic first = found.getFirst();
        String type = switch (first.type()) {
            case 2 -> "E_WARNING";
            case 8 -> "E_NOTICE";
            case 128 -> "E_COMPILE_WARNING";
            case 8192 -> "E_DEPRECATED";
            default -> "E_" + first.type();
        };
        throw new UnsupportedIr("compile diagnostics(" + type + ")",
                "compile diagnostics: " + first.message() + " on line " + first.line());
    }

    /** The normal Truffle entry point has already run parser diagnostics and JumpChecks. */
    public static IrUnit lowerFile(String file, Ast checkedFile) {
        return lowerFile(file,checkedFile,false);
    }
    public static IrUnit lowerFile(String file,Ast checkedFile,boolean eval) {
        var lowerer = new PhpIrLowerer(file,ignored -> false,ignored -> false);
        lowerer.evalThis = eval;
        return lowerer.unit(checkedFile);
    }

    private IrUnit unit(Ast tree) {
        if (keep != null) {
            List<Object> kept = new ArrayList<>();
            for (Object item : tree.children()) {
                Ast n = node(item);
                if ((n.is("AST_FUNC_DECL") || n.is("AST_CLASS")) && keep.contains(AsciiCase.lower(name(n)))) kept.add(n);
            }
            tree = new Ast(tree.kind,tree.flags,tree.line,tree.endLine,kept,null);
        }
        functions.add(null); // function 0 is the file
        List<Scoped> items = topLevel(tree);
        // PHP binds unconditional declarations before its first statement, including forward calls.
        for (Scoped item : items) {
            Ast n = item.node();
            if (n.is("AST_FUNC_DECL") && !functionNames.add(AsciiCase.lower(item.names().declared(name(n))))) {
                Ast previous = items.stream().filter(d -> d.node().is("AST_FUNC_DECL")
                        && d.names().declared(name(d.node())).equalsIgnoreCase(item.names().declared(name(n))))
                        .findFirst().orElseThrow().node();
                throw new PhpCompileFatal("Cannot redeclare function " + item.names().declared(name(n))
                        + "() (previously declared in " + file + ":" + previous.line + ")",at(n),"#0 {main}");
            }
            if (n.is("AST_CLASS")) classNames.add(AsciiCase.lower(item.names().declared(name(n))));
        }
        boolean strict = false;
        boolean first = true;
        var main = new Body(null);
        main.reuseTemps = tree.size() >= IrUnit.LARGE_BODY_STATEMENTS;
        var code = new ArrayList<Statement>();
        for (int i = 0; i < items.size(); i++) {
            Scoped item = items.get(i);
            Ast node = item.node();
            names = item.names();
            // a literal statement topLevel skipped is a statement all the same
            if (i == literalAt) first = false;
            if (node.is("AST_DECLARE")) {
                Ast entries = node.node("declares");
                if (!extended) check(first, node, "not first statement");
                check(entries.size() == 1, node, "several directives");
                check(node.get("stmts") == null, node, "block");
                Ast entry = node(entries.child(0));
                String directive = name(entry);
                if (!"strict_types".equalsIgnoreCase(directive)) throw unsupported(node, AsciiCase.lower(directive));
                if (!first) throw new PhpCompileFatal("strict_types declaration must be the very first statement in the script",
                        at(node), "#0 {main}");
                check(entry.get("value") instanceof Long n && (n == 0 || n == 1), node, "strict_types value");
                strict |= Long.valueOf(1).equals(entry.get("value"));
                continue;
            }
            first = false;
            switch (node.kind) {
                case "AST_FUNC_DECL" -> function(node, null);
                case "AST_CLASS" -> {
                    if (extended) classDeclB1(node); else classDecl(node);
                    var cls = classes.getLast();
                    code.add(new ClassDeclaration(cls.id(), cls.name(), cls.at()));
                }
                default -> main.append(code,node);
            }
        }
        names = Names.GLOBAL;
        code = main.exposeLabels(code);
        functions.set(0, main.finish(0, file, tree, List.of(), code));
        for (IrFunction function : functions) checkTransfers(function.body(), Set.of(), 0);
        return diagnostics.isEmpty() ? new IrUnit(file, strict, functions, classes)
                : new IrUnit(file, strict, functions, classes, diagnostics);
    }

    /** B1 level: the namespace and imports in effect where the code being lowered appears (global otherwise). */
    private Names names = Names.GLOBAL;
    /** A top-level statement with the namespace and imports in effect where it appears. */
    private record Scoped(Ast node, Names names) {}
    /** The index in topLevel's list before which its first skipped literal statement stood, or -1. */
    private int literalAt = -1;

    /** The file's top-level statements in order: at the B1 level, namespace blocks opened and use statements applied. */
    private List<Scoped> topLevel(Ast tree) {
        List<Scoped> out = new ArrayList<>();
        Names current = Names.GLOBAL;
        boolean beforeNamespace = true, sawNamespace = false;
        for (Object item : tree.children()) {
            if (literalStatement(item)) {
                // a statement all the same: a namespace declaration may no longer follow it, nor declare(strict_types)
                if (current == Names.GLOBAL) beforeNamespace = false;
                if (literalAt < 0) literalAt = out.size();
                continue;
            }
            Ast n = node(item);
            if (extended && n.is("AST_NAMESPACE")) {
                if (!beforeNamespace && !sawNamespace) throw new PhpCompileFatal(
                        "Namespace declaration statement has to be the very first statement or after any declare call in the script", at(n), "#0 {main}");
                sawNamespace = true;
                String namespace = n.get("name") instanceof String text ? text : null;
                Ast stmts = n.node("stmts");
                if (stmts == null) { current = Names.namespace(namespace); continue; }
                Names inner = Names.namespace(namespace);
                for (Object child : stmts.children()) if (!literalStatement(child)) inner = scoped(node(child), inner, out);
                current = Names.GLOBAL;
                continue;
            }
            if (!n.is("AST_DECLARE") && current == Names.GLOBAL) beforeNamespace = false;
            current = scoped(n, current, out);
        }
        return out;
    }
    /** Adds a statement, or applies a use statement to the imports; returns the imports in effect after it. */
    private Names scoped(Ast n, Names current, List<Scoped> out) {
        if (extended && n.is("AST_USE")) {
            for (Object e : n.children()) {
                Ast use = node(e);
                current = checkedUse(current, n.flags != 0 ? n.flags : use.flags, name(use), use);
            }
            return current;
        }
        if (extended && n.is("AST_GROUP_USE")) {
            Ast uses = n.node("uses");
            String prefix = n.get("prefix") instanceof String text ? text : "";
            for (Object e : uses.children()) {
                Ast use = node(e);
                current = checkedUse(current, n.flags != 0 ? n.flags : use.flags, prefix + "\\" + name(use), use);
            }
            return current;
        }
        out.add(new Scoped(n, current));
        return current;
    }

    private Names checkedUse(Names current, int kind, String target, Ast use) {
        String alias = use.get("alias") instanceof String a ? a : target.substring(target.lastIndexOf('\\') + 1);
        if (current.hasSymbolImport(kind, alias)) throw new PhpCompileFatal(
                "Cannot use " + (kind == 2 ? "function " : "const ") + target + " as " + alias
                        + " because the name is already in use", at(use), "#0 {main}");
        return current.use(kind, target, alias);
    }

    /** Accept branches within a list and exits to an enclosing list. PHP's remaining
     * non-lexical entries (for instance a goto into a catch) need the legacy entry dispatcher. */
    private static void checkTransfers(List<Statement> body, Set<String> enclosing, int loops) {
        Set<String> visible = enclosing;
        for (Statement s : body) if (s instanceof Mark m) {
            if (visible == enclosing) visible = new HashSet<>(enclosing);
            visible.add(m.name());
        }
        for (Statement s : body) switch (s) {
            case Jump j -> {
                if (!visible.contains(j.name())) throw new UnsupportedIr("jump into protected region");
            }
            case LoopExit j -> {
                if (j.depth() < 1 || j.depth() > loops) throw new UnsupportedIr("invalid loop transfer");
            }
            case Branch b -> { checkTransfers(b.yes(),visible,loops); checkTransfers(b.no(),visible,loops); }
            case Loop l -> checkTransfers(l.body(),visible,loops + 1);
            case Each e -> checkTransfers(e.body(),visible,loops + 1);
            case TryCatch t -> { checkTransfers(t.body(),visible,loops); checkTransfers(t.handler(),visible,loops); }
            case Finally t -> { checkTransfers(t.body(),visible,loops); checkTransfers(t.cleanup(),Set.of(),0); }
            default -> {}
        }
    }

    private void classDecl(Ast decl) {
        Set<String> classAttributes = attributes(decl,Set.of("allowdynamicproperties"));
        check(decl.flags == 0 || decl.flags == 32, decl);
        if (classAttributes == null) throw unsupported(decl, attributesForm(decl));
        check(decl.get("extends") == null, decl, "extends");
        check(decl.get("implements") == null || extended, decl, "implements");
        String name = names.declared(name(decl));
        check(!Names.reservedClassName(AsciiCase.lower(name)), decl, "reserved name");
        List<PropertyDef> props = new ArrayList<>();
        List<Integer> methods = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        Set<String> tentative = new HashSet<>();
        for (Object item : decl.node("stmts").children()) {
            Ast member = node(item);
            if (member.is("AST_METHOD")) {
                String method = AsciiCase.lower(name(member));
                // B1 implements __get and __isset; the others need their own dispatch.
                check(seen.add(method), member, "duplicate");
                if (Set.of("__set", "__unset", "__call").contains(method)
                        || !extended && Set.of("__get", "__isset").contains(method)) throw unsupported(member, method);
                Set<String> methodAttributes = attributes(member,Set.of("returntypewillchange"));
                if (methodAttributes == null) throw unsupported(member, attributesForm(member));
                if (methodAttributes.contains("returntypewillchange")) tentative.add(method);
                methods.add(function(member, name));
            } else {
                // Constants (AST_CLASS_CONST_GROUP), trait uses (AST_USE_TRAIT) and enum cases report their own kind.
                check(member.is("AST_PROP_GROUP"), member);
                if (!Set.of(1,2,4,17,18,20).contains(member.flags)) throw unsupported(member,
                        (member.flags & ZEND_ACC_READONLY) != 0 ? "readonly" : (member.flags & ZEND_ACC_ABSTRACT) != 0 ? "abstract"
                                : (member.flags & ZEND_ACC_FINAL) != 0 ? "final" : "modifiers", "flags " + member.flags);
                check(member.get("attributes") == null, member, "attributes");
                for (Object element : member.node("props").children()) {
                    Ast prop = node(element);
                    check(prop.get("hooks") == null, prop, "hooks");
                    check(extended || prop.get("docComment") == null, prop, "doc comment");
                    check(props.stream().noneMatch(p -> p.name().equals(name(prop))), prop, "duplicate");
                    Ast declared = member.node("type");
                    boolean nullable = declared != null && declared.is("AST_NULLABLE_TYPE");
                    String type = typeName(nullable ? declared.node("type") : declared,false);
                    if (nullable) type = "?" + type;
                    if ("callable".equals(type) || "?callable".equals(type)) throw new PhpCompileFatal(
                            "Property " + name + "::$" + name(prop) + " cannot have type " + type, at(declared), "#0 {main}");
                    Object value = prop.get("default");
                    Expr initial = value instanceof Ast a && a.is("AST_ARRAY") ? literalArray(a,new int[1],"default value")
                            : scalar(value,"default value");
                    props.add(new PropertyDef(name(prop), member.flags & 7, (member.flags & 16) != 0, type,
                            initial, type == null || value != null));
                }
            }
        }
        List<String> interfaces = new ArrayList<>();
        if (decl.get("implements") != null) for (Object item : decl.node("implements").children()) {
            Ast type = node(item);
            String iface = AsciiCase.lower(className(type));
            java.util.Map<String,Integer> required = INTERFACE_METHODS.get(iface);
            if (required == null || interfaces.contains(iface)) throw unsupported(decl, "implements", className(type));
            // Accept only implementations PHP links without a diagnostic: every method present, untyped and
            // marked #[ReturnTypeWillChange] (the interfaces declare tentative return types).
            for (java.util.Map.Entry<String,Integer> entry : required.entrySet()) {
                IrFunction method = methods.stream().map(functions::get)
                        .filter(f -> f.name().equalsIgnoreCase(entry.getKey())).findFirst().orElse(null);
                if (!(method != null && method.visibility() == 1 && !method.isStatic() && method.returnType() == null
                        && tentative.contains(AsciiCase.lower(entry.getKey())) && method.params().size() == entry.getValue()
                        && method.params().stream().allMatch(p -> p.type() == null && !p.byRef() && !p.variadic()
                                && p.defaultValue() == null))) throw unsupported(decl, "implements signature", className(type) + "::" + entry.getKey());
            }
            interfaces.add(iface);
        }
        if (interfaces.contains("iterator")) interfaces.add("traversable");
        classes.add(new IrClass(classes.size(), name, at(decl), decl.endLine, List.copyOf(props), List.copyOf(methods),
                List.copyOf(interfaces), classAttributes.contains("allowdynamicproperties")));
    }


    /** The class being lowered is a trait: self and parent in its methods resolve in the using class at run time. */
    private boolean traitBody;
    /** The property whose default, attributes or hooks are being lowered (B1 level): __PROPERTY__ in a constant
     * expression there; null elsewhere. */
    private String currentProperty;
    /** The class being lowered is a readonly class (every declared property is implicitly readonly). */
    private boolean readonlyClassBody;
    /** While lowering a class's members (B1 level): its properties, which promoted constructor parameters join. */
    private List<PropertyDef> promotedProps;
    /** With promotedProps: the class's methods and signatures, which a promoted property's hooks join. */
    private List<Integer> promotedMethods;
    private List<MethodSignature> promotedSignatures;
    /** The declared parent of the class being lowered (null: none), for parent:: in its methods. */
    private String parentOfBody;

    private static String displayClassName(String name) {
        int nul = name.indexOf('\0');
        return nul >= 0 ? name.substring(0, nul) : name;
    }

    /** zend_assert_valid_class_name, on a declaration's unqualified name: a reserved name is a compile error, "_"
     * deprecated. */
    private void assertValidClassName(String unqualified, int kind, Ast decl) {
        String type = (kind & ZEND_ACC_ENUM) != 0 ? "an enum name" : (kind & ZEND_ACC_INTERFACE) != 0 ? "an interface name"
                : (kind & ZEND_ACC_TRAIT) != 0 ? "a trait name" : "a class name";
        if (Names.reservedClassName(AsciiCase.lower(unqualified)))
            throw new PhpCompileFatal("Cannot use \"" + unqualified + "\" as " + type + " as it is reserved", at(decl), "#0 {main}");
        if (unqualified.equals("_"))
            diagnostics.add(new Diagnostic("Deprecated", "Using \"_\" as " + type + " is deprecated since 8.4", at(decl)));
    }

    private static final Set<String> FORBIDDEN_ENUM_MAGIC = Set.of(
            "__construct", "__destruct", "__clone", "__get", "__set", "__isset", "__unset",
            "__sleep", "__wakeup", "__serialize", "__unserialize", "__tostring", "__set_state", "__debuginfo");

    /** B1 level: a class, interface, trait or enum with inheritance, constants, traits and abstract methods. */
    private void classDeclB1(Ast decl) { classDeclB1(decl, null); }
    /** anonymous: the generated name of an anonymous class (new class {...}), else null. */
    private void classDeclB1(Ast decl, String anonymous) {
        int kind = anonymous == null ? decl.flags : decl.flags & ~ZEND_ACC_ANON_CLASS;
        if (anonymous == null) assertValidClassName(name(decl), kind, decl);
        String name = anonymous != null ? anonymous : names.declared(name(decl));
        String display = displayClassName(name);
        boolean isInterface = (kind & ZEND_ACC_INTERFACE) != 0, isTrait = (kind & ZEND_ACC_TRAIT) != 0;
        boolean isEnum = (kind & ZEND_ACC_ENUM) != 0;
        boolean isReadonlyClass = (kind & ZEND_ACC_READONLY_CLASS) != 0;
        String parent = decl.get("extends") instanceof Ast ext && ext.is("AST_NAME") ? classReference(ext, "class name") : null;
        boolean outerTrait = traitBody;
        boolean outerReadonly = readonlyClassBody;
        List<PropertyDef> outerPromoted = promotedProps;
        List<Integer> outerPromotedMethods = promotedMethods;
        List<MethodSignature> outerPromotedSignatures = promotedSignatures;
        String outerParent = parentOfBody;
        String outerClassProperty = currentProperty;
        List<PropertyDef> props = new ArrayList<>();
        List<Integer> methods = new ArrayList<>();
        List<MethodSignature> signatures = new ArrayList<>();
        List<ClassConst> constants = new ArrayList<>();
        List<EnumCase> enumCases = new ArrayList<>();
        List<TraitUse> traits = new ArrayList<>();
        List<String> interfaces = new ArrayList<>();
        List<Attribute> classAttributes;
        String backingType = null;
        int flags;
        traitBody = isTrait;
        readonlyClassBody = isReadonlyClass;
        parentOfBody = parent;
        try {
            classAttributes = attributesB1(decl, TARGET_CLASS, 0, name, at(decl), kind, display);
            if ((kind & ZEND_ACC_ANON_CLASS) != 0)
                throw unsupported(decl, "anonymous");
            check((kind & ~(ZEND_ACC_INTERFACE | ZEND_ACC_TRAIT | ZEND_ACC_ENUM | ZEND_ACC_EXPLICIT_ABSTRACT_CLASS | ZEND_ACC_FINAL
                    | ZEND_ACC_READONLY_CLASS)) == 0, decl, "modifiers");
            flags = ((kind & ZEND_ACC_EXPLICIT_ABSTRACT_CLASS) != 0 ? IrClass.CLASS_ABSTRACT : 0)
                    | ((kind & ZEND_ACC_FINAL) != 0 || isEnum ? IrClass.CLASS_FINAL : 0)
                    | (isInterface ? IrClass.CLASS_INTERFACE : 0) | (isTrait ? IrClass.CLASS_TRAIT : 0)
                    | (isReadonlyClass ? IrClass.CLASS_READONLY : 0)
                    | (isEnum ? IrClass.CLASS_ENUM : 0);
            if (isEnum && decl.node("type") != null) {
                backingType = typeNameB1(decl.node("type"), false);
                if (!"int".equals(backingType) && !"string".equals(backingType)) {
                    throw new PhpCompileFatal("Enum backing type must be int or string, " + backingType + " given",
                            at(decl), "#0 {main}");
                }
            }
            if (decl.get("extends") != null && parent == null) parent = className(decl.node("extends"));
            parentOfBody = parent;
            if (decl.get("implements") != null) for (Object item : decl.node("implements").children()) {
                String ifaceName = classReference(node(item), "interface name");
                if (isEnum) {
                    String lo = AsciiCase.lower(ifaceName.startsWith("\\") ? ifaceName.substring(1) : ifaceName);
                    if (lo.equals("unitenum")) {
                        throw new PhpCompileFatal("Enum " + display + " cannot implement previously implemented interface UnitEnum",
                                at(decl), "#0 {main}");
                    }
                    if (lo.equals("backedenum")) {
                        if (backingType == null) {
                            throw new PhpCompileFatal("Non-backed enum " + display + " cannot implement interface BackedEnum",
                                    at(decl), "#0 {main}");
                        }
                        throw new PhpCompileFatal("Enum " + display + " cannot implement previously implemented interface BackedEnum",
                                at(decl), "#0 {main}");
                    }
                }
                interfaces.add(ifaceName);
            }
            Set<String> seen = new HashSet<>();
            Set<String> seenConsts = new HashSet<>();
            promotedProps = props;
            promotedMethods = methods;
            currentProperty = null;
            promotedSignatures = signatures;
            for (Object item : decl.node("stmts").children()) {
                Ast member = node(item);
                switch (member.kind) {
                    case "AST_METHOD" -> {
                        String method = AsciiCase.lower(name(member));
                        if (isEnum && (member.flags & ZEND_ACC_ABSTRACT) != 0)
                            throw new PhpCompileFatal("Enum method " + display + "::" + name(member) + "() must not be abstract",
                                    at(member), "#0 {main}");
                        if (isEnum && FORBIDDEN_ENUM_MAGIC.contains(method))
                            throw new PhpCompileFatal("Enum " + display + " cannot include magic method " + name(member),
                                    at(decl), "#0 {main}");
                        if (isEnum && (method.equals("cases") || backingType != null && (method.equals("from") || method.equals("tryfrom"))))
                            throw new PhpCompileFatal("Cannot redeclare " + display + "::" + name(member) + "()",
                                    at(member), "#0 {main}");
                        if (!seen.add(method)) throw new PhpCompileFatal("Cannot redeclare " + name + "::" + name(member) + "()",
                                at(member), "#0 {main}");
                        boolean returnsByRef = (member.flags & ZEND_ACC_RETURN_REFERENCE) != 0;
                        int mflags = member.flags & ~(ZEND_ACC_GENERATOR | ZEND_ACC_RETURN_REFERENCE);
                        check((mflags & ~(7 | 16 | 32 | 64)) == 0 && Integer.bitCount(mflags & 7) == 1, member, modifiers(mflags));
                        List<Attribute> methodAttributes = attributesB1(member, TARGET_METHOD, 0, name, at(member), 0, null);
                        boolean bodiless = member.get("stmts") == null;
                        check(!(isInterface && !bodiless), member, "interface method body");
                        check(bodiless == ((mflags & 64) != 0 || isInterface), member, "abstract body");
                        if (isInterface) mflags |= 64;
                        int sigFlags = mflags | (Attribute.any(methodAttributes, "returntypewillchange") ? MethodSignature.TENTATIVE_OK : 0)
                                | (Attribute.any(methodAttributes, "override") ? MethodSignature.OVERRIDE : 0)
                                | (returnsByRef ? MethodSignature.RETURNS_BY_REF : 0);
                        if (bodiless) {
                            signatures.add(signature(member, name, sigFlags, methodAttributes));
                        } else {
                            int id = function(member, name, null, methodAttributes);
                            IrFunction fn = functions.get(id);
                            methods.add(id);
                            signatures.add(new MethodSignature(fn.name(), sigFlags, fn.params(), fn.returnType() == null
                                    ? declaredType(member.node("returnType")) : fn.returnType(), fn.at(), methodAttributes));
                        }
                    }
                    case "AST_PROP_GROUP" -> {
                        if (isEnum) throw new PhpCompileFatal("Enum " + display + " cannot include properties", at(member), "#0 {main}");
                        int pflags = member.flags;
                        int setVisibility = (pflags >>> 10) & 7;
                        // no get visibility (static $x, protected(set) $x, readonly $x) is public, as zend_compile_prop_decl
                        if ((pflags & ~(7 | 16 | ZEND_ACC_READONLY | ZEND_ACC_FINAL | ZEND_ACC_ABSTRACT | (7 << 10))) != 0
                                || Integer.bitCount(pflags & 7) > 1 || Integer.bitCount(setVisibility) > 1)
                            throw unsupported(member, "modifiers", "flags " + pflags);
                        // zend_compile_prop_decl's group checks, in its order
                        if ((pflags & ZEND_ACC_FINAL) != 0 && (pflags & 4) != 0)
                            throw new PhpCompileFatal("Property cannot be both final and private", at(member), "#0 {main}");
                        if ((pflags & ZEND_ACC_ABSTRACT) != 0 && (pflags & ZEND_ACC_FINAL) != 0)
                            throw new PhpCompileFatal("Cannot use the abstract modifier on a final property", at(member), "#0 {main}");
                        if (isInterface) {
                            if ((pflags & ZEND_ACC_FINAL) != 0)
                                throw new PhpCompileFatal("Property in interface cannot be final", at(member), "#0 {main}");
                            if ((pflags & 6) != 0) throw new PhpCompileFatal("Property in interface cannot be protected or private",
                                    at(member), "#0 {main}");
                            if (setVisibility > 1) throw new PhpCompileFatal("Property in interface cannot have an asymmetric set visibility",
                                    at(member), "#0 {main}");
                            if ((pflags & ZEND_ACC_ABSTRACT) != 0) throw new PhpCompileFatal("Property in interface cannot be "
                                    + "explicitly abstract. All interface members are implicitly abstract", at(member), "#0 {main}");
                            pflags |= ZEND_ACC_ABSTRACT;
                        }
                        int propVisibility = (pflags & 7) == 0 ? 1 : pflags & 7;
                        boolean propStatic = (pflags & 16) != 0;
                        boolean propReadonly = (pflags & ZEND_ACC_READONLY) != 0 || isReadonlyClass;
                        Ast declared = member.node("type");
                        String type = declared == null ? null : typeNameB1(declared, false);
                        if (forbiddenPropertyType(type))
                            throw new PhpCompileFatal("Property " + display + "::$" + name(node(member.node("props").child(0)))
                                    + " cannot have type " + type, at(declared), "#0 {main}");
                        for (Object element : member.node("props").children()) {
                            Ast prop = node(element);
                            String propName = name(prop);
                            if (prop.get("hooks") == null) {
                                if (isInterface) throw new PhpCompileFatal("Interfaces may only include hooked properties",
                                        at(prop), "#0 {main}");
                                if ((pflags & ZEND_ACC_ABSTRACT) != 0) throw new PhpCompileFatal(
                                        "Only hooked properties may be declared abstract", at(prop), "#0 {main}");
                            }
                            String outerProperty = currentProperty;
                            currentProperty = propName;
                            PropertyAccess access;
                            try {
                                access = propertyAccess(prop, declared, name, display, pflags, setVisibility, isInterface,
                                        propReadonly, methods, signatures);
                            } finally {
                                currentProperty = outerProperty;
                            }
                            if (props.stream().anyMatch(p -> p.name().equals(propName)))
                                throw new PhpCompileFatal("Cannot redeclare " + display + "::$" + propName, at(prop), "#0 {main}");
                            Object value = prop.get("default");
                            if (propReadonly) {
                                // zend_compile_prop_decl's readonly checks (order: type, default, static)
                                if (declared == null) throw new PhpCompileFatal(
                                        "Readonly property " + display + "::$" + propName + " must have type", at(prop), "#0 {main}");
                                if (value != null) throw new PhpCompileFatal(
                                        "Readonly property " + display + "::$" + propName + " cannot have default value", at(prop), "#0 {main}");
                                if (propStatic) throw new PhpCompileFatal(
                                        "Static property " + display + "::$" + propName + " cannot be readonly", at(prop), "#0 {main}");
                            }
                            // asymmetric visibility (public private(set), ...): a typed property whose set visibility
                            // is not wider than its get visibility (ZEND_ACC_PPP_SET_MASK's checks, in that order)
                            if (setVisibility != 0 && declared == null) throw new PhpCompileFatal("Property with asymmetric visibility "
                                    + display + "::$" + propName + " must have type", at(prop), "#0 {main}");
                            if (setVisibility != 0 && propVisibility > setVisibility) throw new PhpCompileFatal("Visibility of property "
                                    + display + "::$" + propName + " must not be weaker than set visibility", at(prop), "#0 {main}");
                            Expr initial;
                            List<Attribute> propAttributes;
                            {
                                initial = value == null ? new Literal(null) : constExpr(value, name);
                                // zend_compile_prop_decl compiles each property's own copy of the group's attributes
                                propAttributes = attributesB1(member, TARGET_PROPERTY, 0, name, at(prop), 0, null);
                            }
                            boolean hooked = access != null && (access.get() || access.set() || access.virtual()
                                    || access.is(PropertyAccess.ABSTRACT_GET | PropertyAccess.ABSTRACT_SET));
                            if (hooked && parent == null) verifyHookedProperty(display, propName, access, value != null, at(prop));
                            // a hooked property has no implicit null default: one that stays backed gets it once its class
                            // is linked (zend_verify_hooked_property)
                            boolean initialized = hooked ? value != null || parent == null && !access.virtual() && type == null
                                    : type == null || value != null;
                            props.add(new PropertyDef(propName, propVisibility, propStatic, type,
                                    initial, initialized, propAttributes, at(prop), propReadonly, access));
                        }
                    }
                    case "AST_CLASS_CONST_GROUP" -> {
                        int cflags = member.flags;
                        check((cflags & ~(7 | 32)) == 0, member, "modifiers");
                        String constType = declaredType(member.node("type"));
                        int visibility = (cflags & 7) == 0 ? 1 : cflags & 7;
                        if (visibility == 4 && (cflags & 32) != 0) throw new PhpCompileFatal("Private constant " + name + "::"
                                + name(node(member.node("const").child(0))) + " cannot be final as it is not visible to other classes",
                                at(member), "#0 {main}");
                        for (Object element : member.node("const").children()) {
                            Ast c = node(element);
                            String constName = name(c);
                            if (constName.equalsIgnoreCase("class")) throw new PhpCompileFatal(
                                    "A class constant must not be called 'class'; it is reserved for class name fetching", at(c), "#0 {main}");
                            if (!seenConsts.add(constName))
                                throw new PhpCompileFatal("Cannot redefine class constant " + name + "::" + constName, at(c), "#0 {main}");
                            Expr constValue = constExpr(c.get("value"), name);
                            List<Attribute> constAttributes = attributesB1(member, TARGET_CLASS_CONST, 0, name, at(c), 0, null);
                            constants.add(new ClassConst(constName, visibility, (cflags & 32) != 0, constValue, at(c), constAttributes, constType));
                        }
                    }
                    case "AST_ENUM_CASE" -> {
                        if (!isEnum) throw new PhpCompileFatal("Case can only be used in enums", at(member), "#0 {main}");
                        String caseName = name(member);
                        if (caseName.equalsIgnoreCase("class")) throw new PhpCompileFatal(
                                "A class constant must not be called 'class'; it is reserved for class name fetching", at(member), "#0 {main}");
                        if (!seenConsts.add(caseName))
                            throw new PhpCompileFatal("Cannot redefine class constant " + display + "::" + caseName, at(member), "#0 {main}");
                        Object exprVal = member.get("expr");
                        if (backingType == null && exprVal != null)
                            throw new PhpCompileFatal("Case " + caseName + " of non-backed enum " + display + " must not have a value",
                                    at(member), "#0 {main}");
                        if (backingType != null && exprVal == null)
                            throw new PhpCompileFatal("Case " + caseName + " of backed enum " + display + " must have a value",
                                    at(member), "#0 {main}");
                        Expr caseValue = exprVal == null ? null : constExpr(exprVal, name, false);
                        List<Attribute> caseAttributes = attributesB1(member, TARGET_CLASS_CONST, 0, name, at(member), 0, null);
                        enumCases.add(new EnumCase(caseName, caseValue, at(member), caseAttributes));
                    }
                    case "AST_USE_TRAIT" -> {
                        check(!isInterface, member, "interface trait use");
                        List<String> used = new ArrayList<>();
                        for (Object t : member.node("traits").children()) used.add(classReference(node(t), "trait name"));
                        List<TraitRule> rules = new ArrayList<>();
                        Ast adaptations = member.node("adaptations");
                        if (adaptations != null) for (Object a : adaptations.children()) {
                            Ast rule = node(a);
                            Ast ref = rule.node("method");
                            String trait = ref.get("class") == null ? null : classReference(ref.node("class"), "trait name");
                            check(ref.get("method") instanceof String, ref, "method");
                            String method = (String) ref.get("method");
                            if (rule.is("AST_TRAIT_PRECEDENCE")) {
                                List<String> instead = new ArrayList<>();
                                for (Object t : rule.node("insteadof").children()) instead.add(classReference(node(t), "trait name"));
                                rules.add(new TraitRule(trait, method, List.copyOf(instead), null, 0));
                            } else {
                                check(rule.is("AST_TRAIT_ALIAS"), rule);
                                rules.add(new TraitRule(trait, method, List.of(), (String) rule.get("alias"), rule.flags & 7));
                            }
                        }
                        traits.add(new TraitUse(List.copyOf(used), List.copyOf(rules)));
                    }
                    default -> throw unsupported(member);
                }
            }
        } finally {
            traitBody = outerTrait;
            readonlyClassBody = outerReadonly;
            promotedProps = outerPromoted;
            promotedMethods = outerPromotedMethods;
            promotedSignatures = outerPromotedSignatures;
            parentOfBody = outerParent;
            currentProperty = outerClassProperty;
        }
        // zend_compile_class_decl links a class with no parent, interfaces (__toString adds Stringable) or traits as
        // it compiles it, nested or not: zend_inheritance_check_override's error is then a compile error
        if (parent == null && interfaces.isEmpty() && traits.isEmpty() && !isTrait && !isEnum
                && signatures.stream().noneMatch(s -> s.name().equalsIgnoreCase("__tostring"))) {
            for (MethodSignature s : signatures) if ((s.flags() & MethodSignature.OVERRIDE) != 0) throw new PhpCompileFatal(
                    display + "::" + s.name() + "() has #[\\Override] attribute, but no matching parent method exists", s.at(), "#0 {main}");
            for (PropertyDef p : props) if (Attribute.any(p.attributes(), "override")) throw new PhpCompileFatal(
                    display + "::$" + p.name() + " has #[\\Override] attribute, but no matching parent property exists", at(decl), "#0 {main}");
        }
        classes.add(new IrClass(classes.size(), name, at(decl), decl.endLine, List.copyOf(props), List.copyOf(methods),
                List.copyOf(interfaces), Attribute.any(classAttributes, "allowdynamicproperties"), parent, flags,
                List.copyOf(constants), List.copyOf(traits), List.copyOf(signatures), classAttributes,
                backingType, List.copyOf(enumCases)));
    }

    /**
     * zend_compile_property_hooks at the B1 level: a property's hooks become methods named $prop::get and $prop::set
     * (an abstract one, of an interface or an abstract property, a bodiless signature), after PHP's checks in its
     * order. pflags: the property's ZEND_ACC_* flags (an interface's with abstract added); owner and display: the
     * class's name and its displayed name. Null for a property without hooks, set visibility or final modifier.
     */
    private PropertyAccess propertyAccess(Ast prop, Ast type, String owner, String display, int pflags, int setVisibility,
                                          boolean isInterface, boolean readonly,
                                          List<Integer> methods, List<MethodSignature> signatures) {
        Ast hooks = prop.node("hooks");
        boolean propAbstract = (pflags & ZEND_ACC_ABSTRACT) != 0;
        int flags = ((pflags & ZEND_ACC_FINAL) != 0 ? PropertyAccess.FINAL : 0) | (propAbstract ? PropertyAccess.ABSTRACT : 0);
        if (hooks == null) return setVisibility == 0 && flags == 0 ? null : new PropertyAccess(setVisibility, false, false, false, flags);
        if (readonly) throw new PhpCompileFatal("Hooked properties cannot be readonly", at(prop), "#0 {main}");
        if (hooks.children().isEmpty()) throw new PhpCompileFatal("Property hook list must not be empty", at(prop), "#0 {main}");
        boolean get = false, set = false, concreteGet = false, concreteSet = false;
        String property = name(prop);
        // zend_property_is_virtual: an interface's are; otherwise virtual unless a hook body uses the backing value
        boolean virtual = true;
        if (!isInterface) for (Object child : hooks.children()) {
            Ast hook = node(child);
            Ast body = hook.node("stmts");
            if (body == null) continue;
            boolean shortSet = AsciiCase.lower(name(hook)).equals("set") && body.is("AST_PROPERTY_HOOK_SHORT_BODY");
            if (shortSet || usesBacking(body, property)) virtual = false;
        }
        // non-private hooks are public (zend_compile_property_hooks)
        int hookVisibility = (pflags & 7) == 4 ? 4 : 1;
        for (Object child : hooks.children()) {
            Ast hook = node(child);
            IrSourceSpan hookAt = at(hook);
            if ((pflags & 16) != 0) throw new PhpCompileFatal("Cannot declare hooks for static property", hookAt, "#0 {main}");
            boolean hookFinal = (hook.flags & ZEND_ACC_FINAL) != 0;
            if (hookFinal && hookVisibility == 4)
                throw new PhpCompileFatal("Property hook cannot be both final and private", hookAt, "#0 {main}");
            Ast params = hook.node("params"), body = hook.node("stmts");
            boolean hookAbstract = isInterface || propAbstract && body == null;
            if (hookAbstract) {
                if (body != null) throw new PhpCompileFatal("Abstract property hook cannot have body", hookAt, "#0 {main}");
                if (hookVisibility == 4)
                    throw new PhpCompileFatal("Property hook cannot be both abstract and private", hookAt, "#0 {main}");
                if (hookFinal) throw new PhpCompileFatal("Property hook cannot be both abstract and final", hookAt, "#0 {main}");
            } else if (body == null) {
                throw new PhpCompileFatal("Non-abstract property hook must have a body", hookAt, "#0 {main}");
            }
            String kind = AsciiCase.lower(name(hook));
            boolean getter = kind.equals("get");
            if (!getter && !kind.equals("set")) throw new PhpCompileFatal("Unknown hook \"" + name(hook) + "\" for property "
                    + display + "::$" + property + ", expected \"get\" or \"set\"", hookAt, "#0 {main}");
            if (getter && params != null) throw new PhpCompileFatal("get hook of property " + display + "::$" + property
                    + " must not have a parameter list", hookAt, "#0 {main}");
            if (!getter && params != null) {
                if (params.size() != 1) throw new PhpCompileFatal(name(hook) + " hook of property " + display + "::$" + property
                        + " must accept exactly one parameters", hookAt, "#0 {main}");
                Ast value = node(params.child(0));
                String prefix = "Parameter $" + name(value) + " of " + name(hook) + " hook " + display + "::$" + property;
                if ((value.flags & 8) != 0) throw new PhpCompileFatal(prefix + " must not be pass-by-reference", hookAt, "#0 {main}");
                if ((value.flags & 16) != 0) throw new PhpCompileFatal(prefix + " must not be variadic", hookAt, "#0 {main}");
                if (value.get("default") != null)
                    throw new PhpCompileFatal(prefix + " must not have a default value", hookAt, "#0 {main}");
                // the parameter's type must be contravariant (a supertype) of the property type; untyped (= mixed)
                // is always contravariant; full contravariance is checked at link time

            }
            if (getter && get || !getter && set)
                throw new PhpCompileFatal("Cannot redeclare property hook \"" + kind + "\"", hookAt, "#0 {main}");
            if (getter) get = true; else set = true;
            if (hookAbstract) flags |= getter ? PropertyAccess.ABSTRACT_GET : PropertyAccess.ABSTRACT_SET;
            if (hookFinal) flags |= getter ? PropertyAccess.FINAL_GET : PropertyAccess.FINAL_SET;
            if (params == null) {
                java.util.Map<String, Object> param = new java.util.LinkedHashMap<>();
                param.put("name", "value");
                param.put("type", type);
                params = new Ast("AST_PARAM_LIST", 0, hook.line, hook.line,
                        getter ? List.of() : List.of(new Ast("AST_PARAM", 0, hook.line, hook.line, null, param)), null);
            }
            if (body != null && body.is("AST_PROPERTY_HOOK_SHORT_BODY")) {
                Object value = body.get("expr");
                Ast statement;
                if (getter) statement = new Ast("AST_RETURN", 0, hook.line, hook.line, null, java.util.Map.of("expr", value));
                else {
                    Ast self = new Ast("AST_VAR", 0, hook.line, hook.line, null, java.util.Map.of("name", "this"));
                    Ast target = new Ast("AST_PROP", 0, hook.line, hook.line, null, java.util.Map.of("expr", self, "prop", property));
                    statement = new Ast("AST_ASSIGN", 0, hook.line, hook.line, null, java.util.Map.of("var", target, "expr", value));
                }
                body = new Ast("AST_STMT_LIST", 0, hook.line, hook.line, List.of(statement), null);
            }
            String method = "$" + property + "::" + kind;
            java.util.Map<String, Object> fields = new java.util.LinkedHashMap<>();
            fields.put("name", method);
            fields.put("params", params);
            if (body != null) fields.put("stmts", body);
            fields.put("returnType", getter ? type : null);
            boolean byRef = getter && (hook.flags & ZEND_ACC_RETURN_REFERENCE) != 0;
            int methodFlags = hookVisibility | (hookFinal ? ZEND_ACC_FINAL : 0);
            Ast decl = new Ast("AST_METHOD", methodFlags | (byRef ? ZEND_ACC_RETURN_REFERENCE : 0), hook.line, hook.endLine,
                    null, fields);
            // the hook's own attributes target a method (zend_compile_func_decl for the hook)
            List<Attribute> hookAttributes = hook.node("attributes") == null ? List.of()
                    : attributesB1(hook, TARGET_METHOD, 0, owner, at(hook), 0, null);
            int override = Attribute.any(hookAttributes, "override") ? MethodSignature.OVERRIDE : 0;
            if (hookAbstract) {
                signatures.add(signature(decl, owner, methodFlags | ZEND_ACC_ABSTRACT | override
                        | (byRef ? MethodSignature.RETURNS_BY_REF : 0), hookAttributes));
                continue;
            }
            if (getter) concreteGet = true; else concreteSet = true;
            int id = function(decl, owner, null, hookAttributes);
            methods.add(id);
            IrFunction fn = functions.get(id);
            signatures.add(new MethodSignature(method, methodFlags | override | (byRef ? MethodSignature.RETURNS_BY_REF : 0),
                    fn.params(), fn.returnType(), fn.at(), hookAttributes));
        }
        return new PropertyAccess(setVisibility, concreteGet, concreteSet, virtual, flags);
    }

    /** zend_verify_hooked_property's checks of a property whose virtual-ness its class's parent cannot change any more
     * (a class without a parent: when it is compiled; else when it is linked). */
    public static String hookedPropertyError(String display, String property, PropertyAccess access, boolean hasDefault) {
        if (access.virtual() && hasDefault)
            return "Cannot specify default value for virtual hooked property " + display + "::$" + property;
        if (access.is(PropertyAccess.ABSTRACT) && !access.is(PropertyAccess.ABSTRACT_GET | PropertyAccess.ABSTRACT_SET))
            return "Abstract property " + display + "::$" + property + " must specify at least one abstract hook";
        boolean hasGet = access.get() || access.is(PropertyAccess.ABSTRACT_GET);
        boolean hasSet = access.set() || access.is(PropertyAccess.ABSTRACT_SET);
        if (access.virtual() && access.setVisibility() != 0 && (!hasGet || !hasSet))
            return (hasGet ? "get-only" : "set-only") + " virtual property " + display + "::$" + property
                    + " must not specify asymmetric visibility";
        return null;
    }
    private void verifyHookedProperty(String display, String property, PropertyAccess access, boolean hasDefault,
                                      IrSourceSpan where) {
        String error = hookedPropertyError(display, property, access, hasDefault);
        if (error != null) throw new PhpCompileFatal(error, where, "#0 {main}");
    }

    private static boolean usesBacking(Object raw, String property) {
        if (!(raw instanceof Ast node)) return false;
        if (node.is("AST_PROP") && property.equals(node.get("prop")) && node.get("expr") instanceof Ast self
                && self.is("AST_VAR") && "this".equals(self.get("name"))) return true;
        if (node.is("AST_CLOSURE") || node.is("AST_ARROW_FUNC") || node.is("AST_CLASS")) return false;
        for (Object child : node.children()) if (usesBacking(child, property)) return true;
        for (Object child : node.namedValues()) if (usesBacking(child, property)) return true;
        return false;
    }

    // ---------------------------------------------------------------- attributes (B1 level)

    /** zend_attribute's targets (Attribute::TARGET_*), in zend_get_attribute_target_names' order. */
    static final int TARGET_CLASS = 1, TARGET_FUNCTION = 2, TARGET_METHOD = 4, TARGET_PROPERTY = 8,
            TARGET_CLASS_CONST = 16, TARGET_PARAMETER = 32, TARGET_CONST = 64;
    private static final String[] TARGET_NAMES = {"class", "function", "method", "property", "class constant",
            "parameter", "constant"};
    /** PHP 8.5's internal attributes that zend_compile_attributes validates, by folded name: their targets. None is
     * repeatable; #[\Attribute], #[\AllowDynamicProperties], #[\Deprecated] (a class only when it is a trait) and
     * #[\NoDiscard] (not on a property hook) have validators. #[\Deprecated] (a deprecation at each call,
     * class-constant, enum-case or constant fetch and trait use) and #[\NoDiscard] (a warning when a direct or
     * dynamic call discards the result) are implemented: B1RequestContext.attributedCall, B1ClassRuntime.constant,
     * B1ClassDecl's trait binding and the "#deprecated" registration a const declaration lowers to. */
    private static final java.util.Map<String,Integer> INTERNAL_ATTRIBUTES = java.util.Map.of(
            "attribute", TARGET_CLASS,
            "returntypewillchange", TARGET_METHOD,
            "allowdynamicproperties", TARGET_CLASS,
            "sensitiveparameter", TARGET_PARAMETER,
            "override", TARGET_METHOD | TARGET_PROPERTY,
            "deprecated", TARGET_CLASS | TARGET_FUNCTION | TARGET_METHOD | TARGET_CLASS_CONST | TARGET_CONST,
            "nodiscard", TARGET_FUNCTION | TARGET_METHOD,
            "delayedtargetvalidation", TARGET_CLASS | TARGET_FUNCTION | TARGET_METHOD | TARGET_PROPERTY
                    | TARGET_CLASS_CONST | TARGET_PARAMETER | TARGET_CONST);
    /** The targets (Attribute::TARGET_*) of the internal attribute class of this folded name, else 0. */
    public static int internalAttributeTargets(String folded) {
        return INTERNAL_ATTRIBUTES.getOrDefault(folded, 0);
    }
    /** The php-ast kinds zend_is_allowed_in_const_expr accepts (and the names and lists inside them). */
    private static final Set<String> CONSTANT_KINDS = Set.of("AST_BINARY_OP", "AST_GREATER", "AST_GREATER_EQUAL",
            "AST_AND", "AST_OR", "AST_UNARY_OP", "AST_UNARY_PLUS", "AST_UNARY_MINUS", "AST_CONDITIONAL", "AST_DIM",
            "AST_ARRAY", "AST_ARRAY_ELEM", "AST_UNPACK", "AST_CONST", "AST_CLASS_CONST", "AST_CLASS_NAME",
            "AST_MAGIC_CONST", "AST_COALESCE", "AST_NEW", "AST_ARG_LIST", "AST_NAMED_ARG", "AST_PROP",
            "AST_NULLSAFE_PROP", "AST_NAME");
    /** Kinds that are never constant expressions: PHP's "Constant expression contains invalid operations". */
    private static final Set<String> NOT_CONSTANT_KINDS = Set.of("AST_VAR", "AST_ASSIGN", "AST_ASSIGN_OP",
            "AST_ASSIGN_REF", "AST_PRE_INC", "AST_PRE_DEC", "AST_POST_INC", "AST_POST_DEC", "AST_METHOD_CALL",
            "AST_NULLSAFE_METHOD_CALL", "AST_STATIC_PROP", "AST_ISSET", "AST_EMPTY", "AST_PRINT", "AST_SHELL_EXEC",
            "AST_INCLUDE_OR_EVAL", "AST_INSTANCEOF", "AST_EXIT", "AST_MATCH", "AST_THROW", "AST_ENCAPS_LIST",
            "AST_CLONE", "AST_ARROW_FUNC", "AST_YIELD", "AST_YIELD_FROM");

    private static String targetNames(int targets) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < TARGET_NAMES.length; i++) if ((targets & (1 << i)) != 0) {
            if (!out.isEmpty()) out.append(", ");
            out.append(TARGET_NAMES[i]);
        }
        return out.toString();
    }

    /**
     * zend_compile_attributes at the B1 level: a declaration's attributes in order, names resolved and arguments
     * unevaluated, after PHP's compile-time checks (argument lists, then each internal attribute's target,
     * repetition and validator). promoted: the other target a promoted constructor parameter's attributes may have;
     * owner: the class self:: names in the arguments; kind and scope: a class declaration's ZEND_ACC_* flags and
     * name, which the validators report (scope null for other targets). at: where PHP reports the errors.
     */
    private List<Attribute> attributesB1(Ast decl, int target, int promoted, String owner, IrSourceSpan at,
                                         int kind, String scope) {
        Ast list = decl.node("attributes");
        if (list == null) return List.of();
        List<Attribute> out = new ArrayList<>();
        for (Object group : list.children()) for (Object item : node(group).children()) {
            Ast attribute = node(item);
            Ast cls = attribute.node("class");
            check(cls != null && cls.is("AST_NAME"), attribute, "attribute name");
            String written = name(cls);
            String writtenFolded = AsciiCase.lower(written);
            String resolved;
            if (cls.flags == 1 && (writtenFolded.equals("self") || writtenFolded.equals("parent") || writtenFolded.equals("static"))) {
                resolved = written;
            } else {
                resolved = names.className(written, cls.flags);
                if (resolved.startsWith("\\")) resolved = resolved.substring(1);
            }
            out.add(new Attribute(resolved, attributeArgs(attribute.node("args"), owner, at), at));
        }
        // the secondary loop (zend_compile_attributes): internal attributes only; #[\DelayedTargetValidation] turns
        // a wrong target into ReflectionAttribute::newInstance()'s error (without the validator) and a validator's
        // error into the attribute's validationError
        boolean delayed = Attribute.any(out, "delayedtargetvalidation");
        for (int i = 0; i < out.size(); i++) {
            Attribute a = out.get(i);
            String folded = AsciiCase.lower(a.name());
            Integer targets = INTERNAL_ATTRIBUTES.get(folded);
            if (targets == null) continue;
            boolean targeted = (targets & (target | promoted)) != 0;
            if (!targeted && !delayed) throw new PhpCompileFatal("Attribute \"" + a.name()
                    + "\" cannot target " + targetNames(target) + " (allowed targets: " + targetNames(targets) + ")", at, "#0 {main}");
            for (int j = 0; j < out.size(); j++) if (j != i && out.get(j).is(folded))
                throw new PhpCompileFatal("Attribute \"" + a.name() + "\" must not be repeated", at, "#0 {main}");
            String error = targeted ? validatorError(folded, target, kind, scope) : null;
            if (error == null) continue;
            if (!delayed) throw new PhpCompileFatal(error, at, "#0 {main}");
            out.set(i, new Attribute(a.name(), a.args(), a.at(), error));
        }
        return List.copyOf(out);
    }

    /** An internal attribute's validator (zend_attribute_validator) on its target: its error, else null. scope: the
     * class's display name when the target is a class. */
    private String validatorError(String folded, int target, int kind, String scope) {
        if (folded.equals("nodiscard")) {
            // a property hook's own attributes lower while its property is current (closures target functions)
            return target == TARGET_METHOD && currentProperty != null ? "#[\\NoDiscard] is not supported for property hooks" : null;
        }
        if (scope == null) return null;
        String applied = (kind & ZEND_ACC_TRAIT) != 0 ? "trait" : (kind & ZEND_ACC_INTERFACE) != 0 ? "interface" : null;
        switch (folded) {
            case "allowdynamicproperties" -> {
                if (applied == null && (kind & ZEND_ACC_READONLY_CLASS) != 0) applied = "readonly class";
                if (applied == null && (kind & ZEND_ACC_ENUM) != 0) applied = "enum";
                return applied == null ? null : "Cannot apply #[\\AllowDynamicProperties] to " + applied + " " + scope;
            }
            case "attribute" -> {
                if (applied == null && (kind & ZEND_ACC_ENUM) != 0) applied = "enum";
                if (applied == null && (kind & ZEND_ACC_EXPLICIT_ABSTRACT_CLASS) != 0) applied = "abstract class";
                return applied == null ? null : "Cannot apply #[\\Attribute] to " + applied + " " + scope;
            }
            case "deprecated" -> {
                // zend_get_object_type_case: only a trait may be deprecated
                if ((kind & ZEND_ACC_TRAIT) != 0) return null;
                String type = applied != null ? applied : (kind & ZEND_ACC_ENUM) != 0 ? "enum" : "class";
                return "Cannot apply #[\\Deprecated] to " + type + " " + scope;
            }
            default -> { return null; }
        }
    }

    /** An attribute's arguments: zend_compile_attributes' argument checks, each value a constant expression. */
    private List<AttributeArg> attributeArgs(Ast args, String owner, IrSourceSpan at) {
        if (args == null) return List.of();
        List<AttributeArg> out = new ArrayList<>();
        Set<String> named = new HashSet<>();
        for (Object item : args.children()) {
            String argName = null;
            Object value = item;
            if (item instanceof Ast arg && arg.is("AST_UNPACK"))
                throw new PhpCompileFatal("Cannot use unpacking in attribute argument list", at, "#0 {main}");
            if (item instanceof Ast arg && arg.is("AST_NAMED_ARG")) {
                argName = name(arg);
                value = arg.get("expr");
                if (!named.add(argName)) throw new PhpCompileFatal("Duplicate named parameter $" + argName, at, "#0 {main}");
            } else if (!named.isEmpty())
                throw new PhpCompileFatal("Cannot use positional argument after named argument", at, "#0 {main}");
            Object checked = checkConstantArgument(value, at);
            try {
                out.add(new AttributeArg(argName, constExpr(checked, owner, true), null));
            } catch (UnsupportedIr declined) {
                // evaluated lazily (ReflectionAttribute): a form B1 does not lower yet declines only that evaluation
                out.add(new AttributeArg(argName, null, declined.category()));
            }
        }
        return List.copyOf(out);
    }

    private static final Object NOT_FOLDED = new Object();
    private static final Object FOLDED_NULL = new Object();
    private record FoldedArray(java.util.LinkedHashMap<Object, Object> entries) {}

    private static boolean isUnqualifiedStatic(Ast cls) {
        return cls != null && cls.is("AST_NAME") && cls.flags == 1 && AsciiCase.lower(name(cls)).equals("static");
    }

    private static boolean phpTruth(Object v) {
        if (v == FOLDED_NULL) return false;
        if (v instanceof FoldedArray fa) return !fa.entries().isEmpty();
        if (v instanceof Boolean b) return b;
        if (v instanceof Long l) return l != 0L;
        if (v instanceof Double d) return d != 0.0;
        if (v instanceof String s) return !s.isEmpty() && !s.equals("0");
        if (v instanceof byte[] b) return b.length != 0 && !(b.length == 1 && b[0] == '0');
        return true;
    }

    private static Object arrayKey(Object k) {
        if (k instanceof Long) return k;
        if (k instanceof Boolean b) return b ? 1L : 0L;
        if (k == FOLDED_NULL) return "";
        if (k instanceof Double d) {
            double v = d.doubleValue();
            if (!Double.isFinite(v) || v < -0x1p63 || v >= 0x1p63 || Math.rint(v) != v) return NOT_FOLDED;
            return Long.valueOf((long) v);
        }
        if (k instanceof String s) {
            if (s.equals("0")) return 0L;
            if (!s.isEmpty() && (s.charAt(0) == '-' && s.length() > 1 && s.charAt(1) >= '1' && s.charAt(1) <= '9'
                    || s.charAt(0) >= '1' && s.charAt(0) <= '9')) {
                try {
                    long parsed = Long.parseLong(s);
                    if (Long.toString(parsed).equals(s)) return parsed;
                } catch (NumberFormatException ignored) {}
            }
            return s;
        }
        return NOT_FOLDED;
    }

    private static boolean phpIdentical(Object a, Object b) {
        if (a == b) return !(a instanceof Double d && Double.isNaN(d));
        if (a instanceof Double da && b instanceof Double db) return da.doubleValue() == db.doubleValue();
        if (a instanceof byte[] ba && b instanceof byte[] bb) return java.util.Arrays.equals(ba, bb);
        if (a instanceof FoldedArray fa && b instanceof FoldedArray fb) {
            if (fa.entries().size() != fb.entries().size()) return false;
            java.util.Iterator<java.util.Map.Entry<Object, Object>> ia = fa.entries().entrySet().iterator();
            java.util.Iterator<java.util.Map.Entry<Object, Object>> ib = fb.entries().entrySet().iterator();
            while (ia.hasNext()) {
                java.util.Map.Entry<Object, Object> ea = ia.next();
                java.util.Map.Entry<Object, Object> eb = ib.next();
                if (!ea.getKey().equals(eb.getKey()) || !phpIdentical(ea.getValue(), eb.getValue())) return false;
            }
            return true;
        }
        return a.equals(b);
    }

    /** Compile-time literal folding for short-circuit / ternary dead-branch elimination (zend_try_ct_eval_*). */
    private static Object foldLiteral(Object value) {
        if (value == null) return FOLDED_NULL;
        if (value instanceof Boolean || value instanceof Long || value instanceof Double
                || value instanceof String || value instanceof byte[]) return value;
        if (!(value instanceof Ast n)) return NOT_FOLDED;
        if (n.is("AST_CONST")) {
            String text = n.text("name");
            if (text == null) return NOT_FOLDED;
            if (text.startsWith("\\")) text = text.substring(1);
            return switch (AsciiCase.lower(text)) {
                case "true" -> Boolean.TRUE;
                case "false" -> Boolean.FALSE;
                case "null" -> FOLDED_NULL;
                default -> NOT_FOLDED;
            };
        }
        if (n.is("AST_ARRAY")) {
            java.util.LinkedHashMap<Object, Object> entries = new java.util.LinkedHashMap<>();
            boolean hasNext = false;
            boolean nextOccupied = false;
            long nextKey = 0L;
            for (Object child : n.children()) {
                Ast elem = node(child);
                if (!elem.is("AST_ARRAY_ELEM") || elem.flags != 0) return NOT_FOLDED;
                if (elem.get("value") instanceof Ast v && v.is("AST_UNPACK")) return NOT_FOLDED;
                Object val = foldLiteral(elem.get("value"));
                if (val == NOT_FOLDED) return NOT_FOLDED;
                Object key;
                if (elem.get("key") != null) {
                    Object rawKey = foldLiteral(elem.get("key"));
                    if (rawKey == NOT_FOLDED) return NOT_FOLDED;
                    key = arrayKey(rawKey);
                    if (key == NOT_FOLDED) return NOT_FOLDED;
                    if (key instanceof Long kl && (!hasNext || (!nextOccupied && kl >= nextKey))) {
                        hasNext = true;
                        if (kl == Long.MAX_VALUE) nextOccupied = true;
                        else nextKey = kl + 1L;
                    }
                } else {
                    if (nextOccupied) return NOT_FOLDED;
                    if (!hasNext) {
                        key = Long.valueOf(0L);
                        nextKey = 1L;
                        hasNext = true;
                    } else {
                        key = Long.valueOf(nextKey);
                        if (nextKey == Long.MAX_VALUE) nextOccupied = true;
                        else nextKey = nextKey + 1L;
                    }
                }
                entries.put(key, val);
            }
            return new FoldedArray(entries);
        }
        if (n.is("AST_DIM") && n.get("dim") != null) {
            Object arr = foldLiteral(n.get("expr"));
            Object dim = foldLiteral(n.get("dim"));
            if (arr instanceof FoldedArray fa && dim != NOT_FOLDED) {
                Object key = arrayKey(dim);
                if (key != NOT_FOLDED && fa.entries().containsKey(key)) return fa.entries().get(key);
            }
            return NOT_FOLDED;
        }
        if (n.is("AST_UNARY_OP")) {
            Object e = foldLiteral(n.get("expr"));
            if (e == NOT_FOLDED) return NOT_FOLDED;
            if (n.flags == 14) return !phpTruth(e);
            if (n.flags == 261) return e instanceof Long || e instanceof Double ? e : NOT_FOLDED;
            if (n.flags == 262) {
                if (e instanceof Long l) {
                    if (l == Long.MIN_VALUE) return Double.valueOf(-(double) l);
                    return Long.valueOf(-l);
                }
                if (e instanceof Double d) return -d;
                return NOT_FOLDED;
            }
            if (n.flags == 13) return e instanceof Long l ? ~l : NOT_FOLDED;
            return NOT_FOLDED;
        }
        if (n.is("AST_CONDITIONAL")) {
            Object cond = foldLiteral(n.get("cond"));
            if (cond == NOT_FOLDED) return NOT_FOLDED;
            if (phpTruth(cond)) return n.get("true") != null ? foldLiteral(n.get("true")) : cond;
            return foldLiteral(n.get("false"));
        }
        if (n.is("AST_BINARY_OP") || n.is("AST_AND") || n.is("AST_OR") || n.is("AST_COALESCE")) {
            Object l = foldLiteral(n.get("left"));
            if (l == NOT_FOLDED) return NOT_FOLDED;
            boolean isOr = n.is("AST_OR") || n.is("AST_BINARY_OP") && n.flags == 258;
            boolean isAnd = n.is("AST_AND") || n.is("AST_BINARY_OP") && n.flags == 259;
            boolean isCoalesce = n.is("AST_COALESCE") || n.is("AST_BINARY_OP") && n.flags == 260;
            if (isOr) {
                if (phpTruth(l)) return Boolean.TRUE;
                Object r = foldLiteral(n.get("right"));
                return r == NOT_FOLDED ? NOT_FOLDED : phpTruth(r);
            }
            if (isAnd) {
                if (!phpTruth(l)) return Boolean.FALSE;
                Object r = foldLiteral(n.get("right"));
                return r == NOT_FOLDED ? NOT_FOLDED : phpTruth(r);
            }
            if (isCoalesce) return l != FOLDED_NULL ? l : foldLiteral(n.get("right"));
            Object r = foldLiteral(n.get("right"));
            if (r == NOT_FOLDED) return NOT_FOLDED;
            if (l instanceof Long a && r instanceof Long b) {
                return switch (n.flags) {
                    case 1 -> {
                        long sum = a + b;
                        if (((a ^ sum) & (b ^ sum)) < 0) yield Double.valueOf((double) a + (double) b);
                        yield Long.valueOf(sum);
                    }
                    case 2 -> {
                        long diff = a - b;
                        if (((a ^ b) & (a ^ diff)) < 0) yield Double.valueOf((double) a - (double) b);
                        yield Long.valueOf(diff);
                    }
                    case 3 -> {
                        try { yield Long.valueOf(Math.multiplyExact(a, b)); }
                        catch (ArithmeticException overflow) { yield Double.valueOf((double) a * (double) b); }
                    }
                    case 4 -> {
                        if (b == 0L) yield NOT_FOLDED;
                        if (a == Long.MIN_VALUE && b == -1L) yield Double.valueOf((double) a / (double) b);
                        if (a % b == 0L) yield Long.valueOf(a / b);
                        yield Double.valueOf((double) a / (double) b);
                    }
                    case 5 -> {
                        if (b == 0L) yield NOT_FOLDED;
                        yield a == Long.MIN_VALUE && b == -1L ? Long.valueOf(0L) : Long.valueOf(a % b);
                    }
                    case 6 -> {
                        if (b < 0L) yield NOT_FOLDED;
                        yield b >= 64L ? Long.valueOf(0L) : Long.valueOf(a << b);
                    }
                    case 7 -> {
                        if (b < 0L) yield NOT_FOLDED;
                        yield b >= 64L ? Long.valueOf(a < 0L ? -1L : 0L) : Long.valueOf(a >> b);
                    }
                    case 9 -> a | b;
                    case 10 -> a & b;
                    case 11 -> a ^ b;
                    case 16, 18 -> a.longValue() == b.longValue();
                    case 17, 19 -> a.longValue() != b.longValue();
                    case 20 -> a < b;
                    case 21 -> a <= b;
                    case 170 -> Long.valueOf(Long.compare(a, b));
                    case 256 -> a > b;
                    case 257 -> a >= b;
                    default -> NOT_FOLDED;
                };
            }
            if (n.flags == 16) return phpIdentical(l, r);
            if (n.flags == 17) return !phpIdentical(l, r);
            if ((l instanceof Long || l instanceof Double) && (r instanceof Long || r instanceof Double)) {
                double a = ((Number) l).doubleValue();
                double b = ((Number) r).doubleValue();
                return switch (n.flags) {
                    case 1 -> Double.valueOf(a + b);
                    case 2 -> Double.valueOf(a - b);
                    case 3 -> Double.valueOf(a * b);
                    case 4 -> b == 0.0 ? NOT_FOLDED : Double.valueOf(a / b);
                    case 18 -> a == b;
                    case 19 -> a != b;
                    case 20 -> a < b;
                    case 21 -> a <= b;
                    case 170 -> Long.valueOf(a == b ? 0L : a < b ? -1L : 1L);
                    case 256 -> a > b;
                    case 257 -> a >= b;
                    default -> NOT_FOLDED;
                };
            }
            if (n.flags == 8 && l instanceof String a && r instanceof String b) return a + b;
            return NOT_FOLDED;
        }
        return NOT_FOLDED;
    }

    /** zend_const_expr_to_zval's validity check: folds literal short-circuits/ternaries so unreachable operands are
     * skipped, rejects forms that are never constant with PHP's compile error, and declines forms B1 cannot classify
     * (closures, first-class callables, casts). Returns the pruned expression for constExpr(). */
    private static Object checkConstantArgument(Object value, IrSourceSpan at) {
        if (!(value instanceof Ast n)) return value;
        if (n.is("AST_CONDITIONAL")) {
            Object cond = checkConstantArgument(n.get("cond"), at);
            Object folded = foldLiteral(cond);
            if (folded != NOT_FOLDED) {
                if (phpTruth(folded)) {
                    return n.get("true") != null ? checkConstantArgument(n.get("true"), at) : cond;
                }
                return checkConstantArgument(n.get("false"), at);
            }
            if (n.get("true") != null) checkConstantArgument(n.get("true"), at);
            checkConstantArgument(n.get("false"), at);
            return value;
        }
        if (n.is("AST_BINARY_OP") && (n.flags == 258 || n.flags == 259 || n.flags == 260)
                || n.is("AST_AND") || n.is("AST_OR") || n.is("AST_COALESCE")) {
            Object left = checkConstantArgument(n.get("left"), at);
            Object folded = foldLiteral(left);
            boolean isOr = n.is("AST_OR") || n.is("AST_BINARY_OP") && n.flags == 258;
            boolean isAnd = n.is("AST_AND") || n.is("AST_BINARY_OP") && n.flags == 259;
            if (folded != NOT_FOLDED) {
                if (isOr && phpTruth(folded)) return Boolean.TRUE;
                if (isAnd && !phpTruth(folded)) return Boolean.FALSE;
                if (!isOr && !isAnd) {
                    return folded != FOLDED_NULL ? left : checkConstantArgument(n.get("right"), at);
                }
            }
            checkConstantArgument(n.get("right"), at);
            return value;
        }
        if (n.is("AST_CLASS_CONST")) {
            if (isUnqualifiedStatic(n.node("class")))
                throw new PhpCompileFatal("\"static::\" is not allowed in compile-time constants", at, "#0 {main}");
        } else if (n.is("AST_CLASS_NAME")) {
            Ast cls = n.node("class");
            if (isUnqualifiedStatic(cls))
                throw new PhpCompileFatal("static::class cannot be used for compile-time class name resolution", at, "#0 {main}");
            if (cls == null || !cls.is("AST_NAME"))
                throw new PhpCompileFatal("(expression)::class cannot be used in constant expressions", at, "#0 {main}");
        } else if (n.is("AST_NEW")) {
            Ast cls = n.node("class");
            if (cls != null && cls.is("AST_CLASS"))
                throw new PhpCompileFatal("Cannot use anonymous class in constant expression", at, "#0 {main}");
            if (isUnqualifiedStatic(cls))
                throw new PhpCompileFatal("\"static\" is not allowed in compile-time constants", at, "#0 {main}");
            if (cls != null && cls.is("AST_VAR"))
                throw new PhpCompileFatal("Cannot use dynamic class name in constant expression", at, "#0 {main}");
        } else if (n.is("AST_DIM")) {
            if (n.get("dim") == null)
                throw new PhpCompileFatal("Cannot use [] for reading", at, "#0 {main}");
        } else if (n.is("AST_UNARY_OP") && n.flags == 260) {
            throw new PhpCompileFatal("Constant expression contains invalid operations", at, "#0 {main}");
        }
        boolean call = n.is("AST_CALL") || n.is("AST_STATIC_CALL");
        // PHP 8.5: a static closure and f(...) / Cls::m(...) (constExpr checks and lowers them)
        if ((n.is("AST_CLOSURE") || call && n.node("args") != null && n.node("args").is("AST_CALLABLE_CONVERT")))
            return value;
        if (NOT_CONSTANT_KINDS.contains(n.kind) || call && n.node("args") != null && n.node("args").is("AST_ARG_LIST"))
            throw new PhpCompileFatal("Constant expression contains invalid operations", at, "#0 {main}");
        if (!CONSTANT_KINDS.contains(n.kind)) throw unsupported(n, "attribute argument");
        for (Object child : n.children()) checkConstantArgument(child, at);
        for (Object child : n.namedValues()) checkConstantArgument(child, at);
        return value;
    }

    private int anonymousClasses;
    /** Lowers an anonymous class under zend_generate_anon_class_name's name: its parent's (or first interface's, or
     * "class"), "@anonymous", a NUL, then where it is declared. */
    private String anonymousClass(Ast decl) {
        String prefix = "class";
        if (decl.get("extends") != null) prefix = className(decl.node("extends"));
        else if (decl.node("implements") != null && decl.node("implements").size() > 0)
            prefix = className(node(decl.node("implements").child(0)));
        String name = prefix + "@anonymous\0" + file + ":" + decl.line + "$" + Integer.toHexString(anonymousClasses++);
        classDeclB1(decl, name);
        return name;
    }

    /** A bodiless method's signature (its parameters' names, types, by-reference and variadic flags and defaults). */
    private MethodSignature signature(Ast decl, String owner, int flags, List<Attribute> attributes) {
        List<Param> params = new ArrayList<>();
        String declared = Names.GLOBAL.declared(name(decl));
        String fnDisplay = owner + "::" + declared + "()";
        for (Object item : decl.node("params").children()) {
            Ast param = node(item);
            if ((param.flags & ~(7 | 24 | ZEND_ACC_READONLY)) != 0 || Integer.bitCount(param.flags & 7) > 1)
                throw unsupported(param, "modifiers", "flags " + param.flags);
            if ((param.flags & (7 | ZEND_ACC_READONLY)) != 0) {
                if ("__construct".equalsIgnoreCase(declared))
                    throw new PhpCompileFatal("Cannot declare promoted property in an abstract constructor", at(param), "#0 {main}");
                throw new PhpCompileFatal("Cannot declare promoted property outside a constructor", at(param), "#0 {main}");
            }
            List<Attribute> paramAttributes = attributesB1(param, TARGET_PARAMETER, 0, owner, at(param), 0, null);
            String pname = name(param);
            Object def = param.get("default");
            String ptype = param.node("type") == null ? null : typeNameB1(param.node("type"), false);
            ptype = implicitNullable(ptype, def, fnDisplay, pname, param);
            params.add(new Param(pname, (param.flags & 8) != 0, ptype,
                    (param.flags & 16) != 0, def == null ? null : constExpr(def, owner, true), at(param), paramAttributes));
        }
        return new MethodSignature(declared, flags, List.copyOf(params),
                declaredType(decl.node("returnType")), at(decl), attributes);
    }
    private String declaredType(Ast type) { return type == null ? null : typeNameB1(type, true); }

    private static boolean isLiteralNull(Object defaultNode) {
        if (!(defaultNode instanceof Ast n) || !n.is("AST_CONST")) return false;
        String text = n.text("name");
        if (text == null) return false;
        if (text.startsWith("\\")) text = text.substring(1);
        return "null".equalsIgnoreCase(text);
    }
    private static boolean allowsNull(String type) {
        if (type == null || type.startsWith("?")) return true;
        for (String part : type.split("[|]", -1)) {
            String lo = AsciiCase.lower(part.trim());
            if (lo.equals("null") || lo.equals("mixed")) return true;
        }
        return false;
    }
    private static boolean forbiddenPropertyType(String type) {
        if (type == null) return false;
        for (String part : type.split("[|&()?]", -1)) {
            String lo = AsciiCase.lower(part.trim());
            if (lo.equals("callable") || lo.equals("void") || lo.equals("never")) return true;
        }
        return false;
    }
    /** PHP 8.5 zend_compile_params: a non-nullable typed parameter with literal null default becomes nullable and
     * records a compile-time deprecation. */
    private String implicitNullable(String type, Object defaultNode, String fnDisplay, String paramName, Ast param) {
        if (type == null || allowsNull(type) || !isLiteralNull(defaultNode)) return type;
        diagnostics.add(new Diagnostic("Deprecated", fnDisplay + ": Implicitly marking parameter $" + paramName
                + " as nullable is deprecated, the explicit nullable type must be used instead", at(param)));
        return type.indexOf('|') >= 0 ? type + "|null" : "?" + type;
    }

    /** B1 level: a declared type as PHP displays it (int, ?Foo, self, A|B|null). */
    private String typeNameB1(Ast type, boolean result) {
        if (type.is("AST_NULLABLE_TYPE")) return "?" + typeNameB1(type.node("type"), result);
        if (type.is("AST_TYPE_UNION") || type.is("AST_TYPE_INTERSECTION")) {
            List<String> parts = new ArrayList<>();
            for (Object t : type.children()) {
                String part = typeNameB1(node(t), result);
                parts.add(type.is("AST_TYPE_UNION") && part.contains("&") ? "(" + part + ")" : part);
            }
            return String.join(type.is("AST_TYPE_UNION") ? "|" : "&", parts);
        }
        if (type.is("AST_NAME")) {
            String n = name(type);
            String folded = AsciiCase.lower(n);
            if (folded.equals("self") || folded.equals("parent")) return folded;
            if (folded.equals("static")) { check(result, type, "static parameter"); return "static"; }
            return names.className(n, type.flags);
        }
        check(type.is("AST_TYPE"), type, "type");
        return switch (type.flags) {
            case 1 -> "null";
            case 2 -> "false";
            case 3 -> "true";
            case 4 -> "int";
            case 5 -> "float";
            case 6 -> "string";
            case 7 -> "array";
            case 8 -> "object";
            case 12 -> "callable";
            case 13 -> "iterable";
            case 16 -> "mixed";
            case 17 -> { check(result, type); yield "never"; }
            case 15 -> { check(result, type, "static parameter"); yield "static"; }
            case 18 -> "bool";
            case 14 -> { check(result, type); yield "void"; }
            default -> throw unsupported(type);
        };
    }

    /** A class reference in an expression: the class name, or "self", "parent", "static" (folded) resolved when
     * the code runs. In a class (not a trait) self is the class itself and parent its declared parent. A self or
     * parent with no class (or parent with no parent) is zend_ensure_valid_class_fetch_type's compile error only where
     * the scope is known (zend_is_scope_known: a named function or a class body, not a closure, file or eval code,
     * nor a constant expression); elsewhere the code that runs raises the Error. */
    private String classRef(Ast cls, String owner, boolean scopeKnown) {
        check(cls.is("AST_NAME"), cls, "class name");
        String folded = AsciiCase.lower(name(cls));
        if (cls.flags == 1 && folded.equals("static")) return "static";
        if (cls.flags == 1 && (folded.equals("self") || folded.equals("parent"))) {
            if (owner == null) {
                if (scopeKnown) throw new PhpCompileFatal("Cannot use \"" + folded + "\" when no class scope is active", at(cls), "#0 {main}");
                return folded;
            }
            if (folded.equals("self") && !traitBody) return owner;
            if (folded.equals("parent") && !traitBody && parentOfBody != null) return parentOfBody;
            if (folded.equals("parent") && !traitBody && scopeKnown) throw new PhpCompileFatal(
                    "Cannot use \"parent\" when current class scope has no parent", at(cls), "#0 {main}");
            return folded;
        }
        return className(cls);
    }

    /** A constant expression (class constant values, property and parameter defaults, static initializers). */
    private Expr constExpr(Object value, String owner) { return constExpr(value, owner, false); }
    private Expr constExpr(Object value, String owner, boolean allowNew) {
        if (!(value instanceof Ast n)) return value instanceof Boolean ? new Literal(value) : scalar(value);
        return switch (n.kind) {
            case "AST_CONST" -> {
                try { yield scalar(n); } catch (UnsupportedIr unknown) { yield constantRef(n); }
            }
            case "AST_CLASS_CONST" -> {
                // zend_resolve_class_name_ast: a literal other than a name (a folded [] included) is no class name
                if (n.get("class") instanceof Ast cls && cls.is("AST_ARRAY"))
                    throw new PhpCompileFatal("Class name must be a valid object or a string", at(n), "#0 {main}");
                String ref = classRef(n.node("class"), owner, false);
                if (n.get("const") instanceof String constName) yield new ClassConstant(new Literal(ref), constName);
                check(extended, n, "dynamic");
                yield new ClassConstant(new Literal(ref), null, constExpr(n.get("const"), owner, allowNew));
            }
            case "AST_CLASS_NAME" -> {
                String cls = classRef(n.node("class"), owner, false);
                yield Set.of("self", "parent", "static").contains(cls) ? new ClassConstant(new Literal(cls), "class") : new Literal(cls);
            }
            case "AST_NEW" -> {
                check(extended, n, "constant expression");
                if (!allowNew) throw new PhpCompileFatal("New expressions are not supported in this context", at(n), "#0 {main}");
                Ast cls = n.node("class");
                if (cls != null && cls.is("AST_CLASS"))
                    throw new PhpCompileFatal("Cannot use anonymous class in constant expression", at(n), "#0 {main}");
                if (isUnqualifiedStatic(cls))
                    throw new PhpCompileFatal("\"static\" is not allowed in compile-time constants", at(n), "#0 {main}");
                if (cls == null || !cls.is("AST_NAME"))
                    throw new PhpCompileFatal("Cannot use dynamic class name in constant expression", at(n), "#0 {main}");
                String clsName = classRef(cls, owner, false);
                Ast argList = n.node("args");
                List<ConstArg> constArgs = new ArrayList<>();
                if (argList != null) {
                    check(argList.is("AST_ARG_LIST"), argList, "constant expression");
                    boolean seenNamed = false;
                    boolean seenUnpack = false;
                    Set<String> namedSeen = new HashSet<>();
                    for (Object arg : argList.children()) {
                        if (arg instanceof Ast a && a.is("AST_UNPACK")) {
                            if (seenNamed) throw new PhpCompileFatal("Cannot use argument unpacking after named arguments", at(a), "#0 {main}");
                            seenUnpack = true;
                            constArgs.add(new ConstArg(null, constExpr(a.get("expr"), owner, true), true));
                        } else if (arg instanceof Ast a && a.is("AST_NAMED_ARG")) {
                            seenNamed = true;
                            String argName = name(a);
                            if (!namedSeen.add(argName)) throw new PhpCompileFatal("Duplicate named parameter $" + argName, at(a), "#0 {main}");
                            constArgs.add(new ConstArg(argName, constExpr(a.get("expr"), owner, true), false));
                        } else {
                            if (seenNamed) throw new PhpCompileFatal("Cannot use positional argument after named argument",
                                    at(arg instanceof Ast a ? a : n), "#0 {main}");
                            if (seenUnpack) throw new PhpCompileFatal("Cannot use positional argument after argument unpacking",
                                    at(arg instanceof Ast a ? a : n), "#0 {main}");
                            constArgs.add(new ConstArg(null, constExpr(arg, owner, true), false));
                        }
                    }
                }
                yield new ConstNew(clsName, List.copyOf(constArgs), at(n));
            }
            case "AST_PROP", "AST_NULLSAFE_PROP" -> {
                check(extended && n.get("prop") instanceof String, n, "constant expression");
                Expr recv = constExpr(n.get("expr"), owner, allowNew);
                yield n.is("AST_NULLSAFE_PROP") ? new QuietProperty(recv, (String) n.get("prop"))
                        : new Property(recv, (String) n.get("prop"));
            }
            case "AST_ARRAY" -> {
                List<Item> items = new ArrayList<>();
                for (Object element : n.children()) {
                    Ast e = node(element);
                    if (extended && e.is("AST_UNPACK")) {
                        items.add(new Item(null, constExpr(e.get("expr"), owner, allowNew), true));
                        continue;
                    }
                    check(e.is("AST_ARRAY_ELEM") && e.flags == 0, e, "constant array element");
                    items.add(new Item(e.get("key") == null ? null : constExpr(e.get("key"), owner, allowNew),
                            constExpr(e.get("value"), owner, allowNew)));
                }
                yield new ArrayValue(List.copyOf(items));
            }
            case "AST_BINARY_OP" -> {
                if (extended && (n.flags == 258 || n.flags == 259 || n.flags == 260)) {
                    Object folded = foldLiteral(n.get("left"));
                    if (folded != NOT_FOLDED) {
                        if (n.flags == 258 && phpTruth(folded)) yield new Literal(Boolean.TRUE);
                        if (n.flags == 259 && !phpTruth(folded)) yield new Literal(Boolean.FALSE);
                        if (n.flags == 260) yield folded != FOLDED_NULL ? constExpr(n.get("left"), owner, allowNew) : constExpr(n.get("right"), owner, allowNew);
                    }
                }
                yield new Binary(operator(n), constExpr(n.get("left"), owner, allowNew), constExpr(n.get("right"), owner, allowNew));
            }
            case "AST_OR" -> {
                if (!extended) throw unsupported(n, "constant expression");
                Object folded = foldLiteral(n.get("left"));
                if (folded != NOT_FOLDED && phpTruth(folded)) yield new Literal(Boolean.TRUE);
                yield new Binary(Operator.OR, constExpr(n.get("left"), owner, allowNew), constExpr(n.get("right"), owner, allowNew));
            }
            case "AST_AND" -> {
                if (!extended) throw unsupported(n, "constant expression");
                Object folded = foldLiteral(n.get("left"));
                if (folded != NOT_FOLDED && !phpTruth(folded)) yield new Literal(Boolean.FALSE);
                yield new Binary(Operator.AND, constExpr(n.get("left"), owner, allowNew), constExpr(n.get("right"), owner, allowNew));
            }
            case "AST_COALESCE" -> {
                if (!extended) throw unsupported(n, "constant expression");
                Object folded = foldLiteral(n.get("left"));
                if (folded != NOT_FOLDED) yield folded != FOLDED_NULL ? constExpr(n.get("left"), owner, allowNew) : constExpr(n.get("right"), owner, allowNew);
                yield new Binary(Operator.COALESCE, constExpr(n.get("left"), owner, allowNew), constExpr(n.get("right"), owner, allowNew));
            }
            case "AST_UNARY_OP" -> {
                if (n.flags == 14) yield new Not(constExpr(n.get("expr"), owner, allowNew));
                if (extended && n.flags == 13) {
                    Expr operand = constExpr(n.get("expr"), owner, allowNew);
                    yield operand instanceof Literal(Long bits) ? new Literal(~bits) : new BitNot(operand);
                }
                try { yield scalar(n); } catch (UnsupportedIr notLiteral) {
                    check(n.flags == 261 || n.flags == 262, n, "constant operator");
                    yield new Binary(Operator.MUL, constExpr(n.get("expr"), owner, allowNew), new Literal(n.flags == 262 ? -1L : 1L));
                }
            }
            case "AST_CONDITIONAL" -> {
                if (extended) {
                    Object folded = foldLiteral(n.get("cond"));
                    if (folded != NOT_FOLDED) {
                        if (phpTruth(folded)) yield n.get("true") != null ? constExpr(n.get("true"), owner, allowNew) : constExpr(n.get("cond"), owner, allowNew);
                        yield constExpr(n.get("false"), owner, allowNew);
                    }
                }
                yield n.get("true") == null
                        ? new Binary(Operator.ELVIS, constExpr(n.get("cond"), owner, allowNew), constExpr(n.get("false"), owner, allowNew))
                        : new Choose(constExpr(n.get("cond"), owner, allowNew), constExpr(n.get("true"), owner, allowNew), constExpr(n.get("false"), owner, allowNew));
            }
            case "AST_DIM" -> {
                check(n.get("dim") != null, n, "append");
                yield new Dim(constExpr(n.get("expr"), owner, allowNew), constExpr(n.get("dim"), owner, allowNew), false);
            }
            case "AST_MAGIC_CONST" -> new Literal(switch (n.flags) {
                case 346 -> (Object) (long) n.line;
                case 347 -> file;
                case 354 -> names.namespace();
                case 348 -> dirname(file);
                case 349 -> {
                    check(!traitBody, n, "__CLASS__ in trait");
                    yield owner == null ? "" : owner;
                }
                case 350 -> {
                    check(extended, n);
                    yield traitBody && owner != null ? owner : "";
                }
                case 353 -> {
                    check(extended, n);
                    yield currentProperty == null ? "" : currentProperty;
                }
                default -> throw unsupported(n);
            });
            case "AST_CLOSURE" -> {
                // zend_compile_const_expr_closure (PHP 8.5): a static closure using no variables, scoped to owner
                check(extended, n, "constant expression");
                checkConstClosure(n);
                if ((n.flags & ~(16 | ZEND_ACC_GENERATOR | ZEND_ACC_RETURN_REFERENCE)) != 0) throw unsupported(n, modifiers(n.flags));
                yield new Closure(function(n, owner, new Body(owner)), List.of());
            }
            case "AST_CALL", "AST_STATIC_CALL" -> {
                check(extended, n, "constant expression");
                yield constCallableConvert(n, owner);
            }
            default -> throw unsupported(n, "constant expression");
        };
    }
    /** zend_compile_const_expr_fcc (PHP 8.5): f(...) or Cls::m(...) with a name as written; the function or method
     * resolves when the expression evaluates (B1RequestContext.constCallableConvert). */
    private Expr constCallableConvert(Ast n, String owner) {
        checkConstCallable(n);
        if (n.is("AST_CALL")) {
            if (n.get("expr") instanceof String written) return new CallableConvert(new Target(Dispatch.FUNCTION, written, null), at(n));
            Ast name = n.node("expr");
            String[] resolved = names.functionName(name(name), name.flags);
            return new CallableConvert(new Target(Dispatch.FUNCTION, resolved[0], resolved[1] == null ? null : new Literal(resolved[1])), at(n));
        }
        return new CallableConvert(new Target(Dispatch.STATIC, (String) n.get("method"),
                new Literal(classRef(n.node("class"), owner, false))), at(n));
    }
    /** zend_compile_const_expr_closure's checks (PHP 8.5): static, using no variables. */
    private void checkConstClosure(Ast n) {
        if ((n.flags & 16) == 0)
            throw new PhpCompileFatal("Closures in constant expressions must be static", at(n), "#0 {main}");
        if (n.node("uses") != null)
            throw new PhpCompileFatal("Cannot use(...) variables in constant expression", at(n), "#0 {main}");
    }
    /** zend_compile_const_expr_fcc's checks (PHP 8.5): a call is f(...) or Cls::m(...) with names as written. */
    private void checkConstCallable(Ast n) {
        if (n.node("args") == null || !n.node("args").is("AST_CALLABLE_CONVERT"))
            throw new PhpCompileFatal("Constant expression contains invalid operations", at(n), "#0 {main}");
        if (n.is("AST_CALL")) {
            Object callee = n.get("expr");
            if (callee instanceof String) return;
            if (!(callee instanceof Ast name)) throw new PhpCompileFatal("Illegal function name", at(n), "#0 {main}");
            if (!name.is("AST_NAME"))
                throw new PhpCompileFatal("Cannot use dynamic function name in constant expression", at(n), "#0 {main}");
            return;
        }
        if (!(n.get("class") instanceof Ast cls) || !cls.is("AST_NAME"))
            throw new PhpCompileFatal("Cannot use dynamic class name in constant expression", at(n), "#0 {main}");
        if (!(n.get("method") instanceof String))
            throw new PhpCompileFatal("Cannot use dynamic method name in constant expression", at(n), "#0 {main}");
        if (isUnqualifiedStatic(cls))
            throw new PhpCompileFatal("\"static\" is not allowed in compile-time constants", at(n), "#0 {main}");
    }
    /** zend_compile_const_decl's value checks that its define() lowering would not raise: operations no constant
     * expression contains, and PHP 8.5's closures and first-class callables (a closure's body is not one). */
    private void checkConstValue(Object value) {
        if (!(value instanceof Ast n)) return;
        if (n.is("AST_CLOSURE")) { checkConstClosure(n); return; }
        if (n.is("AST_CALL") || n.is("AST_STATIC_CALL")) { checkConstCallable(n); return; }
        if (NOT_CONSTANT_KINDS.contains(n.kind) || n.is("AST_CLASS"))
            throw new PhpCompileFatal("Constant expression contains invalid operations", at(n), "#0 {main}");
        if (n.is("AST_NEW")) return;
        for (Object child : n.children()) checkConstValue(child);
        for (Object child : n.namedValues()) checkConstValue(child);
    }
    /** B1 level: a constant by name. PHP's predefined constants of the shared table fold as Truffle's translator
     * folds them (CoreConstants); the other engine constants are declined. In a namespace an unqualified name falls
     * back to the global constant when it runs. A constant's namespace part is case-insensitive (stored folded). */
    private Expr constantRef(Ast n) {
        // the name's kind (fully qualified, qualified, unqualified) is the flags of its AST_NAME child
        int kind = n.get("name") instanceof Ast name ? name.flags : n.flags;
        String[] resolved = names.constantName(n.text("name"), kind);
        String constant = resolved[0], fallback = resolved[1];
        String folded = AsciiCase.lower(constant);
        // true, false and null are the same constants written fully qualified
        if (folded.equals("true") || folded.equals("false")) return new Literal(folded.equals("true"));
        if (folded.equals("null")) return new Literal(null);
        if (fallback != null) return new Constant(constant, fallback); // folded when it runs; an Error names it as written
        // folded when it runs; undefined is an Error (except unmodeled namespaced engine constants such as dom\*)
        if (constant.indexOf('\\') >= 0) {
            if (builtinConstant(foldNamespace(constant))) throw unsupported(n, "engine constant", constant);
            return new Constant(constant);
        }
        // the B1 level is an engine with the extensions B1 loads (ext/openssl, ext/zlib, ext/session too)
        Object engine = extended ? pl.codeloom.php.core.CoreConstants.b1Value(constant) : pl.codeloom.php.core.CoreConstants.value(constant);
        if (engine != null) {
            if (extended && pl.codeloom.php.core.CoreConstants.deprecation(constant) != null) return new Constant(constant);
            // the SAPI's name is the running host's (php -S's "cli-server" under B1HttpMain), not one fixed at lowering
            if (extended && constant.equals("PHP_SAPI")) return new Constant(constant);
            return new Literal(engine);
        }
        if (extended && standardStream(constant)) return new Constant(constant);
        if (builtinConstant(constant)) throw unsupported(n, "engine constant", constant);
        return new Constant(constant);
    }
    /** A constant name as PHP stores it: its namespace part folded (zend_register_constant). */
    public static String foldNamespace(String name) {
        int slash = name.lastIndexOf('\\');
        return slash < 0 ? name : AsciiCase.lower(name.substring(0, slash)) + name.substring(slash);
    }

    /** Each interface's methods and their parameter counts, in a fixed order (Map.of's is salted per JVM): the
     * method an "implements signature" decline names is the same in every run. */
    private static final java.util.Map<String,java.util.Map<String,Integer>> INTERFACE_METHODS;
    static {
        java.util.Map<String,Integer> iterator = new java.util.LinkedHashMap<>();
        iterator.put("current",0);
        iterator.put("next",0);
        iterator.put("key",0);
        iterator.put("valid",0);
        iterator.put("rewind",0);
        java.util.Map<String,Integer> arrayAccess = new java.util.LinkedHashMap<>();
        arrayAccess.put("offsetExists",1);
        arrayAccess.put("offsetGet",1);
        arrayAccess.put("offsetSet",2);
        arrayAccess.put("offsetUnset",1);
        // json_encode's interface (the shared JsonCore calls jsonSerialize())
        java.util.Map<String,Integer> jsonSerializable = new java.util.LinkedHashMap<>();
        jsonSerializable.put("jsonSerialize",0);
        java.util.Map<String,java.util.Map<String,Integer>> all = new java.util.LinkedHashMap<>();
        all.put("iterator",java.util.Collections.unmodifiableMap(iterator));
        all.put("arrayaccess",java.util.Collections.unmodifiableMap(arrayAccess));
        all.put("jsonserializable",java.util.Collections.unmodifiableMap(jsonSerializable));
        INTERFACE_METHODS = java.util.Collections.unmodifiableMap(all);
    }

    /** The folded names of a declaration's attributes, or null when it has others. Doc comments do not
     * change execution and are ignored at the B1 level (Reflection is not part of it). */
    private Set<String> attributes(Ast decl, Set<String> allowed) {
        if (!extended) return plainDeclaration(decl) ? Set.of() : null;
        Ast list = decl.node("attributes");
        if (list == null) return Set.of();
        Set<String> names = new HashSet<>();
        for (Object group : list.children()) for (Object item : node(group).children()) {
            Ast attribute = node(item);
            Ast cls = attribute.node("class");
            if (attribute.get("args") != null || cls == null || !cls.is("AST_NAME")) return null;
            String folded = AsciiCase.lower(this.names.className(name(cls), cls.flags));
            if (folded.startsWith("\\")) folded = folded.substring(1);
            if (!allowed.contains(folded)) return null;
            names.add(folded);
        }
        return names;
    }

    private int function(Ast decl, String owner) {
        return function(decl, owner, null, null);
    }
    private int function(Ast decl, String owner, Body outer) {
        return function(decl, owner, outer, null);
    }

    /** ownAttributes: the declaration's attributes when the caller compiled them already (B1 level), else null. */
    private int function(Ast decl, String owner, Body outer, List<Attribute> ownAttributes) {
        boolean closure = outer != null;
        boolean returnsByRef = extended && (decl.flags & ZEND_ACC_RETURN_REFERENCE) != 0;
        int flags = decl.flags & ~(ZEND_ACC_GENERATOR | (extended ? ZEND_ACC_RETURN_REFERENCE : 0));
        // Methods: one visibility bit (public 1, protected 2, private 4), optionally static (16) or final (32).
        boolean method = owner != null && !closure && (extended ? (flags & ~(7 | 16 | 32)) == 0
                && Integer.bitCount(flags & 7) == 1 : flags == 1 || flags == 17);
        List<Attribute> fnAttributes = List.of();
        boolean plain = true;
        if (extended) fnAttributes = ownAttributes != null ? ownAttributes
                : attributesB1(decl, owner != null && !closure ? TARGET_METHOD : TARGET_FUNCTION, 0, owner, at(decl), 0, null);
        else plain = owner != null && !closure ? attributes(decl,Set.of("returntypewillchange")) != null
                : attributes(decl,Set.of()) != null;
        if (!(flags == 0 || closure && flags == 16 || method)) throw unsupported(decl, modifiers(flags));
        if (!plain) throw unsupported(decl, attributesForm(decl));
        check(decl.get("stmts") != null, decl, "abstract");
        var body = new Body(owner);
        body.closure = closure;
        body.returnsByRef = returnsByRef;
        if (!closure) body.functionName = owner == null ? names.declared(name(decl)) : name(decl);
        Ast syntax = decl.body();
        Ast declared = decl.node("returnType");
        body.generator = (decl.flags & ZEND_ACC_GENERATOR) != 0 || declared != null && Ast.containsYield(syntax);
        if (body.generator && declared != null) {
            check(declared.is("AST_NAME") && Set.of("generator","iterator","traversable").contains(AsciiCase.lower(name(declared)))
                    || declared.is("AST_TYPE") && Set.of(8,13,16).contains(declared.flags), declared, "generator return type");
        } else body.returnType = extended ? (declared == null ? null : typeNameB1(declared,true)) : typeName(declared,true);
        String fnName = closure ? "{closure:" + outer.enclosing + ":" + decl.line + "}" : owner == null ? names.declared(name(decl)) : name(decl);
        if (closure) body.closureName = fnName;
        String fnDisplay = (closure ? fnName : (owner == null ? fnName : owner + "::" + fnName)) + "()";
        List<Param> params = new ArrayList<>();
        List<Ast> promotions = new ArrayList<>();
        for (Object item : decl.node("params").children()) {
            Ast param = node(item);
            Ast type = param.node("type");
            int propertyFlags = param.flags & (7 | ZEND_ACC_READONLY | ZEND_ACC_FINAL | (7 << 10));
            if (extended && ((param.flags & ~(24 | propertyFlags)) != 0 || Integer.bitCount(param.flags & 7) > 1
                    || Integer.bitCount((param.flags >>> 10) & 7) > 1))
                throw unsupported(param, (param.flags & 7) != 0 ? "promoted"
                        : (param.flags & ZEND_ACC_READONLY) != 0 ? "readonly" : "modifiers", "flags " + param.flags);
            boolean promotes = extended && (propertyFlags != 0 || param.get("hooks") != null);
            if (promotes && (!method || promotedProps == null || !"__construct".equalsIgnoreCase(name(decl))))
                throw new PhpCompileFatal("Cannot declare promoted property outside a constructor", at(param), "#0 {main}");
            if (promotes && (propertyFlags & ZEND_ACC_FINAL) != 0 && (propertyFlags & 4) != 0)
                throw new PhpCompileFatal("Property cannot be both final and private", at(param), "#0 {main}");
            // a promoted parameter's attributes are its property's too: either target is valid for them
            List<Attribute> paramAttributes = extended
                    ? attributesB1(param, TARGET_PARAMETER, promotes ? TARGET_PROPERTY : 0, owner, at(param), 0, null) : List.of();
            // B1 level: a constructor's promoted parameter (visibility and/or readonly) declares its property here
            if (promotes) {
                if ((param.flags & 16) != 0)
                    throw new PhpCompileFatal("Cannot declare variadic promoted property", at(param), "#0 {main}");
                check((param.flags & 8) == 0, param, "by-ref promoted");
                String pname = name(param);
                if (body.locals.contains(pname))
                    throw new PhpCompileFatal("Redefinition of parameter $" + pname, at(param), "#0 {main}");
                String ownerDisplay = displayClassName(owner);
                int pvis = (param.flags & 7) == 0 ? 1 : param.flags & 7;
                boolean propReadonly = (param.flags & ZEND_ACC_READONLY) != 0 || readonlyClassBody;
                if (promotedProps.stream().anyMatch(p -> p.name().equals(pname)))
                    throw new PhpCompileFatal("Cannot redeclare " + ownerDisplay + "::$" + pname, at(param), "#0 {main}");
                if (propReadonly && type == null)
                    throw new PhpCompileFatal("Readonly property " + ownerDisplay + "::$" + pname + " must have type",
                            at(param), "#0 {main}");
                String propType = type == null ? null : typeNameB1(type, false);
                if (forbiddenPropertyType(propType))
                    throw new PhpCompileFatal("Property " + ownerDisplay + "::$" + pname + " cannot have type " + propType,
                            at(param), "#0 {main}");
                if (propType != null && !allowsNull(propType) && isLiteralNull(param.get("default")))
                    throw new PhpCompileFatal("Cannot use null as default value for parameter $" + pname + " of type " + propType,
                            at(param), "#0 {main}");
                // the property's own checks (zend_declare_typed_property, zend_compile_property_hooks), as a property
                // group's: asymmetric visibility, then hooks
                int setVisibility = (param.flags >>> 10) & 7;
                if (setVisibility != 0 && type == null) throw new PhpCompileFatal("Property with asymmetric visibility "
                        + ownerDisplay + "::$" + pname + " must have type", at(param), "#0 {main}");
                if (setVisibility != 0 && pvis > setVisibility) throw new PhpCompileFatal("Visibility of property "
                        + ownerDisplay + "::$" + pname + " must not be weaker than set visibility", at(param), "#0 {main}");
                String outerProperty = currentProperty;
                currentProperty = pname;
                PropertyAccess access;
                try {
                    access = propertyAccess(param, type, owner, ownerDisplay, propertyFlags | (pvis == 1 ? 1 : 0),
                            setVisibility, false, propReadonly, promotedMethods, promotedSignatures);
                } finally {
                    currentProperty = outerProperty;
                }
                boolean hooked = access != null && (access.get() || access.set() || access.virtual());
                if (hooked && parentOfBody == null) verifyHookedProperty(ownerDisplay, pname, access, false, at(param));
                // no explicit default: uninitialized when typed, null when untyped (a hooked one's once it stays backed)
                boolean initialized = hooked ? parentOfBody == null && !access.virtual() && propType == null : propType == null;
                promotedProps.add(new PropertyDef(pname, pvis, false, propType, new Literal(null), initialized,
                        paramAttributes, at(param), propReadonly, access));
                promotions.add(param);
            }
            // Flags beyond by-reference (8) and variadic (16): promoted constructor parameters, readonly.
            else if ((param.flags & ~24) != 0) throw unsupported(param, (param.flags & 7) != 0 ? "promoted"
                    : (param.flags & ZEND_ACC_READONLY) != 0 ? "readonly" : "modifiers", "flags " + param.flags);
            if (!extended && attributes(param,Set.of()) == null) throw unsupported(param, attributesForm(param));
            check(extended || param.flags != 16 || type == null, param, "typed variadic");
            String name = name(param);
            check(body.local(name) == params.size(), param, "duplicate");
            String ptype = extended
                    ? (type == null ? null : implicitNullable(typeNameB1(type, false), param.get("default"), fnDisplay, name, param))
                    : typeName(type, false);
            params.add(new Param(name, (param.flags & 8) != 0, ptype,
                    (param.flags & 16) != 0, extended && param.get("default") != null ? constExpr(param.get("default"), owner, true)
                    : defaultValue(param.get("default")), at(param), paramAttributes));
        }
        int id = functions.size();
        String name = fnName;
        body.enclosing = closure ? name : (owner == null ? name : owner + "::" + name) + "()";
        functions.add(null);
        var captures = new ArrayList<Capture>();
        if (closure && decl.node("uses") != null) for (Object item : decl.node("uses").children()) {
            Ast use = node(item);
            String var = name(use);
            check(!body.locals.contains(var), use, "duplicate");
            captures.add(new Capture(outer.local(var), body.local(var), use.flags == 1));
        }
        List<Statement> code;
        body.reuseTemps = syntax.size() >= IrUnit.LARGE_BODY_STATEMENTS;
        if (decl.is("AST_ARROW_FUNC")) {
            check(syntax.is("AST_RETURN"),decl,"body");
            if (extended) {
                // zend_compile_implicit_closure_uses: every variable the body names (nested closures' use lists and
                // nested arrows' bodies included), but $this, the auto-globals and the parameters, by value; one
                // undefined in the enclosing scope when the arrow is created is not bound
                java.util.LinkedHashSet<String> free = new java.util.LinkedHashSet<>();
                implicitBinds(syntax, free);
                for (Param p : params) free.remove(p.name());
                for (String var : free) captures.add(new Capture(outer.local(var), body.local(var), false, true));
            }
            code = List.of(body.statement(syntax));
            check(body.locals.size() == params.size() || extended, decl, "implicit captures");
        } else code = body.statements(syntax);
        if (extended) code = body.withSuperglobals(decl, code);
        if (!promotions.isEmpty()) {
            // zend_compile_params: ZEND_ASSIGN_OBJ $this->name = $name for each promoted parameter, before the body
            List<Statement> withPromotions = new ArrayList<>();
            for (Ast param : promotions) {
                Ast self = new Ast("AST_VAR", 0, param.line, param.line, null, java.util.Map.of("name", "this"));
                Ast target = new Ast("AST_PROP", 0, param.line, param.line, null, java.util.Map.of("expr", self, "prop", name(param)));
                Ast value = new Ast("AST_VAR", 0, param.line, param.line, null, java.util.Map.of("name", name(param)));
                withPromotions.add(body.statement(new Ast("AST_ASSIGN", 0, param.line, param.line, null,
                        java.util.Map.of("var", target, "expr", value))));
            }
            withPromotions.addAll(code);
            code = List.copyOf(withPromotions);
        }
        if (body.checkedReturn()) {
            List<Statement> withEnd = new ArrayList<>(code);
            ReleaseTemps empty = new ReleaseTemps(List.of());
            withEnd.add(new Region(new IrSourceSpan(file,decl.endLine),new Return(new CheckedReturn(null,true)),empty,empty));
            code = List.copyOf(withEnd);
        } else if (returnsByRef && !body.generator) {
            List<Statement> withEnd = new ArrayList<>(code);
            ReleaseTemps empty = new ReleaseTemps(List.of());
            withEnd.add(new Region(new IrSourceSpan(file,decl.endLine),new Return(null),empty,empty));
            code = List.copyOf(withEnd);
        }
        functions.set(id, new IrFunction(id, owner, name, at(decl), decl.endLine, body.returnType,List.copyOf(params), body.generator, closure,
                (decl.flags & 16) != 0, List.copyOf(captures), List.copyOf(body.locals), List.copyOf(body.temps), code,
                method ? flags & 7 : 1, fnAttributes, returnsByRef));
        return id;
    }

    /** find_implicit_binds_recursively: the variables an arrow function's body names, in the order they appear. */
    private static void implicitBinds(Object value, java.util.Set<String> into) {
        if (!(value instanceof Ast n)) return;
        switch (n.kind) {
            case "AST_VAR" -> {
                if (n.get("name") instanceof String name) {
                    if (!name.equals("this") && !name.equals("GLOBALS") && !SUPERGLOBALS.contains(name)) into.add(name);
                } else implicitBinds(n.get("name"), into);
            }
            case "AST_CLOSURE" -> {
                Ast uses = n.node("uses");
                if (uses != null) for (Object use : uses.children())
                    if (use instanceof Ast u && u.get("name") instanceof String name) into.add(name);
            }
            case "AST_ARROW_FUNC" -> implicitBinds(n.body(), into);
            case "AST_FUNC_DECL", "AST_METHOD", "AST_CLASS" -> {}
            default -> {
                for (Object child : n.children()) implicitBinds(child, into);
                for (Object child : n.namedValues()) implicitBinds(child, into);
            }
        }
    }

    private static String typeName(Ast type,boolean result) {
        if (type == null) return null;
        if (type.is("AST_NULLABLE_TYPE") && result && "string".equals(typeName(type.node("type"),true))) return "?string";
        // Class types (AST_NAME), unions, intersections and other nullable types.
        check(type.is("AST_TYPE"),type,"type");
        return switch (type.flags) {
            case 4 -> "int";
            case 6 -> "string";
            case 7 -> "array";
            case 12 -> "callable";
            case 16 -> "mixed";
            case 14 -> { check(result,type); yield "void"; }
            default -> throw unsupported(type);
        };
    }

    private static Literal scalar(Object value) { return scalar(value, null); }

    /** context: where a literal is required (a default value, a case label), or null within an expression. */
    private static Literal scalar(Object value, String context) {
        if (value == null || value instanceof String || value instanceof byte[] || value instanceof Number)
            return new Literal(value);
        Ast n = node(value);
        if (n.is("AST_CONST")) return switch (AsciiCase.lower(n.text("name"))) {
            case "true" -> new Literal(true);
            case "false" -> new Literal(false);
            case "null" -> new Literal(null);
            case "inf" -> { if (!"INF".equals(n.text("name"))) throw notLiteral(n,context); yield new Literal(Double.POSITIVE_INFINITY); }
            case "nan" -> { if (!"NAN".equals(n.text("name"))) throw notLiteral(n,context); yield new Literal(Double.NaN); }
            case "php_int_max" -> new Literal(Long.MAX_VALUE);
            case "sort_numeric" -> new Literal(1L);
            default -> throw notLiteral(n,context);
        };
        if (n.is("AST_UNARY_OP") && n.flags == 262) {
            Object operand = scalar(n.get("expr"),context).value();
            if (operand instanceof Long l) return new Literal(-l);
            if (operand instanceof Double d) return new Literal(-d);
        }
        throw notLiteral(n,context);
    }
    private static UnsupportedIr notLiteral(Ast n, String context) {
        return context == null ? unsupported(n) : unsupported(n, context);
    }

    /** Recognize a pure tree before assigning any live-range slots to its children. */
    private static ArrayValue largeLiteral(Ast array) {
        int[] count = {0};
        try {
            ArrayValue value = literalArray(array,count,null);
            return count[0] >= 16 ? value : null;
        } catch (UnsupportedIr dynamic) { return null; }
    }

    private static ArrayValue literalArray(Ast array, int[] count, String context) {
        var items = new ArrayList<Item>();
        count[0] += array.size();
        for (Object child : array.children()) {
            Ast e = node(child);
            if (!(e.is("AST_ARRAY_ELEM") && e.flags == 0)) throw notLiteral(e, context);
            Object value = e.get("value");
            items.add(new Item(e.get("key") == null ? null : scalar(e.get("key"),context),
                    value instanceof Ast a && a.is("AST_ARRAY") ? literalArray(a,count,context) : scalar(value,context)));
        }
        return new ArrayValue(List.copyOf(items));
    }

    /** A parameter's default: a literal or an empty array. */
    private static Expr defaultValue(Object value) {
        if (value == null) return null;
        if (value instanceof Ast n && n.is("AST_ARRAY") && n.size() == 0) return new ArrayValue(List.of());
        return scalar(value,"default value");
    }

    private Operator operator(Ast n) {
        if (extended) switch (n.flags) {
            case 2: return Operator.SUB;
            case 4: return Operator.DIV;
            case 6: return Operator.SL;
            case 7: return Operator.SR;
            case 9: return Operator.BW_OR;
            case 10: return Operator.BW_AND;
            case 11: return Operator.BW_XOR;
            case 12: return Operator.POW;
            case 170: return Operator.SPACESHIP;
            default: break;
        }
        return switch (n.flags) {
            case 1 -> Operator.ADD;
            case 3 -> Operator.MUL;
            case 5 -> Operator.MOD;
            case 8 -> Operator.CONCAT;
            case 16 -> Operator.IDENTICAL;
            case 17 -> Operator.NOT_IDENTICAL;
            case 18 -> Operator.EQ;
            case 19 -> Operator.NE;
            case 20 -> Operator.LT;
            case 21 -> Operator.LE;
            case 256 -> Operator.GT;
            case 257 -> Operator.GE;
            case 258 -> Operator.OR;
            case 259 -> Operator.AND;
            case 260 -> Operator.COALESCE;
            default -> throw unsupported(n);
        };
    }

    private final class Body {
        final String owner;
        String enclosing = file;
        /** __FUNCTION__: the declared name; empty for the file body. */
        String functionName = "";
        boolean closure;
        /** The static variables this body declared so far (zend_compile_static_var: no name twice). */
        final java.util.Set<String> staticNames = new java.util.HashSet<>();
        /** A closure's __FUNCTION__: {closure:<enclosing>:<line>} (zend_begin_func_decl). */
        String closureName;
        String returnType;
        boolean generator;
        boolean returnsByRef;
        boolean checkedReturn() { return returnType != null && !returnType.equals("void"); }
        final List<String> locals = new ArrayList<>();
        final List<TempKind> temps = new ArrayList<>();
        List<ReleaseTemp> releases;
        int labels;
        boolean reuseTemps;
        final java.util.EnumMap<TempKind,List<Integer>> reusable = new java.util.EnumMap<>(TempKind.class);
        final int[] used = new int[TempKind.values().length];

        Body(String owner) { this.owner = owner; }
        /** zend_is_scope_known: a named function's or a class method's scope (not a trait's), not a closure's (it can be
         * rebound) nor file or eval code's (it inherits the including scope). */
        boolean scopeKnown() { return !closure && (owner != null ? !traitBody : !functionName.isEmpty()); }

        IrFunction finish(int id, String name, Ast at, List<Param> params, List<Statement> body) {
            return new IrFunction(id, owner, name, at(at), at.endLine,null, List.copyOf(params), false, false, false, List.of(), List.copyOf(locals),
                    List.copyOf(temps), List.copyOf(body));
        }

        /** B1 level: the superglobal CVs, bound to the request's globals when a function body starts. */
        final Set<Integer> superglobals = new java.util.LinkedHashSet<>();

        int local(String name) {
            // B1 level: the superglobals are CVs bound to the globals; $GLOBALS itself is lowered apart (GlobalVar)
            if (extended ? name.equals("this") || name.equals("GLOBALS") : name.equals("this") || name.equals("GLOBALS")
                    || SUPERGLOBALS.contains(name)) throw new UnsupportedIr("special variable $" + name);
            int id = locals.indexOf(name);
            if (id >= 0) return id;
            locals.add(name);
            if (SUPERGLOBALS.contains(name)) superglobals.add(locals.size() - 1);
            return locals.size() - 1;
        }
        /** A function body's prologue: its superglobal CVs bind to the globals (as `global $_SERVER;` would). */
        List<Statement> withSuperglobals(Ast at, List<Statement> code) {
            if (superglobals.isEmpty()) return code;
            ReleaseTemps none = new ReleaseTemps(List.of());
            List<Statement> out = new ArrayList<>();
            for (int id : superglobals) out.add(new Region(at(at), new Global(id), none, none));
            out.addAll(code);
            return List.copyOf(out);
        }
        /** $GLOBALS: the variable itself (in an expression), or the root of a $GLOBALS[name] place. */
        boolean globalsVar(Object value) {
            return extended && value instanceof Ast v && v.is("AST_VAR") && "GLOBALS".equals(v.get("name"));
        }
        /** The name operand of $GLOBALS[name]: fetched when the access runs, after the name is computed. */
        Expr globalName(Ast dim) {
            check(dim.get("dim") != null, dim, "append");
            Expr key = expr(dim.get("dim"), false);
            return key instanceof Read || key instanceof Literal ? key : hold(key);
        }

        void append(List<Statement> code, Ast n) {
            if (n.is("AST_STMT_LIST")) {
                for (Object child : n.children()) if (!literalStatement(child)) append(code,node(child));
            } else if (extended && n.is("AST_ASSIGN") && n.node("var") != null && n.node("var").is("AST_ARRAY")) {
                if (listHasRefs(n.node("var"))) refDestructure(code, n);
                else code.addAll(destructure(n));
            } else if (extended && n.is("AST_CONST_DECL")) {
                // const NAME = value; declares as define("ns\NAME", value) does (ZEND_DECLARE_CONST); a #[\Deprecated]
                // one then registers its deprecation (B1RequestContext.classConstant's "#deprecated")
                String deprecated = null;
                for (Object child : n.children()) {
                    Ast element = node(child);
                    if (!element.is("AST_ATTRIBUTE_LIST")) continue;
                    Ast holder = new Ast("AST_CONST_DECL", 0, n.line, n.endLine, null, java.util.Map.of("attributes", element));
                    for (Attribute a : attributesB1(holder, TARGET_CONST, 0, null, at(n), 0, null)) {
                        if (a.is("deprecated")) deprecated = Attribute.suffix(List.of(a), "deprecated");
                    }
                }
                for (Object child : n.children()) {
                    Ast element = node(child);
                    if (element.is("AST_ATTRIBUTE_LIST")) continue;
                    checkConstValue(element.get("value"));
                    code.add(statement(defineCall(element)));
                    if (deprecated != null) {
                        ReleaseTemps none = new ReleaseTemps(List.of());
                        code.add(new Region(at(element), new Evaluate(new ClassConstant(new Literal(names.declared(name(element))),
                                "#deprecated" + deprecated)), none, none));
                    }
                }
            } else code.add(statement(n));
        }

        /** [&$a, [&$b]] = $place: zend_compile_assign's list with references. The source must be a variable or a
         * call; B1 takes a plain place (a variable, property, static property or dimension chain of literal keys
         * and variables) and assigns each target in order from its own element of that place: a reference
         * (ZEND_ASSIGN_REF of FETCH_LIST_W) or a value, as the list says. */
        void refDestructure(List<Statement> code, Ast n) {
            Ast list = n.node("var");
            Object source = n.get("expr");
            refuseNullsafeList(list, source, n);
            if (!(source instanceof Ast place && (place.is("AST_VAR") || place.is("AST_DIM") || place.is("AST_PROP")
                    || place.is("AST_NULLSAFE_PROP") || place.is("AST_STATIC_PROP") || place.is("AST_CALL")
                    || place.is("AST_METHOD_CALL") || place.is("AST_NULLSAFE_METHOD_CALL") || place.is("AST_STATIC_CALL"))))
                throw new PhpCompileFatal("Cannot assign reference to non referenceable value", at(n), "#0 {main}");
            check(plainPlace(source), n, "by-reference destructuring");
            Set<String> written = new java.util.HashSet<>();
            refTargets(list, written);
            check(!written.contains(rootVariable((Ast) source)), n, "by-reference destructuring");
            unpackRefs(list, (Ast) source, code);
        }
        /** A place whose repeated evaluation has no effect: the variables and literals it is made of. */
        boolean plainPlace(Object value) {
            if (!(value instanceof Ast a)) return value == null || value instanceof String || value instanceof Long;
            return switch (a.kind) {
                case "AST_VAR" -> a.get("name") instanceof String name && !name.equals("this") && !name.equals("GLOBALS");
                case "AST_DIM" -> a.get("dim") != null && plainPlace(a.get("expr")) && (a.get("dim") instanceof String
                        || a.get("dim") instanceof Long || a.get("dim") instanceof Ast k && k.is("AST_VAR") && plainPlace(k));
                case "AST_PROP" -> a.get("prop") instanceof String && (a.get("expr") instanceof Ast e && e.is("AST_VAR")
                        && e.get("name") instanceof String vn && (vn.equals("this") || plainPlace(e)) || plainPlace(a.get("expr")));
                case "AST_STATIC_PROP" -> a.get("prop") instanceof String && a.node("class") != null && a.node("class").is("AST_NAME");
                default -> false;
            };
        }
        private String rootVariable(Ast place) {
            Ast root = place;
            while (root != null && !root.is("AST_VAR") && !root.is("AST_STATIC_PROP")) root = root.node("expr");
            return root != null && root.is("AST_VAR") && root.get("name") instanceof String name ? name : "";
        }
        /** The variables a list assigns (nested lists too), by name. */
        private void refTargets(Ast list, Set<String> names) {
            for (Object item : list.children()) if (item instanceof Ast e && e.node("value") != null) {
                Ast target = e.node("value");
                if (target.is("AST_ARRAY")) refTargets(target, names);
                else if (target.is("AST_VAR") && target.get("name") instanceof String name) names.add(name);
            }
        }
        private void unpackRefs(Ast list, Ast place, List<Statement> code) {
            boolean keyed = false, positional = false;
            for (Object item : list.children()) if (item instanceof Ast e) {
                if (e.get("key") == null) positional = true; else keyed = true;
            }
            if (!keyed && !positional) throw new PhpCompileFatal("Cannot use empty list", at(list), "#0 {main}");
            if (keyed && positional)
                throw new PhpCompileFatal("Cannot mix keyed and unkeyed array entries in assignments", at(list), "#0 {main}");
            long index = 0;
            for (Object item : list.children()) {
                if (item == null) { index++; continue; }
                Ast e = node(item);
                check(e.is("AST_ARRAY_ELEM") && (e.flags == 0 || e.flags == 1), e, "by-reference destructuring");
                Object key = e.get("key") != null ? e.get("key") : (Object) index++;
                check(key instanceof String || key instanceof Long, e, "by-reference destructuring");
                Ast target = e.node("value");
                check(target != null, e, "destructuring target");
                Ast element = new Ast("AST_DIM", 0, e.line, e.line, null, java.util.Map.of("expr", place, "dim", key));
                if (target.is("AST_ARRAY")) unpackRefs(target, element, code);
                else if (e.flags == 1) {
                    if (target.is("AST_VAR") && "GLOBALS".equals(target.get("name")))
                        throw new PhpCompileFatal("$GLOBALS can only be modified using the $GLOBALS[$name] = $value syntax",
                                at(e), "#0 {main}");
                    code.add(statement(new Ast("AST_ASSIGN_REF", 0, e.line, e.line, null, java.util.Map.of("var", target, "expr", element))));
                } else code.add(statement(new Ast("AST_ASSIGN", 0, e.line, e.line, null, java.util.Map.of("var", target, "expr", element))));
            }
        }

        /** Destructuring sources are operands, never entries in the PHP symbol table. */
        List<Statement> destructure(Ast n) {
            if (extended) refuseNullsafeList(n.node("var"), n.get("expr"), n);
            beginOperands();
            int source = reserve(TempKind.VALUE);
            Expr value = expr(n.get("expr"), false);
            ReleaseTemps cleanup = new ReleaseTemps(List.copyOf(releases));
            List<Statement> out = new ArrayList<>();
            out.add(new Region(at(n), new Evaluate(new StoreTemp(source, value)), cleanup,
                    sourceCleanup(cleanup, List.of(source))));
            unpack(n.node("var"), source, List.of(source), out);
            out.add(releaseSource(n, source));
            return out;
        }
        ReleaseTemps sourceCleanup(ReleaseTemps cleanup, List<Integer> sources) {
            List<ReleaseTemp> slots = new ArrayList<>(cleanup.slots());
            for (int id : sources.reversed()) slots.add(new ReleaseTemp(id));
            return new ReleaseTemps(List.copyOf(slots));
        }
        Region releaseSource(Ast at, int source) {
            ReleaseTemps cleanup = new ReleaseTemps(List.of(new ReleaseTemp(source)));
            return new Region(at(at), new Evaluate(new Literal(null)), cleanup, cleanup);
        }
        /** Assign each target in order; an exceptional edge releases all enclosing list operands. */
        void unpack(Ast list, int source, List<Integer> sources, List<Statement> out) {
            boolean keyed = false, positional = false;
            for (Object item : list.children()) if (item instanceof Ast e) {
                if (e.get("key") == null) positional = true; else keyed = true;
            }
            if (!keyed && !positional) throw new PhpCompileFatal("Cannot use empty list", at(list), "#0 {main}");
            if (keyed && positional)
                throw new PhpCompileFatal("Cannot mix keyed and unkeyed array entries in assignments", at(list), "#0 {main}");
            long index = 0;
            for (Object item : list.children()) {
                if (item == null) { index++; continue; }
                Ast e = node(item);
                check(e.is("AST_ARRAY_ELEM") && e.flags == 0, e, "by-reference destructuring");
                Object key = e.get("key") != null ? e.get("key") : (Object) index++;
                Ast target = e.node("value");
                check(target != null, e, "destructuring target");
                Ast fetch = new Ast("B1_LIST", 0, e.line, e.line, null, java.util.Map.of("temp", (long) source, "key", key));
                if (target.is("AST_ARRAY")) {
                    int inner = reserve(TempKind.VALUE);
                    beginOperands();
                    Expr fetched = expr(fetch, false);
                    ReleaseTemps cleanup = new ReleaseTemps(List.copyOf(releases));
                    List<Integer> nested = new ArrayList<>(sources);
                    nested.add(inner);
                    out.add(new Region(at(e), new Evaluate(new StoreTemp(inner, fetched)), cleanup, sourceCleanup(cleanup, nested)));
                    unpack(target, inner, nested, out);
                    Region release = releaseSource(e, inner);
                    out.add(new Region(release.at(), release.action(), release.normal(), sourceCleanup(release.exceptional(), sources)));
                } else {
                    Region assignment = (Region) statement(new Ast("AST_ASSIGN", 0, e.line, e.line, null,
                            java.util.Map.of("var", target, "expr", fetch)));
                    out.add(new Region(assignment.at(), assignment.action(), assignment.normal(), sourceCleanup(assignment.exceptional(), sources)));
                }
            }
        }
        /** Expression-context array destructuring ([$a, $b] = $rhs used as a value): evaluates $rhs, unpacks, yields $rhs. */
        Expr destructureExpr(Ast n) {
            refuseNullsafeList(n.node("var"), n.get("expr"), n);
            List<StoreTemp> steps = new ArrayList<>();
            int source = reserve(TempKind.VALUE);
            releases.add(new ReleaseTemp(source));
            steps.add(new StoreTemp(source, expr(n.get("expr"), false)));
            unpackExpr(n.node("var"), source, steps);
            return new Prepared(List.copyOf(steps), new LoadTemp(source));
        }
        void unpackExpr(Ast list, int source, List<StoreTemp> steps) {
            boolean keyed = false, positional = false;
            for (Object item : list.children()) if (item instanceof Ast e) {
                if (e.get("key") == null) positional = true; else keyed = true;
            }
            if (!keyed && !positional) throw new PhpCompileFatal("Cannot use empty list", at(list), "#0 {main}");
            if (keyed && positional)
                throw new PhpCompileFatal("Cannot mix keyed and unkeyed array entries in assignments", at(list), "#0 {main}");
            long index = 0;
            for (Object item : list.children()) {
                if (item == null) { index++; continue; }
                Ast e = node(item);
                check(e.is("AST_ARRAY_ELEM") && e.flags == 0, e, "by-reference destructuring");
                Object key = e.get("key") != null ? e.get("key") : (Object) index++;
                Ast target = e.node("value");
                check(target != null, e, "destructuring target");
                Ast fetch = new Ast("B1_LIST", 0, e.line, e.line, null, java.util.Map.of("temp", (long) source, "key", key));
                if (target.is("AST_ARRAY")) {
                    int inner = reserve(TempKind.VALUE);
                    releases.add(new ReleaseTemp(inner));
                    steps.add(new StoreTemp(inner, expr(fetch, false)));
                    unpackExpr(target, inner, steps);
                } else {
                    Ast assign = new Ast("AST_ASSIGN", 0, e.line, e.line, null,
                            java.util.Map.of("var", target, "expr", fetch));
                    Expr written = expr(assign, false);
                    if (written instanceof StoreTemp st) {
                        steps.add(st);
                    } else {
                        int slot = reserve(TempKind.VALUE);
                        releases.add(new ReleaseTemp(slot));
                        steps.add(new StoreTemp(slot, written));
                    }
                }
            }
        }
        /** const NAME = value as the call define("ns\NAME", value). */
        Ast defineCall(Ast element) {
            String constant = foldNamespace(names.declared(name(element)));
            Ast callee = new Ast("AST_NAME", 0, element.line, element.line, null, java.util.Map.of("name", "define"));
            Ast args = new Ast("AST_ARG_LIST", 0, element.line, element.line, java.util.Arrays.asList(constant, element.get("value")), null);
            return new Ast("AST_CALL", 0, element.line, element.line, null, java.util.Map.of("expr", callee, "args", args));
        }

        List<Statement> statements(Ast list) {
            var code = new ArrayList<Statement>();
            for (Object item : list.children()) if (!literalStatement(item)) append(code,node(item));
            return List.copyOf(exposeLabels(code));
        }

        // A label inside an if is a legal entry from outside it. Give these branches explicit
        // continuation labels at their containing scope so both backends can enter them.
        ArrayList<Statement> exposeLabels(List<Statement> code) {
            var flat = new ArrayList<Statement>();
            for (Statement stmt : code) {
                if (stmt instanceof Branch b) {
                    var yes = exposeLabels(b.yes());
                    var no = exposeLabels(b.no());
                    if (yes.stream().anyMatch(Mark.class::isInstance) || no.stream().anyMatch(Mark.class::isInstance)) {
                        String otherwise = "#else" + labels++, end = "#end" + labels++;
                        flat.add(new Branch(b.test(), List.of(), List.of(new Jump(otherwise))));
                        flat.addAll(yes);
                        flat.add(new Jump(end));
                        flat.add(new Mark(otherwise));
                        flat.addAll(no);
                        flat.add(new Mark(end));
                        continue;
                    }
                }
                flat.add(stmt);
            }
            return flat;
        }

        Test test(Ast n, Object value) {
            beginOperands();
            Expr result = expr(value, false);
            return new Test(at(n), result, new ReleaseTemps(List.copyOf(releases)));
        }

        Statement branch(Ast n, int index) {
            Ast part = node(n.child(index));
            Test condition = test(part, part.get("cond") == null ? true : part.get("cond"));
            var yes = statements(part.node("stmts"));
            var no = index + 1 < n.size() ? List.of(branch(n, index + 1)) : List.<Statement>of();
            return new Branch(condition, yes, no);
        }

        List<Statement> optionalList(Ast n) { return n == null ? List.of() : statements(n); }

        Statement switchStatement(Ast n) {
            // Dispatch once, then enter the selected arm. Literal cases use PHP's loose comparison.
            // A one-iteration loop provides the switch break target, including nested break levels.
            int subject = local("#switch" + labels++);
            beginOperands();
            Action save = new Write(subject,expr(n.get("cond"),false));
            var cleanup = new ReleaseTemps(List.copyOf(releases));
            var none = new ReleaseTemps(List.of());
            var body = new ArrayList<Statement>();
            var arms = new ArrayList<Statement>();
            String done = "#switchEnd" + labels++, otherwise = done;
            for (Object item : n.node("stmts").children()) {
                Ast arm = node(item);
                String label = "#case" + labels++;
                if (arm.get("cond") == null) otherwise = label;
                else body.add(new Branch(caseTest(arm, subject, none), List.of(new Jump(label)), List.of()));
                arms.add(new Mark(label));
                arms.add(new Region(at(arm),new Unset(new Read(subject),null),none,none));
                arms.addAll(statements(arm.node("stmts")));
            }
            body.add(new Jump(otherwise));
            body.addAll(arms);
            body.add(new Mark(done));
            body.add(new Region(at(n),new Unset(new Read(subject),null),none,none));
            body.add(new LoopExit(false,1));
            // continue targeting a switch emits a compiler diagnostic and is declined at file entry.
            return new Loop(List.of(new Region(at(n),save,cleanup,cleanup)),new Test(at(n),new Literal(true),none),List.of(),body);
        }

        /** A case label compared loosely with the subject: a literal, or at the B1 level any expression, evaluated when
         * the dispatch reaches it. */
        Test caseTest(Ast arm, int subject, ReleaseTemps none) {
            try {
                return new Test(at(arm), new Binary(Operator.EQ, new Read(subject), scalar(arm.get("cond"), "case label")), none);
            } catch (UnsupportedIr notLiteral) {
                if (!extended) throw notLiteral;
                beginOperands();
                Expr label = binaryOperand(expr(arm.get("cond"), false));
                return new Test(at(arm), new Binary(Operator.EQ, new Read(subject), label), new ReleaseTemps(List.copyOf(releases)));
            }
        }

        /** B1 level: catch clauses in order, each with one or more types (A|B) and an optional variable. One
         * single-type clause with a variable is a TryCatch of that type; otherwise the TryCatch takes every
         * Throwable into a hidden CV and dispatches by instanceof, rethrowing what no clause matches. Catch
         * types do not autoload (a missing class matches nothing). */
        List<Statement> catches(Ast n, List<Statement> protectedBody) {
            Ast catches = n.node("catches");
            ReleaseTemps none = new ReleaseTemps(List.of());
            if (catches.size() == 1) {
                Ast handler = node(catches.child(0));
                Ast types = handler.node("class");
                if (types.size() == 1 && handler.node("var") != null) {
                    String type = className(node(types.child(0)));
                    return List.of(new TryCatch(labels++, at(n), protectedBody, type,
                            local(name(handler.node("var"))), statements(handler.node("stmts"))));
                }
            }
            int hidden = local("#caught" + labels++);
            List<Statement> dispatch = List.of(new Region(at(n), new Raise(new Read(hidden)), none, none));
            for (int i = catches.size() - 1; i >= 0; i--) {
                Ast handler = node(catches.child(i));
                Expr test = null;
                for (Object t : handler.node("class").children()) {
                    Expr match = new InstanceOf(new Read(hidden), className(node(t)));
                    test = test == null ? match : new Binary(Operator.OR, test, match);
                }
                List<Statement> yes = new ArrayList<>();
                if (handler.node("var") != null)
                    yes.add(new Region(at(handler), new Write(local(name(handler.node("var"))), new Read(hidden)), none, none));
                yes.add(new Region(at(handler), new Unset(new Read(hidden), null), none, none));
                yes.addAll(statements(handler.node("stmts")));
                dispatch = List.of(new Branch(new Test(at(handler), test, none), List.copyOf(yes), dispatch));
            }
            return List.of(new TryCatch(labels++, at(n), protectedBody, "Throwable", hidden, dispatch));
        }

        StaticProperty staticProperty(Ast n) { return staticProperty(n, false); }
        StaticProperty staticProperty(Ast n, boolean quiet) {
            Ast cls = n.node("class");
            if (!extended) {
                check(cls != null && cls.is("AST_NAME") && n.get("prop") instanceof String, n, "dynamic");
                String name = "self".equalsIgnoreCase(name(cls)) ? owner : className(cls);
                check(name != null, n, "self outside class");
                return new StaticProperty(name, (String) n.get("prop"));
            }
            String ownerName = null;
            Expr dynOwner = null;
            if (cls != null && cls.is("AST_NAME")) {
                ownerName = classRef(cls, owner, scopeKnown());
            } else if (cls != null) {
                dynOwner = operand(expr(cls, false));
            } else {
                dynOwner = operand(literalClass(n));
            }
            String propName = null;
            Expr dynProp = null;
            if (n.get("prop") instanceof String s) {
                propName = s;
            } else {
                dynProp = operand(expr(n.get("prop"), false));
            }
            return new StaticProperty(ownerName, dynOwner, propName, dynProp, quiet);
        }

        Statement statement(Ast n) {
            if (extended && n.is("AST_FUNC_DECL")) {
                // a declaration in a block or a function body is declared when it runs (ZEND_DECLARE_FUNCTION)
                boolean outerTrait = traitBody;
                List<PropertyDef> outerPromoted = promotedProps;
                String outerParent = parentOfBody;
                traitBody = false;
                promotedProps = null;
                parentOfBody = null;
                try {
                    int id = function(n, null);
                    return new FunctionDeclaration(id, functions.get(id).name(), at(n));
                } finally {
                    traitBody = outerTrait;
                    promotedProps = outerPromoted;
                    parentOfBody = outerParent;
                }
            }
            if (extended && n.is("AST_CLASS")) {
                classDeclB1(n);
                IrClass cls = classes.getLast();
                return new ClassDeclaration(cls.id(), cls.name(), cls.at());
            }
            switch (n.kind) {
                case "AST_IF": return branch(n, 0);
                case "AST_SWITCH": return switchStatement(n);
                case "AST_LABEL": return new Mark(name(n));
                case "AST_GOTO": return new Jump(n.text("label"));
                case "AST_BREAK", "AST_CONTINUE": {
                    Object depth = n.get("depth");
                    check(depth == null || depth instanceof Long level && level > 0 && level <= Integer.MAX_VALUE, n, "depth");
                    return new LoopExit(n.is("AST_CONTINUE"), depth == null ? 1 : Math.toIntExact((Long) depth));
                }
                case "AST_DO_WHILE": {
                    var cond = test(n,n.get("cond"));
                    int first = local("#first" + labels++);
                    var none = new ReleaseTemps(List.of());
                    var init = new Region(at(n),new Write(first,new Literal(true)),none,none);
                    var code = new ArrayList<Statement>();
                    code.add(new Region(at(n),new Write(first,new Literal(false)),none,none));
                    code.addAll(statements(n.node("stmts")));
                    return new Loop(List.of(init),new Test(at(n),new Binary(Operator.OR,new Read(first),cond.value()),cond.cleanup()),List.of(),code);
                }
                case "AST_WHILE": return new Loop(List.of(), test(n, n.get("cond")), List.of(), statements(n.node("stmts")));
                case "AST_FOR": {
                    Ast cond = n.node("cond");
                    check(cond == null || cond.size() <= 1, n, "comma condition");
                    return new Loop(optionalList(n.node("init")), test(n, cond == null || cond.size() == 0 ? true : cond.child(0)),
                            optionalList(n.node("loop")), statements(n.node("stmts")));
                }
                case "AST_FOREACH": {
                    Ast value = n.node("value"), key = n.node("key");
                    if (extended) {
                        if (nullsafeTarget(value) || nullsafeTarget(key))
                            throw new PhpCompileFatal("Can't use nullsafe operator in write context", at(n), "#0 {main}");
                    }
                    if (extended && value.is("AST_REF")) {
                        // FE_RESET_RW: the source place is fetched for writing; each element becomes a reference.
                        Ast target = value.node("var");
                        check(target != null && target.is("AST_VAR") && !"this".equals(name(target))
                                && (key == null || key.is("AST_VAR")), n, "by-reference target");
                        beginOperands();
                        Expr source = expr(n.get("expr"), false);
                        if (source instanceof StoreTemp stored && addressable(stored.value())) source = stored.value();
                        if (!addressable(source) && !(source instanceof StoreTemp)) source = owned(source);
                        Test test = new Test(at(n), new ByReference(source), new ReleaseTemps(List.copyOf(releases)));
                        return new Each(test, reserve(TempKind.VALUE), key == null ? -1 : local(name(key)),
                                local(name(target)), statements(n.node("stmts")));
                    }
                    if (extended && value.is("AST_ARRAY")) {
                        // foreach ($rows as [$a, $b]): each element goes to a hidden CV the targets are assigned from
                        if (key != null && !key.is("AST_VAR")) throw unsupported(n, "key target " + key.kind);
                        Test source = test(n, n.get("expr"));
                        int iterator = reserve(TempKind.VALUE);
                        int keyLocal = key == null ? -1 : local(name(key));
                        int hidden = local("#each" + labels++);
                        List<Statement> body = new ArrayList<>();
                        int operand = reserve(TempKind.VALUE);
                        ReleaseTemps none = new ReleaseTemps(List.of());
                        ReleaseTemps fail = sourceCleanup(none, List.of(operand));
                        body.add(new Region(at(n), new Evaluate(new StoreTemp(operand, new Read(hidden))), none, fail));
                        body.add(new Region(at(n), new Unset(new Read(hidden), null), none, fail));
                        unpack(value, operand, List.of(operand), body);
                        body.add(releaseSource(n, operand));
                        body.addAll(statements(n.node("stmts")));
                        return new Each(source, iterator, keyLocal, hidden, List.copyOf(body));
                    }
                    if (!value.is("AST_VAR")) throw unsupported(n, value.is("AST_ARRAY") ? "destructuring"
                            : value.is("AST_REF") ? "by reference" : "value target " + value.kind);
                    if (key != null && !key.is("AST_VAR")) throw unsupported(n, "key target " + key.kind);
                    return new Each(test(n, n.get("expr")), reserve(TempKind.VALUE),
                            key == null ? -1 : local(name(key)), local(name(value)), statements(n.node("stmts")));
                }
            }
            if (n.is("AST_TRY")) {
                Ast catches = n.node("catches");
                var protectedBody = statements(n.node("try"));
                if (extended && catches != null && catches.size() > 0) {
                    protectedBody = catches(n, protectedBody);
                    return n.node("finally") == null ? protectedBody.getFirst() : new Finally(protectedBody, statements(n.node("finally")), reserve(TempKind.VALUE));
                }
                check(catches == null || catches.size() <= 1, n, "several catches");
                if (catches != null && catches.size() > 0) {
                    Ast handler = node(catches.child(0));
                    Ast types = handler.node("class");
                    check(types.size() == 1, handler, "several types");
                    check(handler.node("var") != null, handler, "no variable");
                    String type = className(node(types.child(0)));
                    // ArithmeticError (B1 raises it for negative shifts) and JsonException (the shared JsonCore's) are
                    // caught at the B1 level only, as is mysqli_sql_exception (the shared MysqlCore's).
                    if (!(Set.of("exception", "throwable", "error", "typeerror", "argumentcounterror","divisionbyzeroerror","parseerror","compileerror","valueerror","fibererror","closedgeneratorexception").contains(AsciiCase.lower(type))
                            || extended && Set.of("arithmeticerror", "jsonexception", "mysqli_sql_exception").contains(AsciiCase.lower(type)))) throw unsupported(handler, "class", type);
                    protectedBody = List.of(new TryCatch(labels++, at(n), protectedBody, type,
                            local(name(handler.node("var"))), statements(handler.node("stmts"))));
                }
                return n.node("finally") == null ? protectedBody.getFirst() : new Finally(protectedBody, statements(n.node("finally")), reserve(TempKind.VALUE));
            }
            beginOperands();
            Action action = switch (n.kind) {
                case "AST_ASSIGN_REF" -> assignRefAction(n);
                case "AST_GLOBAL" -> new Global(local(name(n.node("var"))));
                case "AST_STATIC" -> {
                    // Function, method and closure statics (a closure's are per closure object); a file's (B1: the unit's
                    // body, whose statics are its own, ZEND_BIND_STATIC of the pseudo-main op_array).
                    if (!(extended && n.node("var").is("AST_VAR")))
                        throw unsupported(n, !extended ? null : "dynamic");
                    if (!staticNames.add(name(n.node("var"))))
                        throw new PhpCompileFatal("Duplicate declaration of static variable $" + name(n.node("var")), at(n), "#0 {main}");
                    int id = local(name(n.node("var")));
                    yield new StaticVar(id, n.get("default") == null ? null : expr(n.get("default"), false));
                }
                case "AST_UNSET" -> {
                    Ast place = n.node("var");
                    if (extended) refuseNullsafeTarget(place, n);
                    if (extended && place.is("AST_VAR") && place.get("name") instanceof String unsetName) {
                        // zend_compile_unset: both are compile-time errors, however the unit is run
                        if (unsetName.equals("this")) throw new PhpCompileFatal("Cannot unset $this", at(n), "#0 {main}");
                        if (unsetName.equals("GLOBALS")) throw new PhpCompileFatal(
                                "$GLOBALS can only be modified using the $GLOBALS[$name] = $value syntax", at(n), "#0 {main}");
                    }
                    if (place.is("AST_VAR")) yield new Unset(expr(place,false), null);
                    if (place.is("AST_DIM") && globalsVar(place.get("expr"))) yield new Unset(new GlobalVar(globalName(place), false), null);
                    if (extended && place.is("AST_PROP")) {
                        // ZEND_UNSET_OBJ: the receiver, then the name.
                        Expr recv = receiver(place);
                        if (place.get("prop") instanceof String prop) yield new Unset(new Property(recv, prop), null);
                        yield new Unset(new NamedProperty(delayable(recv) ? recv : hold(recv), expr(place.get("prop"),false), false), null);
                    }
                    if (extended && place.is("AST_STATIC_PROP")) yield new Unset(staticProperty(place), null);
                    if (extended && place.is("AST_DIM") && place.get("dim") != null && place.node("expr") != null
                            && (place.node("expr").is("AST_DIM") || place.node("expr").is("AST_STATIC_PROP"))) {
                        // FETCH_DIM_UNSET: containers on the path are separated but never created.
                        Expr root = expr(place.get("expr"),false);
                        check(addressable(root),place,"unset");
                        yield new Unset(root,expr(place.get("dim"),false));
                    }
                    check(place.is("AST_DIM") && (place.node("expr").is("AST_VAR") || place.node("expr").is("AST_PROP")) && place.get("dim") != null,place,"unset");
                    yield new Unset(expr(place.get("expr"),false),expr(place.get("dim"),false));
                }
                case "AST_ECHO" -> new Echo(expr(n.get("expr"), false));
                // print as a statement: ZEND_ECHO, its result 1 unused
                case "AST_PRINT" -> extended ? new Echo(expr(n.get("expr"), false)) : new Evaluate(expr(n, false));
                case "AST_RETURN" -> {
                    if (checkedReturn()) {
                        check(n.get("expr") != null,n,"missing value");
                        yield new Return(new CheckedReturn(expr(n.get("expr"),false),false));
                    }
                    check(!"void".equals(returnType) || n.get("expr") == null,n,"value from void");
                    yield new Return(expr(n.get("expr"),false));
                }
                case "AST_THROW" -> new Raise(expr(n.get("expr"), false));
                case "AST_ASSIGN" -> assignAction(n, false);
                case "AST_CALL", "AST_METHOD_CALL", "AST_STATIC_CALL", "AST_NEW", "AST_NULLSAFE_METHOD_CALL" ->
                        extended && deepestNullsafe(n) != null
                                ? new Evaluate(nullsafeChain(n, deepestNullsafe(n), false, false, false))
                                : new Evaluate(call(n, false, false));
                case "AST_UNARY_OP" -> {
                    if (extended && n.flags == 260 && n.get("expr") instanceof Ast inner
                            && (inner.is("AST_CALL") || inner.is("AST_METHOD_CALL") || inner.is("AST_STATIC_CALL")
                                    || inner.is("AST_NEW") || inner.is("AST_NULLSAFE_METHOD_CALL"))) {
                        check(!Ast.containsYield(inner), n, "@ around yield");
                        yield new Evaluate(new Silence(deepestNullsafe(inner) != null
                                ? nullsafeChain(inner, deepestNullsafe(inner), false, false, false)
                                : call(inner, false, false)));
                    }
                    yield new Evaluate(expr(n, false));
                }
                case "AST_ASSIGN_OP" -> {
                    Ast place = n.node("var");
                    if (extended) refuseNullsafeTarget(place, n);
                    if (n.flags == 260) {
                        if (extended) yield new Evaluate(coalesceAssign(n));
                        if (!(place.is("AST_DIM") && place.node("expr") != null && place.node("expr").is("AST_VAR")
                                && place.get("dim") != null)) throw unsupported(n, "??= on " + placeKind(place));
                        yield new CoalesceDim(local(name(place.node("expr"))),hold(expr(place.get("dim"),false)),
                                hold(expr(n.get("expr"),false)));
                    }
                    if (extended && !place.is("AST_VAR")) yield new Evaluate(updatePlace(n));
                    if (!place.is("AST_VAR")) throw unsupported(n, form(n) + " on " + placeKind(place));
                    check(n.flags == 1 || n.flags == 8 || extended && n.flags >= 1 && n.flags <= 12, n);
                    int id = local(name(place));
                    if (extended) yield new Evaluate(new Update(id,
                            new Binary(operator(n), new Read(id), expr(n.get("expr"), false))));
                    yield new Write(id, new Binary(operator(n), new Read(id), expr(n.get("expr"), false)));
                }
                default -> new Evaluate(expr(n, false));
            };
            var cleanup = new ReleaseTemps(List.copyOf(releases));
            return new Region(at(n), action, cleanup, cleanup);
        }

        /** Lowers an AST_ASSIGN_REF statement or expression into Bind (var = &addressable) or BindRef (B1 general). */
        Action assignRefAction(Ast n) {
            Ast dest = n.node("var");
            if (extended) {
                if (dest != null && dest.is("AST_NULLSAFE_METHOD_CALL"))
                    throw new PhpCompileFatal("Can't use method return value in write context", at(n), "#0 {main}");
                if (deepestNullsafe(dest) != null)
                    throw new PhpCompileFatal("Can't use nullsafe operator in write context", at(n), "#0 {main}");
                if (deepestNullsafe(n.get("expr")) != null)
                    throw new PhpCompileFatal("Cannot take reference of a nullsafe chain", at(n), "#0 {main}");
            }
            if (!extended) {
                Expr source = expr(n.get("expr"), false);
                if (!dest.is("AST_VAR")) throw unsupported(n, "to " + dest.kind);
                check(addressable(source), n, "from a value");
                return new Bind(local(name(dest)), source);
            }
            if (dest.is("AST_VAR")) {
                check(!"this".equals(dest.get("name")), n, "to $this");
                Expr source = refSource(n.get("expr"));
                if (!(dest.get("name") instanceof String)) return new BindRef(expr(dest, false), source);
                if (addressable(source)) return new Bind(local(name(dest)), source);
                return new BindRef(new Read(local(name(dest))), source);
            }
            Expr target;
            if (dest.is("AST_PROP")) {
                Expr recv = receiver(dest);
                if (dest.get("prop") instanceof String propName) {
                    target = new Property(delayable(recv) ? recv : hold(recv), propName);
                } else {
                    target = new NamedProperty(delayable(recv) ? recv : hold(recv), operand(expr(dest.get("prop"), false)), false);
                }
            } else if (dest.is("AST_STATIC_PROP")) {
                target = staticProperty(dest);
            } else if (dest.is("AST_DIM")) {
                if (globalsVar(dest.get("expr"))) {
                    target = new GlobalVar(globalName(dest), false);
                } else if (dest.get("dim") == null) {
                    Expr base = expr(dest.get("expr"), false);
                    check(addressable(base), dest, "append");
                    target = new Dim(base, null, false);
                } else {
                    target = dim(dest, false);
                }
            } else {
                throw unsupported(n, "to " + dest.kind);
            }
            Expr source = refSource(n.get("expr"));
            return new BindRef(target, source);
        }

        /** The source of =&: an appended element ($a[], ...[k][]) is a new element's place (FETCH_DIM_W, no key). */
        Expr refSource(Object rhs) {
            // a new element of a temporary (&foo()[]) is declined, as appendPlace declines it
            return rhs instanceof Ast dim && dim.is("AST_DIM") && dim.get("dim") == null ? appendPlace(dim) : expr(rhs, false);
        }

        /**
         * $a[] where PHP fetches for writing or as a function argument (FETCH_DIM_W / FETCH_DIM_FUNC_ARG with no key):
         * the place of a new element. Sent by value it is "Cannot use [] for reading" (an Error when the call runs).
         */
        Expr appendPlace(Ast dim) {
            Expr base = expr(dim.get("expr"), false);
            check(addressable(base), dim, "append");
            return new Dim(base, null, false);
        }

        /** A call's argument: $a[] is the new element's place, anything else the operand. */
        Expr argument(Object arg) {
            return extended && arg instanceof Ast dim && dim.is("AST_DIM") && dim.get("dim") == null
                    ? appendPlace(dim) : expr(arg, true);
        }

        /** Lowers an AST_ASSIGN target into its write Action (shared by statement and expression forms). */
        Action assignAction(Ast n, boolean asValue) {
            Ast place = n.node("var");
            if (extended) refuseNullsafeTarget(place, n);
            if (place.is("AST_STATIC_PROP")) return new WriteStatic(staticProperty(place), expr(n.get("expr"), false));
            if (extended && place.is("AST_VAR") && !(place.get("name") instanceof String))
                return new WriteGlobal(operand(expr(place.get("name"), false)), expr(n.get("expr"), false), true);
            if (place.is("AST_VAR")) return new Write(local(name(place)), expr(n.get("expr"), false));
            if (place.is("AST_DIM")) {
                List<Ast> path = new ArrayList<>();
                while (place != null && place.is("AST_DIM")) { path.addFirst(place); place = place.node("expr"); }
                if (globalsVar(place)) {
                    // $GLOBALS[name] = value: the name, the value, then the global (FETCH_W global) is assigned
                    Expr global = globalName(path.removeFirst());
                    if (path.isEmpty()) return new WriteGlobal(global, expr(n.get("expr"), false));
                    List<Expr> keys = new ArrayList<>();
                    for (Ast dim : path) keys.add(dim.get("dim") == null ? null : expr(dim.get("dim"), false));
                    return new WriteDim(new GlobalVar(global, false), java.util.Collections.unmodifiableList(keys), hold(expr(n.get("expr"), false)));
                }
                if (!(place != null && (place.is("AST_VAR") || place.is("AST_PROP") || place.is("AST_STATIC_PROP")
                        || extended && (place.is("AST_CALL") || place.is("AST_METHOD_CALL") || place.is("AST_STATIC_CALL")))))
                    throw unsupported(n, (asValue ? "result used, " : "") + "to AST_DIM of " + (place == null ? "a value" : place.kind));
                Expr root = expr(place, false);
                List<Expr> keys = new ArrayList<>();
                for (Ast dim : path) keys.add(dim.get("dim") == null ? null : expr(dim.get("dim"), false));
                return new WriteDim(root, java.util.Collections.unmodifiableList(keys), hold(expr(n.get("expr"), false)));
            }
            // [$a, $b] = ... and list(...) = ... are AST_ARRAY places.
            if (!place.is("AST_PROP")) throw unsupported(n, asValue ? "result used, to " + place.kind
                    : place.is("AST_ARRAY") ? "destructuring" : "to " + place.kind);
            if (!(place.get("prop") instanceof String)) {
                // ZEND_ASSIGN_OBJ: a receiver or name computed before the value is owned by a temporary, so
                // the value's side effects cannot free it; CVs and chains of them are fetched after the value.
                Expr recv = receiver(place), propName = expr(place.get("prop"), false);
                return new WriteNamedProperty(delayable(recv) ? recv : hold(recv), delayable(propName) ? propName : hold(propName),
                        expr(n.get("expr"), false));
            }
            Expr recv = receiver(place);
            if (asValue && !delayable(recv)) recv = hold(recv);
            return new WriteProperty(recv, (String) place.get("prop"), expr(n.get("expr"), false));
        }

        /** Whether a property receiver can be fetched lazily (quietly then for writing) without duplicating calls. */
        private boolean simplePropReceiver(Ast node) {
            if (node == null) return false;
            if (node.is("AST_VAR")) return !globalsVar(node);
            return node.is("AST_PROP") && node.get("prop") instanceof String && simplePropReceiver(node.node("expr"));
        }

        /** B1 level: {@code place ??= value} on var, property, static property, global or dim chain. */
        Expr coalesceAssign(Ast n) {
            Ast place = n.node("var");
            if (place.is("AST_VAR")) {
                check(!"this".equals(name(place)), n, "??= on $this");
                int id = local(name(place));
                return new CoalesceAssign(List.of(), new QuietRead(id), new Write(id, expr(n.get("expr"), false)));
            }
            if (place.is("AST_STATIC_PROP")) {
                List<StoreTemp> operands = new ArrayList<>();
                StaticProperty sp = staticProperty(place);
                Expr qOwner = sp.dynamicOwner(), wOwner = sp.dynamicOwner();
                if (qOwner != null && !(qOwner instanceof Read || qOwner instanceof Literal)) {
                    StoreTemp tmp = (StoreTemp) hold(qOwner);
                    operands.add(tmp);
                    qOwner = new LoadTemp(tmp.id());
                    wOwner = new LoadTemp(tmp.id());
                }
                Expr qName = sp.dynamicName(), wName = sp.dynamicName();
                if (qName != null && !(qName instanceof Read || qName instanceof Literal)) {
                    StoreTemp tmp = (StoreTemp) hold(qName);
                    operands.add(tmp);
                    qName = new LoadTemp(tmp.id());
                    wName = new LoadTemp(tmp.id());
                }
                return new CoalesceAssign(List.copyOf(operands),
                        new StaticProperty(sp.owner(), qOwner, sp.name(), qName, true),
                        new WriteStatic(new StaticProperty(sp.owner(), wOwner, sp.name(), wName, false), expr(n.get("expr"), false)));
            }
            if (place.is("AST_PROP")) {
                List<StoreTemp> operands = new ArrayList<>();
                Ast recvAst = place.node("expr");
                Expr quietRecv, writeRecv;
                if (simplePropReceiver(recvAst)) {
                    quietRecv = quiet(recvAst);
                    writeRecv = expr(recvAst, false);
                } else {
                    Expr evaluated = receiver(place);
                    if (evaluated instanceof Literal) { quietRecv = evaluated; writeRecv = evaluated; }
                    else {
                        StoreTemp tmp = (StoreTemp) hold(evaluated);
                        operands.add(tmp);
                        quietRecv = new LoadTemp(tmp.id());
                        writeRecv = new LoadTemp(tmp.id());
                    }
                }
                if (place.get("prop") instanceof String propName) {
                    return new CoalesceAssign(List.copyOf(operands), new QuietProperty(quietRecv, propName),
                            new WriteProperty(writeRecv, propName, expr(n.get("expr"), false)));
                }
                Expr propExpr = expr(place.get("prop"), false);
                if (!(propExpr instanceof Read || propExpr instanceof Literal)) {
                    StoreTemp tmp = (StoreTemp) hold(propExpr);
                    operands.add(tmp);
                    propExpr = new LoadTemp(tmp.id());
                }
                return new CoalesceAssign(List.copyOf(operands), new NamedProperty(quietRecv, propExpr, true),
                        new WriteNamedProperty(writeRecv, propExpr, expr(n.get("expr"), false)));
            }
            if (place.is("AST_DIM")) {
                List<Ast> path = new ArrayList<>();
                Ast rootAst = place;
                while (rootAst != null && rootAst.is("AST_DIM")) {
                    if (rootAst.get("dim") == null)
                        throw new PhpCompileFatal("Cannot use [] for reading", at(rootAst), "#0 {main}");
                    path.addFirst(rootAst);
                    rootAst = rootAst.node("expr");
                }
                List<StoreTemp> operands = new ArrayList<>();
                if (globalsVar(rootAst)) {
                    List<Expr> keys = new ArrayList<>(path.size());
                    for (Ast dim : path) {
                        Expr key = expr(dim.get("dim"), false);
                        if (!(key instanceof Read || key instanceof Literal)) {
                            StoreTemp tmp = (StoreTemp) hold(key);
                            operands.add(tmp);
                            key = new LoadTemp(tmp.id());
                        }
                        keys.add(key);
                    }
                    Expr gName = keys.removeFirst();
                    Expr quietRead = new GlobalVar(gName, true);
                    for (Expr k : keys) quietRead = new Dim(quietRead, k, true);
                    Expr rhs = expr(n.get("expr"), false);
                    Action write = keys.isEmpty() ? new WriteGlobal(gName, rhs)
                            : new WriteDim(new GlobalVar(gName, false), List.copyOf(keys), hold(rhs));
                    return new CoalesceAssign(List.copyOf(operands), quietRead, write);
                }
                if (!(rootAst != null && (rootAst.is("AST_VAR") && !"this".equals(name(rootAst))
                        || rootAst.is("AST_PROP") || rootAst.is("AST_STATIC_PROP"))))
                    throw unsupported(n, "??= on " + placeKind(place));
                Expr quietRoot, writeRoot;
                if (rootAst.is("AST_VAR")) {
                    int id = local(name(rootAst));
                    quietRoot = new QuietRead(id);
                    writeRoot = new Read(id);
                } else if (rootAst.is("AST_STATIC_PROP")) {
                    StaticProperty sp = staticProperty(rootAst);
                    Expr qOwner = sp.dynamicOwner(), wOwner = sp.dynamicOwner();
                    if (qOwner != null && !(qOwner instanceof Read || qOwner instanceof Literal)) {
                        StoreTemp tmp = (StoreTemp) hold(qOwner);
                        operands.add(tmp);
                        qOwner = new LoadTemp(tmp.id());
                        wOwner = new LoadTemp(tmp.id());
                    }
                    Expr qName = sp.dynamicName(), wName = sp.dynamicName();
                    if (qName != null && !(qName instanceof Read || qName instanceof Literal)) {
                        StoreTemp tmp = (StoreTemp) hold(qName);
                        operands.add(tmp);
                        qName = new LoadTemp(tmp.id());
                        wName = new LoadTemp(tmp.id());
                    }
                    quietRoot = new StaticProperty(sp.owner(), qOwner, sp.name(), qName, true);
                    writeRoot = new StaticProperty(sp.owner(), wOwner, sp.name(), wName, false);
                } else {
                    Ast recvAst = rootAst.node("expr");
                    Expr qRecv, wRecv;
                    if (simplePropReceiver(recvAst)) { qRecv = quiet(recvAst); wRecv = expr(recvAst, false); }
                    else {
                        Expr evaluated = receiver(rootAst);
                        if (evaluated instanceof Literal) { qRecv = evaluated; wRecv = evaluated; }
                        else {
                            StoreTemp tmp = (StoreTemp) hold(evaluated);
                            operands.add(tmp);
                            qRecv = new LoadTemp(tmp.id());
                            wRecv = new LoadTemp(tmp.id());
                        }
                    }
                    if (rootAst.get("prop") instanceof String propName) {
                        quietRoot = new QuietProperty(qRecv, propName);
                        writeRoot = new Property(wRecv, propName);
                    } else {
                        Expr propExpr = expr(rootAst.get("prop"), false);
                        if (!(propExpr instanceof Read || propExpr instanceof Literal)) {
                            StoreTemp tmp = (StoreTemp) hold(propExpr);
                            operands.add(tmp);
                            propExpr = new LoadTemp(tmp.id());
                        }
                        quietRoot = new NamedProperty(qRecv, propExpr, true);
                        writeRoot = new NamedProperty(wRecv, propExpr, false);
                    }
                }
                List<Expr> keys = new ArrayList<>(path.size());
                for (Ast dim : path) {
                    Expr key = expr(dim.get("dim"), false);
                    if (!(key instanceof Read || key instanceof Literal)) {
                        StoreTemp tmp = (StoreTemp) hold(key);
                        operands.add(tmp);
                        key = new LoadTemp(tmp.id());
                    }
                    keys.add(key);
                }
                Expr quietRead = quietRoot;
                for (Expr k : keys) quietRead = new Dim(quietRead, k, true);
                Expr rhs = expr(n.get("expr"), false);
                return new CoalesceAssign(List.copyOf(operands), quietRead,
                        new WriteDim(writeRoot, List.copyOf(keys), hold(rhs)));
            }
            throw unsupported(n, "??= on " + placeKind(place));
        }

        /** ZEND_ASSIGN_DIM_OP / ZEND_ASSIGN_OBJ_OP / ZEND_ASSIGN_STATIC_PROP_OP. */
        Expr updatePlace(Ast n) {
            Ast place = n.node("var");
            check(n.flags >= 1 && n.flags <= 12, n);
            Operator op = operator(n);
            if (place.is("AST_PROP") || place.is("AST_STATIC_PROP")) {
                check(extended || place.is("AST_STATIC_PROP") || place.get("prop") instanceof String, n, "dynamic property");
                Expr root = place.is("AST_PROP") ? expr(place,false) : staticProperty(place);
                return new UpdatePlace(root, List.of(), op, expr(n.get("expr"), false));
            }
            List<Ast> path = new ArrayList<>();
            while (place != null && place.is("AST_DIM")) { path.addFirst(place); place = place.node("expr"); }
            if (globalsVar(place)) {
                // $GLOBALS[name] op= value: the global is fetched for reading and writing (FETCH_RW global)
                Expr global = new GlobalVar(globalName(path.removeFirst()), false);
                List<Expr> keys = new ArrayList<>();
                for (Ast dim : path) {
                    check(dim.get("dim") != null, dim, "append");
                    Expr key = expr(dim.get("dim"), false);
                    keys.add(key instanceof Read || key instanceof Literal ? key : hold(key));
                }
                return new UpdatePlace(global, List.copyOf(keys), op, expr(n.get("expr"), false));
            }
            if (!(!path.isEmpty() && place != null && (place.is("AST_VAR") && !"this".equals(name(place))
                    || place.is("AST_PROP") || place.is("AST_STATIC_PROP")))) throw unsupported(n, form(n) + " on " + placeKind(n.node("var")));
            List<Expr> keys = new ArrayList<>();
            for (Ast dim : path) {
                check(dim.get("dim") != null, dim, "append");
                Expr key = expr(dim.get("dim"), false);
                keys.add(key instanceof Read || key instanceof Literal ? key : hold(key));
            }
            return new UpdatePlace(expr(place,false), List.copyOf(keys), op, expr(n.get("expr"), false));
        }

        Expr receiver(Ast n) {
            Ast base = node(n.get("expr"));

            return expr(base, false);
        }

        /** The class of {@code ("A")::X} or {@code (2)::class} given as a literal: a string names the class; any other
         * literal is zend_compile_class_ref's "Illegal class name". */
        private Expr literalClass(Ast n) {
            Object cls = n.get("class");
            if (!(cls instanceof String)) throw new PhpCompileFatal("Illegal class name", at(n), "#0 {main}");
            return expr(cls, false);
        }

        Expr expr(Object value, boolean argument) {
            if (!(value instanceof Ast)) return value instanceof Boolean ? new Literal(value) : scalar(value);
            Ast n = node(value);
            if (extended && deepestNullsafe(n) != null) return nullsafeChain(n, deepestNullsafe(n), false, false);
            return switch (n.kind) {
                case "AST_YIELD", "AST_YIELD_FROM" -> {
                    check(!enclosing.equals(file), n, "outside a function");
                    generator = true;
                    boolean from = n.is("AST_YIELD_FROM");
                    yield owned(new Yield(n.get("key") == null ? null : expr(n.get("key"),false),
                            expr(n.get(from ? "expr" : "value"),false),from));
                }
                case "AST_CONST" -> {
                    if (!extended) yield scalar(n);
                    try { yield scalar(n); } catch (UnsupportedIr unknown) { yield constantRef(n); }
                }
                case "AST_ASSIGN" -> {
                    // ZEND_ASSIGN's result is its own copy of the assigned value.
                    Ast place = n.node("var");
                    check(extended, n, "result used");
                    refuseNullsafeTarget(place, n);
                    if (place.is("AST_VAR")) {
                        if (!(place.get("name") instanceof String)) yield owned(new AssignAction(assignAction(n, true)));
                        check(!"this".equals(name(place)), n, "result used, to $this");
                        int id = local(name(place));
                        yield owned(new Assign(id, expr(n.get("expr"), false)));
                    }
                    if (place.is("AST_PROP") || place.is("AST_DIM") || place.is("AST_STATIC_PROP")) {
                        yield owned(new AssignAction(assignAction(n, true)));
                    }
                    if (place.is("AST_ARRAY")) {
                        yield destructureExpr(n);
                    }
                    throw unsupported(n, "result used, to " + place.kind);
                }
                case "AST_ASSIGN_REF" -> {
                    check(extended, n, "result used");
                    yield owned(new AssignAction(assignRefAction(n)));
                }
                case "AST_MAGIC_CONST" -> {
                    // T_LINE, T_FILE, T_DIR; T_CLASS_C, T_METHOD_C, T_FUNC_C; T_TRAIT_C.
                    if (extended && n.flags == 354) yield new Literal(names.namespace());
                    if (extended && n.flags == 350) yield new Literal(traitBody && owner != null ? owner : "");
                    // __PROPERTY__: the property of the hook being compiled (not in a closure inside it)
                    if (extended && n.flags == 353) yield new Literal(!closure && functionName.startsWith("$")
                            && functionName.indexOf("::") > 0 ? functionName.substring(1, functionName.indexOf("::")) : "");
                    // a trait's __CLASS__ is the using class's name (ZEND_FETCH_CLASS_NAME at run time), in methods and closures
                    if (extended && n.flags == 349 && traitBody) yield new ClassConstant(new Literal("self"), "#scope");
                    if (extended && closure && (n.flags == 352 || n.flags == 351)) yield new Literal(closureName);
                    if (extended && closure && n.flags == 349) yield new Literal(owner == null ? "" : owner);
                    if (!(extended && (n.flags >= 346 && n.flags <= 348
                            || !closure && (n.flags == 349 || n.flags == 351 || n.flags == 352))))
                        throw unsupported(n, extended && closure && (n.flags == 349 || n.flags == 351)
                                ? form(n) + " in closure" : form(n));
                    yield new Literal(switch (n.flags) {
                        case 346 -> (Object)(long)n.line;
                        case 347 -> file;
                        case 348 -> dirname(file);
                        case 349 -> owner == null ? "" : owner;
                        case 351 -> functionName.isEmpty() || owner == null ? functionName : owner + "::" + functionName;
                        default -> functionName;
                    });
                }
                case "AST_INSTANCEOF" -> {
                    Ast cls = n.node("class");
                    check(extended, n);
                    Expr subject = binaryOperand(expr(n.get("expr"), false));
                    // instanceof never autoloads: an unknown class matches nothing
                    if (!cls.is("AST_NAME")) yield new InstanceOf(subject, null, expr(cls, false));
                    yield new InstanceOf(subject, classRef(cls, owner, scopeKnown()));
                }
                case "AST_CLASS_CONST" -> {
                    check(extended, n);
                    Ast cls = n.node("class");
                    if (!(n.get("const") instanceof String)) {
                        // Class::{expr} (ZEND_FETCH_CLASS_CONSTANT with a TMP name): the class operand, then the name's
                        Expr fetched = cls == null ? operand(literalClass(n)) : !cls.is("AST_NAME") ? operand(expr(cls, false))
                                : new Literal(classRef(cls, owner, scopeKnown()));
                        yield new ClassConstant(fetched, null, operand(expr(n.get("const"), false)));
                    }
                    String constant = (String) n.get("const");
                    if (cls == null) yield new ClassConstant(operand(literalClass(n)), constant);
                    if (!cls.is("AST_NAME")) yield new ClassConstant(operand(expr(cls, false)), constant);
                    yield new ClassConstant(new Literal(classRef(cls, owner, scopeKnown())), constant);
                }
                case "AST_CLASS_NAME" -> {
                    check(extended, n);
                    Ast cls = n.node("class");
                    if (cls == null) yield new ClassConstant(operand(literalClass(n)), "class");
                    if (!cls.is("AST_NAME")) yield new ClassConstant(operand(expr(cls, false)), "class");
                    String type = classRef(cls, owner, scopeKnown());
                    yield Set.of("self", "parent", "static").contains(type) ? new ClassConstant(new Literal(type), "class") : new Literal(type);
                }
                case "AST_ARRAY" -> {
                    ArrayValue pure = largeLiteral(n);
                    if (pure != null) yield owned(pure);
                    List<Item> items = new ArrayList<>();
                    for (Object element : n.children()) {
                        Ast e = node(element);
                        if (extended && e.is("AST_UNPACK")) {
                            items.add(new Item(null, expr(e.get("expr"), false), true));
                            continue;
                        }
                        // A spread (...$a) is an AST_UNPACK element.
                        check(e.is("AST_ARRAY_ELEM"), e);
                        check(e.flags == 0 || extended && e.flags == 1, e, "by reference");
                        if (e.flags == 1 && extended && deepestNullsafe(e.get("value")) != null)
                            throw new PhpCompileFatal("Can't use nullsafe operator in write context", at(e), "#0 {main}");
                        if (e.flags == 1 && extended && e.get("value") instanceof Ast val) {
                            if (val.is("AST_CALL"))
                                throw new PhpCompileFatal("Can't use function return value in write context", at(e), "#0 {main}");
                            if (val.is("AST_METHOD_CALL") || val.is("AST_STATIC_CALL"))
                                throw new PhpCompileFatal("Can't use method return value in write context", at(e), "#0 {main}");
                        }
                        Expr key = e.get("key") == null ? null : expr(e.get("key"), false);
                        Expr item = expr(e.get("value"), false);
                        if (e.flags == 1) {
                            check(extended ? refArrayElemAllowed(item) : (addressable(item) && !(item instanceof StoreTemp)),
                                    e, "by reference to a value");
                            item = new ByReference(item);
                        }
                        items.add(new Item(key, item));
                    }
                    yield owned(new ArrayValue(List.copyOf(items)));
                }
                case "AST_DIM" -> dim(n, false);
                case "AST_STATIC_PROP" -> staticProperty(n);
                case "AST_ISSET" -> {
                    Ast place = n.node("var");
                    if (extended && place != null && place.is("AST_STATIC_PROP")) yield new IsSet(staticProperty(place, true));
                    if (extended && place != null && (place.is("AST_DIM") || place.is("AST_PROP") || place.is("AST_NULLSAFE_PROP"))
                            && deepestNullsafe(place) != null) {
                        yield nullsafeChain(place, deepestNullsafe(place), true, true);
                    }
                    if (place == null || !(place.is("AST_VAR") || place.is("AST_DIM") || place.is("AST_PROP"))) {
                        if (place != null && (place.is("AST_STATIC_PROP") || place.is("AST_NULLSAFE_PROP"))) throw unsupported(place, "isset");
                        throw new PhpCompileFatal("Cannot use isset() on the result of an expression (you can use \"null !== expression\" instead)",at(n),"#0 {main}");
                    }
                    yield new IsSet(quiet(place));
                }
                case "AST_EMPTY" -> {
                    Object inner = n.get("expr");
                    boolean isPlace = !extended || (inner instanceof Ast a && (a.is("AST_VAR") || a.is("AST_DIM")
                            || a.is("AST_PROP") || a.is("AST_STATIC_PROP") || a.is("AST_NULLSAFE_PROP")));
                    yield new Not(isPlace ? quiet(inner) : expr(inner, false));
                }
                case "AST_CAST" -> {
                    if (extended && n.flags == 14) yield expr(n.get("expr"), false);
                    if (extended && n.flags == 18) yield new Not(new Not(expr(n.get("expr"),false)));
                    if (extended && n.flags == 8) yield owned(new Convert(expr(n.get("expr"),false), "object"));
                    if (extended && (n.flags == 5 || n.flags == 7))
                        yield owned(new Convert(expr(n.get("expr"),false), n.flags == 5 ? "float" : "array"));
                    check(n.flags == 4 || n.flags == 6,n);
                    yield new Cast(expr(n.get("expr"),false),n.flags == 6);
                }
                case "AST_UNARY_OP" -> {
                    if (n.flags == 14) yield new Not(expr(n.get("expr"), false));
                    if (extended && n.flags == 13) {
                        Expr operand = expr(n.get("expr"), false);
                        yield operand instanceof Literal(Long bits) ? new Literal(~bits) : new BitNot(operand);
                    }
                    if (extended && n.flags == 260) {
                        // @: BEGIN_SILENCE, the operand, END_SILENCE (a suspended generator would leave it active)
                        check(!Ast.containsYield(n.get("expr")), n, "@ around yield");
                        yield new Silence(expr(n.get("expr"), false));
                    }
                    if (extended && (n.flags == 261 || n.flags == 262)) {
                        try { yield scalar(n); } catch (UnsupportedIr notConstant) {
                            // zend_compile_unary_pm: ZEND_MUL by -1 (or 1).
                            yield new Binary(Operator.MUL, binaryOperand(expr(n.get("expr"), false)),
                                    new Literal(n.flags == 262 ? -1L : 1L));
                        }
                    }
                    yield scalar(n);
                }
                case "AST_ASSIGN_OP" -> {
                    Ast place = n.node("var");
                    if (extended) refuseNullsafeTarget(place, n);
                    if (extended && n.flags == 260) yield owned(coalesceAssign(n));
                    if (extended && !place.is("AST_VAR") && n.flags != 260) yield owned(updatePlace(n));
                    if (!place.is("AST_VAR")) throw unsupported(n, form(n) + " on " + placeKind(place));
                    check(n.flags == 1 || n.flags == 8 || extended && n.flags >= 1 && n.flags <= 12,n);
                    int id = local(name(place));
                    yield new Update(id,new Binary(operator(n),new Read(id),expr(n.get("expr"),false)));
                }
                case "AST_CONDITIONAL" -> {
                    if (n.get("true") == null) yield owned(new Binary(Operator.ELVIS, expr(n.get("cond"), false), expr(n.get("false"), false)));
                    yield new Choose(expr(n.get("cond"), false), expr(n.get("true"), false), expr(n.get("false"), false));
                }
                case "AST_PRE_INC", "AST_PRE_DEC", "AST_POST_INC", "AST_POST_DEC" -> {
                    Ast v = n.node("var");
                    if (extended) refuseNullsafeTarget(v, n);
                    // zend_compile_var(BP_VAR_RW) of a call
                    if (extended && (v.is("AST_METHOD_CALL") || v.is("AST_STATIC_CALL")))
                        throw new PhpCompileFatal("Can't use method return value in write context", at(n), "#0 {main}");
                    if (extended && v.is("AST_CALL"))
                        throw new PhpCompileFatal("Can't use function return value in write context", at(n), "#0 {main}");
                    if (v.is("AST_PROP") || v.is("AST_DIM") || v.is("AST_STATIC_PROP")) yield new IncrementPlace(expr(v,false),n.kind.endsWith("INC"),n.kind.startsWith("AST_PRE"));
                    if (!v.is("AST_VAR")) throw unsupported(n, "on " + v.kind);
                    yield new Increment(local(name(v)), n.kind.endsWith("INC"), n.kind.startsWith("AST_PRE"));
                }
                case "AST_CLOSURE", "AST_ARROW_FUNC" -> {
                    int allowedFlags = ZEND_ACC_GENERATOR | 16 | (extended ? ZEND_ACC_RETURN_REFERENCE : 0);
                    if ((n.flags & ~allowedFlags) != 0) throw unsupported(n, modifiers(n.flags));
                    int id = function(n, owner, this);
                    yield owned(new Closure(id, functions.get(id).captures()));
                }
                case "AST_INCLUDE_OR_EVAL" -> {
                    if (extended && n.flags != 1) {
                        check(n.flags == 2 || n.flags == 4 || n.flags == 8 || n.flags == 16, n);
                        yield owned(new Include(expr(n.get("expr"), false), n.flags, at(n)));
                    }
                    check(n.flags == 1, n);
                    yield owned(new Eval(expr(n.get("expr"), false), at(n)));
                }
                case "AST_VAR" -> {
                    // $GLOBALS read whole: a copy of the global symbol table (PHP 8.1)
                    if (globalsVar(n)) yield owned(new GlobalVar(null, false));
                    if (extended && !(n.get("name") instanceof String)) yield new GlobalVar(operand(expr(n.get("name"), false)), false, true);
                    if ("this".equals(name(n))) {
                        check(owner != null || extended && closure || (evalThis || extended) && enclosing.equals(file), n, "$this outside class");
                        yield new This();
                    }
                    yield new Read(local(name(n)));
                }
                case "AST_PROP" -> {
                    if (extended && !(n.get("prop") instanceof String)) {
                        Expr recv = receiver(n);
                        yield new NamedProperty(operand(recv), operand(expr(n.get("prop"), false)), false);
                    }
                    check(n.get("prop") instanceof String, n, "dynamic name");
                    yield new Property(receiver(n), (String) n.get("prop"));
                }
                case "AST_BINARY_OP" -> {
                    if (extended && n.flags == 261 && n.barePipeArrow)
                        throw new PhpCompileFatal("Arrow functions on the right hand side of |> must be parenthesized", at(n), "#0 {main}");
                    if (extended && n.flags == 261) {
                        // $x |> $f (zend_compile_pipe): the operand is evaluated first, then the callable, then the call
                        // $f($x) of a dynamic call with the operand's value as its only argument
                        int operand = slot(TempKind.VALUE);
                        releases.add(new ReleaseTemp(operand));
                        StoreTemp stored = new StoreTemp(operand, expr(n.get("left"), false));
                        Ast pipedValue = new Ast("B1_TEMP", 0, n.line, n.endLine, null, java.util.Map.of("temp", Long.valueOf(operand)));
                        Ast args = new Ast("AST_ARG_LIST", 0, n.line, n.endLine, java.util.List.of(pipedValue), null);
                        int callLine = n.get("right") instanceof Ast callable ? callable.line : n.line; // DO_FCALL carries the callable's line
                        Ast call = new Ast("AST_CALL", 0, callLine, n.endLine, null, java.util.Map.of("expr", n.get("right"), "args", args));
                        yield new Prepared(List.of(stored), expr(call, false));
                    }
                    if (extended && n.flags == 15) {
                        // xor: both operands as booleans, compared (ZEND_BOOL_XOR)
                        Expr left = binaryOperand(expr(n.get("left"), false));
                        Expr right = binaryOperand(expr(n.get("right"), false));
                        yield new Binary(Operator.NOT_IDENTICAL, new Not(new Not(left)), new Not(new Not(right)));
                    }
                    Operator op = operator(n);
                    Expr left = binaryOperand(op == Operator.COALESCE ? quiet(n.get("left")) : expr(n.get("left"), false));
                    Binary binary = new Binary(op,left,binaryOperand(expr(n.get("right"),false)));
                    yield binary.preservesValue() ? owned(binary) : binary;
                }
                case "AST_ENCAPS_LIST" -> {
                    Expr result = new Literal("");
                    for (Object part : n.children()) result = new Binary(Operator.CONCAT, result, expr(part, false));
                    yield result;
                }
                case "AST_NEW", "AST_CALL", "AST_METHOD_CALL", "AST_STATIC_CALL" -> call(n, argument, true);
                case "AST_PRINT" -> {
                    // print in an expression: ZEND_ECHO, then 1
                    check(extended, n);
                    Ast callee = new Ast("AST_NAME", 0, n.line, n.line, null, java.util.Map.of("name", "printf"));
                    Ast args = new Ast("AST_ARG_LIST", 0, n.line, n.line, java.util.Arrays.asList("%s", n.get("expr")), null);
                    Expr echoed = expr(new Ast("AST_CALL", 0, n.line, n.line, null, java.util.Map.of("expr", callee, "args", args)), false);
                    yield new Choose(echoed, new Literal(1L), new Literal(1L));
                }
                case "AST_MATCH" -> {
                    check(extended, n);
                    yield matchExpr(n);
                }
                case "AST_THROW" -> {
                    check(extended, n);
                    yield new ThrowExpr(expr(n.get("expr"), false), at(n));
                }
                // a destructuring target's element (FETCH_LIST_R), built by Body.unpack
                case "B1_LIST" -> new ListDim(new LoadTemp(((Long) n.get("temp")).intValue()), expr(n.get("key"), false));
                case "B1_TEMP" -> new LoadTemp(((Long) n.get("temp")).intValue());
                // Declarations reach here inside a block or a function (if (!function_exists(...)) function f() {}).
                case "AST_FUNC_DECL", "AST_CLASS" -> throw unsupported(n, "nested");
                default -> throw unsupported(n);
            };
        }

        Expr owned(Expr expr) {
            int id = slot(TempKind.VALUE);
            releases.add(new ReleaseTemp(id));
            return new StoreTemp(id, expr);
        }
        /** An operand PHP fetches lazily stays as it is; anything else is evaluated into a temporary that owns it. */
        Expr operand(Expr value) { return delayable(value) ? value : hold(value); }
        Expr hold(Expr value) {
            return value instanceof StoreTemp || value instanceof Literal ? value : owned(value);
        }
        Expr quiet(Object value) {
            if (extended && value instanceof Ast a) {
                if (a.is("B1_TEMP")) return new LoadTemp(((Long) a.get("temp")).intValue());
                Ast ns = deepestNullsafe(a);
                if (ns != null) return nullsafeChain(a, ns, true, false);
            }
            if (globalsVar(value)) return expr(value, false);
            if (extended && value instanceof Ast n && n.is("AST_VAR") && !(n.get("name") instanceof String))
                return new GlobalVar(operand(expr(n.get("name"), false)), true, true);
            if (value instanceof Ast n && n.is("AST_VAR")) return name(n).equals("this") ? expr(n,false) : new QuietRead(local(name(n)));
            if (value instanceof Ast n && n.is("AST_DIM")) return dim(n, true);
            if (extended && value instanceof Ast n && n.is("AST_PROP") && !(n.get("prop") instanceof String))
                return new NamedProperty(operand(quiet(n.get("expr"))), operand(expr(n.get("prop"), false)), true);
            if (value instanceof Ast n && n.is("AST_PROP") && n.get("prop") instanceof String name)
                return new QuietProperty(quiet(n.get("expr")),name);
            if (extended && value instanceof Ast n && n.is("AST_STATIC_PROP")) {
                return staticProperty(n, true);
            }
            return expr(value, false);
        }
        Expr dim(Ast n, boolean quiet) {
            var chain = new ArrayList<Ast>();
            Ast root = n;
            while (root != null && root.is("AST_DIM")) {
                check(root.get("dim") != null,root,"append");
                chain.addFirst(root);
                root = root.node("expr");
            }
            Object source = chain.getFirst().get("expr");
            if (globalsVar(source)) {
                // $GLOBALS[name]: the global variable (FETCH_R/FETCH_IS global); deeper dimensions index it
                Expr global = new GlobalVar(globalName(chain.getFirst()), quiet);
                chain.removeFirst();
                if (chain.isEmpty()) return global;
                return dimFrom(global, chain, quiet, n);
            }
            Expr base = quiet ? quiet(source) : expr(source,false);
            return dimFrom(base, chain, quiet, n);
        }
        Expr dimFrom(Expr base, List<Ast> chain, boolean quiet, Ast n) {
            var before = new ArrayList<StoreTemp>();
            if (base instanceof StoreTemp tmp) { before.add(tmp); base = new LoadTemp(tmp.id()); }
            for (Ast dim : chain) {
                Expr key = expr(dim.get("dim"),false);
                if (!(key instanceof Read || key instanceof Literal)) {
                    StoreTemp tmp = (StoreTemp)hold(key);
                    before.add(tmp); key = new LoadTemp(tmp.id());
                }
                base = new Dim(base instanceof Dim ? hold(base) : base,key,quiet);
            }
            return before.isEmpty() ? base : new Prepared(List.copyOf(before),base);
        }

        // FETCH_OBJ_R produces an owned operand. CV operands remain reads until the operator executes.
        Expr binaryOperand(Expr operand) {
            if (!(operand instanceof Property || operand instanceof NamedProperty)) return operand;
            int id = slot(TempKind.VALUE);
            releases.add(new ReleaseTemp(id));
            return new StoreTemp(id, operand);
        }

        void beginOperands() {
            releases = new ArrayList<>();
            java.util.Arrays.fill(used,0);
        }

        // Both exits of a region drain its operands. Reuse those physical slots in large
        // frames, keeping the iterator and suspended-finally slots distinct across regions.
        int slot(TempKind kind) {
            if (!reuseTemps) return reserve(kind);
            var pool = reusable.computeIfAbsent(kind,k -> new ArrayList<>());
            int i = used[kind.ordinal()]++;
            if (i == pool.size()) pool.add(reserve(kind));
            return pool.get(i);
        }

        int reserve(TempKind kind) {
            temps.add(kind);
            return temps.size() - 1;
        }

        boolean addressable(Expr e) {
            return switch (e) {
                case Read ignored -> true;
                case Property ignored -> true;
                case NamedProperty ignored -> extended;
                case StaticProperty ignored -> true;
                case GlobalVar g -> g.name() != null;
                case Dim d -> addressable(d.base());
                case Prepared p -> addressable(p.result()) || extended && heldCallDim(p);
                case StoreTemp t -> t.value() instanceof Dim d && addressable(d);
                default -> false;
            };
        }
        /** f()[0] by reference: a dimension chain on the held result of a call; the call's own reference if it
         * returns by reference (FETCH_DIM_W on the call's VAR), else a temporary. */
        boolean heldCallDim(Prepared p) {
            Expr root = p.result();
            while (root instanceof Dim d) root = d.base();
            if (!(root instanceof LoadTemp held) || !(p.result() instanceof Dim)) return false;
            return p.operands().stream().anyMatch(t -> t.id() == held.id() && t.value() instanceof Call);
        }
        boolean refArrayElemAllowed(Expr e) {
            if (addressable(e) && !(e instanceof StoreTemp)) return true;
            if (e instanceof Dim || e instanceof Property || e instanceof NamedProperty || e instanceof This) return true;
            if (e instanceof Prepared p) return refArrayElemAllowed(p.result());
            return false;
        }

        /** A static call's class: self, parent and static stay names the call resolves when it runs (they forward the
         * called class); any other is the class name. */
        String staticClass(Ast cls) {
            String folded = AsciiCase.lower(name(cls));
            if (cls.flags == 1 && Set.of("self", "parent", "static").contains(folded)) {
                if (owner == null && !folded.equals("static") && scopeKnown()) throw new PhpCompileFatal("Cannot use \""
                        + folded + "\" when no class scope is active", at(cls), "#0 {main}");
                return folded;
            }
            return className(cls);
        }

        Expr call(Ast n, boolean argument, boolean used) {
            Ast arguments = n.node("args");
            if (arguments != null && arguments.is("AST_CALLABLE_CONVERT")) {
                if (!extended) throw unsupported(arguments);
                return callableConvert(n);
            }
            Target target;
            if (n.is("AST_NEW")) {
                Ast cls = n.node("class");
                check(cls != null,n);
                if (extended && cls.is("AST_CLASS") && (cls.flags & ZEND_ACC_ANON_CLASS) != 0) {
                    // new class(...) {...}: the class is declared when the first new runs (ZEND_DECLARE_ANON_CLASS)
                    String name = anonymousClass(cls);
                    target = new Target(Dispatch.CONSTRUCTOR, name, new StoreTemp(slot(TempKind.CONSTRUCTION), new Allocate(name, at(n))));
                } else                 if (cls.is("AST_VAR") || extended && !cls.is("AST_NAME") && !cls.is("AST_CLASS")) target = new Target(Dispatch.CONSTRUCTOR, null,
                        new StoreTemp(slot(TempKind.CONSTRUCTION), new DynamicAllocate(expr(cls, false), at(n))));
                else {
                    String name = extended && cls.is("AST_NAME") ? classRef(cls, owner, scopeKnown()) : className(cls);
                    if (!(extended || classNames.contains(AsciiCase.lower(name)) || externalClass.test(AsciiCase.lower(name)) || name.equalsIgnoreCase("Fiber") || name.equalsIgnoreCase("Exception") || name.equalsIgnoreCase("stdClass")))
                        throw unsupported(n, "unknown class", name);
                    target = new Target(Dispatch.CONSTRUCTOR, name, new StoreTemp(slot(TempKind.CONSTRUCTION), new Allocate(name, at(n))));
                }
            } else if (extended && n.is("AST_STATIC_CALL") && n.node("class") != null && n.node("class").is("AST_NAME")
                    && n.get("method") instanceof String method
                    && !("fiber".equalsIgnoreCase(name(n.node("class"))) && Set.of("suspend","getcurrent").contains(AsciiCase.lower(method)))) {
                Ast cls = n.node("class");
                String type = staticClass(cls);
                target = new Target(Dispatch.STATIC, method, new Literal(type));
            } else if (extended && n.is("AST_STATIC_CALL") && n.node("class") != null && n.node("class").is("AST_STATIC_PROP")
                    && (n.node("class").flags & 1) == 0
                    && n.node("class").node("class") != null && n.node("class").node("class").is("AST_NAME")
                    && "parent".equalsIgnoreCase(name(n.node("class").node("class")))
                    && n.node("class").get("prop") instanceof String property && n.get("method") instanceof String hook
                    && (AsciiCase.lower(hook).equals("get") || AsciiCase.lower(hook).equals("set"))) {
                // parent::$prop::get() / ::set($v) in a property hook (zend_compile_parent_property_hook_call): the
                // parent's hook, or B1RequestContext's trampoline for a plain parent property, called on $this; any
                // other method name is a plain static call on the class parent::$prop names
                Literal parentClass = new Literal(staticClass(n.node("class").node("class")));
                String kind = AsciiCase.lower(hook);
                String written = "parent::$" + property + "::" + hook + "()";
                int sep = functionName.indexOf("::");
                if (closure || !functionName.startsWith("$") || sep < 0)
                    throw new PhpCompileFatal("Must not use " + written + " outside a property hook", at(n), "#0 {main}");
                String active = functionName.substring(1, sep);
                if (!active.equals(property))
                    throw new PhpCompileFatal("Must not use " + written + " in a different property ($" + active + ")", at(n), "#0 {main}");
                if (!functionName.substring(sep + 2).equals(kind))
                    throw new PhpCompileFatal("Must not use " + written + " in a different property hook ("
                            + functionName.substring(sep + 2) + ")", at(n), "#0 {main}");
                target = new Target(Dispatch.STATIC, "$" + property + "::" + kind, parentClass);
            } else if (extended && n.is("AST_STATIC_CALL") && n.node("class") != null && !n.node("class").is("AST_NAME") && n.get("method") instanceof String method) {
                // $class::method(): the class operand (a name string or an object) is held for the call
                target = new Target(Dispatch.STATIC, method, new StoreTemp(slot(TempKind.RECEIVER), expr(n.get("class"), false)));
            } else if (extended && n.is("AST_STATIC_CALL") && n.node("class") == null && n.get("method") instanceof String method) {
                target = new Target(Dispatch.STATIC, method, new StoreTemp(slot(TempKind.RECEIVER), literalClass(n)));
            } else if (extended && n.is("AST_STATIC_CALL")) {
                Ast cls = n.node("class");
                Expr clsExpr;
                if (cls == null) clsExpr = new StoreTemp(slot(TempKind.RECEIVER), literalClass(n));
                else if (cls.is("AST_NAME")) clsExpr = new Literal(staticClass(cls));
                else clsExpr = new StoreTemp(slot(TempKind.RECEIVER), expr(cls, false));
                Expr dynName = hold(expr(n.get("method"), false));
                target = new Target(Dispatch.STATIC, null, clsExpr, dynName);
            } else if (n.is("AST_STATIC_CALL")) {
                // Non-extended: only Fiber::suspend/getCurrent link.
                Ast cls = n.node("class");
                check(cls != null && cls.is("AST_NAME"), n, "dynamic class");
                check(className(cls).equalsIgnoreCase("Fiber") && n.get("method") instanceof String method
                        && Set.of("suspend","getcurrent").contains(AsciiCase.lower(method)),n);
                target = new Target(Dispatch.STATIC,(String)n.get("method"),new Literal("Fiber"));
            } else if (n.is("AST_METHOD_CALL")) {
                if (extended && !(n.get("method") instanceof String)) {
                    Expr recv = new StoreTemp(slot(TempKind.RECEIVER), receiver(n));
                    Expr dynName = hold(expr(n.get("method"), false));
                    target = new Target(Dispatch.METHOD, null, recv, dynName);
                } else {
                    check(n.get("method") instanceof String, n, "dynamic method");
                    target = new Target(Dispatch.METHOD, (String) n.get("method"), new StoreTemp(slot(TempKind.RECEIVER), receiver(n)));
                }
            } else {
                Ast callee = n.node("expr");
                if (callee == null || !callee.is("AST_NAME")) target = new Target(Dispatch.DYNAMIC, null, hold(expr(n.get("expr"), false)));
                else {
                    String[] resolved = names.functionName(name(callee), callee.flags);
                    String name = resolved[0], fallback = resolved[1];
                    Expr bound = extended && fallback == null ? boundUserCall(n, name, argument, used) : null;
                    if (bound != null) return bound;
                    // An unqualified call in a namespace resolves when it runs: the namespaced function, else the global
                    // one. A name lowered specially here that the unit does not declare in its namespace is the global one.
                    if (fallback != null && !functionNames.contains(AsciiCase.lower(name))
                            && !(extended && AsciiCase.lower(fallback).equals("call_user_func"))
                            && (LOWERED_CALLS.contains(AsciiCase.lower(fallback))
                                    || FRAME_SENSITIVE.contains(AsciiCase.lower(fallback))
                                    || Set.of("clone", "exit", "die").contains(AsciiCase.lower(fallback)))) {
                        name = fallback;
                        fallback = null;
                    }
                    if (name.equalsIgnoreCase("func_get_args") && n.node("args").size() == 0) return owned(new PassedArguments());
                    if (extended && n.node("args").is("AST_ARG_LIST") && n.node("args").size() == 0) {
                        // the calling scope's classes: ClassConstant's "#called", "#scope" and "#parent" (B1RequestContext)
                        switch (AsciiCase.lower(name)) {
                            case "get_called_class" -> { return new ClassConstant(new Literal("static"), "#called"); }
                            case "get_class" -> { return new ClassConstant(new Literal("self"), "#getclass"); }
                            case "get_parent_class" -> { return new ClassConstant(new Literal("self"), "#getparent"); }
                            default -> {}
                        }
                    }
                    if (extended && name.equalsIgnoreCase("clone") && n.node("args").is("AST_ARG_LIST") && n.node("args").size() == 1
                            && !(n.node("args").child(0) instanceof Ast arg && (arg.is("AST_UNPACK") || arg.is("AST_NAMED_ARG"))))
                        return owned(new Clone(operand(expr(n.node("args").child(0), false))));
                    if (!extended && name.equalsIgnoreCase("call_user_func") && n.node("args").size() == 1)
                        return owned(new Forward(hold(expr(n.node("args").child(0),false)),owned(new ArrayValue(List.of())),null,null));
                    if (name.equalsIgnoreCase("call_user_func_array")) {
                        Ast args = n.node("args");
                        check(args.is("AST_ARG_LIST") && args.size() == 2,n,"call_user_func_array arguments");
                        Object cbRaw = args.child(0);
                        Object srcRaw = args.child(1);
                        if (extended && (cbRaw instanceof Ast a0 && a0.is("AST_NAMED_ARG") || srcRaw instanceof Ast a1 && a1.is("AST_NAMED_ARG"))) {
                            Expr lowered = lowerCallUserFuncArrayNamed(n, args);
                            if (lowered != null) return lowered;
                        }
                        Expr callback = hold(expr(cbRaw, false));
                        if (srcRaw instanceof Ast slice && slice.is("AST_CALL") && slice.node("expr") != null && slice.node("expr").is("AST_NAME")
                                && "array_slice".equalsIgnoreCase(slice.node("expr").text("name"))
                                && slice.node("args").size() >= 2 && slice.node("args").size() <= 3) {
                            Ast parts = slice.node("args");
                            return owned(new Forward(callback, hold(expr(parts.child(0),false)), expr(parts.child(1),false),
                                    parts.size() == 3 ? expr(parts.child(2),false) : null));
                        }
                        return owned(new Forward(callback, expr(srcRaw,false), null, null));
                    }
                    // Frame-sensitive builtins and intrinsics have their own lowering in the legacy frontend.
                    if (!(functionNames.contains(AsciiCase.lower(name)) || externalFunction.test(AsciiCase.lower(name))
                            || extended && (!FRAME_SENSITIVE.contains(AsciiCase.lower(name)) || Set.of("get_class", "get_parent_class", "call_user_func", "extract", "compact",
                                    "get_defined_vars", "func_get_arg", "func_num_args", "assert").contains(AsciiCase.lower(name))) || Set.of("set_exception_handler", "count", "strlen", "array_slice", "array_key_exists", "is_int", "is_string", "is_array", "str_repeat", "get_object_vars", "is_object", "spl_object_id", "gc_collect_cycles","is_callable","is_numeric","intval","var_dump","strtolower","array_map","implode","array_keys", "ucfirst", "trim", "array_pop","array_unshift","ksort","next","current","str_replace").contains(AsciiCase.lower(name))))
                        // Extended: a frame-sensitive builtin names the category (AST_CALL(compact)); otherwise any unknown one.
                        throw extended ? unsupported(n, AsciiCase.lower(name)) : unsupported(n, "unknown function", name);
                    target = new Target(Dispatch.FUNCTION, name, fallback == null ? null : new Literal(fallback));
                }
            }
            // A first-class callable (f(...)) has AST_CALLABLE_CONVERT arguments.
            if (arguments == null || !arguments.is("AST_ARG_LIST")) throw arguments == null ? unsupported(n) : unsupported(arguments);
            // B1 (extended) takes any callable, as php-src does; the legacy frontend a declared function's name only
            if (!extended && target.kind() == Dispatch.FUNCTION && target.name().equalsIgnoreCase("set_exception_handler"))
                check(arguments.size() == 1 && arguments.child(0) instanceof String callback
                        && functionNames.contains(AsciiCase.lower(callback)), n, "set_exception_handler callback");
            List<Argument> args = new ArrayList<>();
            boolean seenUnpack = false;
            boolean seenNamed = false;
            for (Object arg : arguments.children()) {
                if (extended && arg instanceof Ast a && a.is("AST_UNPACK")) {
                    if (seenNamed) throw new PhpCompileFatal("Cannot use argument unpacking after named arguments", at(a), "#0 {main}");
                    seenUnpack = true;
                    Expr operand = expr(a.get("expr"), true);
                    int id = operand instanceof StoreTemp result ? result.id() : slot(TempKind.SEND);
                    args.add(new Argument(id, operand, operand instanceof Read, true, null));
                    continue;
                }
                if (extended && arg instanceof Ast a && a.is("AST_NAMED_ARG")) {
                    seenNamed = true;
                    String argName = name(a);
                    Expr operand = argument(a.get("expr"));
                    int id = operand instanceof StoreTemp result ? result.id() : slot(TempKind.SEND);
                    args.add(new Argument(id, operand, addressable(operand), false, argName));
                    continue;
                }
                if (extended && seenNamed) {
                    throw new PhpCompileFatal("Cannot use positional argument after named argument",
                            at(arg instanceof Ast a ? a : n), "#0 {main}");
                }
                if (extended && seenUnpack) {
                    throw new PhpCompileFatal("Cannot use positional argument after argument unpacking",
                            at(arg instanceof Ast a ? a : n), "#0 {main}");
                }
                Expr operand = argument(arg);
                int id = operand instanceof StoreTemp result ? result.id() : slot(TempKind.SEND);
                args.add(new Argument(id, operand, addressable(operand)));
            }
            if (extended && target.kind() == Dispatch.FUNCTION && "assert".equalsIgnoreCase(target.name())
                    && arguments.size() == 1 && !seenUnpack && !seenNamed) {
                Expr desc = new Literal("assert(" + exportAst(arguments.child(0)) + ")");
                args.add(new Argument(slot(TempKind.SEND), desc, false));
            }
            // Nested calls registered their cleanup first. Each unfinished call frees sent
            // arguments in order, followed by its receiver.
            List<ReleaseTemp> slots = new ArrayList<>();
            for (Argument arg : args) slots.add(new ReleaseTemp(arg.slot()));
            if (target.dynamicName() instanceof StoreTemp dn) slots.add(new ReleaseTemp(dn.id()));
            if (target.receiver() instanceof StoreTemp recv) slots.add(new ReleaseTemp(recv.id()));
            ReleaseTemps cleanup = new ReleaseTemps(List.copyOf(slots));
            releases.addAll(slots);
            int result = slot(argument ? TempKind.SEND : TempKind.VALUE);
            if (!argument) releases.add(new ReleaseTemp(result));
            Expr invoked = new StoreTemp(result, new Call(target, List.copyOf(args), cleanup,
                    !used || target.kind() == Dispatch.CONSTRUCTOR, at(n)));
            if (extended && target.kind() == Dispatch.FUNCTION && "assert".equalsIgnoreCase(target.name())) {
                Ast ini = new Ast("AST_NAME", 0, n.line, n.line, null, java.util.Map.of("name", "ini_get"));
                Ast key = new Ast("AST_ARG_LIST", 0, n.line, n.line, List.of("zend.assertions"), null);
                Ast get = new Ast("AST_CALL", 0, n.line, n.line, null, java.util.Map.of("expr", ini, "args", key));
                Expr enabled = new Binary(Operator.EQ, call(get, false, true), new Literal(1L));
                return new Choose(enabled, invoked, new Literal(true));
            }
            return invoked;
        }

        /** B1 level: zend_try_compile_ct_bound_init_user_func. call_user_func('compact', ...) outside a namespace (or
         * fully qualified) naming a frame-sensitive builtin compiles as a direct call of it, so the builtin sees the
         * caller's frame and is not a dynamic call. Null: an ordinary call_user_func. */
        private Expr boundUserCall(Ast n, String name, boolean argument, boolean used) {
            if (name.equalsIgnoreCase("call_user_func_array")) return boundUserCallArray(n, argument, used);
            if (!name.equalsIgnoreCase("call_user_func")) return null;
            Ast args = n.node("args");
            if (args == null || !args.is("AST_ARG_LIST") || args.size() < 1 || !(args.child(0) instanceof String function)
                    || !FORBID_DYNAMIC.contains(AsciiCase.lower(function))) return null;
            List<Object> rest = new ArrayList<>();
            for (int i = 1; i < args.size(); i++) {
                if (args.child(i) instanceof Ast a && (a.is("AST_UNPACK") || a.is("AST_NAMED_ARG"))) return null;
                rest.add(args.child(i));
            }
            Ast target = new Ast("AST_NAME", 0, n.line, n.line, null, java.util.Map.of("name", function));
            Ast list = new Ast("AST_ARG_LIST", 0, n.line, n.line, rest, null);
            return call(new Ast("AST_CALL", 0, n.line, n.endLine, null, java.util.Map.of("expr", target, "args", list)), argument, used);
        }

        /** call_user_func_array('compact', $args) the same way (zend_compile_func_cufa: INIT_FCALL, SEND_ARRAY): the
         * elements of a literal list are the arguments, any other array is unpacked into the direct call. */
        private Expr boundUserCallArray(Ast n, boolean argument, boolean used) {
            Ast args = n.node("args");
            if (args == null || !args.is("AST_ARG_LIST") || args.size() != 2 || !(args.child(0) instanceof String function)
                    || !FORBID_DYNAMIC.contains(AsciiCase.lower(function))) return null;
            Object source = args.child(1);
            if (source instanceof Ast a && (a.is("AST_UNPACK") || a.is("AST_NAMED_ARG"))) return null;
            List<Object> rest = new ArrayList<>();
            boolean literalList = source instanceof Ast arr && arr.is("AST_ARRAY");
            if (literalList) {
                for (Object element : ((Ast) source).children()) {
                    if (!(element instanceof Ast elem && elem.is("AST_ARRAY_ELEM") && elem.get("key") == null && elem.flags == 0)) {
                        literalList = false;
                        break;
                    }
                    rest.add(elem.get("value"));
                }
            }
            if (!literalList) {
                rest.clear();
                rest.add(new Ast("AST_UNPACK", 0, n.line, n.line, null, java.util.Map.of("expr", source)));
            }
            Ast target = new Ast("AST_NAME", 0, n.line, n.line, null, java.util.Map.of("name", function));
            Ast list = new Ast("AST_ARG_LIST", 0, n.line, n.line, rest, null);
            return call(new Ast("AST_CALL", 0, n.line, n.endLine, null, java.util.Map.of("expr", target, "args", list)), argument, used);
        }

        /** B1 level: call_user_func_array with named callback:/args: arguments. */
        private Expr lowerCallUserFuncArrayNamed(Ast n, Ast args) {
            Object cbRaw = null, srcRaw = null;
            boolean argsFirst = false;
            for (int i = 0; i < 2; i++) {
                Object raw = args.child(i);
                if (raw instanceof Ast na && na.is("AST_NAMED_ARG")) {
                    String argName = name(na);
                    if ("callback".equals(argName) && cbRaw == null) cbRaw = na.get("expr");
                    else if ("args".equals(argName) && srcRaw == null) { srcRaw = na.get("expr"); if (i == 0) argsFirst = true; }
                    else return null;
                } else if (i == 0 && cbRaw == null) {
                    cbRaw = raw;
                } else if (i == 1 && srcRaw == null) {
                    srcRaw = raw;
                } else return null;
            }
            if (cbRaw == null || srcRaw == null) return null;
            if (argsFirst) {
                Expr src = hold(expr(srcRaw, false));
                Expr cb = hold(expr(cbRaw, false));
                return owned(new Forward(cb, src, null, null));
            }
            Expr cb = hold(expr(cbRaw, false));
            return owned(new Forward(cb, expr(srcRaw, false), null, null));
        }

        /** B1 level: first-class callable syntax f(...), $o->m(...), Cls::m(...), $fn(...). */
        private Expr callableConvert(Ast n) {
            if (n.is("AST_NEW")) {
                throw new PhpCompileFatal("Cannot create Closure for new expression", at(n), "#0 {main}");
            }
            Target target;
            if (n.is("AST_STATIC_CALL")) {
                Ast cls = n.node("class");
                Expr clsExpr;
                if (cls == null) clsExpr = hold(literalClass(n));
                else if (cls.is("AST_NAME")) clsExpr = new Literal(staticClass(cls));
                else clsExpr = hold(expr(cls, false));
                if (n.get("method") instanceof String method) {
                    target = new Target(Dispatch.STATIC, method, clsExpr);
                } else {
                    target = new Target(Dispatch.STATIC, null, clsExpr, hold(expr(n.get("method"), false)));
                }
            } else if (n.is("AST_METHOD_CALL")) {
                if (n.get("method") instanceof String method) {
                    target = new Target(Dispatch.METHOD, method, hold(receiver(n)));
                } else {
                    Expr recv = receiver(n);
                    Expr heldRecv = new StoreTemp(slot(TempKind.RECEIVER), recv);
                    releases.add(new ReleaseTemp(((StoreTemp) heldRecv).id()));
                    target = new Target(Dispatch.METHOD, null, heldRecv, hold(expr(n.get("method"), false)));
                }
            } else {
                Ast callee = n.node("expr");
                if (callee == null || !callee.is("AST_NAME")) {
                    target = new Target(Dispatch.DYNAMIC, null, hold(expr(n.get("expr"), false)));
                } else {
                    String[] resolved = names.functionName(name(callee), callee.flags);
                    String fnName = resolved[0], fallback = resolved[1];
                    target = new Target(Dispatch.FUNCTION, fnName, fallback == null ? null : new Literal(fallback));
                }
            }
            return owned(new CallableConvert(target, at(n)));
        }

        /** B1 level: match ($subject) { c1, c2 => e1, default => e2 }. */
        private Expr matchExpr(Ast n) {
            Ast armList = n.node("stmts");
            List<Ast> armNodes = new ArrayList<>();
            Ast defaultArm = null;
            for (int i = 0; armList != null && i < armList.size(); i++) {
                Ast arm = node(armList.child(i));
                if (arm.get("cond") == null) {
                    if (defaultArm != null) {
                        throw new PhpCompileFatal("Match expressions may only contain one default arm", at(arm), "#0 {main}");
                    }
                    defaultArm = arm;
                } else {
                    armNodes.add(arm);
                }
            }
            int errorLine = defaultArm == null ? matchErrorLine(n, armNodes) : n.line;
            boolean jumpTable = isJumpTableMatch(armNodes);
            Object rawSubject = n.get("cond");
            Expr subject;
            if (!jumpTable && rawSubject instanceof Ast cvAst && cvAst.is("AST_VAR")
                    && !globalsVar(cvAst) && cvAst.get("name") instanceof String cvName && !"this".equals(cvName)) {
                subject = new Read(local(cvName));
            } else {
                Expr subjectVal = expr(rawSubject, false);
                if (subjectVal instanceof StoreTemp st) {
                    subject = st;
                } else {
                    int subjId = slot(TempKind.VALUE);
                    releases.add(new ReleaseTemp(subjId));
                    subject = new StoreTemp(subjId, subjectVal);
                }
            }
            List<MatchArm> arms = new ArrayList<>(armNodes.size());
            for (Ast arm : armNodes) {
                List<Expr> conds = new ArrayList<>();
                List<Integer> condLines = new ArrayList<>();
                for (Object cond : arm.node("cond").children()) {
                    conds.add(binaryOperand(expr(cond, false)));
                    condLines.add(lastLine(cond, arm.line));
                }
                arms.add(new MatchArm(conds, condLines, expr(arm.get("expr"), false)));
            }
            Expr defaultBody = defaultArm == null ? null : expr(defaultArm.get("expr"), false);
            return owned(new Match(subject, arms, defaultBody, new IrSourceSpan(file, errorLine)));
        }

        /** Whether zend_compile_match compiles arms into a jump table (all int/string literal conditions, >= 2). */
        private boolean isJumpTableMatch(List<Ast> armNodes) {
            boolean scanning = true;
            int index = 0;
            for (Ast arm : armNodes) {
                for (Object condition : arm.node("cond").children()) {
                    Object constant = foldLiteral(condition);
                    index++;
                    scanning &= constant instanceof Long || constant instanceof String || constant instanceof byte[];
                }
            }
            return scanning && index >= 2;
        }

        /** zend_compile_match's UnhandledMatchError line: subject's line for empty/jump-table matches, else last condition's. */
        private int matchErrorLine(Ast match, List<Ast> armNodes) {
            int subjectLine = lastLine(match.get("cond"), match.line);
            Object lastCondition = null;
            int lastArmLine = match.line;
            boolean lastFolded = false;
            boolean scanning = true;
            int index = 0;
            for (Ast arm : armNodes) {
                for (Object condition : arm.node("cond").children()) {
                    Object constant = foldLiteral(condition);
                    index++;
                    lastCondition = condition;
                    lastArmLine = arm.line;
                    lastFolded = scanning && condition instanceof Ast && constant != NOT_FOLDED;
                    scanning &= constant instanceof Long || constant instanceof String || constant instanceof byte[];
                }
            }
            if (lastCondition == null || scanning && index >= 2 || lastFolded) return subjectLine;
            return lastLine(lastCondition, lastArmLine);
        }

        private int lastLine(Object value, int fallback) {
            if (!(value instanceof Ast ast)) return fallback;
            if (ast.is("AST_CLOSURE") || ast.is("AST_ARROW_FUNC")) return ast.endLine > 0 ? ast.endLine : ast.line;
            int line = ast.line > 0 ? ast.line : fallback;
            for (Object child : ast.children()) {
                int cl = lastLine(child, -1);
                if (cl > line) line = cl;
            }
            for (Object child : ast.namedValues()) {
                int cl = lastLine(child, -1);
                if (cl > line) line = cl;
            }
            return line;
        }

        /** B1 level: short-circuiting nullsafe chain (?->). */
        private Expr nullsafeChain(Ast node, Ast nullsafe, boolean quiet, boolean isset) {
            return nullsafeChain(node, nullsafe, quiet, isset, true);
        }
        private Expr nullsafeChain(Ast node, Ast nullsafe, boolean quiet, boolean isset, boolean used) {
            Ast convert = convertInChain(node, nullsafe);
            if (convert != null) {
                throw new PhpCompileFatal("Cannot combine nullsafe operator with Closure creation", at(convert), "#0 {main}");
            }
            Expr recv = quiet ? quiet(nullsafe.get("expr")) : expr(nullsafe.get("expr"), false);
            StoreTemp storeObj;
            if (recv instanceof StoreTemp st) {
                storeObj = st;
            } else {
                int objTemp = slot(TempKind.VALUE);
                releases.add(new ReleaseTemp(objTemp));
                storeObj = new StoreTemp(objTemp, recv);
            }
            int objTemp = storeObj.id();
            Ast tempNode = new Ast("B1_TEMP", 0, nullsafe.line, nullsafe.endLine, null,
                    java.util.Map.of("temp", Long.valueOf(objTemp)));
            Ast rewritten = withNullsafeObject(node, nullsafe, tempNode);
            Expr chain;
            if (isset) {
                Ast deeper = deepestNullsafe(rewritten);
                chain = deeper != null ? nullsafeChain(rewritten, deeper, true, true, true) : new IsSet(quiet(rewritten));
            } else if (!used) {
                Ast deeper = deepestNullsafe(rewritten);
                chain = deeper != null ? nullsafeChain(rewritten, deeper, false, false, false)
                        : rewritten.is("AST_CALL") || rewritten.is("AST_METHOD_CALL") || rewritten.is("AST_STATIC_CALL")
                                ? call(rewritten, false, false) : expr(rewritten, false);
            } else {
                chain = quiet ? quiet(rewritten) : expr(rewritten, false);
            }
            Nullsafe ns = new Nullsafe(storeObj, chain, isset);
            return isset ? ns : owned(ns);
        }

        private void refuseNullsafeTarget(Ast target, Ast stmt) {
            if (target == null) return;
            // a pipe is a call: zend_ensure_writable_variable
            if (target.is("AST_BINARY_OP") && target.flags == 261)
                throw new PhpCompileFatal("Can't use function return value in write context", at(stmt), "#0 {main}");
            if (target.is("AST_NULLSAFE_METHOD_CALL"))
                throw new PhpCompileFatal("Can't use method return value in write context", at(stmt), "#0 {main}");
            if (deepestNullsafe(target) != null)
                throw new PhpCompileFatal("Can't use nullsafe operator in write context", at(stmt), "#0 {main}");
            refuseTemporaryTarget(target, stmt);
        }

        /** zend_compile_var_inner in a write context: the root of a written dimension or property chain must be a
         * variable or a call; any other expression ((new C)->p = 1, ([$a] = $x)[0] = 1) is a compile error. */
        private void refuseTemporaryTarget(Ast target, Ast stmt) {
            if (!(target.is("AST_DIM") || target.is("AST_PROP"))) return;
            Object root = target;
            while (root instanceof Ast a && (a.is("AST_DIM") || a.is("AST_PROP"))) root = a.get("expr");
            if (root == null || root instanceof Ast a && (a.is("AST_VAR") || a.is("AST_STATIC_PROP") || a.is("AST_CALL")
                    || a.is("AST_METHOD_CALL") || a.is("AST_STATIC_CALL") || a.is("B1_TEMP"))) return;
            throw new PhpCompileFatal("Cannot use temporary expression in write context", at(stmt), "#0 {main}");
        }

        private void refuseNullsafeList(Ast list, Object rhs, Ast stmt) {
            verifyListNullsafe(list);
            if (listHasRefs(list) && deepestNullsafe(rhs) != null)
                throw new PhpCompileFatal("Cannot take reference of a nullsafe chain", at(stmt), "#0 {main}");
        }

        private void verifyListNullsafe(Ast list) {
            for (Object child : list.children()) {
                if (!(child instanceof Ast elem) || !(elem.get("value") instanceof Ast val)) continue;
                if (val.is("AST_ARRAY")) { verifyListNullsafe(val); continue; }
                if (deepestNullsafe(val) != null)
                    throw new PhpCompileFatal("Assignments can only happen to writable values", at(val), "#0 {main}");
            }
        }
    }

    private static String nullsafeLink(Ast ast) {
        return ast.is("AST_STATIC_PROP") || ast.is("AST_STATIC_CALL") ? "class" : "expr";
    }
    private static Ast deepestNullsafe(Object value) {
        Ast found = null;
        for (Object link = value; link instanceof Ast ast; link = ast.get(nullsafeLink(ast))) {
            switch (ast.kind) {
                case "AST_NULLSAFE_PROP", "AST_NULLSAFE_METHOD_CALL" -> found = ast;
                case "AST_PROP", "AST_METHOD_CALL", "AST_DIM", "AST_STATIC_PROP", "AST_STATIC_CALL" -> {}
                default -> { return found; }
            }
        }
        return found;
    }
    private static boolean nullsafeTarget(Object target) {
        if (target instanceof Ast list && list.is("AST_ARRAY")) {
            for (Object element : list.children()) {
                if (element instanceof Ast elem && nullsafeTarget(elem.get("value"))) return true;
            }
            return false;
        }
        if (target instanceof Ast ref && ref.is("AST_REF")) return nullsafeTarget(ref.get("var"));
        return deepestNullsafe(target) != null;
    }
    private static boolean listHasRefs(Ast list) {
        for (Object child : list.children()) {
            if (!(child instanceof Ast elem)) continue;
            if (elem.node("value") != null && elem.node("value").is("AST_ARRAY")) {
                if (listHasRefs(elem.node("value"))) return true;
            } else if (elem.flags == 1) return true;
        }
        return false;
    }
    private static Ast convertInChain(Ast node, Ast nullsafe) {
        for (Ast link = node; ; link = link.node(nullsafeLink(link))) {
            if ((link.is("AST_METHOD_CALL") || link.is("AST_NULLSAFE_METHOD_CALL"))
                    && link.get("args") instanceof Ast args && args.is("AST_CALLABLE_CONVERT")) return link;
            if (link == nullsafe) return null;
        }
    }
    private static Ast withNullsafeObject(Ast node, Ast nullsafe, Ast object) {
        java.util.Map<String, Object> parts = new java.util.LinkedHashMap<>();
        String link = nullsafeLink(node);
        Object next = node == nullsafe ? object : withNullsafeObject(node.node(link), nullsafe, object);
        String kind = node == nullsafe ? (node.is("AST_NULLSAFE_PROP") ? "AST_PROP" : "AST_METHOD_CALL") : node.kind;
        switch (node.kind) {
            case "AST_NULLSAFE_PROP", "AST_PROP" -> { parts.put("expr", next); parts.put("prop", node.get("prop")); }
            case "AST_NULLSAFE_METHOD_CALL", "AST_METHOD_CALL" -> {
                parts.put("expr", next); parts.put("method", node.get("method")); parts.put("args", node.get("args"));
            }
            case "AST_DIM" -> { parts.put("expr", next); parts.put("dim", node.get("dim")); }
            case "AST_STATIC_PROP" -> { parts.put("class", next); parts.put("prop", node.get("prop")); }
            case "AST_STATIC_CALL" -> {
                parts.put("class", next); parts.put("method", node.get("method")); parts.put("args", node.get("args"));
            }
            default -> throw new IllegalStateException("unexpected nullsafe link: " + node.kind);
        }
        return new Ast(kind, node.flags, node.line, node.endLine, null, parts);
    }

    /** Calls {@link Body#call} lowers to their own IR rather than to a function call: func_get_args() without
     * arguments (PassedArguments), call_user_func() with a callback only and call_user_func_array() (Forward). */
    private static final Set<String> LOWERED_CALLS = Set.of("func_get_args", "call_user_func", "call_user_func_array");
    /** Whether a call to this folded name can be lowered to its own IR instead of a builtin call. */
    public static boolean loweredCall(String folded) { return LOWERED_CALLS.contains(folded); }
    /** Whether the B1 level declines calls to this folded builtin name (category AST_CALL(name)). */
    public static boolean frameSensitive(String folded) { return FRAME_SENSITIVE.contains(folded); }

    /** The auto-global CVs every scope sees ($GLOBALS apart). */
    private static final Set<String> SUPERGLOBALS = Set.of("_SERVER", "_GET", "_POST", "_FILES", "_COOKIE", "_SESSION",
            "_REQUEST", "_ENV");

    /** Builtins that read or write the caller's frame; the legacy frontend lowers them specially. */
    private static final Set<String> FRAME_SENSITIVE = Set.of("compact", "extract", "get_defined_vars", "func_get_args",
            "func_num_args", "func_get_arg", "mb_parse_str", "get_called_class", "get_class",
            "get_parent_class", "assert", "call_user_func", "forward_static_call", "forward_static_call_array");
    /** The builtins that call zend_forbid_dynamic_call: "Cannot call name() dynamically" unless called directly. */
    private static final Set<String> FORBID_DYNAMIC = Set.of("compact", "extract", "get_defined_vars", "func_get_args",
            "func_num_args", "func_get_arg");
    /** Whether the folded builtin name refuses a dynamic call (zend_forbid_dynamic_call). */
    public static boolean forbidsDynamicCall(String folded) { return FORBID_DYNAMIC.contains(folded); }

    /** The engine constants {@link #scalar} folds. Constant names are case-sensitive except true, false and null. */
    public static boolean standardStream(String name) {
        return name.equals("STDIN") || name.equals("STDOUT") || name.equals("STDERR");
    }
    public static boolean foldedConstant(String name) {
        return switch (AsciiCase.lower(name)) {
            case "true", "false", "null" -> true;
            default -> name.equals("INF") || name.equals("NAN") || name.equals("PHP_INT_MAX") || name.equals("SORT_NUMERIC");
        };
    }

    /** A constant PHP predefines that the B1 level has no value for ({@link UnmodeledConstants}): a unit using one
     * is declined, and the runtime stops a request that asks about one (defined(), define()) instead of answering
     * for an engine it does not model. Other names are not predefined: a script may define them. */
    public static boolean builtinConstant(String name) {
        return UnmodeledConstants.contains(name);
    }

    /** zend_dirname of a file name, as __DIR__ reports it. */
    private static String dirname(String path) {
        int end = path.length();
        while (end > 1 && (path.charAt(end - 1) == '/' || path.charAt(end - 1) == '\\')) end--;
        int slash = Math.max(path.lastIndexOf('/', end - 1), path.lastIndexOf('\\', end - 1));
        if (slash < 0) return ".";
        while (slash > 0 && (path.charAt(slash - 1) == '/' || path.charAt(slash - 1) == '\\')) slash--;
        return slash == 0 ? path.substring(0, 1) : path.substring(0, slash);
    }

    private IrSourceSpan at(Ast n) { return new IrSourceSpan(file, n.line); }
    private static boolean plainDeclaration(Ast n) {
        return n.get("attributes") == null && n.get("docComment") == null;
    }
    /** zend_resolve_const_class_name_reference: a class a declaration extends, implements or uses (type: "class
     * name", "interface name" or "trait name") cannot be self, parent or static. */
    private String classReference(Ast n, String type) {
        if (n.is("AST_NAME")) {
            String folded = AsciiCase.lower(name(n));
            if (folded.equals("self") || folded.equals("parent") || folded.equals("static"))
                throw new PhpCompileFatal("Cannot use \"" + name(n) + "\" as " + type + ", as it is reserved", at(n), "#0 {main}");
        }
        return className(n);
    }
    private String className(Ast n) {
        // An anonymous class (new class {...}) reports itself as AST_CLASS(anonymous).
        if (!n.is("AST_NAME")) throw n.is("AST_CLASS") ? unsupported(n) : unsupported(n, "class name");
        String name = names.className(name(n), n.flags);
        String folded = AsciiCase.lower(name);
        if (Set.of("self", "parent", "static").contains(folded)) throw unsupported(n, folded);
        return name;
    }
    private static String name(Ast n) {
        if (n.get("name") instanceof String name) return name;
        throw unsupported(n, "dynamic name");
    }
    /**
     * B1 level: a statement that is only a literal ('@phan-var ...';, 1;), which zend_compile_stmt compiles to no
     * opcode (its constant result is freed at once).
     */
    private boolean literalStatement(Object item) {
        return extended && (item instanceof String || item instanceof Long || item instanceof Double);
    }
    private static Ast node(Object value) {
        if (value instanceof Ast n) return n;
        throw new UnsupportedIr("expected a syntax node");
    }
    private static void check(boolean ok, Ast n) { if (!ok) throw unsupported(n); }
    /** form: a constant naming the declined form (computed forms are built only once a check has failed). */
    private static void check(boolean ok, Ast n, String form) { if (!ok) throw unsupported(n, form); }
    private static UnsupportedIr unsupported(Ast n) { return unsupported(n, form(n)); }
    private static UnsupportedIr unsupported(Ast n, String form) {
        return form == null ? new UnsupportedIr(n.kind, n.toString())
                : new UnsupportedIr(n.kind + "(" + form + ")", n + " (" + form + ")");
    }
    /** detail: the name involved (a constant, a class), which stays out of the category. */
    private static UnsupportedIr unsupported(Ast n, String form, String detail) {
        return new UnsupportedIr(n.kind + "(" + form + ")", n + " (" + form + "): " + detail);
    }
    /** An assignment target for a category: its kind, and for a dimension what it indexes. */
    private static String placeKind(Ast place) {
        if (place == null) return "a value";
        if (!place.is("AST_DIM")) return place.kind;
        if (place.get("dim") == null) return "append";
        Ast base = place.node("expr");
        return "AST_DIM of " + (base == null ? "a value" : base.kind);
    }
    private static String attributesForm(Ast decl) {
        return decl.get("attributes") != null ? "attributes" : "doc comment";
    }

    /** The form a node's flags select, for the kinds whose flags choose the operation; null for the others. */
    private static String form(Ast n) {
        return switch (n.kind) {
            case "AST_BINARY_OP" -> binaryOperator(n.flags);
            case "AST_ASSIGN_OP" -> binaryOperator(n.flags) + "=";
            case "AST_UNARY_OP" -> switch (n.flags) {
                case 13 -> "~";
                case 14 -> "!";
                case 260 -> "@";
                case 261 -> "+";
                case 262 -> "-";
                default -> "flags " + n.flags;
            };
            case "AST_CAST", "AST_TYPE" -> typeCode(n.flags);
            case "AST_MAGIC_CONST" -> magicConstant(n.flags);
            case "AST_INCLUDE_OR_EVAL" -> switch (n.flags) {
                case 1 -> "eval";
                case 2 -> "include";
                case 4 -> "include_once";
                case 8 -> "require";
                case 16 -> "require_once";
                default -> "flags " + n.flags;
            };
            case "AST_CLASS" -> classKind(n.flags);
            default -> null;
        };
    }
    /** zend_ast_export style rendering of an expression AST for default assert() descriptions. */
    private static String exportAst(Object raw) {
        StringBuilder out = new StringBuilder();
        exportAst(raw, 0, out);
        return out.toString();
    }
    private static void exportAst(Object raw, int parentPriority, StringBuilder out) {
        if (raw == null) { out.append("null"); return; }
        if (raw instanceof Boolean b) { out.append(b ? "true" : "false"); return; }
        if (raw instanceof Long n) { out.append(n); return; }
        if (raw instanceof Double d) { out.append(d); return; }
        if (raw instanceof String s) { exportQuoted(s, out); return; }
        if (raw instanceof byte[] bytes) { exportQuoted(new String(bytes, java.nio.charset.StandardCharsets.UTF_8), out); return; }
        if (!(raw instanceof Ast n)) { out.append(raw); return; }
        switch (n.kind) {
            case "AST_VAR" -> {
                out.append('$');
                Object varName = n.get("name");
                if (varName instanceof String s) out.append(s);
                else { out.append('{'); exportAst(varName, 0, out); out.append('}'); }
            }
            case "AST_CONST" -> exportAst(n.get("name"), 0, out);
            case "AST_NAME" -> {
                // php-ast name kinds: 0 fully qualified (\x), 1 unqualified/qualified as written, 2 namespace\x
                if (n.flags == 0) out.append('\\');
                else if (n.flags == 2) out.append("namespace\\");
                out.append(n.get("name"));
            }
            case "AST_MAGIC_CONST" -> out.append(magicConstant(n.flags));
            case "AST_BINARY_OP" -> {
                int p = binaryPriority(n.flags);
                boolean parens = p < parentPriority;
                if (parens) out.append('(');
                exportAst(n.get("left"), p, out);
                out.append(' ').append(binaryOperator(n.flags)).append(' ');
                boolean arrow = n.flags == 261 && n.get("right") instanceof Ast r && r.is("AST_ARROW_FUNC");
                if (arrow) out.append('(');
                exportAst(n.get("right"), p + 1, out);
                if (arrow) out.append(')');
                if (parens) out.append(')');
            }
            case "AST_INSTANCEOF" -> {
                int p = 220;
                boolean parens = p < parentPriority;
                if (parens) out.append('(');
                exportAst(n.get("expr"), p, out);
                out.append(" instanceof ");
                exportAst(n.get("class"), p, out);
                if (parens) out.append(')');
            }
            case "AST_UNARY_OP" -> {
                String op = form(n);
                int p = n.flags == 14 ? 195 : 210;
                boolean parens = p < parentPriority;
                if (parens) out.append('(');
                out.append(op);
                exportAst(n.get("expr"), p, out);
                if (parens) out.append(')');
            }
            case "AST_CAST" -> {
                out.append('(').append(typeCode(n.flags)).append(')');
                exportAst(n.get("expr"), 210, out);
            }
            case "AST_CALL" -> {
                exportAst(n.get("expr"), 240, out);
                exportArgs(n.node("args"), out);
            }
            case "AST_METHOD_CALL", "AST_NULLSAFE_METHOD_CALL" -> {
                exportAst(n.get("expr"), 240, out);
                out.append(n.is("AST_NULLSAFE_METHOD_CALL") ? "?->" : "->");
                Object m = n.get("method");
                if (m instanceof String s) out.append(s);
                else { out.append('{'); exportAst(m, 0, out); out.append('}'); }
                exportArgs(n.node("args"), out);
            }
            case "AST_STATIC_CALL" -> {
                exportAst(n.get("class"), 240, out);
                out.append("::");
                Object m = n.get("method");
                if (m instanceof String s) out.append(s);
                else { out.append('{'); exportAst(m, 0, out); out.append('}'); }
                exportArgs(n.node("args"), out);
            }
            case "AST_PROP", "AST_NULLSAFE_PROP" -> {
                exportAst(n.get("expr"), 240, out);
                out.append(n.is("AST_NULLSAFE_PROP") ? "?->" : "->");
                Object prop = n.get("prop");
                if (prop instanceof String s) out.append(s);
                else { out.append('{'); exportAst(prop, 0, out); out.append('}'); }
            }
            case "AST_STATIC_PROP" -> {
                exportAst(n.get("class"), 240, out);
                out.append("::$");
                Object prop = n.get("prop");
                if (prop instanceof String s) out.append(s);
                else { out.append('{'); exportAst(prop, 0, out); out.append('}'); }
            }
            case "AST_CLASS_CONST", "AST_CLASS_NAME" -> {
                exportAst(n.get("class"), 240, out);
                out.append("::").append(n.is("AST_CLASS_NAME") ? "class" : n.get("const"));
            }
            case "AST_DIM" -> {
                exportAst(n.get("expr"), 240, out);
                out.append('[');
                if (n.get("dim") != null) exportAst(n.get("dim"), 0, out);
                out.append(']');
            }
            case "AST_ISSET" -> {
                out.append("isset(");
                exportAst(n.get("var"), 0, out);
                out.append(')');
            }
            case "AST_EMPTY" -> {
                out.append("empty(");
                exportAst(n.get("expr"), 0, out);
                out.append(')');
            }
            case "AST_ARRAY" -> {
                out.append('[');
                for (int i = 0; i < n.size(); i++) {
                    if (i > 0) out.append(", ");
                    Ast elem = node(n.child(i));
                    if (elem.get("key") != null) {
                        exportAst(elem.get("key"), 0, out);
                        out.append(" => ");
                    }
                    exportAst(elem.get("value"), 0, out);
                }
                out.append(']');
            }
            case "AST_CONDITIONAL" -> {
                int p = 60;
                boolean parens = p < parentPriority;
                if (parens) out.append('(');
                exportAst(n.get("cond"), p + 1, out);
                if (n.get("true") == null) out.append(" ?: ");
                else { out.append(" ? "); exportAst(n.get("true"), 0, out); out.append(" : "); }
                exportAst(n.get("false"), p, out);
                if (parens) out.append(')');
            }
            case "AST_NEW" -> {
                out.append("new ");
                exportAst(n.get("class"), 240, out);
                exportArgs(n.node("args"), out);
            }
            case "AST_CLONE" -> {
                out.append("clone ");
                exportAst(n.get("expr"), 220, out);
            }
            case "AST_PRE_INC" -> { out.append("++"); exportAst(n.get("var"), 210, out); }
            case "AST_PRE_DEC" -> { out.append("--"); exportAst(n.get("var"), 210, out); }
            case "AST_POST_INC" -> { exportAst(n.get("var"), 210, out); out.append("++"); }
            case "AST_POST_DEC" -> { exportAst(n.get("var"), 210, out); out.append("--"); }
            case "AST_ASSIGN" -> {
                exportAst(n.get("var"), 50, out);
                out.append(" = ");
                exportAst(n.get("expr"), 50, out);
            }
            case "AST_ASSIGN_OP" -> {
                exportAst(n.get("var"), 50, out);
                out.append(' ').append(binaryOperator(n.flags)).append("= ");
                exportAst(n.get("expr"), 50, out);
            }
            case "AST_NAMED_ARG" -> {
                out.append(n.get("name")).append(": ");
                exportAst(n.get("expr"), 0, out);
            }
            case "AST_UNPACK" -> {
                out.append("...");
                exportAst(n.get("expr"), 0, out);
            }
            case "AST_ARROW_FUNC" -> {
                // zend_ast_export_ex: fn(params) => the returned expression
                out.append(n.flags != 0 && (n.flags & 4096) != 0 ? "fn&(" : "fn(");
                Ast params = n.node("params");
                if (params != null) for (int i = 0; i < params.size(); i++) {
                    if (i > 0) out.append(", ");
                    Ast param = (Ast) params.child(i);
                    if (param.node("type") != null) { exportAst(param.get("type"), 0, out); out.append(' '); }
                    if ((param.flags & 8) != 0) out.append('&');
                    if ((param.flags & 16) != 0) out.append("...");
                    out.append('$').append(param.get("name"));
                    if (param.get("default") != null) { out.append(" = "); exportAst(param.get("default"), 0, out); }
                }
                out.append(") => ");
                Object body = n.get("stmts");
                if (body instanceof Ast b && b.is("AST_RETURN")) body = b.get("expr");
                exportAst(body, 0, out);
            }
            default -> out.append(n.kind);
        }
    }
    private static void exportArgs(Ast args, StringBuilder out) {
        out.append('(');
        if (args != null) {
            if (args.is("AST_CALLABLE_CONVERT")) out.append("...");
            else for (int i = 0; i < args.size(); i++) {
                if (i > 0) out.append(", ");
                exportAst(args.child(i), 0, out);
            }
        }
        out.append(')');
    }
    private static void exportQuoted(String s, StringBuilder out) {
        out.append('\'');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\'' || c == '\\') out.append('\\');
            out.append(c);
        }
        out.append('\'');
    }
    private static int binaryPriority(int flags) {
        return switch (flags) {
            case 15 -> 20;                    // xor
            case 258 -> 80;                   // ||
            case 259 -> 90;                   // &&
            case 260 -> 70;                   // ??
            case 9 -> 100;                    // |
            case 11 -> 110;                   // ^
            case 10 -> 120;                   // &
            case 16, 17, 18, 19, 170 -> 130;  // === !== == != <=>
            case 20, 21, 256, 257 -> 140;     // < <= > >=
            case 261 -> 145;             // |>
            case 6, 7 -> 150;                 // << >>
            case 1, 2, 8 -> 160;              // + - .
            case 3, 4, 5 -> 170;              // * / %
            case 12 -> 200;                   // **
            default -> 100;
        };
    }

    /** zend_ast binary opcodes, and php-ast's own codes from 256 (PhpAst). */
    private static String binaryOperator(int flags) {
        return switch (flags) {
            case 1 -> "+";
            case 2 -> "-";
            case 3 -> "*";
            case 4 -> "/";
            case 5 -> "%";
            case 6 -> "<<";
            case 7 -> ">>";
            case 8 -> ".";
            case 9 -> "|";
            case 10 -> "&";
            case 11 -> "^";
            case 12 -> "**";
            case 15 -> "xor";
            case 16 -> "===";
            case 17 -> "!==";
            case 18 -> "==";
            case 19 -> "!=";
            case 20 -> "<";
            case 21 -> "<=";
            case 170 -> "<=>";
            case 256 -> ">";
            case 257 -> ">=";
            case 258 -> "||";
            case 259 -> "&&";
            case 260 -> "??";
            case 261 -> "|>";
            default -> "flags " + flags;
        };
    }
    /** zval type codes, as AST_TYPE and AST_CAST carry them. */
    private static String typeCode(int flags) {
        return switch (flags) {
            case 1 -> "null";
            case 2 -> "false";
            case 3 -> "true";
            case 4 -> "int";
            case 5 -> "float";
            case 6 -> "string";
            case 7 -> "array";
            case 8 -> "object";
            case 9 -> "resource";
            case 12 -> "callable";
            case 13 -> "iterable";
            case 14 -> "void";
            case 15 -> "static";
            case 16 -> "mixed";
            case 17 -> "never";
            case 18 -> "bool";
            default -> "flags " + flags;
        };
    }
    private static String magicConstant(int flags) {
        return switch (flags) {
            case 346 -> "__LINE__";
            case 347 -> "__FILE__";
            case 348 -> "__DIR__";
            case 349 -> "__CLASS__";
            case 350 -> "__TRAIT__";
            case 351 -> "__METHOD__";
            case 352 -> "__FUNCTION__";
            case 353 -> "__PROPERTY__";
            case 354 -> "__NAMESPACE__";
            default -> "flags " + flags;
        };
    }
    /** The class-like kinds the lowerer declines (plain and final classes are the accepted ones). */
    private static String classKind(int flags) {
        if ((flags & ZEND_ACC_INTERFACE) != 0) return "interface";
        if ((flags & ZEND_ACC_TRAIT) != 0) return "trait";
        if ((flags & ZEND_ACC_ENUM) != 0) return "enum";
        if ((flags & ZEND_ACC_ANON_CLASS) != 0) return "anonymous";
        if ((flags & ZEND_ACC_EXPLICIT_ABSTRACT_CLASS) != 0) return "abstract";
        if ((flags & ZEND_ACC_READONLY_CLASS) != 0) return "readonly";
        return flags == 0 || flags == ZEND_ACC_FINAL ? null : "flags " + flags;
    }
    /** Function, method and closure modifiers the lowerer declines. */
    private static String modifiers(int flags) {
        if ((flags & ZEND_ACC_RETURN_REFERENCE) != 0) return "return by reference";
        if ((flags & ZEND_ACC_ABSTRACT) != 0) return "abstract";
        return "modifiers";
    }
}
