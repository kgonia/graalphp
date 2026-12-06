package pl.codeloom.php.ir;

import java.util.Locale;

/** PHP symbol names fold ASCII letters only. */
public final class AsciiCase {
    private AsciiCase() {}

    /** The name with ASCII A-Z folded: the same instance when it has none (no allocation). */
    public static String lower(String s) {
        int n = s.length();
        int i = 0;
        boolean ascii = true;
        for (; i < n; i++) {
            char c = s.charAt(i);
            if (c >= 'A' && c <= 'Z') break;
            if (c >= 0x80) ascii = false;
        }
        if (i == n) return s;
        for (int j = i + 1; ascii && j < n; j++) if (s.charAt(j) >= 0x80) ascii = false;
        // an ASCII-only name: toLowerCase folds exactly A-Z there, building the folded copy in one array
        if (ascii) return s.toLowerCase(Locale.ROOT);
        char[] chars = s.toCharArray();
        for (; i < chars.length; i++) {
            if (chars[i] >= 'A' && chars[i] <= 'Z') {
                chars[i] += 'a' - 'A';
            }
        }
        return new String(chars);
    }
}
