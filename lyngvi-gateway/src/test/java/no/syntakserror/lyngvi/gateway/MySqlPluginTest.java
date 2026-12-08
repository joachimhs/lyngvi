package no.syntakserror.lyngvi.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.reflect.Proxy;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.Set;
import no.syntakserror.lyngvi.gateway.api.GatewayException;
import no.syntakserror.lyngvi.gateway.testing.GatewayHarness;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MySqlPluginTest {

    @Test
    void convertsMysqlUrlToSafeJdbcUrl() {
        String jdbc = MySqlPlugin.toJdbcUrl("mysql://host.containers.internal:3306/devdb", false);
        assertThat(jdbc).startsWith("jdbc:mysql://host.containers.internal:3306/devdb?")
                .contains("useSSL=false")
                .contains("allowMultiQueries=false")
                .contains("allowPublicKeyRetrieval=true");

        String forced = MySqlPlugin.toJdbcUrl("mysql://host.containers.internal:3307/app?allowMultiQueries=true&useSSL=true", false);
        assertThat(forced).contains("allowMultiQueries=false").contains("useSSL=true");
    }

    @Test
    void validatesReadOnlySqlAndExtractsReferencedTables() {
        assertThat(MySqlPlugin.normaliseSingleStatement("SELECT * FROM users;")).isEqualTo("SELECT * FROM users");
        MySqlPlugin.validateReadOnlySql("SELECT * FROM users");
        MySqlPlugin.validateReadOnlySql("/* comment */ SELECT id FROM orders JOIN users ON orders.u = users.id");
        assertThat(MySqlPlugin.extractReferencedTables("SELECT * FROM `orders` JOIN users ON orders.uid = users.id"))
                .containsExactly("orders", "users");

        assertThatThrownBy(() -> MySqlPlugin.validateReadOnlySql("DELETE FROM users"))
                .isInstanceOf(GatewayException.class).extracting(e -> ((GatewayException) e).status()).isEqualTo(405);
        assertThatThrownBy(() -> MySqlPlugin.normaliseSingleStatement("SELECT 1; DROP TABLE users"))
                .isInstanceOf(GatewayException.class).extracting(e -> ((GatewayException) e).status()).isEqualTo(400);
        assertThatThrownBy(() -> MySqlPlugin.validateReadOnlySql("SELECT * FROM users INTO OUTFILE '/tmp/x'"))
                .isInstanceOf(GatewayException.class).extracting(e -> ((GatewayException) e).status()).isEqualTo(403);
    }

    @Test
    void allowlistSupportsTableNamesAndWildcard() {
        var resolver = new MySqlPlugin().allowlist();
        assertThat(resolver.parse("Users")).isEqualTo("users");
        assertThat(resolver.parse("*")).isEqualTo("*");
        assertThat(resolver.parse("bad;name")).isNull();
        assertThat(resolver.matches("USERS", Set.of("users"))).isTrue();
        assertThat(resolver.matches("anything", Set.of("*"))).isTrue();
        assertThat(resolver.matches("orders", Set.of("users"))).isFalse();
    }

    @Test
    void servesTablesQueryAndHealthThroughGateway(@TempDir Path tmp) throws Exception {
        MySqlPlugin fake = new MySqlPlugin((url, user, pass) -> fakeConnection());
        String manifest = """
                {
                  "schemaVersion": 2,
                  "ipSuffix": 10,
                  "instances": [
                    {
                      "id": "devdb",
                      "plugin": "mysql",
                      "label": "Dev MySQL",
                      "hostname": "mysql.gateway.local",
                      "hostAliases": [],
                      "baseUrlEnv": "DEVDB_BASE_URL",
                      "secret": { "env": "DEVDB_TOKEN", "scheme": "basic" },
                      "allowlist": { "file": "devdb.txt", "label": "tables" },
                      "capabilities": ["read"],
                      "config": {}
                    }
                  ]
                }
                """;
        try (GatewayHarness h = new GatewayHarness(tmp)
                .manifest(manifest)
                .env("DEVDB_BASE_URL", "mysql://host.containers.internal:3306/devdb")
                .env("DEVDB_USER", "devuser")
                .env("DEVDB_TOKEN", "s3cr3t")
                .allowlist("devdb.txt", "users\n")
                .plugin(fake)
                .start()) {

            HttpResponse<String> tables = h.get("mysql.gateway.local", "/tables");
            assertThat(tables.statusCode()).isEqualTo(200);
            assertThat(tables.body()).contains("\"users\"").doesNotContain("\"secrets\"").doesNotContain("s3cr3t");

            HttpResponse<String> okQuery = h.get("mysql.gateway.local", "/query?sql=SELECT%20id,name%20FROM%20users");
            assertThat(okQuery.statusCode()).isEqualTo(200);
            assertThat(okQuery.body()).contains("\"alice\"");

            HttpResponse<String> deniedQuery = h.get("mysql.gateway.local", "/query?sql=SELECT%20*%20FROM%20secrets");
            assertThat(deniedQuery.statusCode()).isEqualTo(403);

            HttpResponse<String> writeDenied = h.send("POST", "mysql.gateway.local", "/execute", "{\"sql\":\"DELETE FROM users\"}", Map.of());
            assertThat(writeDenied.statusCode()).isEqualTo(405);

            HttpResponse<String> health = h.get("localhost", "/healthz?deep=1");
            assertThat(health.statusCode()).isEqualTo(200);
            assertThat(health.body()).contains("devuser@%").contains("ok (devdb)").doesNotContain("s3cr3t");
        }
    }

    private static Connection fakeConnection() {
        return (Connection) Proxy.newProxyInstance(
                Connection.class.getClassLoader(),
                new Class<?>[] {Connection.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "prepareStatement" -> fakePreparedStatement((String) args[0]);
                    case "createStatement" -> fakeStatement();
                    case "setReadOnly", "close" -> null;
                    case "isClosed" -> false;
                    default -> null;
                });
    }

    private static PreparedStatement fakePreparedStatement(String sql) {
        return (PreparedStatement) Proxy.newProxyInstance(
                PreparedStatement.class.getClassLoader(),
                new Class<?>[] {PreparedStatement.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "executeQuery" -> {
                        if (sql.contains("INFORMATION_SCHEMA.TABLES")) {
                            yield fakeResultSet(List.of("TABLE_NAME", "TABLE_TYPE", "TABLE_ROWS"),
                                    List.of(List.of("users", "BASE TABLE", 2L), List.of("secrets", "BASE TABLE", 1L)));
                        }
                        yield fakeResultSet(List.of("id", "name"), List.of(List.of(1, "alice")));
                    }
                    case "setString", "setInt", "setQueryTimeout", "setMaxRows", "close" -> null;
                    default -> null;
                });
    }

    private static Statement fakeStatement() {
        return (Statement) Proxy.newProxyInstance(
                Statement.class.getClassLoader(),
                new Class<?>[] {Statement.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "executeQuery" -> {
                        String sql = (String) args[0];
                        if (sql.contains("CURRENT_USER()")) {
                            yield fakeResultSet(List.of("CURRENT_USER()", "DATABASE()"),
                                    List.of(List.of("devuser@%", "devdb")));
                        }
                        if (sql.contains("INFORMATION_SCHEMA.TABLES")) {
                            yield fakeResultSet(List.of("TABLE_NAME", "TABLE_TYPE", "TABLE_ROWS"),
                                    List.of(List.of("users", "BASE TABLE", 2L), List.of("secrets", "BASE TABLE", 1L)));
                        }
                        yield fakeResultSet(List.of("id", "name"), List.of(List.of(1, "alice")));
                    }
                    case "setQueryTimeout", "setMaxRows", "close" -> null;
                    default -> null;
                });
    }

    private static ResultSet fakeResultSet(List<String> cols, List<List<Object>> rows) {
        int[] index = {-1};
        ResultSetMetaData meta = (ResultSetMetaData) Proxy.newProxyInstance(
                ResultSetMetaData.class.getClassLoader(),
                new Class<?>[] {ResultSetMetaData.class},
                (p, m, a) -> switch (m.getName()) {
                    case "getColumnCount" -> cols.size();
                    case "getColumnLabel", "getColumnName" -> cols.get(((Integer) a[0]) - 1);
                    default -> null;
                });
        return (ResultSet) Proxy.newProxyInstance(
                ResultSet.class.getClassLoader(),
                new Class<?>[] {ResultSet.class},
                (p, m, a) -> switch (m.getName()) {
                    case "next" -> ++index[0] < rows.size();
                    case "getMetaData" -> meta;
                    case "getObject" -> a[0] instanceof Integer i ? rows.get(index[0]).get(i - 1) : rows.get(index[0]).get(cols.indexOf(a[0]));
                    case "getString" -> {
                        Object v = a[0] instanceof Integer i ? rows.get(index[0]).get(i - 1) : rows.get(index[0]).get(cols.indexOf(a[0]));
                        yield v == null ? null : v.toString();
                    }
                    case "getLong" -> {
                        Object v = a[0] instanceof Integer i ? rows.get(index[0]).get(i - 1) : rows.get(index[0]).get(cols.indexOf(a[0]));
                        yield v instanceof Number n ? n.longValue() : 0L;
                    }
                    case "wasNull" -> false;
                    case "close" -> null;
                    default -> null;
                });
    }
}
