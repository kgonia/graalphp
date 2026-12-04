package pl.codeloom.php.core.xml;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

/** The XPath 1.0 core function library with libxml2's argument checking (arity 1212, node-set type 1211). */
final class XPathFunctions {
    private XPathFunctions() {
    }

    static Object core(XPathEvaluator ev, String name, List<Object> args, XPathEvaluator.Ctx c) {
        switch (name) {
            case "last":
                arity(args, 0, 0);
                if (c.size() < 0) {
                    throw new XPathError(XPathError.INVALID_CTXT_SIZE);
                }
                return (double) c.size();
            case "position":
                arity(args, 0, 0);
                if (c.position() < 0) {
                    throw new XPathError(XPathError.INVALID_CTXT_POSITION);
                }
                return (double) c.position();
            case "count":
                arity(args, 1, 1);
                return (double) nodeSet(args.get(0)).size();
            case "id":
                arity(args, 1, 1);
                return id(ev, args.get(0), c);
            case "local-name", "namespace-uri", "name":
                return nodeName(ev, name, args, c);
            case "true":
                arity(args, 0, 0);
                return Boolean.TRUE;
            case "false":
                arity(args, 0, 0);
                return Boolean.FALSE;
            case "not":
                arity(args, 1, 1);
                return !ev.toBoolean(args.get(0));
            case "boolean":
                arity(args, 1, 1);
                return ev.toBoolean(args.get(0));
            case "lang":
                arity(args, 1, 1);
                return lang(ev, ev.toStr(args.get(0)), c.node());
            default:
                return coreValues(ev, name, args, c);
        }
    }

    private static Object coreValues(XPathEvaluator ev, String name, List<Object> args, XPathEvaluator.Ctx c) {
        switch (name) {
            case "number":
                arity(args, 0, 1);
                return ev.toNumber(args.isEmpty() ? XPathEvaluator.stringValue(c.node()) : args.get(0));
            case "sum":
                arity(args, 1, 1);
                return sum(nodeSet(args.get(0)));
            case "floor":
                arity(args, 1, 1);
                return Math.floor(ev.toNumber(args.get(0)));
            case "ceiling":
                arity(args, 1, 1);
                return Math.ceil(ev.toNumber(args.get(0)));
            case "round":
                arity(args, 1, 1);
                return XmlXPath.round(ev.toNumber(args.get(0)));
            default:
                return stringFunction(ev, name, args, c);
        }
    }

    private static Object stringFunction(XPathEvaluator ev, String name, List<Object> args, XPathEvaluator.Ctx c) {
        switch (name) {
            case "string":
                arity(args, 0, 1);
                return args.isEmpty() ? XPathEvaluator.stringValue(c.node()) : ev.toStr(args.get(0));
            case "concat":
                arity(args, 2, Integer.MAX_VALUE);
                StringBuilder sb = new StringBuilder();
                for (Object a : args) {
                    sb.append(ev.toStr(a));
                }
                return sb.toString();
            case "starts-with":
                arity(args, 2, 2);
                return ev.toStr(args.get(0)).startsWith(ev.toStr(args.get(1)));
            case "contains":
                arity(args, 2, 2);
                return ev.toStr(args.get(0)).contains(ev.toStr(args.get(1)));
            case "substring-before":
                arity(args, 2, 2);
                return substringBefore(ev.toStr(args.get(0)), ev.toStr(args.get(1)));
            case "substring-after":
                arity(args, 2, 2);
                return substringAfter(ev.toStr(args.get(0)), ev.toStr(args.get(1)));
            case "substring":
                arity(args, 2, 3);
                return substring(ev, args);
            case "string-length":
                arity(args, 0, 1);
                String s = args.isEmpty() ? XPathEvaluator.stringValue(c.node()) : ev.toStr(args.get(0));
                return (double) s.codePointCount(0, s.length());
            case "normalize-space":
                arity(args, 0, 1);
                return normalizeSpace(args.isEmpty() ? XPathEvaluator.stringValue(c.node()) : ev.toStr(args.get(0)));
            case "translate":
                arity(args, 3, 3);
                return translate(ev.toStr(args.get(0)), ev.toStr(args.get(1)), ev.toStr(args.get(2)));
            default:
                throw ev.unknownFunction(name);
        }
    }

    // ---------------------------------------------------------------- helpers

    private static void arity(List<Object> args, int min, int max) {
        if (args.size() < min || args.size() > max) {
            throw new XPathError(XPathError.INVALID_ARITY);
        }
    }

    @SuppressWarnings("unchecked")
    private static List<XmlNode> nodeSet(Object v) {
        if (v instanceof List<?>) {
            return (List<XmlNode>) v;
        }
        throw new XPathError(XPathError.INVALID_TYPE);
    }

    private static Object nodeName(XPathEvaluator ev, String fn, List<Object> args, XPathEvaluator.Ctx c) {
        arity(args, 0, 1);
        XmlNode n;
        if (args.isEmpty()) {
            n = c.node();
        } else {
            List<XmlNode> set = nodeSet(args.get(0));
            if (set.isEmpty()) {
                return "";
            }
            n = set.get(0);
            for (XmlNode m : set) {
                if (ev.compareNodes(m, n) < 0) {
                    n = m;
                }
            }
        }
        switch (n.type) {
            case XmlNode.ELEMENT, XmlNode.ATTRIBUTE:
                if (fn.equals("name")) {
                    return n.name == null ? "" : n.name;
                }
                if (fn.equals("local-name")) {
                    return n.localName != null ? n.localName : n.name;
                }
                if (n.ns != null) {
                    return n.ns.uri;
                }
                return n.type == XmlNode.ATTRIBUTE && n.name != null && n.name.startsWith("xml:")
                        ? XmlNamespace.XML_URI : "";
            case XmlNode.PI, XmlXPath.NAMESPACE_NODE:
                return fn.equals("namespace-uri") || n.name == null ? "" : n.name;
            default:
                return "";
        }
    }

    private static Object id(XPathEvaluator ev, Object arg, XPathEvaluator.Ctx c) {
        StringBuilder tokens = new StringBuilder();
        if (arg instanceof List<?>) {
            for (XmlNode n : nodeSet(arg)) {
                tokens.append(XPathEvaluator.stringValue(n)).append(' ');
            }
        } else {
            tokens.append(ev.toStr(arg));
        }
        List<XmlNode> out = new ArrayList<>();
        Set<XmlNode> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (String token : tokens.toString().split("[ \\t\\r\\n]+")) {
            if (token.isEmpty()) {
                continue;
            }
            XmlNode hit = ev.elementById(c.node(), token);
            if (hit != null && seen.add(hit)) {
                out.add(hit);
            }
        }
        ev.sort(out);
        return out;
    }

    private static boolean lang(XPathEvaluator ev, String wanted, XmlNode context) {
        for (XmlNode n = context; n != null; n = n.parent) {
            if (n.type != XmlNode.ELEMENT) {
                continue;
            }
            String v = n.attributeValue("xml:lang");
            if (v != null) {
                return v.equalsIgnoreCase(wanted)
                        || v.length() > wanted.length() && v.charAt(wanted.length()) == '-'
                        && v.regionMatches(true, 0, wanted, 0, wanted.length());
            }
        }
        return false;
    }

    private static double sum(List<XmlNode> set) {
        double total = 0;
        for (XmlNode n : set) {
            total += XmlXPath.stringToNumber(XPathEvaluator.stringValue(n));
        }
        return total;
    }

    private static String substringBefore(String s, String t) {
        int i = s.indexOf(t);
        return i < 0 ? "" : s.substring(0, i);
    }

    private static String substringAfter(String s, String t) {
        int i = s.indexOf(t);
        return i < 0 ? "" : s.substring(i + t.length());
    }

    private static String substring(XPathEvaluator ev, List<Object> args) {
        String s = ev.toStr(args.get(0));
        double start = XmlXPath.round(ev.toNumber(args.get(1)));
        double end = Double.POSITIVE_INFINITY;
        if (args.size() == 3) {
            end = start + XmlXPath.round(ev.toNumber(args.get(2)));
        }
        if (Double.isNaN(start) || Double.isNaN(end)) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        int position = 1;
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            if (position >= start && position < end) {
                sb.appendCodePoint(cp);
            }
            position++;
        }
        return sb.toString();
    }

    private static String normalizeSpace(String s) {
        StringBuilder sb = new StringBuilder();
        boolean pending = false;
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch == ' ' || ch == '\t' || ch == '\n' || ch == '\r') {
                pending = sb.length() > 0;
            } else {
                if (pending) {
                    sb.append(' ');
                    pending = false;
                }
                sb.append(ch);
            }
        }
        return sb.toString();
    }

    private static String translate(String s, String from, String to) {
        int[] f = from.codePoints().toArray();
        int[] t = to.codePoints().toArray();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            int idx = -1;
            for (int k = 0; k < f.length; k++) {
                if (f[k] == cp) {
                    idx = k;
                    break;
                }
            }
            if (idx < 0) {
                sb.appendCodePoint(cp);
            } else if (idx < t.length) {
                sb.appendCodePoint(t[idx]);
            }
        }
        return sb.toString();
    }
}
