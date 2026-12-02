package pl.codeloom.php.core;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * W3-3b Slice 3, P1-10: mysqli.default_port is an OnUpdateLong directive, read as zend_ini_parse_quantity reads it
 * (never a NumberFormatException). The values are php-src's; where a port shows, PHP 8.5.13 with ext/mysqli agrees
 * (the connection error names a port past 65535 as the unsigned int mysqlnd writes: -1 is 4294967295, "3307 k" and
 * "3307kk" 3386368, "1g" 1073741824; every other one connects or is refused within 0-65535).
 */
class MysqlIniQuantityTest {
    @Test
    void defaultPortIsReadAsAnIniQuantity() {
        Map<String, Long> expected = new LinkedHashMap<>();
        expected.put("", 0L);
        expected.put("abc", 0L);
        expected.put("3307abc", 3307L);
        expected.put(" 3307 ", 3307L);
        expected.put("3307\t", 3307L);
        expected.put("+3307", 3307L);
        expected.put("0x0CEB", 3307L);
        expected.put("0o5773", 3067L);
        expected.put("0b110011101011", 3307L);
        expected.put("06353", 3307L);
        expected.put("089", 0L);
        expected.put("3k", 3072L);
        expected.put("0k", 0L);
        expected.put("1g", 1073741824L);
        expected.put("3307 k", 3386368L);
        expected.put("3307kk", 3386368L);
        expected.put("99999999999999999999", -1L);
        expected.put("-1", -1L);
        expected.put("-9223372036854775808", Long.MIN_VALUE);
        expected.put("9223372036854775808", Long.MIN_VALUE);
        expected.put("0", 0L);
        expected.put("0x", 0L);
        expected.put("0x 5", 0L);
        expected.put("0z1", 0L);
        expected.put("  -  5", 0L);
        for (Map.Entry<String, Long> entry : expected.entrySet()) {
            assertEquals(entry.getValue(), MysqlCore.iniLong(entry.getKey()), "\"" + entry.getKey() + "\"");
        }
    }
}
