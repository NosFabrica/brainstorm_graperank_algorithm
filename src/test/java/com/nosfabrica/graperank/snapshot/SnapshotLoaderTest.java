package com.nosfabrica.graperank.snapshot;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.neo4j.driver.AuthTokens;
import org.neo4j.driver.Driver;
import org.neo4j.driver.GraphDatabase;
import org.neo4j.driver.Session;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The loader reads every section as Neo4j holds it. Needs an EMPTY Neo4j, which it seeds and
 * clears: SNAPSHOT_IT_NEO4J (bolt url), SNAPSHOT_IT_NEO4J_PASSWORD.
 */
@EnabledIfEnvironmentVariable(named = "SNAPSHOT_IT_NEO4J", matches = "bolt://.+")
class SnapshotLoaderTest {

    private static Driver driver;

    @TempDir
    Path dir;

    @BeforeAll
    static void seed() {
        String password = System.getenv().getOrDefault("SNAPSHOT_IT_NEO4J_PASSWORD", "test");
        driver = GraphDatabase.driver(System.getenv("SNAPSHOT_IT_NEO4J"), AuthTokens.basic("neo4j", password));
        try (Session session = driver.session()) {
            long existing = session.run("MATCH (n) RETURN count(n) AS n").single().get("n").asLong();
            if (existing > 0) throw new IllegalStateException("SNAPSHOT_IT_NEO4J must be empty, it holds " + existing + " nodes");
            session.run("CREATE CONSTRAINT IF NOT EXISTS FOR (u:NostrUser) REQUIRE u.user_id IS UNIQUE").consume();
            // Ids 0..4 and 6 (5 is a gap); a node without an id that follows, mutes and is followed.
            session.run("""
                    CREATE (u0:NostrUser {pubkey: 'p0', user_id: 0}), (u1:NostrUser {pubkey: 'p1', user_id: 1}),
                           (u2:NostrUser {pubkey: 'p2', user_id: 2, nip05_status: 'IMPERSONATION'}),
                           (u3:NostrUser {pubkey: 'p3', user_id: 3, nip05_status: 'NOT_LISTED'}),
                           (u4:NostrUser {pubkey: 'p4', user_id: 4, nip05_status: 'OK'}),
                           (u6:NostrUser {pubkey: 'p6', user_id: 6}), (x:NostrUser {pubkey: 'px'}),
                           (u3)-[:FOLLOWS]->(u0), (u1)-[:FOLLOWS]->(u0), (u0)-[:FOLLOWS]->(u1), (u3)-[:FOLLOWS]->(u1),
                           (u0)-[:FOLLOWS]->(u2), (u3)-[:FOLLOWS]->(u4), (u6)-[:FOLLOWS]->(u3),
                           (u2)-[:MUTES]->(u1), (u4)-[:REPORTS]->(u0), (u2)-[:REPORTS]->(u0),
                           (u0)-[:DESIGNATES]->(u2), (u1)-[:ZAPS_VIA]->(u4),
                           (x)-[:FOLLOWS]->(u0), (x)-[:MUTES]->(u3), (u6)-[:FOLLOWS]->(x), (u0)-[:DESIGNATES]->(x)
                    """).consume();
        }
    }

    @AfterAll
    static void clear() {
        if (driver == null) return;
        try (Session session = driver.session()) {
            session.run("MATCH (n:NostrUser) DETACH DELETE n").consume();
        }
        driver.close();
    }

    private static GraphArrays expected() {
        return SnapshotFileTest.arrays(7, Map.of(
                Section.FOLLOWERS, Map.of(0, new int[]{1, 3}, 1, new int[]{0, 3}, 2, new int[]{0}, 3, new int[]{6}, 4, new int[]{3}),
                Section.MUTERS, Map.of(1, new int[]{2}),
                Section.REPORTERS, Map.of(0, new int[]{2, 4}),
                Section.DESIGNATED, Map.of(0, new int[]{2}),
                Section.ZAP_SIGNERS, Map.of(1, new int[]{4})
        ), Map.of(2, "IMPERSONATION", 3, "NOT_LISTED"));
    }

    private static void assertSame(GraphArrays expected, GraphArrays actual) {
        assertEquals(expected.userCount(), actual.userCount());
        for (Section section : Section.values()) {
            assertArrayEquals(expected.offsets()[section.ordinal()], actual.offsets()[section.ordinal()], section + " offsets");
            assertArrayEquals(expected.members()[section.ordinal()], actual.members()[section.ordinal()], section + " members");
        }
        assertArrayEquals(expected.nip05(), actual.nip05());
    }

    @Test
    void loadsEverySectionOverSeveralRangesAndSessions() throws Exception {
        assertSame(expected(), new SnapshotLoader(driver, 3, 2).load());
    }

    @Test
    void oneRangeGivesTheSameGraph() throws Exception {
        assertSame(expected(), new SnapshotLoader(driver, 1, 1000).load());
    }

    @Test
    void usersAddedAfterTheIdSpaceWasFixedAreLeftOut() throws Exception {
        GraphArrays expected = SnapshotFileTest.arrays(4, Map.of(
                Section.FOLLOWERS, Map.of(0, new int[]{1, 3}, 1, new int[]{0, 3}, 2, new int[]{0}),
                Section.MUTERS, Map.of(1, new int[]{2}),
                Section.REPORTERS, Map.of(0, new int[]{2}),
                Section.DESIGNATED, Map.of(0, new int[]{2})
        ), Map.of(2, "IMPERSONATION", 3, "NOT_LISTED"));
        assertSame(expected, new SnapshotLoader(driver, 2, 3).load(4));
    }

    @Test
    void theFileHoldsWhatNeo4jHolds() throws Exception {
        GraphArrays loaded = new SnapshotLoader(driver, 2, 3).load();
        Path file = dir.resolve("graph.bin");
        SnapshotFile.write(loaded, file, 1, 0);
        GraphSnapshot snapshot = GraphSnapshot.open(file);
        assertArrayEquals(new int[]{0, 1, 4}, snapshot.section(Section.FOLLOWS).of(3));
        assertArrayEquals(new int[]{3}, snapshot.section(Section.FOLLOWS).of(6));
        assertArrayEquals(new int[0], snapshot.section(Section.FOLLOWS).of(5));
        assertArrayEquals(new int[]{2}, snapshot.section(Section.DESIGNATED).of(0));
        assertEquals("NOT_LISTED", snapshot.nip05Status(3));
        assertEquals(null, snapshot.nip05Status(4));
        assertEquals(Arrays.stream(loaded.members()).mapToInt(m -> m.length).sum(),
                Arrays.stream(Section.values()).mapToInt(s -> snapshot.section(s).size()).sum());
    }
}
