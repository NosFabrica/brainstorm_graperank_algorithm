package com.nosfabrica.graperank.snapshot;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** The streaming writer's file is, byte for byte, the one {@link SnapshotFile#write} makes of the same graph. */
class StreamingSnapshotWriterTest {

    @TempDir
    Path dir;

    /** In shuffled order, as sessions finish. */
    private static void feed(StreamingSnapshotWriter writer, GraphArrays graph, int idsPerRange) throws IOException {
        List<Integer> starts = new ArrayList<>();
        for (int lo = 0; lo < graph.userCount(); lo += idsPerRange) starts.add(lo);
        Collections.shuffle(starts, new Random(3));
        for (int lo : starts) {
            int hi = Math.min(lo + idsPerRange, graph.userCount());
            for (Section section : Section.values()) {
                if (section == Section.FOLLOWS) continue;
                int[] offsets = graph.offsets()[section.ordinal()];
                int[] counts = new int[hi - lo];
                for (int id = lo; id < hi; id++) counts[id - lo] = offsets[id + 1] - offsets[id];
                // Longer than its lists, as the loader's growable arrays are.
                int[] members = Arrays.copyOfRange(graph.members()[section.ordinal()], offsets[lo], offsets[hi] + 3);
                writer.append(section, lo, counts, members);
            }
            writer.appendNip05(lo, Arrays.copyOfRange(graph.nip05(), lo, hi));
        }
    }

    private void assertSameFile(GraphArrays graph, int idsPerRange, int blockInts) throws IOException {
        Path reference = dir.resolve("reference.bin");
        SnapshotFile.write(graph, reference, 7, 1_700_000_000_000L);
        Path streamed;
        try (StreamingSnapshotWriter writer = new StreamingSnapshotWriter(dir, graph.userCount(), blockInts)) {
            feed(writer, graph, idsPerRange);
            streamed = writer.finish();
        }
        SnapshotFile.stamp(streamed, 7, 1_700_000_000_000L);
        assertEquals(-1, Files.mismatch(reference, streamed));
        try (Stream<Path> files = Files.list(dir)) {
            assertEquals(List.of(reference, streamed), files.sorted().toList(), "only the finished file is left");
        }
        Files.delete(reference);
        Files.delete(streamed);
    }

    /** Lists of 0 to `maxList` random users; every seventh user has no lists at all. */
    private static GraphArrays random(int users, int maxList, long seed) {
        Random random = new Random(seed);
        Map<Section, Map<Integer, int[]>> lists = new EnumMap<>(Section.class);
        Map<Integer, String> nip05 = new HashMap<>();
        for (Section section : Section.values()) {
            Map<Integer, int[]> ofSection = new HashMap<>();
            for (int id = 0; id < users; id++) {
                if (id % 7 != 0) ofSection.put(id, random.ints(random.nextInt(maxList + 1), 0, users).distinct().toArray());
            }
            lists.put(section, ofSection);
        }
        for (int id = 0; id < users; id += 5) {
            nip05.put(id, GraphArrays.NIP05_STATUSES.get(random.nextInt(GraphArrays.NIP05_STATUSES.size())));
        }
        return SnapshotFileTest.arrays(users, lists, nip05);
    }

    @Test
    void theSampleGraph() throws IOException {
        for (int idsPerRange : new int[]{1, 2, 5, 100}) assertSameFile(SnapshotFileTest.sample(), idsPerRange, 1 << 20);
    }

    @Test
    void aGraphLargerThanTheBuffers() throws IOException {
        assertSameFile(random(70_000, 20, 1), 5_000, 1 << 20);
    }

    @Test
    void followsInvertedInSeveralBlocks() throws IOException {
        assertSameFile(random(3_000, 12, 2), 700, 1_000);
    }

    @Test
    void aUserFollowingMoreThanABlock() throws IOException {
        assertSameFile(SnapshotFileTest.sample(), 2, 1);
    }

    @Test
    void anEmptyGraph() throws IOException {
        assertSameFile(SnapshotFileTest.arrays(0, Map.of(), Map.of()), 10, 1 << 20);
        assertSameFile(SnapshotFileTest.arrays(3, Map.of(), Map.of()), 10, 1 << 20);
    }

    @Test
    void anUnfinishedBuildLeavesNoFiles() throws IOException {
        try (StreamingSnapshotWriter writer = new StreamingSnapshotWriter(dir, 6)) {
            feed(writer, SnapshotFileTest.sample(), 2);
            assertThrows(IllegalStateException.class, writer::finish, "one user is missing");
        }
        try (Stream<Path> files = Files.list(dir)) {
            assertEquals(0, files.count());
        }
    }
}
