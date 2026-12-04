package pl.codeloom.php.core.xml;

import java.nio.charset.StandardCharsets;

/** The byte[] (PHP string) / String (graph) boundary: libxml2 keeps UTF-8 internally, so PHP strings are UTF-8 here. */
public final class XmlStrings {
    private XmlStrings() {
    }

    /**
     * A PHP string as graph text. TODO(XML-2): invalid UTF-8 from scripts (libxml2 stores the raw bytes and complains
     * on output) currently becomes U+FFFD.
     */
    public static String str(byte[] b) {
        return b == null ? null : new String(b, StandardCharsets.UTF_8);
    }

    /** Graph text as a PHP string (null stays null). */
    public static byte[] bytes(String s) {
        return s == null ? null : s.getBytes(StandardCharsets.UTF_8);
    }

    /** Whether s is an XML Name (DOM's INVALID_CHARACTER_ERR check for createElement / setAttribute names). */
    public static boolean isName(String s) {
        if (s == null || s.isEmpty() || !JavaXmlParser.isNameStart(s.charAt(0))) {
            return false;
        }
        for (int i = 1; i < s.length(); i++) {
            if (!JavaXmlParser.isNameChar(s.charAt(i))) {
                return false;
            }
        }
        return true;
    }
}
