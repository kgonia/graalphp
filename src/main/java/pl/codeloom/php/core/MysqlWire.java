package pl.codeloom.php.core;

import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * The MySQL client/server protocol as mysqlnd speaks it above the transport: the command packets mysqli sends
 * (COM_QUERY, COM_STMT_PREPARE/EXECUTE/CLOSE/RESET, COM_INIT_DB, COM_PING, COM_SET_OPTION) and the server packets
 * it parses (OK, ERR, EOF, column definitions, text and binary rows), with mysqlnd's conversions of row values
 * (ext/mysqlnd/mysqlnd_wireprotocol.c, mysqlnd_ps_codec.c). The transport ({@link Transport}: the socket,
 * authentication, packet framing) is {@code MysqlDriver}'s, the only class that knows the MariaDB driver.
 */
public final class MysqlWire {
    private MysqlWire() {
    }

    // ------------------------------------------------------------------ commands and flags

    static final int COM_INIT_DB = 0x02;
    static final int COM_QUERY = 0x03;
    static final int COM_PING = 0x0E;
    static final int COM_STMT_PREPARE = 0x16;
    static final int COM_STMT_EXECUTE = 0x17;
    static final int COM_STMT_SEND_LONG_DATA = 0x18;
    static final int COM_STMT_CLOSE = 0x19;
    static final int COM_STMT_RESET = 0x1A;
    static final int COM_SET_OPTION = 0x1B;

    /** SERVER_STATUS_* bits mysqli looks at. */
    static final int SERVER_STATUS_IN_TRANS = 1;
    static final int SERVER_STATUS_AUTOCOMMIT = 2;
    static final int SERVER_MORE_RESULTS_EXISTS = 8;
    static final int SERVER_QUERY_NO_GOOD_INDEX_USED = 16;
    static final int SERVER_QUERY_NO_INDEX_USED = 32;
    static final int SERVER_STATUS_NO_BACKSLASH_ESCAPES = 512;

    /** Column flags. */
    static final int UNSIGNED_FLAG = 32;
    static final int ZEROFILL_FLAG = 64;

    /** MYSQL_TYPE_* codes. */
    static final int TYPE_DECIMAL = 0, TYPE_TINY = 1, TYPE_SHORT = 2, TYPE_LONG = 3, TYPE_FLOAT = 4, TYPE_DOUBLE = 5,
            TYPE_NULL = 6, TYPE_TIMESTAMP = 7, TYPE_LONGLONG = 8, TYPE_INT24 = 9, TYPE_DATE = 10, TYPE_TIME = 11,
            TYPE_DATETIME = 12, TYPE_YEAR = 13, TYPE_NEWDATE = 14, TYPE_BIT = 16, TYPE_VAR_STRING = 253,
            TYPE_LONG_BLOB = 251;

    // ------------------------------------------------------------------ the transport

    /** How a command's response is read. */
    enum Reply {
        /** OK, ERR or a result set, then the next one while SERVER_MORE_RESULTS_EXISTS (COM_QUERY, COM_STMT_EXECUTE). */
        RESULTS,
        /** One OK, ERR or EOF packet (COM_PING, COM_INIT_DB, COM_SET_OPTION, COM_STMT_RESET). */
        SINGLE,
        /** COM_STMT_PREPARE's OK with its parameter and column definitions, or ERR. */
        PREPARE,
        /** Nothing (COM_STMT_CLOSE, COM_STMT_SEND_LONG_DATA). */
        NONE
    }

    /** The connection lost: mysqlnd's CR_SERVER_GONE_ERROR. */
    static final class Gone extends Exception {
        Gone(Throwable cause) {
            super(cause);
        }
    }

    /**
     * An open connection to a server (MysqlDriver): sends a command packet and returns the server's packets, grouped
     * per reply (a result set's column count, definitions, rows and terminator; EOF packets between them dropped).
     */
    interface Transport extends AutoCloseable {
        List<byte[][]> command(byte[] payload, Reply reply) throws Gone;

        /** Whether result sets end with an OK packet (CLIENT_DEPRECATE_EOF) rather than an EOF packet. */
        boolean eofDeprecated();

        /** The server's version string, as its handshake gave it. */
        String serverVersion();

        long threadId();

        /** The server status of the last packet that carried one. */
        int serverStatus();

        /** Sends COM_QUIT and closes the socket. */
        @Override
        void close();
    }

    /** Everything a connection is opened with (mysqli_real_connect's arguments and mysqli_options()). */
    record Connect(String host, int port, String socket, byte[] user, byte[] password, byte[] database, long flags,
                   int connectTimeout, int readTimeout) {
    }

    /** A failed connection attempt: mysqlnd's error (and, for a DNS failure, the stream layer's warning too). */
    static final class ConnectFailure extends Exception {
        final int errno;
        final String sqlState;
        final String warning;

        ConnectFailure(int errno, String sqlState, String message, String warning) {
            super(message, null, false, false);
            this.errno = errno;
            this.sqlState = sqlState;
            this.warning = warning;
        }
    }

    // ------------------------------------------------------------------ server packets

    /** An OK packet (or a result set's terminating OK/EOF): the upsert status mysqli reports. */
    record Ok(long affectedRows, long insertId, int status, int warnings, byte[] info) {
    }

    /** An ERR packet. */
    record Err(int errno, String sqlState, String message) {
    }

    /** A column definition (MYSQLND_FIELD); the names are the bytes the server sent. */
    record Field(byte[] db, byte[] table, byte[] orgTable, byte[] name, byte[] orgName, int charsetnr, long length,
                 int type, int flags, int decimals) {
    }

    /**
     * A result set: its fields, the EOF after them (warnings, status), its rows' raw packets and how it ended (the
     * terminating EOF as an Ok, or an Err mid-way).
     */
    record ResultSet(Field[] fields, Ok head, byte[][] rows, Object end) {
    }

    /** COM_STMT_PREPARE's response. */
    record Prepared(long id, int params, Field[] fields, int warnings) {
    }

    /**
     * One reply's packets as a server message: Ok, Err or ResultSet (the column count, the definitions, the EOF
     * after them, the rows, the terminating EOF or ERR).
     */
    static Object reply(byte[][] packets, boolean eofDeprecated) {
        byte[] first = packets[0];
        int header = first[0] & 0xFF;
        if (header == 0x00) {
            return ok(first);
        }
        if (header == 0xFF) {
            return err(first);
        }
        int count = (int) new Reader(first, 0).lenenc();
        Field[] fields = new Field[count];
        for (int i = 0; i < count; i++) {
            fields[i] = field(packets[1 + i]);
        }
        // with CLIENT_DEPRECATE_EOF there is no EOF after the definitions (MysqlDriver doesn't negotiate it)
        Ok head = eofDeprecated ? new Ok(0, 0, 0, 0, new byte[0]) : terminator(packets[1 + count], false);
        int rowsStart = eofDeprecated ? 1 + count : 2 + count;
        int rowsEnd = packets.length - 1;
        byte[] last = packets[rowsEnd];
        Object end = (last[0] & 0xFF) == 0xFF ? err(last) : terminator(last, eofDeprecated);
        byte[][] rows = new byte[rowsEnd - rowsStart][];
        System.arraycopy(packets, rowsStart, rows, 0, rows.length);
        return new ResultSet(fields, head, rows, end);
    }

    /** A single-packet reply (COM_PING, COM_INIT_DB, ...): Ok or Err. */
    static Object single(byte[] packet, boolean eofDeprecated) {
        int header = packet[0] & 0xFF;
        if (header == 0xFF) {
            return err(packet);
        }
        return header == 0xFE ? terminator(packet, eofDeprecated) : ok(packet);
    }

    /** COM_STMT_PREPARE's response: Prepared or Err. */
    static Object prepared(byte[][] packets) {
        byte[] first = packets[0];
        if ((first[0] & 0xFF) == 0xFF) {
            return err(first);
        }
        Reader in = new Reader(first, 1);
        long id = in.int4();
        int columns = in.int2();
        int params = in.int2();
        in.skip(1);
        int warnings = first.length >= 12 ? in.int2() : 0;
        Field[] fields = new Field[columns];
        for (int i = 0; i < columns; i++) {
            fields[i] = field(packets[1 + params + i]);
        }
        return new Prepared(id, params, fields, warnings);
    }

    /** An OK packet: affected rows, insert id, status, warnings, and the info string (rest of the packet). */
    static Ok ok(byte[] packet) {
        Reader in = new Reader(packet, 1);
        long affected = in.lenenc();
        long insertId = in.lenenc();
        int status = in.int2();
        int warnings = in.int2();
        // php_mysqlnd_ok_read: the message is a length-encoded string (cut to what the packet holds)
        byte[] info = new byte[0];
        if (in.position < packet.length) {
            long length = in.lenenc();
            if (length > 0) {
                int n = (int) Math.min(length, packet.length - in.position);
                info = java.util.Arrays.copyOfRange(packet, in.position, in.position + n);
            }
        }
        return new Ok(affected, insertId, status, warnings, info);
    }

    /** A result set's end: an EOF packet (warnings, status) or, with CLIENT_DEPRECATE_EOF, an OK with a 0xFE header. */
    static Ok terminator(byte[] packet, boolean eofDeprecated) {
        if (eofDeprecated) {
            return ok(packet);
        }
        Reader in = new Reader(packet, 1);
        int warnings = in.int2();
        int status = in.int2();
        return new Ok(0, 0, status, warnings, new byte[0]);
    }

    /** An ERR packet: the code, the SQLSTATE after '#' (HY000 without one) and the message. */
    static Err err(byte[] packet) {
        Reader in = new Reader(packet, 1);
        int errno = in.int2();
        String sqlState = "HY000";
        if (in.position < packet.length && packet[in.position] == '#') {
            sqlState = new String(packet, in.position + 1, 5, StandardCharsets.ISO_8859_1);
            in.skip(6);
        }
        return new Err(errno, sqlState, new String(in.rest(), StandardCharsets.UTF_8));
    }

    /** A protocol-41 column definition. */
    static Field field(byte[] packet) {
        Reader in = new Reader(packet, 0);
        in.string(); // catalog: always "def"
        byte[] db = in.string();
        byte[] table = in.string();
        byte[] orgTable = in.string();
        byte[] name = in.string();
        byte[] orgName = in.string();
        in.lenenc(); // length of the fixed fields
        int charsetnr = in.int2();
        long length = in.int4();
        int type = in.byte1();
        int flags = in.int2();
        int decimals = in.byte1();
        // php_mysqlnd_rset_field_read adds NUM_FLAG (32768) as libmysql does: the server doesn't send it
        if (type <= 9 && (type != 7 || length == 14 || length == 8) || type == 13) {
            flags |= 32768;
        }
        return new Field(db, table, orgTable, name, orgName, charsetnr, length, type, flags, decimals);
    }

    /** Reads a packet's little-endian integers and length-encoded values. */
    static final class Reader {
        final byte[] data;
        int position;

        Reader(byte[] data, int position) {
            this.data = data;
            this.position = position;
        }

        int byte1() {
            return data[position++] & 0xFF;
        }

        int int2() {
            int v = (data[position] & 0xFF) | (data[position + 1] & 0xFF) << 8;
            position += 2;
            return v;
        }

        int int3() {
            int v = (data[position] & 0xFF) | (data[position + 1] & 0xFF) << 8 | (data[position + 2] & 0xFF) << 16;
            position += 3;
            return v;
        }

        long int4() {
            long v = (data[position] & 0xFFL) | (data[position + 1] & 0xFFL) << 8 | (data[position + 2] & 0xFFL) << 16
                    | (data[position + 3] & 0xFFL) << 24;
            position += 4;
            return v;
        }

        long int8() {
            long v = 0;
            for (int i = 7; i >= 0; i--) {
                v = v << 8 | (data[position + i] & 0xFFL);
            }
            position += 8;
            return v;
        }

        /** A length-encoded integer; -1 for 0xFB (a NULL column in a text row). */
        long lenenc() {
            int first = byte1();
            return switch (first) {
                case 0xFB -> -1;
                case 0xFC -> int2();
                case 0xFD -> int3();
                case 0xFE -> int8();
                default -> first;
            };
        }

        byte[] string() {
            int length = (int) lenenc();
            byte[] s = java.util.Arrays.copyOfRange(data, position, position + length);
            position += length;
            return s;
        }

        byte[] rest() {
            byte[] s = java.util.Arrays.copyOfRange(data, position, data.length);
            position = data.length;
            return s;
        }

        void skip(int n) {
            position += n;
        }
    }

    // ------------------------------------------------------------------ row values

    /**
     * A text-protocol row's values (php_mysqlnd_rowp_read_text_protocol): null, or the column's bytes; a BIT column
     * as its number, which MYSQLI_OPT_INT_AND_FLOAT_NATIVE ({@code nativeTypes}) also gives integer and float
     * columns as Long and Double. Values are byte[], Long, Double or null.
     */
    static Object[] textRow(byte[] packet, Field[] fields, boolean nativeTypes) {
        Reader in = new Reader(packet, 0);
        Object[] row = new Object[fields.length];
        for (int i = 0; i < fields.length; i++) {
            long length = in.lenenc();
            if (length < 0) {
                continue;
            }
            int start = in.position;
            in.skip((int) length);
            Field field = fields[i];
            if (field.type() == TYPE_BIT) {
                Object bits = integer(field, packet, start, (int) length, true);
                row[i] = bits instanceof Long n && !nativeTypes ? Long.toUnsignedString(n).getBytes(StandardCharsets.US_ASCII)
                        : bits;
            } else if (nativeTypes && integerType(field.type()) && (field.flags() & ZEROFILL_FLAG) == 0) {
                row[i] = textInteger(field, packet, start, (int) length);
            } else if (nativeTypes && (field.type() == TYPE_FLOAT || field.type() == TYPE_DOUBLE)) {
                row[i] = strtod(packet, start, (int) length);
            } else {
                row[i] = java.util.Arrays.copyOfRange(packet, start, start + (int) length);
            }
        }
        return row;
    }

    private static boolean integerType(int type) {
        return type == TYPE_TINY || type == TYPE_SHORT || type == TYPE_LONG || type == TYPE_LONGLONG
                || type == TYPE_INT24 || type == TYPE_YEAR;
    }

    /** atoll for the narrow types; strtoull for BIGINT, a string past PHP_INT_MAX for an unsigned one. */
    private static Object textInteger(Field field, byte[] packet, int start, int length) {
        String text = new String(packet, start, length, StandardCharsets.US_ASCII);
        if (field.type() != TYPE_LONGLONG) {
            return Long.parseLong(text);
        }
        if ((field.flags() & UNSIGNED_FLAG) != 0) {
            long v = Long.parseUnsignedLong(text);
            return v < 0 ? java.util.Arrays.copyOfRange(packet, start, start + length) : (Object) v;
        }
        return Long.parseLong(text);
    }

    /** zend_strtod of a float column's text. */
    private static Double strtod(byte[] packet, int start, int length) {
        return Double.parseDouble(new String(packet, start, length, StandardCharsets.US_ASCII));
    }

    /**
     * A binary-protocol row's values (mysqlnd_ps_codec.c's ps_fetch_* functions): integers as Long (a string past
     * PHP_INT_MAX or with ZEROFILL), FLOAT as mysql_float_to_double, DOUBLE, dates and times formatted with their
     * fraction, everything else the bytes. Values are byte[], Long, Double or null.
     */
    static Object[] binaryRow(byte[] packet, Field[] fields) {
        Object[] row = new Object[fields.length];
        int nullBytes = (fields.length + 7 + 2) / 8;
        Reader in = new Reader(packet, 1 + nullBytes);
        for (int i = 0; i < fields.length; i++) {
            int bit = i + 2;
            if ((packet[1 + bit / 8] & (1 << (bit % 8))) != 0) {
                continue;
            }
            Field field = fields[i];
            row[i] = switch (field.type()) {
                case TYPE_NULL -> null;
                case TYPE_TINY -> fixed(field, in, 1);
                case TYPE_SHORT, TYPE_YEAR -> fixed(field, in, 2);
                case TYPE_INT24, TYPE_LONG -> fixed(field, in, 4);
                case TYPE_LONGLONG -> fixed(field, in, 8);
                case TYPE_FLOAT -> floatToDouble(Float.intBitsToFloat((int) in.int4()), field.decimals());
                case TYPE_DOUBLE -> Double.longBitsToDouble(in.int8());
                case TYPE_TIME -> time(field, in);
                case TYPE_DATE -> date(in);
                case TYPE_DATETIME, TYPE_TIMESTAMP -> datetime(field, in);
                case TYPE_BIT -> {
                    int length = (int) in.lenenc();
                    int start = in.position;
                    in.skip(length);
                    yield integer(field, packet, start, length, true);
                }
                default -> in.string();
            };
        }
        return row;
    }

    private static Object fixed(Field field, Reader in, int bytes) {
        int start = in.position;
        in.skip(bytes);
        return integer(field, in.data, start, bytes, false);
    }

    /**
     * ps_fetch_from_1_to_8_bytes: an integer of byteCount bytes (little-endian, or big-endian for BIT), unsigned
     * per the column (zero-filled to its length as a string with ZEROFILL; a string past PHP_INT_MAX).
     */
    static Object integer(Field field, byte[] data, int start, int byteCount, boolean bigEndian) {
        boolean unsigned = (field.flags() & UNSIGNED_FLAG) != 0;
        long v = 0;
        if (bigEndian) {
            for (int i = 0; i < byteCount; i++) {
                v = v << 8 | (data[start + i] & 0xFFL);
            }
        } else {
            for (int i = byteCount - 1; i >= 0; i--) {
                v = v << 8 | (data[start + i] & 0xFFL);
            }
        }
        if (unsigned) {
            if ((field.flags() & ZEROFILL_FLAG) != 0) {
                String digits = Long.toUnsignedString(v);
                StringBuilder padded = new StringBuilder();
                for (int i = digits.length(); i < field.length(); i++) {
                    padded.append('0');
                }
                return padded.append(digits).toString().getBytes(StandardCharsets.US_ASCII);
            }
            if (byteCount < 8 || v >= 0) {
                return v;
            }
            return Long.toUnsignedString(v).getBytes(StandardCharsets.US_ASCII);
        }
        return switch (byteCount) {
            case 1 -> (long) (byte) v;
            case 2 -> (long) (short) v;
            case 3 -> (long) ((int) (v << 8) >> 8);
            case 4 -> (long) (int) v;
            case 8 -> v;
            default -> 0L;
        };
    }

    /**
     * mysql_float_to_double: a FLOAT column's value as PHP sees it, its decimal form at FLT_DIG significant digits
     * (zend_gcvt), or at its declared decimals ("%.*F"), read back as a double.
     */
    static double floatToDouble(float value, int decimals) {
        if (Float.isNaN(value) || Float.isInfinite(value)) {
            return value;
        }
        BigDecimal exact = new BigDecimal(value);
        BigDecimal rounded = decimals >= 31 ? exact.round(new MathContext(6, RoundingMode.HALF_EVEN))
                : exact.setScale(decimals, RoundingMode.HALF_EVEN);
        return rounded.doubleValue();
    }

    private static byte[] time(Field field, Reader in) {
        int length = in.byte1();
        boolean negative = false;
        long hours = 0;
        int minute = 0, second = 0;
        long micros = 0;
        if (length > 0) {
            int start = in.position;
            negative = in.byte1() != 0;
            long days = in.int4();
            hours = in.byte1() + days * 24;
            minute = in.byte1();
            second = in.byte1();
            micros = length >= 12 ? in.int4() : 0;
            in.position = start + length;
        }
        String text = (negative ? "-" : "") + pad(hours, 2) + ":" + pad(minute, 2) + ":" + pad(second, 2)
                + fraction(field.decimals(), micros);
        return text.getBytes(StandardCharsets.US_ASCII);
    }

    private static byte[] date(Reader in) {
        int length = in.byte1();
        int year = 0, month = 0, day = 0;
        if (length > 0) {
            int start = in.position;
            year = in.int2();
            month = in.byte1();
            day = in.byte1();
            in.position = start + length;
        }
        return (pad(year, 4) + "-" + pad(month, 2) + "-" + pad(day, 2)).getBytes(StandardCharsets.US_ASCII);
    }

    private static byte[] datetime(Field field, Reader in) {
        int length = in.byte1();
        int year = 0, month = 0, day = 0, hour = 0, minute = 0, second = 0;
        long micros = 0;
        if (length > 0) {
            int start = in.position;
            year = in.int2();
            month = in.byte1();
            day = in.byte1();
            if (length >= 7) {
                hour = in.byte1();
                minute = in.byte1();
                second = in.byte1();
            }
            micros = length >= 11 ? in.int4() : 0;
            in.position = start + length;
        }
        String text = pad(year, 4) + "-" + pad(month, 2) + "-" + pad(day, 2) + " " + pad(hour, 2) + ":"
                + pad(minute, 2) + ":" + pad(second, 2) + fraction(field.decimals(), micros);
        return text.getBytes(StandardCharsets.US_ASCII);
    }

    /** ".%0*u" of the microseconds truncated to the column's decimals (1 to 6), else nothing. */
    private static String fraction(int decimals, long micros) {
        if (decimals <= 0 || decimals >= 7) {
            return "";
        }
        long scaled = micros / (long) Math.pow(10, 6 - decimals);
        return "." + pad(scaled, decimals);
    }

    private static String pad(long value, int width) {
        String digits = Long.toString(value);
        return digits.length() >= width ? digits : "0".repeat(width - digits.length()) + digits;
    }

    // ------------------------------------------------------------------ command packets

    /** A command packet: the command byte, then the payload. */
    static byte[] command(int command, byte[] payload) {
        byte[] packet = new byte[1 + payload.length];
        packet[0] = (byte) command;
        System.arraycopy(payload, 0, packet, 1, payload.length);
        return packet;
    }

    /** COM_SET_OPTION (MYSQL_OPTION_MULTI_STATEMENTS_ON 0 / _OFF 1). */
    static byte[] setOption(int option) {
        return new byte[] {COM_SET_OPTION, (byte) option, (byte) (option >> 8)};
    }

    /** A statement command with just its id (COM_STMT_CLOSE, COM_STMT_RESET). */
    static byte[] statement(int command, long id) {
        return new byte[] {(byte) command, (byte) id, (byte) (id >> 8), (byte) (id >> 16), (byte) (id >> 24)};
    }

    /** COM_STMT_SEND_LONG_DATA: a chunk of a parameter's data. */
    static byte[] longData(long id, int param, byte[] data) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(7 + data.length);
        out.write(COM_STMT_SEND_LONG_DATA);
        int4(out, id);
        out.write(param);
        out.write(param >> 8);
        out.write(data, 0, data.length);
        return out.toByteArray();
    }

    /**
     * COM_STMT_EXECUTE (mysqlnd_stmt_execute_generate_request): no cursor, one iteration, the NULL bitmap, the
     * parameters' types (sent every time: the server sees the same types as when mysqlnd resends them only on a
     * change) and the values; a value is null (its bit set, its bound type kept), a Long, a Double or a byte[]; a
     * long-data parameter's data was sent before.
     */
    static byte[] execute(long id, int[] types, Object[] params, boolean[] longData) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(64);
        out.write(COM_STMT_EXECUTE);
        int4(out, id);
        out.write(0);
        int4(out, 1);
        if (params.length > 0) {
            byte[] nulls = new byte[(params.length + 7) / 8];
            for (int i = 0; i < params.length; i++) {
                if (params[i] == null && !longData[i]) {
                    nulls[i / 8] |= (byte) (1 << (i % 8));
                }
            }
            out.write(nulls, 0, nulls.length);
            out.write(1);
            for (int type : types) {
                out.write(type);
                out.write(0);
            }
            for (int i = 0; i < params.length; i++) {
                if (longData[i]) {
                    continue;
                }
                if (params[i] instanceof Long n) {
                    long v = n;
                    for (int b = 0; b < 8; b++) {
                        out.write((int) (v >> (8 * b)));
                    }
                } else if (params[i] instanceof Double d) {
                    long v = Double.doubleToRawLongBits(d);
                    for (int b = 0; b < 8; b++) {
                        out.write((int) (v >> (8 * b)));
                    }
                } else if (params[i] instanceof byte[] s) {
                    lenenc(out, s.length);
                    out.write(s, 0, s.length);
                }
            }
        }
        return out.toByteArray();
    }

    private static void int4(ByteArrayOutputStream out, long v) {
        out.write((int) v);
        out.write((int) (v >> 8));
        out.write((int) (v >> 16));
        out.write((int) (v >> 24));
    }

    private static void lenenc(ByteArrayOutputStream out, long v) {
        if (v < 251) {
            out.write((int) v);
        } else if (v < 0x10000) {
            out.write(0xFC);
            out.write((int) v);
            out.write((int) (v >> 8));
        } else if (v < 0x1000000) {
            out.write(0xFD);
            out.write((int) v);
            out.write((int) (v >> 8));
            out.write((int) (v >> 16));
        } else {
            out.write(0xFE);
            for (int b = 0; b < 8; b++) {
                out.write((int) (v >> (8 * b)));
            }
        }
    }
}
