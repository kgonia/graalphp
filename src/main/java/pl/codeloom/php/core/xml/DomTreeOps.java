package pl.codeloom.php.core.xml;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Package-private tree algorithms backing {@link DomCore}: QName validation, php-src legacy insertion checks
 * ({@code dom_node_check_legacy_insertion}), namespace reconciliation on moves ({@code dom_reconcile_ns} /
 * {@code xmlReconciliateNs}), {@code normalize}, {@code isEqualNode}, {@code compareDocumentPosition}, and
 * {@code xmlGetNodePath}.
 */
final class DomTreeOps {
    record QName(String prefix, String local, String qualified) {
    }

    private DomTreeOps() {
    }

    // ---------------------------------------------------------------- QName & NS validation (dom_check_qname)

    static QName validateQName(String namespaceUri, String qname, boolean isAttribute) {
        if (qname == null || qname.isEmpty()) {
            throw new DomException(DomException.NAMESPACE_ERR);
        }
        int colon = qname.indexOf(':');
        String prefix;
        String local;
        if (colon < 0) {
            if (!XmlStrings.isNCName(qname)) {
                throw new DomException(DomException.NAMESPACE_ERR);
            }
            prefix = null;
            local = qname;
        } else {
            if (colon == 0 || colon == qname.length() - 1 || qname.indexOf(':', colon + 1) >= 0) {
                throw new DomException(DomException.NAMESPACE_ERR);
            }
            prefix = qname.substring(0, colon);
            local = qname.substring(colon + 1);
            if (!XmlStrings.isNCName(prefix) || !XmlStrings.isNCName(local)) {
                throw new DomException(DomException.NAMESPACE_ERR);
            }
        }
        boolean emptyUri = namespaceUri == null || namespaceUri.isEmpty();
        if (prefix != null && emptyUri) {
            throw new DomException(DomException.NAMESPACE_ERR);
        }
        if ("xml".equals(prefix) && !XmlNamespace.XML_URI.equals(namespaceUri)) {
            throw new DomException(DomException.NAMESPACE_ERR);
        }
        if (isAttribute) {
            if (("xmlns".equals(qname) || "xmlns".equals(prefix)) && !XmlNamespace.XMLNS_URI.equals(namespaceUri)) {
                throw new DomException(DomException.NAMESPACE_ERR);
            }
            if (!"xmlns".equals(qname) && !"xmlns".equals(prefix) && XmlNamespace.XMLNS_URI.equals(namespaceUri)) {
                throw new DomException(DomException.NAMESPACE_ERR);
            }
        } else {
            if (("xmlns".equals(qname) || "xmlns".equals(prefix)) && !XmlNamespace.XMLNS_URI.equals(namespaceUri)) {
                throw new DomException(DomException.NAMESPACE_ERR);
            }
            if (!"xmlns".equals(prefix) && !"xmlns".equals(qname) && XmlNamespace.XMLNS_URI.equals(namespaceUri)) {
                throw new DomException(DomException.NAMESPACE_ERR);
            }
        }
        return new QName(prefix, local, qname);
    }

    /** Generates a free prefix ({@code base}, {@code base1}, {@code base2}, ... or {@code base1} if {@code skipZero}). */
    static String generateFreePrefix(XmlNode scopeElement, String base, boolean skipBaseItself, String targetUri) {
        if (!skipBaseItself) {
            XmlNamespace existing = scopeElement.lookupNamespace(base);
            if (existing == null || existing.uri.equals(targetUri)) {
                return base;
            }
        }
        for (int n = 1; ; n++) {
            String candidate = base + n;
            XmlNamespace existing = scopeElement.lookupNamespace(candidate);
            if (existing == null || existing.uri.equals(targetUri)) {
                return candidate;
            }
        }
    }

    // ---------------------------------------------------------------- dom_node_check_legacy_insertion

    static boolean isReadOnly(XmlNode n) {
        for (XmlNode cur = n; cur != null; cur = cur.parent) {
            if (cur.type == XmlNode.ENTITY_REF || cur.type == XmlNode.ENTITY_DECL || cur.type == XmlNode.NOTATION) {
                return true;
            }
        }
        return false;
    }

    /**
     * Checks php-src's {@code dom_node_check_legacy_insertion} rules. Throws {@link DomException} when PHP throws, or
     * returns {@code false} when {@code xmlAddChild} refuses a leaf parent (PHP returns {@code false}).
     */
    static boolean checkLegacyInsertion(XmlNode parent, XmlNode child, XmlNode replacing) {
        if (isReadOnly(parent)) {
            throw new DomException(DomException.NO_MODIFICATION_ALLOWED_ERR);
        }
        for (XmlNode up = parent; up != null; up = up.parent) {
            if (up == child) {
                throw new DomException(DomException.HIERARCHY_REQUEST_ERR);
            }
        }
        if (child.type == XmlNode.DOCUMENT || child.type == XmlNode.HTML_DOCUMENT) {
            throw new DomException(DomException.HIERARCHY_REQUEST_ERR);
        }
        if (child.type == XmlNode.ATTRIBUTE) {
            if (parent.type != XmlNode.ELEMENT) {
                throw new DomException(DomException.HIERARCHY_REQUEST_ERR);
            }
        }
        if (parent.type == XmlNode.ATTRIBUTE) {
            if (child.type == XmlNode.FRAGMENT) {
                for (XmlNode k = child.firstChild; k != null; k = k.next) {
                    if (k.type != XmlNode.TEXT && k.type != XmlNode.ENTITY_REF) {
                        throw new DomException(DomException.HIERARCHY_REQUEST_ERR);
                    }
                }
            } else if (child.type != XmlNode.TEXT && child.type != XmlNode.ENTITY_REF) {
                throw new DomException(DomException.HIERARCHY_REQUEST_ERR);
            }
        }
        if (parent.type == XmlNode.TEXT || parent.type == XmlNode.CDATA || parent.type == XmlNode.COMMENT
                || parent.type == XmlNode.PI || parent.type == XmlNode.DOCTYPE) {
            return false;
        }
        XmlDoc owner = parent instanceof XmlDoc d ? d : parent.doc;
        if (parent instanceof XmlDoc docParent) {
            int doctypes = countDoctypes(child);
            XmlDoctype existingDtd = docParent.doctype();
            boolean dtdRemains = existingDtd != null && existingDtd != replacing;
            if (doctypes > 1 || doctypes == 1 && dtdRemains) {
                throw new DomException(DomException.HIERARCHY_REQUEST_ERR,
                        "A document may only contain one document type");
            }
        }
        adoptUnownedNodes(child, owner);
        if (child.doc != owner) {
            throw new DomException(DomException.WRONG_DOCUMENT_ERR);
        }
        return true;
    }

    private static int countDoctypes(XmlNode child) {
        if (child.type == XmlNode.DOCTYPE) {
            return 1;
        }
        if (child.type == XmlNode.FRAGMENT) {
            int count = 0;
            for (XmlNode k = child.firstChild; k != null; k = k.next) {
                if (k.type == XmlNode.DOCTYPE) {
                    count++;
                }
            }
            return count;
        }
        return 0;
    }

    private static void adoptUnownedNodes(XmlNode child, XmlDoc owner) {
        if (owner == null) {
            return;
        }
        if (child.doc == null) {
            assignDocRecursive(child, owner);
        } else if (child.type == XmlNode.FRAGMENT) {
            for (XmlNode k = child.firstChild; k != null; k = k.next) {
                if (k.doc == null) {
                    assignDocRecursive(k, owner);
                }
            }
        }
    }

    private static void assignDocRecursive(XmlNode node, XmlDoc owner) {
        node.doc = owner;
        for (XmlNode a = node.firstAttr; a != null; a = a.next) {
            assignDocRecursive(a, owner);
        }
        for (XmlNode c = node.firstChild; c != null; c = c.next) {
            assignDocRecursive(c, owner);
        }
    }

    // ---------------------------------------------------------------- dom_reconcile_ns / xmlReconciliateNs

    /** Deduplicates local declarations on an unattached element before linking it under {@code parent}. */
    static void deduplicateBeforeInsert(XmlNode parent, XmlNode child) {
        if (parent.type != XmlNode.ELEMENT) {
            return;
        }
        if (child.type == XmlNode.FRAGMENT) {
            for (XmlNode k = child.firstChild; k != null; k = k.next) {
                if (k.type == XmlNode.ELEMENT) {
                    deduplicateElementNs(parent, k);
                }
            }
        } else if (child.type == XmlNode.ELEMENT && child.parent == null) {
            deduplicateElementNs(parent, child);
        }
    }

    private static void deduplicateElementNs(XmlNode parent, XmlNode elem) {
        XmlNamespace d = elem.nsDefs;
        while (d != null) {
            XmlNamespace next = d.next;
            XmlNamespace inScope = parent.lookupNamespace(d.prefix);
            if (inScope != null && inScope.uri.equals(d.uri)) {
                elem.removeNamespaceDeclaration(d.prefix);
                XmlNode.replaceNamespaceRef(elem, d, inScope);
            }
            d = next;
        }
    }

    /** Reconciles any out-of-scope or shadowed namespace bindings in {@code tree} after insertion. */
    static void reconcileAfterInsert(XmlNode tree) {
        if (tree.type != XmlNode.ELEMENT) {
            return;
        }
        Map<XmlNamespace, XmlNamespace> remapped = new IdentityHashMap<>();
        reconcileNode(tree, tree, remapped);
    }

    private static void reconcileNode(XmlNode top, XmlNode cur, Map<XmlNamespace, XmlNamespace> remapped) {
        if (cur.ns != null && cur.ns != XmlNamespace.XML) {
            cur.ns = reconcileBinding(top, cur, cur, cur.ns, remapped);
        }
        for (XmlNode a = cur.firstAttr; a != null; a = a.next) {
            if (a.ns != null && a.ns != XmlNamespace.XML) {
                a.ns = reconcileBinding(top, cur, a, a.ns, remapped);
            }
        }
        for (XmlNode k = cur.firstChild; k != null; k = k.next) {
            if (k.type == XmlNode.ELEMENT) {
                reconcileNode(top, k, remapped);
            }
        }
    }

    private static XmlNamespace reconcileBinding(XmlNode top, XmlNode scopeElem, XmlNode target, XmlNamespace ns,
            Map<XmlNamespace, XmlNamespace> remapped) {
        if (isValidInScope(scopeElem, ns)) {
            return ns;
        }
        XmlNamespace cached = remapped.get(ns);
        if (cached != null && isValidInScope(scopeElem, cached)) {
            applyPrefixRename(target, cached);
            return cached;
        }
        if (ns.prefix != null) {
            XmlNamespace inScope = scopeElem.lookupNamespace(ns.prefix);
            if (inScope == null) {
                XmlNamespace decl = top.declareNamespace(ns.prefix, ns.uri);
                remapped.put(ns, decl);
                return decl;
            }
            if (inScope.uri.equals(ns.uri)) {
                remapped.put(ns, inScope);
                return inScope;
            }
            String newPrefix = generateFreePrefix(scopeElem, ns.prefix, true, ns.uri);
            XmlNamespace decl = ensureDeclaredOnTop(top, newPrefix, ns.uri);
            remapped.put(ns, decl);
            applyPrefixRename(target, decl);
            return decl;
        }
        if (ns.uri.isEmpty()) {
            return null;
        }
        String defPrefix = generateFreePrefix(scopeElem, "default", false, ns.uri);
        XmlNamespace decl = ensureDeclaredOnTop(top, defPrefix, ns.uri);
        remapped.put(ns, decl);
        applyPrefixRename(target, decl);
        return decl;
    }

    private static XmlNamespace ensureDeclaredOnTop(XmlNode top, String prefix, String uri) {
        XmlNamespace existing = top.lookupNamespace(prefix);
        if (existing != null && existing.uri.equals(uri)) {
            return existing;
        }
        return top.declareNamespace(prefix, uri);
    }

    private static void applyPrefixRename(XmlNode target, XmlNamespace ns) {
        if (ns.prefix != null && target.localName != null) {
            target.name = ns.prefix + ":" + target.localName;
        }
    }

    private static boolean isValidInScope(XmlNode elem, XmlNamespace ns) {
        return elem.lookupNamespace(ns.prefix) == ns;
    }

    // ---------------------------------------------------------------- normalize

    static void normalize(XmlNode node) {
        if (node == null) {
            return;
        }
        if (node.type == XmlNode.ELEMENT) {
            for (XmlNode a = node.firstAttr; a != null; a = a.next) {
                if (a.firstChild != null) {
                    normalizeChildren(a);
                    a.syncAttributeValue();
                }
            }
        }
        normalizeChildren(node);
    }

    private static void normalizeChildren(XmlNode parent) {
        XmlNode c = parent.firstChild;
        while (c != null) {
            XmlNode next = c.next;
            if (c.type == XmlNode.TEXT) {
                if (c.value == null || c.value.isEmpty()) {
                    c.detach();
                } else {
                    while (next != null && next.type == XmlNode.TEXT) {
                        XmlNode afterNext = next.next;
                        if (next.value != null && !next.value.isEmpty()) {
                            c.value = c.value + next.value;
                        }
                        next.detach();
                        next = afterNext;
                    }
                }
            } else if (c.type == XmlNode.ELEMENT) {
                normalize(c);
            }
            c = next;
        }
    }

    // ---------------------------------------------------------------- isEqualNode

    static boolean isEqualNode(XmlNode a, XmlNode b) {
        if (a == b) {
            return a != null;
        }
        if (a == null || b == null || a.type != b.type) {
            return false;
        }
        if (!Objects.equals(DomCore.nodeNameString(a), DomCore.nodeNameString(b))
                || !Objects.equals(effectiveLocal(a), effectiveLocal(b))
                || !Objects.equals(effectiveUri(a), effectiveUri(b))
                || !Objects.equals(effectivePrefix(a), effectivePrefix(b))
                || !Objects.equals(DomCore.nodeValueString(a), DomCore.nodeValueString(b))) {
            return false;
        }
        if (a instanceof XmlDoctype da && b instanceof XmlDoctype db) {
            if (!Objects.equals(da.publicId, db.publicId)
                    || !Objects.equals(da.systemId, db.systemId)
                    || !Objects.equals(da.internalSubset(), db.internalSubset())) {
                return false;
            }
        }
        if (a.type == XmlNode.ELEMENT) {
            if (!equalAttributes(a, b)) {
                return false;
            }
        }
        XmlNode ca = a.firstChild;
        XmlNode cb = b.firstChild;
        while (ca != null && cb != null) {
            if (!isEqualNode(ca, cb)) {
                return false;
            }
            ca = ca.next;
            cb = cb.next;
        }
        return ca == null && cb == null;
    }

    private static boolean equalAttributes(XmlNode a, XmlNode b) {
        int countA = 0;
        for (XmlNode attrA = a.firstAttr; attrA != null; attrA = attrA.next) {
            countA++;
            String uri = effectiveUri(attrA);
            XmlNode attrB = uri != null ? b.attributeNs(uri, effectiveLocal(attrA)) : b.attribute(attrA.name);
            if (!isEqualNode(attrA, attrB)) {
                return false;
            }
        }
        int countB = 0;
        for (XmlNode attrB = b.firstAttr; attrB != null; attrB = attrB.next) {
            countB++;
        }
        return countA == countB;
    }

    static String effectiveUri(XmlNode n) {
        if (n.ns != null) {
            return n.ns.uri;
        }
        if (n.type == XmlNode.ATTRIBUTE && n.name != null && n.name.startsWith("xml:")) {
            return XmlNamespace.XML_URI;
        }
        return null;
    }

    static String effectivePrefix(XmlNode n) {
        if (n.ns != null) {
            return n.ns.prefix;
        }
        if (n.type == XmlNode.ATTRIBUTE && n.name != null && n.name.startsWith("xml:")) {
            return "xml";
        }
        return null;
    }

    private static String effectiveLocal(XmlNode n) {
        if (n.type != XmlNode.ELEMENT && n.type != XmlNode.ATTRIBUTE) {
            return null;
        }
        return n.localName != null ? n.localName : n.name;
    }

    // ---------------------------------------------------------------- compareDocumentPosition

    static int compareDocumentPosition(XmlNode a, XmlNode b) {
        if (a == b) {
            return 0;
        }
        if (a == null || b == null) {
            return DomCore.DOCUMENT_POSITION_DISCONNECTED | DomCore.DOCUMENT_POSITION_IMPLEMENTATION_SPECIFIC
                    | DomCore.DOCUMENT_POSITION_PRECEDING;
        }
        XmlNode rootA = treeRoot(a);
        XmlNode rootB = treeRoot(b);
        if (rootA != rootB) {
            int dir = System.identityHashCode(a) < System.identityHashCode(b)
                    ? DomCore.DOCUMENT_POSITION_FOLLOWING : DomCore.DOCUMENT_POSITION_PRECEDING;
            return DomCore.DOCUMENT_POSITION_DISCONNECTED | DomCore.DOCUMENT_POSITION_IMPLEMENTATION_SPECIFIC | dir;
        }
        if (isAttachedAttr(a) && isAttachedAttr(b) && a.parent == b.parent && a.type == b.type) {
            for (XmlNode cur = a.parent.firstAttr; cur != null; cur = cur.next) {
                if (cur == a) {
                    return DomCore.DOCUMENT_POSITION_IMPLEMENTATION_SPECIFIC | DomCore.DOCUMENT_POSITION_FOLLOWING;
                }
                if (cur == b) {
                    return DomCore.DOCUMENT_POSITION_IMPLEMENTATION_SPECIFIC | DomCore.DOCUMENT_POSITION_PRECEDING;
                }
            }
        }
        if (isAncestorOrOwner(a, b)) {
            return DomCore.DOCUMENT_POSITION_CONTAINED_BY | DomCore.DOCUMENT_POSITION_FOLLOWING;
        }
        if (isAncestorOrOwner(b, a)) {
            return DomCore.DOCUMENT_POSITION_CONTAINS | DomCore.DOCUMENT_POSITION_PRECEDING;
        }
        XmlNode elemA = isAttachedAttr(a) ? a.parent : a;
        XmlNode elemB = isAttachedAttr(b) ? b.parent : b;
        if (elemA == elemB) {
            return isAttachedAttr(a) ? DomCore.DOCUMENT_POSITION_FOLLOWING : DomCore.DOCUMENT_POSITION_PRECEDING;
        }
        List<XmlNode> pathA = ancestorChain(elemA);
        List<XmlNode> pathB = ancestorChain(elemB);
        int depth = Math.min(pathA.size(), pathB.size());
        int split = 0;
        while (split < depth && pathA.get(split) == pathB.get(split)) {
            split++;
        }
        XmlNode branchA = pathA.get(split);
        XmlNode branchB = pathB.get(split);
        for (XmlNode s = branchA.next; s != null; s = s.next) {
            if (s == branchB) {
                return DomCore.DOCUMENT_POSITION_FOLLOWING;
            }
        }
        return DomCore.DOCUMENT_POSITION_PRECEDING;
    }

    private static boolean isAttachedAttr(XmlNode n) {
        return n.type == XmlNode.ATTRIBUTE || n.type == XmlXPath.NAMESPACE_NODE;
    }

    private static XmlNode treeRoot(XmlNode n) {
        XmlNode cur = n;
        while (cur.parent != null) {
            cur = cur.parent;
        }
        return cur;
    }

    static boolean isAncestorOrOwner(XmlNode ancestor, XmlNode node) {
        for (XmlNode cur = node.parent; cur != null; cur = cur.parent) {
            if (cur == ancestor) {
                return true;
            }
        }
        return false;
    }

    private static List<XmlNode> ancestorChain(XmlNode n) {
        List<XmlNode> chain = new ArrayList<>(8);
        for (XmlNode cur = n; cur != null; cur = cur.parent) {
            chain.add(cur);
        }
        Collections.reverse(chain);
        return chain;
    }

    // ---------------------------------------------------------------- xmlGetNodePath

    static String getNodePath(XmlNode node) {
        if (node == null || node.type == XmlNode.DOCTYPE || node.type == XmlNode.FRAGMENT
                || node.type == XmlNode.ENTITY_REF || node.type == XmlNode.ENTITY_DECL
                || node.type == XmlNode.NOTATION) {
            return null;
        }
        if (node.type == XmlNode.DOCUMENT || node.type == XmlNode.HTML_DOCUMENT) {
            return "/";
        }
        XmlNode root = treeRoot(node);
        if (root.type == XmlNode.FRAGMENT) {
            return null;
        }
        List<String> steps = new ArrayList<>(8);
        for (XmlNode cur = node; cur != null && cur.type != XmlNode.DOCUMENT && cur.type != XmlNode.HTML_DOCUMENT;
                cur = cur.parent) {
            String step = formatPathStep(cur);
            if (step == null) {
                return null;
            }
            steps.add(step);
        }
        Collections.reverse(steps);
        StringBuilder sb = new StringBuilder();
        for (String step : steps) {
            sb.append('/').append(step);
        }
        return sb.toString();
    }

    private static String formatPathStep(XmlNode cur) {
        return switch (cur.type) {
            case XmlNode.ELEMENT -> elementPathStep(cur);
            case XmlNode.ATTRIBUTE -> "@" + qualifiedStepName(cur);
            case XmlXPath.NAMESPACE_NODE -> "namespace::" + (cur.name == null ? "*[local-name()='']" : cur.name);
            case XmlNode.TEXT, XmlNode.CDATA -> indexedStep(cur, "text()", XmlNode.TEXT, XmlNode.CDATA, null);
            case XmlNode.COMMENT -> indexedStep(cur, "comment()", XmlNode.COMMENT, -1, null);
            case XmlNode.PI -> indexedStep(cur, "processing-instruction('" + cur.name + "')", XmlNode.PI, -1, cur.name);
            default -> null;
        };
    }

    private static String elementPathStep(XmlNode el) {
        boolean wildcard = el.ns != null && el.ns.prefix == null && !el.ns.uri.isEmpty();
        String label = wildcard ? "*" : qualifiedStepName(el);
        XmlNode p = el.parent;
        if (p == null) {
            return label;
        }
        int total = 0;
        int index = 0;
        for (XmlNode c = p.firstChild; c != null; c = c.next) {
            if (c.type != XmlNode.ELEMENT) {
                continue;
            }
            boolean match = wildcard || label.equals(qualifiedStepName(c));
            if (match) {
                total++;
                if (c == el) {
                    index = total;
                }
            }
        }
        return total > 1 ? label + "[" + index + "]" : label;
    }

    private static String qualifiedStepName(XmlNode n) {
        if (n.ns != null && n.ns.prefix != null && n.localName != null) {
            return n.ns.prefix + ":" + n.localName;
        }
        return n.name == null ? "" : n.name;
    }

    private static String indexedStep(XmlNode cur, String label, int type1, int type2, String piTarget) {
        XmlNode p = cur.parent;
        if (p == null) {
            return label;
        }
        int total = 0;
        int index = 0;
        for (XmlNode c = p.firstChild; c != null; c = c.next) {
            if (c.type == type1 || c.type == type2) {
                if (piTarget == null || piTarget.equals(c.name)) {
                    total++;
                    if (c == cur) {
                        index = total;
                    }
                }
            }
        }
        return total > 1 ? label + "[" + index + "]" : label;
    }
}
