package com.nosfabrica.graperank.snapshot;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.nosfabrica.graperank.db.ObserverRelationships;
import com.nosfabrica.graperank.db.StoredScore;
import com.nosfabrica.graperank.db.StoredScores;
import com.nosfabrica.graperank.db.WorkerGraph;
import com.nosfabrica.graperank.exceptions.ErrorCode;
import com.nosfabrica.graperank.grape.Constants;
import com.nosfabrica.graperank.grape.GrapeRankAlgorithm;
import com.nosfabrica.graperank.grape.GrapeRankResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ObserverOverlayGraphTest {

    private static final StoredScores NOTHING_STORED = new StoredScores() {
        @Override
        public Map<Integer, StoredScore> scoresOf(int observer) {
            return Map.of();
        }

        @Override
        public Map<Integer, StoredScore> scoresFor(int observer, Collection<Integer> observees) {
            return Map.of();
        }
    };

    @TempDir
    Path dir;

    private final AtomicInteger wanted = new AtomicInteger();

    private GraphSnapshot snapshot(GraphArrays arrays) throws IOException {
        Path file = dir.resolve("graph-" + System.nanoTime() + ".bin");
        SnapshotFile.write(arrays, file, 1, 0);
        return GraphSnapshot.open(file);
    }

    private WorkerGraph overlay(GraphArrays built, ObserverRelationships fresh) throws IOException {
        return new ObserverOverlayGraph(new SnapshotWorkerGraph(snapshot(built), 2), id -> fresh, wanted::incrementAndGet);
    }

    private static String untimed(GrapeRankResult result) {
        return new ObjectMapper().<ObjectNode>valueToTree(result).without("durationSeconds").toString();
    }

    private static GrapeRankResult run(WorkerGraph graph, int observer) {
        return new GrapeRankAlgorithm(graph, NOTHING_STORED)
                .graperankAllSteps(observer, Constants.DEFAULT_PARAMS, List.of(), List.of());
    }

    private static ObserverRelationships follows(int... ids) {
        return new ObserverRelationships(ids, new int[0], new int[0], new int[0]);
    }

    /** Users 0..4: 1 follows 2, 2 follows 3. */
    private static GraphArrays chain() {
        return SnapshotFileTest.arrays(5, Map.of(Section.FOLLOWERS, Map.of(2, new int[]{1}, 3, new int[]{2})), Map.of());
    }

    @Test
    void anObserverNotInTheSnapshotIsScoredOnItsFreshFollows() throws IOException {
        int observer = 6;
        GrapeRankResult result = run(overlay(chain(), follows(1, 5)), observer);

        assertTrue(result.success(), String.valueOf(result.error()));
        assertEquals(Set.of(observer, 1, 2, 3, 5), result.scorecardsById().keySet());
        assertEquals(1, wanted.get());
        assertEquals(3, result.scorecardsById().get(3).getHops());
    }

    @Test
    void anObserverWhoseRelationshipsChangedSinceTheBuildIsScoredAsOnTheCurrentGraph() throws Exception {
        GraphArrays built = SnapshotFileTest.arrays(6, Map.of(
                Section.FOLLOWERS, Map.of(1, new int[]{0}, 2, new int[]{0, 3}, 3, new int[]{1}, 4, new int[]{2}, 5, new int[]{3}),
                Section.MUTERS, Map.of(4, new int[]{0}, 5, new int[]{1}),
                Section.DESIGNATED, Map.of(0, new int[]{4})), Map.of());
        GraphArrays current = SnapshotFileTest.arrays(6, Map.of(
                Section.FOLLOWERS, Map.of(1, new int[]{0}, 2, new int[]{3}, 3, new int[]{0, 1}, 4, new int[]{2}, 5, new int[]{3}),
                Section.MUTERS, Map.of(5, new int[]{0, 1}),
                Section.REPORTERS, Map.of(4, new int[]{0}),
                Section.DESIGNATED, Map.of(0, new int[]{3})), Map.of());
        ObserverRelationships fresh = new ObserverRelationships(new int[]{1, 3}, new int[]{5}, new int[]{4}, new int[]{3});

        GrapeRankResult expected = run(new SnapshotWorkerGraph(snapshot(current), 2), 0);
        GrapeRankResult overlaid = run(overlay(built, fresh), 0);

        assertEquals(untimed(expected), untimed(overlaid));
        assertEquals(1, wanted.get());
    }

    @Test
    void anObserverWithNoFollowsAnywhereFailsAsBefore() throws IOException {
        GrapeRankResult result = run(overlay(chain(), ObserverRelationships.NONE), 6);

        assertFalse(result.success());
        assertEquals(ErrorCode.NO_ELIGIBLE_USERS, result.error().getCode());
    }

    @Test
    void aNewerSnapshotIsWantedOnlyWhenTheFreshReadDiffers() throws IOException {
        GrapeRankResult result = run(overlay(chain(), follows(2)), 1);

        assertTrue(result.success());
        assertEquals(0, wanted.get());
    }
}
