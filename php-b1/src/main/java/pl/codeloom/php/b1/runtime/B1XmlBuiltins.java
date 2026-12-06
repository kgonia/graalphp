package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.core.xml.LibxmlCore;
import pl.codeloom.php.core.xml.LibxmlError;
import pl.codeloom.php.core.xml.LibxmlState;
import pl.codeloom.php.core.xml.SimpleXmlCore;
import pl.codeloom.php.core.xml.SxeRef;
import pl.codeloom.php.core.xml.XmlNode;
import pl.codeloom.php.core.xml.XmlStrings;

import java.util.List;
import java.util.Map;

/**
 * ext/libxml, ext/dom and ext/simplexml global builtins on B1: {@code libxml_*}, {@code simplexml_load_string},
 * {@code simplexml_load_file}, {@code simplexml_import_dom}, and {@code dom_import_simplexml}, plus class
 * installation for all DOM, SimpleXML, and LibXMLError classes.
 */
final class B1XmlBuiltins extends B1Module {
    private static final int USE_INTERNAL_ERRORS = 1, GET_ERRORS = 2, GET_LAST_ERROR = 3, CLEAR_ERRORS = 4,
            DISABLE_ENTITY_LOADER = 5, SET_EXTERNAL_LOADER = 6, GET_EXTERNAL_LOADER = 7, SET_STREAMS_CONTEXT = 8,
            SXE_LOAD_STRING = 9, SXE_LOAD_FILE = 10, SXE_IMPORT_DOM = 11, DOM_IMPORT_SXE = 12;

    static void register(B1BuiltinRegistry.Builder b) {
        B1XmlBuiltins m = new B1XmlBuiltins();
        b.add("libxml_use_internal_errors", m, USE_INTERNAL_ERRORS);
        b.add("libxml_get_errors", m, GET_ERRORS);
        b.add("libxml_get_last_error", m, GET_LAST_ERROR);
        b.add("libxml_clear_errors", m, CLEAR_ERRORS);
        b.add("libxml_disable_entity_loader", m, DISABLE_ENTITY_LOADER);
        b.add("libxml_set_external_entity_loader", m, SET_EXTERNAL_LOADER);
        b.add("libxml_get_external_entity_loader", m, GET_EXTERNAL_LOADER);
        b.add("libxml_set_streams_context", m, SET_STREAMS_CONTEXT);
        b.add("simplexml_load_string", m, SXE_LOAD_STRING);
        b.add("simplexml_load_file", m, SXE_LOAD_FILE);
        b.add("simplexml_import_dom", m, SXE_IMPORT_DOM);
        b.add("dom_import_simplexml", m, DOM_IMPORT_SXE);
    }

    /** Installs all XML interfaces and classes into a new request's class table (parent-first order). */
    static void installClasses(Map<String, B1RequestContext.ClassDef> into) {
        B1DomClasses.installClasses(into);
        B1SimpleXmlClasses.installClasses(into);
    }

    @Override
    protected Object run(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        try {
            return exec(ctx, fn, args);
        } catch (RuntimeException ex) {
            throw B1XmlState.mapException(ctx, fn.name, ex);
        }
    }

    private static Object exec(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        LibxmlState libxml = ctx.builtins().core.libxml;
        switch (fn.id) {
            case USE_INTERNAL_ERRORS: {
                Boolean use = has(args, 0) && args[0] != null ? Boolean.valueOf(bool(ctx, fn, args[0], 0)) : null;
                return Boolean.valueOf(LibxmlCore.useInternalErrors(libxml, use));
            }
            case GET_ERRORS: {
                List<LibxmlError> errs = LibxmlCore.getErrors(libxml);
                B1Array out = new B1Array(errs.size());
                for (LibxmlError err : errs) {
                    B1Object obj = B1XmlState.wrapLibxmlError(ctx, err);
                    try {
                        out.append(ctx, obj);
                    } finally {
                        B1Object.release(ctx, obj);
                    }
                }
                return out;
            }
            case GET_LAST_ERROR: {
                LibxmlError err = LibxmlCore.getLastError(libxml);
                return err == null ? Boolean.FALSE : B1XmlState.wrapLibxmlError(ctx, err);
            }
            case CLEAR_ERRORS:
                LibxmlCore.clearErrors(libxml);
                return null;
            case DISABLE_ENTITY_LOADER: {
                boolean disable = !has(args, 0) || bool(ctx, fn, args[0], 0);
                ctx.diagnostic("Deprecated",
                        "Function libxml_disable_entity_loader() is deprecated since 8.0, as external entity loading is disabled by default");
                return Boolean.valueOf(LibxmlCore.disableEntityLoader(libxml, disable));
            }
            case SET_EXTERNAL_LOADER: {
                Object cb = args[0];
                if (cb != null) {
                    B1ArrayBuiltins.callback(ctx, fn, cb, 0, true);
                }
                ctx.builtins().xml.setExternalEntityLoader(ctx, cb);
                return Boolean.TRUE;
            }
            case GET_EXTERNAL_LOADER:
                return ctx.builtins().xml.getExternalEntityLoader();
            case SET_STREAMS_CONTEXT: {
                B1XmlState.validateStreamsContext(ctx, args[0]);
                ctx.builtins().xml.setStreamsContext(ctx, args[0]);
                return null;
            }
            case SXE_LOAD_STRING:
                return loadString(ctx, fn, args);
            case SXE_LOAD_FILE:
                return loadFile(ctx, fn, args);
            case SXE_IMPORT_DOM:
                return importDom(ctx, fn, args);
            case DOM_IMPORT_SXE:
                return exportDom(ctx, fn, args);
            default:
                throw new IllegalStateException(fn.name);
        }
    }

    private static Object loadString(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        byte[] data = str(ctx, fn, args[0], 0);
        String className = validateClassName(ctx, fn, args, 1);
        long opts = lng(ctx, fn, args, 2, 0L);
        String ns = has(args, 3) ? XmlStrings.str(str(ctx, fn, args[3], 3)) : "";
        boolean isPrefix = bool(ctx, fn, args, 4, false);
        SxeRef ref;
        try {
            ref = SimpleXmlCore.loadStringRef(ctx.xmlBackend(), ctx.builtins().core.libxml, data, opts, ns, isPrefix);
        } finally {
            B1XmlState.drainSimpleXmlWarnings(ctx, fn.name, data);
        }
        return ref == null ? Boolean.FALSE : B1XmlState.wrapSxe(ctx, ref, className);
    }

    private static Object loadFile(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        byte[] filename = str(ctx, fn, args[0], 0);
        String className = validateClassName(ctx, fn, args, 1);
        long opts = lng(ctx, fn, args, 2, 0L);
        String ns = has(args, 3) ? XmlStrings.str(str(ctx, fn, args[3], 3)) : "";
        boolean isPrefix = bool(ctx, fn, args, 4, false);
        byte[] data = B1XmlState.readFileBytes(ctx, fn.name, filename);
        if (data == null) {
            return Boolean.FALSE;
        }
        SxeRef ref;
        try {
            ref = SimpleXmlCore.loadFileRef(ctx.xmlBackend(), ctx.builtins().core.libxml,
                    data, XmlStrings.str(filename), opts, ns, isPrefix);
        } finally {
            B1XmlState.drainSimpleXmlWarnings(ctx, fn.name, data);
        }
        return ref == null ? Boolean.FALSE : B1XmlState.wrapSxe(ctx, ref, className);
    }

    private static Object importDom(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        Object raw = args[0];
        String className = validateClassName(ctx, fn, args, 1);
        XmlNode node;
        if (raw instanceof B1InternalObject in && in.internal() instanceof B1XmlState.DomNodeHandle dh && dh.node != null) {
            node = dh.node;
        } else if (raw instanceof B1InternalObject in && in.internal() instanceof B1XmlState.SxeHandle sh && sh.ref != null) {
            node = SimpleXmlCore.firstNode(sh.ref);
        } else {
            throw ctx.error("TypeError", fn.name + "(): Argument #1 ($node) must be a valid XML node");
        }
        SxeRef imported = SimpleXmlCore.importDomRef(node);
        if (imported == null) {
            ctx.diagnostic("Warning", fn.name + "(): Invalid Nodetype to import");
            return null;
        }
        return B1XmlState.wrapSxe(ctx, imported, className);
    }

    private static Object exportDom(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        Object raw = args[0];
        if (!(raw instanceof B1Object)) {
            throw typeError(ctx, fn, 0, "object", raw);
        }
        XmlNode node = null;
        if (raw instanceof B1InternalObject in && in.internal() instanceof B1XmlState.SxeHandle sh && sh.ref != null) {
            node = SimpleXmlCore.exportDom(sh.ref);
        } else if (raw instanceof B1InternalObject in && in.internal() instanceof B1XmlState.DomNodeHandle dh && dh.node != null) {
            node = dh.node;
        }
        if (node == null || (node.type() != XmlNode.ELEMENT && node.type() != XmlNode.ATTRIBUTE)) {
            throw ctx.error("TypeError", fn.name + "(): Argument #1 ($node) is not a valid node type");
        }
        return B1XmlState.wrapDomNode(ctx, node);
    }

    private static String validateClassName(B1RequestContext ctx, B1Builtin fn, Object[] args, int index) {
        byte[] clsBytes = nullableStr(ctx, fn, args, index);
        SimpleXmlCore.ClassValidator validator = name -> {
            B1RequestContext.ClassDef def = ctx.classRuntime.lookup(name, true);
            return def != null && !def.isInterface() && !def.isTrait() && !def.isAbstract()
                    && def.isA("simplexmlelement");
        };
        return SimpleXmlCore.validateClassName(fn.name, clsBytes, validator);
    }
}
