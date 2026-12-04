package pl.codeloom.php.core.xml;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * DTD internal & external subset parser, parameter entity ({@code %pe;}) expander, canonical DTD declaration formatter,
 * and external entity resolver (through {@link LibxmlState#entityLoader()} while honoring {@code LIBXML_NONET} and
 * never fetching network/filesystem resources by default — zero XXE).
 */
final class XmlDtdParser {
    private static final int MAX_PE_DEPTH = 16;

    private final XmlDoctype doctype;
    private final int options;
    private final LibxmlState state;
    private final String baseUri;

    XmlDtdParser(XmlDoctype doctype, int options, LibxmlState state, String baseUri) {
        this.doctype = doctype;
        this.options = options;
        this.state = state;
        this.baseUri = baseUri;
    }

    /** Loads the external subset declared on {@code doctype} when {@code LIBXML_DTDLOAD/DTDATTR/DTDVALID} is active. */
    void loadExternalSubsetIfRequested() {
        if (doctype.systemId == null) {
            return;
        }
        boolean wantDtd = XmlOptions.has(options,
                XmlOptions.LIBXML_DTDLOAD | XmlOptions.LIBXML_DTDATTR | XmlOptions.LIBXML_DTDVALID);
        if (!wantDtd) {
            return;
        }
        String dir = directoryOf(baseUri);
        LibxmlState.ExternalEntityContext ctx = new LibxmlState.ExternalEntityContext(
                dir, doctype.name, doctype.systemId, null);
        String text = fetchExternalText(doctype.publicId, doctype.systemId, ctx);
        if (text != null) {
            parseSubsetString(text, false, new HashSet<>(), 0);
        }
    }

    /** Resolves an external general entity's replacement text when {@code LIBXML_NOENT} or {@code LIBXML_DTDLOAD} is set. */
    static String resolveExternalGeneralEntity(XmlDoctype doctype, String name, int options, LibxmlState state,
            String baseUri) {
        if (doctype == null) {
            return null;
        }
        String[] ids = doctype.externalEntityIds.get(name);
        if (ids == null) {
            return null;
        }
        if (!XmlOptions.has(options, XmlOptions.LIBXML_NOENT | XmlOptions.LIBXML_DTDLOAD)) {
            return null;
        }
        String sysId = resolveRelative(baseUri, ids[1]);
        LibxmlState.ExternalEntityContext ctx = new LibxmlState.ExternalEntityContext(null, null, null, null);
        return fetchExternal(ids[0], sysId, ctx, options, state);
    }

    private String fetchExternalText(String publicId, String systemId, LibxmlState.ExternalEntityContext ctx) {
        String resolvedSys = resolveRelative(baseUri, systemId);
        return fetchExternal(publicId, resolvedSys, ctx, options, state);
    }

    static String fetchExternal(String publicId, String systemId, LibxmlState.ExternalEntityContext ctx,
            int options, LibxmlState state) {
        LibxmlState.ExternalEntityLoader loader = state == null ? null : state.entityLoader();
        if (loader != null) {
            LibxmlState.ExternalEntity ent = loader.resolve(publicId, systemId, ctx);
            if (ent == null || ent.content() == null) {
                report(state, options, new LibxmlError(XmlOptions.LIBXML_ERR_ERROR, 1, 0,
                        "Failed to load external entity because the resolver function returned null\n", "", 0));
                return null;
            }
            String uri = ent.uri() == null ? "" : ent.uri();
            XmlInput.Decoded dec = XmlInput.decode(ent.content(), uri);
            if (dec.text() == null) {
                report(state, options, dec.error());
                return null;
            }
            return stripTextDecl(dec.text());
        }
        reportNetworkBlocked(systemId, options, state);
        return null;
    }

    static boolean reportNetworkBlocked(String systemId, int options, LibxmlState state) {
        if (state != null && state.entityLoader() == null
                && XmlOptions.has(options, XmlOptions.LIBXML_NONET) && isNetworkUri(systemId)) {
            report(state, options, new LibxmlError(XmlOptions.LIBXML_ERR_ERROR, 1543, 0,
                    "Attempt to load network entity " + systemId + "\n", "", 0));
            return true;
        }
        return false;
    }

    private static boolean isNetworkUri(String uri) {
        if (uri == null) {
            return false;
        }
        return uri.regionMatches(true, 0, "http://", 0, 7)
                || uri.regionMatches(true, 0, "https://", 0, 8)
                || uri.regionMatches(true, 0, "ftp://", 0, 6);
    }

    private static String directoryOf(String uri) {
        if (uri == null || uri.isEmpty()) {
            return "/";
        }
        int slash = Math.max(uri.lastIndexOf('/'), uri.lastIndexOf('\\'));
        return slash >= 0 ? uri.substring(0, slash + 1) : "/";
    }

    private static String resolveRelative(String base, String sys) {
        if (sys == null || isNetworkUri(sys) || sys.startsWith("/") || sys.startsWith("file:")) {
            return sys;
        }
        if (base == null || base.isEmpty()) {
            return "/" + sys;
        }
        int slash = Math.max(base.lastIndexOf('/'), base.lastIndexOf('\\'));
        return slash >= 0 ? base.substring(0, slash + 1) + sys : "/" + sys;
    }

    /** Strips an optional leading {@code <?xml ... encoding="..."?>} text declaration from an external parsed entity. */
    private static String stripTextDecl(String s) {
        if (s.startsWith("<?xml") && s.length() > 5 && XmlInput.isBlank(s.charAt(5))) {
            int close = s.indexOf("?>", 5);
            if (close > 0) {
                int next = close + 2;
                if (next < s.length() && s.charAt(next) == '\n') {
                    next++;
                }
                return s.substring(next);
            }
        }
        return s;
    }

    private static void report(LibxmlState state, int options, LibxmlError e) {
        if (state == null) {
            return;
        }
        if (e.level() == XmlOptions.LIBXML_ERR_WARNING ? XmlOptions.has(options, XmlOptions.LIBXML_NOWARNING)
                : XmlOptions.has(options, XmlOptions.LIBXML_NOERROR)) {
            return;
        }
        state.report(e);
    }

    // ---------------------------------------------------------------- subset declarations

    /** Parses one markup declaration {@code <!...>} or parameter entity ref {@code %pe;}, recording into {@code doctype}. */
    boolean processDeclaration(String raw, boolean recordInInternalSubset) {
        return processDeclaration(raw, recordInInternalSubset, new HashSet<>(), 0);
    }

    private boolean processDeclaration(String raw, boolean recordInternal, Set<String> activePe, int depth) {
        if (raw.startsWith("<!--") || raw.startsWith("<?")) {
            if (recordInternal) {
                doctype.declarations.add(raw);
            }
            return true;
        }
        if (raw.startsWith("%") && raw.endsWith(";")) {
            String peName = raw.substring(1, raw.length() - 1);
            return expandParameterEntity(peName, recordInternal, activePe, depth);
        }
        if (raw.startsWith("<!ENTITY")) {
            return parseEntityDecl(raw, recordInternal, activePe);
        }
        if (raw.startsWith("<!ATTLIST")) {
            return parseAttlistDecl(raw, recordInternal, activePe);
        }
        if (raw.startsWith("<!ELEMENT")) {
            return parseElementDecl(raw, recordInternal, activePe);
        }
        if (raw.startsWith("<!NOTATION")) {
            return parseNotationDecl(raw);
        }
        return false;
    }

    private boolean expandParameterEntity(String peName, boolean recordInternal, Set<String> activePe, int depth) {
        if (depth >= MAX_PE_DEPTH || !activePe.add(peName)) {
            return false;
        }
        try {
            String repl = doctype.parameterEntities.get(peName);
            if (repl == null && doctype.externalParameterEntities.containsKey(peName)) {
                String[] ids = doctype.externalParameterEntities.get(peName);
                if (XmlOptions.has(options, XmlOptions.LIBXML_DTDLOAD | XmlOptions.LIBXML_NOENT)) {
                    String sys = resolveRelative(baseUri, ids[1]);
                    if (!reportNetworkBlocked(sys, options, state)) {
                        repl = fetchExternal(ids[0], sys,
                                new LibxmlState.ExternalEntityContext(null, null, null, null), options, state);
                    }
                }
            }
            if (repl != null) {
                parseSubsetString(repl, recordInternal, activePe, depth + 1);
            }
            return true;
        } finally {
            activePe.remove(peName);
        }
    }

    void parseSubsetString(String src, boolean recordInternal, Set<String> activePe, int depth) {
        int i = 0;
        int n = src.length();
        while (i < n) {
            while (i < n && XmlInput.isBlank(src.charAt(i))) {
                i++;
            }
            if (i >= n) {
                break;
            }
            if (src.startsWith("<!--", i)) {
                int end = src.indexOf("-->", i + 4);
                int stop = end < 0 ? n : end + 3;
                processDeclaration(src.substring(i, stop), recordInternal, activePe, depth);
                i = stop;
            } else if (src.startsWith("<?", i)) {
                int end = src.indexOf("?>", i + 2);
                int stop = end < 0 ? n : end + 2;
                processDeclaration(src.substring(i, stop), recordInternal, activePe, depth);
                i = stop;
            } else if (src.charAt(i) == '%') {
                int semi = src.indexOf(';', i + 1);
                if (semi < 0) {
                    break;
                }
                processDeclaration(src.substring(i, semi + 1), recordInternal, activePe, depth);
                i = semi + 1;
            } else if (src.charAt(i) == '<') {
                int end = declarationEnd(src, i);
                if (end < 0) {
                    break;
                }
                processDeclaration(src.substring(i, end), recordInternal, activePe, depth);
                i = end;
            } else {
                break;
            }
        }
    }

    static int declarationEnd(String src, int from) {
        char quote = 0;
        for (int i = from + 1; i < src.length(); i++) {
            char c = src.charAt(i);
            if (quote != 0) {
                if (c == quote) {
                    quote = 0;
                }
            } else if (c == '"' || c == '\'') {
                quote = c;
            } else if (c == '>') {
                return i + 1;
            }
        }
        return -1;
    }

    private String expandInlinePe(String decl, Set<String> activePe) {
        if (decl.indexOf('%') < 0 || doctype.parameterEntities.isEmpty()) {
            return decl;
        }
        StringBuilder sb = new StringBuilder(decl.length() + 16);
        char quote = 0;
        for (int i = 0; i < decl.length(); i++) {
            char c = decl.charAt(i);
            if (quote != 0) {
                if (c == quote) {
                    quote = 0;
                }
                sb.append(c);
                continue;
            }
            if (c == '"' || c == '\'') {
                quote = c;
                sb.append(c);
                continue;
            }
            if (c == '%' && i + 1 < decl.length() && JavaXmlParser.isNameStart(decl.charAt(i + 1))) {
                int semi = decl.indexOf(';', i + 1);
                if (semi > i + 1) {
                    String name = decl.substring(i + 1, semi);
                    String repl = activePe.contains(name) ? null : doctype.parameterEntities.get(name);
                    if (repl != null) {
                        sb.append(' ').append(repl).append(' ');
                        i = semi;
                        continue;
                    }
                }
            }
            sb.append(c);
        }
        return sb.toString();
    }

    // ---------------------------------------------------------------- ELEMENT, ATTLIST, ENTITY, NOTATION

    private boolean parseElementDecl(String raw, boolean recordInternal, Set<String> activePe) {
        String s = expandInlinePe(raw, activePe);
        if (s.length() <= 10 || !XmlInput.isBlank(s.charAt(9))) {
            return false;
        }
        int i = skipBlanks(s, 10);
        int nameEnd = scanName(s, i);
        if (nameEnd == i) {
            return false;
        }
        String elemName = s.substring(i, nameEnd);
        i = skipBlanks(s, nameEnd);
        int gt = s.lastIndexOf('>');
        if (gt <= i) {
            return false;
        }
        String content = canonicalContentSpec(s.substring(i, gt).trim());
        if (recordInternal) {
            doctype.declarations.add("<!ELEMENT " + elemName + " " + content + ">");
        }
        return true;
    }

    private static String canonicalContentSpec(String spec) {
        if (spec.equals("EMPTY") || spec.equals("ANY")) {
            return spec;
        }
        StringBuilder sb = new StringBuilder(spec.length() + 8);
        boolean blank = false;
        for (int i = 0; i < spec.length(); i++) {
            char c = spec.charAt(i);
            if (XmlInput.isBlank(c)) {
                blank = true;
                continue;
            }
            if (c == '|') {
                if (!sb.isEmpty() && sb.charAt(sb.length() - 1) != ' ') {
                    sb.append(' ');
                }
                sb.append("| ");
                blank = false;
                continue;
            }
            if (c == ',') {
                sb.append(", ");
                blank = false;
                continue;
            }
            if (c == '(' || c == ')' || c == '*' || c == '+' || c == '?') {
                sb.append(c);
                blank = false;
                continue;
            }
            if (blank && !sb.isEmpty()) {
                char prev = sb.charAt(sb.length() - 1);
                if (prev != '(' && prev != ' ') {
                    sb.append(' ');
                }
            }
            blank = false;
            sb.append(c);
        }
        return sb.toString();
    }

    private boolean parseAttlistDecl(String raw, boolean recordInternal, Set<String> activePe) {
        String s = expandInlinePe(raw, activePe);
        if (s.length() <= 10 || !XmlInput.isBlank(s.charAt(9))) {
            return false;
        }
        int gt = s.lastIndexOf('>');
        if (gt < 0) {
            return false;
        }
        int i = skipBlanks(s, 10);
        int elemEnd = scanName(s, i);
        if (elemEnd == i) {
            return false;
        }
        String elem = s.substring(i, elemEnd);
        i = skipBlanks(s, elemEnd);
        List<String> formatted = new ArrayList<>(4);
        while (i < gt) {
            int attrEnd = scanName(s, i);
            if (attrEnd == i) {
                return false;
            }
            String attrName = s.substring(i, attrEnd);
            i = skipBlanks(s, attrEnd);
            if (i >= gt) {
                return false;
            }
            String attrType;
            if (s.startsWith("NOTATION", i) && i + 8 < gt && XmlInput.isBlank(s.charAt(i + 8))) {
                int open = s.indexOf('(', i + 8);
                int close = open >= 0 ? s.indexOf(')', open) : -1;
                if (close < 0 || close >= gt) {
                    return false;
                }
                attrType = "NOTATION " + canonicalContentSpec(s.substring(open, close + 1));
                i = skipBlanks(s, close + 1);
            } else if (s.charAt(i) == '(') {
                int close = s.indexOf(')', i);
                if (close < 0 || close >= gt) {
                    return false;
                }
                attrType = canonicalContentSpec(s.substring(i, close + 1));
                i = skipBlanks(s, close + 1);
            } else {
                int tEnd = scanName(s, i);
                if (tEnd == i) {
                    return false;
                }
                attrType = s.substring(i, tEnd);
                i = skipBlanks(s, tEnd);
            }
            String mode = null;
            String defVal = null;
            if (s.startsWith("#IMPLIED", i)) {
                mode = "#IMPLIED";
                i = skipBlanks(s, i + 8);
            } else if (s.startsWith("#REQUIRED", i)) {
                mode = "#REQUIRED";
                i = skipBlanks(s, i + 9);
            } else {
                if (s.startsWith("#FIXED", i)) {
                    mode = "#FIXED";
                    i = skipBlanks(s, i + 6);
                }
                if (i >= gt || s.charAt(i) != '"' && s.charAt(i) != '\'') {
                    return false;
                }
                int close = s.indexOf(s.charAt(i), i + 1);
                if (close < 0 || close >= gt) {
                    return false;
                }
                defVal = resolveEntityLiteral(s.substring(i + 1, close));
                i = skipBlanks(s, close + 1);
            }
            doctype.recordAttrDecl(new XmlDoctype.AttrDecl(elem, attrName, attrType, mode, defVal));
            StringBuilder line = new StringBuilder("<!ATTLIST ").append(elem).append(' ').append(attrName)
                    .append(' ').append(attrType);
            if (mode != null) {
                line.append(' ').append(mode);
            }
            if (defVal != null) {
                line.append(' ').append(XmlDoctype.quoteLiteral(defVal));
            }
            line.append('>');
            formatted.add(line.toString());
        }
        if (recordInternal) {
            doctype.declarations.addAll(formatted);
        }
        return true;
    }

    private boolean parseEntityDecl(String s, boolean recordInternal, Set<String> activePe) {
        if (s.length() <= 8 || !XmlInput.isBlank(s.charAt(8))) {
            return false;
        }
        int gt = s.lastIndexOf('>');
        if (gt < 0) {
            return false;
        }
        int i = skipBlanks(s, 8);
        boolean param = false;
        if (i < gt && s.charAt(i) == '%' && i + 1 < gt && XmlInput.isBlank(s.charAt(i + 1))) {
            param = true;
            i = skipBlanks(s, i + 1);
        }
        int nameEnd = scanName(s, i);
        if (nameEnd == i) {
            return false;
        }
        String name = s.substring(i, nameEnd);
        i = skipBlanks(s, nameEnd);
        if (i >= gt) {
            return false;
        }
        if (s.charAt(i) == '"' || s.charAt(i) == '\'') {
            int close = s.indexOf(s.charAt(i), i + 1);
            if (close < 0 || close >= gt) {
                return false;
            }
            String rawVal = s.substring(i + 1, close);
            String resolved = resolveEntityValue(rawVal, activePe);
            if (param) {
                doctype.parameterEntities.putIfAbsent(name, resolved);
            } else {
                doctype.entities.putIfAbsent(name, resolved);
            }
            if (recordInternal) {
                doctype.declarations.add("<!ENTITY " + (param ? "% " : "") + name + " " + quoteEntityValue(rawVal) + ">");
            }
            return true;
        }
        String pubId = null;
        String sysId;
        if (s.startsWith("SYSTEM", i)) {
            i = skipBlanks(s, i + 6);
            int[] q = readQuoted(s, i, gt);
            if (q == null) {
                return false;
            }
            sysId = s.substring(q[0], q[1]);
            i = skipBlanks(s, q[2]);
        } else if (s.startsWith("PUBLIC", i)) {
            i = skipBlanks(s, i + 6);
            int[] q1 = readQuoted(s, i, gt);
            if (q1 == null) {
                return false;
            }
            pubId = s.substring(q1[0], q1[1]);
            i = skipBlanks(s, q1[2]);
            int[] q2 = readQuoted(s, i, gt);
            if (q2 == null) {
                return false;
            }
            sysId = s.substring(q2[0], q2[1]);
            i = skipBlanks(s, q2[2]);
        } else {
            return false;
        }
        String ndata = null;
        if (!param && s.startsWith("NDATA", i)) {
            i = skipBlanks(s, i + 5);
            int nEnd = scanName(s, i);
            if (nEnd == i) {
                return false;
            }
            ndata = s.substring(i, nEnd);
        }
        if (param) {
            doctype.externalParameterEntities.putIfAbsent(name, new String[] {pubId, sysId});
        } else {
            doctype.externalEntityIds.putIfAbsent(name, new String[] {pubId, sysId});
            if (!doctype.externalEntities.contains(name)) {
                doctype.externalEntities.add(name);
            }
        }
        if (recordInternal) {
            StringBuilder line = new StringBuilder("<!ENTITY ");
            if (param) {
                line.append("% ");
            }
            line.append(name);
            if (pubId != null) {
                line.append(" PUBLIC ").append(XmlDoctype.quoteLiteral(pubId)).append(' ')
                        .append(XmlDoctype.quoteLiteral(sysId));
            } else {
                line.append(" SYSTEM ").append(XmlDoctype.quoteLiteral(sysId));
            }
            if (ndata != null) {
                line.append(" NDATA ").append(ndata);
            }
            line.append('>');
            doctype.declarations.add(line.toString());
        }
        return true;
    }

    private boolean parseNotationDecl(String s) {
        if (s.length() <= 10 || !XmlInput.isBlank(s.charAt(10))) {
            return false;
        }
        int gt = s.lastIndexOf('>');
        if (gt < 0) {
            return false;
        }
        int i = skipBlanks(s, 10);
        int nameEnd = scanName(s, i);
        if (nameEnd == i) {
            return false;
        }
        String name = s.substring(i, nameEnd);
        i = skipBlanks(s, nameEnd);
        String pubId = null;
        String sysId = null;
        if (s.startsWith("PUBLIC", i)) {
            i = skipBlanks(s, i + 6);
            int[] q1 = readQuoted(s, i, gt);
            if (q1 == null) {
                return false;
            }
            pubId = s.substring(q1[0], q1[1]);
            i = skipBlanks(s, q1[2]);
            if (i < gt && (s.charAt(i) == '"' || s.charAt(i) == '\'')) {
                int[] q2 = readQuoted(s, i, gt);
                if (q2 == null) {
                    return false;
                }
                sysId = s.substring(q2[0], q2[1]);
            }
        } else if (s.startsWith("SYSTEM", i)) {
            i = skipBlanks(s, i + 6);
            int[] q = readQuoted(s, i, gt);
            if (q == null) {
                return false;
            }
            sysId = s.substring(q[0], q[1]);
        } else {
            return false;
        }
        doctype.notations.putIfAbsent(name, new XmlDoctype.NotationDecl(name, pubId, sysId));
        return true;
    }

    private static String quoteEntityValue(String v) {
        if (v.indexOf('"') >= 0 && v.indexOf('\'') < 0) {
            return "'" + v + "'";
        }
        if (v.indexOf('"') >= 0) {
            return "\"" + v.replace("\"", "&quot;") + "\"";
        }
        return "\"" + v + "\"";
    }

    private String resolveEntityValue(String v, Set<String> activePe) {
        String expanded = v;
        if (expanded.indexOf('%') >= 0 && !doctype.parameterEntities.isEmpty()) {
            StringBuilder sb = new StringBuilder(expanded.length());
            for (int i = 0; i < expanded.length(); i++) {
                if (expanded.charAt(i) == '%') {
                    int semi = expanded.indexOf(';', i + 1);
                    if (semi > i + 1) {
                        String pe = expanded.substring(i + 1, semi);
                        String repl = activePe.contains(pe) ? null : doctype.parameterEntities.get(pe);
                        if (repl != null) {
                            sb.append(repl);
                            i = semi;
                            continue;
                        }
                    }
                }
                sb.append(expanded.charAt(i));
            }
            expanded = sb.toString();
        }
        return resolveCharRefs(expanded);
    }

    private String resolveEntityLiteral(String v) {
        String s = resolveCharRefs(v);
        if (s.indexOf('&') < 0) {
            return s;
        }
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '&') {
                int semi = s.indexOf(';', i + 1);
                if (semi > i + 1) {
                    String name = s.substring(i + 1, semi);
                    String repl = switch (name) {
                        case "lt" -> "<";
                        case "gt" -> ">";
                        case "amp" -> "&";
                        case "apos" -> "'";
                        case "quot" -> "\"";
                        default -> doctype.entities.get(name);
                    };
                    if (repl != null) {
                        sb.append(repl);
                        i = semi;
                        continue;
                    }
                }
            }
            sb.append(c);
        }
        return sb.toString();
    }

    static String resolveCharRefs(String v) {
        if (v.indexOf("&#") < 0) {
            return v;
        }
        StringBuilder sb = new StringBuilder(v.length());
        for (int i = 0; i < v.length(); i++) {
            int semi = v.startsWith("&#", i) ? v.indexOf(';', i) : -1;
            if (semi > i + 2) {
                boolean hex = v.charAt(i + 2) == 'x';
                try {
                    sb.appendCodePoint(Integer.parseInt(v.substring(i + (hex ? 3 : 2), semi), hex ? 16 : 10));
                    i = semi;
                    continue;
                } catch (IllegalArgumentException e) {
                    // not a character reference: keep it literally
                }
            }
            sb.append(v.charAt(i));
        }
        return sb.toString();
    }

    private static int skipBlanks(String s, int i) {
        while (i < s.length() && XmlInput.isBlank(s.charAt(i))) {
            i++;
        }
        return i;
    }

    private static int scanName(String s, int i) {
        if (i >= s.length() || !JavaXmlParser.isNameStart(s.charAt(i))) {
            return i;
        }
        int p = i + 1;
        while (p < s.length() && JavaXmlParser.isNameChar(s.charAt(p))) {
            p++;
        }
        return p;
    }

    private static int[] readQuoted(String s, int i, int limit) {
        if (i >= limit || s.charAt(i) != '"' && s.charAt(i) != '\'') {
            return null;
        }
        int close = s.indexOf(s.charAt(i), i + 1);
        if (close < 0 || close >= limit) {
            return null;
        }
        return new int[] {i + 1, close, close + 1};
    }
}
