package com.nosfabrica.graperank.grape;

import com.nosfabrica.graperank.db.Neo4jHelper;
import com.nosfabrica.graperank.db.PostgresHelper;
import com.nosfabrica.graperank.db.Neo4jWorkerGraph;
import com.nosfabrica.graperank.db.StoredScore;
import com.nosfabrica.graperank.rank.ScoreCard;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.util.List;
import java.util.Map;

/**
 * A tool, not a test: one Observer's run on real data, read-only, against the Scorecards the last
 * run stored. COMPARE_OBSERVER=<pubkey>, COMPARE_NEO4J (bolt url), COMPARE_NEO4J_PASSWORD,
 * COMPARE_PG_HOST, COMPARE_PG_PASSWORD; optional COMPARE_DUMP (a file: id, influence, hops, trusted followers).
 */
@EnabledIfEnvironmentVariable(named = "COMPARE_OBSERVER", matches = "[0-9a-f]{64}")
class LocalRunComparison {

    @Test
    void compare() {
        String observer = System.getenv("COMPARE_OBSERVER");
        PostgresHelper postgres = new PostgresHelper(System.getenv("COMPARE_PG_HOST"), "5432", "scorecard", "postgres",
                System.getenv("COMPARE_PG_PASSWORD"));
        try (Neo4jHelper graph = new Neo4jHelper(System.getenv("COMPARE_NEO4J"), "neo4j", System.getenv("COMPARE_NEO4J_PASSWORD"))) {
            int observerId = postgres.idsOf(List.of(observer)).get(observer);
            Map<Integer, StoredScore> stored = postgres.scoresOf(observerId);
            int passes = Integer.parseInt(System.getenv().getOrDefault("COMPARE_PASSES", "2"));
            for (int pass = 1; pass <= passes; pass++) {
                GrapeRankResult result = new GrapeRankAlgorithm(new Neo4jWorkerGraph(graph, 8), postgres).graperankAllSteps(observerId, Constants.DEFAULT_PARAMS, List.of(), List.of());
                int compared = 0, differ = 0, differ001 = 0, hopsDiffer = 0, notStored = 0;
                double max = 0;
                for (Map.Entry<Integer, ScoreCard> entry : result.scorecardsById().entrySet()) {
                    StoredScore before = stored.get(entry.getKey());
                    if (before == null || before.influence() == null) {
                        notStored++;
                        continue;
                    }
                    compared++;
                    double d = Math.abs(entry.getValue().getInfluence() - before.influence());
                    if (d > 0) differ++;
                    if (d > 0.01) differ001++;
                    max = Math.max(max, d);
                    if (before.hops() != null && before.hops() != entry.getValue().getHops()) hopsDiffer++;
                }
                if (System.getenv("COMPARE_DUMP") != null) {
                    try (java.io.PrintWriter out = new java.io.PrintWriter(System.getenv("COMPARE_DUMP"))) {
                        out.println("# rounds " + result.rounds());
                        result.scorecardsById().forEach((id, c) -> out.println(id + "\t" + c.getInfluence() + "\t" + c.getHops() + "\t" + c.getTrustedFollowers()));
                    } catch (java.io.FileNotFoundException e) {
                        throw new IllegalStateException(e);
                    }
                }
                System.out.printf("COMPARE pass %d: %d scorecards, %d rounds, %.2f s; vs stored: %d compared, %d differ, %d by > 0.01, max %.5f, hops differ %d, %d not stored%n",
                        pass, result.scorecardsById().size(), result.rounds(), result.durationSeconds(),
                        compared, differ, differ001, max, hopsDiffer, notStored);
            }
        }
    }

    /** COMPARE_SNAPSHOT=1: the same Observer from a snapshot built here and from Neo4j; must be equal. */
    @Test
    @EnabledIfEnvironmentVariable(named = "COMPARE_SNAPSHOT", matches = "1")
    void snapshotEqualsNeo4j() throws Exception {
        String observer = System.getenv("COMPARE_OBSERVER");
        PostgresHelper postgres = new PostgresHelper(System.getenv("COMPARE_PG_HOST"), "5432", "scorecard", "postgres",
                System.getenv("COMPARE_PG_PASSWORD"));
        try (Neo4jHelper graph = new Neo4jHelper(System.getenv("COMPARE_NEO4J"), "neo4j", System.getenv("COMPARE_NEO4J_PASSWORD"))) {
            int observerId = postgres.idsOf(List.of(observer)).get(observer);
            java.nio.file.Path file = new com.nosfabrica.graperank.snapshot.SnapshotLoader(graph.driver(), 8, 5000)
                    .build(java.nio.file.Files.createTempDirectory("snapshot"));
            var snapshot = com.nosfabrica.graperank.snapshot.GraphSnapshot.open(file);
            com.fasterxml.jackson.databind.ObjectMapper mapper = new com.fasterxml.jackson.databind.ObjectMapper();
            String expected = null;
            for (int pass = 1; pass <= 2; pass++) {
                GrapeRankResult fromNeo4j = new GrapeRankAlgorithm(new Neo4jWorkerGraph(graph, 8), postgres)
                        .graperankAllSteps(observerId, Constants.DEFAULT_PARAMS, List.of(), List.of());
                GrapeRankResult fromSnapshot = new GrapeRankAlgorithm(
                        new com.nosfabrica.graperank.snapshot.SnapshotWorkerGraph(snapshot, 4), postgres)
                        .graperankAllSteps(observerId, Constants.DEFAULT_PARAMS, List.of(), List.of());
                System.out.printf("COMPARE pass %d: neo4j %.2f s, snapshot %.2f s%n", pass,
                        fromNeo4j.durationSeconds(), fromSnapshot.durationSeconds());
                expected = untimed(mapper, fromNeo4j);
                org.junit.jupiter.api.Assertions.assertEquals(expected, untimed(mapper, fromSnapshot));
            }
            System.out.println("COMPARE snapshot equals neo4j: " + expected.length() + " bytes of result");
        }
    }

    /** COMPARE_JACOBI=1: the same Observer through `graperank` and `graperank_jacobi` (one thread,
     * then every core). Read-only; the loop time of each is in its "Algorithm took" line. */
    @Test
    @EnabledIfEnvironmentVariable(named = "COMPARE_JACOBI", matches = "1")
    void jacobiBesideGraperank() {
        String observer = System.getenv("COMPARE_OBSERVER");
        PostgresHelper postgres = new PostgresHelper(System.getenv("COMPARE_PG_HOST"), "5432", "scorecard", "postgres",
                System.getenv("COMPARE_PG_PASSWORD"));
        int cores = Runtime.getRuntime().availableProcessors();
        try (Neo4jHelper graph = new Neo4jHelper(System.getenv("COMPARE_NEO4J"), "neo4j", System.getenv("COMPARE_NEO4J_PASSWORD"))) {
            int observerId = postgres.idsOf(List.of(observer)).get(observer);
            Neo4jWorkerGraph neo4j = new Neo4jWorkerGraph(graph, 8);
            for (int pass = 1; pass <= 2; pass++) {
                System.out.println("COMPARE running graperank");
                GrapeRankResult inPlace = new GrapeRankAlgorithm(neo4j, postgres)
                        .graperankAllSteps(observerId, Constants.DEFAULT_PARAMS, List.of(), List.of());
                System.out.println("COMPARE running graperank_jacobi on 1 thread");
                GrapeRankResult serial = new GrapeRankAlgorithm(neo4j, postgres, Sweep.synchronous(1))
                        .graperankAllSteps(observerId, Constants.DEFAULT_PARAMS, List.of(), List.of());
                System.out.println("COMPARE running graperank_jacobi on " + cores + " threads");
                GrapeRankResult spread = new GrapeRankAlgorithm(neo4j, postgres, Sweep.synchronous(cores))
                        .graperankAllSteps(observerId, Constants.DEFAULT_PARAMS, List.of(), List.of());

                int rankChanged = 0, over50 = 0, higherInPlace = 0, verifiedFlips = 0, threadDiffers = 0;
                double max = 0;
                for (Map.Entry<Integer, ScoreCard> entry : inPlace.scorecardsById().entrySet()) {
                    ScoreCard a = entry.getValue();
                    ScoreCard b = serial.scorecardsById().get(entry.getKey());
                    ScoreCard c = spread.scorecardsById().get(entry.getKey());
                    double d = Math.abs(a.getInfluence() - b.getInfluence());
                    max = Math.max(max, d);
                    if (Math.round(a.getInfluence() * 100) != Math.round(b.getInfluence() * 100)) rankChanged++;
                    if (d > 0.5) over50++;
                    if (d > 0.5 && a.getInfluence() > b.getInfluence()) higherInPlace++;
                    if (!a.getVerified().equals(b.getVerified())) verifiedFlips++;
                    if (Double.doubleToLongBits(b.getInfluence()) != Double.doubleToLongBits(c.getInfluence())) threadDiffers++;
                }
                System.out.printf("COMPARE jacobi pass %d: %d scorecards; rounds %d -> %d; max Influence diff %.6f; "
                                + "rank (0-100) changed %d, of them by > 50: %d (%d higher under graperank); verified flips %d; "
                                + "1 thread vs %d threads differ on %d%n",
                        pass, inPlace.scorecardsById().size(), inPlace.rounds(), serial.rounds(), max,
                        rankChanged, over50, higherInPlace, verifiedFlips, cores, threadDiffers);
            }
        }
    }

    private static String untimed(com.fasterxml.jackson.databind.ObjectMapper mapper, GrapeRankResult result) {
        return mapper.<com.fasterxml.jackson.databind.node.ObjectNode>valueToTree(result)
                .without("durationSeconds").toString();
    }
}
