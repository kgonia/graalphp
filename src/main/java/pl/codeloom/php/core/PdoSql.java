package pl.codeloom.php.core;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** Maps PDO parameter names to JDBC positions over raw SQL bytes, skipping literals, quoted identifiers and comments. */
public record PdoSql(byte[] jdbc, List<String> parameters) {
    public static PdoSql parse(byte[] sql, boolean mysql) {
        List<String> parameters = new ArrayList<>();
        ByteArrayOutputStream out = new ByteArrayOutputStream(sql.length);
        for (int i = 0; i < sql.length;) {
            int start = i;
            int c = sql[i++] & 0xFF;
            if (c == '\'' || c == '"' || c == 96 || (!mysql && c == '[')) {
                int end = c == '[' ? ']' : c;
                while (i < sql.length) {
                    int ch = sql[i++] & 0xFF;
                    if (mysql && ch == '\\' && i < sql.length) i++;
                    else if (ch == end) {
                        if (i == sql.length || (sql[i] & 0xFF) != end || end == ']') break;
                        i++;
                    }
                }
            } else if ((c == '-' && i < sql.length && sql[i] == '-') || (mysql && c == '#')) {
                while (i < sql.length && sql[i] != '\n' && sql[i] != '\r') i++;
            } else if (c == '/' && i < sql.length && sql[i] == '*') {
                i++;
                while (i < sql.length) {
                    if (sql[i] == '*' && i + 1 < sql.length && sql[i + 1] == '/') {
                        i += 2;
                        break;
                    }
                    i++;
                }
            } else if (c == ':' && i < sql.length && nameChar(sql[i] & 0xFF)) {
                while (i < sql.length && nameChar(sql[i] & 0xFF)) i++;
                parameters.add(new String(sql, start, i - start, StandardCharsets.US_ASCII));
                out.write('?');
                continue;
            } else if (c == '?') {
                parameters.add("");
                out.write('?');
                continue;
            }
            out.write(sql, start, i - start);
        }
        return new PdoSql(out.toByteArray(), List.copyOf(parameters));
    }

    private static boolean nameChar(int ch) {
        return ch == '_' || ch >= 'A' && ch <= 'Z' || ch >= 'a' && ch <= 'z' || ch >= '0' && ch <= '9';
    }
}
