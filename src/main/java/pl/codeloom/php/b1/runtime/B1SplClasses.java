package pl.codeloom.php.b1.runtime;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Registers the core SPL classes on a request's class table. */
final class B1SplClasses {
    private B1SplClasses() {
    }

    /** php-src's {@code create_object} handler: allocates default native state before {@code __construct} runs. */
    static Object createState(B1RequestContext ctx, B1RequestContext.ClassDef cls) {
        if (cls.isA("arrayobject") || cls.isA("arrayiterator")) {
            B1SplArrayState st = new B1SplArrayState(ctx);
            st.storage = new B1Array(0);
            return st;
        }
        if (cls.isA("splobjectstorage")) {
            return new B1SplObjectState(ctx);
        }
        if (cls.isA("spldoublylinkedlist")) {
            int mode = cls.isA("splstack") ? B1SplListState.IT_MODE_STACK
                    : cls.isA("splqueue") ? B1SplListState.IT_MODE_QUEUE : 0;
            return new B1SplListState(ctx, mode);
        }
        if (cls.isA("directoryiterator")) {
            int flags = cls.isA("recursivedirectoryiterator") ? 0
                    : cls.isA("filesystemiterator") ? B1SplFiles.SKIP_DOTS : 0;
            return new B1SplDirState(ctx, "", flags);
        }
        if (cls.isA("splfileinfo")) {
            return new B1SplFileState(ctx, "");
        }
        return null;
    }

    static void installClasses(Map<String, B1RequestContext.ClassDef> into) {
        B1RequestContext.ClassDef iterator = into.get("iterator");
        if (into.get("seekableiterator") == null) {
            into.put("seekableiterator", B1Linkage.builtinSubInterface("SeekableIterator", List.of(iterator),
                    new String[][] {{"seek", "void", "offset"}}));
        }
        if (into.get("outeriterator") == null) {
            into.put("outeriterator", B1Linkage.builtinSubInterface("OuterIterator", List.of(iterator),
                    new String[][] {{"getInnerIterator", "?Iterator"}}));
        }
        if (into.get("recursiveiterator") == null) {
            into.put("recursiveiterator", B1Linkage.builtinSubInterface("RecursiveIterator", List.of(iterator),
                    new String[][] {{"hasChildren", "bool"}, {"getChildren", "?RecursiveIterator"}}));
        }
        installArrays(into);
        installLists(into);
        installIterators(into);
        installFiles(into);
    }

    private static void installArrays(Map<String, B1RequestContext.ClassDef> into) {
        Map<String, Object> flags = new LinkedHashMap<String, Object>();
        flags.put("STD_PROP_LIST", 1L);
        flags.put("ARRAY_AS_PROPS", 2L);
        Map<String, B1Callable> ai = new LinkedHashMap<String, B1Callable>();
        Map<String, String> ain = new LinkedHashMap<String, String>();
        add(ai, ain, "ArrayIterator", "__construct", B1SplArrays.AO_CONSTRUCT, 0, "array", "flags");
        add(ai, ain, "ArrayIterator", "__debugInfo", B1SplArrays.AO_DEBUG, 0);
        add(ai, ain, "ArrayIterator", "__serialize", B1SplArrays.AO_SERIALIZE, 0);
        add(ai, ain, "ArrayIterator", "__unserialize", B1SplArrays.AO_UNSERIALIZE, 1, "data");
        add(ai, ain, "ArrayIterator", "append", B1SplArrays.AO_APPEND, 1, "value");
        add(ai, ain, "ArrayIterator", "asort", B1SplArrays.AO_ASORT, 0, "flags");
        add(ai, ain, "ArrayIterator", "count", B1SplArrays.AO_COUNT, 0);
        add(ai, ain, "ArrayIterator", "current", B1SplArrays.AI_CURRENT, 0);
        add(ai, ain, "ArrayIterator", "getArrayCopy", B1SplArrays.AO_COPY, 0);
        add(ai, ain, "ArrayIterator", "getFlags", B1SplArrays.AO_FLAGS, 0);
        add(ai, ain, "ArrayIterator", "key", B1SplArrays.AI_KEY, 0);
        add(ai, ain, "ArrayIterator", "ksort", B1SplArrays.AO_KSORT, 0, "flags");
        add(ai, ain, "ArrayIterator", "natcasesort", B1SplArrays.AO_NATCASE, 0);
        add(ai, ain, "ArrayIterator", "natsort", B1SplArrays.AO_NATSORT, 0);
        add(ai, ain, "ArrayIterator", "next", B1SplArrays.AI_NEXT, 0);
        add(ai, ain, "ArrayIterator", "offsetExists", B1SplArrays.AO_EXISTS, 1, "key");
        add(ai, ain, "ArrayIterator", "offsetGet", B1SplArrays.AO_GET, 1, "key");
        add(ai, ain, "ArrayIterator", "offsetSet", B1SplArrays.AO_SET, 2, "key", "value");
        add(ai, ain, "ArrayIterator", "offsetUnset", B1SplArrays.AO_UNSET, 1, "key");
        add(ai, ain, "ArrayIterator", "rewind", B1SplArrays.AI_REWIND, 0);
        add(ai, ain, "ArrayIterator", "seek", B1SplArrays.AI_SEEK, 1, "offset");
        add(ai, ain, "ArrayIterator", "setFlags", B1SplArrays.AO_SET_FLAGS, 1, "flags");
        add(ai, ain, "ArrayIterator", "uasort", B1SplArrays.AO_UASORT, 1, "callback");
        add(ai, ain, "ArrayIterator", "uksort", B1SplArrays.AO_UKSORT, 1, "callback");
        add(ai, ain, "ArrayIterator", "valid", B1SplArrays.AI_VALID, 0);
        into.put("arrayiterator", B1Linkage.builtinSubClass("ArrayIterator", null, List.of(
                into.get("seekableiterator"), into.get("arrayaccess"), into.get("serializable"), into.get("countable")),
                ai, ain, flags, List.of(), 0));

        Map<String, B1Callable> ao = new LinkedHashMap<String, B1Callable>();
        Map<String, String> aon = new LinkedHashMap<String, String>();
        add(ao, aon, "ArrayObject", "__construct", B1SplArrays.AO_CONSTRUCT, 0, "array", "flags", "iteratorClass");
        add(ao, aon, "ArrayObject", "__debugInfo", B1SplArrays.AO_DEBUG, 0);
        add(ao, aon, "ArrayObject", "__serialize", B1SplArrays.AO_SERIALIZE, 0);
        add(ao, aon, "ArrayObject", "__unserialize", B1SplArrays.AO_UNSERIALIZE, 1, "data");
        add(ao, aon, "ArrayObject", "append", B1SplArrays.AO_APPEND, 1, "value");
        add(ao, aon, "ArrayObject", "asort", B1SplArrays.AO_ASORT, 0, "flags");
        add(ao, aon, "ArrayObject", "count", B1SplArrays.AO_COUNT, 0);
        add(ao, aon, "ArrayObject", "exchangeArray", B1SplArrays.AO_EXCHANGE, 1, "array");
        add(ao, aon, "ArrayObject", "getArrayCopy", B1SplArrays.AO_COPY, 0);
        add(ao, aon, "ArrayObject", "getFlags", B1SplArrays.AO_FLAGS, 0);
        add(ao, aon, "ArrayObject", "getIterator", B1SplArrays.AO_ITER, 0);
        add(ao, aon, "ArrayObject", "getIteratorClass", B1SplArrays.AO_ITER_CLASS, 0);
        add(ao, aon, "ArrayObject", "ksort", B1SplArrays.AO_KSORT, 0, "flags");
        add(ao, aon, "ArrayObject", "natcasesort", B1SplArrays.AO_NATCASE, 0);
        add(ao, aon, "ArrayObject", "natsort", B1SplArrays.AO_NATSORT, 0);
        add(ao, aon, "ArrayObject", "offsetExists", B1SplArrays.AO_EXISTS, 1, "key");
        add(ao, aon, "ArrayObject", "offsetGet", B1SplArrays.AO_GET, 1, "key");
        add(ao, aon, "ArrayObject", "offsetSet", B1SplArrays.AO_SET, 2, "key", "value");
        add(ao, aon, "ArrayObject", "offsetUnset", B1SplArrays.AO_UNSET, 1, "key");
        add(ao, aon, "ArrayObject", "setFlags", B1SplArrays.AO_SET_FLAGS, 1, "flags");
        add(ao, aon, "ArrayObject", "setIteratorClass", B1SplArrays.AO_SET_ITER_CLASS, 1, "iteratorClass");
        add(ao, aon, "ArrayObject", "uasort", B1SplArrays.AO_UASORT, 1, "callback");
        add(ao, aon, "ArrayObject", "uksort", B1SplArrays.AO_UKSORT, 1, "callback");
        into.put("arrayobject", B1Linkage.builtinSubClass("ArrayObject", null, List.of(
                into.get("iteratoraggregate"), into.get("arrayaccess"), into.get("serializable"), into.get("countable")),
                ao, aon, new LinkedHashMap<String, Object>(flags), List.of(), 0));

        Map<String, B1Callable> ra = new LinkedHashMap<String, B1Callable>();
        Map<String, String> ran = new LinkedHashMap<String, String>();
        add(ra, ran, "RecursiveArrayIterator", "hasChildren", B1SplArrays.RAI_HAS, 0);
        add(ra, ran, "RecursiveArrayIterator", "getChildren", B1SplArrays.RAI_CHILDREN, 0);
        Map<String, Object> child = new LinkedHashMap<String, Object>();
        child.put("CHILD_ARRAYS_ONLY", 4L);
        into.put("recursivearrayiterator", B1Linkage.builtinSubClass("RecursiveArrayIterator", into.get("arrayiterator"),
                List.of(into.get("recursiveiterator")), ra, ran, child, List.of(), 0));
    }

    private static void installLists(Map<String, B1RequestContext.ClassDef> into) {
        Map<String, Object> modes = new LinkedHashMap<String, Object>();
        modes.put("IT_MODE_LIFO", 2L);
        modes.put("IT_MODE_FIFO", 0L);
        modes.put("IT_MODE_DELETE", 1L);
        modes.put("IT_MODE_KEEP", 0L);
        Map<String, B1Callable> dl = new LinkedHashMap<String, B1Callable>();
        Map<String, String> dn = new LinkedHashMap<String, String>();
        add(dl, dn, "SplDoublyLinkedList", "__construct", B1SplLists.DL_CONSTRUCT, 0);
        add(dl, dn, "SplDoublyLinkedList", "__debugInfo", B1SplLists.DL_DEBUG, 0);
        add(dl, dn, "SplDoublyLinkedList", "__serialize", B1SplLists.DL_SERIALIZE, 0);
        add(dl, dn, "SplDoublyLinkedList", "__unserialize", B1SplLists.DL_UNSERIALIZE, 1, "data");
        add(dl, dn, "SplDoublyLinkedList", "add", B1SplLists.DL_ADD, 2, "index", "value");
        add(dl, dn, "SplDoublyLinkedList", "pop", B1SplLists.DL_POP, 0);
        add(dl, dn, "SplDoublyLinkedList", "shift", B1SplLists.DL_SHIFT, 0);
        add(dl, dn, "SplDoublyLinkedList", "push", B1SplLists.DL_PUSH, 1, "value");
        add(dl, dn, "SplDoublyLinkedList", "unshift", B1SplLists.DL_UNSHIFT, 1, "value");
        add(dl, dn, "SplDoublyLinkedList", "top", B1SplLists.DL_TOP, 0);
        add(dl, dn, "SplDoublyLinkedList", "bottom", B1SplLists.DL_BOTTOM, 0);
        add(dl, dn, "SplDoublyLinkedList", "count", B1SplLists.DL_COUNT, 0);
        add(dl, dn, "SplDoublyLinkedList", "isEmpty", B1SplLists.DL_EMPTY, 0);
        add(dl, dn, "SplDoublyLinkedList", "setIteratorMode", B1SplLists.DL_SET_MODE, 1, "mode");
        add(dl, dn, "SplDoublyLinkedList", "getIteratorMode", B1SplLists.DL_GET_MODE, 0);
        add(dl, dn, "SplDoublyLinkedList", "rewind", B1SplLists.DL_REWIND, 0);
        add(dl, dn, "SplDoublyLinkedList", "current", B1SplLists.DL_CURRENT, 0);
        add(dl, dn, "SplDoublyLinkedList", "key", B1SplLists.DL_KEY, 0);
        add(dl, dn, "SplDoublyLinkedList", "prev", B1SplLists.DL_PREV, 0);
        add(dl, dn, "SplDoublyLinkedList", "next", B1SplLists.DL_NEXT, 0);
        add(dl, dn, "SplDoublyLinkedList", "valid", B1SplLists.DL_VALID, 0);
        add(dl, dn, "SplDoublyLinkedList", "offsetExists", B1SplLists.DL_EXISTS, 1, "index");
        add(dl, dn, "SplDoublyLinkedList", "offsetGet", B1SplLists.DL_GET, 1, "index");
        add(dl, dn, "SplDoublyLinkedList", "offsetSet", B1SplLists.DL_SET, 2, "index", "value");
        add(dl, dn, "SplDoublyLinkedList", "offsetUnset", B1SplLists.DL_UNSET, 1, "index");
        into.put("spldoublylinkedlist", B1Linkage.builtinSubClass("SplDoublyLinkedList", null, List.of(
                into.get("iterator"), into.get("countable"), into.get("arrayaccess"), into.get("serializable")),
                dl, dn, modes, List.of(), 0));

        Map<String, B1Callable> st = new LinkedHashMap<String, B1Callable>();
        Map<String, String> sn = new LinkedHashMap<String, String>();
        add(st, sn, "SplStack", "__construct", B1SplLists.ST_CONSTRUCT, 0);
        into.put("splstack", B1Linkage.builtinSubClass("SplStack", into.get("spldoublylinkedlist"),
                List.of(), st, sn, Map.of(), List.of(), 0));
        Map<String, B1Callable> qu = new LinkedHashMap<String, B1Callable>();
        Map<String, String> qn = new LinkedHashMap<String, String>();
        add(qu, qn, "SplQueue", "__construct", B1SplLists.QU_CONSTRUCT, 0);
        add(qu, qn, "SplQueue", "enqueue", B1SplLists.DL_ENQUEUE, 1, "value");
        add(qu, qn, "SplQueue", "dequeue", B1SplLists.DL_DEQUEUE, 0);
        into.put("splqueue", B1Linkage.builtinSubClass("SplQueue", into.get("spldoublylinkedlist"),
                List.of(), qu, qn, Map.of(), List.of(), 0));

        Map<String, B1Callable> os = new LinkedHashMap<String, B1Callable>();
        Map<String, String> on = new LinkedHashMap<String, String>();
        add(os, on, "SplObjectStorage", "__construct", B1SplLists.OS_CONSTRUCT, 0);
        add(os, on, "SplObjectStorage", "__debugInfo", B1SplLists.OS_DEBUG, 0);
        add(os, on, "SplObjectStorage", "__serialize", B1SplLists.OS_SERIALIZE, 0);
        add(os, on, "SplObjectStorage", "__unserialize", B1SplLists.OS_UNSERIALIZE, 1, "data");
        add(os, on, "SplObjectStorage", "attach", B1SplLists.OS_ATTACH, 1, "object", "info");
        add(os, on, "SplObjectStorage", "detach", B1SplLists.OS_DETACH, 1, "object");
        add(os, on, "SplObjectStorage", "contains", B1SplLists.OS_CONTAINS, 1, "object");
        add(os, on, "SplObjectStorage", "getInfo", B1SplLists.OS_INFO, 0);
        add(os, on, "SplObjectStorage", "setInfo", B1SplLists.OS_SET_INFO, 1, "info");
        add(os, on, "SplObjectStorage", "getHash", B1SplLists.OS_HASH, 1, "object");
        add(os, on, "SplObjectStorage", "addAll", B1SplLists.OS_ADD_ALL, 1, "storage");
        add(os, on, "SplObjectStorage", "removeAll", B1SplLists.OS_REMOVE_ALL, 1, "storage");
        add(os, on, "SplObjectStorage", "removeAllExcept", B1SplLists.OS_EXCEPT, 1, "storage");
        add(os, on, "SplObjectStorage", "count", B1SplLists.OS_COUNT, 0);
        add(os, on, "SplObjectStorage", "current", B1SplLists.OS_CURRENT, 0);
        add(os, on, "SplObjectStorage", "key", B1SplLists.OS_KEY, 0);
        add(os, on, "SplObjectStorage", "next", B1SplLists.OS_NEXT, 0);
        add(os, on, "SplObjectStorage", "rewind", B1SplLists.OS_REWIND, 0);
        add(os, on, "SplObjectStorage", "valid", B1SplLists.OS_VALID, 0);
        add(os, on, "SplObjectStorage", "offsetExists", B1SplLists.OS_EXISTS, 1, "object");
        add(os, on, "SplObjectStorage", "offsetGet", B1SplLists.OS_GET, 1, "object");
        add(os, on, "SplObjectStorage", "offsetSet", B1SplLists.OS_SET, 2, "object", "info");
        add(os, on, "SplObjectStorage", "offsetUnset", B1SplLists.OS_UNSET, 1, "object");
        add(os, on, "SplObjectStorage", "seek", B1SplLists.OS_SEEK, 1, "offset");
        into.put("splobjectstorage", B1Linkage.builtinSubClass("SplObjectStorage", null, List.of(
                into.get("countable"), into.get("seekableiterator"), into.get("serializable"), into.get("arrayaccess")),
                os, on, Map.of(), List.of(), 0));
    }

    private static void installIterators(Map<String, B1RequestContext.ClassDef> into) {
        Map<String, B1Callable> em = new LinkedHashMap<String, B1Callable>();
        Map<String, String> en = new LinkedHashMap<String, String>();
        add(em, en, "EmptyIterator", "current", B1SplIters.EM_CURRENT, 0);
        add(em, en, "EmptyIterator", "key", B1SplIters.EM_KEY, 0);
        add(em, en, "EmptyIterator", "next", B1SplIters.EM_NEXT, 0);
        add(em, en, "EmptyIterator", "rewind", B1SplIters.EM_REWIND, 0);
        add(em, en, "EmptyIterator", "valid", B1SplIters.EM_VALID, 0);
        into.put("emptyiterator", B1Linkage.builtinSubClass("EmptyIterator", null, List.of(into.get("iterator")),
                em, en, Map.of(), List.of(), 0));

        Map<String, B1Callable> ii = new LinkedHashMap<String, B1Callable>();
        Map<String, String> iin = new LinkedHashMap<String, String>();
        add(ii, iin, "IteratorIterator", "__construct", B1SplIters.II_CONSTRUCT, 1, "iterator", "class");
        add(ii, iin, "IteratorIterator", "getInnerIterator", B1SplIters.II_INNER, 0);
        add(ii, iin, "IteratorIterator", "rewind", B1SplIters.II_REWIND, 0);
        add(ii, iin, "IteratorIterator", "valid", B1SplIters.II_VALID, 0);
        add(ii, iin, "IteratorIterator", "current", B1SplIters.II_CURRENT, 0);
        add(ii, iin, "IteratorIterator", "key", B1SplIters.II_KEY, 0);
        add(ii, iin, "IteratorIterator", "next", B1SplIters.II_NEXT, 0);
        into.put("iteratoriterator", B1Linkage.builtinSubClass("IteratorIterator", null, List.of(into.get("outeriterator")),
                ii, iin, Map.of(), List.of(), 0));

        Map<String, B1Callable> fi = new LinkedHashMap<String, B1Callable>();
        Map<String, String> fin = new LinkedHashMap<String, String>();
        add(fi, fin, "FilterIterator", "__construct", B1SplIters.FI_CONSTRUCT, 1, "iterator");
        add(fi, fin, "FilterIterator", "accept", B1SplIters.FI_ACCEPT, 0);
        add(fi, fin, "FilterIterator", "rewind", B1SplIters.FI_REWIND, 0);
        add(fi, fin, "FilterIterator", "next", B1SplIters.FI_NEXT, 0);
        into.put("filteriterator", B1Linkage.builtinSubClass("FilterIterator", into.get("iteratoriterator"),
                List.of(), fi, fin, Map.of(), List.of(), B1Linkage.ABSTRACT));

        Map<String, B1Callable> cb = new LinkedHashMap<String, B1Callable>();
        Map<String, String> cbn = new LinkedHashMap<String, String>();
        add(cb, cbn, "CallbackFilterIterator", "__construct", B1SplIters.CB_CONSTRUCT, 2, "iterator", "callback");
        add(cb, cbn, "CallbackFilterIterator", "accept", B1SplIters.CB_ACCEPT, 0);
        into.put("callbackfilteriterator", B1Linkage.builtinSubClass("CallbackFilterIterator", into.get("filteriterator"),
                List.of(), cb, cbn, Map.of(), List.of(), 0));

        Map<String, B1Callable> rx = new LinkedHashMap<String, B1Callable>();
        Map<String, String> rxn = new LinkedHashMap<String, String>();
        add(rx, rxn, "RegexIterator", "__construct", B1SplIters.RX_CONSTRUCT, 2, "iterator", "pattern", "mode", "flags", "pregFlags");
        add(rx, rxn, "RegexIterator", "accept", B1SplIters.RX_ACCEPT, 0);
        add(rx, rxn, "RegexIterator", "getMode", B1SplIters.RX_GET_MODE, 0);
        add(rx, rxn, "RegexIterator", "setMode", B1SplIters.RX_SET_MODE, 1, "mode");
        add(rx, rxn, "RegexIterator", "getFlags", B1SplIters.RX_GET_FLAGS, 0);
        add(rx, rxn, "RegexIterator", "setFlags", B1SplIters.RX_SET_FLAGS, 1, "flags");
        add(rx, rxn, "RegexIterator", "getPregFlags", B1SplIters.RX_GET_PREG, 0);
        add(rx, rxn, "RegexIterator", "setPregFlags", B1SplIters.RX_SET_PREG, 1, "pregFlags");
        add(rx, rxn, "RegexIterator", "getRegex", B1SplIters.RX_GET_REGEX, 0);
        Map<String, Object> rxc = new LinkedHashMap<String, Object>();
        rxc.put("USE_KEY", 1L);
        rxc.put("INVERT_MATCH", 2L);
        rxc.put("MATCH", 0L);
        rxc.put("GET_MATCH", 1L);
        rxc.put("ALL_MATCHES", 2L);
        rxc.put("SPLIT", 3L);
        rxc.put("REPLACE", 4L);
        into.put("regexiterator", B1Linkage.builtinSubClass("RegexIterator", into.get("filteriterator"),
                List.of(), rx, rxn, rxc, List.of("replacement"), 0));

        Map<String, B1Callable> rr = new LinkedHashMap<String, B1Callable>();
        Map<String, String> rrn = new LinkedHashMap<String, String>();
        add(rr, rrn, "RecursiveRegexIterator", "__construct", B1SplIters.RR_CONSTRUCT, 2, "iterator", "pattern", "mode", "flags", "pregFlags");
        add(rr, rrn, "RecursiveRegexIterator", "hasChildren", B1SplIters.RR_HAS, 0);
        add(rr, rrn, "RecursiveRegexIterator", "getChildren", B1SplIters.RR_CHILDREN, 0);
        add(rr, rrn, "RecursiveRegexIterator", "accept", B1SplIters.RR_ACCEPT, 0);
        into.put("recursiveregexiterator", B1Linkage.builtinSubClass("RecursiveRegexIterator", into.get("regexiterator"),
                List.of(into.get("recursiveiterator")), rr, rrn, Map.of(), List.of("replacement"), 0));

        Map<String, B1Callable> ap = new LinkedHashMap<String, B1Callable>();
        Map<String, String> apn = new LinkedHashMap<String, String>();
        add(ap, apn, "AppendIterator", "__construct", B1SplIters.AP_CONSTRUCT, 0);
        add(ap, apn, "AppendIterator", "append", B1SplIters.AP_APPEND, 1, "iterator");
        add(ap, apn, "AppendIterator", "rewind", B1SplIters.AP_REWIND, 0);
        add(ap, apn, "AppendIterator", "valid", B1SplIters.AP_VALID, 0);
        add(ap, apn, "AppendIterator", "current", B1SplIters.AP_CURRENT, 0);
        add(ap, apn, "AppendIterator", "key", B1SplIters.AP_KEY, 0);
        add(ap, apn, "AppendIterator", "next", B1SplIters.AP_NEXT, 0);
        add(ap, apn, "AppendIterator", "getInnerIterator", B1SplIters.AP_INNER, 0);
        add(ap, apn, "AppendIterator", "getIteratorIndex", B1SplIters.AP_INDEX, 0);
        add(ap, apn, "AppendIterator", "getArrayIterator", B1SplIters.AP_ARRAY_ITER, 0);
        into.put("appenditerator", B1Linkage.builtinSubClass("AppendIterator", into.get("iteratoriterator"),
                List.of(), ap, apn, Map.of(), List.of(), 0));

        Map<String, B1Callable> li = new LinkedHashMap<String, B1Callable>();
        Map<String, String> lin = new LinkedHashMap<String, String>();
        add(li, lin, "LimitIterator", "__construct", B1SplIters.LI_CONSTRUCT, 1, "iterator", "offset", "limit");
        add(li, lin, "LimitIterator", "rewind", B1SplIters.LI_REWIND, 0);
        add(li, lin, "LimitIterator", "valid", B1SplIters.LI_VALID, 0);
        add(li, lin, "LimitIterator", "next", B1SplIters.LI_NEXT, 0);
        add(li, lin, "LimitIterator", "current", B1SplIters.LI_CURRENT, 0);
        add(li, lin, "LimitIterator", "key", B1SplIters.LI_KEY, 0);
        add(li, lin, "LimitIterator", "getPosition", B1SplIters.LI_POS, 0);
        add(li, lin, "LimitIterator", "seek", B1SplIters.LI_SEEK, 1, "offset");
        into.put("limititerator", B1Linkage.builtinSubClass("LimitIterator", into.get("iteratoriterator"),
                List.of(into.get("seekableiterator")), li, lin, Map.of(), List.of(), 0));

        Map<String, Object> rconst = new LinkedHashMap<String, Object>();
        rconst.put("LEAVES_ONLY", 0L);
        rconst.put("SELF_FIRST", 1L);
        rconst.put("CHILD_FIRST", 2L);
        rconst.put("CATCH_GET_CHILD", 16L);
        Map<String, B1Callable> ri = new LinkedHashMap<String, B1Callable>();
        Map<String, String> rin = new LinkedHashMap<String, String>();
        add(ri, rin, "RecursiveIteratorIterator", "__construct", B1SplIters.RI_CONSTRUCT, 1, "iterator", "mode", "flags");
        add(ri, rin, "RecursiveIteratorIterator", "rewind", B1SplIters.RI_REWIND, 0);
        add(ri, rin, "RecursiveIteratorIterator", "valid", B1SplIters.RI_VALID, 0);
        add(ri, rin, "RecursiveIteratorIterator", "current", B1SplIters.RI_CURRENT, 0);
        add(ri, rin, "RecursiveIteratorIterator", "key", B1SplIters.RI_KEY, 0);
        add(ri, rin, "RecursiveIteratorIterator", "next", B1SplIters.RI_NEXT, 0);
        add(ri, rin, "RecursiveIteratorIterator", "getInnerIterator", B1SplIters.RI_INNER, 0);
        add(ri, rin, "RecursiveIteratorIterator", "getDepth", B1SplIters.RI_DEPTH, 0);
        add(ri, rin, "RecursiveIteratorIterator", "getSubIterator", B1SplIters.RI_SUB, 0, "level");
        add(ri, rin, "RecursiveIteratorIterator", "getMaxDepth", B1SplIters.RI_MAX, 0);
        add(ri, rin, "RecursiveIteratorIterator", "setMaxDepth", B1SplIters.RI_SET_MAX, 1, "maxDepth");
        add(ri, rin, "RecursiveIteratorIterator", "beginIteration", B1SplIters.RI_BEGIN_ITER, 0);
        add(ri, rin, "RecursiveIteratorIterator", "endIteration", B1SplIters.RI_END_ITER, 0);
        add(ri, rin, "RecursiveIteratorIterator", "beginChildren", B1SplIters.RI_BEGIN_CHILDREN, 0);
        add(ri, rin, "RecursiveIteratorIterator", "endChildren", B1SplIters.RI_END_CHILDREN, 0);
        add(ri, rin, "RecursiveIteratorIterator", "nextElement", B1SplIters.RI_NEXT_ELEMENT, 0);
        add(ri, rin, "RecursiveIteratorIterator", "callHasChildren", B1SplIters.RI_CALL_HAS, 0);
        add(ri, rin, "RecursiveIteratorIterator", "callGetChildren", B1SplIters.RI_CALL_GET, 0);
        into.put("recursiveiteratoriterator", B1Linkage.builtinSubClass("RecursiveIteratorIterator", null,
                List.of(into.get("outeriterator")), ri, rin, rconst, List.of(), 0));
    }

    private static void installFiles(Map<String, B1RequestContext.ClassDef> into) {
        Map<String, B1Callable> fi = new LinkedHashMap<String, B1Callable>();
        Map<String, String> fn = new LinkedHashMap<String, String>();
        add(fi, fn, "SplFileInfo", "__construct", B1SplFiles.FI_CONSTRUCT, 1, "filename");
        add(fi, fn, "SplFileInfo", "getPath", B1SplFiles.FI_PATH, 0);
        add(fi, fn, "SplFileInfo", "getFilename", B1SplFiles.FI_FILENAME, 0);
        add(fi, fn, "SplFileInfo", "getExtension", B1SplFiles.FI_EXT, 0);
        add(fi, fn, "SplFileInfo", "getBasename", B1SplFiles.FI_BASENAME, 0, "suffix");
        add(fi, fn, "SplFileInfo", "getPathname", B1SplFiles.FI_PATHNAME, 0);
        add(fi, fn, "SplFileInfo", "getRealPath", B1SplFiles.FI_REAL, 0);
        add(fi, fn, "SplFileInfo", "getSize", B1SplFiles.FI_SIZE, 0);
        add(fi, fn, "SplFileInfo", "getType", B1SplFiles.FI_TYPE, 0);
        add(fi, fn, "SplFileInfo", "isReadable", B1SplFiles.FI_READ, 0);
        add(fi, fn, "SplFileInfo", "isWritable", B1SplFiles.FI_WRITE, 0);
        add(fi, fn, "SplFileInfo", "isExecutable", B1SplFiles.FI_EXEC, 0);
        add(fi, fn, "SplFileInfo", "isFile", B1SplFiles.FI_FILE, 0);
        add(fi, fn, "SplFileInfo", "isDir", B1SplFiles.FI_DIR, 0);
        add(fi, fn, "SplFileInfo", "isLink", B1SplFiles.FI_LINK, 0);
        add(fi, fn, "SplFileInfo", "getMTime", B1SplFiles.FI_MTIME, 0);
        add(fi, fn, "SplFileInfo", "getATime", B1SplFiles.FI_ATIME, 0);
        add(fi, fn, "SplFileInfo", "getCTime", B1SplFiles.FI_CTIME, 0);
        add(fi, fn, "SplFileInfo", "getPerms", B1SplFiles.FI_PERMS, 0);
        add(fi, fn, "SplFileInfo", "getPathInfo", B1SplFiles.FI_PATHINFO, 0, "class");
        add(fi, fn, "SplFileInfo", "getFileInfo", B1SplFiles.FI_FILEINFO, 0, "class");
        add(fi, fn, "SplFileInfo", "__toString", B1SplFiles.FI_STRING, 0);
        into.put("splfileinfo", B1Linkage.builtinSubClass("SplFileInfo", null, List.of(into.get("stringable")),
                fi, fn, Map.of(), List.of(), 0));

        Map<String, B1Callable> di = new LinkedHashMap<String, B1Callable>();
        Map<String, String> din = new LinkedHashMap<String, String>();
        add(di, din, "DirectoryIterator", "__construct", B1SplFiles.DI_CONSTRUCT, 1, "directory");
        add(di, din, "DirectoryIterator", "rewind", B1SplFiles.DI_REWIND, 0);
        add(di, din, "DirectoryIterator", "next", B1SplFiles.DI_NEXT, 0);
        add(di, din, "DirectoryIterator", "valid", B1SplFiles.DI_VALID, 0);
        add(di, din, "DirectoryIterator", "key", B1SplFiles.DI_KEY, 0);
        add(di, din, "DirectoryIterator", "current", B1SplFiles.DI_CURRENT, 0);
        add(di, din, "DirectoryIterator", "seek", B1SplFiles.DI_SEEK, 1, "offset");
        add(di, din, "DirectoryIterator", "isDot", B1SplFiles.DI_DOT, 0);
        add(di, din, "DirectoryIterator", "__toString", B1SplFiles.DI_STRING, 0);
        into.put("directoryiterator", B1Linkage.builtinSubClass("DirectoryIterator", into.get("splfileinfo"),
                List.of(into.get("seekableiterator")), di, din, Map.of(), List.of(), 0));

        Map<String, Object> fconst = new LinkedHashMap<String, Object>();
        fconst.put("CURRENT_AS_PATHNAME", 32L);
        fconst.put("CURRENT_AS_FILEINFO", 0L);
        fconst.put("CURRENT_AS_SELF", 16L);
        fconst.put("KEY_AS_PATHNAME", 0L);
        fconst.put("KEY_AS_FILENAME", 256L);
        fconst.put("SKIP_DOTS", 4096L);
        fconst.put("UNIX_PATHS", 8192L);
        fconst.put("FOLLOW_SYMLINKS", 16384L);
        Map<String, B1Callable> fs = new LinkedHashMap<String, B1Callable>();
        Map<String, String> fsn = new LinkedHashMap<String, String>();
        add(fs, fsn, "FilesystemIterator", "__construct", B1SplFiles.FS_CONSTRUCT, 1, "directory", "flags");
        add(fs, fsn, "FilesystemIterator", "current", B1SplFiles.FS_CURRENT, 0);
        add(fs, fsn, "FilesystemIterator", "key", B1SplFiles.FS_KEY, 0);
        add(fs, fsn, "FilesystemIterator", "getFlags", B1SplFiles.FS_GET_FLAGS, 0);
        add(fs, fsn, "FilesystemIterator", "setFlags", B1SplFiles.FS_SET_FLAGS, 1, "flags");
        into.put("filesystemiterator", B1Linkage.builtinSubClass("FilesystemIterator", into.get("directoryiterator"),
                List.of(), fs, fsn, fconst, List.of(), 0));

        Map<String, B1Callable> rd = new LinkedHashMap<String, B1Callable>();
        Map<String, String> rdn = new LinkedHashMap<String, String>();
        add(rd, rdn, "RecursiveDirectoryIterator", "__construct", B1SplFiles.RD_CONSTRUCT, 1, "directory", "flags");
        add(rd, rdn, "RecursiveDirectoryIterator", "hasChildren", B1SplFiles.RD_HAS, 0, "allowLinks");
        add(rd, rdn, "RecursiveDirectoryIterator", "getChildren", B1SplFiles.RD_CHILDREN, 0);
        add(rd, rdn, "RecursiveDirectoryIterator", "getSubPath", B1SplFiles.RD_SUB_PATH, 0);
        add(rd, rdn, "RecursiveDirectoryIterator", "getSubPathname", B1SplFiles.RD_SUB_PATHNAME, 0);
        into.put("recursivedirectoryiterator", B1Linkage.builtinSubClass("RecursiveDirectoryIterator",
                into.get("filesystemiterator"), List.of(into.get("recursiveiterator")), rd, rdn, Map.of(), List.of(), 0));
    }

    private static void add(Map<String, B1Callable> map, Map<String, String> names, String cls, String method,
            int id, int min, String... params) {
        String lower = pl.codeloom.php.ir.AsciiCase.lower(method);
        map.put(lower, new SplMethod(cls + "::" + method, id, min, params));
        names.put(lower, method);
    }

    /** Fixed-arity SPL method. The body lives on the per-family classes so this one stays allocation-free. */
    static final class SplMethod extends B1Callable {
        private final int id;
        private final int min;

        SplMethod(String display, int id, int min, String... params) {
            super(new boolean[params.length], params);
            this.display = display;
            this.id = id;
            this.min = min;
            this.requiredParams = min;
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
            if (args.length > arity()) throw arityError(ctx, args.length);
            if (arity() > 3) {
                if (args.length < min) throw arityError(ctx, args.length);
                return wide(ctx, self, args.length, args[0], args[1], args.length > 2 ? args[2] : null,
                        args.length > 3 ? args[3] : null, args.length > 4 ? args[4] : null);
            }
            return exec(ctx, self, args.length,
                    args.length > 0 ? args[0] : OMITTED,
                    args.length > 1 ? args[1] : OMITTED,
                    args.length > 2 ? args[2] : OMITTED);
        }

        /** A method of more than three parameters (RegexIterator's constructors): the first count arguments passed. */
        private Object wide(B1RequestContext ctx, B1Object self, int count, Object a, Object b, Object c, Object d, Object e) {
            return switch (id) {
                case B1SplIters.RX_CONSTRUCT -> B1SplIters.regexConstruct(ctx, self, false, count, a, b, c, d, e);
                case B1SplIters.RR_CONSTRUCT -> B1SplIters.regexConstruct(ctx, self, true, count, a, b, c, d, e);
                default -> throw new IllegalStateException("spl method " + id);
            };
        }

        private Object exec(B1RequestContext ctx, B1Object self, int count, Object a, Object b, Object c) {
            if (count < min || count > arity()) throw arityError(ctx, count);
            if (arity() > 3) return wide(ctx, self, count, a, b, c, null, null);
            if (id < 50) return B1SplArrays.exec(ctx, self, id, count, a, b, c);
            if (id < 150) return B1SplLists.exec(ctx, self, id, count, a, b, c);
            if (id < 250) return B1SplIters.exec(ctx, self, id, count, a, b, c);
            return B1SplFiles.exec(ctx, self, id, count, a, b, c);
        }

        private B1Thrown arityError(B1RequestContext ctx, int count) {
            int max = arity();
            int expected = count < min ? min : max;
            String limit = min == max ? "exactly" : count < min ? "at least" : "at most";
            return ctx.error("ArgumentCountError", display + "() expects " + limit + " " + expected + " argument"
                    + (expected == 1 ? "" : "s") + ", " + count + " given");
        }
    }
}
