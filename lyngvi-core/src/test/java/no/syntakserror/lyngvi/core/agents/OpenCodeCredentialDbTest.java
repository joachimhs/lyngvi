package no.syntakserror.lyngvi.core.agents;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import no.syntakserror.lyngvi.core.ask.AgentContext;
import no.syntakserror.lyngvi.core.ask.AgentDescriptor;
import no.syntakserror.lyngvi.core.ask.AuthStatus;
import no.syntakserror.lyngvi.core.config.Paths;
import no.syntakserror.lyngvi.core.runtime.Platform;
import no.syntakserror.lyngvi.core.stack.SessionVolumes;
import no.syntakserror.lyngvi.core.testing.FakeRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class OpenCodeCredentialDbTest {

    private static final Path REPO_AGENTS = Path.of("..", "agents").toAbsolutePath().normalize();

    @Test
    void returnsEmptyWhenMissingOrEmptyCredentialTable(@TempDir Path tmp) throws Exception {
        assertThat(OpenCodeCredentialDb.providers(tmp.resolve("missing.db"))).isEmpty();

        Path emptyDb = tmp.resolve("empty.db");
        Files.write(emptyDb, minimalSqliteDb(List.of()));
        assertThat(OpenCodeCredentialDb.providers(emptyDb)).isEmpty();
    }

    @Test
    void readsProvidersFromSqliteCredentialTableAndHandlesLogout(@TempDir Path tmp) throws Exception {
        Path stateDir = Files.createDirectories(tmp.resolve("state/agents/opencode/data/opencode"));
        Path db = stateDir.resolve("opencode.db");
        Files.write(db, minimalSqliteDb(List.of("anthropic", "openai", "anthropic")));
        Path wal = stateDir.resolve("opencode.db-wal");
        Files.write(wal, new byte[0]);

        assertThat(OpenCodeCredentialDb.providers(db)).containsExactly("anthropic", "openai");

        FakeRunner runner = new FakeRunner();
        Platform platform = new Platform(Platform.Os.LINUX, tmp.resolve("home"), Map.of(), 501, 20);
        AgentContext ctx = new AgentContext(Paths.of(tmp), platform, runner, "172.31.240", "2.0.0-M7",
                new SessionVolumes(runner, tmp, tmp.resolve("state/tmp"), "sb", "img", 501, 20));
        OpenCodeAdapter opencode = new OpenCodeAdapter(AgentDescriptor.read(REPO_AGENTS.resolve("opencode/agent.json")), ctx);

        AuthStatus status = opencode.authStatus();
        assertThat(status.loggedIn()).isTrue();
        assertThat(status.account()).isEqualTo("anthropic");

        opencode.logout();
        assertThat(db).doesNotExist();
        assertThat(wal).doesNotExist();
        assertThat(opencode.authStatus().loggedIn()).isFalse();
    }

    /** Builds a minimal 2-page SQLite 3 database: page 1 has sqlite_master pointing 'credential' at page 2. */
    private static byte[] minimalSqliteDb(List<String> integrationIds) {
        int pageSize = 4096;
        byte[] db = new byte[pageSize * 2];
        byte[] magic = "SQLite format 3\0".getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(magic, 0, db, 0, magic.length);
        db[16] = (byte) (pageSize >> 8);
        db[17] = (byte) (pageSize & 0xFF);

        // Page 1: sqlite_master leaf table B-tree starting at byte 100
        byte[] masterRecord = record("table", "credential", "credential", 2L, "CREATE TABLE credential (id text, integration_id text)");
        writeLeafTablePage(db, 0, 100, pageSize, List.of(cell(1, masterRecord)));

        // Page 2: credential table leaf B-tree starting at byte 0 of page 2
        List<byte[]> cells = new java.util.ArrayList<>();
        for (int i = 0; i < integrationIds.size(); i++) {
            cells.add(cell(i + 1, record("cred_" + (i + 1), integrationIds.get(i))));
        }
        writeLeafTablePage(db, pageSize, 0, pageSize, cells);
        return db;
    }

    private static void writeLeafTablePage(byte[] db, int pageStart, int headerOff, int pageSize, List<byte[]> cells) {
        int base = pageStart + headerOff;
        db[base] = 0x0D; // leaf table B-tree
        db[base + 3] = (byte) (cells.size() >> 8);
        db[base + 4] = (byte) (cells.size() & 0xFF);
        int contentPos = pageSize;
        for (int i = 0; i < cells.size(); i++) {
            byte[] c = cells.get(i);
            contentPos -= c.length;
            System.arraycopy(c, 0, db, pageStart + contentPos, c.length);
            int ptrOff = base + 8 + 2 * i;
            db[ptrOff] = (byte) (contentPos >> 8);
            db[ptrOff + 1] = (byte) (contentPos & 0xFF);
        }
        db[base + 5] = (byte) (contentPos >> 8);
        db[base + 6] = (byte) (contentPos & 0xFF);
    }

    private static byte[] cell(long rowid, byte[] record) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeVarint(out, record.length);
        writeVarint(out, rowid);
        out.writeBytes(record);
        return out.toByteArray();
    }

    private static byte[] record(Object... cols) {
        ByteArrayOutputStream headerTypes = new ByteArrayOutputStream();
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        for (Object col : cols) {
            if (col instanceof String s) {
                byte[] utf8 = s.getBytes(StandardCharsets.UTF_8);
                writeVarint(headerTypes, utf8.length * 2L + 13);
                body.writeBytes(utf8);
            } else if (col instanceof Long l) {
                writeVarint(headerTypes, 1);
                body.write((int) (l & 0xFF));
            }
        }
        byte[] types = headerTypes.toByteArray();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeVarint(out, types.length + 1L);
        out.writeBytes(types);
        out.writeBytes(body.toByteArray());
        return out.toByteArray();
    }

    private static void writeVarint(ByteArrayOutputStream out, long value) {
        if (value < 0x80) {
            out.write((int) value);
        } else {
            out.write((int) (((value >> 7) & 0x7F) | 0x80));
            out.write((int) (value & 0x7F));
        }
    }
}
