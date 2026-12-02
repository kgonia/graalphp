package pl.codeloom.php.builtins;

import pl.codeloom.php.PhpContext;
import pl.codeloom.php.core.Ascii;
import pl.codeloom.php.core.BuiltinMetadata;
import pl.codeloom.php.core.CoreArgs;
import pl.codeloom.php.core.MysqlCore;
import pl.codeloom.php.core.MysqlResult;
import pl.codeloom.php.core.MysqlStatement;
import pl.codeloom.php.runtime.PhpError;
import pl.codeloom.php.runtime.PhpFunction;
import pl.codeloom.php.runtime.PhpNull;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * ext/mysqli on Truffle PHP: zend_parse_parameters here, the shared core ({@link MysqlCore}, {@link MysqlResult},
 * {@link MysqlStatement}, B1's too) for the rest. The mysqli, mysqli_result and mysqli_stmt objects carry the
 * core's state as their internal; the core writes their properties after each operation.
 */
final class MysqliFunctions {
    private MysqliFunctions() {
    }

    /** One mysqli builtin's body over the request's host, its php-src name and its arguments. */
    @FunctionalInterface
    private interface Body {
        Object call(Call c);
    }

    /** A call's arguments read as zend_parse_parameters reads them, with the builtin's parameter names. */
    private static final class Call {
        final TruffleCoreHost host;
        final String name;
        final Object[] a;

        Call(TruffleCoreHost host, String name, Object[] a) {
            this.host = host;
            this.name = name;
            this.a = a;
        }

        boolean has(int index) {
            return Args.has(a, index);
        }

        Object get(int index) {
            return Args.get(a, index);
        }

        String param(int index) {
            BuiltinMetadata.Signature signature = BuiltinMetadata.signature(name);
            String[] params = signature == null ? new String[0] : signature.params();
            return params.length == 0 ? "" : params[Math.min(index, params.length - 1)];
        }

        byte[] str(int index) {
            return CoreArgs.string(host, get(index), name, index + 1, param(index));
        }

        byte[] nullableStr(int index) {
            Object value = get(index);
            return value == null || value == PhpNull.NULL ? null
                    : CoreArgs.string(host, value, name, index + 1, param(index), "?string");
        }

        long lng(int index) {
            Object value = get(index);
            return value instanceof Long n ? n : CoreArgs.integer(host, value, name, index + 1, param(index));
        }

        long lng(int index, long missing) {
            return has(index) ? lng(index) : missing;
        }

        Long nullableLng(int index) {
            Object value = get(index);
            return value == null || value == PhpNull.NULL ? null
                    : CoreArgs.integer(host, value, name, index + 1, param(index), "?int");
        }

        boolean bool(int index) {
            Object value = get(index);
            return value instanceof Boolean flag ? flag : CoreArgs.bool(host, value, name, index + 1, param(index));
        }

        Object array(int index) {
            return CoreArgs.array(host, get(index), name, index + 1, param(index));
        }

        /** The by-reference variadic arguments from index on (the references the caller sent). */
        Object[] refs(int index) {
            int first = PhpFunction.ARG_FIRST + index;
            return first >= a.length ? new Object[0] : Arrays.copyOfRange(a, first, a.length);
        }

        MysqlCore.Link link() {
            return MysqlCore.link(host, get(0), name, 1, param(0));
        }

        MysqlResult.Result result() {
            return MysqlResult.result(host, get(0), name, 1);
        }

        MysqlStatement.Stmt stmt() {
            return MysqlStatement.stmt(host, get(0), name, 1);
        }
    }

    private static void fn(Registry r, String name, Body body) {
        fn(r, name, "", body);
    }

    private static void fn(Registry r, String name, String refMask, Body body) {
        r.fn(name, refMask, (PhpContext context, Object[] a) -> body.call(new Call(TruffleCoreHost.of(context), name, a)));
    }

    static void register(Registry r) {
        registerLink(r);
        registerSession(r);
        registerResult(r);
        registerStatement(r);
    }

    private static void registerLink(Registry r) {
        fn(r, "mysqli_init", c -> MysqlCore.init(c.host));
        fn(r, "mysqli_real_connect", c -> {
            MysqlCore.Link link = c.link();
            byte[] hostname = c.nullableStr(1);
            byte[] user = c.nullableStr(2);
            byte[] password = c.nullableStr(3);
            byte[] database = c.nullableStr(4);
            Long port = c.nullableLng(5);
            byte[] socket = c.nullableStr(6);
            long flags = c.lng(7, 0);
            return MysqlCore.realConnect(c.host, c.get(0), link, hostname, user, password, database, port, socket,
                    flags, c.name);
        });
        fn(r, "mysqli_connect", c -> {
            byte[] hostname = c.nullableStr(0);
            byte[] user = c.nullableStr(1);
            byte[] password = c.nullableStr(2);
            byte[] database = c.nullableStr(3);
            Long port = c.nullableLng(4);
            byte[] socket = c.nullableStr(5);
            return MysqlCore.connect(c.host, hostname, user, password, database, port, socket, c.name);
        });
        fn(r, "mysqli_close", c -> MysqlCore.close(c.host, c.get(0), c.link()));
        fn(r, "mysqli_connect_errno", c -> MysqlCore.connectErrno(c.host));
        fn(r, "mysqli_connect_error", c -> MysqlCore.connectError(c.host));
        fn(r, "mysqli_report", c -> MysqlCore.report(c.host, c.lng(0)));
        fn(r, "mysqli_get_client_info", c -> {
            if (c.has(0)) {
                if (c.get(0) != PhpNull.NULL) {
                    c.link();
                }
                c.host.deprecated(c.name + "(): Passing connection object as an argument is deprecated");
            }
            return MysqlCore.clientInfo(c.host);
        });
        fn(r, "mysqli_get_client_version", c -> MysqlCore.clientVersion());
        String[] readers = {"mysqli_errno", "mysqli_error", "mysqli_sqlstate", "mysqli_error_list",
            "mysqli_affected_rows", "mysqli_insert_id", "mysqli_field_count", "mysqli_info", "mysqli_warning_count",
            "mysqli_get_server_info", "mysqli_get_server_version", "mysqli_get_host_info", "mysqli_get_proto_info",
            "mysqli_thread_id"};
        for (MysqlCore.Info info : MysqlCore.Info.values()) {
            fn(r, readers[info.ordinal()], c -> MysqlCore.info(c.host, c.get(0), c.link(), info));
        }
    }

    private static void registerSession(Registry r) {
        fn(r, "mysqli_query", c -> {
            MysqlCore.Link link = c.link();
            byte[] sql = c.str(1);
            long mode = c.lng(2, MysqlCore.STORE_RESULT);
            return MysqlCore.query(c.host, c.get(0), link, sql, mode, c.name);
        });
        fn(r, "mysqli_real_query", c -> {
            MysqlCore.Link link = c.link();
            return MysqlCore.realQuery(c.host, c.get(0), link, c.str(1), c.name);
        });
        fn(r, "mysqli_multi_query", c -> {
            MysqlCore.Link link = c.link();
            return MysqlCore.multiQuery(c.host, c.get(0), link, c.str(1), c.name);
        });
        fn(r, "mysqli_store_result", c -> {
            MysqlCore.Link link = c.link();
            if (c.has(1)) {
                c.lng(1);
                c.host.deprecated("Passing the $mode parameter is deprecated since 8.4, as it has been ignored since 8.1");
            }
            return MysqlCore.storeResult(c.host, c.get(0), link, c.name);
        });
        fn(r, "mysqli_use_result", c -> MysqlCore.useResult(c.host, c.get(0), c.link(), c.name));
        fn(r, "mysqli_more_results", c -> MysqlCore.moreResults(c.host, c.get(0), c.link()));
        fn(r, "mysqli_next_result", c -> MysqlCore.nextResult(c.host, c.get(0), c.link(), c.name));
        Body escape = c -> {
            MysqlCore.Link link = c.link();
            return MysqlCore.escape(c.host, c.get(0), link, c.str(1));
        };
        fn(r, "mysqli_real_escape_string", escape);
        fn(r, "mysqli_escape_string", escape);
        fn(r, "mysqli_set_charset", c -> {
            MysqlCore.Link link = c.link();
            return MysqlCore.setCharset(c.host, c.get(0), link, c.str(1), c.name);
        });
        fn(r, "mysqli_character_set_name", c -> MysqlCore.characterSetName(c.host, c.get(0), c.link()));
        fn(r, "mysqli_select_db", c -> {
            MysqlCore.Link link = c.link();
            return MysqlCore.selectDb(c.host, c.get(0), link, c.str(1), c.name);
        });
        fn(r, "mysqli_ping", c -> {
            c.host.deprecated("Function mysqli_ping() is deprecated since 8.4, because the reconnect feature has "
                    + "been removed in PHP 8.2 and this function is now redundant");
            return MysqlCore.ping(c.host, c.get(0), c.link(), c.name);
        });
        Body options = c -> {
            MysqlCore.Link link = c.link();
            return MysqlCore.options(c.host, c.get(0), link, c.lng(1), c.get(2));
        };
        fn(r, "mysqli_options", options);
        fn(r, "mysqli_set_opt", options);
        fn(r, "mysqli_begin_transaction", c -> {
            MysqlCore.Link link = c.link();
            long flags = c.lng(1, 0);
            return MysqlCore.beginTransaction(c.host, c.get(0), link, flags, c.nullableStr(2), c.name);
        });
        fn(r, "mysqli_commit", c -> endTransaction(c, true));
        fn(r, "mysqli_rollback", c -> endTransaction(c, false));
        fn(r, "mysqli_autocommit", c -> {
            MysqlCore.Link link = c.link();
            return MysqlCore.autocommit(c.host, c.get(0), link, c.bool(1), c.name);
        });
        fn(r, "mysqli_savepoint", c -> {
            MysqlCore.Link link = c.link();
            return MysqlCore.savepoint(c.host, c.get(0), link, c.str(1), false, c.name);
        });
        fn(r, "mysqli_release_savepoint", c -> {
            MysqlCore.Link link = c.link();
            return MysqlCore.savepoint(c.host, c.get(0), link, c.str(1), true, c.name);
        });
    }

    private static Object endTransaction(Call c, boolean commit) {
        MysqlCore.Link link = c.link();
        long flags = c.lng(1, 0);
        return MysqlCore.endTransaction(c.host, c.get(0), link, commit, flags, c.nullableStr(2), c.name);
    }

    private static void registerResult(Registry r) {
        fn(r, "mysqli_fetch_assoc", c -> MysqlResult.fetchArray(c.host, c.get(0), c.result(), MysqlResult.ASSOC, c.name));
        fn(r, "mysqli_fetch_row", c -> MysqlResult.fetchArray(c.host, c.get(0), c.result(), MysqlResult.NUM, c.name));
        fn(r, "mysqli_fetch_array", c -> {
            MysqlResult.Result result = c.result();
            return MysqlResult.fetchArray(c.host, c.get(0), result, c.lng(1, MysqlResult.BOTH), c.name);
        });
        fn(r, "mysqli_fetch_object", c -> {
            MysqlResult.Result result = c.result();
            if (c.has(1) && !Ascii.lower(new String(c.str(1), StandardCharsets.ISO_8859_1)).equals("stdclass")) {
                // the core fills a stdClass; another class's properties and constructor are not modelled
                throw new PhpError("Error", "mysqli_fetch_object() into a class other than stdClass is not supported");
            }
            int constructorArguments = c.has(2) ? c.host.size(c.array(2)) : 0;
            return MysqlResult.fetchObject(c.host, c.get(0), result, constructorArguments, c.name);
        });
        fn(r, "mysqli_fetch_all", c -> {
            MysqlResult.Result result = c.result();
            return MysqlResult.fetchAll(c.host, c.get(0), result, c.lng(1, MysqlResult.NUM), c.name);
        });
        fn(r, "mysqli_fetch_column", c -> {
            MysqlResult.Result result = c.result();
            return MysqlResult.fetchColumn(c.host, c.get(0), result, c.lng(1, 0), c.name);
        });
        fn(r, "mysqli_num_rows", c -> MysqlResult.numRows(c.host, c.get(0), c.result(), c.name));
        fn(r, "mysqli_num_fields", c -> MysqlResult.numFields(c.host, c.get(0), c.result()));
        fn(r, "mysqli_free_result", c -> {
            MysqlResult.free(c.host, c.get(0), c.result());
            return PhpNull.NULL;
        });
        fn(r, "mysqli_data_seek", c -> {
            MysqlResult.Result result = c.result();
            return MysqlResult.dataSeek(c.host, c.get(0), result, c.lng(1), c.name);
        });
        fn(r, "mysqli_fetch_field", c -> MysqlResult.fetchField(c.host, c.get(0), c.result()));
        fn(r, "mysqli_fetch_fields", c -> MysqlResult.fetchFields(c.host, c.get(0), c.result()));
        fn(r, "mysqli_fetch_field_direct", c -> {
            MysqlResult.Result result = c.result();
            return MysqlResult.fetchFieldDirect(c.host, c.get(0), result, c.lng(1), c.name);
        });
        fn(r, "mysqli_field_seek", c -> {
            MysqlResult.Result result = c.result();
            return MysqlResult.fieldSeek(c.host, c.get(0), result, c.lng(1), c.name);
        });
        fn(r, "mysqli_field_tell", c -> MysqlResult.fieldTell(c.host, c.get(0), c.result()));
        fn(r, "mysqli_fetch_lengths", c -> MysqlResult.fetchLengths(c.host, c.get(0), c.result()));
    }

    private static void registerStatement(Registry r) {
        fn(r, "mysqli_prepare", c -> {
            MysqlCore.Link link = c.link();
            return MysqlStatement.prepare(c.host, c.get(0), link, c.str(1), c.name);
        });
        fn(r, "mysqli_stmt_init", c -> MysqlStatement.init(c.host, c.get(0), c.link()));
        fn(r, "mysqli_stmt_prepare", c -> {
            MysqlStatement.Stmt stmt = c.stmt();
            return MysqlStatement.prepare(c.host, c.get(0), stmt, c.str(1), c.name);
        });
        fn(r, "mysqli_stmt_bind_param", "00*", c -> {
            MysqlStatement.Stmt stmt = c.stmt();
            return MysqlStatement.bindParam(c.host, c.get(0), stmt, c.str(1), c.refs(2), c.name);
        });
        fn(r, "mysqli_stmt_execute", MysqliFunctions::execute);
        fn(r, "mysqli_execute", c -> {
            c.host.deprecated("Function mysqli_execute() is deprecated since 8.5, use mysqli_stmt_execute() instead");
            return execute(c);
        });
        fn(r, "mysqli_stmt_bind_result", "0*", c -> {
            MysqlStatement.Stmt stmt = c.stmt();
            return MysqlStatement.bindResult(c.host, c.get(0), stmt, c.refs(1));
        });
        fn(r, "mysqli_stmt_fetch", c -> MysqlStatement.fetch(c.host, c.get(0), c.stmt(), c.name));
        fn(r, "mysqli_stmt_get_result", c -> MysqlStatement.getResult(c.host, c.get(0), c.stmt(), c.name));
        fn(r, "mysqli_stmt_store_result", c -> MysqlStatement.storeResult(c.host, c.get(0), c.stmt(), c.name));
        fn(r, "mysqli_stmt_free_result", c -> {
            MysqlStatement.freeResult(c.host, c.get(0), c.stmt());
            return PhpNull.NULL;
        });
        fn(r, "mysqli_stmt_close", c -> MysqlStatement.close(c.host, c.get(0), c.stmt()));
        fn(r, "mysqli_stmt_reset", c -> MysqlStatement.reset(c.host, c.get(0), c.stmt()));
        fn(r, "mysqli_stmt_data_seek", c -> {
            MysqlStatement.Stmt stmt = c.stmt();
            MysqlStatement.dataSeek(c.host, c.get(0), stmt, c.lng(1), c.name);
            return PhpNull.NULL;
        });
        fn(r, "mysqli_stmt_result_metadata", c -> MysqlStatement.resultMetadata(c.host, c.get(0), c.stmt(), c.name));
        fn(r, "mysqli_stmt_send_long_data", c -> {
            MysqlStatement.Stmt stmt = c.stmt();
            long param = c.lng(1);
            return MysqlStatement.sendLongData(c.host, c.get(0), stmt, param, c.str(2), c.name);
        });
        String[] readers = {"mysqli_stmt_errno", "mysqli_stmt_error", "mysqli_stmt_error_list",
            "mysqli_stmt_sqlstate", "mysqli_stmt_affected_rows", "mysqli_stmt_insert_id", "mysqli_stmt_num_rows",
            "mysqli_stmt_param_count", "mysqli_stmt_field_count"};
        for (MysqlStatement.Info info : MysqlStatement.Info.values()) {
            fn(r, readers[info.ordinal()], c -> MysqlStatement.info(c.host, c.get(0), c.stmt(), info));
        }
    }

    private static Object execute(Call c) {
        MysqlStatement.Stmt stmt = c.stmt();
        Object params = null;
        if (c.has(1) && c.get(1) != PhpNull.NULL) {
            params = c.array(1);
        }
        return MysqlStatement.execute(c.host, c.get(0), stmt, params, c.name);
    }
}
