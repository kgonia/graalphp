package pl.codeloom.php.core;

import java.util.ArrayList;
import java.util.List;

/** Maps PDO parameter names to JDBC positions, skipping SQL literals, quoted identifiers and comments. */
public record PdoSql(String jdbc, List<String> parameters) {
    public static PdoSql parse(String sql, boolean mysql) {
        List<String> parameters = new ArrayList<>();
        StringBuilder out = new StringBuilder(sql.length());
        for (int i = 0; i < sql.length();) {
            int start = i;
            char c = sql.charAt(i++);
            if (c == '\'' || c == '"' || c == 96 || (!mysql && c == '[')) {
                char end = c == '[' ? ']' : c;
                while (i < sql.length()) {
                    char ch = sql.charAt(i++);
                    if (mysql && ch == '\\' && i < sql.length()) i++;
                    else if (ch == end) {
                        if (i == sql.length() || sql.charAt(i) != end || end == ']') break;
                        i++;
                    }
                }
            } else if (sql.startsWith("--", start) || (mysql && c == '#')) {
                while (i < sql.length() && sql.charAt(i) != '\n' && sql.charAt(i) != '\r') i++;
            } else if (sql.startsWith("/*", start)) {
                int end = sql.indexOf("*/", i + 1);
                i = end < 0 ? sql.length() : end + 2;
            } else if (c == ':' && i < sql.length() && nameChar(sql.charAt(i))) {
                while (i < sql.length() && nameChar(sql.charAt(i))) i++;
                parameters.add(sql.substring(start, i));
                out.append('?');
                continue;
            } else if (c == '?') {
                parameters.add("");
            }
            out.append(sql, start, i);
        }
        return new PdoSql(out.toString(), List.copyOf(parameters));
    }

    private static boolean nameChar(char ch) {
        return ch == '_' || ch >= 'A' && ch <= 'Z' || ch >= 'a' && ch <= 'z' || ch >= '0' && ch <= '9';
    }
}
