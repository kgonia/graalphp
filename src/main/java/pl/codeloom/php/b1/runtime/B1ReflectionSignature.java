package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.core.Resources;
import pl.codeloom.php.ir.AsciiCase;
import pl.codeloom.php.ir.IrUnit;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** PHP CLI arginfo. Only declarations which B1 has registered can be looked up by Reflection. */
record B1ReflectionSignature(String name, int modifiers, int required, String result, List<IrUnit.Param> params) {
    private static final Map<String, B1ReflectionSignature> TABLE = load();

    static B1ReflectionSignature find(String name) { return TABLE.get(AsciiCase.lower(name)); }

    private static Map<String, B1ReflectionSignature> load() {
        Map<String, B1ReflectionSignature> table = new HashMap<>();
        for (String line : new String(Resources.read("reflection-arginfo.txt"), StandardCharsets.UTF_8).split("\n")) {
            String[] fields = line.split("\t", -1);
            List<IrUnit.Param> params = new ArrayList<>();
            for (int i = 4; i < fields.length; i++) {
                String[] parts = fields[i].split(" ", 3);
                String name = parts[1];
                boolean ref = name.startsWith("&");
                if (ref) name = name.substring(1);
                boolean variadic = name.startsWith("...");
                if (variadic) name = name.substring(3);
                params.add(new IrUnit.Param(name, ref, empty(parts[0]), variadic,
                        parts.length > 2 ? expression(parts[2]) : null, null));
            }
            table.put(AsciiCase.lower(fields[0]), new B1ReflectionSignature(fields[0], Integer.parseInt(fields[1]),
                    Integer.parseInt(fields[2]), fields.length > 3 ? empty(fields[3]) : null, List.copyOf(params)));
        }
        return Map.copyOf(table);
    }

    private static String empty(String text) { return text.isEmpty() ? null : text; }

    private static IrUnit.Expr expression(String encoded) {
        String value = encoded.substring(1);
        return switch (encoded.charAt(0)) {
            case 'c' -> {
                int sep = value.indexOf("::");
                yield sep < 0 ? new IrUnit.Constant(value, null)
                        : new IrUnit.ClassConstant(new IrUnit.Literal(value.substring(0, sep)), value.substring(sep + 2));
            }
            case 'a' -> new IrUnit.ArrayValue(List.of());
            case 'n' -> new IrUnit.Literal(null);
            case 't', 'f' -> new IrUnit.Literal(encoded.equals("t"));
            case 'i' -> new IrUnit.Literal(Long.parseLong(value));
            case 'd' -> new IrUnit.Literal(Double.parseDouble(value.replace("INF", "Infinity")));
            case 's' -> new IrUnit.Literal(Base64.getDecoder().decode(value));
            default -> throw new IllegalArgumentException(encoded);
        };
    }
}
