package pl.codeloom.php.core;

import org.mariadb.jdbc.Configuration;
import org.mariadb.jdbc.Driver;
import org.mariadb.jdbc.client.Client;
import org.mariadb.jdbc.client.Completion;
import org.mariadb.jdbc.client.Context;
import org.mariadb.jdbc.client.ServerVersion;
import org.mariadb.jdbc.client.socket.Reader;
import org.mariadb.jdbc.client.socket.Writer;
import org.mariadb.jdbc.client.util.ClosableLock;
import org.mariadb.jdbc.export.ExceptionFactory;
import org.mariadb.jdbc.message.ClientMessage;
import org.mariadb.jdbc.util.ConfigurableSocketFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.NoRouteToHostException;
import java.net.Socket;
import java.net.SocketAddress;
import java.net.SocketTimeoutException;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.net.UnknownHostException;
import java.nio.channels.Channels;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * mysqlnd's transport on MariaDB Connector/J: the driver opens the socket (TCP, or a UNIX socket through
 * {@link UnixSockets}), authenticates and frames packets; {@link MysqlWire} composes the commands and parses the
 * replies. The connection is configured to leave the session as mysqlnd does (no FOUND_ROWS unless asked for, no
 * multi-statements, no LOCAL INFILE, the server's own sql_mode: the driver's CLIENT_IGNORE_SPACE would add
 * IGNORE_SPACE), and commands bypass the driver's statements and its lock: a connection belongs to one request,
 * run by one thread at a time.
 *
 * <p>The only class of the shared core that references the driver (and java.sql): it loads with the first
 * connection, so a runtime without the driver's jar fails that connection, not its startup.
 */
final class MysqlDriver implements MysqlWire.Transport {
    /** CLIENT_COMPRESS, CLIENT_FOUND_ROWS, CLIENT_INTERACTIVE, CLIENT_IGNORE_SPACE. */
    private static final long COMPRESS = 32, FOUND_ROWS = 2, INTERACTIVE = 1024, IGNORE_SPACE = 256;
    /** A database name the driver's URL carries as it is (others go by COM_INIT_DB after connecting). */
    private static final Pattern PLAIN_NAME = Pattern.compile("[A-Za-z0-9_$]+");
    private static final Pattern CONNECTION_PREFIX = Pattern.compile("^\\(conn=\\d+\\) ");

    private final org.mariadb.jdbc.Connection connection;
    private final Client client;
    private final Context context;

    private MysqlDriver(org.mariadb.jdbc.Connection connection) {
        this.connection = connection;
        this.client = connection.getClient();
        this.context = connection.getContext();
    }

    /** mysqlnd_connect's transport part: the TCP or UNIX socket connection and authentication. */
    static MysqlWire.Transport open(MysqlWire.Connect c) throws MysqlWire.ConnectFailure {
        String host = c.host();
        if (c.socket() == null) {
            try {
                // php_network_getaddresses, which names the host in its error
                host = InetAddress.getByName(host).getHostAddress();
            } catch (UnknownHostException e) {
                String message = "php_network_getaddresses: getaddrinfo for " + c.host()
                        + " failed: Name or service not known";
                throw new MysqlWire.ConnectFailure(2002, "HY000", message, message);
            }
        }
        String database = new String(c.database(), StandardCharsets.UTF_8);
        boolean plainDatabase = database.isEmpty() || PLAIN_NAME.matcher(database).matches();
        String address = host.contains(":") ? "[" + host + "]" : host;
        String url = "jdbc:mariadb://" + address + ":" + c.port() + "/" + (plainDatabase ? database : "");
        Properties options = new Properties();
        options.setProperty("user", new String(c.user(), StandardCharsets.UTF_8));
        options.setProperty("password", new String(c.password(), StandardCharsets.UTF_8));
        options.setProperty("useAffectedRows", Boolean.toString((c.flags() & FOUND_ROWS) == 0));
        options.setProperty("allowLocalInfile", "false");
        options.setProperty("allowMultiQueries", "false");
        options.setProperty("jdbcCompliantTruncation", "false");
        options.setProperty("disableSessionTracking", "true");
        options.setProperty("extendedTypeInfo", "false");
        // mysqlnd reads the EOF after a result set's definitions (its status, its warnings)
        options.setProperty("deprecateEof", "false");
        options.setProperty("allowPublicKeyRetrieval", "true");
        options.setProperty("connectTimeout", Integer.toString(c.connectTimeout() * 1000));
        options.setProperty("socketTimeout", Integer.toString(c.readTimeout() * 1000));
        if ((c.flags() & COMPRESS) != 0) {
            options.setProperty("useCompression", "true");
        }
        if ((c.flags() & INTERACTIVE) != 0) {
            options.setProperty("interactiveClient", "true");
        }
        if ((c.flags() & IGNORE_SPACE) == 0) {
            options.setProperty("sessionVariables", "sql_mode=@@GLOBAL.sql_mode");
        }
        if (c.socket() != null) {
            options.setProperty("socketFactory", UnixSockets.class.getName());
            options.setProperty(UnixSockets.PATH, c.socket());
        }
        MysqlDriver transport;
        try {
            transport = new MysqlDriver((org.mariadb.jdbc.Connection) new Driver().connect(url, options));
        } catch (SQLException e) {
            throw failure(e);
        }
        if (!plainDatabase) {
            try {
                Object reply = MysqlWire.single(transport.command(MysqlWire.command(MysqlWire.COM_INIT_DB,
                        c.database()), MysqlWire.Reply.SINGLE).get(0)[0], transport.eofDeprecated());
                if (reply instanceof MysqlWire.Err err) {
                    transport.close();
                    throw new MysqlWire.ConnectFailure(err.errno(), err.sqlState(), err.message(), null);
                }
            } catch (MysqlWire.Gone e) {
                transport.close();
                throw new MysqlWire.ConnectFailure(2006, "HY000", "MySQL server has gone away", null);
            }
        }
        return transport;
    }

    /**
     * A connection error as mysqlnd reports it: the server's (access denied, unknown database) as it sent it, a
     * network failure as the stream layer's CR_CONNECTION_ERROR.
     */
    private static MysqlWire.ConnectFailure failure(SQLException e) {
        for (Throwable cause = e; cause != null; cause = cause.getCause()) {
            String message = switch (cause) {
                case ConnectException ignored -> "Connection refused";
                case SocketTimeoutException ignored -> "Connection timed out";
                case NoRouteToHostException ignored -> "No route to host";
                case UnixSockets.Missing ignored -> "No such file or directory";
                default -> null;
            };
            if (message != null) {
                return new MysqlWire.ConnectFailure(2002, "HY000", message, null);
            }
        }
        if (e.getErrorCode() > 0 && e.getSQLState() != null && !e.getSQLState().startsWith("08")) {
            String message = CONNECTION_PREFIX.matcher(e.getMessage()).replaceFirst("");
            return new MysqlWire.ConnectFailure(e.getErrorCode(), e.getSQLState(), message, null);
        }
        return new MysqlWire.ConnectFailure(2002, "HY000", e.getMessage(), null);
    }

    @Override
    public List<byte[][]> command(byte[] payload, MysqlWire.Reply reply) throws MysqlWire.Gone {
        try {
            List<Completion> completions = client.execute(new Command(payload, reply), false);
            List<byte[][]> replies = new ArrayList<>(completions.size());
            for (Completion completion : completions) {
                replies.add(((Packets) completion).packets);
            }
            return replies;
        } catch (SQLException e) {
            throw new MysqlWire.Gone(e);
        }
    }

    @Override
    public boolean eofDeprecated() {
        return context.isEofDeprecated();
    }

    /** The version string as the handshake sent it: MariaDB 10's "5.5.5-" replication prefix kept, as mysqlnd. */
    @Override
    public String serverVersion() {
        ServerVersion version = context.getVersion();
        String text = version.getVersion();
        return version.isMariaDBServer() && version.getMajorVersion() < 11 && !text.startsWith("5.5.5-")
                ? "5.5.5-" + text : text;
    }

    @Override
    public long threadId() {
        return context.getThreadId();
    }

    @Override
    public int serverStatus() {
        return context.getServerStatus();
    }

    @Override
    public void close() {
        try {
            connection.close();
        } catch (SQLException ignored) {
            // COM_QUIT is sent best-effort, as mysqlnd's
        }
    }

    /** COM_STATISTICS returns a single text packet with the server's live counters (PDO::ATTR_SERVER_INFO). */
    static String serverInfo(org.mariadb.jdbc.Connection connection) throws SQLException {
        Command command = new Command(new byte[]{9}, MysqlWire.Reply.SINGLE);
        Packets response = (Packets) connection.getClient().execute(command, false).getFirst();
        byte[] data = response.packets[0];
        if ((data[0] & 255) == 255) {
            MysqlWire.Err error = MysqlWire.err(data);
            throw new SQLException(error.message(), error.sqlState(), error.errno());
        }
        return new String(data, StandardCharsets.UTF_8);
    }

    /** A completed reply: its packets. */
    private record Packets(byte[][] packets) implements Completion {
    }

    /** A command packet and the reading of its reply, which keeps the driver's server status (more results). */
    private record Command(byte[] payload, MysqlWire.Reply reply) implements ClientMessage {
        @Override
        public int encode(Writer writer, Context context) throws IOException {
            writer.initPacket();
            writer.writeBytes(payload);
            writer.flush();
            return reply == MysqlWire.Reply.NONE ? 0 : 1;
        }

        @Override
        public String description() {
            return null;
        }

        @Override
        public Completion readPacket(org.mariadb.jdbc.Statement stmt, int fetchSize, long maxRows,
                                     int resultSetConcurrency, int resultSetType, boolean closeOnCompletion,
                                     Reader reader, Writer writer, Context context, ExceptionFactory exceptionFactory,
                                     ClosableLock lock, boolean traceEnable, ClientMessage message,
                                     Consumer<String> redirectFct) throws IOException {
            List<byte[]> packets = new ArrayList<>();
            byte[] first = reader.readPacket(false);
            packets.add(first);
            int header = first[0] & 0xFF;
            if (payload[0] == 9) return new Packets(new byte[][]{first});
            if (reply == MysqlWire.Reply.PREPARE) {
                if (header != 0xFF) {
                    int columns = (first[5] & 0xFF) | (first[6] & 0xFF) << 8;
                    int params = (first[7] & 0xFF) | (first[8] & 0xFF) << 8;
                    definitions(reader, context, packets, params, false);
                    definitions(reader, context, packets, columns, false);
                }
                status(context, -1);
            } else if (header == 0x00 || header == 0xFE) {
                status(context, header == 0x00 || context.isEofDeprecated() ? okStatus(first) : (first[3] & 0xFF)
                        | (first[4] & 0xFF) << 8);
            } else if (header == 0xFF) {
                status(context, -1);
            } else if (header == 0xFB) {
                // LOAD DATA LOCAL INFILE (never negotiated): an empty packet refuses it, then the server's reply
                reader.getSequence().set(writer.getSequence());
                writer.writeEmptyPacket();
                return readPacket(stmt, fetchSize, maxRows, resultSetConcurrency, resultSetType, closeOnCompletion,
                        reader, writer, context, exceptionFactory, lock, traceEnable, message, redirectFct);
            } else {
                int columns = (int) new MysqlWire.Reader(first, 0).lenenc();
                definitions(reader, context, packets, columns, true);
                rows(reader, context, packets);
            }
            return new Packets(packets.toArray(new byte[0][]));
        }

        /** Column definitions and the EOF after them (kept for a result set, whose status it carries). */
        private static void definitions(Reader reader, Context context, List<byte[]> packets, int count,
                                        boolean keepEof) throws IOException {
            for (int i = 0; i < count; i++) {
                packets.add(reader.readPacket(false));
            }
            if (count > 0 && !context.isEofDeprecated()) {
                if (keepEof) {
                    packets.add(reader.readPacket(false));
                } else {
                    reader.skipPacket();
                }
            }
        }

        /** Rows up to the terminating EOF/OK (whose status goes to the context) or an ERR. */
        private static void rows(Reader reader, Context context, List<byte[]> packets) throws IOException {
            while (true) {
                byte[] packet = reader.readPacket(false);
                packets.add(packet);
                int header = packet[0] & 0xFF;
                if (header == 0xFF) {
                    status(context, -1);
                    return;
                }
                if (header == 0xFE && (context.isEofDeprecated() ? packet.length < 0xFFFFFF : packet.length < 9)) {
                    status(context, context.isEofDeprecated() ? okStatus(packet)
                            : (packet[3] & 0xFF) | (packet[4] & 0xFF) << 8);
                    return;
                }
            }
        }

        private static int okStatus(byte[] packet) {
            MysqlWire.Reader in = new MysqlWire.Reader(packet, 1);
            in.lenenc();
            in.lenenc();
            return in.int2();
        }

        /** Sets the context's server status (-1: no status, more results cleared, as after an error). */
        private static void status(Context context, int status) {
            context.setServerStatus(status < 0 ? context.getServerStatus() & ~MysqlWire.SERVER_MORE_RESULTS_EXISTS
                    : status);
        }
    }

    /**
     * The driver's socket factory for a UNIX socket (mysqlnd's "localhost" and socket argument): a socket over a
     * Java UNIX-domain channel, which the driver connects as it would a TCP one.
     */
    public static final class UnixSockets extends ConfigurableSocketFactory {
        static final String PATH = "codeloomUnixSocket";
        private String path;

        /** A socket path that doesn't exist: ENOENT. */
        static final class Missing extends IOException {
            Missing(String path) {
                super(path);
            }
        }

        @Override
        public void setConfiguration(Configuration conf, String host) {
            path = conf.nonMappedOptions().getProperty(PATH);
        }

        @Override
        public Socket createSocket() {
            return new UnixSocket(path);
        }

        @Override
        public Socket createSocket(String host, int port) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Socket createSocket(String host, int port, InetAddress localHost, int localPort) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Socket createSocket(InetAddress host, int port) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Socket createSocket(InetAddress address, int port, InetAddress localAddress, int localPort) {
            throw new UnsupportedOperationException();
        }
    }

    /** A connected UNIX-domain channel as the java.net.Socket the driver reads and writes. */
    private static final class UnixSocket extends Socket {
        private final String path;
        private SocketChannel channel;

        UnixSocket(String path) {
            this.path = path;
        }

        /**
         * Connects within the timeout (ms, 0: none) as the driver asks of a TCP socket; a channel that fails to
         * connect is closed.
         */
        @Override
        public void connect(SocketAddress endpoint, int timeout) throws IOException {
            Path socket = Path.of(path);
            if (!Files.exists(socket)) {
                throw new UnixSockets.Missing(path);
            }
            SocketChannel opened = SocketChannel.open(StandardProtocolFamily.UNIX);
            try {
                UnixDomainSocketAddress address = UnixDomainSocketAddress.of(socket);
                if (timeout <= 0) {
                    opened.connect(address);
                } else {
                    opened.configureBlocking(false);
                    if (!opened.connect(address)) {
                        try (java.nio.channels.Selector selector = java.nio.channels.Selector.open()) {
                            opened.register(selector, java.nio.channels.SelectionKey.OP_CONNECT);
                            if (selector.select(timeout) == 0) {
                                throw new java.net.SocketTimeoutException("Connect timed out");
                            }
                            opened.finishConnect();
                        }
                    }
                    opened.configureBlocking(true);
                }
            } catch (IOException | RuntimeException e) {
                opened.close();
                throw e;
            }
            channel = opened;
        }

        @Override
        public boolean isConnected() {
            return channel != null && channel.isConnected();
        }

        @Override
        public InputStream getInputStream() {
            return Channels.newInputStream(channel);
        }

        @Override
        public OutputStream getOutputStream() {
            return Channels.newOutputStream(channel);
        }

        @Override
        public void shutdownOutput() throws IOException {
            channel.shutdownOutput();
        }

        @Override
        public void shutdownInput() throws IOException {
            channel.shutdownInput();
        }

        /** Closes the channel, and the TCP socket the driver's socket options may have made underneath. */
        @Override
        public synchronized void close() throws IOException {
            try {
                if (channel != null) {
                    channel.close();
                }
            } finally {
                super.close();
            }
        }
    }
}
