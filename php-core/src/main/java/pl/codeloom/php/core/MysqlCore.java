package pl.codeloom.php.core;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * ext/mysqli's connections over mysqlnd (ext/mysqli/mysqli_api.c, mysqli_nonapi.c; ext/mysqlnd/mysqlnd_connection.c),
 * shared by Truffle PHP and B1: the link's mysqlnd state machine (ready, fetching a result, more results pending),
 * its upsert status and error info, mysqli_report()'s reporting, and the properties a mysqli object shows. Results
 * are {@link MysqlResult}'s, prepared statements {@link MysqlStatement}'s; the wire is {@link MysqlWire} over
 * {@code MysqlDriver}'s transport. A builtin's arguments are parsed by the runtime first (an object argument through
 * {@link #link}), in zend_parse_parameters' order; the operations here check the object's state, as
 * MYSQLI_FETCH_RESOURCE does, and do the rest.
 */
public final class MysqlCore {
    private MysqlCore() {
    }

    /** mysqli_report() flags. */
    static final long REPORT_ERROR = 1, REPORT_STRICT = 2, REPORT_INDEX = 4;
    /** The mode every request starts with (PHP_RINIT_FUNCTION(mysqli)). */
    static final long DEFAULT_REPORT = REPORT_ERROR | REPORT_STRICT;

    /** MYSQLI_STATUS_*: a link made by mysqli_init() is INITIALIZED until it connects. */
    static final int INITIALIZED = 1, VALID = 2;

    /** mysqlnd's connection states (the ones mysqli can observe). */
    static final int READY = 0, FETCHING_DATA = 1, NEXT_RESULT_PENDING = 2, QUIT_SENT = 3;

    /** mysqlnd's client errors. */
    static final int CR_CONNECTION_ERROR = 2002, CR_SERVER_GONE = 2006, CR_OUT_OF_SYNC = 2014,
            CR_CANT_FIND_CHARSET = 2019, CR_NO_PREPARE_STMT = 2030, CR_PARAMS_NOT_BOUND = 2031,
            CR_INVALID_PARAMETER_NO = 2034, CR_INVALID_BUFFER_USE = 2035, CR_NOT_IMPLEMENTED = 2054;
    static final String OUT_OF_SYNC = "Commands out of sync; you can't run this command now";
    static final String SERVER_GONE = "MySQL server has gone away";
    static final String UNKNOWN_SQLSTATE = "HY000";

    /** MYSQLI_STORE_RESULT, MYSQLI_USE_RESULT, MYSQLI_ASYNC, MYSQLI_STORE_RESULT_COPY_DATA. */
    public static final long STORE_RESULT = 0, USE_RESULT = 1, ASYNC = 8, STORE_RESULT_COPY_DATA = 16;
    /** CLIENT_MULTI_STATEMENTS, CLIENT_MULTI_RESULTS, CLIENT_SSL. */
    public static final long CLIENT_SSL = 2048;
    private static final long CLIENT_MULTI_STATEMENTS = 65536, CLIENT_MULTI_RESULTS = 131072;

    /** mysqli_options() options mysqli knows (MYSQL_OPT_*, MYSQLND_OPT_*). */
    static final int OPT_CONNECT_TIMEOUT = 0, OPT_COMPRESS = 1, OPT_NAMED_PIPE = 2, INIT_COMMAND = 3,
            READ_DEFAULT_FILE = 4, READ_DEFAULT_GROUP = 5, SET_CHARSET_NAME = 7, OPT_LOCAL_INFILE = 8,
            OPT_PROTOCOL = 9, OPT_READ_TIMEOUT = 11, OPT_WRITE_TIMEOUT = 12, OPT_SSL_VERIFY_SERVER_CERT = 21,
            OPT_CAN_HANDLE_EXPIRED_PASSWORDS = 37, SERVER_PUBLIC_KEY = 35, OPT_LOAD_DATA_LOCAL_DIR = 43,
            OPT_INT_AND_FLOAT_NATIVE = 201, OPT_NET_CMD_BUFFER_SIZE = 202, OPT_NET_READ_BUFFER_SIZE = 203;

    // ------------------------------------------------------------------ request state

    /**
     * A request's mysqli globals (MyG): the report mode, the last connection attempt's error (mysqli_connect_errno()),
     * and the links with an open connection, which the request's end closes.
     */
    public static final class State {
        public long report = DEFAULT_REPORT;
        long connectErrno;
        String connectError;
        final List<Link> open = new ArrayList<>();

        /** Whether a connection is open (a snapshot must not outlive it). */
        public boolean holdsHandles() {
            return !open.isEmpty();
        }

        /** PHP_RINIT_FUNCTION(mysqli): what a previous request left is closed, the report mode and errors reset. */
        public void restore() {
            close();
            report = DEFAULT_REPORT;
            connectErrno = 0;
            connectError = null;
        }

        /** Closes every open connection (the request's end). */
        public void close() {
            for (Link link : new ArrayList<>(open)) {
                link.disconnect();
            }
            open.clear();
        }
    }

    /** mysqlnd's error info: the last error and the list of those since it was last cleared (mysqli_error_list()). */
    static final class Errors {
        int errno;
        String sqlState = "";
        String message = "";
        final List<MysqlWire.Err> list = new ArrayList<>();

        /** SET_EMPTY_ERROR. */
        void clear() {
            errno = 0;
            sqlState = "";
            message = "";
            list.clear();
        }

        /** SET_CLIENT_ERROR: a code (0 clears), its SQLSTATE and message, appended to the list. */
        void set(int code, String state, String text) {
            if (code == 0) {
                clear();
                return;
            }
            errno = code;
            sqlState = state;
            message = text;
            list.add(new MysqlWire.Err(code, state, text));
        }

        void set(MysqlWire.Err err) {
            set(err.errno(), err.sqlState(), err.message());
        }

        /** mysql_sqlstate: "00000" without an error. */
        String sqlState() {
            return sqlState.isEmpty() ? "00000" : sqlState;
        }

        /** The error list as mysqli_error_list() returns it. */
        Object toArray(PhpHost host) {
            Object array = host.newArray(list.size());
            for (MysqlWire.Err err : list) {
                Object entry = host.newHash(3);
                host.putOwned(entry, host.string(bytes("errno")), (long) err.errno());
                host.putOwned(entry, host.string(bytes("sqlstate")), host.string(bytes(err.sqlState())));
                host.putOwned(entry, host.string(bytes("error")), host.string(bytes(err.message())));
                host.appendOwned(array, entry);
            }
            return array;
        }
    }

    /**
     * A mysqli object's state (MY_MYSQL with its mysqlnd connection): the options set before connecting, the
     * connection, its mysqlnd state, upsert status and error info. Closing it (mysqli_close(), the object's free,
     * the request's end) closes the connection.
     */
    public static final class Link implements AutoCloseable {
        final State state;
        final PhpHost host;
        /** The mysqli object (not counted: it owns this), null once freed. */
        Object object;
        /** MYSQLI_STATUS_*; 0 once closed (MYSQLI_CLEAR_RESOURCE). */
        int status = INITIALIZED;

        // mysqli_options()
        int connectTimeout = 60;
        int readTimeout = 86400;
        String charsetOption;
        final List<byte[]> initCommands = new ArrayList<>();
        boolean nativeTypes;

        // the connection
        MysqlWire.Transport transport;
        int connection = READY;
        String charset = "utf8mb4";
        String hostInfo = "";
        String serverVersion = "";
        long threadId;
        int serverStatus;
        /** mysqli's MYSQLI_ENABLE_MQ: multi-statements are switched on for the session. */
        boolean multiQuery;

        // the upsert status and the last result's header
        long affectedRows = -1;
        long insertId;
        int warnings;
        byte[] info;
        int fieldCount;
        boolean lastSelect;
        final Errors errors = new Errors();

        /** The replies of the last command not read yet (multi-statements, CALL), and the result set read last. */
        final ArrayDeque<byte[][]> replies = new ArrayDeque<>();
        MysqlWire.ResultSet current;
        /** What holds the wire while the connection is FETCHING_DATA: an unbuffered result or a statement. */
        Object owner;

        Link(State state, PhpHost host) {
            this.state = state;
            this.host = host;
        }

        boolean eofDeprecated() {
            return transport != null && transport.eofDeprecated();
        }

        /** The object is freed: its connection closes (mysqli_link_free_storage). */
        @Override
        public void close() {
            object = null;
            disconnect();
        }

        /** Closes the connection (COM_QUIT) if one is open. */
        void disconnect() {
            MysqlWire.Transport open = transport;
            transport = null;
            replies.clear();
            current = null;
            owner = null;
            if (open != null) {
                state.open.remove(this);
                open.close();
            }
        }
    }

    // ------------------------------------------------------------------ arguments

    /** An object argument of class mysqli (zpp "O"), or the TypeError naming the position. */
    public static Link link(PhpHost host, Object value, String function, int position, String name) {
        if (host.internal(value) instanceof Link link) {
            return link;
        }
        throw CoreArgs.typeError(host, function, position, name, "mysqli", value);
    }

    /** MYSQLI_FETCH_RESOURCE_CONN: the object is still open and at least at the status. */
    static void check(PhpHost host, Object object, Link link, int status) {
        if (link.status == 0) {
            throw host.error("Error", host.className(object) + " object is already closed");
        }
        if (link.status < status) {
            throw host.error("Error", host.className(object) + " object is not fully initialized");
        }
    }

    static byte[] bytes(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    static String text(byte[] b) {
        return new String(b, StandardCharsets.UTF_8);
    }

    /** A my_ulonglong as mysqli returns it: an int, -1 for (my_ulonglong) -1, a numeric string past PHP_INT_MAX. */
    static Object unsigned(PhpHost host, long value) {
        return value >= 0 || value == -1 ? (Object) value : host.string(bytes(Long.toUnsignedString(value)));
    }

    // ------------------------------------------------------------------ reporting

    /** MYSQLI_REPORT_MYSQL_ERROR: the link's error, under MYSQLI_REPORT_ERROR. */
    static void report(PhpHost host, Link link, String function) {
        if ((link.state.report & REPORT_ERROR) != 0 && link.errors.errno != 0) {
            raise(host, link.state, function, link.errors.sqlState(), link.errors.errno, link.errors.message);
        }
    }

    /**
     * php_mysqli_throw_sql_exception: a mysqli_sql_exception under MYSQLI_REPORT_STRICT, else the warning
     * "(sqlstate/errno): message".
     */
    static void raise(PhpHost host, State state, String function, String sqlState, long errno, String message) {
        if ((state.report & REPORT_STRICT) == 0) {
            host.warning(function + "(): (" + sqlState + "/" + errno + "): " + message);
            return;
        }
        throw host.mysqliException(message, errno, sqlState);
    }

    /** php_mysqli_report_index: under MYSQLI_REPORT_INDEX, a query the server ran without a (good) index. */
    static void reportIndex(PhpHost host, State state, String function, byte[] query, int status) {
        if ((state.report & REPORT_INDEX) == 0) {
            return;
        }
        String index = (status & MysqlWire.SERVER_QUERY_NO_GOOD_INDEX_USED) != 0 ? "Bad index"
                : (status & MysqlWire.SERVER_QUERY_NO_INDEX_USED) != 0 ? "No index" : null;
        if (index != null) {
            raise(host, state, function, "00000", 0, index + " used in query/prepared statement " + text(query));
        }
    }

    // ------------------------------------------------------------------ properties

    /**
     * The mysqli properties PHP's read handlers give in the link's state (mysqli_prop.c), written into the
     * object after each operation: an open link shows all, a link not connected yet only the client's, the last
     * connection attempt's and its error, a closed one the client's and the connection attempt's.
     */
    static void refresh(PhpHost host, Link link) {
        Object object = link.object;
        if (object == null) {
            return;
        }
        State state = link.state;
        set(host, object, "affected_rows", link.status == VALID ? unsigned(host, link.affectedRows) : null);
        set(host, object, "client_info", host.string(bytes(clientInfo())));
        set(host, object, "client_version", clientVersion());
        set(host, object, "connect_errno", state.connectErrno);
        set(host, object, "connect_error", state.connectError == null ? host.nil()
                : host.string(bytes(state.connectError)));
        if (link.status == 0) {
            return;
        }
        set(host, object, "errno", (long) link.errors.errno);
        set(host, object, "error", host.string(bytes(link.errors.message)));
        if (link.status != VALID) {
            return;
        }
        set(host, object, "error_list", link.errors.toArray(host));
        set(host, object, "field_count", (long) link.fieldCount);
        set(host, object, "host_info", host.string(bytes(link.hostInfo)));
        set(host, object, "info", link.info == null ? host.nil() : host.string(link.info.clone()));
        set(host, object, "insert_id", unsigned(host, link.insertId));
        set(host, object, "server_info", host.string(bytes(link.serverVersion)));
        set(host, object, "server_version", serverVersion(link.serverVersion));
        set(host, object, "sqlstate", host.string(bytes(link.errors.sqlState())));
        set(host, object, "protocol_version", 10L);
        set(host, object, "thread_id", link.threadId);
        set(host, object, "warning_count", (long) link.warnings);
    }

    /** Writes a property (an owned value); null skips it (the property is not readable in this state). */
    static void set(PhpHost host, Object object, String name, Object owned) {
        if (owned != null) {
            host.setPropertyOwned(object, host.string(bytes(name)), owned);
        }
    }

    /** mysqli_get_client_info(): mysqlnd's version string, the PHP version it shipped with. */
    static String clientInfo() {
        return "mysqlnd " + CoreConstants.PHP_VERSION;
    }

    /** mysqli_get_client_version(): MYSQL_VERSION_ID of mysqlnd (the PHP version as 80512). */
    public static long clientVersion() {
        String[] parts = CoreConstants.PHP_VERSION.split("\\.");
        return Long.parseLong(parts[0]) * 10000 + Long.parseLong(parts[1]) * 100 + Long.parseLong(parts[2]);
    }

    /** mysqlnd_conn_data::get_server_version: major * 10000 + minor * 100 + patch of the version string. */
    static long serverVersion(String version) {
        long[] parts = new long[3];
        int at = 0;
        for (int i = 0; i < 3; i++) {
            long value = 0;
            while (at < version.length() && Character.isDigit(version.charAt(at))) {
                value = value * 10 + (version.charAt(at++) - '0');
            }
            parts[i] = value;
            at++;
        }
        return parts[0] * 10000 + parts[1] * 100 + parts[2];
    }

    // ------------------------------------------------------------------ connecting

    /** mysqli_init(): an unconnected link (MYSQLI_STATUS_INITIALIZED). */
    public static Object init(PhpHost host) {
        Link link = new Link(host.state().mysqli, host);
        Object object = host.newInternalObject("mysqli", link);
        link.object = object;
        refresh(host, link);
        return object;
    }

    /**
     * mysqli_connect(): a new link connected as mysqli_real_connect() connects one, or false (the error goes to
     * mysqli_connect_error()).
     */
    public static Object connect(PhpHost host, byte[] hostname, byte[] user, byte[] password, byte[] database,
                                 Long port, byte[] socket, String function) {
        Link link = new Link(host.state().mysqli, host);
        if (!connect(host, link, hostname, user, password, database, port, socket, CLIENT_MULTI_RESULTS, function)) {
            return Boolean.FALSE;
        }
        Object object = host.newInternalObject("mysqli", link);
        link.object = object;
        refresh(host, link);
        return object;
    }

    /** mysqli_real_connect(): connects a link made by mysqli_init() (a connected one is closed first). */
    public static boolean realConnect(PhpHost host, Object object, Link link, byte[] hostname, byte[] user,
                                      byte[] password, byte[] database, Long port, byte[] socket, long flags,
                                      String function) {
        check(host, object, link, INITIALIZED);
        try {
            if (link.status > INITIALIZED) {
                link.disconnect();
                link.status = INITIALIZED;
            }
            return connect(host, link, hostname, user, password, database, port, socket,
                    (flags | CLIENT_MULTI_RESULTS) & ~CLIENT_MULTI_STATEMENTS, function);
        } finally {
            refresh(host, link);
        }
    }

    /** mysqli_common_connect: the php.ini defaults for what was not given, then mysqlnd_connect. */
    private static boolean connect(PhpHost host, Link link, byte[] hostname, byte[] user, byte[] password,
                                   byte[] database, Long port, byte[] socket, long flags, String function) {
        State state = link.state;
        String socketPath = socket == null || socket.length == 0 ? ini(host, "mysqli.default_socket", "")
                : text(socket);
        long portNumber = port == null || port == 0 ? iniLong(ini(host, "mysqli.default_port", "3306")) : port;
        byte[] pw = password != null ? password : bytes(ini(host, "mysqli.default_pw", ""));
        byte[] username = user != null ? user : bytes(ini(host, "mysqli.default_user", ""));
        String name = hostname == null || hostname.length == 0 ? ini(host, "mysqli.default_host", "")
                : new String(hostname, StandardCharsets.ISO_8859_1);
        if (name.length() > 2 && name.regionMatches(true, 0, "p:", 0, 2)) {
            // a persistent link: one request's, so a fresh connection
            name = name.substring(2);
        }
        if (name.isEmpty()) {
            name = "localhost";
        }
        boolean unix = name.equalsIgnoreCase("localhost");
        String path = socketPath.isEmpty() ? "/tmp/mysql.sock" : socketPath;
        // mysqlnd's port is an unsigned int, written into "tcp://host:%u"; the stream layer's parse_port takes 0-65535
        long tcpPort = portNumber == 0 ? 3306 : portNumber & 0xFFFFFFFFL;
        MysqlWire.Connect target = new MysqlWire.Connect(name, (int) Math.min(tcpPort, 65535),
                unix ? path : null, username, pw, database == null ? new byte[0] : database, flags,
                link.connectTimeout, link.readTimeout);
        link.errors.clear();
        try {
            if (!unix && tcpPort > 65535) {
                String message = "Failed to parse port of address \"" + name + ":" + tcpPort + "\"";
                throw new MysqlWire.ConnectFailure(CR_CONNECTION_ERROR, "HY000", message, null);
            }
            open(host, link, target);
        } catch (MysqlWire.ConnectFailure failure) {
            state.connectErrno = failure.errno;
            state.connectError = failure.getMessage().isEmpty() ? null : failure.getMessage();
            link.errors.set(failure.errno, failure.sqlState, failure.getMessage());
            if (failure.warning != null) {
                host.warning(function + "(): " + failure.warning);
            }
            raise(host, state, function, failure.sqlState, failure.errno, failure.getMessage());
            return false;
        }
        state.connectErrno = 0;
        state.connectError = null;
        link.hostInfo = unix ? "Localhost via UNIX socket" : name + " via TCP/IP";
        link.status = VALID;
        link.multiQuery = false;
        return true;
    }

    /** php.ini's mysqli setting, or php-cli's default where the runtime doesn't model it. */
    private static String ini(PhpHost host, String name, String fallback) {
        String value = host.ini(name);
        return value == null ? fallback : value;
    }

    /** mysqlnd_connect: the transport, the session's character set and the init commands. */
    private static void open(PhpHost host, Link link, MysqlWire.Connect target) throws MysqlWire.ConnectFailure {
        String charset = link.charsetOption != null ? link.charsetOption : "utf8mb4";
        if (MysqlCharsets.find(charset) == null) {
            throw new MysqlWire.ConnectFailure(CR_CANT_FIND_CHARSET, UNKNOWN_SQLSTATE,
                    "Invalid character set was provided", null);
        }
        MysqlWire.Transport transport;
        try {
            transport = MysqlDriver.open(target);
        } catch (LinkageError e) {
            throw new MysqlWire.ConnectFailure(CR_CONNECTION_ERROR, UNKNOWN_SQLSTATE,
                    "MariaDB Connector/J (org.mariadb.jdbc) is not on the class path", null);
        }
        link.transport = transport;
        link.state.open.add(link);
        link.connection = READY;
        link.serverVersion = transport.serverVersion();
        link.threadId = transport.threadId();
        link.serverStatus = transport.serverStatus();
        link.charset = Ascii.lower(charset);
        link.affectedRows = 0;
        link.insertId = 0;
        link.warnings = 0;
        link.info = null;
        link.fieldCount = 0;
        List<byte[]> commands = new ArrayList<>();
        if (link.charsetOption != null) {
            commands.add(bytes("SET NAMES " + charset));
        }
        commands.addAll(link.initCommands);
        for (byte[] command : commands) {
            if (!internalQuery(link, command)) {
                MysqlWire.Err err = new MysqlWire.Err(link.errors.errno, link.errors.sqlState(), link.errors.message);
                link.disconnect();
                throw new MysqlWire.ConnectFailure(err.errno(), err.sqlState(), err.message(), null);
            }
            while (nextResult(link)) {
                discard(link);
            }
        }
    }

    /** mysqli_close(): the connection closes; the object can't be used any more. */
    public static boolean close(PhpHost host, Object object, Link link) {
        check(host, object, link, INITIALIZED);
        link.disconnect();
        // mysqlnd's send_close: COM_QUIT sent; a statement still holding the connection gets CR_SERVER_GONE_ERROR
        link.connection = QUIT_SENT;
        link.status = 0;
        refresh(host, link);
        return true;
    }

    // ------------------------------------------------------------------ commands

    /**
     * mysqlnd's send_command: in any state but READY the command is refused (CR_COMMANDS_OUT_OF_SYNC, or
     * CR_SERVER_GONE_ERROR once the connection is lost); otherwise the error and affected rows are reset and the
     * command sent. The replies are returned, or null on failure.
     */
    static List<byte[][]> send(Link link, byte[] payload, MysqlWire.Reply reply) {
        if (link.connection != READY || link.transport == null) {
            if (link.connection == QUIT_SENT || link.transport == null) {
                link.errors.set(CR_SERVER_GONE, UNKNOWN_SQLSTATE, SERVER_GONE);
            } else {
                link.errors.set(CR_OUT_OF_SYNC, UNKNOWN_SQLSTATE, OUT_OF_SYNC);
            }
            return null;
        }
        link.affectedRows = -1;
        link.errors.clear();
        try {
            return link.transport.command(payload, reply);
        } catch (MysqlWire.Gone gone) {
            lost(link);
            return null;
        }
    }

    /** The connection was lost mid-command: CR_SERVER_GONE_ERROR, and every later command too. */
    static void lost(Link link) {
        link.errors.set(CR_SERVER_GONE, UNKNOWN_SQLSTATE, SERVER_GONE);
        link.disconnect();
        link.connection = QUIT_SENT;
    }

    /** mysqlnd_conn_data::query (send_query + reap_query): COM_QUERY and the first result's header. */
    static boolean query(Link link, byte[] sql) {
        List<byte[][]> replies = send(link, MysqlWire.command(MysqlWire.COM_QUERY, sql), MysqlWire.Reply.RESULTS);
        if (replies == null) {
            return false;
        }
        link.replies.clear();
        link.replies.addAll(replies);
        return header(link);
    }

    /**
     * mysqlnd_query_read_result_set_header: the next reply. An OK sets the upsert status and info; an ERR the
     * error (no more results); a result set's header makes the connection FETCHING_DATA.
     */
    static boolean header(Link link) {
        link.affectedRows = -1;
        byte[][] packets = link.replies.poll();
        if (packets == null) {
            lost(link);
            return false;
        }
        Object reply = MysqlWire.reply(packets, link.eofDeprecated());
        if (reply instanceof MysqlWire.Err err) {
            link.serverStatus &= ~MysqlWire.SERVER_MORE_RESULTS_EXISTS;
            link.errors.set(err);
            link.connection = READY;
            link.replies.clear();
            return false;
        }
        link.errors.errno = 0;
        if (reply instanceof MysqlWire.Ok ok) {
            link.lastSelect = false;
            link.fieldCount = 0;
            upsert(link, ok);
            link.info = ok.info().length == 0 ? null : ok.info();
            link.connection = (ok.status() & MysqlWire.SERVER_MORE_RESULTS_EXISTS) != 0 ? NEXT_RESULT_PENDING : READY;
            return true;
        }
        MysqlWire.ResultSet set = (MysqlWire.ResultSet) reply;
        link.info = null;
        upsert(link, new MysqlWire.Ok(-1, 0, set.head().status(), set.head().warnings(), null));
        link.lastSelect = true;
        link.fieldCount = set.fields().length;
        link.connection = FETCHING_DATA;
        link.current = set;
        return true;
    }

    /** UPSERT_STATUS_RESET and the OK packet's values. */
    static void upsert(Link link, MysqlWire.Ok ok) {
        link.affectedRows = ok.affectedRows();
        link.insertId = ok.insertId();
        link.warnings = ok.warnings();
        link.serverStatus = ok.status();
    }

    /**
     * A result set's end (its EOF, or the terminating OK): warnings and status; the connection READY, or
     * NEXT_RESULT_PENDING with more results.
     */
    static void ended(Link link, MysqlWire.Ok end) {
        link.warnings = end.warnings();
        link.serverStatus = end.status();
        link.connection = (end.status() & MysqlWire.SERVER_MORE_RESULTS_EXISTS) != 0 ? NEXT_RESULT_PENDING : READY;
        link.owner = null;
    }

    /** A result set that ended with an ERR: the error on the connection, which is READY again. */
    static void failed(Link link, MysqlWire.Err err) {
        link.errors.set(err);
        link.serverStatus &= ~MysqlWire.SERVER_MORE_RESULTS_EXISTS;
        link.connection = READY;
        link.replies.clear();
        link.owner = null;
    }

    /** mysqlnd_conn_data::next_result: the next result's header while NEXT_RESULT_PENDING. */
    static boolean nextResult(Link link) {
        link.errors.clear();
        if (link.connection != NEXT_RESULT_PENDING) {
            return false;
        }
        return header(link);
    }

    /** MYSQLI_DISABLE_MQ: multi-statements off again (COM_SET_OPTION) after mysqli_multi_query(). */
    private static void disableMultiQuery(Link link) {
        if (link.multiQuery) {
            option(link, 1);
            link.multiQuery = false;
        }
    }

    /** mysql_set_server_option: COM_SET_OPTION, an EOF (or OK) or ERR back. */
    private static boolean option(Link link, int option) {
        List<byte[][]> replies = send(link, MysqlWire.setOption(option), MysqlWire.Reply.SINGLE);
        if (replies == null) {
            return false;
        }
        Object reply = MysqlWire.single(replies.get(0)[0], link.eofDeprecated());
        if (reply instanceof MysqlWire.Err err) {
            link.errors.set(err);
            link.affectedRows = -1;
            return false;
        }
        return true;
    }

    /**
     * A command answered by one OK or ERR (COM_INIT_DB, COM_PING): send_command_handle_OK ignoring the upsert
     * status (only the info is kept), then affected rows -1 as libmysql reports them.
     */
    private static boolean simple(Link link, byte[] payload) {
        List<byte[][]> replies = send(link, payload, MysqlWire.Reply.SINGLE);
        boolean ok = false;
        if (replies != null) {
            Object reply = MysqlWire.single(replies.get(0)[0], link.eofDeprecated());
            if (reply instanceof MysqlWire.Err err) {
                link.errors.set(err);
                link.serverStatus &= ~MysqlWire.SERVER_MORE_RESULTS_EXISTS;
            } else {
                byte[] info = ((MysqlWire.Ok) reply).info();
                link.info = info.length == 0 ? null : info;
                ok = true;
            }
        }
        link.affectedRows = -1;
        return ok;
    }

    // ------------------------------------------------------------------ queries

    /**
     * mysqli_query(): the query's result set as a mysqli_result (stored, or unbuffered under MYSQLI_USE_RESULT),
     * true for a statement without one, false on an error (reported by mysqli_report()'s mode).
     */
    public static Object query(PhpHost host, Object object, Link link, byte[] sql, long mode, String function) {
        if (sql.length == 0) {
            throw CoreArgs.valueError(host, function, 2, "query", "must not be empty");
        }
        if ((mode & ~ASYNC) != USE_RESULT && STORE_RESULT != (mode & ~(ASYNC | STORE_RESULT_COPY_DATA))) {
            throw CoreArgs.valueError(host, function, 3, "result_mode", "must be either MYSQLI_USE_RESULT or "
                    + "MYSQLI_STORE_RESULT with MYSQLI_ASYNC as an optional bitmask flag");
        }
        check(host, object, link, VALID);
        try {
            disableMultiQuery(link);
            if (!query(link, sql)) {
                report(host, link, function);
                return Boolean.FALSE;
            }
            if (link.fieldCount == 0) {
                reportIndex(host, link.state, function, sql, link.serverStatus);
                return Boolean.TRUE;
            }
            Object result = (mode & ~(ASYNC | STORE_RESULT_COPY_DATA)) == USE_RESULT ? MysqlResult.use(host, link)
                    : MysqlResult.store(host, link);
            if (result == null) {
                report(host, link, function);
                return Boolean.FALSE;
            }
            reportIndex(host, link.state, function, sql, link.serverStatus);
            return result;
        } finally {
            refresh(host, link);
        }
    }

    /** mysqli_real_query(): runs the query, its result (if any) for mysqli_store_result()/mysqli_use_result(). */
    public static boolean realQuery(PhpHost host, Object object, Link link, byte[] sql, String function) {
        check(host, object, link, VALID);
        try {
            disableMultiQuery(link);
            if (!query(link, sql)) {
                report(host, link, function);
                return false;
            }
            if (link.fieldCount == 0) {
                reportIndex(host, link.state, function, sql, link.serverStatus);
            }
            return true;
        } finally {
            refresh(host, link);
        }
    }

    /** mysqli_multi_query(): multi-statements on (MYSQLI_ENABLE_MQ), then the queries; false on the first's error. */
    public static boolean multiQuery(PhpHost host, Object object, Link link, byte[] sql, String function) {
        check(host, object, link, VALID);
        try {
            if (!link.multiQuery) {
                option(link, 0);
                link.multiQuery = true;
            }
            if (!query(link, sql)) {
                // the error survives the COM_SET_OPTION that switches multi-statements off again; a
                // mysqli_sql_exception is pending meanwhile (php-src goes on after throwing)
                Errors saved = new Errors();
                saved.errno = link.errors.errno;
                saved.sqlState = link.errors.sqlState;
                saved.message = link.errors.message;
                saved.list.addAll(link.errors.list);
                link.errors.list.clear();
                RuntimeException pending = null;
                try {
                    report(host, link, function);
                } catch (RuntimeException e) {
                    pending = e;
                }
                disableMultiQuery(link);
                link.errors.clear();
                link.errors.errno = saved.errno;
                link.errors.sqlState = saved.sqlState;
                link.errors.message = saved.message;
                link.errors.list.addAll(saved.list);
                if (pending != null) {
                    throw pending;
                }
                return false;
            }
            return true;
        } finally {
            refresh(host, link);
        }
    }

    /** mysqli_store_result(): the pending result set, stored; false (unreported without an error) without one. */
    public static Object storeResult(PhpHost host, Object object, Link link, String function) {
        check(host, object, link, VALID);
        try {
            Object result = MysqlResult.store(host, link);
            if (result == null) {
                report(host, link, function);
                return Boolean.FALSE;
            }
            reportIndex(host, link.state, function, bytes("from previous query"), link.serverStatus);
            return result;
        } finally {
            refresh(host, link);
        }
    }

    /** mysqli_use_result(): the pending result set, unbuffered. */
    public static Object useResult(PhpHost host, Object object, Link link, String function) {
        check(host, object, link, VALID);
        try {
            Object result = MysqlResult.use(host, link);
            if (result == null) {
                report(host, link, function);
                return Boolean.FALSE;
            }
            reportIndex(host, link.state, function, bytes("from previous query"), link.serverStatus);
            return result;
        } finally {
            refresh(host, link);
        }
    }

    /** mysqli_more_results(): SERVER_MORE_RESULTS_EXISTS in the last status. */
    public static boolean moreResults(PhpHost host, Object object, Link link) {
        check(host, object, link, VALID);
        return (link.serverStatus & MysqlWire.SERVER_MORE_RESULTS_EXISTS) != 0;
    }

    /** mysqli_next_result(): the next result's header; false (an error reported) when there's none or it failed. */
    public static boolean nextResult(PhpHost host, Object object, Link link, String function) {
        check(host, object, link, VALID);
        try {
            if (!nextResult(link)) {
                report(host, link, function);
                return false;
            }
            return true;
        } finally {
            refresh(host, link);
        }
    }

    // ------------------------------------------------------------------ the session

    /** mysqli_real_escape_string(): escaped for the link's character set (and NO_BACKSLASH_ESCAPES). */
    public static Object escape(PhpHost host, Object object, Link link, byte[] input) {
        check(host, object, link, VALID);
        MysqlCharsets.Encoding charset = MysqlCharsets.find(link.charset);
        boolean quotes = (link.serverStatus & MysqlWire.SERVER_STATUS_NO_BACKSLASH_ESCAPES) != 0;
        return host.string(quotes ? MysqlCharsets.escapeQuotes(charset, input)
                : MysqlCharsets.escapeSlashes(charset, input));
    }

    /**
     * mysqli_set_charset(): SET NAMES, and the charset escaping follows; a name mysqlnd doesn't know fails
     * (CR_CANT_FIND_CHARSET) before anything is sent.
     */
    public static boolean setCharset(PhpHost host, Object object, Link link, byte[] name, String function) {
        check(host, object, link, VALID);
        try {
            String charset = new String(name, StandardCharsets.ISO_8859_1);
            MysqlCharsets.Encoding encoding = MysqlCharsets.find(charset);
            if (encoding == null) {
                link.errors.set(CR_CANT_FIND_CHARSET, UNKNOWN_SQLSTATE, "Invalid character set was provided");
                report(host, link, function);
                return false;
            }
            if (!internalQuery(link, bytes("SET NAMES " + charset)) || link.errors.errno != 0) {
                report(host, link, function);
                return false;
            }
            link.charset = Ascii.lower(charset);
            return true;
        } finally {
            refresh(host, link);
        }
    }

    /** A query mysqlnd runs itself (SET NAMES, START TRANSACTION, ...): its result, if any, is not kept. */
    private static boolean internalQuery(Link link, byte[] sql) {
        return query(link, sql) && discard(link);
    }

    /** The result set a header left pending, read and dropped (mysqlnd frees an unbuffered result). */
    private static boolean discard(Link link) {
        MysqlWire.ResultSet set = link.current;
        if (set == null) {
            return true;
        }
        link.current = null;
        if (set.end() instanceof MysqlWire.Err err) {
            failed(link, err);
            return false;
        }
        ended(link, (MysqlWire.Ok) set.end());
        return true;
    }

    /** mysqli_character_set_name(): the link's charset (mysqlnd's name for it). */
    public static Object characterSetName(PhpHost host, Object object, Link link) {
        check(host, object, link, VALID);
        return host.string(bytes(link.charset));
    }

    /** mysqli_select_db(): COM_INIT_DB. */
    public static boolean selectDb(PhpHost host, Object object, Link link, byte[] database, String function) {
        check(host, object, link, VALID);
        try {
            if (!simple(link, MysqlWire.command(MysqlWire.COM_INIT_DB, database))) {
                report(host, link, function);
                return false;
            }
            return true;
        } finally {
            refresh(host, link);
        }
    }

    /** mysqli_ping(): COM_PING; the error, if any, reported. */
    public static boolean ping(PhpHost host, Object object, Link link, String function) {
        check(host, object, link, VALID);
        try {
            boolean ok = simple(link, new byte[] {MysqlWire.COM_PING});
            report(host, link, function);
            return ok;
        } finally {
            refresh(host, link);
        }
    }

    /** mysqli_autocommit(): SET AUTOCOMMIT. */
    public static boolean autocommit(PhpHost host, Object object, Link link, boolean on, String function) {
        check(host, object, link, VALID);
        return transaction(host, link, bytes(on ? "SET AUTOCOMMIT=1" : "SET AUTOCOMMIT=0"), function);
    }

    /** mysqli_begin_transaction(): START TRANSACTION with the flags' characteristics and the name as a comment. */
    public static boolean beginTransaction(PhpHost host, Object object, Link link, long flags, byte[] name,
                                           String function) {
        check(host, object, link, VALID);
        if (flags < 0) {
            throw CoreArgs.valueError(host, function, 2, "flags", "must be one of the MYSQLI_TRANS_* constants");
        }
        if (name != null && name.length == 0) {
            throw CoreArgs.valueError(host, function, 3, "name", "must not be empty");
        }
        StringBuilder mode = new StringBuilder();
        if ((flags & 1) != 0) {
            mode.append("WITH CONSISTENT SNAPSHOT");
        }
        // MYSQLI_TRANS_START_WITH_CONSISTENT_SNAPSHOT 1, _READ_WRITE 2, _READ_ONLY 4
        if ((flags & 2) != 0) {
            mode.append(mode.isEmpty() ? "" : ", ").append("READ WRITE");
        } else if ((flags & 4) != 0) {
            mode.append(mode.isEmpty() ? "" : ", ").append("READ ONLY");
        }
        String sql = "START TRANSACTION" + transactionName(host, name, function) + " " + mode;
        return transaction(host, link, bytes(sql), function);
    }

    /** mysqli_commit() / mysqli_rollback(): COMMIT or ROLLBACK with the name as a comment and the flags' options. */
    public static boolean endTransaction(PhpHost host, Object object, Link link, boolean commit, long flags,
                                         byte[] name, String function) {
        check(host, object, link, VALID);
        StringBuilder options = new StringBuilder();
        if ((flags & 1) != 0 && (flags & 2) == 0) {
            options.append("AND CHAIN");
        } else if ((flags & 2) != 0 && (flags & 1) == 0) {
            options.append("AND NO CHAIN");
        }
        if ((flags & 4) != 0 && (flags & 8) == 0) {
            options.append(options.isEmpty() ? "" : " ").append("RELEASE");
        } else if ((flags & 8) != 0 && (flags & 4) == 0) {
            options.append(options.isEmpty() ? "" : " ").append("NO RELEASE");
        }
        String sql = (commit ? "COMMIT" : "ROLLBACK") + transactionName(host, name, function) + " " + options;
        return transaction(host, link, bytes(sql), function);
    }

    /**
     * zend_ini_parse_quantity of an OnUpdateLong directive (mysqli.default_port): its value without the warnings
     * (ini_set gave them). Leading digits in base 10 (or 0x, 0o, 0b), a k, m or g multiplier, and what php-src
     * makes of the rest: 0 without digits, the digits before an unknown multiplier, the overflow wrapped.
     */
    static long iniLong(String value) {
        int start = 0;
        int end = value.length();
        while (start < end && " \t\n\r\u000B\f".indexOf(value.charAt(start)) >= 0) {
            start++;
        }
        while (end > start && " \t\n\r\u000B\f".indexOf(value.charAt(end - 1)) >= 0) {
            end--;
        }
        if (start == end) {
            return 0;
        }
        boolean negative = false;
        int digits = start;
        if (value.charAt(digits) == '+' || value.charAt(digits) == '-') {
            negative = value.charAt(digits) == '-';
            digits++;
        }
        if (digits >= end || !Character.isDigit(value.charAt(digits)) || value.charAt(digits) > '9') {
            return 0;
        }
        // ZEND_STRTOUL's base 0 reads a leading 0 as octal; 0x, 0o and 0b are taken off first
        int base = value.charAt(digits) == '0' ? 8 : 10;
        if (value.charAt(digits) == '0' && (digits + 1 >= end || !(value.charAt(digits + 1) >= '0'
                && value.charAt(digits + 1) <= '9'))) {
            if (digits + 1 == end) {
                return 0;
            }
            int prefixed = switch (value.charAt(digits + 1)) {
                case 'g', 'G', 'm', 'M', 'k', 'K' -> 0;
                case 'x', 'X' -> 16;
                case 'o', 'O' -> 8;
                case 'b', 'B' -> 2;
                default -> -1;
            };
            if (prefixed < 0) {
                return 0; // an invalid prefix
            }
            if (prefixed > 0) {
                base = prefixed;
                digits += 2;
                if (digits == end || Character.digit(value.charAt(digits), base) < 0) {
                    return 0; // no digits after the base prefix
                }
            }
        }
        // ZEND_STRTOUL: ERANGE saturates at ULONG_MAX
        long result = 0;
        boolean overflow = false;
        int at = digits;
        while (at < end && Character.digit(value.charAt(at), base) >= 0 && value.charAt(at) < 128) {
            int digit = Character.digit(value.charAt(at), base);
            if (Long.compareUnsigned(result, Long.divideUnsigned(-1L - digit, base)) > 0) {
                overflow = true;
            }
            result = result * base + digit;
            at++;
        }
        if (overflow) {
            result = -1L;
        } else if (negative && result >= 0) {
            result = -result; // one past ZEND_LONG_MAX stays as it is (the overflow php-src warned of at ini_set)
        }
        while (at < end && " \t\n\r\u000B\f".indexOf(value.charAt(at)) >= 0) {
            at++;
        }
        if (at == end) {
            return result;
        }
        long factor = switch (value.charAt(end - 1)) {
            case 'g', 'G' -> 1L << 30;
            case 'm', 'M' -> 1L << 20;
            case 'k', 'K' -> 1L << 10;
            default -> 1;
        };
        return result * factor;
    }

    /**
     * mysqli_savepoint() / mysqli_release_savepoint(): SAVEPOINT / RELEASE SAVEPOINT `name`, the name up to its first
     * NUL byte (mysqlnd formats it with %s).
     */
    public static boolean savepoint(PhpHost host, Object object, Link link, byte[] name, boolean release,
                                    String function) {
        check(host, object, link, VALID);
        if (name.length == 0) {
            throw CoreArgs.valueError(host, function, 2, "name", "must not be empty");
        }
        for (int i = 0; i < name.length; i++) {
            if (name[i] == 0) {
                name = Arrays.copyOf(name, i);
                break;
            }
        }
        byte[] prefix = bytes(release ? "RELEASE SAVEPOINT `" : "SAVEPOINT `");
        byte[] sql = Arrays.copyOf(prefix, prefix.length + name.length + 1);
        System.arraycopy(name, 0, sql, prefix.length, name.length);
        sql[sql.length - 1] = '`';
        return transaction(host, link, sql, function);
    }

    /** mysqlnd_escape_string_for_tx_name_in_comment: " /*name*&#47;" with only [0-9A-Za-z-_ =] kept. */
    private static String transactionName(PhpHost host, byte[] name, String function) {
        if (name == null) {
            return "";
        }
        StringBuilder out = new StringBuilder(" /*");
        boolean warned = false;
        for (byte b : name) {
            if (b == 0) {
                break;
            }
            if (b >= '0' && b <= '9' || b >= 'a' && b <= 'z' || b >= 'A' && b <= 'Z' || b == '-' || b == '_'
                    || b == ' ' || b == '=') {
                out.append((char) b);
            } else if (!warned) {
                host.warning(function + "(): Transaction name has been truncated, since it can only contain the "
                        + "A-Z, a-z, 0-9, \"\\\", \"-\", \"_\", and \"=\" characters");
                warned = true;
            }
        }
        return out.append("*/").toString();
    }

    private static boolean transaction(PhpHost host, Link link, byte[] sql, String function) {
        try {
            if (!internalQuery(link, sql)) {
                report(host, link, function);
                return false;
            }
            return true;
        } finally {
            refresh(host, link);
        }
    }

    /**
     * mysqli_options(): an option set before connecting (MYSQL_OPT_*, the value converted to the option's type);
     * an option mysqli doesn't know is false.
     */
    public static boolean options(PhpHost host, Object object, Link link, long option, Object value) {
        check(host, object, link, INITIALIZED);
        int kind = optionType(option);
        if (kind == 0) {
            return false;
        }
        if (kind == 1) {
            long number = value instanceof Long n ? n : host.toLong(value);
            int n = (int) number;
            switch ((int) option) {
                case OPT_CONNECT_TIMEOUT -> link.connectTimeout = n;
                case OPT_READ_TIMEOUT -> link.readTimeout = n;
                case OPT_INT_AND_FLOAT_NATIVE -> link.nativeTypes = n != 0;
                default -> {
                    // accepted as mysqlnd accepts them; nothing here depends on them
                }
            }
            return true;
        }
        byte[] text = host.isString(value) ? host.bytes(value) : host.toBytes(value);
        if (option == INIT_COMMAND) {
            link.initCommands.add(text.clone());
        } else if (option == SET_CHARSET_NAME) {
            link.charsetOption = new String(text, StandardCharsets.ISO_8859_1);
        }
        return true;
    }

    /** mysqli_options_get_option_zval_type: 1 for an int option, 2 for a string one, 0 for an unknown one. */
    private static int optionType(long option) {
        return switch ((int) option) {
            case OPT_NET_CMD_BUFFER_SIZE, OPT_NET_READ_BUFFER_SIZE, OPT_INT_AND_FLOAT_NATIVE, OPT_CONNECT_TIMEOUT,
                 OPT_LOCAL_INFILE, OPT_NAMED_PIPE, OPT_PROTOCOL, OPT_READ_TIMEOUT, OPT_WRITE_TIMEOUT,
                 OPT_SSL_VERIFY_SERVER_CERT, OPT_COMPRESS, OPT_CAN_HANDLE_EXPIRED_PASSWORDS ->
                    option == (int) option ? 1 : 0;
            case READ_DEFAULT_FILE, READ_DEFAULT_GROUP, INIT_COMMAND, SET_CHARSET_NAME, SERVER_PUBLIC_KEY,
                 OPT_LOAD_DATA_LOCAL_DIR -> option == (int) option ? 2 : 0;
            default -> 0;
        };
    }

    // ------------------------------------------------------------------ what the link reports

    /** mysqli_report(): the request's report mode. */
    public static boolean report(PhpHost host, long flags) {
        host.state().mysqli.report = flags;
        return true;
    }

    /** mysqli_connect_errno(). */
    public static long connectErrno(PhpHost host) {
        return host.state().mysqli.connectErrno;
    }

    /** mysqli_connect_error(): the last connection attempt's message, or null. */
    public static Object connectError(PhpHost host) {
        String message = host.state().mysqli.connectError;
        return message == null ? host.nil() : host.string(bytes(message));
    }

    /** What mysqli_errno(), mysqli_error(), ... read from a link. */
    public enum Info {
        ERRNO, ERROR, SQLSTATE, ERROR_LIST, AFFECTED_ROWS, INSERT_ID, FIELD_COUNT, INFO, WARNING_COUNT,
        SERVER_INFO, SERVER_VERSION, HOST_INFO, PROTO_INFO, THREAD_ID
    }

    /** One of the link's values (MYSQLI_STATUS_VALID needed for all of them). */
    public static Object info(PhpHost host, Object object, Link link, Info what) {
        check(host, object, link, VALID);
        return switch (what) {
            case ERRNO -> (long) link.errors.errno;
            case ERROR -> host.string(bytes(link.errors.message));
            case SQLSTATE -> host.string(bytes(link.errors.sqlState()));
            case ERROR_LIST -> link.errors.toArray(host);
            case AFFECTED_ROWS -> unsigned(host, link.affectedRows);
            case INSERT_ID -> unsigned(host, link.insertId);
            case FIELD_COUNT -> (long) link.fieldCount;
            case INFO -> link.info == null ? host.nil() : host.string(link.info.clone());
            case WARNING_COUNT -> (long) link.warnings;
            case SERVER_INFO -> host.string(bytes(link.serverVersion));
            case SERVER_VERSION -> serverVersion(link.serverVersion);
            case HOST_INFO -> host.string(bytes(link.hostInfo));
            case PROTO_INFO -> 10L;
            case THREAD_ID -> link.threadId;
        };
    }

    /** mysqli_get_client_info(). */
    public static Object clientInfo(PhpHost host) {
        return host.string(bytes(clientInfo()));
    }
}
