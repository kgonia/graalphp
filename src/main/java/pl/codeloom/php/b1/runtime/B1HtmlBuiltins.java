package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.core.HtmlCore;

/**
 * ext/standard/html.c on B1 (htmlspecialchars, htmlentities, their decoders, get_html_translation_table):
 * zend_parse_parameters here, the shared core's {@link HtmlCore} (Truffle PHP's too) for the rest.
 */
final class B1HtmlBuiltins extends B1Module {
    private static final int HTMLSPECIALCHARS = 0, HTMLENTITIES = 1, HTMLSPECIALCHARS_DECODE = 2,
            HTML_ENTITY_DECODE = 3, TRANSLATION_TABLE = 4;

    static void register(B1BuiltinRegistry.Builder b) {
        B1HtmlBuiltins m = new B1HtmlBuiltins();
        b.add("htmlspecialchars", m, HTMLSPECIALCHARS);
        b.add("htmlentities", m, HTMLENTITIES);
        b.add("htmlspecialchars_decode", m, HTMLSPECIALCHARS_DECODE);
        b.add("html_entity_decode", m, HTML_ENTITY_DECODE);
        b.add("get_html_translation_table", m, TRANSLATION_TABLE);
    }

    @Override protected Object run1(B1RequestContext ctx, B1Builtin fn, Object a) {
        if (fn.id != HTMLSPECIALCHARS) return run(ctx, fn, new Object[] {a});
        // esc_html's call: the defaults, the input itself when nothing needs escaping
        byte[] s = str(ctx, fn, a, 0);
        return text(a, s, HtmlCore.escape(s, false, HtmlCore.DEFAULT_FLAGS, null, true));
    }

    @Override protected Object run(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        switch (fn.id) {
            case HTMLSPECIALCHARS, HTMLENTITIES: {
                byte[] s = str(ctx, fn, args[0], 0);
                long flags = lng(ctx, fn, args, 1, HtmlCore.DEFAULT_FLAGS);
                byte[] encoding = nullableStr(ctx, fn, args, 2);
                boolean doubleEncode = bool(ctx, fn, args, 3, true);
                return text(args[0], s, HtmlCore.escape(s, fn.id == HTMLENTITIES, flags, encoding, doubleEncode));
            }
            case HTMLSPECIALCHARS_DECODE: {
                byte[] s = str(ctx, fn, args[0], 0);
                long flags = lng(ctx, fn, args, 1, HtmlCore.DEFAULT_FLAGS);
                return text(args[0], s, HtmlCore.unescape(s, false, flags, null));
            }
            case HTML_ENTITY_DECODE: {
                byte[] s = str(ctx, fn, args[0], 0);
                long flags = lng(ctx, fn, args, 1, HtmlCore.DEFAULT_FLAGS);
                byte[] encoding = nullableStr(ctx, fn, args, 2);
                return text(args[0], s, HtmlCore.unescape(s, true, flags, encoding));
            }
            case TRANSLATION_TABLE: {
                long table = lng(ctx, fn, args, 0, 0);
                long flags = lng(ctx, fn, args, 1, HtmlCore.DEFAULT_FLAGS);
                byte[] encoding = str(ctx, fn, args, 2, null);
                return HtmlCore.translationTable(host(ctx), table, flags, encoding);
            }
            default: throw new IllegalStateException(fn.name);
        }
    }
}
