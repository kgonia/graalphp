package pl.codeloom.php.core.xml;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * W4-XML-2b: tolerant HTML 4 parser ({@link JavaHtmlParser}), HTML serializer ({@link XmlSerializer#serializeHtml}) and
 * {@link DomCore#loadHtml} / {@link DomCore#saveHtml}. Every expected byte sequence, encoding and {@code LibXMLError}
 * tuple below was produced by the PHP 8.5.13 oracle ({@code docker run php:8.5-cli}, libxml2 2.9.14).
 */
class HtmlParserTest {
    private static final XmlBackend B = XmlBackend.select("java");

    /**
     * One PHP 8.5.13 oracle run: {@code input}, {@code saveHtml}, {@code saveHtmlFormatted} and {@code saveDocElement}
     * store raw bytes 1:1 as ISO-8859-1 code units so non-UTF-8 inputs and outputs stay byte-exact.
     */
    private record Case(
            String input,
            int options,
            String encoding,
            String saveHtml,
            String saveHtmlFormatted,
            String saveDocElement,
            List<String> errors) {
    }

    private static byte[] raw(String s) {
        return s.getBytes(StandardCharsets.ISO_8859_1);
    }

    private static String latin(byte[] b) {
        return new String(b, StandardCharsets.ISO_8859_1);
    }

    private static byte[] utf8(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    private static String str(byte[] b) {
        return new String(b, StandardCharsets.UTF_8);
    }

    private static LibxmlState internal() {
        LibxmlState st = new LibxmlState();
        st.useInternalErrors(true);
        return st;
    }

    private static String err(int level, int code, int column, int line, String messageBytes) {
        return level + "," + code + "," + column + "," + line + ":" + messageBytes;
    }

    private static List<String> errorsOf(LibxmlState st) {
        List<String> out = new ArrayList<>();
        for (LibxmlError e : st.getErrors()) {
            out.add(err(e.level(), e.code(), e.column(), e.line(),
                    latin(e.message().getBytes(StandardCharsets.UTF_8))));
        }
        return out;
    }

    private static void verify(Case[] cases) {
        for (int i = 0; i < cases.length; i++) {
            Case c = cases[i];
            String label = "case #" + i + " opts=" + c.options + " in=" + c.input;
            LibxmlState st = internal();
            XmlDoc doc = DomCore.loadHtml(B, st, raw(c.input), c.options);
            assertNotNull(doc, label);
            assertTrue(doc.isHtml(), label);
            assertEquals(c.encoding, doc.encoding, label + " encoding");
            assertEquals(c.errors, errorsOf(st), label + " errors");
            assertEquals(c.saveHtml, latin(DomCore.saveHtml(B, doc, null, false)), label + " saveHTML()");
            assertEquals(c.saveHtmlFormatted, latin(DomCore.saveHtml(B, doc, null, true)), label + " saveHTML(fmt)");
            XmlNode de = doc.documentElement();
            String actDe = de == null ? "" : latin(DomCore.saveHtml(B, doc, de, false));
            assertEquals(c.saveDocElement, actDe, label + " saveHTML(documentElement)");
        }
    }
    private static final Case[] WORDPRESS_CASES = {
        new Case("<!DOCTYPE html><html lang=\"en-US\"><head><meta charset=\"UTF-8\" /><title>Hello world! &#8211; My Blog</title><link rel=\"alternate\" type=\"application/json+oembed\" href=\"https://example.com/wp-json/oembed/1.0/embed?url=https%3A%2F%2Fexample.com%2Fhello%2F\" /><link rel=\"alternate\" type=\"text/xml+oembed\" href=\"https://example.com/wp-json/oembed/1.0/embed?url=https%3A%2F%2Fexample.com%2Fhello%2F&#038;format=xml\" /></head><body class=\"post-template-default single\"><p>Hi</p></body></html>", 0, "UTF-8",
                "<!DOCTYPE html>\n<html lang=\"en-US\"><head><meta charset=\"UTF-8\"><title>Hello world! &ndash; My Blog</title><link rel=\"alternate\" type=\"application/json+oembed\" href=\"https://example.com/wp-json/oembed/1.0/embed?url=https%3A%2F%2Fexample.com%2Fhello%2F\"><link rel=\"alternate\" type=\"text/xml+oembed\" href=\"https://example.com/wp-json/oembed/1.0/embed?url=https%3A%2F%2Fexample.com%2Fhello%2F&amp;format=xml\"></head><body class=\"post-template-default single\"><p>Hi</p></body></html>\n",
                "<!DOCTYPE html>\n<html lang=\"en-US\">\n<head>\n<meta charset=\"UTF-8\">\n<title>Hello world! &ndash; My Blog</title>\n<link rel=\"alternate\" type=\"application/json+oembed\" href=\"https://example.com/wp-json/oembed/1.0/embed?url=https%3A%2F%2Fexample.com%2Fhello%2F\">\n<link rel=\"alternate\" type=\"text/xml+oembed\" href=\"https://example.com/wp-json/oembed/1.0/embed?url=https%3A%2F%2Fexample.com%2Fhello%2F&amp;format=xml\">\n</head>\n<body class=\"post-template-default single\"><p>Hi</p></body>\n</html>\n",
                "<html lang=\"en-US\"><head><meta charset=\"UTF-8\"><title>Hello world! \u00e2\u0080\u0093 My Blog</title><link rel=\"alternate\" type=\"application/json+oembed\" href=\"https://example.com/wp-json/oembed/1.0/embed?url=https%3A%2F%2Fexample.com%2Fhello%2F\"><link rel=\"alternate\" type=\"text/xml+oembed\" href=\"https://example.com/wp-json/oembed/1.0/embed?url=https%3A%2F%2Fexample.com%2Fhello%2F&amp;format=xml\"></head><body class=\"post-template-default single\"><p>Hi</p></body></html>",
                List.of()),
        new Case("<link rel=\"alternate\" type=\"application/json+oembed\" href=\"https://example.com/oembed?url=a&format=json\" title=\"Post\">", 0, null,
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><head><link rel=\"alternate\" type=\"application/json+oembed\" href=\"https://example.com/oembed?url=a&amp;format=json\" title=\"Post\"></head></html>\n",
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><head><link rel=\"alternate\" type=\"application/json+oembed\" href=\"https://example.com/oembed?url=a&amp;format=json\" title=\"Post\"></head></html>\n",
                "<html><head><link rel=\"alternate\" type=\"application/json+oembed\" href=\"https://example.com/oembed?url=a&amp;format=json\" title=\"Post\"></head></html>",
                List.of(err(2, 23, 99, 1, "htmlParseEntityRef: expecting ';'\n"))),
        new Case("<!-- wp:paragraph --><p>Gutenberg</p><!-- /wp:paragraph --><!-- wp:image {\"id\":5} --><figure class=\"wp-block-image\"><img src=\"x.jpg\" alt=\"A\"/><figcaption>Cap</figcaption></figure><!-- /wp:image -->", 0, null,
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<!-- wp:paragraph --><html><body><p>Gutenberg</p><!-- /wp:paragraph --><!-- wp:image {\"id\":5} --><figure class=\"wp-block-image\"><img src=\"x.jpg\" alt=\"A\"><figcaption>Cap</figcaption></figure><!-- /wp:image --></body></html>\n",
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<!-- wp:paragraph --><html><body>\n<p>Gutenberg</p>\n<!-- /wp:paragraph --><!-- wp:image {\"id\":5} --><figure class=\"wp-block-image\"><img src=\"x.jpg\" alt=\"A\"><figcaption>Cap</figcaption></figure><!-- /wp:image -->\n</body></html>\n",
                "<html><body><p>Gutenberg</p><!-- /wp:paragraph --><!-- wp:image {\"id\":5} --><figure class=\"wp-block-image\"><img src=\"x.jpg\" alt=\"A\"><figcaption>Cap</figcaption></figure><!-- /wp:image --></body></html>",
                List.of(err(2, 801, 116, 1, "Tag figure invalid\n"), err(2, 801, 154, 1, "Tag figcaption invalid\n"))),
        new Case("<!-- wp:columns --><div class=\"wp-block-columns\"><!-- wp:column {\"width\":\"66.66%\"} --><div class=\"wp-block-column\"><p>Left &ndash; col</p></div><!-- /wp:column --></div><!-- /wp:columns -->", 8196, null,
                "<!-- wp:columns --><div class=\"wp-block-columns\"><!-- wp:column {\"width\":\"66.66%\"} --><div class=\"wp-block-column\"><p>Left &ndash; col</p></div><!-- /wp:column --></div><!-- /wp:columns -->\n",
                "<!-- wp:columns --><div class=\"wp-block-columns\">\n<!-- wp:column {\"width\":\"66.66%\"} --><div class=\"wp-block-column\"><p>Left &ndash; col</p></div>\n<!-- /wp:column -->\n</div><!-- /wp:columns -->\n",
                "<div class=\"wp-block-columns\"><!-- wp:column {\"width\":\"66.66%\"} --><div class=\"wp-block-column\"><p>Left \u00e2\u0080\u0093 col</p></div><!-- /wp:column --></div>",
                List.of()),
        new Case("<p>Hello <strong>World</strong>, <a href=\"https://example.com/?a=1&amp;b=2\" rel=\"nofollow noopener\" target=\"_blank\">link</a><br />Line2<br>Line3</p>", 0, null,
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><p>Hello <strong>World</strong>, <a href=\"https://example.com/?a=1&amp;b=2\" rel=\"nofollow noopener\" target=\"_blank\">link</a><br>Line2<br>Line3</p></body></html>\n",
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><p>Hello <strong>World</strong>, <a href=\"https://example.com/?a=1&amp;b=2\" rel=\"nofollow noopener\" target=\"_blank\">link</a><br>Line2<br>Line3</p></body></html>\n",
                "<html><body><p>Hello <strong>World</strong>, <a href=\"https://example.com/?a=1&amp;b=2\" rel=\"nofollow noopener\" target=\"_blank\">link</a><br>Line2<br>Line3</p></body></html>",
                List.of()),
        new Case("<p><img src=\"https://example.com/wp-content/uploads/2024/01/photo 1.jpg\" alt=\"Caf\u00c3\u00a9\" width=\"300\" height=\"200\" class=\"alignnone size-medium wp-image-5\" loading=\"lazy\" decoding=\"async\" /></p>", 0, null,
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><p><img src=\"https://example.com/wp-content/uploads/2024/01/photo%201.jpg\" alt=\"Caf&Atilde;&copy;\" width=\"300\" height=\"200\" class=\"alignnone size-medium wp-image-5\" loading=\"lazy\" decoding=\"async\"></p></body></html>\n",
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><p><img src=\"https://example.com/wp-content/uploads/2024/01/photo%201.jpg\" alt=\"Caf&Atilde;&copy;\" width=\"300\" height=\"200\" class=\"alignnone size-medium wp-image-5\" loading=\"lazy\" decoding=\"async\"></p></body></html>\n",
                "<html><body><p><img src=\"https://example.com/wp-content/uploads/2024/01/photo%201.jpg\" alt=\"Caf\u00c3\u0083\u00c2\u00a9\" width=\"300\" height=\"200\" class=\"alignnone size-medium wp-image-5\" loading=\"lazy\" decoding=\"async\"></p></body></html>",
                List.of()),
        new Case("<div class=\"wp-block-embed__wrapper\"><iframe title=\"Video\" width=\"500\" height=\"281\" src=\"https://www.youtube.com/embed/x?feature=oembed\" frameborder=\"0\" allow=\"accelerometer; autoplay\" allowfullscreen></iframe></div>", 0, null,
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><div class=\"wp-block-embed__wrapper\"><iframe title=\"Video\" width=\"500\" height=\"281\" src=\"https://www.youtube.com/embed/x?feature=oembed\" frameborder=\"0\" allow=\"accelerometer; autoplay\" allowfullscreen></iframe></div></body></html>\n",
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><div class=\"wp-block-embed__wrapper\"><iframe title=\"Video\" width=\"500\" height=\"281\" src=\"https://www.youtube.com/embed/x?feature=oembed\" frameborder=\"0\" allow=\"accelerometer; autoplay\" allowfullscreen></iframe></div></body></html>\n",
                "<html><body><div class=\"wp-block-embed__wrapper\"><iframe title=\"Video\" width=\"500\" height=\"281\" src=\"https://www.youtube.com/embed/x?feature=oembed\" frameborder=\"0\" allow=\"accelerometer; autoplay\" allowfullscreen></iframe></div></body></html>",
                List.of()),
        new Case("<pre class=\"wp-block-code\"><code>function a() {\n  return 1 < 2 && 3 > 2;\n}</code></pre>", 0, null,
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><pre class=\"wp-block-code\"><code>function a() {\n  return 1 &lt; 2 &amp;&amp; 3 &gt; 2;\n}</code></pre></body></html>\n",
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><pre class=\"wp-block-code\"><code>function a() {\n  return 1 &lt; 2 &amp;&amp; 3 &gt; 2;\n}</code></pre></body></html>\n",
                "<html><body><pre class=\"wp-block-code\"><code>function a() {\n  return 1 &lt; 2 &amp;&amp; 3 &gt; 2;\n}</code></pre></body></html>",
                List.of(err(2, 68, 17, 2, "htmlParseEntityRef: no name\n"), err(2, 68, 18, 2, "htmlParseEntityRef: no name\n"))),
        new Case("<blockquote><p>Quote &ldquo;text&rdquo; &mdash; 2025</p><cite>Author</cite></blockquote>", 0, null,
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><blockquote><p>Quote &ldquo;text&rdquo; &mdash; 2025</p><cite>Author</cite></blockquote></body></html>\n",
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><blockquote>\n<p>Quote &ldquo;text&rdquo; &mdash; 2025</p>\n<cite>Author</cite>\n</blockquote></body></html>\n",
                "<html><body><blockquote><p>Quote \u00e2\u0080\u009ctext\u00e2\u0080\u009d \u00e2\u0080\u0094 2025</p><cite>Author</cite></blockquote></body></html>",
                List.of()),
        new Case("<p>[gallery ids=\"1,2,3\"] and [caption id=\"a\" width=\"300\"]<img src=\"x.jpg\" /> Cap[/caption]</p>", 0, null,
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><p>[gallery ids=\"1,2,3\"] and [caption id=\"a\" width=\"300\"]<img src=\"x.jpg\"> Cap[/caption]</p></body></html>\n",
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><p>[gallery ids=\"1,2,3\"] and [caption id=\"a\" width=\"300\"]<img src=\"x.jpg\"> Cap[/caption]</p></body></html>\n",
                "<html><body><p>[gallery ids=\"1,2,3\"] and [caption id=\"a\" width=\"300\"]<img src=\"x.jpg\"> Cap[/caption]</p></body></html>",
                List.of()),
        new Case("<form action=\"/search\" method=\"get\" role=\"search\"><label><span>Search for:</span><input type=\"search\" name=\"s\" value=\"\" placeholder=\"Search\"></label><input type=\"submit\" value=\"Search\"></form>", 0, null,
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><form action=\"/search\" method=\"get\" role=\"search\"><label><span>Search for:</span><input type=\"search\" name=\"s\" value=\"\" placeholder=\"Search\"></label><input type=\"submit\" value=\"Search\"></form></body></html>\n",
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><form action=\"/search\" method=\"get\" role=\"search\">\n<label><span>Search for:</span><input type=\"search\" name=\"s\" value=\"\" placeholder=\"Search\"></label><input type=\"submit\" value=\"Search\">\n</form></body></html>\n",
                "<html><body><form action=\"/search\" method=\"get\" role=\"search\"><label><span>Search for:</span><input type=\"search\" name=\"s\" value=\"\" placeholder=\"Search\"></label><input type=\"submit\" value=\"Search\"></form></body></html>",
                List.of()),
        new Case("<?xml encoding=\"utf-8\"?><div class=\"entry-content\"><p>Caf\u00c3\u00a9 &amp; \u00e2\u0080\u0094 100&euro;</p></div>", 8196, null,
                "<?xml encoding=\"utf-8\"?><div class=\"entry-content\"><p>Caf&eacute; &amp; &mdash; 100&euro;</p></div>\n",
                "<?xml encoding=\"utf-8\"?><div class=\"entry-content\"><p>Caf&eacute; &amp; &mdash; 100&euro;</p></div>\n",
                "<div class=\"entry-content\"><p>Caf\u00c3\u00a9 &amp; \u00e2\u0080\u0094 100\u00e2\u0082\u00ac</p></div>",
                List.of()),
    };

    private static final Case[] WOOCOMMERCE_CASES = {
        new Case("<ul class=\"products columns-4\"><li class=\"product type-product post-12 instock\"><a href=\"https://shop.example.com/product/hoodie/\" class=\"woocommerce-LoopProduct-link\"><img width=\"300\" height=\"300\" src=\"https://shop.example.com/uploads/hoodie.jpg\" alt=\"Hoodie\" loading=\"lazy\" /><h2 class=\"woocommerce-loop-product__title\">Hoodie</h2><span class=\"price\"><span class=\"woocommerce-Price-amount amount\"><bdi><span class=\"woocommerce-Price-currencySymbol\">&pound;</span>19.99</bdi></span></span></a><a href=\"?add-to-cart=12\" data-quantity=\"1\" class=\"button add_to_cart_button\" data-product_id=\"12\" aria-label=\"Add &ldquo;Hoodie&rdquo; to your basket\" rel=\"nofollow\">Add to basket</a></li></ul>", 0, null,
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><ul class=\"products columns-4\"><li class=\"product type-product post-12 instock\"><a href=\"https://shop.example.com/product/hoodie/\" class=\"woocommerce-LoopProduct-link\"><img width=\"300\" height=\"300\" src=\"https://shop.example.com/uploads/hoodie.jpg\" alt=\"Hoodie\" loading=\"lazy\"><h2 class=\"woocommerce-loop-product__title\">Hoodie</h2><span class=\"price\"><span class=\"woocommerce-Price-amount amount\"><bdi><span class=\"woocommerce-Price-currencySymbol\">&pound;</span>19.99</bdi></span></span></a><a href=\"?add-to-cart=12\" data-quantity=\"1\" class=\"button add_to_cart_button\" data-product_id=\"12\" aria-label=\"Add &ldquo;Hoodie&rdquo; to your basket\" rel=\"nofollow\">Add to basket</a></li></ul></body></html>\n",
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><ul class=\"products columns-4\"><li class=\"product type-product post-12 instock\">\n<a href=\"https://shop.example.com/product/hoodie/\" class=\"woocommerce-LoopProduct-link\"><img width=\"300\" height=\"300\" src=\"https://shop.example.com/uploads/hoodie.jpg\" alt=\"Hoodie\" loading=\"lazy\"><h2 class=\"woocommerce-loop-product__title\">Hoodie</h2>\n<span class=\"price\"><span class=\"woocommerce-Price-amount amount\"><bdi><span class=\"woocommerce-Price-currencySymbol\">&pound;</span>19.99</bdi></span></span></a><a href=\"?add-to-cart=12\" data-quantity=\"1\" class=\"button add_to_cart_button\" data-product_id=\"12\" aria-label=\"Add &ldquo;Hoodie&rdquo; to your basket\" rel=\"nofollow\">Add to basket</a>\n</li></ul></body></html>\n",
                "<html><body><ul class=\"products columns-4\"><li class=\"product type-product post-12 instock\"><a href=\"https://shop.example.com/product/hoodie/\" class=\"woocommerce-LoopProduct-link\"><img width=\"300\" height=\"300\" src=\"https://shop.example.com/uploads/hoodie.jpg\" alt=\"Hoodie\" loading=\"lazy\"><h2 class=\"woocommerce-loop-product__title\">Hoodie</h2><span class=\"price\"><span class=\"woocommerce-Price-amount amount\"><bdi><span class=\"woocommerce-Price-currencySymbol\">\u00c2\u00a3</span>19.99</bdi></span></span></a><a href=\"?add-to-cart=12\" data-quantity=\"1\" class=\"button add_to_cart_button\" data-product_id=\"12\" aria-label=\"Add \u00e2\u0080\u009cHoodie\u00e2\u0080\u009d to your basket\" rel=\"nofollow\">Add to basket</a></li></ul></body></html>",
                List.of(err(2, 801, 404, 1, "Tag bdi invalid\n"))),
        new Case("<table class=\"shop_table cart\" cellspacing=\"0\"><thead><tr><th class=\"product-remove\">&nbsp;</th><th class=\"product-name\">Product</th></tr></thead><tbody><tr class=\"cart_item\"><td class=\"product-remove\"><a href=\"/cart/?remove_item=abc\" class=\"remove\" aria-label=\"Remove\">&times;</a></td><td class=\"product-name\" data-title=\"Product\"><a href=\"/p/\">Hoodie</a></td></tr></tbody></table>", 0, null,
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><table class=\"shop_table cart\" cellspacing=\"0\"><thead><tr><th class=\"product-remove\">&nbsp;</th><th class=\"product-name\">Product</th></tr></thead><tbody><tr class=\"cart_item\"><td class=\"product-remove\"><a href=\"/cart/?remove_item=abc\" class=\"remove\" aria-label=\"Remove\">&times;</a></td><td class=\"product-name\" data-title=\"Product\"><a href=\"/p/\">Hoodie</a></td></tr></tbody></table></body></html>\n",
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><table class=\"shop_table cart\" cellspacing=\"0\">\n<thead><tr>\n<th class=\"product-remove\">&nbsp;</th>\n<th class=\"product-name\">Product</th>\n</tr></thead>\n<tbody><tr class=\"cart_item\">\n<td class=\"product-remove\"><a href=\"/cart/?remove_item=abc\" class=\"remove\" aria-label=\"Remove\">&times;</a></td>\n<td class=\"product-name\" data-title=\"Product\"><a href=\"/p/\">Hoodie</a></td>\n</tr></tbody>\n</table></body></html>\n",
                "<html><body><table class=\"shop_table cart\" cellspacing=\"0\"><thead><tr><th class=\"product-remove\">\u00c2\u00a0</th><th class=\"product-name\">Product</th></tr></thead><tbody><tr class=\"cart_item\"><td class=\"product-remove\"><a href=\"/cart/?remove_item=abc\" class=\"remove\" aria-label=\"Remove\">\u00c3\u0097</a></td><td class=\"product-name\" data-title=\"Product\"><a href=\"/p/\">Hoodie</a></td></tr></tbody></table></body></html>",
                List.of()),
        new Case("<select name=\"attribute_pa_color\" id=\"pa_color\" data-attribute_name=\"attribute_pa_color\"><option value=\"\">Choose an option</option><option value=\"blue\" selected=\"selected\">Blue</option><option value=\"red\" disabled=\"disabled\">Red</option></select>", 0, null,
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><select name=\"attribute_pa_color\" id=\"pa_color\" data-attribute_name=\"attribute_pa_color\"><option value=\"\">Choose an option</option><option value=\"blue\" selected>Blue</option><option value=\"red\" disabled>Red</option></select></body></html>\n",
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><select name=\"attribute_pa_color\" id=\"pa_color\" data-attribute_name=\"attribute_pa_color\"><option value=\"\">Choose an option</option>\n<option value=\"blue\" selected>Blue</option>\n<option value=\"red\" disabled>Red</option></select></body></html>\n",
                "<html><body><select name=\"attribute_pa_color\" id=\"pa_color\" data-attribute_name=\"attribute_pa_color\"><option value=\"\">Choose an option</option><option value=\"blue\" selected>Blue</option><option value=\"red\" disabled>Red</option></select></body></html>",
                List.of()),
        new Case("<form class=\"cart\" action=\"https://shop.example.com/product/hoodie/\" method=\"post\" enctype='multipart/form-data'><div class=\"quantity\"><label for=\"quantity_1\">Qty</label><input type=\"number\" id=\"quantity_1\" name=\"quantity\" value=\"1\" size=\"4\" min=\"1\" max=\"\" step=\"1\" autocomplete=\"off\" /></div><button type=\"submit\" name=\"add-to-cart\" value=\"12\" class=\"single_add_to_cart_button button alt\">Add to basket</button></form>", 0, null,
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><form class=\"cart\" action=\"https://shop.example.com/product/hoodie/\" method=\"post\" enctype=\"multipart/form-data\"><div class=\"quantity\"><label for=\"quantity_1\">Qty</label><input type=\"number\" id=\"quantity_1\" name=\"quantity\" value=\"1\" size=\"4\" min=\"1\" max=\"\" step=\"1\" autocomplete=\"off\"></div><button type=\"submit\" name=\"add-to-cart\" value=\"12\" class=\"single_add_to_cart_button button alt\">Add to basket</button></form></body></html>\n",
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><form class=\"cart\" action=\"https://shop.example.com/product/hoodie/\" method=\"post\" enctype=\"multipart/form-data\">\n<div class=\"quantity\">\n<label for=\"quantity_1\">Qty</label><input type=\"number\" id=\"quantity_1\" name=\"quantity\" value=\"1\" size=\"4\" min=\"1\" max=\"\" step=\"1\" autocomplete=\"off\">\n</div>\n<button type=\"submit\" name=\"add-to-cart\" value=\"12\" class=\"single_add_to_cart_button button alt\">Add to basket</button>\n</form></body></html>\n",
                "<html><body><form class=\"cart\" action=\"https://shop.example.com/product/hoodie/\" method=\"post\" enctype=\"multipart/form-data\"><div class=\"quantity\"><label for=\"quantity_1\">Qty</label><input type=\"number\" id=\"quantity_1\" name=\"quantity\" value=\"1\" size=\"4\" min=\"1\" max=\"\" step=\"1\" autocomplete=\"off\"></div><button type=\"submit\" name=\"add-to-cart\" value=\"12\" class=\"single_add_to_cart_button button alt\">Add to basket</button></form></body></html>",
                List.of()),
        new Case("<div class=\"woocommerce-notices-wrapper\"><ul class=\"woocommerce-error\" role=\"alert\"><li data-id=\"billing_email\"><strong>Billing Email</strong> is required.</li></ul></div>", 8196, null,
                "<div class=\"woocommerce-notices-wrapper\"><ul class=\"woocommerce-error\" role=\"alert\"><li data-id=\"billing_email\"><strong>Billing Email</strong> is required.</li></ul></div>\n",
                "<div class=\"woocommerce-notices-wrapper\"><ul class=\"woocommerce-error\" role=\"alert\"><li data-id=\"billing_email\">\n<strong>Billing Email</strong> is required.</li></ul></div>\n",
                "<div class=\"woocommerce-notices-wrapper\"><ul class=\"woocommerce-error\" role=\"alert\"><li data-id=\"billing_email\"><strong>Billing Email</strong> is required.</li></ul></div>",
                List.of()),
        new Case("<dl class=\"variation\"><dt class=\"variation-Color\">Color:<dd class=\"variation-Color\"><p>Blue<dt class=\"variation-Size\">Size:<dd class=\"variation-Size\"><p>Large</dl>", 0, null,
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><dl class=\"variation\"><dt class=\"variation-Color\">Color:</dt><dd class=\"variation-Color\"><p>Blue</p></dd><dt class=\"variation-Size\">Size:</dt><dd class=\"variation-Size\"><p>Large</p></dd></dl></body></html>\n",
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><dl class=\"variation\">\n<dt class=\"variation-Color\">Color:</dt>\n<dd class=\"variation-Color\"><p>Blue</p></dd>\n<dt class=\"variation-Size\">Size:</dt>\n<dd class=\"variation-Size\"><p>Large</p></dd>\n</dl></body></html>\n",
                "<html><body><dl class=\"variation\"><dt class=\"variation-Color\">Color:</dt><dd class=\"variation-Color\"><p>Blue</p></dd><dt class=\"variation-Size\">Size:</dt><dd class=\"variation-Size\"><p>Large</p></dd></dl></body></html>",
                List.of()),
        new Case("<script type=\"application/ld+json\">{\"@context\":\"https://schema.org/\",\"@type\":\"Product\",\"name\":\"Hoodie\",\"offers\":{\"price\":\"19.99\"}}</script>", 0, null,
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><head><script type=\"application/ld+json\">{\"@context\":\"https://schema.org/\",\"@type\":\"Product\",\"name\":\"Hoodie\",\"offers\":{\"price\":\"19.99\"}}</script></head></html>\n",
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><head><script type=\"application/ld+json\">{\"@context\":\"https://schema.org/\",\"@type\":\"Product\",\"name\":\"Hoodie\",\"offers\":{\"price\":\"19.99\"}}</script></head></html>\n",
                "<html><head><script type=\"application/ld+json\">{\"@context\":\"https://schema.org/\",\"@type\":\"Product\",\"name\":\"Hoodie\",\"offers\":{\"price\":\"19.99\"}}</script></head></html>",
                List.of()),
        new Case("<script>var wc_params = {\"ajax_url\":\"\\/wp-admin\\/admin-ajax.php\"}; if (a < b && c > d) { document.write(\"<p>x<\\/p>\"); }</script><style type=\"text/css\">.a > .b { color: red; } /* </b> */</style>", 0, null,
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><head><script>var wc_params = {\"ajax_url\":\"\\/wp-admin\\/admin-ajax.php\"}; if (a < b && c > d) { document.write(\"<p>x<\\/p>\"); }</script><style type=\"text/css\">.a > .b { color: red; } /*  */</style></head></html>\n",
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><head>\n<script>var wc_params = {\"ajax_url\":\"\\/wp-admin\\/admin-ajax.php\"}; if (a < b && c > d) { document.write(\"<p>x<\\/p>\"); }</script><style type=\"text/css\">.a > .b { color: red; } /*  */</style>\n</head></html>\n",
                "<html><head><script>var wc_params = {\"ajax_url\":\"\\/wp-admin\\/admin-ajax.php\"}; if (a < b && c > d) { document.write(\"<p>x<\\/p>\"); }</script><style type=\"text/css\">.a > .b { color: red; } /*  */</style></head></html>",
                List.of(err(2, 76, 183, 1, "Unexpected end tag : b\n"))),
        new Case("<div data-wp-interactive=\"woocommerce/product-button\" data-wp-context='{\"productId\":99,\"label\":\"Buy &amp; Save\"}'><button disabled>Out of stock</button></div>", 0, null,
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><div data-wp-interactive=\"woocommerce/product-button\" data-wp-context='{\"productId\":99,\"label\":\"Buy &amp; Save\"}'><button disabled>Out of stock</button></div></body></html>\n",
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><div data-wp-interactive=\"woocommerce/product-button\" data-wp-context='{\"productId\":99,\"label\":\"Buy &amp; Save\"}'><button disabled>Out of stock</button></div></body></html>\n",
                "<html><body><div data-wp-interactive=\"woocommerce/product-button\" data-wp-context='{\"productId\":99,\"label\":\"Buy &amp; Save\"}'><button disabled>Out of stock</button></div></body></html>",
                List.of()),
        new Case("<textarea name=\"order_comments\" rows=\"2\" readonly=\"readonly\">Leave at door\nCode &lt;123&gt;</textarea>", 0, null,
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><textarea name=\"order_comments\" rows=\"2\" readonly>Leave at door\nCode &lt;123&gt;</textarea></body></html>\n",
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><textarea name=\"order_comments\" rows=\"2\" readonly>Leave at door\nCode &lt;123&gt;</textarea></body></html>\n",
                "<html><body><textarea name=\"order_comments\" rows=\"2\" readonly>Leave at door\nCode &lt;123&gt;</textarea></body></html>",
                List.of()),
        new Case("<nav class=\"woocommerce-breadcrumb\"><a href=\"/\">Home</a>&nbsp;/&nbsp;<a href=\"/shop/\">Shop</a>&nbsp;/&nbsp;Hoodie</nav>", 0, null,
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><nav class=\"woocommerce-breadcrumb\"><a href=\"/\">Home</a>&nbsp;/&nbsp;<a href=\"/shop/\">Shop</a>&nbsp;/&nbsp;Hoodie</nav></body></html>\n",
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><nav class=\"woocommerce-breadcrumb\"><a href=\"/\">Home</a>&nbsp;/&nbsp;<a href=\"/shop/\">Shop</a>&nbsp;/&nbsp;Hoodie</nav></body></html>\n",
                "<html><body><nav class=\"woocommerce-breadcrumb\"><a href=\"/\">Home</a>\u00c2\u00a0/\u00c2\u00a0<a href=\"/shop/\">Shop</a>\u00c2\u00a0/\u00c2\u00a0Hoodie</nav></body></html>",
                List.of(err(2, 801, 36, 1, "Tag nav invalid\n"))),
        new Case("<table class=\"wc-shipping\"><tr><th>Shipping<td><ul id=\"sm\"><li><input type=\"radio\" id=\"sm1\" checked><label for=\"sm1\">$5.00</label><li><input type=\"radio\" id=\"sm2\"><label for=\"sm2\">Free</label></ul></table>", 0, null,
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><table class=\"wc-shipping\"><tr><th>Shipping</th><td><ul id=\"sm\"><li><input type=\"radio\" id=\"sm1\" checked><label for=\"sm1\">$5.00</label></li><li><input type=\"radio\" id=\"sm2\"><label for=\"sm2\">Free</label></li></ul></td></tr></table></body></html>\n",
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><table class=\"wc-shipping\"><tr>\n<th>Shipping</th>\n<td><ul id=\"sm\">\n<li>\n<input type=\"radio\" id=\"sm1\" checked><label for=\"sm1\">$5.00</label>\n</li>\n<li>\n<input type=\"radio\" id=\"sm2\"><label for=\"sm2\">Free</label>\n</li>\n</ul></td>\n</tr></table></body></html>\n",
                "<html><body><table class=\"wc-shipping\"><tr><th>Shipping</th><td><ul id=\"sm\"><li><input type=\"radio\" id=\"sm1\" checked><label for=\"sm1\">$5.00</label></li><li><input type=\"radio\" id=\"sm2\"><label for=\"sm2\">Free</label></li></ul></td></tr></table></body></html>",
                List.of()),
    };

    private static final Case[] CHARSET_CASES = {
        new Case("<?xml encoding=\"utf-8\"?><p>\u00c3\u00a9 &amp; \u00e2\u0080\u0094 \u00f0\u009f\u0098\u0080</p>", 0, null,
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<?xml encoding=\"utf-8\"?><html><body><p>&eacute; &amp; &mdash; &#128512;</p></body></html>\n",
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<?xml encoding=\"utf-8\"?><html><body><p>&eacute; &amp; &mdash; &#128512;</p></body></html>\n",
                "<html><body><p>\u00c3\u00a9 &amp; \u00e2\u0080\u0094 \u00f0\u009f\u0098\u0080</p></body></html>",
                List.of()),
        new Case("<?xml encoding=\"utf-8\"?><p>\u00c3\u00a9\u00ffa</p>", 0, null,
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<?xml encoding=\"utf-8\"?><html><body><p>&eacute;&yuml;a</p></body></html>\n",
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<?xml encoding=\"utf-8\"?><html><body><p>&eacute;&yuml;a</p></body></html>\n",
                "<html><body><p>\u00c3\u00a9\u00c3\u00bfa</p></body></html>",
                List.of(err(2, 81, 29, 1, "Input is not proper UTF-8, indicate encoding !\n"), err(2, 81, 30, 1, "Input is not proper UTF-8, indicate encoding !\n"))),
        new Case("\u00ef\u00bb\u00bf<p>\u00c3\u00a9</p>", 0, null,
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><p>&eacute;</p></body></html>\n",
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><p>&eacute;</p></body></html>\n",
                "<html><body><p>\u00c3\u00a9</p></body></html>",
                List.of()),
        new Case("\u00ff\u00fe<\u0000p\u0000>\u0000x\u0000<\u0000/\u0000p\u0000>\u0000", 0, null,
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><p>x</p></body></html>\n",
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><p>x</p></body></html>\n",
                "<html><body><p>x</p></body></html>",
                List.of()),
        new Case("\u00fe\u00ff\u0000<\u0000p\u0000>\u0000x\u0000<\u0000/\u0000p\u0000>", 0, null,
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><p>x</p></body></html>\n",
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><p>x</p></body></html>\n",
                "<html><body><p>x</p></body></html>",
                List.of()),
        new Case("<meta charset=\"utf-8\"><p>\u00c3\u00a9</p>", 0, "utf-8",
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><head><meta charset=\"utf-8\"></head><body><p>&eacute;</p></body></html>\n",
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html>\n<head><meta charset=\"utf-8\"></head>\n<body><p>&eacute;</p></body>\n</html>\n",
                "<html><head><meta charset=\"utf-8\"></head><body><p>\u00c3\u00a9</p></body></html>",
                List.of()),
        new Case("<meta http-equiv=\"Content-Type\" content=\"text/html; charset=UTF-8\"><p>\u00c3\u00a9\u00e2\u0082\u00ac</p>", 0, "UTF-8",
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><head><meta http-equiv=\"Content-Type\" content=\"text/html; charset=UTF-8\"></head><body><p>\u00c3\u00a9\u00e2\u0082\u00ac</p></body></html>\n",
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html>\n<head><meta http-equiv=\"Content-Type\" content=\"text/html; charset=UTF-8\"></head>\n<body><p>\u00c3\u00a9\u00e2\u0082\u00ac</p></body>\n</html>\n",
                "<html><head><meta http-equiv=\"Content-Type\" content=\"text/html; charset=UTF-8\"></head><body><p>\u00c3\u00a9\u00e2\u0082\u00ac</p></body></html>",
                List.of()),
        new Case("<meta http-equiv=\"Content-Type\" content=\"text/html; charset=ISO-8859-1\"><p>Caf\u00e9 &#128512;</p>", 0, "ISO-8859-1",
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><head><meta http-equiv=\"Content-Type\" content=\"text/html; charset=ISO-8859-1\"></head><body><p>Caf\u00e9 &#128512;</p></body></html>\n",
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html>\n<head><meta http-equiv=\"Content-Type\" content=\"text/html; charset=ISO-8859-1\"></head>\n<body><p>Caf\u00e9 &#128512;</p></body>\n</html>\n",
                "<html><head><meta http-equiv=\"Content-Type\" content=\"text/html; charset=ISO-8859-1\"></head><body><p>Caf\u00c3\u00a9 \u00f0\u009f\u0098\u0080</p></body></html>",
                List.of()),
        new Case("<meta http-equiv=\"Content-Type\" content=\"text/html; charset=windows-1252\"><p>\u008019 \u0093q\u0094</p>", 0, "windows-1252",
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><head><meta http-equiv=\"Content-Type\" content=\"text/html; charset=windows-1252\"></head><body><p>\u008019 \u0093q\u0094</p></body></html>\n",
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html>\n<head><meta http-equiv=\"Content-Type\" content=\"text/html; charset=windows-1252\"></head>\n<body><p>\u008019 \u0093q\u0094</p></body>\n</html>\n",
                "<html><head><meta http-equiv=\"Content-Type\" content=\"text/html; charset=windows-1252\"></head><body><p>\u00e2\u0082\u00ac19 \u00e2\u0080\u009cq\u00e2\u0080\u009d</p></body></html>",
                List.of()),
        new Case("<meta charset=\"iso-8859-2\"><p>\u00b1\u00e6\u00ea</p>", 0, "iso-8859-2",
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><head><meta charset=\"iso-8859-2\"></head><body><p>&#261;&#263;&#281;</p></body></html>\n",
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html>\n<head><meta charset=\"iso-8859-2\"></head>\n<body><p>&#261;&#263;&#281;</p></body>\n</html>\n",
                "<html><head><meta charset=\"iso-8859-2\"></head><body><p>\u00c4\u0085\u00c4\u0087\u00c4\u0099</p></body></html>",
                List.of()),
        new Case("<meta charset=\"bogus-enc\"><p>\u00c3\u00a9</p>", 0, "bogus-enc",
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><head><meta charset=\"bogus-enc\"></head><body><p>&Atilde;&copy;</p></body></html>\n",
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html>\n<head><meta charset=\"bogus-enc\"></head>\n<body><p>&Atilde;&copy;</p></body>\n</html>\n",
                "<html><head><meta charset=\"bogus-enc\"></head><body><p>\u00c3\u0083\u00c2\u00a9</p></body></html>",
                List.of(err(2, 32, 26, 1, "htmlCheckEncoding: unknown encoding bogus-enc\n"))),
        new Case("<meta charset=\"utf-16\"><p>x</p>", 0, "utf-16",
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><head><meta charset=\"utf-16\"></head><body><p>x</p></body></html>\n",
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html>\n<head><meta charset=\"utf-16\"></head>\n<body><p>x</p></body>\n</html>\n",
                "<html><head><meta charset=\"utf-16\"></head><body><p>x</p></body></html>",
                List.of(err(2, 81, 23, 1, "htmlCheckEncoding: wrong encoding meta\n"))),
        new Case("<html><head><title>\u00c3\u00a9</title><meta http-equiv=\"Content-Type\" content=\"text/html; charset=utf-8\"></head><body></body></html>", 0, "utf-8",
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><head><title>\u00c3\u00a9</title><meta http-equiv=\"Content-Type\" content=\"text/html; charset=utf-8\"></head><body></body></html>\n",
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html>\n<head>\n<title>\u00c3\u00a9</title>\n<meta http-equiv=\"Content-Type\" content=\"text/html; charset=utf-8\">\n</head>\n<body></body>\n</html>\n",
                "<html><head><title>\u00c3\u00a9</title><meta http-equiv=\"Content-Type\" content=\"text/html; charset=utf-8\"></head><body></body></html>",
                List.of()),
        new Case("<p>\u00c3\u00a9</p>", 0, null,
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><p>&Atilde;&copy;</p></body></html>\n",
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><p>&Atilde;&copy;</p></body></html>\n",
                "<html><body><p>\u00c3\u0083\u00c2\u00a9</p></body></html>",
                List.of()),
        new Case("<p>\u00e9</p>", 0, null,
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><p>&eacute;</p></body></html>\n",
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><p>&eacute;</p></body></html>\n",
                "<html><body><p>\u00c3\u00a9</p></body></html>",
                List.of()),
        new Case("<meta charset=\"iso-8859-1\"><p>\u00e9</p>", 2097152, null,
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><head><meta charset=\"iso-8859-1\"></head><body><p>&eacute;</p></body></html>\n",
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html>\n<head><meta charset=\"iso-8859-1\"></head>\n<body><p>&eacute;</p></body>\n</html>\n",
                "<html><head><meta charset=\"iso-8859-1\"></head><body><p>\u00c3\u00a9</p></body></html>",
                List.of()),
    };

    private static final Case[] NESTING_CASES = {
        new Case("<b><i>x</b></i>", 0, null,
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><b><i>x</i></b></body></html>\n",
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><b><i>x</i></b></body></html>\n",
                "<html><body><b><i>x</i></b></body></html>",
                List.of(err(2, 76, 12, 1, "Opening and ending tag mismatch: b and i\n"), err(2, 76, 16, 1, "Unexpected end tag : i\n"))),
        new Case("<p><div>x</div></p>", 0, null,
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><p></p><div>x</div></body></html>\n",
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body>\n<p></p>\n<div>x</div>\n</body></html>\n",
                "<html><body><p></p><div>x</div></body></html>",
                List.of(err(2, 76, 20, 1, "Unexpected end tag : p\n"))),
        new Case("<table><tr><td>a<td>b<tr><td>c</table>", 0, null,
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><table><tr><td>a</td><td>b</td></tr><tr><td>c</td></tr></table></body></html>\n",
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><table>\n<tr>\n<td>a</td>\n<td>b</td>\n</tr>\n<tr><td>c</td></tr>\n</table></body></html>\n",
                "<html><body><table><tr><td>a</td><td>b</td></tr><tr><td>c</td></tr></table></body></html>",
                List.of()),
        new Case("<ul><li>a<li>b</ul>", 0, null,
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><ul><li>a</li><li>b</li></ul></body></html>\n",
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><ul>\n<li>a</li>\n<li>b</li>\n</ul></body></html>\n",
                "<html><body><ul><li>a</li><li>b</li></ul></body></html>",
                List.of()),
        new Case("</div>stray</p></span>text", 0, null,
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><p>stray</p>text</body></html>\n",
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body>\n<p>stray</p>text</body></html>\n",
                "<html><body><p>stray</p>text</body></html>",
                List.of(err(2, 76, 7, 1, "Unexpected end tag : div\n"), err(2, 76, 23, 1, "Unexpected end tag : span\n"))),
        new Case("<a href=\"1\">one<a href=\"2\">two</a></a>", 0, null,
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><a href=\"1\">one</a><a href=\"2\">two</a></body></html>\n",
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body>\n<a href=\"1\">one</a><a href=\"2\">two</a>\n</body></html>\n",
                "<html><body><a href=\"1\">one</a><a href=\"2\">two</a></body></html>",
                List.of(err(2, 76, 39, 1, "Unexpected end tag : a\n"))),
        new Case("<form><form><input></form></form>", 0, null,
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><form></form><form><input></form></body></html>\n",
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body>\n<form></form>\n<form><input></form>\n</body></html>\n",
                "<html><body><form></form><form><input></form></body></html>",
                List.of(err(2, 76, 34, 1, "Unexpected end tag : form\n"))),
        new Case("<select><option>a<option>b<optgroup label=g><option>c</select>", 0, null,
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><select><option>a</option><option>b</option><optgroup label=\"g\"><option>c</option></optgroup></select></body></html>\n",
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><select><option>a</option>\n<option>b</option>\n<optgroup label=\"g\"><option>c</option></optgroup></select></body></html>\n",
                "<html><body><select><option>a</option><option>b</option><optgroup label=\"g\"><option>c</option></optgroup></select></body></html>",
                List.of()),
        new Case("<div><p><b><i><u>deep</p>after</div>", 0, null,
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><div><p><b><i><u>deep</u></i></b></p>after</div></body></html>\n",
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><div>\n<p><b><i><u>deep</u></i></b></p>after</div></body></html>\n",
                "<html><body><div><p><b><i><u>deep</u></i></b></p>after</div></body></html>",
                List.of(err(2, 76, 26, 1, "Opening and ending tag mismatch: p and u\n"), err(2, 76, 26, 1, "Opening and ending tag mismatch: p and i\n"), err(2, 76, 26, 1, "Opening and ending tag mismatch: p and b\n"))),
        new Case("<div></span></div></p>", 0, null,
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><div></div></body></html>\n",
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><div></div></body></html>\n",
                "<html><body><div></div></body></html>",
                List.of(err(2, 76, 13, 1, "Unexpected end tag : span\n"), err(2, 76, 23, 1, "Unexpected end tag : p\n"))),
        new Case("<head><title>T</title><p>body starts</p>", 0, null,
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><head><title>T</title></head><body><p>body starts</p></body></html>\n",
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html>\n<head><title>T</title></head>\n<body><p>body starts</p></body>\n</html>\n",
                "<html><head><title>T</title></head><body><p>body starts</p></body></html>",
                List.of()),
        new Case("<html><body><p>a</body></html>trailing<p>more</p>", 0, null,
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><p>a</p></body><html><p>trailing</p><p>more</p></html></html>\n",
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html>\n<body><p>a</p></body>\n<html>\n<p>trailing</p>\n<p>more</p>\n</html>\n</html>\n",
                "<html><body><p>a</p></body><html><p>trailing</p><p>more</p></html></html>",
                List.of()),
        new Case("<body><body><p>b</p></body></body>", 0, null,
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><p>b</p></body></html>\n",
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><p>b</p></body></html>\n",
                "<html><body><p>b</p></body></html>",
                List.of(err(2, 800, 12, 1, "htmlParseStartTag: misplaced <body> tag\n"))),
        new Case("text <b>bold</b> more", 0, null,
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><p>text <b>bold</b> more</p></body></html>\n",
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><p>text <b>bold</b> more</p></body></html>\n",
                "<html><body><p>text <b>bold</b> more</p></body></html>",
                List.of()),
        new Case("<br/><hr/><img src=a /><p/>after<div/>after2", 0, null,
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><br><hr><img src=\"a\"><p></p>after<div></div>after2</body></html>\n",
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body>\n<br><hr>\n<img src=\"a\"><p></p>after<div></div>after2</body></html>\n",
                "<html><body><br><hr><img src=\"a\"><p></p>after<div></div>after2</body></html>",
                List.of()),
        new Case("<p></br></p>", 0, null,
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><p></p></body></html>\n",
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><p></p></body></html>\n",
                "<html><body><p></p></body></html>",
                List.of(err(2, 76, 9, 1, "Unexpected end tag : br\n"))),
        new Case("<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.01//EN\"><html><body> <p>x</p> </body></html>", 0, null,
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.01//EN\">\n<html><body> <p>x</p> </body></html>\n",
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.01//EN\">\n<html><body> <p>x</p> </body></html>\n",
                "<html><body> <p>x</p> </body></html>",
                List.of()),
        new Case("<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.01 Transitional//EN\"><html><body> <p>x</p> </body></html>", 0, null,
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.01 Transitional//EN\">\n<html><body> <p>x</p> </body></html>\n",
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.01 Transitional//EN\">\n<html><body> <p>x</p> </body></html>\n",
                "<html><body> <p>x</p> </body></html>",
                List.of()),
    };

    private static final Case[] ENTITY_AND_ERROR_CASES = {
        new Case("<p>&nbsp;&copy;&reg;&euro;&pound;&yen;&ldquo;&rdquo;&lsquo;&rsquo;&ndash;&mdash;&hellip;&trade;&apos;&frac12;&times;&divide;&alpha;&Omega;&hearts;</p>", 0, null,
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><p>&nbsp;&copy;&reg;&euro;&pound;&yen;&ldquo;&rdquo;&lsquo;&rsquo;&ndash;&mdash;&hellip;&trade;'&frac12;&times;&divide;&alpha;&Omega;&hearts;</p></body></html>\n",
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><p>&nbsp;&copy;&reg;&euro;&pound;&yen;&ldquo;&rdquo;&lsquo;&rsquo;&ndash;&mdash;&hellip;&trade;'&frac12;&times;&divide;&alpha;&Omega;&hearts;</p></body></html>\n",
                "<html><body><p>\u00c2\u00a0\u00c2\u00a9\u00c2\u00ae\u00e2\u0082\u00ac\u00c2\u00a3\u00c2\u00a5\u00e2\u0080\u009c\u00e2\u0080\u009d\u00e2\u0080\u0098\u00e2\u0080\u0099\u00e2\u0080\u0093\u00e2\u0080\u0094\u00e2\u0080\u00a6\u00e2\u0084\u00a2'\u00c2\u00bd\u00c3\u0097\u00c3\u00b7\u00ce\u00b1\u00ce\u00a9\u00e2\u0099\u00a5</p></body></html>",
                List.of()),
        new Case("<p>&AMP;&Amp;&LT;&GT;&QUOT;&nbsp&nbsp;</p>", 0, null,
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><p>&amp;AMP;&amp;Amp;&amp;LT;&amp;GT;&amp;QUOT;&amp;nbsp&nbsp;</p></body></html>\n",
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><p>&amp;AMP;&amp;Amp;&amp;LT;&amp;GT;&amp;QUOT;&amp;nbsp&nbsp;</p></body></html>\n",
                "<html><body><p>&amp;AMP;&amp;Amp;&amp;LT;&amp;GT;&amp;QUOT;&amp;nbsp\u00c2\u00a0</p></body></html>",
                List.of(err(2, 23, 33, 1, "htmlParseEntityRef: expecting ';'\n"))),
        new Case("<p>&</p><p>&;</p><p>&#</p><p>&#x</p><p>&#xZ;</p><p>&#65;&#x41;&#97&#x61</p>", 0, null,
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><p>&amp;</p><p>&amp;;</p><p></p><p></p><p>Z;</p><p>AAaa</p></body></html>\n",
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body>\n<p>&amp;</p>\n<p>&amp;;</p>\n<p></p>\n<p></p>\n<p>Z;</p>\n<p>AAaa</p>\n</body></html>\n",
                "<html><body><p>&amp;</p><p>&amp;;</p><p></p><p></p><p>Z;</p><p>AAaa</p></body></html>",
                List.of(err(2, 68, 5, 1, "htmlParseEntityRef: no name\n"), err(2, 68, 13, 1, "htmlParseEntityRef: no name\n"), err(2, 7, 23, 1, "htmlParseCharRef: missing semicolon\n"), err(2, 9, 23, 1, "htmlParseCharRef: invalid xmlChar value 0\n"), err(2, 6, 33, 1, "htmlParseCharRef: missing semicolon\n"), err(2, 9, 33, 1, "htmlParseCharRef: invalid xmlChar value 0\n"), err(2, 6, 43, 1, "htmlParseCharRef: missing semicolon\n"), err(2, 9, 43, 1, "htmlParseCharRef: invalid xmlChar value 0\n"), err(2, 7, 67, 1, "htmlParseCharRef: missing semicolon\n"), err(2, 6, 72, 1, "htmlParseCharRef: missing semicolon\n"))),
        new Case("<p>&#0;&#55296;&#1114111;&#1114112;</p>", 0, null,
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><p>&#1114111;</p></body></html>\n",
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><p>&#1114111;</p></body></html>\n",
                "<html><body><p>\u00f4\u008f\u00bf\u00bf</p></body></html>",
                List.of(err(2, 9, 8, 1, "htmlParseCharRef: invalid xmlChar value 0\n"), err(2, 9, 16, 1, "htmlParseCharRef: invalid xmlChar value 55296\n"), err(2, 9, 36, 1, "htmlParseCharRef: value too large\n"))),
        new Case("<a href=\"http://example.com/a b/?x=1&y=2&copy=3&amp;z=\u00c3\u00bc\">u</a>", 0, null,
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><a href=\"http://example.com/a%20b/?x=1&amp;y=2&amp;copy=3&amp;z=%C3%83%C2%BC\">u</a></body></html>\n",
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><a href=\"http://example.com/a%20b/?x=1&amp;y=2&amp;copy=3&amp;z=%C3%83%C2%BC\">u</a></body></html>\n",
                "<html><body><a href=\"http://example.com/a%20b/?x=1&amp;y=2&amp;copy=3&amp;z=%C3%83%C2%BC\">u</a></body></html>",
                List.of(err(2, 23, 39, 1, "htmlParseEntityRef: expecting ';'\n"), err(2, 23, 46, 1, "htmlParseEntityRef: expecting ';'\n"))),
        new Case("<a href=\"   leading.html  \">ws</a><a name=\"top id\" id=\"top id\">anchor</a><div name=\"a b\">dn</div>", 0, null,
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><a href=\"leading.html%20%20\">ws</a><a name=\"top%20id\" id=\"top id\">anchor</a><div name=\"a b\">dn</div></body></html>\n",
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body>\n<a href=\"leading.html%20%20\">ws</a><a name=\"top%20id\" id=\"top id\">anchor</a><div name=\"a b\">dn</div>\n</body></html>\n",
                "<html><body><a href=\"leading.html%20%20\">ws</a><a name=\"top%20id\" id=\"top id\">anchor</a><div name=\"a b\">dn</div></body></html>",
                List.of(err(2, 513, 63, 1, "ID top id already defined\n"))),
        new Case("<div id=\"dup\"><span id=\"dup\">x</span></div><a name=\"dup\">y</a><a name=\"only\">1</a><a name=\"only\">2</a>", 0, null,
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><div id=\"dup\"><span id=\"dup\">x</span></div><a name=\"dup\">y</a><a name=\"only\">1</a><a name=\"only\">2</a></body></html>\n",
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body>\n<div id=\"dup\"><span id=\"dup\">x</span></div>\n<a name=\"dup\">y</a><a name=\"only\">1</a><a name=\"only\">2</a>\n</body></html>\n",
                "<html><body><div id=\"dup\"><span id=\"dup\">x</span></div><a name=\"dup\">y</a><a name=\"only\">1</a><a name=\"only\">2</a></body></html>",
                List.of(err(2, 513, 29, 1, "ID dup already defined\n"), err(2, 513, 57, 1, "ID dup already defined\n"), err(2, 513, 97, 1, "ID only already defined\n"))),
        new Case("<p xml:id=\"ok_1\">a</p><p xml:id=\"ok_1\">b</p><p xml:id=\"bad:id\">c</p><p xml:id>d</p><p xml:id=\" sp \">e</p>", 0, null,
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><p xml:id=\"ok_1\">a</p><p xml:id=\"ok_1\">b</p><p xml:id=\"bad:id\">c</p><p xml:id>d</p><p xml:id=\" sp \">e</p></body></html>\n",
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body>\n<p xml:id=\"ok_1\">a</p>\n<p xml:id=\"ok_1\">b</p>\n<p xml:id=\"bad:id\">c</p>\n<p xml:id>d</p>\n<p xml:id=\" sp \">e</p>\n</body></html>\n",
                "<html><body><p xml:id=\"ok_1\">a</p><p xml:id=\"ok_1\">b</p><p xml:id=\"bad:id\">c</p><p xml:id>d</p><p xml:id=\" sp \">e</p></body></html>",
                List.of(err(2, 513, 39, 1, "ID ok_1 already defined\n"), err(2, 539, 63, 1, "xml:id : attribute value bad:id is not an NCName\n"), err(2, 539, 78, 1, "xml:id : attribute value (null) is not an NCName\n"))),
        new Case("<p a=1 a=2 A=3 class=unq data-q='he said \"hi\"'>dup</p>", 0, null,
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><p a=\"1\" class=\"unq\" data-q='he said \"hi\"'>dup</p></body></html>\n",
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><p a=\"1\" class=\"unq\" data-q='he said \"hi\"'>dup</p></body></html>\n",
                "<html><body><p a=\"1\" class=\"unq\" data-q='he said \"hi\"'>dup</p></body></html>",
                List.of(err(2, 42, 11, 1, "Attribute a redefined\n"), err(2, 42, 15, 1, "Attribute a redefined\n"))),
        new Case("<p title=\"a<!-- ssi -->b\" data-x=\"&{foo};\">ssi</p>", 0, null,
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><p title=\"a<!-- ssi -->b\" data-x=\"&{foo};\">ssi</p></body></html>\n",
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><p title=\"a<!-- ssi -->b\" data-x=\"&{foo};\">ssi</p></body></html>\n",
                "<html><body><p title=\"a<!-- ssi -->b\" data-x=\"&{foo};\">ssi</p></body></html>",
                List.of(err(2, 68, 36, 1, "htmlParseEntityRef: no name\n"))),
        new Case("<!-->x<!--->y<!-- a --!><p>z</p><!-- unterm", 0, null,
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<!-->x<!---><html><body><p>y<!-- a --></p><p>z</p></body></html>\n",
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<!-->x<!---><html><body>\n<p>y<!-- a --></p>\n<p>z</p>\n</body></html>\n",
                "<html><body><p>y<!-- a --></p><p>z</p></body></html>",
                List.of(err(2, 45, 24, 1, "Comment incorrectly closed by '--!>'"), err(2, 45, 44, 1, "Comment not terminated \n<!-- unte\n"))),
        new Case("<?php echo \"hi\"; ?><p>x</p><!DOCTYPE>y<!DOCTYPE html SYSTEM \"about:legacy-compat\">", 0, null,
                "<!DOCTYPE >\n<?php echo \"hi\"; ?><html><body><p>x</p>y</body></html>\n",
                "<!DOCTYPE >\n<?php echo \"hi\"; ?><html><body>\n<p>x</p>y</body></html>\n",
                "<html><body><p>x</p>y</body></html>",
                List.of(err(2, 800, 28, 1, "Misplaced DOCTYPE declaration\n"), err(2, 68, 37, 1, "htmlParseDocTypeDecl : no DOCTYPE name !\n"), err(2, 800, 39, 1, "Misplaced DOCTYPE declaration\n"))),
        new Case("<svg:rect x:y=\"1\"/><a:1>x</a:1>", 0, null,
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><rect x:y=\"1\"></rect><1></1></body></html>\n",
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body>\n<rect x:y=\"1\"></rect><1></1>\n</body></html>\n",
                "<html><body><rect x:y=\"1\"></rect><1></1></body></html>",
                List.of(err(2, 801, 18, 1, "Tag svg:rect invalid\n"), err(3, 202, 24, 1, "Name a:1 is not XML Namespace compliant\n"), err(2, 801, 24, 1, "Tag a:1 invalid\n"))),
        new Case("<script>a</b>c</script>", 1, null,
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><head><script>a</b>c</script></head></html>\n",
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><head><script>a</b>c</script></head></html>\n",
                "<html><head><script>a</b>c</script></head></html>",
                List.of(err(2, 76, 10, 1, "Element script embeds close tag\n"))),
    };

    private static final Case[] OPTION_CASES = {
        new Case("<p>a</p><p>b</p>", 8196, null,
                "<p>a<p>b</p></p>\n",
                "<p>a<p>b</p></p>\n",
                "<p>a<p>b</p></p>",
                List.of()),
        new Case("text <b>x</b>", 8192, null,
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<p>text <b>x</b></p>\n",
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<p>text <b>x</b></p>\n",
                "<p>text <b>x</b></p>",
                List.of()),
        new Case("<div>\n <p>a</p>\n <p>b</p>\n</div>\n", 256, null,
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><div>\n <p>a</p>\n <p>b</p>\n</div></body></html>\n",
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><div>\n <p>a</p>\n <p>b</p>\n</div></body></html>\n",
                "<html><body><div>\n <p>a</p>\n <p>b</p>\n</div></body></html>",
                List.of()),
        new Case("   ", 0, null,
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n\n",
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n\n",
                "",
                List.of(err(2, 4, 4, 1, "Document is empty\n"))),
        new Case("<div><p>a</p><p>b</p></div><ul><li>1</li><li>2</li></ul>", 0, null,
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body><div><p>a</p><p>b</p></div><ul><li>1</li><li>2</li></ul></body></html>\n",
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n<html><body>\n<div>\n<p>a</p>\n<p>b</p>\n</div>\n<ul>\n<li>1</li>\n<li>2</li>\n</ul>\n</body></html>\n",
                "<html><body><div><p>a</p><p>b</p></div><ul><li>1</li><li>2</li></ul></body></html>",
                List.of()),
    };

    @Test
    void wordPressOembedGutenbergAndKsesFragmentsMatchPhp8513() {
        assertTrue(WORDPRESS_CASES.length >= 12);
        verify(WORDPRESS_CASES);
    }

    @Test
    void wooCommerceTemplatesFormsAndNoticesMatchPhp8513() {
        assertTrue(WOOCOMMERCE_CASES.length >= 12);
        verify(WOOCOMMERCE_CASES);
    }

    @Test
    void charsetSniffingBomsAndNonUtf8InputsMatchPhp8513() {
        assertTrue(CHARSET_CASES.length >= 16);
        verify(CHARSET_CASES);
    }

    @Test
    void brokenNestingAutoCloseAndImpliedElementsMatchPhp8513() {
        assertTrue(NESTING_CASES.length >= 18);
        verify(NESTING_CASES);
    }

    @Test
    void htmlEntitiesUriEscapingAndDiagnosticsMatchPhp8513() {
        assertTrue(ENTITY_AND_ERROR_CASES.length >= 14);
        verify(ENTITY_AND_ERROR_CASES);
    }

    @Test
    void parseOptionsAndFormatOutputMatchPhp8513() {
        assertTrue(OPTION_CASES.length >= 5);
        int total = WORDPRESS_CASES.length + WOOCOMMERCE_CASES.length + CHARSET_CASES.length
                + NESTING_CASES.length + ENTITY_AND_ERROR_CASES.length + OPTION_CASES.length;
        assertTrue(total >= 75, "oracle corpus size: " + total);
        verify(OPTION_CASES);
    }

    @Test
    void xpathOverHtmlDocumentsMatchesPhp8513() {
        String html = "<!DOCTYPE html><html><head>"
                + "<link rel=\"alternate\" type=\"application/json+oembed\" href=\"https://example.com/wp-json/oembed/1.0/embed?url=x\" />"
                + "</head><body>"
                + "<a name=\"top\">Top</a><div id=\"top\">Dup</div><div name=\"notid\">No</div>"
                + "<span id=\"price\" class=\"woocommerce-Price-amount\">&pound;19.99</span>"
                + "<svg:rect x:y=\"42\"/>"
                + "</body></html>";
        LibxmlState st = internal();
        XmlDoc doc = DomCore.loadHtml(B, st, utf8(html), 0);
        XmlXPath xp = DomCore.createXPath(doc, true);
        assertEquals(new XmlXPath.StringResult("https://example.com/wp-json/oembed/1.0/embed?url=x"),
                DomCore.xpathEvaluate(xp, internal(),
                        utf8("string(//link[@rel='alternate' and @type='application/json+oembed']/@href)"), null, true));
        assertEquals(new XmlXPath.StringResult("a"),
                DomCore.xpathEvaluate(xp, internal(), utf8("name(id('top'))"), null, true));
        assertEquals(new XmlXPath.StringResult("Top"),
                DomCore.xpathEvaluate(xp, internal(), utf8("string(id('top'))"), null, true));
        assertEquals(new XmlXPath.NumberResult(0),
                DomCore.xpathEvaluate(xp, internal(), utf8("count(id('notid'))"), null, true));
        assertEquals(new XmlXPath.StringResult("\u00a319.99"),
                DomCore.xpathEvaluate(xp, internal(), utf8("string(id('price'))"), null, true));
        assertEquals(new XmlXPath.StringResult("42"),
                DomCore.xpathEvaluate(xp, internal(), utf8("string(//rect/@*[local-name()='x:y'])"), null, true));
    }

    @Test
    void nodeDumpsFragmentsXmlDocumentsAndErrorModesMatchPhp8513() {
        // saveHTML() (ASCII + HTML entities) vs saveHTML($doc) (raw UTF-8 node dump)
        XmlDoc d = DomCore.loadHtml(B, internal(), raw("<p>\u00c3\u00a9</p>"), 0);
        assertEquals("<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n"
                + "<html><body><p>&Atilde;&copy;</p></body></html>\n", latin(DomCore.saveHtml(B, d, null, false)));
        assertEquals("<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\" \"http://www.w3.org/TR/REC-html40/loose.dtd\">\n"
                + "<html><body><p>\u00c3\u0083\u00c2\u00a9</p></body></html>\n", latin(DomCore.saveHtml(B, d, d, false)));

        // Node dumps on doctype, text, attribute and fragment
        XmlDoc nDoc = DomCore.loadHtml(B, internal(), raw("<!DOCTYPE html><p id=\"k\">hello &amp; \u00c3\u00a9</p>"), 0);
        assertEquals("", str(DomCore.saveHtml(B, nDoc, nDoc.doctype(), false)));
        XmlNode p = DomCore.getElementsByTagName(nDoc, utf8("p")).get(0);
        assertEquals("hello &amp; \u00c3\u00a9", str(DomCore.saveHtml(B, nDoc, p.firstChild(), false)));
        assertEquals(" id=\"k\"", str(DomCore.saveHtml(B, nDoc, DomCore.getAttributeNode(p, utf8("id")), false)));

        XmlNode frag = DomCore.createDocumentFragment(nDoc);
        XmlNode d1 = DomCore.createElement(nDoc, utf8("div"), null);
        DomCore.appendChild(d1, DomCore.createElement(nDoc, utf8("p"), utf8("a")));
        DomCore.appendChild(d1, DomCore.createElement(nDoc, utf8("p"), utf8("b")));
        XmlNode d2 = DomCore.createElement(nDoc, utf8("div"), null);
        DomCore.appendChild(d2, DomCore.createElement(nDoc, utf8("p"), utf8("c")));
        DomCore.appendChild(d2, DomCore.createElement(nDoc, utf8("p"), utf8("d")));
        DomCore.appendChild(frag, d1);
        DomCore.appendChild(frag, d2);
        assertEquals("<div>\n<p>a</p>\n<p>b</p>\n</div><div>\n<p>c</p>\n<p>d</p>\n</div>",
                str(DomCore.saveHtml(B, nDoc, frag, true)));

        // Nameless DOCTYPE nodeName and XML serialization
        XmlDoc nameless = DomCore.loadHtml(B, internal(), utf8("<!DOCTYPE>x"), 0);
        assertEquals("", str(DomCore.nodeName(nameless.doctype())));
        assertEquals("<!DOCTYPE >", str(DomCore.saveXml(B, nameless, nameless.doctype(), 0, false)));

        // saveHTML() on an XML DOMDocument
        XmlDoc xmlDoc = DomCore.loadXml(B, internal(),
                utf8("<div class=\"a\"><p>x &amp; \u00e9</p><br/><script>if(a&lt;b){}</script></div>"), 0);
        assertEquals("<div class=\"a\"><p>x &amp; &#xE9;</p><br><script>if(a<b){}</script></div>\n",
                str(DomCore.saveHtml(B, xmlDoc, null, false)));
        assertEquals("<div class=\"a\"><p>x &amp; &#xE9;</p><br><script>if(a<b){}</script></div>",
                str(DomCore.saveHtml(B, xmlDoc, xmlDoc.documentElement(), false)));

        // ValueError on empty source, WRONG_DOCUMENT_ERR on foreign node
        IllegalArgumentException empty = assertThrows(IllegalArgumentException.class,
                () -> DomCore.loadHtml(B, internal(), new byte[0], 0));
        assertEquals("Argument #1 ($source) must not be empty", empty.getMessage());
        DomException wrongDoc = assertThrows(DomException.class,
                () -> DomCore.saveHtml(B, nDoc, xmlDoc.documentElement(), false));
        assertEquals(DomException.WRONG_DOCUMENT_ERR, wrongDoc.code);

        // LIBXML_NOERROR suppresses PHP warnings when internal errors are off, while URI propagates to diagnostics
        LibxmlState warnOff = new LibxmlState();
        B.parseHtml(utf8("<foo>x</foo>"), XmlOptions.LIBXML_NOERROR, warnOff, "/tmp/page.html");
        assertEquals(List.of(), warnOff.drainWarnings());
        LibxmlState warnOn = new LibxmlState();
        XmlDoc withUri = B.parseHtml(utf8("<foo>x</foo>"), 0, warnOn, "/tmp/page.html");
        assertEquals("/tmp/page.html", withUri.uri);
        List<LibxmlError> warnings = warnOn.drainWarnings();
        assertEquals(1, warnings.size());
        assertEquals("Tag foo invalid in /tmp/page.html, line: 1", warnings.get(0).warningText());
        assertNull(DomCore.loadHtml(B, internal(), utf8("<p>x</p>"), 0).uri);
    }

    @Test
    void everyPrefixAndMutationOfHtmlSamplesTerminatesCleanly() {
        List<String> samples = List.of(
                "<?xml encoding=\"utf-8\"?><!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.01//EN\" \"s\">"
                        + "<!-- c --><?pi d?><html><head><meta http-equiv=\"Content-Type\" content=\"text/html; charset=UTF-8\">"
                        + "<script>if(a<b&&c>d){x=\"</scr\"+\"ipt>\";}</script><style>p{color:red}</style></head>"
                        + "<body><div id=\"x\" xml:id=\"x\"><p a=1 b='2' checked>Caf\u00e9 &copy; &notent &#65; &#x41;</p>"
                        + "<table><tr><td>1<td>2</table><a href=\"a b?x=1&y=2\" name=\"x\">u</a></div></body></html>",
                "</div><p><b><i>unclosed<!-- --!><!DOCTYPE><svg:rect x:y=1/><a:1>z</a:1>");
        for (String sample : samples) {
            byte[] all = utf8(sample);
            for (int opts : new int[] {0, XmlOptions.LIBXML_HTML_NOIMPLIED | XmlOptions.LIBXML_HTML_NODEFDTD,
                    XmlOptions.LIBXML_RECOVER | XmlOptions.LIBXML_NOBLANKS}) {
                for (int n = 1; n <= all.length; n++) {
                    XmlDoc doc = DomCore.loadHtml(B, internal(), Arrays.copyOf(all, n), opts);
                    DomCore.saveHtml(B, doc, null, false);
                    DomCore.saveHtml(B, doc, null, true);
                }
                Random rng = new Random(2026);
                String alphabet = "<>&;\"'/!?=-:x \n\u0000\u00c3\u00ff";
                for (int k = 0; k < 400; k++) {
                    byte[] m = all.clone();
                    m[rng.nextInt(m.length)] = (byte) alphabet.charAt(rng.nextInt(alphabet.length()));
                    XmlDoc doc = DomCore.loadHtml(B, internal(), m, opts);
                    DomCore.saveHtml(B, doc, null, false);
                }
            }
        }
    }
}
