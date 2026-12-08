package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.ir.AsciiCase;
import pl.codeloom.php.ir.IrSourceSpan;
import pl.codeloom.php.ir.IrUnit;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;

/**
 * A compiled class declaration, linked into a {@link B1RequestContext.ClassDef} against the parent, interfaces and
 * traits a request has (php-src's zend_do_link_class: inheritance, trait binding, interface implementation and the
 * abstract-method check). Holds no request state: the linked definition is cached for the dependencies it was linked
 * against, so requests sharing a code cache share it (and its method and property site caches).
 */
public final class B1ClassDecl {
    /** An own property: initial is a value, or {@link B1Linkage.Deferred} for a constant expression; attributes are
     * its #[...] attributes (ReflectionProperty::getAttributes). */
    public record Prop(String name, int visibility, boolean isStatic, String type, Object initial, boolean initialized,
                       List<IrUnit.Attribute> attributes, boolean isReadonly, IrUnit.PropertyAccess access) {
        public Prop(String name, int visibility, boolean isStatic, String type, Object initial, boolean initialized,
                    List<IrUnit.Attribute> attributes, boolean isReadonly) {
            this(name, visibility, isStatic, type, initial, initialized, attributes, isReadonly, null);
        }
        public Prop(String name, int visibility, boolean isStatic, String type, Object initial, boolean initialized) {
            this(name, visibility, isStatic, type, initial, initialized, List.of(), false);
        }
        public Prop(String name, int visibility, boolean isStatic, String type, Object initial, boolean initialized,
                    List<IrUnit.Attribute> attributes) {
            this(name, visibility, isStatic, type, initial, initialized, attributes, false);
        }
        public Prop {
            attributes = List.copyOf(attributes);
        }
        boolean override() { return IrUnit.Attribute.any(attributes, "override"); }
    }
    /** An own method's facts the inheritance checks read: ZEND_ACC_* flags (visibility, static 16, final 32,
     * abstract 64), its parameters and declared return type, its declaration, its folded declaring class, whether
     * it has #[\Override] (checked when its class links) and its attributes (ReflectionMethod::getAttributes). */
    public record Sig(String name, int flags, List<IrUnit.Param> params, String returnType, IrSourceSpan at,
                      boolean tentativeOk, String owner, boolean override, List<IrUnit.Attribute> attributes) {
        public Sig(String name, int flags, List<IrUnit.Param> params, String returnType, IrSourceSpan at,
                   boolean tentativeOk, String owner) {
            this(name, flags, params, returnType, at, tentativeOk, owner, false, List.of());
        }
        public Sig {
            attributes = List.copyOf(attributes);
        }
        int visibility() { return flags & 7; }
        boolean isStatic() { return (flags & 16) != 0; }
        boolean isFinal() { return (flags & 32) != 0; }
        boolean isAbstract() { return (flags & 64) != 0; }
        boolean returnsByRef() { return (flags & IrUnit.MethodSignature.RETURNS_BY_REF) != 0; }
    }

    public final String name, lower;
    final int flags;
    final String parent;
    final List<String> interfaces;
    final List<IrUnit.TraitUse> traits;
    /** Own methods with bodies, by folded name, in declaration order. */
    final LinkedHashMap<String, B1Callable> methods;
    /** Every own method's signature (with bodies and abstract), by folded name, in declaration order. */
    final LinkedHashMap<String, Sig> signatures;
    final List<Prop> props;
    /** Own constants (owner: this class), their values UNEVALUATED when a request must evaluate them. */
    final List<B1Linkage.ConstDef> constants;
    public final IrSourceSpan at;
    public final int endLine;
    public final Set<String> promoted;
    final boolean allowDynamicProperties;
    final UnaryOperator<B1Bytes> intern;
    /** The class's own #[...] attributes, resolved names and unevaluated arguments (ReflectionClass::getAttributes). */
    public final List<IrUnit.Attribute> attributes;
    /** The functions of the unit that declared this class, by IR id: a constant expression's static closure
     * (B1RequestContext.constClosure). Set once by B1Compiler's template, before the class is declared. */
    public List<B1Callable> unitFunctions;
    /** Own constants' attributes by name; a constant without attributes is absent. */
    public final Map<String, List<IrUnit.Attribute>> constantAttributes;
    /** For an enum: "int", "string", or null (unit enum). */
    public final String backingType;
    /** For an enum: its declared cases in declaration order. */
    public final List<B1Linkage.EnumCaseDef> enumCases;

    public B1ClassDecl(String name, int flags, String parent, List<String> interfaces, List<IrUnit.TraitUse> traits,
                       LinkedHashMap<String, B1Callable> methods, LinkedHashMap<String, Sig> signatures, List<Prop> props,
                       List<B1Linkage.ConstDef> constants, IrSourceSpan at, boolean allowDynamicProperties,
                       UnaryOperator<B1Bytes> intern) {
        this(name, flags, parent, interfaces, traits, methods, signatures, props, constants, at, allowDynamicProperties,
                intern, List.of(), Map.of());
    }
    public B1ClassDecl(String name, int flags, String parent, List<String> interfaces, List<IrUnit.TraitUse> traits,
                       LinkedHashMap<String, B1Callable> methods, LinkedHashMap<String, Sig> signatures, List<Prop> props,
                       List<B1Linkage.ConstDef> constants, IrSourceSpan at, boolean allowDynamicProperties,
                       UnaryOperator<B1Bytes> intern, List<IrUnit.Attribute> attributes,
                       Map<String, List<IrUnit.Attribute>> constantAttributes) {
        this(name, flags, parent, interfaces, traits, methods, signatures, props, constants, at, allowDynamicProperties,
                intern, attributes, constantAttributes, null, List.of(), at == null ? 0 : at.line(), Set.of());
    }
    public B1ClassDecl(String name, int flags, String parent, List<String> interfaces, List<IrUnit.TraitUse> traits,
                       LinkedHashMap<String, B1Callable> methods, LinkedHashMap<String, Sig> signatures, List<Prop> props,
                       List<B1Linkage.ConstDef> constants, IrSourceSpan at, boolean allowDynamicProperties,
                       UnaryOperator<B1Bytes> intern, List<IrUnit.Attribute> attributes,
                       Map<String, List<IrUnit.Attribute>> constantAttributes, String backingType,
                       List<B1Linkage.EnumCaseDef> enumCases, int endLine, Set<String> promoted) {
        this.endLine = endLine;
        this.promoted = Set.copyOf(promoted);
        this.name = name;
        this.lower = AsciiCase.lower(name).intern();
        this.flags = flags;
        this.parent = parent;
        this.interfaces = List.copyOf(interfaces);
        this.traits = List.copyOf(traits);
        this.methods = methods;
        this.signatures = signatures;
        this.props = List.copyOf(props);
        this.constants = List.copyOf(constants);
        this.at = at;
        this.allowDynamicProperties = allowDynamicProperties;
        this.intern = intern;
        this.attributes = List.copyOf(attributes);
        this.constantAttributes = Map.copyOf(constantAttributes);
        this.backingType = backingType;
        this.enumCases = List.copyOf(enumCases);
    }

    /** An own method's signature by folded name, its attributes included (Reflection), or null. */
    public Sig signature(String folded) { return signatures.get(folded); }
    /** The own properties in declaration order, promoted ones included, with their attributes (Reflection). */
    public List<Prop> properties() { return props; }

    /** Whether linking needs no other class: then {@link #link} can run at compile time. */
    boolean isInterface() { return (flags & B1Linkage.INTERFACE) != 0; }
    boolean isTrait() { return (flags & B1Linkage.TRAIT) != 0; }
    public boolean standalone() { return parent == null && interfaces.isEmpty() && traits.isEmpty(); }

    private static final int MAX_CACHED_LINKS = 4;

    private record VarianceCheck(String subName, String subLower, String supLower, boolean expected,
                                 B1RequestContext.ClassDef expectedDef) {}

    // Lock-free published link cache (JMM final-field semantics on CachedLink).
    // extraDeps is null when interfaces and traits are both empty (standalone or single-parent class).
    // variance is null when linking consulted no external classes beyond (parent, parent ancestors, ifaces, traits).
    // next chains up to MAX_CACHED_LINKS distinct dependency sets (e.g. conditional parent definitions across workers).
    private record CachedLink(B1RequestContext.ClassDef parent, Object[] extraDeps, VarianceCheck[] variance,
                              B1RequestContext.ClassDef def, CachedLink next) {}
    private volatile CachedLink cachedLink;

    /** Lock-free lookup for a standalone class (no parent, interfaces, or traits), or null on first link. */
    B1RequestContext.ClassDef cachedStandalone() {
        CachedLink c = cachedLink;
        return c != null && c.parent == null && c.extraDeps == null && c.variance == null ? c.def : null;
    }

    /** Lock-free lookup for a single-parent class (no interfaces or traits) without variance checks, or null on miss. */
    B1RequestContext.ClassDef cachedSingleParent(B1RequestContext.ClassDef parentDef) {
        for (CachedLink c = cachedLink; c != null; c = c.next) {
            if (c.parent == parentDef && c.extraDeps == null && c.variance == null) return c.def;
        }
        return null;
    }

    /** Lock-free lookup for a class with interfaces/traits without variance checks, or null on miss. */
    B1RequestContext.ClassDef cachedFor(B1RequestContext.ClassDef parentDef,
                                        List<B1RequestContext.ClassDef> ifaces, List<B1RequestContext.ClassDef> traitDefs) {
        for (CachedLink c = cachedLink; c != null; c = c.next) {
            if (c.parent == parentDef && c.variance == null && sameExtraDeps(c.extraDeps, ifaces, traitDefs)) return c.def;
        }
        return null;
    }

    /** The definition for these resolved dependencies (parent, interfaces, traits), linked once per set. */
    B1RequestContext.ClassDef linked(B1RequestContext ctx, B1RequestContext.ClassDef parentDef,
                                     List<B1RequestContext.ClassDef> ifaces, List<B1RequestContext.ClassDef> traitDefs) {
        for (CachedLink c = cachedLink; c != null; c = c.next) {
            if (c.parent == parentDef && sameExtraDeps(c.extraDeps, ifaces, traitDefs)
                    && matchesVariance(ctx, c.variance)) {
                return c.def;
            }
        }
        return linkedSlow(ctx, parentDef, ifaces, traitDefs);
    }

    private B1RequestContext.ClassDef linkedSlow(B1RequestContext ctx, B1RequestContext.ClassDef parentDef,
                                                 List<B1RequestContext.ClassDef> ifaces,
                                                 List<B1RequestContext.ClassDef> traitDefs) {
        Linker linker = new Linker(ctx, parentDef, ifaces, traitDefs);
        B1RequestContext.ClassDef def = linker.link();
        if (linker.uncacheable) return def;
        VarianceCheck[] checks = linker.varianceChecks == null ? null : linker.varianceChecks.toArray(new VarianceCheck[0]);
        Object[] extra = null;
        int n = ifaces.size() + traitDefs.size();
        if (n > 0) {
            extra = new Object[n];
            for (int i = 0; i < ifaces.size(); i++) extra[i] = ifaces.get(i);
            for (int i = 0; i < traitDefs.size(); i++) extra[ifaces.size() + i] = traitDefs.get(i);
        }
        synchronized (this) {
            int count = 0;
            for (CachedLink c = cachedLink; c != null; c = c.next) {
                if (c.parent == parentDef && sameExtraDeps(c.extraDeps, ifaces, traitDefs)
                        && sameVarianceResult(c.variance, checks)) {
                    return c.def;
                }
                count++;
            }
            CachedLink tail = count >= MAX_CACHED_LINKS ? trimCachedLinks(cachedLink, MAX_CACHED_LINKS - 1) : cachedLink;
            cachedLink = new CachedLink(parentDef, extra, checks, def, tail);
            return def;
        }
    }

    private static CachedLink trimCachedLinks(CachedLink head, int limit) {
        if (head == null || limit <= 0) return null;
        return new CachedLink(head.parent, head.extraDeps, head.variance, head.def, trimCachedLinks(head.next, limit - 1));
    }

    private static boolean matchesVariance(B1RequestContext ctx, VarianceCheck[] checks) {
        if (checks == null) return true;
        if (ctx == null) return false;
        for (int i = 0; i < checks.length; i++) {
            VarianceCheck vc = checks[i];
            B1RequestContext.ClassDef def = ctx.classDefinition(vc.subLower);
            if (def != null) {
                if (def == vc.expectedDef) continue;
                if (def.isA(vc.supLower) != vc.expected) return false;
                continue;
            }
            List<B1RequestContext.ClassDef> parents = ctx.linkingParents.get(vc.subLower);
            if (parents != null) {
                boolean ok = false;
                for (int j = 0; j < parents.size(); j++) {
                    if (parents.get(j).isA(vc.supLower)) { ok = true; break; }
                }
                if (ok != vc.expected) return false;
                continue;
            }
            def = ctx.classRuntime.lookup(vc.subName, true);
            if (def == null) return false;
            if (def != vc.expectedDef && def.isA(vc.supLower) != vc.expected) return false;
        }
        return true;
    }

    private static boolean sameVarianceResult(VarianceCheck[] a, VarianceCheck[] b) {
        if (a == b) return true;
        if (a == null || b == null || a.length != b.length) return false;
        for (int i = 0; i < a.length; i++) {
            VarianceCheck x = a[i];
            VarianceCheck y = b[i];
            if (!x.subLower.equals(y.subLower) || !x.supLower.equals(y.supLower) || x.expected != y.expected) return false;
        }
        return true;
    }

    private static boolean sameExtraDeps(Object[] extra, List<B1RequestContext.ClassDef> ifaces,
                                         List<B1RequestContext.ClassDef> traitDefs) {
        int ifn = ifaces.size(), tn = traitDefs.size(), total = ifn + tn;
        if (total == 0) return extra == null;
        if (extra == null || extra.length != total) return false;
        for (int i = 0; i < ifn; i++) if (extra[i] != ifaces.get(i)) return false;
        for (int i = 0; i < tn; i++) if (extra[ifn + i] != traitDefs.get(i)) return false;
        return true;
    }

    /** A link without dependencies (compile time; no request, so no lookups and no fatal can need one). */
    public B1RequestContext.ClassDef linkStandalone() {
        if (!standalone()) throw new IllegalStateException(name + " has dependencies");
        return linked(null, null, List.of(), List.of());
    }

    // ---------------------------------------------------------------- linking

    private final class Linker {
        boolean uncacheable;
        List<VarianceCheck> varianceChecks;
        final B1RequestContext ctx;
        final B1RequestContext.ClassDef parentDef;
        final List<B1RequestContext.ClassDef> ifaces, traitDefs;
        final LinkedHashMap<String, B1Callable> table = new LinkedHashMap<>();
        final LinkedHashMap<String, String> names = new LinkedHashMap<>();
        final LinkedHashMap<String, Sig> sigs = new LinkedHashMap<>();
        final LinkedHashMap<String, B1Linkage.Abstract> abstracts = new LinkedHashMap<>();
        final List<B1Linkage.Diagnostic> diagnostics = new ArrayList<>();
        final Map<String, String> prototypes = new HashMap<>();
        final Set<String> ancestors = new LinkedHashSet<>();
        final List<String> ifaceNames = new ArrayList<>();
        /** Methods and properties (folded names, names) with a parent, interface or abstract trait method or a parent
         * property they override: what satisfies #[\Override] (do_inheritance_check_on_method's reset). */
        final Set<String> overriding = new HashSet<>(), overridingProps = new HashSet<>();
        boolean deferred;

        Linker(B1RequestContext ctx, B1RequestContext.ClassDef parentDef, List<B1RequestContext.ClassDef> ifaces,
               List<B1RequestContext.ClassDef> traitDefs) {
            this.ctx = ctx;
            this.parentDef = parentDef;
            this.ifaces = ifaces;
            this.traitDefs = traitDefs;
        }

        boolean isInterface() { return (flags & B1Linkage.INTERFACE) != 0; }
        boolean isTrait() { return (flags & B1Linkage.TRAIT) != 0; }
        boolean isReadonly() { return (flags & B1Linkage.READONLY) != 0; }
        boolean isEnum() { return (flags & B1Linkage.ENUM) != 0; }
        String displayName() {
            int nul = name.indexOf('\0');
            return nul >= 0 ? name.substring(0, nul) : name;
        }
        String kind() { return isInterface() ? "Interface" : isTrait() ? "Trait" : "Class"; }

        B1RequestContext.ClassDef link() {
            if (parentDef != null) {
                if (parentDef.isEnum()) throw fatal("Class " + displayName() + " cannot extend enum " + parentDef.name(), at);
                if (parentDef.isInterface()) throw fatal("Class " + displayName() + " cannot extend interface " + parentDef.name(), at);
                if (parentDef.isTrait()) throw fatal("Class " + displayName() + " cannot extend trait " + parentDef.name(), at);
                if ((parentDef.link().flags & B1Linkage.FINAL) != 0)
                    throw fatal("Class " + displayName() + " cannot extend final class " + parentDef.name(), at);
                boolean parentReadonly = (parentDef.link().flags & B1Linkage.READONLY) != 0;
                if (isReadonly() != parentReadonly) {
                    throw fatal((isReadonly() ? "Readonly class " + displayName() + " cannot extend non-readonly"
                            : "Non-readonly class " + displayName() + " cannot extend readonly")
                            + " class " + parentDef.name(), at);
                }
            }
            for (B1RequestContext.ClassDef iface : ifaces) {
                if (!iface.isInterface()) throw fatal(name + " cannot implement " + iface.name() + " - it is not an interface", at);
                if (iface.lower().equals("throwable") && !isInterface() && (parentDef == null || !parentDef.link().throwable))
                    throw fatal("Class " + name + " cannot implement interface Throwable, extend Exception or Error instead", at);
                if (!isEnum() && !isInterface() && (iface.lower().equals("unitenum") || iface.lower().equals("backedenum")))
                    throw fatal("Non-enum class " + displayName() + " cannot implement interface " + iface.name(), at);
                if (iface.isA("datetimeinterface") && !isInterface() && (parentDef == null || !parentDef.isA("datetimeinterface")))
                    throw fatal("DateTimeInterface can't be implemented by user classes", at);
            }
            for (B1RequestContext.ClassDef trait : traitDefs)
                if (!trait.isTrait()) throw fatal(name + " cannot use " + trait.name() + " - it is not a trait", at);
            for (B1RequestContext.ClassDef trait : traitDefs) {
                // zend_use_of_deprecated_trait: a #[\Deprecated] trait (ZEND_ACC_DEPRECATED)
                String deprecated = trait.link().decl == null ? null : IrUnit.Attribute.suffix(trait.link().decl.attributes, "deprecated");
                if (deprecated != null) diagnostics.add(new B1Linkage.Diagnostic("Deprecated", "Trait " + trait.name()
                        + " used by " + displayName() + " is deprecated" + deprecated, at));
            }

            // Compute ancestor hierarchy first so covariance/contravariance checks know this class's supertypes.
            ancestors.add(lower);
            if (parentDef != null) {
                ancestors.addAll(parentDef.link().ancestors);
                // zend_do_inherit_interfaces (no interfaces of its own): the parent's, last first
                List<String> inheritedNames = parentDef.link().interfaceNames;
                if (ifaces.isEmpty()) for (int j = inheritedNames.size() - 1; j >= 0; j--) ifaceNames.add(inheritedNames.get(j));
                else ifaceNames.addAll(inheritedNames);
            }
            addInterfaces(ifaces, ancestors, ifaceNames);
            if (!isEnum() && !isInterface() && ancestors.contains("unitenum"))
                throw fatal("Non-enum class " + displayName() + " cannot implement interface UnitEnum", at);

            // methods: the class's own, then the traits', then the inherited ones (php-src binds traits before inheritance)
            for (Map.Entry<String, Sig> e : signatures.entrySet()) {
                Sig sig = e.getValue();
                names.put(e.getKey(), sig.name());
                sigs.put(e.getKey(), sig);
                B1Callable fn = methods.get(e.getKey());
                if (fn != null) table.put(e.getKey(), fn);
                else abstracts.put(e.getKey(), new B1Linkage.Abstract(name, sig.name(), sig.flags(), sig.params(), sig.returnType()));
            }
            bindTraits();
            if (parentDef != null) {
                prototypes.putAll(parentDef.link().prototypes);
                inherit();
            }
            implementInterfaces();

            // the instance layout and the static properties
            List<B1Linkage.Slot> slots = new ArrayList<>();
            Map<String, B1RequestContext.Property> properties = new LinkedHashMap<>();
            Map<String, Integer> visibility = new HashMap<>();
            if (parentDef != null) layoutOfParent(slots, properties);
            List<Prop> own = new ArrayList<>(props);
            for (Prop p : traitProps(own)) own.add(p);
            for (Prop p : own) declareProperty(p, slots, properties);
            if (!isTrait()) {
                interfaceProperties(slots, properties);
                implementedHooks(slots);
            }
            // zend_verify_abstract_class runs once the properties are inherited (abstract hooks count)
            if (!isInterface() && !isTrait() && (flags & B1Linkage.ABSTRACT) == 0 && !abstracts.isEmpty()) verifyAbstract();
            if (!isTrait()) checkOverrides(own);
            if (!overriding.isEmpty()) {
                for (String m : overriding) {
                    Sig s = sigs.get(m);
                    if (s != null && s.override()) {
                        sigs.put(m, new Sig(s.name(), s.flags(), s.params(), s.returnType(), s.at(), s.tentativeOk(),
                                s.owner(), false, s.attributes()));
                    }
                }
            }
            for (Map.Entry<String, B1RequestContext.Property> e : properties.entrySet())
                if (e.getValue().visibility() != 1) visibility.put(e.getKey(), e.getValue().visibility());
            for (B1Linkage.Slot slot : slots) if (slot.visibility() != 1) visibility.put(slot.name(), slot.visibility());
            List<String> instance = new ArrayList<>();
            for (B1Linkage.Slot slot : slots) instance.add(slot.name());

            Map<String, B1Linkage.ConstDef> consts = constants();
            boolean throwable = parentDef != null && parentDef.link().throwable;
            int magic = B1Linkage.magicOf(table.keySet(), ancestors);
            List<String> traitNames = new ArrayList<>();
            for (B1RequestContext.ClassDef t : traitDefs) traitNames.add(t.name());
            boolean allowDynamic = allowDynamicProperties || parentDef != null
                    && (parentDef.allowDynamicProperties() || parentDef.lower().equals("stdclass"));
            int kindFlags = flags & (B1Linkage.ABSTRACT | B1Linkage.FINAL | B1Linkage.INTERFACE | B1Linkage.TRAIT
                    | B1Linkage.READONLY | B1Linkage.ENUM);
            B1Linkage link = new B1Linkage(parentDef, parentDef == null ? null : parentDef.lower(), kindFlags, lower,
                    ancestors, ifaceNames, traitNames, consts, magic, throwable, names, abstracts, diagnostics, deferred);
            link.backingType = backingType;
            link.enumCases = enumCases;
            Set<String> folded = new HashSet<>();
            for (String iface : ancestors) if (!iface.equals(lower)) folded.add(iface);
            B1RequestContext.MethodSites sites = new B1RequestContext.MethodSites(slots, intern == null ? UnaryOperator.identity() : intern, table);
            link.signatures = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(sigs));
            Map<String, List<IrUnit.Attribute>> propAttrs = new LinkedHashMap<>();
            for (Prop p : own) if (!p.attributes().isEmpty()) propAttrs.put(p.name(), p.attributes());
            if (!propAttrs.isEmpty()) link.propertyAttributes = java.util.Collections.unmodifiableMap(propAttrs);
            Map<String, List<IrUnit.Attribute>> constAttrs = new HashMap<>(constantAttributes);
            Set<String> promotedNames = new HashSet<>(promoted);
            for (B1RequestContext.ClassDef trait : traitDefs) {
                trait.link().constantAttributes.forEach((key, attrs) -> {
                    if (constants.stream().noneMatch(c -> c.name().equals(key))) constAttrs.putIfAbsent(key, attrs);
                });
                promotedNames.addAll(trait.link().promoted);
            }
            link.constantAttributes = Map.copyOf(constAttrs);
            link.promoted = Set.copyOf(promotedNames);
            link.prototypes = Map.copyOf(prototypes);
            link.ownProperties = own.stream().map(Prop::name).toList();
            link.decl = B1ClassDecl.this;
            return new B1RequestContext.ClassDef(name, instance, table, visibility, properties, at, folded,
                    allowDynamic, sites, link);
        }


        // -------------------------------------------------------- inheritance (zend_do_inheritance)

        void inherit() {
            B1Linkage parentLink = parentDef.link();
            Map<String, Sig> parentSigs = parentDef.signatures();
            for (Map.Entry<String, String> e : parentLink.methodNames.entrySet()) {
                String m = e.getKey();
                B1Callable inherited = parentDef.methods().get(m);
                Sig parentSig = parentSigs.get(m);
                B1Linkage.Abstract parentAbstract = parentLink.abstracts.get(m);
                if (sigs.containsKey(m)) {
                    Sig child = sigs.get(m);
                    B1Callable childFn = table.get(m);
                    if (childFn == null && inherited != null && !signatures.containsKey(m)) {
                        // A trait's abstract method satisfied by the parent's concrete method.
                        B1Linkage.Abstract traitAbs = abstracts.get(m);
                        if (parentSig != null && traitAbs != null) {
                            if (parentSig.isStatic() != child.isStatic())
                                throw fatal("Cannot make " + (child.isStatic() ? "static" : "non static") + " method "
                                        + traitAbs.ownerName() + "::" + child.name() + "() "
                                        + (child.isStatic() ? "non static" : "static") + " in class " + name, at);
                            if (parentSig.visibility() > child.visibility())
                                throw fatal("Access level to " + parentDef.name() + "::" + parentSig.name() + "() must be "
                                        + (child.visibility() == 1 ? "public" : "protected") + " (as in class "
                                        + traitAbs.ownerName() + ")" + (child.visibility() == 2 ? " or weaker" : ""), at);
                            checkCompatible(parentSig, child, parentDef.name(), traitAbs.ownerName());
                        }
                        table.put(m, inherited);
                        abstracts.remove(m);
                        if (parentSig != null) sigs.put(m, parentSig);
                        continue;
                    }
                    if (parentSig != null) checkOverride(m, child, parentSig, parentDef.name(), inherited, parentAbstract);
                    else if (inherited != null) checkOverrideBuiltin(child, inherited, parentDef.name());
                    if (overrides(m, parentSig, inherited, parentAbstract)) overriding.add(m);
                    continue;
                }
                names.put(m, e.getValue());
                if (inherited != null) table.put(m, inherited);
                if (parentSig != null) sigs.put(m, parentSig);
                if (parentAbstract != null && inherited == null) abstracts.put(m, parentAbstract);
            }
        }

        void checkOverride(String m, Sig child, Sig parent, String parentName, B1Callable parentFn, B1Linkage.Abstract parentAbstract) {
            B1Callable childFn = table.get(m);
            if (parent.visibility() == 4 && !parent.isAbstract()) {
                // a private method is not overridden, but mark ZEND_ACC_CHANGED so parent scope resolves its own private
                if (childFn != null && (childFn.access & 8) == 0)
                    table.put(m, childFn.withInheritance(childFn.access | 8, childFn.root));
                return;
            }
            if (parent.isFinal())
                throw fatal("Cannot override final " + (parent.name().startsWith("$") ? "property hook " : "method ")
                        + parentName + "::" + parent.name() + "()", child.at());
            if (parent.isStatic() && !child.isStatic())
                throw fatal("Cannot make static method " + parentName + "::" + parent.name() + "() non static in class " + name, child.at());
            if (!parent.isStatic() && child.isStatic())
                throw fatal("Cannot make non static method " + parentName + "::" + parent.name() + "() static in class " + name, child.at());
            boolean ctor = parent.name().equalsIgnoreCase("__construct");
            if (!ctor || parent.isAbstract()) prototypes.putIfAbsent(m, parent.owner());
            Sig protoSig = parent;
            String protoName = parentName;
            boolean checkCtorSig = parent.isAbstract();
            if (ctor && !parent.isAbstract() && parentFn != null && parentFn.root != null
                    && !parentFn.root.equals(parentFn.scope) && ctx != null) {
                B1RequestContext.ClassDef protoOwner = ctx.classDefinition(parentFn.root);
                if (protoOwner != null) {
                    Sig ps = protoOwner.signatures().get(m);
                    if (ps == null) {
                        B1Linkage.Abstract abs = protoOwner.link().abstracts.get(m);
                        if (abs != null) ps = new Sig(abs.name(), abs.flags(), abs.params(), abs.returnType(),
                                null, false, AsciiCase.lower(abs.ownerName()));
                    }
                    if (ps != null && (protoOwner.isInterface() || ps.isAbstract())) {
                        protoSig = ps;
                        protoName = protoOwner.name();
                        checkCtorSig = true;
                    }
                }
            }
            int requiredVis = Math.min(parent.visibility(), protoSig.visibility());
            if (child.visibility() > requiredVis && requiredVis != 4)
                throw fatal("Access level to " + name + "::" + child.name() + "() must be " + (requiredVis == 1
                        ? "public" : "protected") + " (as in class " + protoName + ")" + (requiredVis == 2 ? " or weaker" : ""), child.at());
            if (!ctor || checkCtorSig) checkCompatible(child, protoSig, name, protoName);
            if (childFn != null) {
                boolean changed = parentFn != null && (parentFn.access & 8) != 0;
                // PHP gives an overriding __construct no prototype unless the parent's is abstract (or already inherits one).
                boolean inheritRoot = !ctor || parent.isAbstract()
                        || (parentFn != null && parentFn.root != null && !parentFn.root.equals(parentFn.scope));
                String root = !inheritRoot ? childFn.root
                        : parentFn != null ? parentFn.root()
                        : parentAbstract != null ? AsciiCase.lower(parentAbstract.ownerName()) : parentDef.lower();
                int nextAccess = childFn.visibility | (changed ? 8 : 0);
                if (nextAccess != childFn.access || root != null && !root.equals(childFn.root()))
                    table.put(m, childFn.withInheritance(nextAccess, root));
            }
        }
        void checkOverrideBuiltin(Sig child, B1Callable parentFn, String parentName) {
            if (parentFn.isStatic != child.isStatic() && !child.name().equalsIgnoreCase("__construct"))
                throw fatal("Cannot make " + (parentFn.isStatic ? "" : "non ") + "static method " + parentName + "::"
                        + child.name() + "() " + (parentFn.isStatic ? "non static" : "static") + " in class " + name, child.at());
        }

        /** zend_do_perform_implementation_check: arity, by-ref, contravariant parameters, covariant return type. */
        void checkCompatible(Sig child, Sig parent, String childName, String parentName) {
            if (!compatible(child, parent))
                throw fatal("Declaration of " + declaration(childName, child) + " must be compatible with "
                        + declaration(parentName, parent), child.at());
        }
        boolean compatible(Sig child, Sig parent) {
            if (parent.returnsByRef() && !child.returnsByRef()) return false;
            List<IrUnit.Param> cp = child.params(), pp = parent.params();
            int childRequired = required(cp), parentRequired = required(pp);
            boolean childVariadic = !cp.isEmpty() && cp.getLast().variadic();
            boolean parentVariadic = !pp.isEmpty() && pp.getLast().variadic();
            if (childRequired > parentRequired) return false;
            if (parentVariadic && !childVariadic) return false;
            int parentCount = parentVariadic ? pp.size() - 1 : pp.size();
            int childCount = childVariadic ? cp.size() - 1 : cp.size();
            if (childCount < parentCount && !childVariadic) return false;
            for (int i = 0; i < Math.max(parentCount, pp.size()); i++) {
                IrUnit.Param p = i < pp.size() ? pp.get(i) : null;
                IrUnit.Param c = i < cp.size() ? cp.get(i) : childVariadic ? cp.getLast() : null;
                if (p == null || c == null) continue;
                if (p.byRef() != c.byRef()) return false;
                // parameter types are contravariant: untyped or mixed accepts every type
                if (c.type() != null && !c.type().equalsIgnoreCase("mixed")) {
                    if (p.type() == null) return false;
                    if (!isSubtype(p.type(), parent.owner(), c.type(), child.owner())) return false;
                }
            }
            if (parent.returnType() != null) {
                if (child.returnType() == null) return false;
                if (!isSubtype(child.returnType(), child.owner(), parent.returnType(), parent.owner())) return false;
            }
            return true;
        }
        int required(List<IrUnit.Param> params) {
            for (int i = params.size() - 1; i >= 0; i--)
                if (!params.get(i).variadic() && params.get(i).defaultValue() == null) return i + 1;
            return 0;
        }

        // ---- PHP 8.5 covariant/contravariant subtype check (zend_perform_covariant_type_check)

        private static final int SUB_FALSE = 0, SUB_TRUE = 1, SUB_UNKNOWN = 2;

        /** Whether subType (declared in subScope) is a subtype of supType (declared in supScope). */
        boolean isSubtype(String subType, String subScope, String supType, String supScope) {
            String sub = subType.trim(), sup = supType.trim();
            if (sub.equalsIgnoreCase("never")) return true;
            if (sup.equalsIgnoreCase("never")) return false;
            if (sub.equalsIgnoreCase("void")) return sup.equalsIgnoreCase("void");
            if (sup.equalsIgnoreCase("void")) return false;
            if (sup.equalsIgnoreCase("mixed")) return true;
            if (sub.equalsIgnoreCase("mixed")) return false;
            if (sub.contains("&") || sup.contains("&")) {
                if (sub.equalsIgnoreCase(sup) && !containsRelative(sub)) return true;
                // In disjunctive normal form each source alternative must imply a target alternative.
                for (String from : sub.replace("?", "null|").split("[|]")) {
                    boolean accepted = false;
                    for (String to : sup.replace("?", "null|").split("[|]")) {
                        boolean covers = true;
                        for (String required : to.replace("(", "").replace(")", "").split("&")) {
                            boolean found = false;
                            for (String part : from.replace("(", "").replace(")", "").split("&")) {
                                if (isSubtype(part, subScope, required, supScope)) { found = true; break; }
                            }
                            if (!found) { covers = false; break; }
                        }
                        if (covers) { accepted = true; break; }
                    }
                    if (!accepted) return false;
                }
                return true;
            }
            List<TypeAtom> subAtoms = parseType(sub, subScope);
            List<TypeAtom> supAtoms = parseType(sup, supScope);
            for (TypeAtom s : subAtoms) {
                int best = SUB_FALSE;
                String unknownClass = null;
                for (TypeAtom t : supAtoms) {
                    int r = atomSubtype(s, t);
                    if (r == SUB_TRUE) { best = SUB_TRUE; break; }
                    if (r == SUB_UNKNOWN) { best = SUB_UNKNOWN; unknownClass = s.name; }
                }
                if (best == SUB_UNKNOWN) {
                    if (ctx != null) throw ctx.unsupported("delayed variance check for unloaded class " + unknownClass);
                    return false;
                }
                if (best == SUB_FALSE) return false;
            }
            return true;
        }
        private static boolean containsRelative(String type) {
            String lo = AsciiCase.lower(type);
            return lo.contains("self") || lo.contains("parent") || lo.contains("static");
        }
        private record TypeAtom(int kind, String name) {
            static final int NULL = 0, FALSE = 1, TRUE = 2, INT = 3, FLOAT = 4, STRING = 5, ARRAY = 6,
                    OBJECT = 7, CALLABLE = 8, MIXED = 9, CLASS = 10, STATIC = 11;
        }
        private List<TypeAtom> parseType(String type, String scope) {
            List<TypeAtom> atoms = new ArrayList<>();
            boolean nullable = type.startsWith("?");
            if (nullable) { atoms.add(new TypeAtom(TypeAtom.NULL, "null")); type = type.substring(1); }
            for (String raw : type.split("[|]", -1)) {
                String part = raw.trim();
                if (part.isEmpty()) continue;
                String lo = AsciiCase.lower(part.startsWith("\\") ? part.substring(1) : part);
                switch (lo) {
                    case "null" -> atoms.add(new TypeAtom(TypeAtom.NULL, "null"));
                    case "false" -> atoms.add(new TypeAtom(TypeAtom.FALSE, "false"));
                    case "true" -> atoms.add(new TypeAtom(TypeAtom.TRUE, "true"));
                    case "bool" -> { atoms.add(new TypeAtom(TypeAtom.TRUE, "true")); atoms.add(new TypeAtom(TypeAtom.FALSE, "false")); }
                    case "int" -> atoms.add(new TypeAtom(TypeAtom.INT, "int"));
                    case "float" -> atoms.add(new TypeAtom(TypeAtom.FLOAT, "float"));
                    case "string" -> atoms.add(new TypeAtom(TypeAtom.STRING, "string"));
                    case "array" -> atoms.add(new TypeAtom(TypeAtom.ARRAY, "array"));
                    case "object" -> atoms.add(new TypeAtom(TypeAtom.OBJECT, "object"));
                    case "callable" -> atoms.add(new TypeAtom(TypeAtom.CALLABLE, "callable"));
                    case "mixed" -> atoms.add(new TypeAtom(TypeAtom.MIXED, "mixed"));
                    case "iterable" -> { atoms.add(new TypeAtom(TypeAtom.ARRAY, "array")); atoms.add(new TypeAtom(TypeAtom.CLASS, "traversable")); }
                    case "self" -> atoms.add(new TypeAtom(TypeAtom.CLASS, scope != null ? scope : lower));
                    case "parent" -> {
                        String p = parentLowerOf(scope != null ? scope : lower);
                        atoms.add(new TypeAtom(TypeAtom.CLASS, p != null ? p : "parent"));
                    }
                    case "static" -> atoms.add(new TypeAtom(TypeAtom.STATIC, scope != null ? scope : lower));
                    default -> atoms.add(new TypeAtom(TypeAtom.CLASS, part));
                }
            }
            return atoms;
        }
        private int atomSubtype(TypeAtom sub, TypeAtom sup) {
            if (sup.kind == TypeAtom.MIXED) return SUB_TRUE;
            if (sub.kind == sup.kind && sub.name.equalsIgnoreCase(sup.name)) return SUB_TRUE;
            if (sup.kind == TypeAtom.OBJECT) {
                return sub.kind == TypeAtom.OBJECT || sub.kind == TypeAtom.CLASS || sub.kind == TypeAtom.STATIC ? SUB_TRUE : SUB_FALSE;
            }
            if (sup.kind == TypeAtom.CALLABLE) {
                return sub.kind == TypeAtom.CALLABLE || (sub.kind == TypeAtom.CLASS && sub.name.equalsIgnoreCase("closure")) ? SUB_TRUE : SUB_FALSE;
            }
            if (sub.kind == TypeAtom.STATIC) {
                if (sup.kind == TypeAtom.STATIC) return SUB_TRUE;
                if (sup.kind == TypeAtom.CLASS) return classSubtype(sub.name, sup.name);
                return SUB_FALSE;
            }
            if (sub.kind == TypeAtom.CLASS) {
                if (sup.kind == TypeAtom.STATIC) {
                    if (sub.name.equals(lower) && (flags & B1Linkage.FINAL) != 0) return classSubtype(sub.name, sup.name);
                    return SUB_FALSE;
                }
                if (sup.kind == TypeAtom.CLASS) return classSubtype(sub.name, sup.name);
            }
            return SUB_FALSE;
        }
        private void recordVariance(String subName, String subLower, String supLower, boolean expected,
                                    B1RequestContext.ClassDef expectedDef) {
            if (varianceChecks == null) {
                varianceChecks = new ArrayList<>(4);
            } else {
                for (int i = 0; i < varianceChecks.size(); i++) {
                    VarianceCheck existing = varianceChecks.get(i);
                    if (existing.subLower.equals(subLower) && existing.supLower.equals(supLower)) return;
                }
            }
            varianceChecks.add(new VarianceCheck(subName, subLower, supLower, expected, expectedDef));
        }
        private boolean isDirectDependency(B1RequestContext.ClassDef def) {
            for (B1RequestContext.ClassDef p = parentDef; p != null; p = p.parent()) {
                if (p == def) return true;
            }
            for (int i = 0; i < ifaces.size(); i++) if (ifaces.get(i) == def) return true;
            for (int i = 0; i < traitDefs.size(); i++) if (traitDefs.get(i) == def) return true;
            return false;
        }
        private int classSubtype(String subName, String supName) {
            String subLower = AsciiCase.lower(subName), supLower = AsciiCase.lower(supName);
            if (subLower.equals(supLower)) return SUB_TRUE;
            if (subLower.equals("closure")) return SUB_FALSE;
            if (subLower.equals(lower)) return ancestors.contains(supLower) ? SUB_TRUE : SUB_FALSE;
            B1RequestContext.ClassDef def = lookupClassDef(subLower);
            if (ctx != null && def == null) {
                List<B1RequestContext.ClassDef> parents = ctx.linkingParents.get(subLower);
                if (parents != null) {
                    boolean ok = false;
                    for (int i = 0; i < parents.size(); i++) {
                        if (parents.get(i).isA(supLower)) { ok = true; break; }
                    }
                    recordVariance(subName, subLower, supLower, ok, null);
                    return ok ? SUB_TRUE : SUB_FALSE;
                }
                def = ctx.classRuntime.lookup(subName, true);
            }
            if (def != null) {
                boolean ok = def.isA(supLower);
                if (ctx != null && !isDirectDependency(def)) {
                    recordVariance(subName, subLower, supLower, ok, def);
                }
                return ok ? SUB_TRUE : SUB_FALSE;
            }
            if (ctx != null) uncacheable = true;
            return SUB_UNKNOWN;
        }
        private B1RequestContext.ClassDef lookupClassDef(String targetLower) {
            for (B1RequestContext.ClassDef p = parentDef; p != null; p = p.parent()) {
                if (p.lower().equals(targetLower)) return p;
            }
            for (int i = 0; i < ifaces.size(); i++) {
                B1RequestContext.ClassDef iface = ifaces.get(i);
                if (iface.lower().equals(targetLower)) return iface;
            }
            for (int i = 0; i < traitDefs.size(); i++) {
                B1RequestContext.ClassDef trait = traitDefs.get(i);
                if (trait.lower().equals(targetLower)) return trait;
            }
            return ctx == null ? null : ctx.classDefinition(targetLower);
        }
        private String parentLowerOf(String scopeLower) {
            if (scopeLower.equals(lower)) return parentDef == null ? null : parentDef.lower();
            B1RequestContext.ClassDef def = lookupClassDef(scopeLower);
            if (def != null && ctx != null && !isDirectDependency(def)) uncacheable = true;
            return def == null || def.parent() == null ? null : def.parent().lower();
        }
        private String displayClassName(String scopeLower) {
            if (scopeLower == null) return null;
            if (scopeLower.equals(lower)) return name;
            B1RequestContext.ClassDef def = lookupClassDef(scopeLower);
            return def == null ? scopeLower : def.name();
        }
        String declaration(String ownerName, Sig sig) {
            String scope = sig.owner();
            String ret = sig.returnType() == null ? "" : ": " + formatSigType(sig.returnType(), scope);
            return (sig.returnsByRef() ? "& " : "") + ownerName + "::" + sig.name() + "(" + formatParams(sig.params(), scope) + ")" + ret;
        }
        private String formatParams(List<IrUnit.Param> params, String scope) {
            StringBuilder out = new StringBuilder();
            for (int i = 0; i < params.size(); i++) {
                IrUnit.Param p = params.get(i);
                if (i > 0) out.append(", ");
                if (p.type() != null) out.append(formatSigType(p.type(), scope)).append(' ');
                if (p.byRef()) out.append('&');
                if (p.variadic()) out.append("...");
                out.append('$').append(p.name());
                if (p.defaultValue() != null) out.append(" = ").append(defaultText(p.defaultValue()));
            }
            return out.toString();
        }
        private String formatSigType(String type, String scope) {
            if (!containsRelative(type)) return type;
            StringBuilder out = new StringBuilder();
            for (String part : type.split("[|]", -1)) {
                if (!out.isEmpty()) out.append('|');
                boolean nullable = part.startsWith("?");
                String bare = nullable ? part.substring(1) : part;
                if (nullable) out.append('?');
                String lo = AsciiCase.lower(bare);
                if (lo.equals("self") && scope != null) out.append(displayClassName(scope));
                else if (lo.equals("parent") && scope != null) {
                    String p = parentLowerOf(scope);
                    out.append(p != null ? displayClassName(p) : bare);
                } else out.append(bare);
            }
            return out.toString();
        }

        // -------------------------------------------------------- traits (zend_do_bind_traits)

        void bindTraits() {
            if (traitDefs.isEmpty()) return;
            // insteadof exclusions: trait (folded) -> excluded methods (folded)
            Map<String, Set<String>> excluded = new HashMap<>();
            List<IrUnit.TraitRule> rules = new ArrayList<>();
            for (IrUnit.TraitUse use : traits) rules.addAll(use.rules());
            for (IrUnit.TraitRule rule : rules) {
                if (rule.insteadOf().isEmpty()) continue;
                B1RequestContext.ClassDef from = traitNamed(rule.trait());
                String m = AsciiCase.lower(rule.method());
                if (!from.link().methodNames.containsKey(m))
                    throw fatal("A precedence rule was defined for " + from.name() + "::" + rule.method()
                            + " but this method does not exist", at);
                for (String other : rule.insteadOf()) {
                    B1RequestContext.ClassDef t = traitNamed(other);
                    if (t == from) throw fatal("Inconsistent insteadof definition. The method " + rule.method()
                            + " is to be used from " + from.name() + ", but " + from.name() + " is also on the exclude list", at);
                    excluded.computeIfAbsent(t.lower(), k -> new HashSet<>()).add(m);
                }
            }
            for (IrUnit.TraitRule rule : rules) {
                if (!rule.insteadOf().isEmpty() || rule.trait() == null) continue;
                B1RequestContext.ClassDef from = traitNamed(rule.trait());
                if (!from.link().methodNames.containsKey(AsciiCase.lower(rule.method())))
                    throw fatal("An alias was defined for " + from.name() + "::" + rule.method()
                            + " but this method does not exist", at);
            }
            Map<String, String> providedBy = new HashMap<>();
            for (B1RequestContext.ClassDef trait : traitDefs) {
                Map<String, Sig> traitSigs = trait.signatures();
                for (Map.Entry<String, String> e : trait.link().methodNames.entrySet()) {
                    String m = e.getKey();
                    B1Callable fn = trait.methods().get(m);
                    Sig sig = traitSigs.get(m);
                    if (sig == null) continue;
                    // aliases: T::m as [visibility] alias, or m as alias (any trait that has m)
                    for (IrUnit.TraitRule rule : rules) {
                        if (!rule.insteadOf().isEmpty() || !AsciiCase.lower(rule.method()).equals(m)) continue;
                        if (rule.trait() != null && traitNamed(rule.trait()) != trait) continue;
                        if (rule.alias() == null) continue;
                        Sig aliased = withVisibility(rule.alias(), sig, rule.visibility());
                        addTraitMethod(AsciiCase.lower(rule.alias()), aliased, fn, trait, providedBy);
                    }
                    if (excluded.getOrDefault(trait.lower(), Set.of()).contains(m)) continue;
                    int visibility = 0;
                    for (IrUnit.TraitRule rule : rules) {
                        if (!rule.insteadOf().isEmpty() || rule.alias() != null || rule.visibility() == 0) continue;
                        if (!AsciiCase.lower(rule.method()).equals(m)) continue;
                        if (rule.trait() != null && traitNamed(rule.trait()) != trait) continue;
                        visibility = rule.visibility();
                    }
                    addTraitMethod(m, withVisibility(sig.name(), sig, visibility), fn, trait, providedBy);
                }
            }
        }
        Sig withVisibility(String newName, Sig sig, int visibility) {
            int f = visibility == 0 ? sig.flags() : (sig.flags() & ~7) | visibility;
            return new Sig(newName, f, sig.params(), sig.returnType(), sig.at(), sig.tentativeOk(), lower, sig.override(),
                    sig.attributes());
        }
        void addTraitMethod(String m, Sig sig, B1Callable fn, B1RequestContext.ClassDef trait, Map<String, String> providedBy) {
            Sig existing = sigs.get(m);
            B1Callable current = table.get(m);
            boolean own = signatures.containsKey(m);
            if (own) {
                // the class's own method wins; an abstract trait method is checked against it (and is what it overrides)
                if (fn == null) {
                    checkCompatible(signatures.get(m), sig, name, trait.name());
                    overriding.add(m);
                }
                return;
            }
            if (fn == null) {
                // an abstract trait method: implemented already (another trait), or still abstract
                if (current != null) {
                    if (existing != null) checkCompatible(existing, sig, name, trait.name());
                    overriding.add(m);
                    return;
                }
                if (!abstracts.containsKey(m)) {
                    // a trait's property (and its abstract hooks) is copied into the class
                    abstracts.put(m, new B1Linkage.Abstract(m.startsWith("$") ? name : trait.name(), sig.name(), sig.flags(),
                            sig.params(), sig.returnType()));
                    names.put(m, sig.name());
                    sigs.put(m, sig);
                }
                return;
            }
            String previous = providedBy.get(m);
            if (previous != null) {
                throw fatal("Trait method " + trait.name() + "::" + sig.name() + " has not been applied as " + name + "::"
                        + sig.name() + ", because of collision with " + previous + "::" + sig.name(), at);
            }
            if (existing != null && current != null && existing.isFinal() && !own)
                throw fatal("Cannot override final method " + current.display + "()", at);
            if (abstracts.containsKey(m)) {
                if (existing != null) checkCompatible(sig, existing, name, abstracts.get(m).ownerName());
                overriding.add(m);
            }
            providedBy.put(m, trait.name());
            B1Callable copy = fn.copyFor(lower, name + "::" + sig.name(), sig.visibility(), sig.isStatic());
            table.put(m, copy);
            names.put(m, sig.name());
            sigs.put(m, sig);
            abstracts.remove(m);
        }
        B1RequestContext.ClassDef traitNamed(String traitName) {
            String folded = AsciiCase.lower(traitName);
            for (B1RequestContext.ClassDef t : traitDefs) if (t.lower().equals(folded)) return t;
            if (ctx != null) {
                B1RequestContext.ClassDef def = ctx.classDefinition(folded);
                if (def != null) throw fatal("Required Trait " + def.name() + " wasn't added to " + name, at);
            }
            throw fatal("Could not find trait " + traitName, at);
        }
        /** The traits' properties not already declared by the class (a conflicting one is fatal). */
        List<Prop> traitProps(List<Prop> own) {
            List<Prop> added = new ArrayList<>();
            boolean roClass = isReadonly();
            boolean enumClass = isEnum();
            for (B1RequestContext.ClassDef trait : traitDefs) {
                Map<String, List<IrUnit.Attribute>> attrs = trait.link().propertyAttributes;
                for (B1Linkage.Slot slot : traitSlots(trait)) {
                    if (enumClass) throw fatal("Enum " + displayName() + " cannot include properties", at);
                    boolean propRo = slot.declaration() != null && slot.declaration().isReadonly();
                    if (roClass && !propRo)
                        throw fatal("Readonly class " + displayName() + " cannot use trait with a non-readonly property "
                                + trait.name() + "::$" + slot.name(), at);
                    Prop p = new Prop(slot.name(), slot.visibility(), false, slot.declaration().type(),
                            slot.declaration().initial(), slot.declaration().initialized(),
                            attrs.getOrDefault(slot.name(), List.of()), propRo, slot.declaration().access());
                    mergeTraitProp(p, own, added, trait);
                }
                for (Map.Entry<String, B1RequestContext.Property> e : trait.properties().entrySet()) {
                    B1RequestContext.Property sp = e.getValue();
                    if (!sp.isStatic()) continue;
                    if (enumClass) throw fatal("Enum " + displayName() + " cannot include properties", at);
                    if (roClass)
                        throw fatal("Readonly class " + displayName() + " cannot use trait with a non-readonly property "
                                + trait.name() + "::$" + e.getKey(), at);
                    Prop p = new Prop(e.getKey(), sp.visibility(), true, sp.type(), sp.initial(), sp.initialized(),
                            attrs.getOrDefault(e.getKey(), List.of()), false);
                    mergeTraitProp(p, own, added, trait);
                }
            }
            return added;
        }
        List<B1Linkage.Slot> traitSlots(B1RequestContext.ClassDef trait) {
            B1RequestContext.MethodSites s = trait.sites();
            List<B1Linkage.Slot> slots = new ArrayList<>();
            for (int i = 0; i < s.names.length; i++)
                slots.add(new B1Linkage.Slot(s.names[i], s.visibility[i], null, null, null, s.declarations[i], false));
            return slots;
        }
        void mergeTraitProp(Prop p, List<Prop> own, List<Prop> added, B1RequestContext.ClassDef trait) {
            for (Prop q : own) if (q.name().equals(p.name())) {
                if (q.visibility() != p.visibility() || q.isStatic() != p.isStatic() || q.isReadonly() != p.isReadonly()
                        || !java.util.Objects.equals(q.type(), p.type())
                        || !sameDefault(q.initial(), p.initial()))
                    throw fatal(displayName() + " and " + trait.name() + " define the same property ($" + p.name()
                            + ") in the composition of " + displayName() + ". However, the definition differs and is considered incompatible. Class was composed", at);
                return;
            }
            for (Prop q : added) if (q.name().equals(p.name())) {
                if (q.visibility() != p.visibility() || q.isStatic() != p.isStatic() || q.isReadonly() != p.isReadonly()
                        || !java.util.Objects.equals(q.type(), p.type())
                        || !sameDefault(q.initial(), p.initial()))
                    throw fatal(displayName() + " and " + trait.name() + " define the same property ($" + p.name()
                            + ") in the composition of " + displayName() + ". However, the definition differs and is considered incompatible. Class was composed", at);
                return;
            }
            added.add(p);
        }
        boolean sameDefault(Object a, Object b) {
            if (a instanceof B1Linkage.Deferred || b instanceof B1Linkage.Deferred) return java.util.Objects.equals(a, b);
            return B1RequestContext.identical(a, b, true) == Boolean.TRUE;
        }

        // -------------------------------------------------------- interfaces (zend_do_implement_interfaces)

        /** zend_do_implement_interfaces' ce->interfaces: the parent's, the declared ones, then each declared one's
         * own interfaces, last first (duplicates skipped). */
        void addInterfaces(List<B1RequestContext.ClassDef> declared, Set<String> ancestors, List<String> ifaceNames) {
            List<B1RequestContext.ClassDef> added = new ArrayList<>();
            for (B1RequestContext.ClassDef iface : declared)
                if (ancestors.add(iface.lower())) { ifaceNames.add(iface.name()); added.add(iface); }
            for (B1RequestContext.ClassDef iface : added) {
                List<String> inherited = iface.link().interfaceNames;
                for (int j = inherited.size() - 1; j >= 0; j--)
                    if (ancestors.add(AsciiCase.lower(inherited.get(j)))) ifaceNames.add(inherited.get(j));
            }
        }
        void implementInterfaces() {
            for (B1RequestContext.ClassDef iface : interfacesToImplement()) {
                for (Map.Entry<String, B1Linkage.Abstract> e : iface.link().abstracts.entrySet()) {
                    String m = e.getKey();
                    B1Linkage.Abstract required = e.getValue();
                    Sig impl = sigs.get(m);
                    B1Callable fn = table.get(m);
                    if (impl == null && fn == null) {
                        B1Linkage.Abstract existing = abstracts.get(m);
                        if (existing == null || iface.link().ancestors.contains(AsciiCase.lower(existing.ownerName()))) {
                            abstracts.put(m, required);
                            names.put(m, required.name());
                            Sig ifaceSig = iface.signatures().get(m);
                            if (ifaceSig != null) sigs.put(m, ifaceSig);
                        }
                        continue;
                    }
                    if (fn != null) prototypes.put(m, AsciiCase.lower(required.ownerName()));
                    if (fn != null && (m.equals("__construct") || fn.root == null || fn.root.equals(fn.scope)))
                        table.put(m, fn.withInheritance(fn.access, AsciiCase.lower(required.ownerName())));
                    if (impl == null) continue; // a builtin parent's method
                    overriding.add(m);
                    if (impl.visibility() != 1)
                        throw fatal("Access level to " + implementor(m) + "::" + impl.name() + "() must be public (as in class "
                                + required.ownerName() + ")", impl.at());
                    boolean builtinTentative = required.returnType() != null
                            && B1Linkage.BUILTIN_NAMES.containsKey(AsciiCase.lower(required.ownerName()));
                    Sig requiredSig = new Sig(required.name(), required.flags(), required.params(),
                            builtinTentative ? null : required.returnType(), null, false, AsciiCase.lower(required.ownerName()));
                    if (!compatible(impl, requiredSig))
                        throw fatal("Declaration of " + declaration(implementor(m), impl) + " must be compatible with "
                                + declaration(required.ownerName(), requiredSig), impl.at());
                    if (builtinTentative)
                        tentative(impl, required, m);
                }
            }
        }
        /** The class whose method this is, by name (its own, inherited or a trait's copy). */
        String implementor(String m) {
            B1Callable fn = table.get(m);
            if (fn != null && fn.display != null && fn.display.contains("::")) return fn.display.substring(0, fn.display.indexOf("::"));
            return name;
        }
        /** A builtin interface's tentative return type: an incompatible declaration is deprecated, not fatal. */
        void tentative(Sig impl, B1Linkage.Abstract required, String m) {
            if (impl.tentativeOk() || !signatures.containsKey(m)) return;
            String declared = impl.returnType();
            String type = required.returnType();
            if (declared != null && isSubtype(declared, impl.owner(), type, AsciiCase.lower(required.ownerName())))
                return;
            diagnostics.add(new B1Linkage.Diagnostic("Deprecated", "Return type of " + name + "::" + impl.name() + "("
                    + params(impl.params()) + ")" + (declared == null ? "" : ": " + declared)
                    + " should either be compatible with " + required.ownerName() + "::" + required.name() + "("
                    + params(required.params()) + "): " + type + ", or the #[\\ReturnTypeWillChange] attribute should be used to temporarily suppress the notice", impl.at()));
        }
        /** Interfaces newly implemented by this class, with ancestor interfaces ordered before derived ones. */
        List<B1RequestContext.ClassDef> interfacesToImplement() {
            Set<String> seen = new HashSet<>();
            if (parentDef != null) seen.addAll(parentDef.link().ancestors);
            List<B1RequestContext.ClassDef> ordered = new ArrayList<>();
            for (B1RequestContext.ClassDef iface : ifaces) collectInterfacesPostOrder(iface, seen, ordered);
            return ordered;
        }
        void collectInterfacesPostOrder(B1RequestContext.ClassDef iface, Set<String> seen, List<B1RequestContext.ClassDef> ordered) {
            if (!seen.add(iface.lower())) return;
            for (String inherited : iface.link().interfaceNames) {
                B1RequestContext.ClassDef def = ctx == null ? null : ctx.classDefinition(AsciiCase.lower(inherited));
                if (def != null) collectInterfacesPostOrder(def, seen, ordered);
            }
            ordered.add(iface);
        }
        List<B1RequestContext.ClassDef> allInterfaces() {
            List<B1RequestContext.ClassDef> all = new ArrayList<>();
            for (B1RequestContext.ClassDef iface : ifaces) collectInterfaces(iface, all);
            return all;
        }
        void collectInterfaces(B1RequestContext.ClassDef iface, List<B1RequestContext.ClassDef> all) {
            if (all.contains(iface)) return;
            all.add(iface);
            for (String inherited : iface.link().interfaceNames) {
                B1RequestContext.ClassDef def = ctx == null ? null : ctx.classDefinition(AsciiCase.lower(inherited));
                if (def != null) collectInterfaces(def, all);
            }
        }

        // -------------------------------------------------------- abstract methods (zend_verify_abstract_class)

        void verifyAbstract() {
            List<B1Linkage.Abstract> missing = new ArrayList<>(abstracts.values());
            StringBuilder list = new StringBuilder();
            for (int i = 0; i < Math.min(3, missing.size()); i++) {
                if (i > 0) list.append(", ");
                list.append(missing.get(i).ownerName()).append("::").append(missing.get(i).name());
            }
            if (missing.size() > 3) list.append(", ...");
            if (isEnum()) {
                throw fatal("Enum " + name + " must implement " + missing.size() + " abstract method" + (missing.size() > 1 ? "s" : "")
                        + " (" + list + ")", at, false);
            }
            throw fatal("Class " + name + " contains " + missing.size() + " abstract method" + (missing.size() > 1 ? "s" : "")
                    + " and must therefore be declared abstract or implement the remaining method" + (missing.size() > 1 ? "s" : "") + " (" + list + ")", at, false);
        }

        // -------------------------------------------------------- properties

        void layoutOfParent(List<B1Linkage.Slot> slots, Map<String, B1RequestContext.Property> properties) {
            B1RequestContext.MethodSites s = parentDef.sites();
            String parentLower = parentDef.lower();
            for (int i = 0; i < s.names.length; i++) {
                String owner = s.owners[i] == null ? parentLower : s.owners[i];
                String ownerName = s.ownerNames[i] == null ? parentDef.name() : s.ownerNames[i];
                slots.add(new B1Linkage.Slot(s.names[i], s.visibility[i], owner, ownerName,
                        s.roots[i] == null ? owner : s.roots[i], s.declarations[i], (s.access[i] & 8) != 0));
            }
            for (Map.Entry<String, B1RequestContext.Property> e : parentDef.properties().entrySet()) {
                B1RequestContext.Property p = e.getValue();
                if (!p.isStatic()) continue;
                String owner = p.owner() == null ? parentLower : p.owner();
                // the set visibility goes with it: Child::$name is checked as the declaring class's
                properties.put(e.getKey(), new B1RequestContext.Property(p.type(), true, p.initialized(), p.initial(),
                        owner, p.visibility(), p.isReadonly(), p.access()));
            }
        }
        void declareProperty(Prop p, List<B1Linkage.Slot> slots, Map<String, B1RequestContext.Property> properties) {
            if (p.initial() instanceof B1Linkage.Deferred) deferred = true;
            B1RequestContext.Property declaration = new B1RequestContext.Property(p.type(), p.isStatic(), p.initialized(),
                    p.initial(), lower, p.visibility(), p.isReadonly(), p.access());
            if (p.isStatic()) {
                B1RequestContext.Property inherited = properties.get(p.name());
                if (inherited != null && inherited.visibility() != 4) {
                    checkRedeclared(p, inherited.visibility(), inherited.type(), inherited.isReadonly(), inherited.owner(),
                            inherited.access());
                    overridingProps.add(p.name());
                }
                int slot = lastSlot(slots, p.name());
                if (slot >= 0 && slots.get(slot).visibility() != 4)
                    throw fatal("Cannot redeclare non static " + ownerName(slots.get(slot)) + "::$" + p.name()
                            + " as static " + displayName() + "::$" + p.name(), at);
                properties.put(p.name(), declaration);
                return;
            }
            B1RequestContext.Property inheritedStatic = properties.get(p.name());
            if (inheritedStatic != null && inheritedStatic.isStatic() && inheritedStatic.visibility() != 4)
                throw fatal("Cannot redeclare static " + displayOf(inheritedStatic.owner()) + "::$" + p.name()
                        + " as non static " + displayName() + "::$" + p.name(), at);
            int i = lastSlot(slots, p.name());
            if (i >= 0) {
                B1Linkage.Slot old = slots.get(i);
                if (old.visibility() == 4) {
                    // a parent's private property stays; this one gets its own slot (ZEND_ACC_CHANGED)
                    declaration = verifiedHooks(p, declaration);
                    slots.add(new B1Linkage.Slot(p.name(), p.visibility(), lower, name, lower, declaration, true));
                    return;
                }
                checkRedeclared(p, old.visibility(), old.declaration() == null ? null : old.declaration().type(),
                        old.declaration() != null && old.declaration().isReadonly(), old.owner(),
                        old.declaration() == null ? null : old.declaration().access());
                overridingProps.add(p.name());
                IrUnit.PropertyAccess access = inheritedHooks(p.access(), old.declaration() == null ? null : old.declaration().access());
                if (access != p.access()) declaration = new B1RequestContext.Property(p.type(), false, p.initialized(),
                        p.initial(), lower, p.visibility(), p.isReadonly(), access);
                declaration = verifiedHooks(p, declaration);
                slots.set(i, new B1Linkage.Slot(p.name(), p.visibility(), lower, name, old.root(), declaration, old.changed()));
                return;
            }
            slots.add(new B1Linkage.Slot(p.name(), p.visibility(), lower, name, lower, verifiedHooks(p, declaration), false));
        }
        /** zend_verify_hooked_property for an own hooked property of a class with a parent (a class without one had it
         * when compiled): its virtual-ness is now known; one that stays backed without a type or default is null. */
        B1RequestContext.Property verifiedHooks(Prop p, B1RequestContext.Property declaration) {
            IrUnit.PropertyAccess access = declaration.access();
            if (parentDef == null || access == null || !props.contains(p)) return declaration;
            boolean hooked = access.get() || access.set() || access.virtual()
                    || access.is(IrUnit.PropertyAccess.ABSTRACT_GET | IrUnit.PropertyAccess.ABSTRACT_SET);
            if (!hooked) return declaration;
            String error = pl.codeloom.php.ir.PhpIrLowerer.hookedPropertyError(displayName(), p.name(), access, p.initialized());
            if (error != null) throw fatal(error, at);
            if (access.virtual() || declaration.type() != null || declaration.initialized()) return declaration;
            return new B1RequestContext.Property(declaration.type(), false, true, null, declaration.owner(),
                    declaration.visibility(), declaration.isReadonly(), access);
        }
        /** zend_do_inheritance of property hooks: a redeclaration keeps the parent's hooks it doesn't declare itself;
         * a plain redeclaration is backed. */
        IrUnit.PropertyAccess inheritedHooks(IrUnit.PropertyAccess own, IrUnit.PropertyAccess parent) {
            if (parent == null || !parent.get() && !parent.set()
                    && !parent.is(IrUnit.PropertyAccess.ABSTRACT_GET) && !parent.is(IrUnit.PropertyAccess.ABSTRACT_SET)) {
                // a redeclaration of a backed property is backed (do_inherit_property)
                if (own != null && own.virtual() && (parent == null || !parent.virtual()))
                    return new IrUnit.PropertyAccess(own.setVisibility(), own.get(), own.set(), false, own.flags());
                return own;
            }
            if (own == null) {
                int flags = parent.flags() & (IrUnit.PropertyAccess.ABSTRACT_GET | IrUnit.PropertyAccess.ABSTRACT_SET | IrUnit.PropertyAccess.ABSTRACT);
                return new IrUnit.PropertyAccess(0, parent.get(), parent.set(), false, flags);
            }
            int flags = own.flags();
            if (!own.get() && parent.is(IrUnit.PropertyAccess.ABSTRACT_GET) && !own.is(IrUnit.PropertyAccess.ABSTRACT_GET))
                flags |= IrUnit.PropertyAccess.ABSTRACT_GET;
            if (!own.set() && parent.is(IrUnit.PropertyAccess.ABSTRACT_SET) && !own.is(IrUnit.PropertyAccess.ABSTRACT_SET))
                flags |= IrUnit.PropertyAccess.ABSTRACT_SET;
            if ((flags & (IrUnit.PropertyAccess.ABSTRACT_GET | IrUnit.PropertyAccess.ABSTRACT_SET)) != 0)
                flags |= IrUnit.PropertyAccess.ABSTRACT;
            return new IrUnit.PropertyAccess(own.setVisibility(), own.get() || parent.get(), own.set() || parent.set(),
                    own.virtual() && parent.virtual(), flags);
        }
        /** do_inherit_property's checks of a redeclared (not private) parent property, in php-src's order. */
        void checkRedeclared(Prop p, int parentVisibility, String parentType, boolean parentReadonly, String parentOwner,
                             IrUnit.PropertyAccess parentAccess) {
            checkRedeclared(p, parentVisibility, parentType, parentReadonly, parentAccess, displayOf(parentOwner), parentOwner);
        }
        void checkRedeclared(Prop p, int parentVisibility, String parentType, boolean parentReadonly,
                             IrUnit.PropertyAccess parentAccess, String parentName, String parentOwner) {
            int parentSet = setVisibility(parentAccess, parentReadonly);
            // private(set) is implicitly final
            if (parentSet == 4 || parentAccess != null && parentAccess.is(IrUnit.PropertyAccess.FINAL))
                throw fatal("Cannot override final property " + parentName + "::$" + p.name(), at);
            // an abstract property may be implemented by a readonly one and the other way round
            boolean parentAbstract = parentAccess != null && parentAccess.is(IrUnit.PropertyAccess.ABSTRACT);
            if (p.isReadonly() != parentReadonly && !parentAbstract)
                throw fatal("Cannot redeclare " + (p.isReadonly() ? "non-readonly" : "readonly") + " property "
                        + parentName + "::$" + p.name() + " as " + (p.isReadonly() ? "readonly " : "non-readonly ")
                        + displayName() + "::$" + p.name(), at);
            int childSet = setVisibility(p.access(), p.isReadonly());
            // a get-only virtual parent property has no set visibility to keep
            boolean parentGet = parentAccess != null && (parentAccess.get() || parentAccess.is(IrUnit.PropertyAccess.ABSTRACT_GET));
            boolean parentSetHook = parentAccess != null && (parentAccess.set() || parentAccess.is(IrUnit.PropertyAccess.ABSTRACT_SET));
            boolean getOnlyVirtual = parentAccess != null && parentAccess.virtual() && parentGet && !parentSetHook;
            if (childSet != 0 && !getOnlyVirtual) {
                // adding set protection is fine up to the parent's (its full visibility when it has none)
                int limit = parentSet != 0 ? parentSet : parentVisibility;
                if (childSet > limit)
                    throw fatal("Set access level of " + displayName() + "::$" + p.name() + " must be "
                            + (parentSet == 2 ? "protected(set)" : "omitted") + " (as in class " + parentName + ")"
                            + (parentSet != 0 ? " or weaker" : ""), at);
            }
            if (p.visibility() > parentVisibility)
                throw fatal("Access level to " + displayName() + "::$" + p.name() + " must be " + (parentVisibility == 1 ? "public"
                        : "protected") + " (as in class " + parentName + ")" + (parentVisibility == 2 ? " or weaker" : ""), at);
            if (!java.util.Objects.equals(p.type(), parentType)) {
                if (parentType == null) throw fatal("Type of " + displayName() + "::$" + p.name() + " must not be defined (as in class " + parentName + ")", at);
                // prop_get_variance: a virtual property's type is covariant without a set hook, contravariant without get
                String variance = getOnlyVirtual ? "subtype of "
                        : parentAccess != null && parentAccess.virtual() && parentSetHook && !parentGet ? "supertype of " : "";
                boolean compatible = p.type() != null && switch (variance) {
                    case "subtype of " -> isSubtype(p.type(), lower, parentType, parentOwner);
                    case "supertype of " -> isSubtype(parentType, parentOwner, p.type(), lower);
                    default -> false;
                };
                if (!compatible) throw fatal("Type of " + displayName() + "::$" + p.name() + " must be " + variance + parentType
                        + " (as in class " + parentName + ")", at);
            }
        }
        /** do_interface_implementation's properties: an interface's property a class (or interface) declares, itself
         * or through its parent or traits, is checked as a redeclared parent property; one it does not declare is
         * inherited (its abstract hooks keep the class abstract). */
        void interfaceProperties(List<B1Linkage.Slot> slots, Map<String, B1RequestContext.Property> properties) {
            for (B1RequestContext.ClassDef iface : interfacesToImplement()) {
                B1RequestContext.MethodSites s = iface.sites();
                for (int k = 0; k < s.names.length; k++) {
                    String prop = s.names[k];
                    B1RequestContext.Property required = s.declarations[k];
                    B1RequestContext.Property staticProp = properties.get(prop);
                    if (staticProp != null && staticProp.isStatic() && staticProp.visibility() != 4)
                        throw fatal("Cannot redeclare static " + displayOf(staticProp.owner()) + "::$" + prop
                                + " as non static " + iface.name() + "::$" + prop, at);
                    int i = lastSlot(slots, prop);
                    B1Linkage.Slot slot = i < 0 ? null : slots.get(i);
                    if (slot != null && !(slot.visibility() == 4 && !lower.equals(slot.owner()))) {
                        B1RequestContext.Property d = slot.declaration();
                        Prop declared = new Prop(prop, slot.visibility(), false, d == null ? null : d.type(),
                                d == null ? null : d.initial(), d == null || d.initialized(), List.of(),
                                d != null && d.isReadonly(), d == null ? null : d.access());
                        checkRedeclared(declared, required.visibility(), required.type(), required.isReadonly(),
                                required.access(), iface.name(), iface.lower());
                        overridingProps.add(prop);
                        continue;
                    }
                    slots.add(new B1Linkage.Slot(prop, required.visibility(), iface.lower(), iface.name(), iface.lower(),
                            required, false));
                }
            }
        }
        /** inherit_property_hook's abstract hooks a property implements without a hook of its own: a backed property
         * always implements get, and set unless it is readonly (property_has_operation). */
        void implementedHooks(List<B1Linkage.Slot> slots) {
            abstracts.entrySet().removeIf(e -> {
                String m = e.getValue().name();
                int sep = m.lastIndexOf("::");
                if (!m.startsWith("$") || sep < 0) return false;
                int i = lastSlot(slots, m.substring(1, sep));
                if (i < 0) return false;
                B1RequestContext.Property d = slots.get(i).declaration();
                if (d == null || d.isStatic()) return d == null;
                IrUnit.PropertyAccess access = d.access();
                boolean backed = access == null || !access.virtual();
                return backed && (AsciiCase.lower(m).endsWith("::get") || !d.isReadonly());
            });
        }
        /** A property's set visibility flag (ZEND_ACC_PPP_SET_MASK): 2 protected(set), 4 private(set), 0 none; an explicit
         * public(set) counts as none; readonly without one is implicitly protected(set). */
        static int setVisibility(IrUnit.PropertyAccess access, boolean readonly) {
            int set = access == null ? 0 : access.setVisibility();
            if (set == 1) return 0;
            return set == 0 && readonly ? 2 : set;
        }
        String displayOf(String ownerLower) {
            if (ownerLower == null) return parentDef == null ? name : parentDef.name();
            if (ownerLower.equals(lower)) return name;
            for (B1RequestContext.ClassDef c = parentDef; c != null; c = c.parent()) if (c.lower().equals(ownerLower)) return c.name();
            return ownerLower;
        }
        String ownerName(B1Linkage.Slot slot) { return slot.ownerName() == null ? name : slot.ownerName(); }
        int lastSlot(List<B1Linkage.Slot> slots, String prop) {
            for (int i = slots.size() - 1; i >= 0; i--) if (slots.get(i).name().equals(prop)) return i;
            return -1;
        }

        // -------------------------------------------------------- #[\Override] (zend_inheritance_check_override)

        /** Whether an own method m overrides the parent's: a private parent method (not abstract) does not count,
         * nor a constructor unless the parent's is abstract or implements an abstract one (its prototype). */
        boolean overrides(String m, Sig parentSig, B1Callable inherited, B1Linkage.Abstract parentAbstract) {
            boolean ctor = m.equals("__construct");
            if (parentSig != null) {
                if (parentSig.visibility() == 4 && !parentSig.isAbstract()) return false;
                return !ctor || parentSig.isAbstract()
                        || inherited != null && inherited.root != null && !inherited.root.equals(inherited.scope);
            }
            if (inherited != null) return (!ctor || inherited.root != null && !inherited.root.equals(inherited.scope))
                    && inherited.visibility != 4;
            return parentAbstract != null;
        }
        /** inherit_property_hook: a hook's #[\Override] also matches a parent property with the hook's operation
         * (property_has_operation: a backed property gets, and sets unless it is readonly). */
        private boolean inheritedOperation(String method) {
            int sep = method.indexOf("::");
            if (parentDef == null || !method.startsWith("$") || sep < 0) return false;
            String prop = method.substring(1, sep);
            B1RequestContext.MethodSites s = parentDef.sites();
            for (int k = s.names.length - 1; k >= 0; k--) {
                B1RequestContext.Property p = s.declarations[k];
                if (!s.names[k].equals(prop) || p == null || p.visibility() == 4) continue;
                if (p.access() != null && p.access().virtual()) return false;
                return AsciiCase.lower(method).endsWith("::get") || !p.isReadonly();
            }
            return false;
        }
        /** The class's own and trait methods, then its own and trait properties, with #[\Override] and nothing to
         * override: PHP's compile error, at the method's declaration (a property's: the class's). */
        void checkOverrides(List<Prop> ownProps) {
            int nul = name.indexOf('\0');
            String display = nul >= 0 ? name.substring(0, nul) : name;
            for (Map.Entry<String, Sig> e : sigs.entrySet()) {
                Sig sig = e.getValue();
                if (sig.override() && lower.equals(sig.owner()) && !overriding.contains(e.getKey()) && !inheritedOperation(sig.name()))
                    throw fatal(display + "::" + sig.name() + "() has #[\\Override] attribute, but no matching parent method exists",
                            sig.at());
            }
            for (Prop p : ownProps) if (p.override() && !overridingProps.contains(p.name()))
                throw fatal(display + "::$" + p.name() + " has #[\\Override] attribute, but no matching parent property exists", at);
        }

        // -------------------------------------------------------- constants

        Map<String, B1Linkage.ConstDef> constants() {
            LinkedHashMap<String, B1Linkage.ConstDef> consts = new LinkedHashMap<>();
            for (B1Linkage.ConstDef c : constants) {
                if (!c.evaluated()) deferred = true;
                consts.put(c.name(), c);
            }
            for (B1RequestContext.ClassDef trait : traitDefs)
                for (B1Linkage.ConstDef c : trait.link().constants.values()) {
                    B1Linkage.ConstDef own = consts.get(c.name());
                    if (own != null) continue;
                    java.util.List<B1Callable> closureFns = c.closureFunctions() != null ? c.closureFunctions()
                            : trait.link().decl != null && trait.link().decl.unitFunctions != null ? trait.link().decl.unitFunctions : null;
                    consts.put(c.name(), new B1Linkage.ConstDef(c.name(), lower, name, c.visibility(), c.isFinal(), c.value(), c.expr(), c.type(), closureFns));
                    if (!c.evaluated()) deferred = true;
                }
            if (parentDef != null) for (B1Linkage.ConstDef c : parentDef.link().constants.values()) {
                if (c.visibility() == 4) continue;
                B1Linkage.ConstDef own = consts.get(c.name());
                if (own != null) {
                    if (c.isFinal()) throw fatal(name + "::" + c.name() + " cannot override final constant "
                            + c.ownerName() + "::" + c.name(), at);
                    if (own.visibility() > c.visibility())
                        throw fatal("Access level to " + name + "::" + c.name() + " must be " + (c.visibility() == 1 ? "public" : "protected")
                                + " (as in class " + c.ownerName() + ")" + (c.visibility() == 2 ? " or weaker" : ""), at);
                    continue;
                }
                consts.put(c.name(), c);
            }
            for (B1RequestContext.ClassDef iface : allInterfaces())
                for (B1Linkage.ConstDef c : iface.link().constants.values()) {
                    B1Linkage.ConstDef own = consts.get(c.name());
                    if (own != null) {
                        if (own != c && c.isFinal() && !own.owner().equals(c.owner()))
                            throw fatal(name + "::" + c.name() + " cannot override final constant " + c.ownerName() + "::" + c.name(), at);
                        continue;
                    }
                    consts.put(c.name(), c);
                }
            return consts;
        }

        // -------------------------------------------------------- diagnostics

        pl.codeloom.php.ir.PhpCompileFatal fatal(String message, IrSourceSpan where) { return fatal(message, where, true); }
        pl.codeloom.php.ir.PhpCompileFatal fatal(String message, IrSourceSpan where, boolean compile) {
            if (ctx == null) throw new IllegalStateException("standalone link failed: " + message);
            return ctx.linkFatal(message, where == null ? at : where);
        }
    }

    /** zend_get_function_declaration: Class::name(params): type. */
    static String declaration(String owner, Sig sig) {
        return owner + "::" + sig.name() + "(" + params(sig.params()) + ")" + (sig.returnType() == null ? "" : ": " + sig.returnType());
    }
    static String params(List<IrUnit.Param> params) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < params.size(); i++) {
            IrUnit.Param p = params.get(i);
            if (i > 0) out.append(", ");
            if (p.type() != null) out.append(p.type()).append(' ');
            if (p.byRef()) out.append('&');
            if (p.variadic()) out.append("...");
            out.append('$').append(p.name());
            if (p.defaultValue() != null) out.append(" = ").append(defaultText(p.defaultValue()));
        }
        return out.toString();
    }
    private static String defaultText(IrUnit.Expr value) {
        return switch (value) {
            case IrUnit.Literal(Object v) when v == null -> "null";
            case IrUnit.Literal(Boolean b) -> b ? "true" : "false";
            case IrUnit.Literal(Long n) -> n.toString();
            case IrUnit.Literal(Double d) -> pl.codeloom.php.ir.PhpFloatFormat.formatDouble(d, 17);
            case IrUnit.Literal(String s) -> "'" + (s.length() > 10 ? s.substring(0, 10) + "..." : s) + "'";
            case IrUnit.ArrayValue a -> a.items().isEmpty() ? "[]" : "[...]";
            case IrUnit.Constant(String n, String fallback) -> n;
            case IrUnit.ClassConstant(IrUnit.Expr cls, String n, IrUnit.Expr d) when d == null && cls instanceof IrUnit.Literal(String c) -> c + "::" + n;
            default -> "<expression>";
        };
    }
}
