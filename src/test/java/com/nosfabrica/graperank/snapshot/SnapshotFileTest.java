package com.nosfabrica.graperank.snapshot;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SnapshotFileTest {

    @TempDir
    Path dir;

    /** Five users; 3 follows 0, 1 and 4; 2 and 3 have penalised NIP-05 statuses. */
    static GraphArrays sample() {
        int n = 5;
        Map<Section, Map<Integer, int[]>> lists = new EnumMap<>(Section.class);
        lists.put(Section.FOLLOWERS, Map.of(0, new int[]{3, 1}, 1, new int[]{0, 3}, 2, new int[]{0}, 4, new int[]{3}));
        lists.put(Section.MUTERS, Map.of(1, new int[]{2}));
        lists.put(Section.REPORTERS, Map.of(0, new int[]{4, 2}));
        lists.put(Section.DESIGNATED, Map.of(0, new int[]{2}));
        lists.put(Section.ZAP_SIGNERS, Map.of(1, new int[]{4}));
        return arrays(n, lists, Map.of(2, "IMPERSONATION", 3, "NOT_LISTED"));
    }

    static GraphArrays arrays(int n, Map<Section, Map<Integer, int[]>> lists, Map<Integer, String> nip05) {
        int[][] offsets = new int[Section.values().length][];
        int[][] members = new int[Section.values().length][];
        for (Section section : Section.values()) {
            if (section == Section.FOLLOWS) continue;
            int[][] compact = compact(n, lists.getOrDefault(section, Map.of()));
            offsets[section.ordinal()] = compact[0];
            members[section.ordinal()] = compact[1];
        }
        int[][] follows = GraphArrays.invert(n, offsets[Section.FOLLOWERS.ordinal()], members[Section.FOLLOWERS.ordinal()]);
        offsets[Section.FOLLOWS.ordinal()] = follows[0];
        members[Section.FOLLOWS.ordinal()] = follows[1];
        byte[] codes = new byte[n];
        nip05.forEach((id, status) -> codes[id] = GraphArrays.nip05Code(status));
        return new GraphArrays(n, offsets, members, codes);
    }

    private static int[][] compact(int n, Map<Integer, int[]> lists) {
        int[] offsets = new int[n + 1];
        lists.forEach((id, list) -> offsets[id + 1] = list.length);
        for (int id = 0; id < n; id++) offsets[id + 1] += offsets[id];
        int[] members = new int[offsets[n]];
        lists.forEach((id, list) -> {
            int[] sorted = list.clone();
            Arrays.sort(sorted);
            System.arraycopy(sorted, 0, members, offsets[id], sorted.length);
        });
        return new int[][]{offsets, members};
    }

    private Path written(GraphArrays graph) throws IOException {
        Path file = dir.resolve("graph.bin");
        SnapshotFile.write(graph, file, 7, 1_700_000_000_000L);
        return file;
    }

    private static void assertSameGraph(GraphArrays graph, GraphSnapshot snapshot) {
        assertEquals(graph.userCount(), snapshot.userCount());
        for (Section section : Section.values()) {
            int s = section.ordinal();
            for (int id = 0; id < graph.userCount(); id++) {
                int[] expected = Arrays.copyOfRange(graph.members()[s], graph.offsets()[s][id], graph.offsets()[s][id + 1]);
                assertArrayEquals(expected, snapshot.section(section).of(id), section + " of " + id);
            }
        }
    }

    @Test
    void readsBackWhatWasWritten() throws IOException {
        GraphArrays graph = sample();
        GraphSnapshot snapshot = GraphSnapshot.open(written(graph));

        assertEquals(7, snapshot.generation());
        assertEquals(1_700_000_000_000L, snapshot.builtAtMillis());
        assertSameGraph(graph, snapshot);
        assertArrayEquals(new int[]{0, 1, 4}, snapshot.section(Section.FOLLOWS).of(3));
        assertArrayEquals(new int[]{1, 3}, snapshot.section(Section.FOLLOWERS).of(0));
        assertArrayEquals(new int[]{2, 4}, snapshot.section(Section.REPORTERS).of(0));
        assertEquals("IMPERSONATION", snapshot.nip05Status(2));
        assertEquals("NOT_LISTED", snapshot.nip05Status(3));
        assertNull(snapshot.nip05Status(0));
    }

    @Test
    void idsNotHeldHaveNothing() throws IOException {
        GraphSnapshot snapshot = GraphSnapshot.open(written(sample()));
        assertArrayEquals(new int[0], snapshot.section(Section.FOLLOWERS).of(5));
        assertArrayEquals(new int[0], snapshot.section(Section.FOLLOWERS).of(-1));
        assertNull(snapshot.nip05Status(99));
    }

    @Test
    void sectionsSplitOverSeveralMappingsReadTheSame() throws IOException {
        GraphArrays graph = sample();
        assertSameGraph(graph, GraphSnapshot.open(written(graph), 2));
    }

    @Test
    void anEmptyGraphIsAFile() throws IOException {
        GraphSnapshot snapshot = GraphSnapshot.open(written(arrays(0, Map.of(), Map.of())));
        assertEquals(0, snapshot.userCount());
        assertArrayEquals(new int[0], snapshot.section(Section.FOLLOWS).of(0));
    }

    @Test
    void theMappingOutlivesTheFile() throws IOException {
        Path file = written(sample());
        GraphSnapshot snapshot = GraphSnapshot.open(file);
        java.nio.file.Files.delete(file);
        assertArrayEquals(new int[]{0, 1, 4}, snapshot.section(Section.FOLLOWS).of(3));
    }

    @Test
    void refusesATruncatedFile() throws IOException {
        Path file = written(sample());
        try (RandomAccessFile raw = new RandomAccessFile(file.toFile(), "rw")) {
            raw.setLength(raw.length() - 1);
        }
        IOException e = assertThrows(IOException.class, () -> GraphSnapshot.open(file));
        assertTrue(e.getMessage().contains("header says"), e.getMessage());
    }

    @Test
    void refusesAnotherVersion() throws IOException {
        Path file = written(sample());
        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.WRITE)) {
            channel.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(0, SnapshotFile.VERSION + 1), 4);
        }
        IOException e = assertThrows(IOException.class, () -> GraphSnapshot.open(file));
        assertTrue(e.getMessage().contains("version"), e.getMessage());
    }

    @Test
    void refusesAFileThatIsNotASnapshot() throws IOException {
        Path file = dir.resolve("other.bin");
        java.nio.file.Files.write(file, new byte[SnapshotFile.HEADER_BYTES]);
        assertThrows(IOException.class, () -> GraphSnapshot.open(file));
    }

    @Test
    void neverOverwritesAFile() throws IOException {
        Path file = written(sample());
        assertThrows(java.nio.file.FileAlreadyExistsException.class,
                () -> SnapshotFile.write(sample(), file, 8, 0));
    }
}
