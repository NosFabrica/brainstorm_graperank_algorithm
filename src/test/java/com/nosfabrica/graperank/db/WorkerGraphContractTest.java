package com.nosfabrica.graperank.db;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.neo4j.driver.AuthTokens;
import org.neo4j.driver.Driver;
import org.neo4j.driver.GraphDatabase;
import org.neo4j.driver.Session;
import org.neo4j.driver.Values;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * What every {@link WorkerGraph} answers for one seeded graph, by User id: the follow walk,
 * penalised NIP-05 statuses, incoming relationships and designations. The seed goes to Neo4j and
 * the Scorecard database; an implementation reads it its own way. Needs a Neo4j and a Postgres,
 * whose test tables it truncates:
 *
 *   WORKER_IT=1 WORKER_IT_NEO4J=bolt://127.0.0.1:7699 WORKER_IT_NEO4J_PASSWORD=...
 *   WORKER_IT_PG_HOST=127.0.0.1 WORKER_IT_PG_PORT=54339 WORKER_IT_PG_PASSWORD=...
 *
 * The tables are created here as the server's migrations create them.
 */
public abstract class WorkerGraphContractTest {

    private static final String NEO4J = env("WORKER_IT_NEO4J", "bolt://127.0.0.1:7687");
    private static final String NEO4J_PASSWORD = env("WORKER_IT_NEO4J_PASSWORD", "testpassword");
    private static final String PG_HOST = env("WORKER_IT_PG_HOST", "127.0.0.1");
    private static final String PG_PORT = env("WORKER_IT_PG_PORT", "5432");
    private static final String PG_DB = env("WORKER_IT_PG_DB", "scorecard");
    private static final String PG_USER = env("WORKER_IT_PG_USER", "postgres");
    private static final String PG_PASSWORD = env("WORKER_IT_PG_PASSWORD", "test");

    private static String env(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }

    private static String key(char c) {
        return String.valueOf(c).repeat(64);
    }

    // observer -> a -> c -> observer (a cycle), observer -> b, a -> noId. d is no longer
    // reached but keeps a stored score; e is reached by nobody and is penalised.
    static final String OBSERVER = key('0');
    static final String A = key('a');
    static final String B = key('b');
    static final String C = key('c');
    static final String D = key('d');
    static final String E = key('e');
    static final String NO_ID = key('f');
    static final String NEW_OBSERVER = key('1');

    static Driver driver;
    static Neo4jHelper neo4j;
    static PostgresHelper postgres;
    static final Map<String, Integer> IDS = new HashMap<>();

    /** The implementation under test, reading the seeded graph. */
    protected abstract WorkerGraph graph() throws Exception;

    protected static Driver driver() {
        return driver;
    }

    protected static Neo4jHelper neo4jHelper() {
        return neo4j;
    }

    protected static StoredScores stored() {
        return postgres;
    }

    protected static int idOf(String pubkey) {
        return IDS.get(pubkey);
    }

    protected static String observerKey() {
        return OBSERVER;
    }

    protected static String newObserverKey() {
        return NEW_OBSERVER;
    }

    static int id(String pubkey) {
        return IDS.get(pubkey);
    }

    private static Connection postgres() throws Exception {
        return DriverManager.getConnection("jdbc:postgresql://" + PG_HOST + ":" + PG_PORT + "/" + PG_DB, PG_USER, PG_PASSWORD);
    }

    @BeforeAll
    static void seed() throws Exception {
        driver = GraphDatabase.driver(NEO4J, AuthTokens.basic("neo4j", NEO4J_PASSWORD));
        neo4j = new Neo4jHelper(NEO4J, "neo4j", NEO4J_PASSWORD);
        postgres = new PostgresHelper(PG_HOST, PG_PORT, PG_DB, PG_USER, PG_PASSWORD);
        Map<String, Integer> ids = IDS;
        try (Connection connection = postgres(); Statement statement = connection.createStatement()) {
            statement.execute("CREATE SEQUENCE IF NOT EXISTS nostr_user_id_seq AS integer");
            statement.execute("CREATE TABLE IF NOT EXISTS nostr_user (id integer PRIMARY KEY DEFAULT nextval('nostr_user_id_seq'), pubkey text NOT NULL UNIQUE)");
            statement.execute("CREATE TABLE IF NOT EXISTS scorecard (observer_id integer NOT NULL, observee_id integer NOT NULL, influence double precision, hops smallint, verified_followers integer, PRIMARY KEY (observer_id, observee_id))");
            statement.execute("TRUNCATE scorecard, nostr_user");
            try (PreparedStatement insert = connection.prepareStatement("INSERT INTO nostr_user (pubkey) VALUES (?) RETURNING id")) {
                for (String pubkey : List.of(OBSERVER, A, B, C, D, E, NEW_OBSERVER)) {
                    insert.setString(1, pubkey);
                    try (var rows = insert.executeQuery()) {
                        rows.next();
                        ids.put(pubkey, rows.getInt(1));
                    }
                }
            }
            // Not exactly representable in single precision; a zero count; a null count.
            Object[][] scores = {
                    {OBSERVER, 1.0, 0, 3}, {A, 0.7512345678901234, 1, 12}, {B, 0.05, 1, 0},
                    {C, 0.3, 2, null}, {D, 0.2, 3, 1}};
            try (PreparedStatement insert = connection.prepareStatement("INSERT INTO scorecard VALUES (?, ?, ?, ?, ?)")) {
                for (Object[] score : scores) {
                    insert.setInt(1, ids.get(OBSERVER));
                    insert.setInt(2, ids.get((String) score[0]));
                    insert.setDouble(3, (Double) score[1]);
                    insert.setInt(4, (Integer) score[2]);
                    insert.setObject(5, score[3]);
                    insert.execute();
                }
            }
            try (Session session = driver.session()) {
                session.run("MATCH (n:NostrUser) WHERE n.pubkey IN $pubkeys DETACH DELETE n",
                        Values.parameters("pubkeys", List.of(OBSERVER, A, B, C, D, E, NO_ID, NEW_OBSERVER))).consume();
                for (Map.Entry<String, Integer> entry : ids.entrySet()) {
                    session.run("CREATE (:NostrUser {pubkey: $pubkey, user_id: $id})",
                            Values.parameters("pubkey", entry.getKey(), "id", entry.getValue())).consume();
                }
                session.run("CREATE INDEX nostr_user_nip05_status IF NOT EXISTS FOR (u:NostrUser) ON (u.nip05_status)").consume();
                session.run("CREATE (:NostrUser {pubkey: $pubkey})", Values.parameters("pubkey", NO_ID)).consume();
                String[][] edges = {{OBSERVER, "FOLLOWS", A}, {OBSERVER, "FOLLOWS", B}, {A, "FOLLOWS", C},
                        {C, "FOLLOWS", OBSERVER}, {A, "FOLLOWS", NO_ID}, {NEW_OBSERVER, "FOLLOWS", A},
                        {NO_ID, "FOLLOWS", B}, {C, "FOLLOWS", B}, {B, "MUTES", A}, {D, "REPORTS", A},
                        {A, "DESIGNATES", E}, {A, "ZAPS_VIA", D}, {A, "DESIGNATES", NO_ID}};
                for (String[] edge : edges) {
                    session.run("MATCH (x:NostrUser {pubkey: $from}), (y:NostrUser {pubkey: $to}) CREATE (x)-[:" + edge[1] + "]->(y)",
                            Values.parameters("from", edge[0], "to", edge[2])).consume();
                }
                String[][] statuses = {{A, "NOT_LISTED"}, {B, "VERIFIED"}, {E, "IMPERSONATION"}, {NO_ID, "NOT_LISTED"}};
                for (String[] status : statuses) {
                    session.run("MATCH (n:NostrUser {pubkey: $pubkey}) SET n.nip05_status = $status",
                            Values.parameters("pubkey", status[0], "status", status[1])).consume();
                }
            }
        }
    }

    @AfterAll
    static void close() {
        try (Session session = driver.session()) {
            session.run("MATCH (n:NostrUser) WHERE n.pubkey IN $pubkeys DETACH DELETE n",
                    Values.parameters("pubkeys", List.of(OBSERVER, A, B, C, D, E, NO_ID, NEW_OBSERVER))).consume();
        }
        neo4j.close();
        driver.close();
    }

    @Test
    void theWalkGivesIdsAndHopsOfUsersWithAnId() throws Exception {
        try (WorkerGraph graph = graph()) {
            Walk walk = graph.walk(id(OBSERVER));
            Map<Integer, Integer> hops = new HashMap<>();
            for (int i = 0; i < walk.ids().length; i++) hops.put(walk.ids()[i], walk.hops()[i]);
            assertEquals(Map.of(id(A), 1, id(B), 1, id(C), 2), hops);
        }
    }

    @Test
    void anObserverWithoutANodeReachesNobody() throws Exception {
        try (WorkerGraph graph = graph()) {
            assertEquals(0, graph.walk(2147483000).ids().length);
        }
    }

    @Test
    void onlyPenalisedNip05StatusesAreGiven() throws Exception {
        try (WorkerGraph graph = graph()) {
            assertEquals(Map.of(id(A), "NOT_LISTED", id(E), "IMPERSONATION"),
                    graph.penalisedNip05Of(new int[]{id(A), id(B), id(C), id(E), 2147483000}));
        }
    }

    @Test
    void incomingRatersAreGroupedByRateeAndAscending() throws Exception {
        try (WorkerGraph graph = graph()) {
            IncomingRelationships incoming = graph.incoming(new int[]{id(B), id(A)});
            List<List<Integer>> follows = new ArrayList<>();
            for (int[] pair : new int[][]{{id(A), id(OBSERVER)}, {id(A), id(NEW_OBSERVER)}, {id(B), id(OBSERVER)}, {id(B), id(C)}}) {
                follows.add(List.of(pair[0], pair[1]));
            }
            follows.sort(java.util.Comparator.<List<Integer>>comparingInt(p -> p.get(0)).thenComparingInt(p -> p.get(1)));
            assertEquals(follows, pairs(incoming.follows()));
            assertEquals(List.of(List.of(id(A), id(B))), pairs(incoming.mutes()));
            assertEquals(List.of(List.of(id(A), id(D))), pairs(incoming.reports()));
        }
    }

    @Test
    void designationsAndZapSignersAreOneAscendingSet() throws Exception {
        try (WorkerGraph graph = graph()) {
            Map<Integer, int[]> chosen = graph.designations(new int[]{id(A), id(B)});
            assertEquals(java.util.Set.of(id(A)), chosen.keySet());
            int[] expected = java.util.stream.IntStream.of(id(D), id(E)).sorted().toArray();
            org.junit.jupiter.api.Assertions.assertArrayEquals(expected, chosen.get(id(A)));
        }
    }

    private static List<List<Integer>> pairs(Edges edges) {
        List<List<Integer>> out = new ArrayList<>();
        for (int i = 0; i < edges.size(); i++) out.add(List.of(edges.ratee(i), edges.rater(i)));
        return out;
    }
}
