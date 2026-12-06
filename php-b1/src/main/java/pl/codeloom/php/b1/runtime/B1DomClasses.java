package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.core.CoreArgs;
import pl.codeloom.php.core.xml.DomCore;
import pl.codeloom.php.core.xml.DomException;
import pl.codeloom.php.core.xml.DomNodeList;
import pl.codeloom.php.core.xml.XmlDoc;
import pl.codeloom.php.core.xml.XmlNode;
import pl.codeloom.php.core.xml.XmlStrings;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Class definitions and method dispatch for {@code LibXMLError}, {@code DOMNode} and all its subclasses, plus the
 * {@code DOMParentNode}, {@code DOMChildNode}, and {@code RecursiveIterator} builtin interfaces.
 */
final class B1DomClasses {
    private B1DomClasses() {
    }

    // DOMNode
    private static final int N_APPEND_CHILD = 1, N_INSERT_BEFORE = 2, N_REMOVE_CHILD = 3, N_REPLACE_CHILD = 4,
            N_CLONE_NODE = 5, N_HAS_CHILD_NODES = 6, N_HAS_ATTRIBUTES = 7, N_NORMALIZE = 8, N_IS_SAME_NODE = 9,
            N_IS_EQUAL_NODE = 10, N_COMPARE_POS = 11, N_CONTAINS = 12, N_GET_NODE_PATH = 13, N_GET_LINE_NO = 14,
            N_LOOKUP_NS_URI = 15, N_LOOKUP_PREFIX = 16, N_IS_DEFAULT_NS = 17, N_IS_SUPPORTED = 18,
            N_GET_ROOT_NODE = 19, N_TODO = 20;

    // DOMDocument
    private static final int D_CONSTRUCT = 30, D_LOAD_XML = 31, D_LOAD = 32, D_LOAD_HTML = 33, D_LOAD_HTML_FILE = 34,
            D_SAVE_XML = 35, D_SAVE = 36, D_SAVE_HTML = 37, D_SAVE_HTML_FILE = 38, D_CREATE_ELEM = 39,
            D_CREATE_ELEM_NS = 40, D_CREATE_ATTR = 41, D_CREATE_ATTR_NS = 42, D_CREATE_TEXT = 43,
            D_CREATE_COMMENT = 44, D_CREATE_CDATA = 45, D_CREATE_PI = 46, D_CREATE_ENTITY_REF = 47,
            D_CREATE_FRAG = 48, D_GET_BY_ID = 49, D_GET_BY_TAG = 50, D_GET_BY_TAG_NS = 51, D_IMPORT_NODE = 52,
            D_ADOPT_NODE = 53, D_NORMALIZE_DOC = 54, D_REGISTER_NODE_CLASS = 55;

    // DOMElement
    private static final int E_CONSTRUCT = 60, E_GET_ATTR = 61, E_SET_ATTR = 62, E_HAS_ATTR = 63, E_REM_ATTR = 64,
            E_GET_ATTR_NODE = 65, E_SET_ATTR_NODE = 66, E_REM_ATTR_NODE = 67, E_GET_ATTR_NS = 68, E_SET_ATTR_NS = 69,
            E_HAS_ATTR_NS = 70, E_REM_ATTR_NS = 71, E_GET_ATTR_NODE_NS = 72, E_SET_ATTR_NODE_NS = 73,
            E_GET_ATTR_NAMES = 74, E_TOGGLE_ATTR = 75, E_GET_BY_TAG = 76, E_GET_BY_TAG_NS = 77,
            E_SET_ID_ATTR = 78, E_SET_ID_ATTR_NS = 79, E_SET_ID_ATTR_NODE = 80;

    // DOMAttr / CharacterData / Text / Cdata / Comment / PI / EntityRef / Fragment
    private static final int A_CONSTRUCT = 90, A_IS_ID = 91;
    private static final int C_SUBSTR = 95, C_APPEND = 96, C_INSERT = 97, C_DELETE = 98, C_REPLACE = 99;
    private static final int T_CONSTRUCT = 100, T_SPLIT = 101, T_IS_WS = 102;
    private static final int CD_CONSTRUCT = 105, CM_CONSTRUCT = 106, PI_CONSTRUCT = 107, ER_CONSTRUCT = 108;
    private static final int F_CONSTRUCT = 110, F_APPEND_XML = 111;

    // DOMParentNode / DOMChildNode variadic helpers
    private static final int P_APPEND = 120, P_PREPEND = 121, P_REPLACE_CHILDREN = 122;
    private static final int CH_REMOVE = 123, CH_BEFORE = 124, CH_AFTER = 125, CH_REPLACE_WITH = 126;

    static void installClasses(Map<String, B1RequestContext.ClassDef> into) {
        installInterfaces(into);
        installLibxmlError(into);
        installDomNode(into);
        installDomDocument(into);
        installDomFragmentAndDoctype(into);
        installDomElement(into);
        installDomAttrAndCharData(into);
        installDomLeafNodes(into);
        B1DomXPath.installClasses(into);
    }

    private static void installInterfaces(Map<String, B1RequestContext.ClassDef> into) {
        B1RequestContext.ClassDef iterator = into.get("iterator");
        into.put("recursiveiterator", B1Linkage.builtinSubInterface("RecursiveIterator", List.of(iterator),
                new String[][] {{"hasChildren", "bool"}, {"getChildren", "?RecursiveIterator"}}));
        into.put("domparentnode", B1Linkage.builtinSubInterface("DOMParentNode", List.of(),
                new String[][] {{"append", "void", "nodes"}, {"prepend", "void", "nodes"},
                        {"replaceChildren", "void", "nodes"}}));
        into.put("domchildnode", B1Linkage.builtinSubInterface("DOMChildNode", List.of(),
                new String[][] {{"remove", "void"}, {"before", "void", "nodes"}, {"after", "void", "nodes"},
                        {"replaceWith", "void", "nodes"}}));
    }

    private static void installLibxmlError(Map<String, B1RequestContext.ClassDef> into) {
        List<String> props = List.of("level", "code", "column", "message", "file", "line");
        into.put("libxmlerror", B1Linkage.builtinSubClass("LibXMLError", null, List.of(),
                Map.of(), Map.of(), Map.of(), props, 0));
    }

    private static void installDomNode(Map<String, B1RequestContext.ClassDef> into) {
        Map<String, B1Callable> m = new LinkedHashMap<>();
        Map<String, String> names = new LinkedHashMap<>();
        add(m, names, "DOMNode", "appendChild", N_APPEND_CHILD, 1, "node");
        add(m, names, "DOMNode", "insertBefore", N_INSERT_BEFORE, 1, "node", "child");
        add(m, names, "DOMNode", "removeChild", N_REMOVE_CHILD, 1, "child");
        add(m, names, "DOMNode", "replaceChild", N_REPLACE_CHILD, 2, "node", "child");
        add(m, names, "DOMNode", "cloneNode", N_CLONE_NODE, 0, "deep");
        add(m, names, "DOMNode", "hasChildNodes", N_HAS_CHILD_NODES, 0);
        add(m, names, "DOMNode", "hasAttributes", N_HAS_ATTRIBUTES, 0);
        add(m, names, "DOMNode", "normalize", N_NORMALIZE, 0);
        add(m, names, "DOMNode", "isSameNode", N_IS_SAME_NODE, 1, "otherNode");
        add(m, names, "DOMNode", "isEqualNode", N_IS_EQUAL_NODE, 1, "otherNode");
        add(m, names, "DOMNode", "compareDocumentPosition", N_COMPARE_POS, 1, "otherNode");
        add(m, names, "DOMNode", "contains", N_CONTAINS, 1, "other");
        add(m, names, "DOMNode", "getNodePath", N_GET_NODE_PATH, 0);
        add(m, names, "DOMNode", "getLineNo", N_GET_LINE_NO, 0);
        add(m, names, "DOMNode", "lookupNamespaceURI", N_LOOKUP_NS_URI, 1, "prefix");
        add(m, names, "DOMNode", "lookupPrefix", N_LOOKUP_PREFIX, 1, "namespace");
        add(m, names, "DOMNode", "isDefaultNamespace", N_IS_DEFAULT_NS, 1, "namespace");
        add(m, names, "DOMNode", "isSupported", N_IS_SUPPORTED, 2, "feature", "version");
        add(m, names, "DOMNode", "getRootNode", N_GET_ROOT_NODE, 0, "options");
        add(m, names, "DOMNode", "C14N", N_TODO, 0, "exclusive", "withComments", "xpath", "nsPrefixes");
        add(m, names, "DOMNode", "C14NFile", N_TODO, 1, "uri", "exclusive", "withComments", "xpath", "nsPrefixes");

        Map<String, Object> consts = new LinkedHashMap<>();
        consts.put("DOCUMENT_POSITION_DISCONNECTED", (long) DomCore.DOCUMENT_POSITION_DISCONNECTED);
        consts.put("DOCUMENT_POSITION_PRECEDING", (long) DomCore.DOCUMENT_POSITION_PRECEDING);
        consts.put("DOCUMENT_POSITION_FOLLOWING", (long) DomCore.DOCUMENT_POSITION_FOLLOWING);
        consts.put("DOCUMENT_POSITION_CONTAINS", (long) DomCore.DOCUMENT_POSITION_CONTAINS);
        consts.put("DOCUMENT_POSITION_CONTAINED_BY", (long) DomCore.DOCUMENT_POSITION_CONTAINED_BY);
        consts.put("DOCUMENT_POSITION_IMPLEMENTATION_SPECIFIC", (long) DomCore.DOCUMENT_POSITION_IMPLEMENTATION_SPECIFIC);
        into.put("domnode", B1Linkage.builtinSubClass("DOMNode", null, List.of(), m, names, consts, List.of(), 0));
    }

    private static void installDomDocument(Map<String, B1RequestContext.ClassDef> into) {
        B1RequestContext.ClassDef domNode = into.get("domnode");
        B1RequestContext.ClassDef parentNode = into.get("domparentnode");
        Map<String, B1Callable> m = new LinkedHashMap<>();
        Map<String, String> names = new LinkedHashMap<>();
        add(m, names, "DOMDocument", "__construct", D_CONSTRUCT, 0, "version", "encoding");
        add(m, names, "DOMDocument", "loadXML", D_LOAD_XML, 1, "source", "options");
        add(m, names, "DOMDocument", "load", D_LOAD, 1, "filename", "options");
        add(m, names, "DOMDocument", "loadHTML", D_LOAD_HTML, 1, "source", "options");
        add(m, names, "DOMDocument", "loadHTMLFile", D_LOAD_HTML_FILE, 1, "filename", "options");
        add(m, names, "DOMDocument", "saveXML", D_SAVE_XML, 0, "node", "options");
        add(m, names, "DOMDocument", "save", D_SAVE, 1, "filename", "options");
        add(m, names, "DOMDocument", "saveHTML", D_SAVE_HTML, 0, "node");
        add(m, names, "DOMDocument", "saveHTMLFile", D_SAVE_HTML_FILE, 1, "filename");
        add(m, names, "DOMDocument", "createElement", D_CREATE_ELEM, 1, "localName", "value");
        add(m, names, "DOMDocument", "createElementNS", D_CREATE_ELEM_NS, 2, "namespace", "qualifiedName", "value");
        add(m, names, "DOMDocument", "createAttribute", D_CREATE_ATTR, 1, "localName");
        add(m, names, "DOMDocument", "createAttributeNS", D_CREATE_ATTR_NS, 2, "namespace", "qualifiedName");
        add(m, names, "DOMDocument", "createTextNode", D_CREATE_TEXT, 1, "data");
        add(m, names, "DOMDocument", "createComment", D_CREATE_COMMENT, 1, "data");
        add(m, names, "DOMDocument", "createCDATASection", D_CREATE_CDATA, 1, "data");
        add(m, names, "DOMDocument", "createProcessingInstruction", D_CREATE_PI, 1, "target", "data");
        add(m, names, "DOMDocument", "createEntityReference", D_CREATE_ENTITY_REF, 1, "name");
        add(m, names, "DOMDocument", "createDocumentFragment", D_CREATE_FRAG, 0);
        add(m, names, "DOMDocument", "getElementById", D_GET_BY_ID, 1, "elementId");
        add(m, names, "DOMDocument", "getElementsByTagName", D_GET_BY_TAG, 1, "qualifiedName");
        add(m, names, "DOMDocument", "getElementsByTagNameNS", D_GET_BY_TAG_NS, 2, "namespace", "localName");
        add(m, names, "DOMDocument", "importNode", D_IMPORT_NODE, 1, "node", "deep");
        add(m, names, "DOMDocument", "adoptNode", D_ADOPT_NODE, 1, "node");
        add(m, names, "DOMDocument", "normalizeDocument", D_NORMALIZE_DOC, 0);
        add(m, names, "DOMDocument", "registerNodeClass", D_REGISTER_NODE_CLASS, 2, "baseClass", "extendedClass");
        addVariadic(m, names, "DOMDocument", "append", P_APPEND);
        addVariadic(m, names, "DOMDocument", "prepend", P_PREPEND);
        addVariadic(m, names, "DOMDocument", "replaceChildren", P_REPLACE_CHILDREN);
        add(m, names, "DOMDocument", "validate", N_TODO, 0);
        add(m, names, "DOMDocument", "schemaValidate", N_TODO, 1, "filename", "flags");
        add(m, names, "DOMDocument", "schemaValidateSource", N_TODO, 1, "source", "flags");
        add(m, names, "DOMDocument", "relaxNGValidate", N_TODO, 1, "filename");
        add(m, names, "DOMDocument", "relaxNGValidateSource", N_TODO, 1, "source");
        add(m, names, "DOMDocument", "xinclude", N_TODO, 0, "options");
        into.put("domdocument", B1Linkage.builtinSubClass("DOMDocument", domNode, List.of(parentNode),
                m, names, Map.of(), List.of(), 0));
    }

    private static void installDomFragmentAndDoctype(Map<String, B1RequestContext.ClassDef> into) {
        B1RequestContext.ClassDef domNode = into.get("domnode");
        B1RequestContext.ClassDef parentNode = into.get("domparentnode");
        Map<String, B1Callable> fm = new LinkedHashMap<>();
        Map<String, String> fn = new LinkedHashMap<>();
        add(fm, fn, "DOMDocumentFragment", "__construct", F_CONSTRUCT, 0);
        add(fm, fn, "DOMDocumentFragment", "appendXML", F_APPEND_XML, 1, "data");
        addVariadic(fm, fn, "DOMDocumentFragment", "append", P_APPEND);
        addVariadic(fm, fn, "DOMDocumentFragment", "prepend", P_PREPEND);
        addVariadic(fm, fn, "DOMDocumentFragment", "replaceChildren", P_REPLACE_CHILDREN);
        into.put("domdocumentfragment", B1Linkage.builtinSubClass("DOMDocumentFragment", domNode, List.of(parentNode),
                fm, fn, Map.of(), List.of(), 0));

        into.put("domdocumenttype", B1Linkage.builtinSubClass("DOMDocumentType", domNode, List.of(),
                Map.of(), Map.of(), Map.of(), List.of(), 0));
    }

    private static void installDomElement(Map<String, B1RequestContext.ClassDef> into) {
        B1RequestContext.ClassDef domNode = into.get("domnode");
        B1RequestContext.ClassDef parentNode = into.get("domparentnode");
        B1RequestContext.ClassDef childNode = into.get("domchildnode");
        Map<String, B1Callable> m = new LinkedHashMap<>();
        Map<String, String> names = new LinkedHashMap<>();
        add(m, names, "DOMElement", "__construct", E_CONSTRUCT, 1, "qualifiedName", "value", "namespace");
        add(m, names, "DOMElement", "getAttribute", E_GET_ATTR, 1, "qualifiedName");
        add(m, names, "DOMElement", "setAttribute", E_SET_ATTR, 2, "qualifiedName", "value");
        add(m, names, "DOMElement", "hasAttribute", E_HAS_ATTR, 1, "qualifiedName");
        add(m, names, "DOMElement", "removeAttribute", E_REM_ATTR, 1, "qualifiedName");
        add(m, names, "DOMElement", "getAttributeNode", E_GET_ATTR_NODE, 1, "qualifiedName");
        add(m, names, "DOMElement", "setAttributeNode", E_SET_ATTR_NODE, 1, "attr");
        add(m, names, "DOMElement", "removeAttributeNode", E_REM_ATTR_NODE, 1, "attr");
        add(m, names, "DOMElement", "getAttributeNS", E_GET_ATTR_NS, 2, "namespace", "localName");
        add(m, names, "DOMElement", "setAttributeNS", E_SET_ATTR_NS, 3, "namespace", "qualifiedName", "value");
        add(m, names, "DOMElement", "hasAttributeNS", E_HAS_ATTR_NS, 2, "namespace", "localName");
        add(m, names, "DOMElement", "removeAttributeNS", E_REM_ATTR_NS, 2, "namespace", "localName");
        add(m, names, "DOMElement", "getAttributeNodeNS", E_GET_ATTR_NODE_NS, 2, "namespace", "localName");
        add(m, names, "DOMElement", "setAttributeNodeNS", E_SET_ATTR_NODE_NS, 1, "attr");
        add(m, names, "DOMElement", "getAttributeNames", E_GET_ATTR_NAMES, 0);
        add(m, names, "DOMElement", "toggleAttribute", E_TOGGLE_ATTR, 1, "qualifiedName", "force");
        add(m, names, "DOMElement", "getElementsByTagName", E_GET_BY_TAG, 1, "qualifiedName");
        add(m, names, "DOMElement", "getElementsByTagNameNS", E_GET_BY_TAG_NS, 2, "namespace", "localName");
        add(m, names, "DOMElement", "setIdAttribute", E_SET_ID_ATTR, 2, "qualifiedName", "isId");
        add(m, names, "DOMElement", "setIdAttributeNS", E_SET_ID_ATTR_NS, 3, "namespace", "localName", "isId");
        add(m, names, "DOMElement", "setIdAttributeNode", E_SET_ID_ATTR_NODE, 2, "attr", "isId");
        add(m, names, "DOMElement", "remove", CH_REMOVE, 0);
        addVariadic(m, names, "DOMElement", "before", CH_BEFORE);
        addVariadic(m, names, "DOMElement", "after", CH_AFTER);
        addVariadic(m, names, "DOMElement", "replaceWith", CH_REPLACE_WITH);
        addVariadic(m, names, "DOMElement", "append", P_APPEND);
        addVariadic(m, names, "DOMElement", "prepend", P_PREPEND);
        addVariadic(m, names, "DOMElement", "replaceChildren", P_REPLACE_CHILDREN);
        into.put("domelement", B1Linkage.builtinSubClass("DOMElement", domNode, List.of(parentNode, childNode),
                m, names, Map.of(), List.of(), 0));
    }

    private static void installDomAttrAndCharData(Map<String, B1RequestContext.ClassDef> into) {
        B1RequestContext.ClassDef domNode = into.get("domnode");
        B1RequestContext.ClassDef childNode = into.get("domchildnode");
        Map<String, B1Callable> am = new LinkedHashMap<>();
        Map<String, String> an = new LinkedHashMap<>();
        add(am, an, "DOMAttr", "__construct", A_CONSTRUCT, 1, "name", "value");
        add(am, an, "DOMAttr", "isId", A_IS_ID, 0);
        into.put("domattr", B1Linkage.builtinSubClass("DOMAttr", domNode, List.of(), am, an, Map.of(), List.of(), 0));

        Map<String, B1Callable> cm = new LinkedHashMap<>();
        Map<String, String> cn = new LinkedHashMap<>();
        add(cm, cn, "DOMCharacterData", "substringData", C_SUBSTR, 2, "offset", "count");
        add(cm, cn, "DOMCharacterData", "appendData", C_APPEND, 1, "data");
        add(cm, cn, "DOMCharacterData", "insertData", C_INSERT, 2, "offset", "data");
        add(cm, cn, "DOMCharacterData", "deleteData", C_DELETE, 2, "offset", "count");
        add(cm, cn, "DOMCharacterData", "replaceData", C_REPLACE, 3, "offset", "count", "data");
        add(cm, cn, "DOMCharacterData", "remove", CH_REMOVE, 0);
        addVariadic(cm, cn, "DOMCharacterData", "before", CH_BEFORE);
        addVariadic(cm, cn, "DOMCharacterData", "after", CH_AFTER);
        addVariadic(cm, cn, "DOMCharacterData", "replaceWith", CH_REPLACE_WITH);
        into.put("domcharacterdata", B1Linkage.builtinSubClass("DOMCharacterData", domNode, List.of(childNode),
                cm, cn, Map.of(), List.of(), 0));
    }

    private static void installDomLeafNodes(Map<String, B1RequestContext.ClassDef> into) {
        B1RequestContext.ClassDef domNode = into.get("domnode");
        B1RequestContext.ClassDef charData = into.get("domcharacterdata");

        Map<String, B1Callable> tm = new LinkedHashMap<>();
        Map<String, String> tn = new LinkedHashMap<>();
        add(tm, tn, "DOMText", "__construct", T_CONSTRUCT, 0, "data");
        add(tm, tn, "DOMText", "splitText", T_SPLIT, 1, "offset");
        add(tm, tn, "DOMText", "isElementContentWhitespace", T_IS_WS, 0);
        add(tm, tn, "DOMText", "isWhitespaceInElementContent", T_IS_WS, 0);
        B1RequestContext.ClassDef domText = B1Linkage.builtinSubClass("DOMText", charData, List.of(),
                tm, tn, Map.of(), List.of(), 0);
        into.put("domtext", domText);

        Map<String, B1Callable> cdm = new LinkedHashMap<>();
        Map<String, String> cdn = new LinkedHashMap<>();
        add(cdm, cdn, "DOMCdataSection", "__construct", CD_CONSTRUCT, 1, "data");
        into.put("domcdatasection", B1Linkage.builtinSubClass("DOMCdataSection", domText, List.of(),
                cdm, cdn, Map.of(), List.of(), 0));

        Map<String, B1Callable> cmm = new LinkedHashMap<>();
        Map<String, String> cmn = new LinkedHashMap<>();
        add(cmm, cmn, "DOMComment", "__construct", CM_CONSTRUCT, 0, "data");
        into.put("domcomment", B1Linkage.builtinSubClass("DOMComment", charData, List.of(),
                cmm, cmn, Map.of(), List.of(), 0));

        Map<String, B1Callable> pm = new LinkedHashMap<>();
        Map<String, String> pn = new LinkedHashMap<>();
        add(pm, pn, "DOMProcessingInstruction", "__construct", PI_CONSTRUCT, 1, "name", "value");
        into.put("domprocessinginstruction", B1Linkage.builtinSubClass("DOMProcessingInstruction", domNode, List.of(),
                pm, pn, Map.of(), List.of(), 0));

        Map<String, B1Callable> em = new LinkedHashMap<>();
        Map<String, String> en = new LinkedHashMap<>();
        add(em, en, "DOMEntityReference", "__construct", ER_CONSTRUCT, 1, "name");
        into.put("domentityreference", B1Linkage.builtinSubClass("DOMEntityReference", domNode, List.of(),
                em, en, Map.of(), List.of(), 0));

        into.put("domnamespacenode", B1Linkage.builtinSubClass("DOMNameSpaceNode", null, List.of(),
                Map.of(), Map.of(), Map.of(), List.of(), 0));
    }

    private static void add(Map<String, B1Callable> map, Map<String, String> names, String cls, String method,
            int id, int min, String... params) {
        String lower = pl.codeloom.php.ir.AsciiCase.lower(method);
        map.put(lower, new DomMethod(cls + "::" + method, id, min, false, params));
        names.put(lower, method);
    }

    private static void addVariadic(Map<String, B1Callable> map, Map<String, String> names, String cls, String method,
            int id) {
        String lower = pl.codeloom.php.ir.AsciiCase.lower(method);
        map.put(lower, new DomMethod(cls + "::" + method, id, 0, true, "nodes"));
        names.put(lower, method);
    }

    /** Zero-allocating fixed-arity callable for DOM methods (B1Lint B1-06 clean). */
    private static final class DomMethod extends B1Callable {
        private final int id;
        private final int min;
        private final boolean variadic;

        DomMethod(String display, int id, int min, boolean variadic, String... params) {
            super(new boolean[params.length], params);
            this.display = display;
            this.id = id;
            this.min = min;
            this.requiredParams = min;
            this.variadic = variadic;
        }

        @Override
        public Object invoke0(B1RequestContext ctx, B1Object self) {
            return exec(ctx, self, 0, OMITTED, OMITTED, OMITTED);
        }

        @Override
        public Object invoke1(B1RequestContext ctx, B1Object self, Object a) {
            return exec(ctx, self, 1, a, OMITTED, OMITTED);
        }

        @Override
        public Object invoke2(B1RequestContext ctx, B1Object self, Object a, Object b) {
            return exec(ctx, self, 2, a, b, OMITTED);
        }

        @Override
        public Object invoke3(B1RequestContext ctx, B1Object self, Object a, Object b, Object c) {
            return exec(ctx, self, 3, a, b, c);
        }

        @Override
        public Object invoke(B1RequestContext ctx, B1Object self, Object[] args) {
            if (variadic) {
                try {
                    return execVariadic(ctx, self, this, args);
                } catch (RuntimeException ex) {
                    throw B1XmlState.mapException(ctx, display, ex);
                }
            }
            if (args.length > arity()) {
                throw arityError(ctx, args.length);
            }
            return exec(ctx, self, args.length,
                    args.length > 0 ? args[0] : OMITTED,
                    args.length > 1 ? args[1] : OMITTED,
                    args.length > 2 ? args[2] : OMITTED);
        }

        private B1Thrown arityError(B1RequestContext ctx, int count) {
            int max = arity();
            int expected = count < min ? min : max;
            String limit = min == max ? "exactly" : count < min ? "at least" : "at most";
            return ctx.error("ArgumentCountError", display + "() expects " + limit + " " + expected + " argument"
                    + (expected == 1 ? "" : "s") + ", " + count + " given");
        }

        private Object exec(B1RequestContext ctx, B1Object self, int count, Object a, Object b, Object c) {
            if (!variadic && (count < min || count > arity())) {
                throw arityError(ctx, count);
            }
            try {
                if (variadic) {
                    return execVariadicFixed(ctx, self, this, count, a, b, c);
                }
                if (id <= N_TODO) {
                    return execNode(ctx, self, this, a, b);
                }
                if (id < E_CONSTRUCT) {
                    return execDoc(ctx, self, this, a, b, c);
                }
                if (id < A_CONSTRUCT) {
                    return execElement(ctx, self, this, a, b, c);
                }
                if (id < P_APPEND) {
                    return execOtherNode(ctx, self, this, a, b, c);
                }
                return execChildRemove(ctx, self, this);
            } catch (RuntimeException ex) {
                throw B1XmlState.mapException(ctx, display, ex);
            }
        }
    }

    // ---------------------------------------------------------------- DOMNode methods

    private static Object execNode(B1RequestContext ctx, B1Object self, DomMethod fn, Object a, Object b) {
        if (fn.id == N_TODO) {
            throw new UnsupportedOperationException("TODO(XML-5+): " + fn.display + "()");
        }
        B1CoreHost host = ctx.builtins().host;
        XmlNode node = B1XmlState.requireDomNode(ctx, self, fn.display);
        switch (fn.id) {
            case N_APPEND_CHILD: {
                XmlNode child = requireNodeArg(host, fn, a, 1, "node", false);
                XmlDoc targetDoc = node instanceof XmlDoc d ? d : node.ownerDocument();
                XmlDoc prevDoc = child.ownerDocument();
                XmlNode res = DomCore.appendChild(node, child);
                if (res != null && prevDoc != targetDoc && targetDoc != null) {
                    B1XmlState.adoptSubtreeRefs(ctx, child, targetDoc);
                }
                return res == null ? Boolean.FALSE : B1XmlState.wrapDomNode(ctx, res);
            }
            case N_INSERT_BEFORE: {
                XmlNode child = requireNodeArg(host, fn, a, 1, "node", false);
                XmlNode ref = b == B1Callable.OMITTED ? null : requireNodeArg(host, fn, b, 2, "child", true);
                XmlDoc targetDoc = node instanceof XmlDoc d ? d : node.ownerDocument();
                XmlDoc prevDoc = child.ownerDocument();
                XmlNode res = DomCore.insertBefore(node, child, ref);
                if (res != null && prevDoc != targetDoc && targetDoc != null) {
                    B1XmlState.adoptSubtreeRefs(ctx, child, targetDoc);
                }
                return res == null ? Boolean.FALSE : B1XmlState.wrapDomNode(ctx, res);
            }
            case N_REMOVE_CHILD: {
                XmlNode child = requireNodeArg(host, fn, a, 1, "child", false);
                return B1XmlState.wrapDomNode(ctx, DomCore.removeChild(node, child));
            }
            case N_REPLACE_CHILD: {
                XmlNode next = requireNodeArg(host, fn, a, 1, "node", false);
                XmlNode old = requireNodeArg(host, fn, b, 2, "child", false);
                XmlDoc targetDoc = node instanceof XmlDoc d ? d : node.ownerDocument();
                XmlDoc prevDoc = next.ownerDocument();
                XmlNode res = DomCore.replaceChild(node, next, old);
                if (res != null && prevDoc != targetDoc && targetDoc != null) {
                    B1XmlState.adoptSubtreeRefs(ctx, next, targetDoc);
                }
                return res == null ? Boolean.FALSE : B1XmlState.wrapDomNode(ctx, res);
            }
            case N_CLONE_NODE: {
                boolean deep = a != B1Callable.OMITTED && CoreArgs.bool(host, a, fn.display, 1, "deep");
                return B1XmlState.wrapDomNode(ctx, DomCore.cloneNode(node, deep));
            }
            case N_HAS_CHILD_NODES:
                return Boolean.valueOf(node.firstChild() != null);
            case N_HAS_ATTRIBUTES:
                return Boolean.valueOf(node.type() == XmlNode.ELEMENT && node.firstAttribute() != null);
            case N_NORMALIZE:
                DomCore.normalize(node);
                return null;
            case N_IS_SAME_NODE: {
                XmlNode other = requireNodeArg(host, fn, a, 1, "otherNode", false);
                return Boolean.valueOf(DomCore.isSameNode(node, other));
            }
            case N_IS_EQUAL_NODE: {
                XmlNode other = requireNodeArg(host, fn, a, 1, "otherNode", true);
                return Boolean.valueOf(DomCore.isEqualNode(node, other));
            }
            case N_COMPARE_POS: {
                XmlNode other = requireNodeArg(host, fn, a, 1, "otherNode", false);
                return Long.valueOf(DomCore.compareDocumentPosition(node, other));
            }
            case N_CONTAINS: {
                XmlNode other = requireNodeArg(host, fn, a, 1, "other", true);
                return Boolean.valueOf(DomCore.contains(node, other));
            }
            case N_GET_NODE_PATH: {
                byte[] path = DomCore.getNodePath(node);
                return path == null ? null : B1Bytes.wrap(path);
            }
            case N_GET_LINE_NO:
                return Long.valueOf(DomCore.getLineNo(node));
            case N_LOOKUP_NS_URI: {
                byte[] pfx = a == null ? null : CoreArgs.string(host, a, fn.display, 1, "prefix", "?string");
                byte[] uri = DomCore.lookupNamespaceURI(node, pfx);
                return uri == null ? null : B1Bytes.wrap(uri);
            }
            case N_LOOKUP_PREFIX: {
                byte[] uri = CoreArgs.string(host, a, fn.display, 1, "namespace");
                byte[] pfx = DomCore.lookupPrefix(node, uri);
                return pfx == null ? null : B1Bytes.wrap(pfx);
            }
            case N_IS_DEFAULT_NS: {
                byte[] uri = CoreArgs.string(host, a, fn.display, 1, "namespace");
                return Boolean.valueOf(DomCore.isDefaultNamespace(node, uri));
            }
            case N_IS_SUPPORTED: {
                byte[] feature = CoreArgs.string(host, a, fn.display, 1, "feature");
                byte[] version = CoreArgs.string(host, b, fn.display, 2, "version");
                return Boolean.valueOf(DomCore.hasFeature(feature, version));
            }
            case N_GET_ROOT_NODE: {
                XmlNode root = node;
                while (root.parent() != null) {
                    root = root.parent();
                }
                return B1XmlState.wrapDomNode(ctx, root);
            }
            default:
                throw new IllegalStateException(fn.display);
        }
    }

    // ---------------------------------------------------------------- DOMDocument methods

    private static Object execDoc(B1RequestContext ctx, B1Object self, DomMethod fn, Object a, Object b, Object c) {
        B1CoreHost host = ctx.builtins().host;
        if (fn.id == D_CONSTRUCT) {
            byte[] version = a == B1Callable.OMITTED ? null : CoreArgs.string(host, a, fn.display, 1, "version");
            byte[] encoding = b == B1Callable.OMITTED ? null : CoreArgs.string(host, b, fn.display, 2, "encoding");
            XmlDoc doc = DomCore.createDocument(version, encoding);
            B1XmlState.bindDomNode(ctx, (B1InternalObject) self, doc);
            return null;
        }
        B1InternalObject in = (B1InternalObject) self;
        XmlDoc doc = B1XmlState.requireDomDoc(ctx, self, fn.display);
        B1XmlState.DomNodeHandle handle = (B1XmlState.DomNodeHandle) in.internal();
        switch (fn.id) {
            case D_LOAD_XML: {
                byte[] src = CoreArgs.string(host, a, fn.display, 1, "source");
                long opts = b == B1Callable.OMITTED ? 0L : CoreArgs.integer(host, b, fn.display, 2, "options");
                XmlDoc parsed;
                try {
                    parsed = DomCore.loadXml(ctx.xmlBackend(), ctx.builtins().core.libxml, doc, src, opts);
                } finally {
                    B1XmlState.drainWarnings(ctx, fn.display);
                }
                if (parsed == null) {
                    return Boolean.FALSE;
                }
                handle.replaceDoc(ctx, parsed);
                return Boolean.TRUE;
            }
            case D_LOAD: {
                byte[] file = CoreArgs.string(host, a, fn.display, 1, "filename");
                long opts = b == B1Callable.OMITTED ? 0L : CoreArgs.integer(host, b, fn.display, 2, "options");
                byte[] bytes = B1XmlState.readFileBytes(ctx, fn.display, file);
                if (bytes == null) {
                    return Boolean.FALSE;
                }
                XmlDoc parsed;
                try {
                    parsed = DomCore.load(ctx.xmlBackend(), ctx.builtins().core.libxml, doc, bytes, XmlStrings.str(file), opts);
                } finally {
                    B1XmlState.drainWarnings(ctx, fn.display);
                }
                if (parsed == null) {
                    return Boolean.FALSE;
                }
                handle.replaceDoc(ctx, parsed);
                return Boolean.TRUE;
            }
            case D_LOAD_HTML: {
                byte[] src = CoreArgs.string(host, a, fn.display, 1, "source");
                long opts = b == B1Callable.OMITTED ? 0L : CoreArgs.integer(host, b, fn.display, 2, "options");
                XmlDoc parsed;
                try {
                    parsed = DomCore.loadHtml(ctx.xmlBackend(), ctx.builtins().core.libxml, doc, src, opts);
                } finally {
                    B1XmlState.drainWarnings(ctx, fn.display);
                }
                if (parsed == null) {
                    return Boolean.FALSE;
                }
                handle.replaceDoc(ctx, parsed);
                return Boolean.TRUE;
            }
            case D_LOAD_HTML_FILE: {
                byte[] file = CoreArgs.string(host, a, fn.display, 1, "filename");
                long opts = b == B1Callable.OMITTED ? 0L : CoreArgs.integer(host, b, fn.display, 2, "options");
                byte[] bytes = B1XmlState.readFileBytes(ctx, fn.display, file);
                if (bytes == null) {
                    return Boolean.FALSE;
                }
                XmlDoc parsed;
                try {
                    parsed = DomCore.loadHtmlFile(ctx.xmlBackend(), ctx.builtins().core.libxml, doc, bytes, XmlStrings.str(file), opts);
                } finally {
                    B1XmlState.drainWarnings(ctx, fn.display);
                }
                if (parsed == null) {
                    return Boolean.FALSE;
                }
                handle.replaceDoc(ctx, parsed);
                return Boolean.TRUE;
            }
            case D_SAVE_XML: {
                XmlNode node = a == B1Callable.OMITTED ? null : requireNodeArg(host, fn, a, 1, "node", true);
                long opts = b == B1Callable.OMITTED ? 0L : CoreArgs.integer(host, b, fn.display, 2, "options");
                byte[] out = DomCore.saveXml(ctx.xmlBackend(), ctx.builtins().core.libxml, doc, node, opts);
                B1XmlState.drainWarnings(ctx, fn.display);
                return out == null ? Boolean.FALSE : B1Bytes.wrap(out);
            }
            case D_SAVE: {
                byte[] file = CoreArgs.string(host, a, fn.display, 1, "filename");
                long opts = b == B1Callable.OMITTED ? 0L : CoreArgs.integer(host, b, fn.display, 2, "options");
                byte[] out = DomCore.save(ctx.xmlBackend(), ctx.builtins().core.libxml, doc, opts);
                B1XmlState.drainWarnings(ctx, fn.display);
                if (out == null) {
                    return Boolean.FALSE;
                }
                Long written = B1XmlState.writeFileBytes(ctx, fn.display, file, out);
                return written == null ? Boolean.FALSE : written;
            }
            case D_SAVE_HTML: {
                XmlNode node = a == B1Callable.OMITTED ? null : requireNodeArg(host, fn, a, 1, "node", true);
                byte[] out = DomCore.saveHtml(ctx.xmlBackend(), doc, node);
                return out == null ? Boolean.FALSE : B1Bytes.wrap(out);
            }
            case D_SAVE_HTML_FILE: {
                byte[] file = CoreArgs.string(host, a, fn.display, 1, "filename");
                byte[] out = DomCore.saveHtmlFile(ctx.xmlBackend(), doc);
                if (out == null) {
                    return Boolean.FALSE;
                }
                Long written = B1XmlState.writeFileBytes(ctx, fn.display, file, out);
                return written == null ? Boolean.FALSE : written;
            }
            case D_CREATE_ELEM: {
                byte[] name = CoreArgs.string(host, a, fn.display, 1, "localName");
                byte[] val = b == B1Callable.OMITTED ? null : CoreArgs.string(host, b, fn.display, 2, "value");
                XmlNode el = DomCore.createElement(doc, ctx.builtins().core.libxml, name, val);
                B1XmlState.drainWarnings(ctx, fn.display);
                return B1XmlState.wrapDomNode(ctx, el);
            }
            case D_CREATE_ELEM_NS: {
                byte[] ns = a == null ? null : CoreArgs.string(host, a, fn.display, 1, "namespace", "?string");
                byte[] qname = CoreArgs.string(host, b, fn.display, 2, "qualifiedName");
                byte[] val = c == B1Callable.OMITTED ? null : CoreArgs.string(host, c, fn.display, 3, "value");
                XmlNode el = DomCore.createElementNS(doc, ctx.builtins().core.libxml, ns, qname, val);
                B1XmlState.drainWarnings(ctx, fn.display);
                return B1XmlState.wrapDomNode(ctx, el);
            }
            case D_CREATE_ATTR: {
                byte[] name = CoreArgs.string(host, a, fn.display, 1, "localName");
                return B1XmlState.wrapDomNode(ctx, DomCore.createAttribute(doc, name));
            }
            case D_CREATE_ATTR_NS: {
                byte[] ns = a == null ? null : CoreArgs.string(host, a, fn.display, 1, "namespace", "?string");
                byte[] qname = CoreArgs.string(host, b, fn.display, 2, "qualifiedName");
                XmlNode attr = DomCore.createAttributeNS(doc, ctx.builtins().core.libxml, ns, qname);
                B1XmlState.drainWarnings(ctx, fn.display);
                return attr == null ? Boolean.FALSE : B1XmlState.wrapDomNode(ctx, attr);
            }
            case D_CREATE_TEXT:
                return B1XmlState.wrapDomNode(ctx, DomCore.createTextNode(doc, CoreArgs.string(host, a, fn.display, 1, "data")));
            case D_CREATE_COMMENT:
                return B1XmlState.wrapDomNode(ctx, DomCore.createComment(doc, CoreArgs.string(host, a, fn.display, 1, "data")));
            case D_CREATE_CDATA:
                return B1XmlState.wrapDomNode(ctx, DomCore.createCdataSection(doc, CoreArgs.string(host, a, fn.display, 1, "data")));
            case D_CREATE_PI: {
                byte[] target = CoreArgs.string(host, a, fn.display, 1, "target");
                byte[] data = b == B1Callable.OMITTED ? new byte[0] : CoreArgs.string(host, b, fn.display, 2, "data");
                return B1XmlState.wrapDomNode(ctx, DomCore.createProcessingInstruction(doc, target, data));
            }
            case D_CREATE_ENTITY_REF:
                return B1XmlState.wrapDomNode(ctx, DomCore.createEntityReference(doc, CoreArgs.string(host, a, fn.display, 1, "name")));
            case D_CREATE_FRAG:
                return B1XmlState.wrapDomNode(ctx, DomCore.createDocumentFragment(doc));
            case D_GET_BY_ID:
                return B1XmlState.wrapDomNode(ctx, DomCore.getElementById(doc, CoreArgs.string(host, a, fn.display, 1, "elementId")));
            case D_GET_BY_TAG: {
                DomNodeList list = DomCore.getElementsByTagName(doc, CoreArgs.string(host, a, fn.display, 1, "qualifiedName"));
                return B1XmlState.wrapNodeList(ctx, list, doc);
            }
            case D_GET_BY_TAG_NS: {
                byte[] ns = a == null ? null : CoreArgs.string(host, a, fn.display, 1, "namespace", "?string");
                byte[] local = CoreArgs.string(host, b, fn.display, 2, "localName");
                return B1XmlState.wrapNodeList(ctx, DomCore.getElementsByTagNameNS(doc, ns, local), doc);
            }
            case D_IMPORT_NODE: {
                XmlNode node = requireNodeArg(host, fn, a, 1, "node", false);
                boolean deep = b != B1Callable.OMITTED && CoreArgs.bool(host, b, fn.display, 2, "deep");
                return B1XmlState.wrapDomNode(ctx, DomCore.importNode(doc, node, deep));
            }
            case D_ADOPT_NODE: {
                XmlNode node = requireNodeArg(host, fn, a, 1, "node", false);
                XmlNode adopted = DomCore.adoptNode(doc, node);
                B1XmlState.adoptSubtreeRefs(ctx, adopted, doc);
                return B1XmlState.wrapDomNode(ctx, adopted);
            }
            case D_NORMALIZE_DOC:
                DomCore.normalize(doc);
                return null;
            case D_REGISTER_NODE_CLASS: {
                String base = XmlStrings.str(CoreArgs.string(host, a, fn.display, 1, "baseClass"));
                String ext = b == null ? null : XmlStrings.str(CoreArgs.string(host, b, fn.display, 2, "extendedClass", "?string"));
                String baseTrimmed = base.startsWith("\\") ? base.substring(1) : base;
                B1RequestContext.ClassDef baseDef = baseTrimmed.isEmpty() ? null : ctx.classRuntime.lookup(baseTrimmed, true);
                if (baseDef == null || baseDef.isInterface() || baseDef.isTrait() || !baseDef.isA("domnode")) {
                    throw ctx.error("TypeError",
                            fn.display + "(): Argument #1 ($baseClass) must be a class name derived from DOMNode, "
                                    + base + " given");
                }
                String baseCanonical = baseDef.name();
                String baseLower = pl.codeloom.php.ir.AsciiCase.lower(baseCanonical);
                if (ext == null) {
                    if (handle.docRef != null) {
                        handle.docRef.registerNodeClass(baseLower, null);
                    }
                    return Boolean.TRUE;
                }
                String extTrimmed = ext.startsWith("\\") ? ext.substring(1) : ext;
                B1RequestContext.ClassDef extDef = extTrimmed.isEmpty() ? null : ctx.classRuntime.lookup(extTrimmed, true);
                if (extDef == null) {
                    throw ctx.error("TypeError",
                            fn.display + "(): Argument #2 ($extendedClass) must be a valid class name or null, "
                                    + ext + " given");
                }
                if (extDef.isInterface() || extDef.isTrait() || !extDef.isA(baseLower)) {
                    throw ctx.error("Error",
                            fn.display + "(): Argument #2 ($extendedClass) must be a class name derived from "
                                    + baseCanonical + " or null, " + ext + " given");
                }
                if (extDef.isAbstract()) {
                    throw ctx.error("ValueError",
                            fn.display + "(): Argument #2 ($extendedClass) must not be an abstract class");
                }
                if (handle.docRef != null) {
                    handle.docRef.registerNodeClass(baseLower, extDef.name());
                }
                return Boolean.TRUE;
            }
            default:
                throw new IllegalStateException(fn.display);
        }
    }

    // ---------------------------------------------------------------- DOMElement methods

    private static Object execElement(B1RequestContext ctx, B1Object self, DomMethod fn, Object a, Object b, Object c) {
        B1CoreHost host = ctx.builtins().host;
        if (fn.id == E_CONSTRUCT) {
            byte[] qname = CoreArgs.string(host, a, fn.display, 1, "qualifiedName");
            byte[] val = b == B1Callable.OMITTED || b == null
                    ? null : CoreArgs.string(host, b, fn.display, 2, "value", "?string");
            byte[] ns = c == B1Callable.OMITTED ? null : CoreArgs.string(host, c, fn.display, 3, "namespace");
            XmlNode el = DomCore.newStandaloneElement(ctx.builtins().core.libxml, qname, val, ns);
            B1XmlState.drainWarnings(ctx, fn.display);
            B1XmlState.bindDomNode(ctx, (B1InternalObject) self, el);
            return null;
        }
        XmlNode elem = B1XmlState.requireDomNode(ctx, self, fn.display);
        switch (fn.id) {
            case E_GET_ATTR:
                return B1Bytes.wrap(DomCore.getAttribute(elem, CoreArgs.string(host, a, fn.display, 1, "qualifiedName")));
            case E_SET_ATTR: {
                byte[] qn = CoreArgs.string(host, a, fn.display, 1, "qualifiedName");
                byte[] val = CoreArgs.string(host, b, fn.display, 2, "value");
                XmlNode attr = DomCore.setAttribute(elem, qn, val);
                return attr == null ? Boolean.TRUE : B1XmlState.wrapDomNode(ctx, attr);
            }
            case E_HAS_ATTR:
                return Boolean.valueOf(DomCore.hasAttribute(elem, CoreArgs.string(host, a, fn.display, 1, "qualifiedName")));
            case E_REM_ATTR:
                return Boolean.valueOf(DomCore.removeAttribute(elem, CoreArgs.string(host, a, fn.display, 1, "qualifiedName")));
            case E_GET_ATTR_NODE: {
                XmlNode attr = DomCore.getAttributeNode(elem, CoreArgs.string(host, a, fn.display, 1, "qualifiedName"));
                return attr == null ? Boolean.FALSE : B1XmlState.wrapDomNode(ctx, attr);
            }
            case E_SET_ATTR_NODE: {
                XmlNode attr = requireAttrArg(host, fn, a, 1, "attr");
                XmlDoc targetDoc = elem.ownerDocument();
                XmlDoc prevDoc = attr.ownerDocument();
                XmlNode old = DomCore.setAttributeNode(elem, attr);
                if (prevDoc != targetDoc && targetDoc != null) {
                    B1XmlState.adoptSubtreeRefs(ctx, attr, targetDoc);
                }
                return B1XmlState.wrapDomNode(ctx, old);
            }
            case E_REM_ATTR_NODE: {
                XmlNode attr = requireAttrArg(host, fn, a, 1, "attr");
                return B1XmlState.wrapDomNode(ctx, DomCore.removeAttributeNode(elem, attr));
            }
            case E_GET_ATTR_NS: {
                byte[] ns = a == null ? null : CoreArgs.string(host, a, fn.display, 1, "namespace", "?string");
                byte[] local = CoreArgs.string(host, b, fn.display, 2, "localName");
                return B1Bytes.wrap(DomCore.getAttributeNS(elem, ns, local));
            }
            case E_SET_ATTR_NS: {
                byte[] ns = a == null ? null : CoreArgs.string(host, a, fn.display, 1, "namespace", "?string");
                byte[] qn = CoreArgs.string(host, b, fn.display, 2, "qualifiedName");
                byte[] val = CoreArgs.string(host, c, fn.display, 3, "value");
                DomCore.setAttributeNS(elem, ns, qn, val);
                return null;
            }
            case E_HAS_ATTR_NS: {
                byte[] ns = a == null ? null : CoreArgs.string(host, a, fn.display, 1, "namespace", "?string");
                byte[] local = CoreArgs.string(host, b, fn.display, 2, "localName");
                return Boolean.valueOf(DomCore.hasAttributeNS(elem, ns, local));
            }
            case E_REM_ATTR_NS: {
                byte[] ns = a == null ? null : CoreArgs.string(host, a, fn.display, 1, "namespace", "?string");
                byte[] local = CoreArgs.string(host, b, fn.display, 2, "localName");
                DomCore.removeAttributeNS(elem, ns, local);
                return null;
            }
            case E_GET_ATTR_NODE_NS: {
                byte[] ns = a == null ? null : CoreArgs.string(host, a, fn.display, 1, "namespace", "?string");
                byte[] local = CoreArgs.string(host, b, fn.display, 2, "localName");
                return B1XmlState.wrapDomNode(ctx, DomCore.getAttributeNodeNS(elem, ns, local));
            }
            case E_SET_ATTR_NODE_NS: {
                XmlNode attr = requireAttrArg(host, fn, a, 1, "attr");
                XmlDoc targetDoc = elem.ownerDocument();
                XmlDoc prevDoc = attr.ownerDocument();
                XmlNode old = DomCore.setAttributeNodeNS(elem, attr);
                if (prevDoc != targetDoc && targetDoc != null) {
                    B1XmlState.adoptSubtreeRefs(ctx, attr, targetDoc);
                }
                return B1XmlState.wrapDomNode(ctx, old);
            }
            case E_GET_ATTR_NAMES: {
                B1Array out = new B1Array(4);
                for (XmlNode attr = elem.firstAttribute(); attr != null; attr = attr.nextSibling()) {
                    out.append(ctx, B1Bytes.ofUtf8(attr.name() == null ? "" : attr.name()));
                }
                return out;
            }
            case E_TOGGLE_ATTR: {
                byte[] qn = CoreArgs.string(host, a, fn.display, 1, "qualifiedName");
                boolean exists = DomCore.hasAttribute(elem, qn);
                if (b != B1Callable.OMITTED && b != null) {
                    boolean force = CoreArgs.bool(host, b, fn.display, 2, "force");
                    if (force && !exists) {
                        DomCore.setAttribute(elem, qn, new byte[0]);
                    } else if (!force && exists) {
                        DomCore.removeAttribute(elem, qn);
                    }
                    return Boolean.valueOf(force);
                }
                if (exists) {
                    DomCore.removeAttribute(elem, qn);
                    return Boolean.FALSE;
                }
                DomCore.setAttribute(elem, qn, new byte[0]);
                return Boolean.TRUE;
            }
            case E_GET_BY_TAG:
                return B1XmlState.wrapNodeList(ctx,
                        DomCore.getElementsByTagName(elem, CoreArgs.string(host, a, fn.display, 1, "qualifiedName")),
                        elem.ownerDocument());
            case E_GET_BY_TAG_NS: {
                byte[] ns = a == null ? null : CoreArgs.string(host, a, fn.display, 1, "namespace", "?string");
                byte[] local = CoreArgs.string(host, b, fn.display, 2, "localName");
                return B1XmlState.wrapNodeList(ctx, DomCore.getElementsByTagNameNS(elem, ns, local), elem.ownerDocument());
            }
            case E_SET_ID_ATTR: {
                DomCore.setIdAttribute(elem, CoreArgs.string(host, a, fn.display, 1, "qualifiedName"),
                        CoreArgs.bool(host, b, fn.display, 2, "isId"));
                return null;
            }
            case E_SET_ID_ATTR_NS: {
                byte[] ns = a == null ? null : CoreArgs.string(host, a, fn.display, 1, "namespace", "?string");
                byte[] local = CoreArgs.string(host, b, fn.display, 2, "localName");
                DomCore.setIdAttributeNS(elem, ns, local, CoreArgs.bool(host, c, fn.display, 3, "isId"));
                return null;
            }
            case E_SET_ID_ATTR_NODE: {
                XmlNode attr = requireAttrArg(host, fn, a, 1, "attr");
                DomCore.setIdAttributeNode(elem, attr, CoreArgs.bool(host, b, fn.display, 2, "isId"));
                return null;
            }
            default:
                throw new IllegalStateException(fn.display);
        }
    }

    // ---------------------------------------------------------------- DOMAttr / CharacterData / Text / Leaf nodes

    private static Object execOtherNode(B1RequestContext ctx, B1Object self, DomMethod fn, Object a, Object b, Object c) {
        B1CoreHost host = ctx.builtins().host;
        switch (fn.id) {
            case A_CONSTRUCT: {
                byte[] name = CoreArgs.string(host, a, fn.display, 1, "name");
                byte[] val = b == B1Callable.OMITTED ? new byte[0] : CoreArgs.string(host, b, fn.display, 2, "value");
                B1XmlState.bindDomNode(ctx, (B1InternalObject) self, DomCore.newStandaloneAttr(name, val));
                return null;
            }
            case A_IS_ID:
                return Boolean.valueOf(DomCore.isId(B1XmlState.requireDomNode(ctx, self, fn.display)));
            case C_SUBSTR: {
                XmlNode n = B1XmlState.requireDomNode(ctx, self, fn.display);
                int off = (int) CoreArgs.integer(host, a, fn.display, 1, "offset");
                int cnt = (int) CoreArgs.integer(host, b, fn.display, 2, "count");
                return B1Bytes.wrap(DomCore.substringData(n, off, cnt));
            }
            case C_APPEND: {
                XmlNode n = B1XmlState.requireDomNode(ctx, self, fn.display);
                DomCore.appendData(n, CoreArgs.string(host, a, fn.display, 1, "data"));
                return null;
            }
            case C_INSERT: {
                XmlNode n = B1XmlState.requireDomNode(ctx, self, fn.display);
                int off = (int) CoreArgs.integer(host, a, fn.display, 1, "offset");
                DomCore.insertData(n, off, CoreArgs.string(host, b, fn.display, 2, "data"));
                return null;
            }
            case C_DELETE: {
                XmlNode n = B1XmlState.requireDomNode(ctx, self, fn.display);
                int off = (int) CoreArgs.integer(host, a, fn.display, 1, "offset");
                int cnt = (int) CoreArgs.integer(host, b, fn.display, 2, "count");
                DomCore.deleteData(n, off, cnt);
                return null;
            }
            case C_REPLACE: {
                XmlNode n = B1XmlState.requireDomNode(ctx, self, fn.display);
                int off = (int) CoreArgs.integer(host, a, fn.display, 1, "offset");
                int cnt = (int) CoreArgs.integer(host, b, fn.display, 2, "count");
                DomCore.replaceData(n, off, cnt, CoreArgs.string(host, c, fn.display, 3, "data"));
                return null;
            }
            case T_CONSTRUCT: {
                byte[] data = a == B1Callable.OMITTED ? new byte[0] : CoreArgs.string(host, a, fn.display, 1, "data");
                B1XmlState.bindDomNode(ctx, (B1InternalObject) self, DomCore.newStandaloneText(data));
                return null;
            }
            case T_SPLIT: {
                XmlNode n = B1XmlState.requireDomNode(ctx, self, fn.display);
                int off = (int) CoreArgs.integer(host, a, fn.display, 1, "offset");
                XmlNode split = DomCore.splitText(n, off);
                return split == null ? Boolean.FALSE : B1XmlState.wrapDomNode(ctx, split);
            }
            case T_IS_WS:
                return Boolean.valueOf(DomCore.isElementContentWhitespace(B1XmlState.requireDomNode(ctx, self, fn.display)));
            case CD_CONSTRUCT: {
                byte[] data = CoreArgs.string(host, a, fn.display, 1, "data");
                B1XmlState.bindDomNode(ctx, (B1InternalObject) self, DomCore.newStandaloneCdata(data));
                return null;
            }
            case CM_CONSTRUCT: {
                byte[] data = a == B1Callable.OMITTED ? new byte[0] : CoreArgs.string(host, a, fn.display, 1, "data");
                B1XmlState.bindDomNode(ctx, (B1InternalObject) self, DomCore.newStandaloneComment(data));
                return null;
            }
            case PI_CONSTRUCT: {
                byte[] target = CoreArgs.string(host, a, fn.display, 1, "name");
                byte[] data = b == B1Callable.OMITTED ? new byte[0] : CoreArgs.string(host, b, fn.display, 2, "value");
                B1XmlState.bindDomNode(ctx, (B1InternalObject) self, DomCore.newStandalonePi(target, data));
                return null;
            }
            case ER_CONSTRUCT: {
                byte[] name = CoreArgs.string(host, a, fn.display, 1, "name");
                B1XmlState.bindDomNode(ctx, (B1InternalObject) self, DomCore.newStandaloneEntityRef(name));
                return null;
            }
            case F_CONSTRUCT: {
                B1XmlState.bindDomNode(ctx, (B1InternalObject) self, DomCore.newStandaloneFragment());
                return null;
            }
            case F_APPEND_XML: {
                XmlNode frag = B1XmlState.requireDomNode(ctx, self, fn.display);
                byte[] data = CoreArgs.string(host, a, fn.display, 1, "data");
                boolean ok = DomCore.appendXml(ctx.xmlBackend(), ctx.builtins().core.libxml, frag, data);
                B1XmlState.drainWarnings(ctx, fn.display);
                return Boolean.valueOf(ok);
            }
            default:
                throw new IllegalStateException(fn.display);
        }
    }

    // ---------------------------------------------------------------- DOMParentNode / DOMChildNode

    private static Object execChildRemove(B1RequestContext ctx, B1Object self, DomMethod fn) {
        XmlNode n = B1XmlState.requireDomNode(ctx, self, fn.display);
        n.detach();
        return null;
    }

    private static Object execVariadicFixed(B1RequestContext ctx, B1Object self, DomMethod fn,
            int count, Object a, Object b, Object c) {
        XmlNode node = B1XmlState.requireDomNode(ctx, self, fn.display);
        XmlDoc doc = node instanceof XmlDoc d ? d : node.ownerDocument();
        if (fn.id == P_REPLACE_CHILDREN) {
            while (node.firstChild() != null) {
                node.firstChild().detach();
            }
        }
        XmlNode parent = fn.id >= CH_BEFORE ? node.parent() : node;
        if (parent == null) {
            return null;
        }
        XmlNode ref = fn.id == P_PREPEND ? node.firstChild()
                : fn.id == CH_BEFORE || fn.id == CH_REPLACE_WITH ? node
                : fn.id == CH_AFTER ? node.nextSibling() : null;
        if (count >= 1) {
            insertVariadicItem(ctx, fn, parent, doc, a, ref, 1);
        }
        if (count >= 2) {
            insertVariadicItem(ctx, fn, parent, doc, b, ref, 2);
        }
        if (count >= 3) {
            insertVariadicItem(ctx, fn, parent, doc, c, ref, 3);
        }
        if (fn.id == CH_REPLACE_WITH) {
            node.detach();
        }
        return null;
    }

    private static Object execVariadic(B1RequestContext ctx, B1Object self, DomMethod fn, Object[] args) {
        XmlNode node = B1XmlState.requireDomNode(ctx, self, fn.display);
        XmlDoc doc = node instanceof XmlDoc d ? d : node.ownerDocument();
        if (fn.id == P_REPLACE_CHILDREN) {
            while (node.firstChild() != null) {
                node.firstChild().detach();
            }
        }
        XmlNode parent = fn.id >= CH_BEFORE ? node.parent() : node;
        if (parent == null) {
            return null;
        }
        XmlNode ref = fn.id == P_PREPEND ? node.firstChild()
                : fn.id == CH_BEFORE || fn.id == CH_REPLACE_WITH ? node
                : fn.id == CH_AFTER ? node.nextSibling() : null;
        for (int i = 0; i < args.length; i++) {
            insertVariadicItem(ctx, fn, parent, doc, args[i], ref, i + 1);
        }
        if (fn.id == CH_REPLACE_WITH) {
            node.detach();
        }
        return null;
    }

    private static void insertVariadicItem(B1RequestContext ctx, DomMethod fn, XmlNode parent, XmlDoc doc,
            Object item, XmlNode ref, int argNum) {
        XmlNode child;
        if (item instanceof B1InternalObject in && in.internal() instanceof B1XmlState.DomNodeHandle dh && dh.node != null) {
            child = dh.node;
        } else if (item instanceof B1Bytes || item instanceof String) {
            byte[] bytes = B1Bytes.bytes(item);
            child = doc != null ? DomCore.createTextNode(doc, bytes) : DomCore.newStandaloneText(bytes);
        } else {
            throw CoreArgs.typeError(ctx.builtins().host, fn.display, argNum, "nodes", "DOMNode|string", item);
        }
        XmlDoc prevDoc = child.ownerDocument();
        DomCore.insertBefore(parent, child, ref);
        if (doc != null && prevDoc != doc) {
            B1XmlState.adoptSubtreeRefs(ctx, child, doc);
        }
    }

    // ---------------------------------------------------------------- argument helpers

    private static XmlNode requireNodeArg(B1CoreHost host, DomMethod fn, Object arg, int num, String name,
            boolean nullable) {
        if (arg == null) {
            if (nullable) {
                return null;
            }
            throw CoreArgs.typeError(host, fn.display, num, name, "DOMNode", null);
        }
        if (arg instanceof B1InternalObject in && in.internal() instanceof B1XmlState.DomNodeHandle dh && dh.node != null) {
            return dh.node;
        }
        throw CoreArgs.typeError(host, fn.display, num, name, nullable ? "?DOMNode" : "DOMNode", arg);
    }

    private static XmlNode requireAttrArg(B1CoreHost host, DomMethod fn, Object arg, int num, String name) {
        if (arg instanceof B1InternalObject in && in.internal() instanceof B1XmlState.DomNodeHandle dh
                && dh.node != null && dh.node.type() == XmlNode.ATTRIBUTE) {
            return dh.node;
        }
        throw CoreArgs.typeError(host, fn.display, num, name, "DOMAttr", arg);
    }
}
