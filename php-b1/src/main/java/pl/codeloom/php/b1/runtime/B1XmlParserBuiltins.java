package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.core.HeldValues;
import pl.codeloom.php.core.xml.XmlErrors;
import pl.codeloom.php.core.xml.XmlEvent;
import pl.codeloom.php.core.xml.XmlEventParser;
import pl.codeloom.php.core.xml.XmlEventResult;
import pl.codeloom.php.core.xml.XmlNamespace;
import pl.codeloom.php.core.xml.XmlNode;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

/**
 * ext/xml (xml_parser_create() and the xml_* functions) on B1, over the shared pure-Java XML parser: PHP 8.5 builds
 * ext/xml on libxml2, so the parser is {@link XmlEventParser} (the one behind DOM and SimpleXML, with entity loading
 * off) and the error codes and texts are libxml2's. A parse is replayed from its event list: each xml_parse() call
 * parses what has arrived and hands the handlers the events not yet delivered, holding back the ones that end where
 * the data does (libxml2's push parser does the same with a tag or text it cannot yet tell the end of).
 */
final class B1XmlParserBuiltins extends B1Module {
    private static final int CREATE = 0, CREATE_NS = 1, SET_OBJECT = 2, SET_ELEMENT = 3, SET_CDATA = 4, SET_PI = 5,
            SET_DEFAULT = 6, SET_UNPARSED = 7, SET_NOTATION = 8, SET_EXTERNAL = 9, SET_START_NS = 10, SET_END_NS = 11,
            PARSE = 12, PARSE_INTO_STRUCT = 13, ERROR_CODE = 14, ERROR_STRING = 15, LINE = 16, COLUMN = 17, BYTE = 18,
            FREE = 19, SET_OPTION = 20, GET_OPTION = 21;
    private static final int OPT_CASE = 1, OPT_TARGET = 2, OPT_SKIP_TAGSTART = 3, OPT_SKIP_WHITE = 4, OPT_HUGE = 5;
    private static final int H_START = 0, H_END = 1, H_CDATA = 2, H_PI = 3, H_DEFAULT = 4, H_UNPARSED = 5,
            H_NOTATION = 6, H_EXTERNAL = 7, H_START_NS = 8, H_END_NS = 9;

    static void register(B1BuiltinRegistry.Builder b) {
        B1XmlParserBuiltins m = new B1XmlParserBuiltins();
        b.add("xml_parser_create", m, CREATE);
        b.add("xml_parser_create_ns", m, CREATE_NS);
        b.add("xml_set_object", m, SET_OBJECT);
        b.add("xml_set_element_handler", m, SET_ELEMENT);
        b.add("xml_set_character_data_handler", m, SET_CDATA);
        b.add("xml_set_processing_instruction_handler", m, SET_PI);
        b.add("xml_set_default_handler", m, SET_DEFAULT);
        b.add("xml_set_unparsed_entity_decl_handler", m, SET_UNPARSED);
        b.add("xml_set_notation_decl_handler", m, SET_NOTATION);
        b.add("xml_set_external_entity_ref_handler", m, SET_EXTERNAL);
        b.add("xml_set_start_namespace_decl_handler", m, SET_START_NS);
        b.add("xml_set_end_namespace_decl_handler", m, SET_END_NS);
        b.add("xml_parse", m, PARSE);
        b.add("xml_parse_into_struct", m, PARSE_INTO_STRUCT);
        b.add("xml_get_error_code", m, ERROR_CODE);
        b.add("xml_error_string", m, ERROR_STRING);
        b.add("xml_get_current_line_number", m, LINE);
        b.add("xml_get_current_column_number", m, COLUMN);
        b.add("xml_get_current_byte_index", m, BYTE);
        b.add("xml_parser_free", m, FREE);
        b.add("xml_parser_set_option", m, SET_OPTION);
        b.add("xml_parser_get_option", m, GET_OPTION);
        b.addClass("XMLParser", () -> B1BuiltinRegistry.internalClass("XMLParser",
                "Cannot directly construct XMLParser, use xml_parser_create() or xml_parser_create_ns() instead", List.of()));
    }

    /** An XMLParser's state: its options, handlers and what the parse has delivered so far. */
    static final class Parser implements AutoCloseable, HeldValues {
        final B1RequestContext ctx;
        boolean namespaces;
        String separator = ":";
        String sourceEncoding;
        String targetEncoding = "UTF-8";
        boolean caseFolding = true;
        int skipTagstart;
        boolean skipWhite;
        boolean huge;
        final Object[] handlers = new Object[10];
        Object object;
        final ByteArrayOutputStream data = new ByteArrayOutputStream();
        int delivered;
        boolean finished;
        int errorCode;
        int line = 1;
        int column = 1;
        long byteIndex;
        /** xml_parse_into_struct()'s collection (null while the user's handlers are in use). */
        Struct struct;

        Parser(B1RequestContext ctx) { this.ctx = ctx; }

        @Override public void close() {
            for (int i = 0; i < handlers.length; i++) {
                Object h = handlers[i];
                handlers[i] = null;
                B1Object.release(ctx, h);
            }
            Object o = object;
            object = null;
            B1Object.release(ctx, o);
        }

        @Override public void heldValues(Consumer<Object> visit) {
            for (Object h : handlers) if (h != null) visit.accept(h);
            if (object != null) visit.accept(object);
        }
    }

    private static Parser parser(B1RequestContext ctx, B1Builtin fn, Object value) {
        if (value instanceof B1InternalObject o && o.internal() instanceof Parser p) return p;
        throw typeError(ctx, fn, 0, "XMLParser", value);
    }

    @Override protected Object run(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        switch (fn.id) {
            case CREATE, CREATE_NS: {
                Parser p = new Parser(ctx);
                byte[] encoding = nullableStr(ctx, fn, args, 0);
                if (encoding != null && encoding.length > 0) {
                    String name = new String(encoding, StandardCharsets.ISO_8859_1).toUpperCase(Locale.ROOT);
                    if (!name.equals("UTF-8") && !name.equals("ISO-8859-1") && !name.equals("US-ASCII"))
                        throw valueError(ctx, fn, 0, "is not a supported source encoding");
                    p.sourceEncoding = name;
                }
                if (fn.id == CREATE_NS) {
                    p.namespaces = true;
                    byte[] separator = str(ctx, fn, args, 1, new byte[] {':'});
                    p.separator = separator.length == 0 ? "" : new String(separator, 0, 1, StandardCharsets.ISO_8859_1);
                }
                return host(ctx).newInternalObject("XMLParser", p);
            }
            case SET_OBJECT: {
                Parser p = parser(ctx, fn, args[0]);
                if (!(args[1] instanceof B1Object)) throw typeError(ctx, fn, 1, "object", args[1]);
                host(ctx).deprecated("Function xml_set_object() is deprecated since 8.4, provide a proper method callable to xml_set_*_handler() functions");
                B1Object previous = (B1Object) p.object;
                p.object = B1Object.retain(args[1]);
                B1Object.release(ctx, previous);
                return Boolean.TRUE;
            }
            case SET_ELEMENT: {
                Parser p = parser(ctx, fn, args[0]);
                boolean[] warned = new boolean[1];
                Object start = handler(ctx, fn, p, args, 1, warned), end = handler(ctx, fn, p, args, 2, warned);
                setHandler(ctx, p, H_START, start);
                setHandler(ctx, p, H_END, end);
                return Boolean.TRUE;
            }
            case SET_CDATA, SET_PI, SET_DEFAULT, SET_UNPARSED, SET_NOTATION, SET_EXTERNAL, SET_START_NS, SET_END_NS: {
                Parser p = parser(ctx, fn, args[0]);
                int slot = switch (fn.id) {
                    case SET_CDATA -> H_CDATA; case SET_PI -> H_PI; case SET_DEFAULT -> H_DEFAULT;
                    case SET_UNPARSED -> H_UNPARSED; case SET_NOTATION -> H_NOTATION; case SET_EXTERNAL -> H_EXTERNAL;
                    case SET_START_NS -> H_START_NS; default -> H_END_NS;
                };
                setHandler(ctx, p, slot, handler(ctx, fn, p, args, 1, new boolean[1]));
                return Boolean.TRUE;
            }
            case PARSE: {
                Parser p = parser(ctx, fn, args[0]);
                byte[] chunk = str(ctx, fn, args[1], 1);
                return (long) parse(ctx, args[0], p, chunk, bool(ctx, fn, args, 2, false));
            }
            case PARSE_INTO_STRUCT: {
                Parser p = parser(ctx, fn, args[0]);
                byte[] chunk = str(ctx, fn, args[1], 1);
                return (long) parseIntoStruct(ctx, fn, p, chunk, args);
            }
            case ERROR_CODE: return (long) parser(ctx, fn, args[0]).errorCode;
            case ERROR_STRING: return ascii(XmlErrors.message(lng(ctx, fn, args[0], 0)));
            case LINE: return (long) parser(ctx, fn, args[0]).line;
            case COLUMN: return (long) parser(ctx, fn, args[0]).column;
            case BYTE: return parser(ctx, fn, args[0]).byteIndex;
            case FREE: {
                parser(ctx, fn, args[0]);
                host(ctx).deprecated("Function xml_parser_free() is deprecated since 8.5, as it has no effect since PHP 8.0");
                return Boolean.TRUE;
            }
            case SET_OPTION: return setOption(ctx, fn, parser(ctx, fn, args[0]), args);
            case GET_OPTION: {
                Parser p = parser(ctx, fn, args[0]);
                return switch ((int) lng(ctx, fn, args[1], 1)) {
                    case OPT_CASE -> (Object) p.caseFolding;
                    case OPT_TARGET -> ascii(p.targetEncoding);
                    case OPT_SKIP_TAGSTART -> (Object) (long) p.skipTagstart;
                    case OPT_SKIP_WHITE -> (Object) p.skipWhite;
                    case OPT_HUGE -> (Object) p.huge;
                    default -> throw valueError(ctx, fn, 1, "must be a XML_OPTION_* constant");
                };
            }
            default: throw new IllegalStateException(fn.name);
        }
    }

    private static Object setOption(B1RequestContext ctx, B1Builtin fn, Parser p, Object[] args) {
        int option = (int) lng(ctx, fn, args[1], 1);
        switch (option) {
            case OPT_CASE -> p.caseFolding = bool(ctx, fn, args[2], 2);
            case OPT_SKIP_WHITE -> p.skipWhite = bool(ctx, fn, args[2], 2);
            case OPT_HUGE -> p.huge = bool(ctx, fn, args[2], 2);
            case OPT_SKIP_TAGSTART -> {
                long value = lng(ctx, fn, args[2], 2);
                if (value < 0 || value > Integer.MAX_VALUE) {
                    host(ctx).warning("xml_parser_set_option(): Argument #3 ($value) must be between 0 and 2147483647 for option XML_OPTION_SKIP_TAGSTART");
                    return Boolean.FALSE;
                }
                p.skipTagstart = (int) value;
            }
            case OPT_TARGET -> {
                String name = new String(str(ctx, fn, args[2], 2), StandardCharsets.ISO_8859_1).toUpperCase(Locale.ROOT);
                if (!name.equals("UTF-8") && !name.equals("ISO-8859-1") && !name.equals("US-ASCII"))
                    throw valueError(ctx, fn, 2, "is not a supported target encoding");
                p.targetEncoding = name;
            }
            default -> throw valueError(ctx, fn, 1, "must be a XML_OPTION_* constant");
        }
        return Boolean.TRUE;
    }

    // ------------------------------------------------------------------ handlers

    /**
     * A handler argument (callable|string|null): a callable as it is; a string that is no callable by itself names a
     * method of the object xml_set_object() set (deprecated since 8.4); anything else is refused as php-src does.
     * Returns the value to call (owned), or null for no handler.
     */
    private static Object handler(B1RequestContext ctx, B1Builtin fn, Parser p, Object[] args, int index, boolean[] warned) {
        Object value = has(args, index) ? args[index] : null;
        if (value == null) return null;
        Object checked = B1ArrayBuiltins.check(ctx, value);
        boolean text = value instanceof B1Bytes || value instanceof String;
        if (!text && !(value instanceof Long) && !(value instanceof Double) && !(value instanceof Boolean)) {
            if (checked instanceof B1Callable) return B1Object.retain(value);
            throw ctx.error("TypeError", fn.name + "(): Argument #" + (index + 1) + " ($" + fn.paramName(index)
                    + ") must be of type callable|string|null");
        }
        if (checked instanceof B1Callable) return B1Object.retain(value);
        byte[] name = str(ctx, fn, value, index);
        if (p.object != null && name.length > 0) {
            B1Array pair = B1Array.hashed(2);
            B1Bytes method = B1Bytes.of(name);
            pair.put(ctx, 0L, p.object).put(ctx, 1L, method);
            Object viaObject = B1ArrayBuiltins.check(ctx, pair);
            if (viaObject instanceof B1Callable) {
                deprecateString(ctx, fn, warned);
                return B1Object.retain(pair);
            }
        }
        deprecateString(ctx, fn, warned);
        if (name.length == 0) return null;
        if (p.object == null) throw valueError(ctx, fn, index, "an object must be set via xml_set_object() to be able to lookup method");
        throw valueError(ctx, fn, index, "method " + ctx.typeName((B1Object) p.object) + "::" + B1Bytes.of(name) + "() does not exist");
    }

    private static void deprecateString(B1RequestContext ctx, B1Builtin fn, boolean[] warned) {
        if (warned[0]) return;
        warned[0] = true;
        host(ctx).deprecated(fn.name + "(): Passing non-callable strings is deprecated since 8.4");
    }

    private static void setHandler(B1RequestContext ctx, Parser p, int slot, Object handler) {
        Object old = p.handlers[slot];
        p.handlers[slot] = handler;
        B1Object.release(ctx, old);
    }

    // ------------------------------------------------------------------ parsing

    /** The error libxml2's push parser ends a document that stops short with (it never reaches an end tag). */
    private static final int DOCUMENT_END = 5;

    private static int parse(B1RequestContext ctx, Object parserObject, Parser p, byte[] chunk, boolean last) {
        if (p.finished) return 0;
        p.data.writeBytes(chunk);
        byte[] document = p.data.toByteArray();
        XmlEventResult result = XmlEventParser.parse(document, p.sourceEncoding, p.huge, p.namespaces);
        int end = result.length();
        List<XmlEvent> events = result.events();
        int limit = events.size();
        boolean fatal = result.error() != null && result.error().level() == pl.codeloom.php.core.xml.XmlOptions.LIBXML_ERR_FATAL;
        if (!last || fatal) {
            // a start tag or text that ends where the data does may still grow or be followed by what changes it
            // (an end tag cannot), and a document that fails never delivers what it left unfinished
            limit = p.delivered;
            while (limit < events.size() && (events.get(limit).at() < end
                    || events.get(limit).kind() == XmlEvent.END && !fatal)) limit++;
        }
        Throwable pending = null;
        try {
            for (int i = p.delivered; i < limit && pending == null; i++) {
                p.delivered = i + 1;
                try {
                    position(p, document, events.get(i));
                    deliver(ctx, parserObject, p, events.get(i));
                }
                catch (RuntimeException | Error ex) { pending = ex; }
            }
        } finally {
            if (pending != null) B1Thrown.propagate(pending);
        }
        int code = result.error() == null ? 0 : result.error().code();
        boolean unfinished = result.error() != null && unfinished(code);
        boolean incomplete = unfinished || result.error() != null && result.errorAt() >= end;
        if (code != 0 && !last && incomplete) code = 0;
        if (code != 0 && unfinished) code = DOCUMENT_END;
        if (document.length == 0 && last) code = DOCUMENT_END;
        p.line = result.line();
        p.column = result.column();
        p.byteIndex = result.byteIndex();
        if (code != 0) {
            p.errorCode = code;
            p.finished = true;
            if (document.length == 0 || result.error().code() == 77) { p.column = 1; p.byteIndex = 0; if (document.length == 0) p.line = 1; }
            else if (result.error().code() == 5 || code == 68 || code == 4) p.byteIndex = 0;
            return 0;
        }
        if (last) p.finished = true;
        return 1;
    }

    /** Where the parser stands while a handler runs: at the end of the markup just read (a start tag: its '>'). */
    private static void position(Parser p, byte[] document, XmlEvent e) {
        int at = Math.min(document.length, e.kind() == XmlEvent.START ? e.at() - 1 : e.at());
        int line = 1, lastNewline = -1;
        for (int i = 0; i < at; i++) if (document[i] == '\n') { line++; lastNewline = i; }
        p.line = line;
        p.column = at - lastNewline;
        p.byteIndex = at;
    }

    /** The errors a document that stops short raises (an open tag, CDATA section, comment or PI at the end of the data). */
    private static boolean unfinished(int code) {
        return code == 77 || code == 63 || code == 45 || code == 47;
    }

    private static void deliver(B1RequestContext ctx, Object parserObject, Parser p, XmlEvent e) {
        if (p.struct != null) { p.struct.event(ctx, p, e); return; }
        switch (e.kind()) {
            case XmlEvent.START -> {
                XmlNode node = e.node();
                if (p.namespaces) {
                    for (XmlNamespace d = node.namespaceDeclarations(); d != null; d = d.next())
                        call(ctx, p, H_START_NS, parserObject, d.prefix == null ? (Object) Boolean.FALSE : bytes(p, d.prefix), bytes(p, d.uri));
                }
                if (p.handlers[H_START] != null) {
                    B1Array attributes = B1Array.hashed(4);
                    for (String[] a : attributes(p, e)) attributes.put(ctx, bytes(p, a[0]), bytes(p, a[1]));
                    call(ctx, p, H_START, parserObject, bytes(p, tagName(p, e)), attributes);
                    B1Object.release(ctx, attributes);
                } else if (p.namespaces && e.raw() != null) call(ctx, p, H_DEFAULT, parserObject, bytes(p, e.raw()));
            }
            case XmlEvent.END -> {
                if (p.handlers[H_END] != null) call(ctx, p, H_END, parserObject, bytes(p, tagName(p, e)));
                else if (p.namespaces && e.raw() != null) call(ctx, p, H_DEFAULT, parserObject, bytes(p, e.raw()));
            }
            case XmlEvent.TEXT -> {
                if (p.handlers[H_CDATA] != null) call(ctx, p, H_CDATA, parserObject, bytes(p, e.text()));
                else call(ctx, p, H_DEFAULT, parserObject, bytes(p, e.text()));
            }
            case XmlEvent.COMMENT -> call(ctx, p, H_DEFAULT, parserObject, bytes(p, "<!--" + e.text() + "-->"));
            case XmlEvent.PI -> {
                if (p.handlers[H_PI] != null) call(ctx, p, H_PI, parserObject, bytes(p, e.text()), bytes(p, e.data()));
                else call(ctx, p, H_DEFAULT, parserObject, bytes(p, e.raw()));
            }
            default -> throw new IllegalStateException();
        }
    }

    private static void call(B1RequestContext ctx, Parser p, int slot, Object parserObject, Object... arguments) {
        Object handler = p.handlers[slot];
        if (handler == null) return;
        Object[] all = new Object[arguments.length + 1];
        all[0] = parserObject;
        System.arraycopy(arguments, 0, all, 1, arguments.length);
        B1Object.release(ctx, host(ctx).callUser(handler, all));
    }

    // ------------------------------------------------------------------ names and text

    private static String fold(Parser p, String name) {
        if (!p.caseFolding) return name;
        StringBuilder sb = null;
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c >= 'a' && c <= 'z') {
                if (sb == null) sb = new StringBuilder(name);
                sb.setCharAt(i, (char) (c - 32));
            }
        }
        return sb == null ? name : sb.toString();
    }

    private static String qualified(Parser p, XmlNode node) {
        String local = node.localName();
        int colon = local.indexOf(':');
        if (node.namespaceUri() == null && colon > 0 && p.namespaces) local = local.substring(colon + 1);
        return node.namespaceUri() == null ? local : node.namespaceUri() + p.separator + local;
    }

    /** The tag name a handler is given: namespace-qualified in a namespace parser, case-folded, with the start cut. */
    private static String tagName(Parser p, XmlEvent e) {
        String name = fold(p, p.namespaces ? qualified(p, e.node()) : e.node().name());
        return p.skipTagstart >= name.length() ? (p.skipTagstart == 0 ? name : "") : name.substring(p.skipTagstart);
    }

    /** A start tag's attributes as {name, value}: as written (xmlns included) or, in a namespace parser, qualified. */
    private static List<String[]> attributes(Parser p, XmlEvent e) {
        List<String[]> out = new ArrayList<>();
        if (!p.namespaces) {
            for (String[] a : e.attributes()) out.add(new String[] {fold(p, a[0]), a[1]});
        } else {
            for (XmlNode a = e.node().firstAttribute(); a != null; a = a.nextSibling())
                out.add(new String[] {fold(p, qualified(p, a)), a.value()});
        }
        return out;
    }

    /** Text in the parser's target encoding; a character the encoding lacks becomes '?'. */
    private static B1Bytes bytes(Parser p, String text) {
        if (p.targetEncoding.equals("UTF-8")) return B1Bytes.ofUtf8(text);
        int limit = p.targetEncoding.equals("ISO-8859-1") ? 256 : 128;
        byte[] out = new byte[text.codePointCount(0, text.length())];
        int n = 0;
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            out[n++] = (byte) (cp < limit ? cp : '?');
        }
        return B1Bytes.wrap(out);
    }

    // ------------------------------------------------------------------ xml_parse_into_struct

    private static int parseIntoStruct(B1RequestContext ctx, B1Builtin fn, Parser p, byte[] document, Object[] args) {
        Struct struct = new Struct(p);
        XmlEventResult result = XmlEventParser.parse(document, p.sourceEncoding, p.huge, p.namespaces);
        Struct saved = p.struct;
        p.struct = struct;
        try {
            for (XmlEvent e : result.events()) deliver(ctx, null, p, e);
        } finally {
            p.struct = saved;
        }
        int code = result.error() == null ? 0 : result.error().code();
        if (code != 0 && result.errorAt() >= result.length() && unfinished(code)) code = DOCUMENT_END;
        if (document.length == 0) code = DOCUMENT_END;
        p.errorCode = code;
        p.finished = true;
        p.line = result.line();
        p.column = result.column();
        p.byteIndex = result.byteIndex();
        assign(ctx, args[2], struct.values(ctx));
        if (has(args, 3)) assign(ctx, args[3], struct.index(ctx));
        return code == 0 ? 1 : 0;
    }

    /** xml_parse_into_struct()'s values and index, collected as php-src's internal handlers collect them. */
    private static final class Struct {
        private record Entry(String tag, String type, int level, Map<String, String> attributes, StringBuilder value, boolean cdata) {}

        private final List<Entry> entries = new ArrayList<>();
        private final Map<String, List<Integer>> index = new LinkedHashMap<>();
        private final List<String> tags = new ArrayList<>();
        private int level;
        private boolean lastWasOpen;
        private final Parser parser;

        Struct(Parser parser) { this.parser = parser; }

        void event(B1RequestContext ctx, Parser p, XmlEvent e) {
            switch (e.kind()) {
                case XmlEvent.START -> {
                    level++;
                    String tag = tagName(p, e);
                    Map<String, String> attributes = new LinkedHashMap<>();
                    for (String[] a : attributes(p, e)) attributes.put(a[0], a[1]);
                    entries.add(new Entry(tag, "open", level, attributes, null, false));
                    index.computeIfAbsent(tag, k -> new ArrayList<>()).add(entries.size() - 1);
                    tags.add(tag);
                    lastWasOpen = true;
                }
                case XmlEvent.END -> {
                    String tag = tagName(p, e);
                    if (lastWasOpen) {
                        Entry open = entries.get(entries.size() - 1);
                        entries.set(entries.size() - 1, new Entry(open.tag, "complete", open.level, open.attributes, open.value, false));
                    } else {
                        entries.add(new Entry(tag, "close", level, null, null, false));
                        index.computeIfAbsent(tag, k -> new ArrayList<>()).add(entries.size() - 1);
                    }
                    if (!tags.isEmpty()) tags.remove(tags.size() - 1);
                    level--;
                    lastWasOpen = false;
                }
                case XmlEvent.TEXT -> {
                    String text = e.text();
                    if (p.skipWhite) {
                        boolean print = false;
                        for (int i = 0; i < text.length() && !print; i++) {
                            char c = text.charAt(i);
                            print = !(c == ' ' || c == '\n' || c == '\r' || c == '\t');
                        }
                        if (!print) return;
                    }
                    if (lastWasOpen) {
                        Entry open = entries.get(entries.size() - 1);
                        StringBuilder value = open.value == null ? new StringBuilder() : open.value;
                        value.append(text);
                        entries.set(entries.size() - 1, new Entry(open.tag, open.type, open.level, open.attributes, value, false));
                    } else {
                        Entry last = entries.isEmpty() ? null : entries.get(entries.size() - 1);
                        if (last != null && last.cdata) last.value.append(text);
                        else {
                            String tag = tags.isEmpty() ? "" : tags.get(tags.size() - 1);
                            entries.add(new Entry(tag, "cdata", level, null, new StringBuilder(text), true));
                            index.computeIfAbsent(tag, k -> new ArrayList<>()).add(entries.size() - 1);
                        }
                    }
                }
                default -> { }
            }
        }

        B1Array values(B1RequestContext ctx) {
            B1Array out = B1Array.hashed(Math.max(4, entries.size()));
            for (Entry e : entries) {
                B1Array item = B1Array.hashed(5);
                item.put(ctx, ascii("tag"), bytes(parser, e.tag));
                if (e.cdata) item.put(ctx, ascii("value"), bytes(parser, e.value.toString()));
                item.put(ctx, ascii("type"), ascii(e.type));
                item.put(ctx, ascii("level"), (long) e.level);
                if (!e.cdata && e.attributes != null && !e.attributes.isEmpty()) {
                    B1Array attributes = B1Array.hashed(e.attributes.size());
                    for (Map.Entry<String, String> a : e.attributes.entrySet())
                        attributes.put(ctx, bytes(parser, a.getKey()), bytes(parser, a.getValue()));
                    item.put(ctx, ascii("attributes"), attributes);
                }
                if (!e.cdata && e.value != null) item.put(ctx, ascii("value"), bytes(parser, e.value.toString()));
                out.append(ctx, item);
            }
            return out;
        }

        B1Array index(B1RequestContext ctx) {
            B1Array out = B1Array.hashed(Math.max(4, index.size()));
            for (Map.Entry<String, List<Integer>> e : index.entrySet()) {
                B1Array positions = B1Array.hashed(e.getValue().size());
                for (int i : e.getValue()) positions.append(ctx, (long) i);
                out.put(ctx, bytes(parser, e.getKey()), positions);
            }
            return out;
        }
    }
}
