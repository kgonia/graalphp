package pl.codeloom.php.core;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;

/**
 * The reference php-cli's predefined constants as get_defined_constants() lists them (defined-constants.txt, made by
 * tools/defined-constants.php): in the engine's order (EG(zend_constants)), each with its extension's name (the
 * categorize key) and the reference build's value, for the extensions B1 loads.
 */
public final class DefinedConstants {
    private DefinedConstants() {
    }

    /** The value of STDIN, STDOUT and STDERR (resources the engine opens). */
    public static final Object RESOURCE = new Object();

    /**
     * A predefined constant: the extension that registered it (its module name, as categorize prints it), its name,
     * and the reference build's value (Long, Double, String of ISO-8859-1 chars, Boolean, null, or {@link #RESOURCE}).
     */
    public record Entry(String category, String name, Object value) {
    }

    private static final class Holder {
        static final List<Entry> ENTRIES = load();
    }

    /** Every predefined constant, in the engine's order. */
    public static List<Entry> entries() {
        return Holder.ENTRIES;
    }

    private static List<Entry> load() {
        String text = new String(Resources.read("defined-constants.txt"), StandardCharsets.ISO_8859_1);
        List<Entry> entries = new ArrayList<>();
        for (String line : text.split("\n")) {
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            String[] f = line.split("\t", -1);
            entries.add(new Entry(f[0], f[1], value(f[2], f[3])));
        }
        return List.copyOf(entries);
    }

    private static Object value(String type, String text) {
        return switch (type) {
            case "i" -> Long.parseLong(text);
            case "d" -> Double.longBitsToDouble(HexFormat.fromHexDigitsToLong(text));
            case "s" -> text.equals("-") ? "" : new String(Base64.getDecoder().decode(text), StandardCharsets.ISO_8859_1);
            case "b" -> text.equals("1");
            case "n" -> null;
            case "r" -> RESOURCE;
            default -> throw new IllegalStateException("defined-constants.txt: type " + type);
        };
    }
}
