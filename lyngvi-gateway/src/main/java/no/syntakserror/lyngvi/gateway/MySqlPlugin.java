package no.syntakserror.lyngvi.gateway;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import no.syntakserror.lyngvi.gateway.api.AllowlistResolver;
import no.syntakserror.lyngvi.gateway.api.GatewayException;
import no.syntakserror.lyngvi.gateway.api.GatewayPlugin;
import no.syntakserror.lyngvi.gateway.api.Health;
import no.syntakserror.lyngvi.gateway.api.HealthProbe;
import no.syntakserror.lyngvi.gateway.api.HostServiceSpec;
import no.syntakserror.lyngvi.gateway.api.Instance;
import no.syntakserror.lyngvi.gateway.api.PluginContext;
import no.syntakserror.lyngvi.gateway.api.Request;
import no.syntakserror.lyngvi.gateway.api.Response;
import no.syntakserror.lyngvi.gateway.api.Route;
import no.syntakserror.lyngvi.gateway.api.UpstreamCredentials;

/**
 * Built-in MySQL host-service plugin: exposes a safe HTTP/JSON SQL API to the sandbox while keeping
 * the database user's password strictly inside the gateway container.
 *
 * <p>Routes:
 * <ul>
 *   <li>{@code GET /tables} — tables in the configured database (filtered by the allowlist)</li>
 *   <li>{@code GET /tables/{table}} — columns and CREATE TABLE statement</li>
 *   <li>{@code GET /tables/{table}/rows?limit=25&offset=0} — preview rows from one table</li>
 *   <li>{@code GET /query?sql=SELECT+...&limit=25} — execute a single read-only SQL query</li>
 *   <li>{@code POST /execute} — execute a write SQL statement (only when write capability + {@code ALLOW_WRITE} are enabled)</li>
 * </ul>
 *
 * <p>Allowlist entries are table names (case-insensitive) or {@code *} to allow every table in the configured database.
 */
public final class MySqlPlugin implements GatewayPlugin {

    public static final String TYPE = "mysql";
    public static final HostServiceSpec SPEC = new HostServiceSpec("mysql", 3306, true, true, "dev", "mysql.gateway.local");

    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z_][A-Za-z0-9_$]*");
    private static final Pattern READ_ONLY_PREFIX = Pattern.compile(
            "^\\s*(?:SELECT|SHOW|DESCRIBE|DESC|EXPLAIN|WITH)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern FORBIDDEN_READ_SQL = Pattern.compile(
            "\\b(?:INTO\\s+OUTFILE|INTO\\s+DUMPFILE|LOAD_FILE\\s*\\()", Pattern.CASE_INSENSITIVE);
    private static final Pattern TABLE_REF = Pattern.compile(
            "\\b(?:FROM|JOIN|DESCRIBE|DESC|TABLE)\\s+(?:`([^`]+)`|([A-Za-z_][A-Za-z0-9_$]*))(?:\\.(?:`([^`]+)`|([A-Za-z_][A-Za-z0-9_$]*)))?",
            Pattern.CASE_INSENSITIVE);
    private static final Set<String> SQL_KEYWORDS = Set.of(
            "select", "where", "group", "order", "having", "limit", "offset", "union", "as", "on", "using",
            "inner", "left", "right", "outer", "cross", "natural", "dual", "lateral", "values", "set", "tables",
            "columns", "index", "status", "variables", "databases", "schemas", "create", "full");

    private static final int DEFAULT_QUERY_TIMEOUT_SECONDS = 15;

    /** Injectable JDBC opener for unit tests. */
    @FunctionalInterface
    public interface ConnectionFactory {
        Connection open(String jdbcUrl, String username, String password) throws SQLException;
    }

    /** Optional {@code instance.config} for MySQL instances. */
    public record MySqlConfig(Integer queryTimeoutSeconds, Boolean useSSL) {}

    private final ConnectionFactory connections;

    public MySqlPlugin() {
        this(DriverManager::getConnection);
    }

    MySqlPlugin(ConnectionFactory connections) {
        this.connections = connections;
    }

    @Override
    public String type() {
        return TYPE;
    }

    @Override
    public String label() {
        return "MySQL";
    }

    @Override
    public String allowlistLabel() {
        return "tables";
    }

    @Override
    public Class<?> configType() {
        return MySqlConfig.class;
    }

    @Override
    public HostServiceSpec hostService() {
        return SPEC;
    }

    @Override
    public String agentHint(Instance instance) {
        return "GET /tables, GET /tables/{table}, GET /tables/{table}/rows?limit=25, GET /query?sql=SELECT+..."
                + (instance.canWrite() ? ", POST /execute (if write enabled)" : "");
    }

    @Override
    public AllowlistResolver allowlist() {
        return new TableAllowlistResolver();
    }

    @Override
    public List<Route> routes() {
        return List.of(
                Route.get("/tables", req -> null, this::listTables),
                Route.get("/tables/{table}", req -> normaliseTableKey(req.param("table")), this::describeTable),
                Route.get("/tables/{table}/rows", req -> normaliseTableKey(req.param("table")), this::tableRows),
                Route.get("/query", req -> null, this::query),
                Route.write("POST", "/execute", req -> null, this::execute));
    }

    @Override
    public HealthProbe health() {
        return ctx -> {
            try (Connection c = openConnection(ctx, true);
                 Statement s = c.createStatement();
                 ResultSet rs = s.executeQuery("SELECT CURRENT_USER(), DATABASE()")) {
                String user = null;
                String db = null;
                if (rs.next()) {
                    user = rs.getString(1);
                    db = rs.getString(2);
                }
                return new Health(true, 200, "ok" + (db == null ? "" : " (" + db + ")"), user);
            } catch (SQLException e) {
                return new Health(false, 502, e.getMessage(), null);
            }
        };
    }

    private Response listTables(Request req, PluginContext ctx) {
        String db = databaseName(ctx.credentials().baseUrl());
        String sql = """
                SELECT TABLE_NAME, TABLE_TYPE, TABLE_ROWS
                FROM INFORMATION_SCHEMA.TABLES
                WHERE TABLE_SCHEMA = DATABASE()
                ORDER BY TABLE_NAME
                """;
        List<Map<String, Object>> tables = new ArrayList<>();
        try (Connection c = openConnection(ctx, true);
             Statement s = c.createStatement();
             ResultSet rs = s.executeQuery(sql)) {
            while (rs.next()) {
                String name = rs.getString(1);
                if (ctx.allowlist().enforced() && !ctx.allowlist().allows(name)) continue;
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("name", name);
                row.put("type", rs.getString(2));
                Object rows = rs.getObject(3);
                row.put("rows", rows instanceof Number n ? n.longValue() : rows);
                tables.add(row);
            }
        } catch (SQLException e) {
            throw sqlError(ctx, e);
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("database", db);
        body.put("tables", tables);
        body.put("count", tables.size());
        return Response.json(200, ctx.json().write(body));
    }

    private Response describeTable(Request req, PluginContext ctx) {
        String table = requireIdentifier(req.param("table"), "table");
        String db = databaseName(ctx.credentials().baseUrl());
        List<Map<String, Object>> columns = new ArrayList<>();
        String createSql = null;
        try (Connection c = openConnection(ctx, true)) {
            try (PreparedStatement ps = c.prepareStatement("""
                    SELECT COLUMN_NAME, COLUMN_TYPE, IS_NULLABLE, COLUMN_KEY, COLUMN_DEFAULT, EXTRA
                    FROM INFORMATION_SCHEMA.COLUMNS
                    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ?
                    ORDER BY ORDINAL_POSITION
                    """)) {
                ps.setString(1, table);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        Map<String, Object> col = new LinkedHashMap<>();
                        col.put("name", rs.getString(1));
                        col.put("type", rs.getString(2));
                        col.put("nullable", "YES".equalsIgnoreCase(rs.getString(3)));
                        col.put("key", rs.getString(4));
                        col.put("default", rs.getString(5));
                        col.put("extra", rs.getString(6));
                        columns.add(col);
                    }
                }
            }
            if (columns.isEmpty()) {
                throw new GatewayException(404, "table not found", Map.of("table", table));
            }
            try (Statement s = c.createStatement();
                 ResultSet rs = s.executeQuery("SHOW CREATE TABLE `" + table + "`")) {
                if (rs.next() && rs.getMetaData().getColumnCount() >= 2) {
                    createSql = rs.getString(2);
                }
            } catch (SQLException ignored) {
                // Some restricted users may not have SHOW VIEW / SHOW CREATE TABLE privilege.
            }
        } catch (SQLException e) {
            throw sqlError(ctx, e);
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("database", db);
        body.put("table", table);
        body.put("columns", columns);
        if (createSql != null) body.put("createTable", createSql);
        return Response.json(200, ctx.json().write(body));
    }

    private Response tableRows(Request req, PluginContext ctx) {
        String table = requireIdentifier(req.param("table"), "table");
        int limit = ctx.limit(req);
        int offset = parseNonNegativeInt(req.query("offset"), "offset", 0);
        String sql = "SELECT * FROM `" + table + "` LIMIT " + (limit + 1) + " OFFSET " + offset;
        try (Connection c = openConnection(ctx, true);
             Statement s = c.createStatement()) {
            s.setQueryTimeout(queryTimeout(ctx));
            try (ResultSet rs = s.executeQuery(sql)) {
                Map<String, Object> body = readResultSet(rs, limit);
                body.put("table", table);
                body.put("offset", offset);
                return Response.json(200, ctx.json().write(body));
            }
        } catch (SQLException e) {
            throw sqlError(ctx, e);
        }
    }

    private Response query(Request req, PluginContext ctx) {
        String raw = req.query("sql");
        if (raw == null || raw.isBlank()) {
            throw new GatewayException(400, "missing required query parameter 'sql'",
                    Map.of("hint", "GET /query?sql=SELECT+1"));
        }
        String sql = normaliseSingleStatement(raw);
        validateReadOnlySql(sql);
        if (ctx.allowlist().enforced() && !ctx.allowlist().allows("*")) {
            Set<String> refs = extractReferencedTables(sql);
            if (refs.isEmpty() && !sql.trim().toUpperCase(Locale.ROOT).startsWith("SHOW")
                    && !sql.trim().toUpperCase(Locale.ROOT).matches("^SELECT\\s+[^F].*")
                    && ctx.allowlist().describe().count() == 0) {
                throw new GatewayException(403, "not on allowlist",
                        Map.of("adapter", ctx.instance().id(), "tables", "*",
                                "hint", "add table names or '*' to the instance allowlist"));
            }
            if (ctx.allowlist().describe().count() == 0) {
                throw new GatewayException(403, "not on allowlist",
                        Map.of("adapter", ctx.instance().id(), "tables", "*",
                                "hint", "add table names or '*' to the instance allowlist"));
            }
            for (String table : refs) {
                if (!ctx.allowlist().allows(table)) {
                    throw new GatewayException(403, "not on allowlist",
                            Map.of("adapter", ctx.instance().id(), "tables", table,
                                    "hint", "add '" + table + "' (or '*') to the instance allowlist"));
                }
            }
        }
        int limit = ctx.limit(req);
        try (Connection c = openConnection(ctx, true);
             Statement s = c.createStatement()) {
            s.setMaxRows(limit + 1);
            s.setQueryTimeout(queryTimeout(ctx));
            try (ResultSet rs = s.executeQuery(sql)) {
                return Response.json(200, ctx.json().write(readResultSet(rs, limit)));
            }
        } catch (SQLException e) {
            throw sqlError(ctx, e);
        }
    }

    private Response execute(Request req, PluginContext ctx) {
        String raw = extractBodySql(req, ctx);
        String sql = normaliseSingleStatement(raw);
        if (ctx.allowlist().enforced() && !ctx.allowlist().allows("*")) {
            if (ctx.allowlist().describe().count() == 0) {
                throw new GatewayException(403, "not on allowlist",
                        Map.of("adapter", ctx.instance().id(), "tables", "*",
                                "hint", "add table names or '*' to the instance allowlist"));
            }
            for (String table : extractReferencedTables(sql)) {
                if (!ctx.allowlist().allows(table)) {
                    throw new GatewayException(403, "not on allowlist",
                            Map.of("adapter", ctx.instance().id(), "tables", table));
                }
            }
        }
        int limit = ctx.limit(req);
        try (Connection c = openConnection(ctx, false);
             Statement s = c.createStatement()) {
            s.setQueryTimeout(queryTimeout(ctx));
            boolean hasResult = s.execute(sql);
            if (hasResult) {
                try (ResultSet rs = s.getResultSet()) {
                    return Response.json(200, ctx.json().write(readResultSet(rs, limit)));
                }
            }
            return Response.json(200, ctx.json().write(Map.of("affectedRows", s.getUpdateCount())));
        } catch (SQLException e) {
            throw sqlError(ctx, e);
        }
    }

    private String extractBodySql(Request req, PluginContext ctx) {
        if (req.body() == null || req.body().length == 0) {
            throw new GatewayException(400, "request body is empty", Map.of("hint", "send {\"sql\": \"...\"} or text/plain SQL"));
        }
        String text = new String(req.body(), StandardCharsets.UTF_8).strip();
        if (text.startsWith("{")) {
            Map<String, Object> obj = ctx.json().readObject(text);
            Object v = obj.get("sql");
            if (v instanceof String s && !s.isBlank()) return s;
            throw new GatewayException(400, "JSON body must contain a non-empty 'sql' string");
        }
        return text;
    }

    private Connection openConnection(PluginContext ctx, boolean readOnly) throws SQLException {
        UpstreamCredentials creds = ctx.credentials();
        MySqlConfig cfg = ctx.config(MySqlConfig.class);
        String jdbcUrl = toJdbcUrl(creds.baseUrl(), cfg != null && Boolean.TRUE.equals(cfg.useSSL()));
        Connection conn = connections.open(jdbcUrl, creds.username(), creds.password());
        if (readOnly) {
            try {
                conn.setReadOnly(true);
            } catch (SQLException ignored) {
                // Some drivers/proxies ignore setReadOnly; SQL guard still applies.
            }
        }
        return conn;
    }

    private int queryTimeout(PluginContext ctx) {
        MySqlConfig cfg = ctx.config(MySqlConfig.class);
        return cfg != null && cfg.queryTimeoutSeconds() != null && cfg.queryTimeoutSeconds() > 0
                ? cfg.queryTimeoutSeconds() : DEFAULT_QUERY_TIMEOUT_SECONDS;
    }

    private static GatewayException sqlError(PluginContext ctx, SQLException e) {
        String state = e.getSQLState() == null ? "" : e.getSQLState();
        int status = state.startsWith("42") || state.startsWith("22") ? 400
                : state.startsWith("28") || state.startsWith("08") ? 502 : 500;
        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("adapter", ctx.instance().id());
        if (!state.isEmpty()) extra.put("sqlState", state);
        extra.put("errorCode", e.getErrorCode());
        return new GatewayException(status, "mysql error: " + e.getMessage(), extra);
    }

    private static Map<String, Object> readResultSet(ResultSet rs, int limit) throws SQLException {
        ResultSetMetaData md = rs.getMetaData();
        int cols = md.getColumnCount();
        List<String> names = new ArrayList<>(cols);
        for (int i = 1; i <= cols; i++) {
            String label = md.getColumnLabel(i);
            names.add(label == null || label.isEmpty() ? md.getColumnName(i) : label);
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        boolean truncated = false;
        while (rs.next()) {
            if (rows.size() >= limit) {
                truncated = true;
                break;
            }
            Map<String, Object> row = new LinkedHashMap<>();
            for (int i = 1; i <= cols; i++) {
                row.put(names.get(i - 1), jsonValue(rs.getObject(i)));
            }
            rows.add(row);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("columns", names);
        out.put("rows", rows);
        out.put("count", rows.size());
        out.put("truncated", truncated);
        return out;
    }

    private static Object jsonValue(Object v) {
        if (v == null || v instanceof String || v instanceof Number || v instanceof Boolean) return v;
        if (v instanceof byte[] bytes) return Base64.getEncoder().encodeToString(bytes);
        return v.toString();
    }

    /** Converts {@code mysql://host[:port][/db][?query]} to a safe JDBC URL with {@code allowMultiQueries=false}. */
    public static String toJdbcUrl(String baseUrl, boolean useSsl) {
        if (baseUrl == null || baseUrl.isBlank()) {
            throw new GatewayException(503, "mysql base URL is not configured");
        }
        URI u;
        try {
            u = URI.create(baseUrl.strip());
        } catch (IllegalArgumentException e) {
            throw new GatewayException(500, "invalid mysql URL: " + baseUrl);
        }
        if (!"mysql".equalsIgnoreCase(u.getScheme()) || u.getHost() == null) {
            throw new GatewayException(500, "mysql URL must use mysql://host[:port][/database]");
        }
        int port = u.getPort() > 0 ? u.getPort() : SPEC.defaultPort();
        String path = u.getPath() == null || u.getPath().isEmpty() ? "/" : u.getPath();
        StringBuilder sb = new StringBuilder("jdbc:mysql://")
                .append(u.getHost()).append(':').append(port).append(path);
        String existingQuery = u.getRawQuery();
        StringBuilder query = new StringBuilder();
        if (existingQuery != null && !existingQuery.isBlank()) {
            for (String part : existingQuery.split("&")) {
                if (!part.toLowerCase(Locale.ROOT).startsWith("allowmultiqueries=")) {
                    if (!query.isEmpty()) query.append('&');
                    query.append(part);
                }
            }
        }
        appendParamIfAbsent(query, "useSSL", String.valueOf(useSsl));
        appendParamIfAbsent(query, "allowPublicKeyRetrieval", "true");
        appendParamIfAbsent(query, "connectTimeout", "5000");
        appendParamIfAbsent(query, "socketTimeout", "15000");
        if (!query.isEmpty()) query.append('&');
        query.append("allowMultiQueries=false");
        return sb.append('?').append(query).toString();
    }

    private static void appendParamIfAbsent(StringBuilder query, String key, String value) {
        String needle = key.toLowerCase(Locale.ROOT) + "=";
        String current = query.toString().toLowerCase(Locale.ROOT);
        if (!current.startsWith(needle) && !current.contains("&" + needle)) {
            if (!query.isEmpty()) query.append('&');
            query.append(key).append('=').append(value);
        }
    }

    static String databaseName(String baseUrl) {
        if (baseUrl == null) return "";
        try {
            String path = URI.create(baseUrl.strip()).getPath();
            if (path == null) return "";
            String clean = path.replaceAll("^/+|/+$", "");
            return clean;
        } catch (IllegalArgumentException e) {
            return "";
        }
    }

    static String normaliseSingleStatement(String raw) {
        String s = raw == null ? "" : raw.strip();
        while (s.endsWith(";")) s = s.substring(0, s.length() - 1).strip();
        if (s.isEmpty()) throw new GatewayException(400, "SQL statement must not be empty");
        if (containsUnquotedSemicolon(s)) {
            throw new GatewayException(400, "multiple SQL statements are not allowed");
        }
        return s;
    }

    static void validateReadOnlySql(String sql) {
        String stripped = stripComments(sql);
        if (!READ_ONLY_PREFIX.matcher(stripped).find()) {
            throw new GatewayException(405, "only read-only SQL statements (SELECT, SHOW, DESCRIBE, EXPLAIN, WITH) are allowed on GET /query",
                    Map.of("hint", "use POST /execute if write access is enabled for this instance"));
        }
        if (FORBIDDEN_READ_SQL.matcher(stripStringsAndComments(sql)).find()) {
            throw new GatewayException(403, "file-access SQL clauses are not allowed");
        }
    }

    static Set<String> extractReferencedTables(String sql) {
        String cleaned = stripStringsAndComments(sql);
        Set<String> tables = new LinkedHashSet<>();
        Matcher m = TABLE_REF.matcher(cleaned);
        while (m.find()) {
            String second = m.group(3) != null ? m.group(3) : m.group(4);
            String first = m.group(1) != null ? m.group(1) : m.group(2);
            String name = second != null ? second : first;
            if (name != null && !SQL_KEYWORDS.contains(name.toLowerCase(Locale.ROOT))) {
                tables.add(name.toLowerCase(Locale.ROOT));
            }
        }
        return tables;
    }

    private static boolean containsUnquotedSemicolon(String sql) {
        boolean inSingle = false;
        boolean inDouble = false;
        boolean inBacktick = false;
        for (int i = 0; i < sql.length(); i++) {
            char c = sql.charAt(i);
            if (c == '\\' && (inSingle || inDouble)) {
                i++;
                continue;
            }
            if (c == '\'' && !inDouble && !inBacktick) inSingle = !inSingle;
            else if (c == '"' && !inSingle && !inBacktick) inDouble = !inDouble;
            else if (c == '`' && !inSingle && !inDouble) inBacktick = !inBacktick;
            else if (c == ';' && !inSingle && !inDouble && !inBacktick) return true;
        }
        return false;
    }

    private static String stripComments(String sql) {
        return sql.replaceAll("/\\*.*?\\*/", " ").replaceAll("--[^\\n]*", " ").strip();
    }

    private static String stripStringsAndComments(String sql) {
        return stripComments(sql)
                .replaceAll("'(?:\\\\.|[^'])*'", "''")
                .replaceAll("\"(?:\\\\.|[^\"])*\"", "\"\"");
    }

    private static String requireIdentifier(String value, String field) {
        if (value == null || !IDENTIFIER.matcher(value).matches()) {
            throw new GatewayException(400, "invalid " + field + " identifier: '" + value + "'");
        }
        return value;
    }

    private static String normaliseTableKey(String table) {
        return table == null ? null : table.strip().toLowerCase(Locale.ROOT);
    }

    private static int parseNonNegativeInt(String value, String name, int fallback) {
        if (value == null || value.isBlank()) return fallback;
        try {
            int n = Integer.parseInt(value.strip());
            if (n < 0) throw new NumberFormatException();
            return n;
        } catch (NumberFormatException e) {
            throw new GatewayException(400, name + " must be a non-negative integer", Map.of(name, value));
        }
    }

    /** Case-insensitive table name allowlist with {@code *} wildcard support. */
    static final class TableAllowlistResolver implements AllowlistResolver {
        @Override
        public String parse(String entry) {
            if (entry == null) return null;
            String e = entry.strip().toLowerCase(Locale.ROOT);
            if (e.equals("*")) return "*";
            return IDENTIFIER.matcher(e).matches() ? e : null;
        }

        @Override
        public boolean matches(String key, Set<String> allowed) {
            if (allowed.isEmpty()) return false;
            if (allowed.contains("*")) return true;
            return key != null && allowed.contains(key.toLowerCase(Locale.ROOT));
        }
    }
}
