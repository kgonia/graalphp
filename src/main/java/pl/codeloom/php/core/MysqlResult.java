package pl.codeloom.php.core;

/**
 * ext/mysqli's mysqli_result over mysqlnd's MYSQLND_RES (ext/mysqlnd/mysqlnd_result.c): a stored (buffered) result
 * or an unbuffered one (MYSQLI_USE_RESULT), whose connection stays FETCHING_DATA until its last row is fetched or it
 * is freed. The rows arrive as the server sent them and are decoded as each is fetched, as mysqlnd's
 * php_mysqlnd_rowp_read_text_protocol (or, for a prepared statement's result, the binary protocol) does.
 */
public final class MysqlResult {
    private MysqlResult() {
    }

    /** MYSQLI_ASSOC, MYSQLI_NUM, MYSQLI_BOTH. */
    public static final long ASSOC = 1, NUM = 2, BOTH = 3;

    /** A mysqli_result's state; freeing the object frees it (an unbuffered one read to its end first). */
    public static final class Result implements AutoCloseable {
        final MysqlCore.Link link;
        final MysqlWire.Field[] fields;
        final byte[][] rows;
        final boolean binary;
        final boolean nativeTypes;
        final boolean unbuffered;
        /** An unbuffered result's end (the terminating EOF or ERR), applied to the connection when reached. */
        final Object end;
        /** The mysqli_result object (not counted), null once freed. */
        Object object;
        /** Buffered: mysqlnd's current_row (0 before the first fetch, past the end after it); unbuffered: rows read. */
        int position;
        boolean eof;
        long[] lengths;
        int currentField;
        boolean freed;
        /** The last read failed (mysqlnd's fetch_row FAIL): the connection was no longer this result's, or an ERR. */
        boolean failed;
        /** A prepared statement's unbuffered result: the statement's error info, which a failed read sets too. */
        MysqlCore.Errors statement;

        Result(MysqlCore.Link link, MysqlWire.Field[] fields, byte[][] rows, boolean binary, boolean unbuffered,
               Object end) {
            this.link = link;
            this.fields = fields;
            this.rows = rows;
            this.binary = binary;
            this.nativeTypes = link.nativeTypes;
            this.unbuffered = unbuffered;
            this.end = end;
        }

        /** mysql_num_rows: all of a stored result's rows; an unbuffered one's once all are read, 0 before (libmysql's). */
        long numRows() {
            return unbuffered ? (eof ? position : 0) : rows.length;
        }

        /** The object is freed: an unbuffered result's remaining rows are read off the connection. */
        @Override
        public void close() {
            object = null;
            if (!freed) {
                freed = true;
                skip();
            }
        }

        /** mysqlnd_res::skip_result: an unbuffered result read to its end, so the connection can be used again. */
        void skip() {
            if (unbuffered && !eof) {
                position = rows.length;
                reachEnd();
            }
        }

        /** The unbuffered result's end: the connection's status (or error) and state from it. */
        private void reachEnd() {
            eof = true;
            if (link.owner != this) {
                return;
            }
            if (end instanceof MysqlWire.Err err) {
                MysqlCore.failed(link, err);
                if (statement != null) {
                    statement.set(err);
                }
            } else {
                MysqlWire.Ok ok = (MysqlWire.Ok) end;
                link.affectedRows = 0;
                link.insertId = 0;
                MysqlCore.ended(link, ok);
            }
        }

        /**
         * The next row's values, or null past the end or when the read failed (mysqlnd_res fetch_row; an
         * unbuffered result whose connection was closed is CR_COMMANDS_OUT_OF_SYNC).
         */
        Object[] next() {
            failed = false;
            if (unbuffered) {
                if (eof) {
                    return null;
                }
                if (link.owner != this) {
                    link.errors.set(MysqlCore.CR_OUT_OF_SYNC, MysqlCore.UNKNOWN_SQLSTATE, MysqlCore.OUT_OF_SYNC);
                    failed = true;
                    return null;
                }
                if (position == rows.length) {
                    reachEnd();
                    failed = end instanceof MysqlWire.Err;
                    return null;
                }
                Object[] row = decode(rows[position++]);
                lengths = lengths(row);
                return row;
            }
            if (position < rows.length) {
                Object[] row = decode(rows[position++]);
                lengths = lengths(row);
                return row;
            }
            position = rows.length + 1;
            return null;
        }

        private Object[] decode(byte[] packet) {
            return binary ? MysqlWire.binaryRow(packet, fields) : MysqlWire.textRow(packet, fields, nativeTypes);
        }

        private static long[] lengths(Object[] row) {
            long[] out = new long[row.length];
            for (int i = 0; i < row.length; i++) {
                out[i] = row[i] instanceof byte[] b ? b.length : 0;
            }
            return out;
        }

        /** mysql_fetch_lengths: the last row's lengths, or null where libmysql has none. */
        long[] currentLengths() {
            if (unbuffered) {
                return position > 0 || eof ? (lengths == null ? new long[fields.length] : lengths) : null;
            }
            return position == 0 || position > rows.length ? null : lengths;
        }
    }

    // ------------------------------------------------------------------ making results

    /**
     * mysqlnd_conn_data::store_result: the pending result set read whole; null (with CR_COMMANDS_OUT_OF_SYNC when
     * the connection isn't fetching one) when there is none.
     */
    static Object store(PhpHost host, MysqlCore.Link link) {
        MysqlWire.ResultSet set = link.current;
        if (set == null) {
            return null;
        }
        if (!link.lastSelect || link.connection != MysqlCore.FETCHING_DATA) {
            link.errors.set(MysqlCore.CR_OUT_OF_SYNC, MysqlCore.UNKNOWN_SQLSTATE, MysqlCore.OUT_OF_SYNC);
            return null;
        }
        link.current = null;
        if (set.end() instanceof MysqlWire.Err err) {
            MysqlCore.failed(link, err);
            link.affectedRows = set.rows().length;
            return null;
        }
        link.insertId = 0;
        MysqlCore.ended(link, (MysqlWire.Ok) set.end());
        link.affectedRows = set.rows().length;
        return object(host, new Result(link, set.fields(), set.rows(), false, false, null));
    }

    /** mysqlnd_conn_data::use_result: the pending result set, its rows read as they are fetched. */
    static Object use(PhpHost host, MysqlCore.Link link) {
        MysqlWire.ResultSet set = link.current;
        if (set == null) {
            return null;
        }
        if (!link.lastSelect || link.connection != MysqlCore.FETCHING_DATA) {
            link.errors.set(MysqlCore.CR_OUT_OF_SYNC, MysqlCore.UNKNOWN_SQLSTATE, MysqlCore.OUT_OF_SYNC);
            return null;
        }
        link.current = null;
        link.errors.clear();
        Result result = new Result(link, set.fields(), set.rows(), false, true, set.end());
        link.owner = result;
        return object(host, result);
    }

    /** A new mysqli_result object over a result. */
    static Object object(PhpHost host, Result result) {
        Object object = host.newInternalObject("mysqli_result", result);
        result.object = object;
        refresh(host, result);
        return object;
    }

    /** An object argument of class mysqli_result (zpp "O"), or the TypeError. */
    public static Result result(PhpHost host, Object value, String function, int position) {
        if (host.internal(value) instanceof Result result) {
            return result;
        }
        throw CoreArgs.typeError(host, function, position, "result", "mysqli_result", value);
    }

    /** MYSQLI_FETCH_RESOURCE: a freed result is closed. */
    static void check(PhpHost host, Object object, Result result) {
        if (result.freed) {
            throw host.error("Error", host.className(object) + " object is already closed");
        }
    }

    /**
     * The mysqli_result properties (mysqli_prop.c's result entries), written into the object after each
     * operation; a freed result keeps its last ones.
     */
    static void refresh(PhpHost host, Result result) {
        Object object = result.object;
        if (object == null || result.freed) {
            return;
        }
        MysqlCore.set(host, object, "current_field", (long) result.currentField);
        MysqlCore.set(host, object, "field_count", (long) result.fields.length);
        long[] lengths = result.currentLengths();
        MysqlCore.set(host, object, "lengths", lengths == null || result.fields.length == 0 ? host.nil()
                : lengthsArray(host, lengths));
        MysqlCore.set(host, object, "num_rows", result.numRows());
        MysqlCore.set(host, object, "type", result.unbuffered ? MysqlCore.USE_RESULT : MysqlCore.STORE_RESULT);
    }

    private static Object lengthsArray(PhpHost host, long[] lengths) {
        Object array = host.newArray(lengths.length);
        for (long length : lengths) {
            host.appendOwned(array, length);
        }
        return array;
    }

    // ------------------------------------------------------------------ fetching

    /**
     * php_mysqli_fetch_into_hash_aux (mysqlnd_res::fetch_into): the next row as an array keyed as the mode says,
     * null past the end; the connection's error is cleared first (an unbuffered read may set one, which
     * MYSQLI_REPORT_ERROR reports).
     */
    static Object fetchRow(PhpHost host, Result result, long mode, String function) {
        MysqlCore.Link link = result.link;
        boolean hadError = link.errors.errno != 0 || !link.errors.list.isEmpty();
        link.errors.clear();
        Object[] row = result.next();
        Object out;
        if (row == null) {
            out = result.failed ? Boolean.FALSE : host.nil();
        } else {
            out = host.newArray(row.length * ((mode & BOTH) == BOTH ? 2 : 1));
            for (int i = 0; i < row.length; i++) {
                if ((mode & NUM) != 0) {
                    host.putOwned(out, (long) i, value(host, row[i]));
                }
                if ((mode & ASSOC) != 0) {
                    host.putOwned(out, host.string(result.fields[i].name().clone()), value(host, row[i]));
                }
            }
        }
        if (hadError || link.errors.errno != 0) {
            MysqlCore.refresh(host, link);
        }
        refresh(host, result);
        if ((link.state.report & MysqlCore.REPORT_ERROR) != 0 && link.errors.errno != 0) {
            try {
                MysqlCore.raise(host, link.state, function, link.errors.sqlState(), link.errors.errno,
                        link.errors.message);
            } catch (RuntimeException e) {
                host.release(out);
                throw e;
            }
        }
        return out;
    }

    /** A row value as PHP's: a string of its bytes, an int, a float, or null. */
    static Object value(PhpHost host, Object v) {
        if (v == null) {
            return host.nil();
        }
        return v instanceof byte[] b ? host.string(b) : v;
    }

    /** mysqli_fetch_array() / _assoc() / _row(): the mode checked (after the object), then the next row. */
    public static Object fetchArray(PhpHost host, Object object, Result result, long mode, String function) {
        check(host, object, result);
        if (mode < ASSOC || mode > BOTH) {
            throw CoreArgs.valueError(host, function, 2, "mode",
                    "must be one of MYSQLI_NUM, MYSQLI_ASSOC, or MYSQLI_BOTH");
        }
        return fetchRow(host, result, mode, function);
    }

    /**
     * mysqli_fetch_object() into a stdClass: the row's columns as its properties in order (a later column of the
     * same name replaces an earlier one's value), null past the end. stdClass has no constructor, so constructor
     * arguments are a ValueError once the object is made.
     */
    public static Object fetchObject(PhpHost host, Object object, Result result, int constructorArguments,
                                     String function) {
        check(host, object, result);
        Object row = fetchRow(host, result, ASSOC, function);
        if (!host.isArray(row)) {
            return row;
        }
        Object out = host.newObject("stdClass");
        try {
            for (int at = host.first(row); at >= 0; at = host.next(row, at)) {
                Object key = host.keyAt(row, at);
                Object name = key instanceof Long n ? host.string(MysqlCore.bytes(Long.toString(n))) : key;
                host.setPropertyOwned(out, name, host.retained(host.valueAt(row, at)));
            }
        } finally {
            host.release(row);
        }
        if (constructorArguments > 0) {
            host.release(out);
            throw CoreArgs.valueError(host, function, 3, "constructor_args",
                    "must be empty when the specified class (stdClass) does not have a constructor");
        }
        return out;
    }

    /** mysqli_fetch_all(): every remaining row (MYSQLI_NUM by default). */
    public static Object fetchAll(PhpHost host, Object object, Result result, long mode, String function) {
        check(host, object, result);
        if (mode == 0 || (mode & ~BOTH) != 0) {
            throw CoreArgs.valueError(host, function, 2, "mode",
                    "must be one of MYSQLI_NUM, MYSQLI_ASSOC, or MYSQLI_BOTH");
        }
        Object all = host.newArray((int) Math.min(result.numRows(), 1024));
        while (true) {
            Object row;
            try {
                row = fetchRow(host, result, mode, function);
            } catch (RuntimeException | Error e) {
                // the rows read so far go with the array
                PhpHost.propagate(host.released(all, e));
                throw e;
            }
            if (!host.isArray(row)) {
                host.release(row);
                return all;
            }
            host.appendOwned(all, row);
        }
    }

    /** mysqli_fetch_column(): one column of the next row, false past the end. */
    public static Object fetchColumn(PhpHost host, Object object, Result result, long column, String function) {
        check(host, object, result);
        if (column < 0) {
            throw CoreArgs.valueError(host, function, 2, "column", "must be greater than or equal to 0");
        }
        if (column >= result.fields.length) {
            throw CoreArgs.valueError(host, function, 2, "column",
                    "must be less than the number of fields for this result set");
        }
        Object row = fetchRow(host, result, NUM, function);
        if (!host.isArray(row)) {
            host.release(row);
            return Boolean.FALSE;
        }
        Object value = host.retained(host.get(row, column));
        host.release(row);
        return value;
    }

    /** mysqli_num_rows(): an unbuffered result's count is known only at its end. */
    public static Object numRows(PhpHost host, Object object, Result result, String function) {
        check(host, object, result);
        if (result.unbuffered && !result.eof) {
            throw host.error("Error", function + "() cannot be used in MYSQLI_USE_RESULT mode");
        }
        return MysqlCore.unsigned(host, result.numRows());
    }

    /** mysqli_num_fields(). */
    public static long numFields(PhpHost host, Object object, Result result) {
        check(host, object, result);
        return result.fields.length;
    }

    /** mysqli_data_seek(): moves a stored result's row cursor; false past its rows. */
    public static boolean dataSeek(PhpHost host, Object object, Result result, long offset, String function) {
        if (offset < 0) {
            throw CoreArgs.valueError(host, function, 2, "offset", "must be greater than or equal to 0");
        }
        check(host, object, result);
        if (result.unbuffered) {
            throw host.error("Error", function + "() cannot be used in MYSQLI_USE_RESULT mode");
        }
        if (offset >= result.rows.length) {
            return false;
        }
        result.position = (int) offset;
        refresh(host, result);
        return true;
    }

    /** mysqli_free_result(): the result is closed (an unbuffered one read to its end first). */
    public static void free(PhpHost host, Object object, Result result) {
        check(host, object, result);
        result.freed = true;
        result.skip();
        MysqlCore.refresh(host, result.link);
    }

    /** mysqli_fetch_lengths(): the last row's lengths, false where there are none. */
    public static Object fetchLengths(PhpHost host, Object object, Result result) {
        check(host, object, result);
        long[] lengths = result.currentLengths();
        return lengths == null ? Boolean.FALSE : lengthsArray(host, lengths);
    }

    // ------------------------------------------------------------------ fields

    /** mysqli_fetch_field(): the field at the cursor, which moves on; false past the last. */
    public static Object fetchField(PhpHost host, Object object, Result result) {
        check(host, object, result);
        if (result.currentField >= result.fields.length) {
            return Boolean.FALSE;
        }
        Object field = field(host, result.fields[result.currentField++]);
        refresh(host, result);
        return field;
    }

    /** mysqli_fetch_fields(): every field. */
    public static Object fetchFields(PhpHost host, Object object, Result result) {
        check(host, object, result);
        Object array = host.newArray(result.fields.length);
        for (MysqlWire.Field field : result.fields) {
            host.appendOwned(array, field(host, field));
        }
        return array;
    }

    /** mysqli_fetch_field_direct(): one field by index. */
    public static Object fetchFieldDirect(PhpHost host, Object object, Result result, long index, String function) {
        if (index < 0) {
            throw CoreArgs.valueError(host, function, 2, "index", "must be greater than or equal to 0");
        }
        check(host, object, result);
        if (index >= result.fields.length) {
            throw CoreArgs.valueError(host, function, 2, "index",
                    "must be less than the number of fields for this result set");
        }
        return field(host, result.fields[(int) index]);
    }

    /** mysqli_field_seek(): moves the field cursor. */
    public static boolean fieldSeek(PhpHost host, Object object, Result result, long index, String function) {
        if (index < 0) {
            throw CoreArgs.valueError(host, function, 2, "index", "must be greater than or equal to 0");
        }
        check(host, object, result);
        if (index >= result.fields.length) {
            throw CoreArgs.valueError(host, function, 2, "index",
                    "must be less than the number of fields for this result set");
        }
        result.currentField = (int) index;
        refresh(host, result);
        return true;
    }

    /** mysqli_field_tell(). */
    public static long fieldTell(PhpHost host, Object object, Result result) {
        check(host, object, result);
        return result.currentField;
    }

    /**
     * php_add_field_properties: a field as a stdClass (max_length always 0 since PHP 8.1, catalog always "def").
     */
    static Object field(PhpHost host, MysqlWire.Field field) {
        Object out = host.newObject("stdClass");
        property(host, out, "name", host.string(field.name().clone()));
        property(host, out, "orgname", host.string(field.orgName().clone()));
        property(host, out, "table", host.string(field.table().clone()));
        property(host, out, "orgtable", host.string(field.orgTable().clone()));
        property(host, out, "def", host.string(new byte[0]));
        property(host, out, "db", host.string(field.db().clone()));
        property(host, out, "catalog", host.string(MysqlCore.bytes("def")));
        property(host, out, "max_length", 0L);
        property(host, out, "length", field.length());
        property(host, out, "charsetnr", (long) field.charsetnr());
        property(host, out, "flags", (long) field.flags());
        property(host, out, "type", (long) field.type());
        property(host, out, "decimals", (long) field.decimals());
        return out;
    }

    private static void property(PhpHost host, Object object, String name, Object owned) {
        host.setPropertyOwned(object, host.string(MysqlCore.bytes(name)), owned);
    }
}
