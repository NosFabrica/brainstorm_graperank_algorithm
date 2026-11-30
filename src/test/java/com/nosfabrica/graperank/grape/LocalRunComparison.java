package com.nosfabrica.graperank.grape;

import com.nosfabrica.graperank.db.Neo4jHelper;
import com.nosfabrica.graperank.db.Neo4jRelationshipsCache;
import com.nosfabrica.graperank.db.PostgresHelper;
import com.nosfabrica.graperank.db.ScorecardGraphDB;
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
            for (int pass = 1; pass <= 2; pass++) {
                IdGrapeRankResult result = new GrapeRankAlgorithm(new ScorecardGraphDB(graph, postgres),
                        new Neo4jRelationshipsCache(graph, 8)).graperankAllSteps(observerId, Constants.DEFAULT_PARAMS, List.of(), List.of());
                int compared = 0, differ = 0, differ001 = 0, hopsDiffer = 0, notStored = 0;
                double max = 0;
                for (Map.Entry<Integer, ScoreCard> entry : result.getScorecardsById().entrySet()) {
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
                        out.println("# rounds " + result.getRounds());
                        result.getScorecardsById().forEach((id, c) -> out.println(id + "\t" + c.getInfluence() + "\t" + c.getHops() + "\t" + c.getTrustedFollowers()));
                    } catch (java.io.FileNotFoundException e) {
                        throw new IllegalStateException(e);
                    }
                }
                System.out.printf("COMPARE pass %d: %d scorecards, %d rounds, %.2f s; vs stored: %d compared, %d differ, %d by > 0.01, max %.5f, hops differ %d, %d not stored%n",
                        pass, result.getScorecardsById().size(), result.getRounds(), result.getDurationSeconds(),
                        compared, differ, differ001, max, hopsDiffer, notStored);
            }
        }
    }
}
