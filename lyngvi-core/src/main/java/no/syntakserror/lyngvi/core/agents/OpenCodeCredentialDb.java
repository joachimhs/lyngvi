package no.syntakserror.lyngvi.core.agents;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Minimal read-only reader for OpenCode v2's SQLite credential store ({@code data/opencode/opencode.db}).
 *
 * <p>OpenCode v2 moved provider credentials out of {@code auth.json} and into the {@code credential} table of
 * {@code opencode.db}. {@code lyngvi-core} has no SQLite JDBC driver, so this reads just enough of the SQLite 3
 * B-tree format (plus committed WAL frames when {@code opencode.db-wal} is present) to extract the distinct
 * {@code integration_id} values.</p>
 */
final class OpenCodeCredentialDb {

    private static final byte[] MAGIC = "SQLite format 3\0".getBytes(StandardCharsets.US_ASCII);
    private static final int WAL_MAGIC_LE = 0x377f0682;
    private static final int WAL_MAGIC_BE = 0x377f0683;

    private OpenCodeCredentialDb() {}

    /** Distinct non-blank {@code integration_id} values from the {@code credential} table, or empty if unavailable. */
    static List<String> providers(Path dbFile) {
        if (dbFile == null || !Files.isRegularFile(dbFile)) return List.of();
        try (RandomAccessFile raf = new RandomAccessFile(dbFile.toFile(), "r")) {
            if (raf.length() < 100) return List.of();
            byte[] header = new byte[100];
            raf.readFully(header);
            if (!Arrays.equals(header, 0, 16, MAGIC, 0, 16)) return List.of();
            int rawPageSize = u16(header, 16);
            int pageSize = rawPageSize == 1 ? 65536 : rawPageSize;
            if (pageSize < 512 || pageSize > 65536 || (pageSize & (pageSize - 1)) != 0) return List.of();

            Map<Integer, byte[]> walPages = readWalPages(dbFile.resolveSibling(dbFile.getFileName() + "-wal"), pageSize);
            PageSource pages = new PageSource(raf, pageSize, walPages);

            int rootPage = findCredentialRootPage(pages);
            if (rootPage <= 0) return List.of();

            Set<String> out = new LinkedHashSet<>();
            for (List<Object> row : readTableRows(pages, rootPage, 2)) {
                if (row.size() >= 2 && row.get(1) instanceof String id && !id.isBlank()) {
                    out.add(id);
                }
            }
            return List.copyOf(out);
        } catch (IOException | RuntimeException e) {
            return List.of();
        }
    }

    private static int findCredentialRootPage(PageSource pages) throws IOException {
        for (List<Object> row : readTableRows(pages, 1, 4)) {
            if (row.size() >= 4
                    && "table".equals(row.get(0))
                    && "credential".equals(row.get(1))
                    && row.get(3) instanceof Number root) {
                return root.intValue();
            }
        }
        return -1;
    }

    private static List<List<Object>> readTableRows(PageSource pages, int rootPage, int maxCols) throws IOException {
        List<List<Object>> rows = new ArrayList<>();
        visitTablePage(pages, rootPage, maxCols, rows, new HashSet<>());
        return rows;
    }

    private static void visitTablePage(PageSource pages, int pageNum, int maxCols,
                                       List<List<Object>> rows, Set<Integer> visited) throws IOException {
        if (pageNum <= 0 || !visited.add(pageNum)) return;
        byte[] page = pages.read(pageNum);
        if (page == null) return;
        int off = pageNum == 1 ? 100 : 0;
        if (off + 8 > page.length) return;
        int pageType = page[off] & 0xFF;
        int cellCount = u16(page, off + 3);
        if (pageType == 0x0D) {
            int ptrStart = off + 8;
            for (int i = 0; i < cellCount && ptrStart + 2 * i + 2 <= page.length; i++) {
                int cellOff = u16(page, ptrStart + 2 * i);
                if (cellOff <= 0 || cellOff >= page.length) continue;
                List<Object> row = parseTableLeafCell(page, cellOff, maxCols);
                if (row != null) rows.add(row);
            }
        } else if (pageType == 0x05) {
            if (off + 12 > page.length) return;
            int rightMost = i32(page, off + 8);
            int ptrStart = off + 12;
            for (int i = 0; i < cellCount && ptrStart + 2 * i + 2 <= page.length; i++) {
                int cellOff = u16(page, ptrStart + 2 * i);
                if (cellOff <= 0 || cellOff + 4 > page.length) continue;
                visitTablePage(pages, i32(page, cellOff), maxCols, rows, visited);
            }
            visitTablePage(pages, rightMost, maxCols, rows, visited);
        }
    }

    private static List<Object> parseTableLeafCell(byte[] page, int off, int maxCols) {
        Varint payload = readVarint(page, off);
        if (payload == null) return null;
        Varint rowid = readVarint(page, payload.next);
        if (rowid == null) return null;
        int recStart = rowid.next;
        Varint headerSize = readVarint(page, recStart);
        if (headerSize == null || headerSize.value < 1) return null;
        int headerEnd = recStart + (int) headerSize.value;
        if (headerEnd > page.length) return null;

        List<Long> types = new ArrayList<>();
        int p = headerSize.next;
        while (p < headerEnd && types.size() < maxCols) {
            Varint st = readVarint(page, p);
            if (st == null) return null;
            types.add(st.value);
            p = st.next;
        }

        List<Object> values = new ArrayList<>(types.size());
        int dataPos = headerEnd;
        for (long st : types) {
            if (st == 0) {
                values.add(null);
            } else if (st >= 1 && st <= 6) {
                int len = st <= 4 ? (int) st : (st == 5 ? 6 : 8);
                if (dataPos + len > page.length) break;
                values.add(readSigned(page, dataPos, len));
                dataPos += len;
            } else if (st == 7) {
                if (dataPos + 8 > page.length) break;
                values.add(Double.longBitsToDouble(readSigned(page, dataPos, 8)));
                dataPos += 8;
            } else if (st == 8) {
                values.add(0L);
            } else if (st == 9) {
                values.add(1L);
            } else if (st >= 12) {
                int len = (int) ((st - 12) / 2);
                if (len < 0 || dataPos + len > page.length) break;
                if ((st & 1) == 1) {
                    values.add(new String(page, dataPos, len, StandardCharsets.UTF_8));
                } else {
                    values.add(Arrays.copyOfRange(page, dataPos, dataPos + len));
                }
                dataPos += len;
            } else {
                values.add(null);
            }
        }
        return values;
    }

    private static Map<Integer, byte[]> readWalPages(Path walFile, int pageSize) {
        if (!Files.isRegularFile(walFile)) return Map.of();
        try {
            byte[] wal = Files.readAllBytes(walFile);
            if (wal.length < 32) return Map.of();
            int magic = i32(wal, 0);
            if (magic != WAL_MAGIC_LE && magic != WAL_MAGIC_BE) return Map.of();
            if (i32(wal, 8) != pageSize) return Map.of();
            int salt1 = i32(wal, 16);
            int salt2 = i32(wal, 20);

            int frameSize = 24 + pageSize;
            Map<Integer, byte[]> committed = new HashMap<>();
            Map<Integer, byte[]> pending = new HashMap<>();
            for (int off = 32; off + frameSize <= wal.length; off += frameSize) {
                if (i32(wal, off + 8) != salt1 || i32(wal, off + 12) != salt2) break;
                int pageNum = i32(wal, off);
                int dbSize = i32(wal, off + 4);
                if (pageNum <= 0) break;
                pending.put(pageNum, Arrays.copyOfRange(wal, off + 24, off + frameSize));
                if (dbSize > 0) {
                    committed.putAll(pending);
                    pending.clear();
                }
            }
            return committed;
        } catch (IOException e) {
            return Map.of();
        }
    }

    private record Varint(long value, int next) {}

    private static Varint readVarint(byte[] b, int off) {
        long v = 0;
        for (int i = 0; i < 9; i++) {
            if (off + i >= b.length) return null;
            int c = b[off + i] & 0xFF;
            if (i == 8) {
                return new Varint((v << 8) | c, off + 9);
            }
            v = (v << 7) | (c & 0x7F);
            if ((c & 0x80) == 0) {
                return new Varint(v, off + i + 1);
            }
        }
        return null;
    }

    private static long readSigned(byte[] b, int off, int len) {
        long v = b[off];
        for (int i = 1; i < len; i++) {
            v = (v << 8) | (b[off + i] & 0xFFL);
        }
        return v;
    }

    private static int u16(byte[] b, int off) {
        return ((b[off] & 0xFF) << 8) | (b[off + 1] & 0xFF);
    }

    private static int i32(byte[] b, int off) {
        return ((b[off] & 0xFF) << 24)
                | ((b[off + 1] & 0xFF) << 16)
                | ((b[off + 2] & 0xFF) << 8)
                | (b[off + 3] & 0xFF);
    }

    private static final class PageSource {
        private final RandomAccessFile raf;
        private final int pageSize;
        private final Map<Integer, byte[]> walPages;

        PageSource(RandomAccessFile raf, int pageSize, Map<Integer, byte[]> walPages) {
            this.raf = raf;
            this.pageSize = pageSize;
            this.walPages = walPages;
        }

        byte[] read(int pageNum) throws IOException {
            byte[] fromWal = walPages.get(pageNum);
            if (fromWal != null) return fromWal;
            long offset = (long) (pageNum - 1) * pageSize;
            if (offset < 0 || offset + pageSize > raf.length()) return null;
            byte[] buf = new byte[pageSize];
            raf.seek(offset);
            raf.readFully(buf);
            return buf;
        }
    }
}
