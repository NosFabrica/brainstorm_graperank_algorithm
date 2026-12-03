package com.nosfabrica.graperank.db;

import com.nosfabrica.graperank.grape.Constants;
import org.neo4j.driver.AuthTokens;
import org.neo4j.driver.Driver;
import org.neo4j.driver.GraphDatabase;
import org.neo4j.driver.Record;
import org.neo4j.driver.Session;
import org.neo4j.driver.Value;
import org.neo4j.driver.Values;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Graph reads by User id. A node without a `user_id` is never returned. */
public class Neo4jHelper implements AutoCloseable {

    private static final List<String> PENALISED = List.copyOf(Constants.PENALISED_NIP05_STATUSES);

    private final Driver driver;

    public Neo4jHelper(String uri, String username, String passwd) {
        this(GraphDatabase.driver(uri, AuthTokens.basic(username, passwd)));
    }

    public Neo4jHelper(Driver driver) {
        this.driver = driver;
    }

    @Override
    public void close() {
        driver.close();
    }

    public Driver driver() {
        return driver;
    }

    /** One pruning BFS from the Observer. Group on the node, not on its properties: grouping on
     * properties returned wrong values on Neo4j 5.26. */
    public Walk walk(int observer) {
        String query = "MATCH p = (user:NostrUser {user_id: $id})-[:FOLLOWS*1..]->(other:NostrUser) " +
                "WHERE other <> user " +
                "WITH other, min(length(p)) AS hops " +
                "RETURN other.user_id AS id, hops";
        try (Session session = driver.session()) {
            List<Record> records = session.executeRead(tx -> tx.run(query, Values.parameters("id", observer)).list());
            int[] ids = new int[records.size()];
            int[] hops = new int[records.size()];
            int kept = 0;
            for (Record record : records) {
                if (record.get("id").isNull()) continue;
                ids[kept] = record.get("id").asInt();
                hops[kept++] = record.get("hops").asInt();
            }
            return new Walk(java.util.Arrays.copyOf(ids, kept), java.util.Arrays.copyOf(hops, kept), records.size() - kept);
        }
    }

    /** Everyone with a penalised NIP-05 status, through the `nostr_user_nip05_status` index. */
    public Map<Integer, String> penalisedNip05() {
        String query = "MATCH (u:NostrUser) WHERE u.nip05_status IN $penalised AND u.user_id IS NOT NULL " +
                "RETURN u.user_id AS id, u.nip05_status AS status";
        Map<Integer, String> statuses = new HashMap<>();
        try (Session session = driver.session()) {
            for (Record record : session.executeRead(tx -> tx.run(query, Values.parameters("penalised", PENALISED)).list())) {
                statuses.put(record.get("id").asInt(), record.get("status").asString());
            }
        }
        return statuses;
    }

    /** Who follows, mutes and reports each of [ratees]; raters without an id are left out. */
    public IncomingRelationships incoming(int[] ratees) {
        Edges follows = new Edges();
        Edges mutes = new Edges();
        Edges reports = new Edges();
        if (ratees.length == 0) return new IncomingRelationships(follows, mutes, reports);
        String query = "UNWIND $ids AS id MATCH (t:NostrUser {user_id: id}) RETURN id, " +
                "[(s:NostrUser)-[:FOLLOWS]->(t) WHERE s.user_id IS NOT NULL | s.user_id] AS followers, " +
                "[(s:NostrUser)-[:MUTES]->(t) WHERE s.user_id IS NOT NULL | s.user_id] AS muters, " +
                "[(s:NostrUser)-[:REPORTS]->(t) WHERE s.user_id IS NOT NULL | s.user_id] AS reporters " +
                "ORDER BY id";
        try (Session session = driver.session()) {
            session.executeRead(tx -> {
                var result = tx.run(query, Values.parameters("ids", ints(ratees)));
                while (result.hasNext()) {
                    Record record = result.next();
                    int ratee = record.get("id").asInt();
                    follows.addAll(ratee, ints(record.get("followers")));
                    mutes.addAll(ratee, ints(record.get("muters")));
                    reports.addAll(ratee, ints(record.get("reporters")));
                }
                return null;
            });
        }
        return new IncomingRelationships(follows, mutes, reports);
    }

    /** What each of [designators] designated, and the signer of their zap receipts, ascending.
     * One with neither is absent. */
    public Map<Integer, int[]> designations(int[] designators) {
        Map<Integer, int[]> chosen = new HashMap<>();
        if (designators.length == 0) return chosen;
        String query = "UNWIND $ids AS id MATCH (u:NostrUser {user_id: id}) " +
                "WHERE (u)-[:DESIGNATES|ZAPS_VIA]->() RETURN id, " +
                "[(u)-[:DESIGNATES|ZAPS_VIA]->(d:NostrUser) WHERE d.user_id IS NOT NULL | d.user_id] AS chosen";
        try (Session session = driver.session()) {
            for (Record record : session.executeRead(tx -> tx.run(query,
                    Values.parameters("ids", ints(designators))).list())) {
                int[] ids = java.util.Arrays.stream(ints(record.get("chosen"))).sorted().distinct().toArray();
                if (ids.length > 0) chosen.put(record.get("id").asInt(), ids);
            }
        }
        return chosen;
    }

    /** The Observer's outgoing follows, mutes, reports and designations, one read; none without a node. */
    public ObserverRelationships observerRelationships(int observer) {
        String query = "MATCH (u:NostrUser {user_id: $id}) RETURN " +
                "[(u)-[:FOLLOWS]->(t:NostrUser) WHERE t.user_id IS NOT NULL | t.user_id] AS follows, " +
                "[(u)-[:MUTES]->(t:NostrUser) WHERE t.user_id IS NOT NULL | t.user_id] AS mutes, " +
                "[(u)-[:REPORTS]->(t:NostrUser) WHERE t.user_id IS NOT NULL | t.user_id] AS reports, " +
                "[(u)-[:DESIGNATES|ZAPS_VIA]->(t:NostrUser) WHERE t.user_id IS NOT NULL | t.user_id] AS designations";
        try (Session session = driver.session()) {
            List<Record> records = session.executeRead(tx -> tx.run(query, Values.parameters("id", observer)).list());
            if (records.isEmpty()) return ObserverRelationships.NONE;
            Record record = records.get(0);
            return new ObserverRelationships(ascending(record.get("follows")), ascending(record.get("mutes")),
                    ascending(record.get("reports")), ascending(record.get("designations")));
        }
    }

    private static int[] ascending(Value list) {
        return java.util.Arrays.stream(ints(list)).sorted().distinct().toArray();
    }

    private static List<Integer> ints(int[] values) {
        List<Integer> out = new ArrayList<>(values.length);
        for (int value : values) out.add(value);
        return out;
    }

    private static int[] ints(Value list) {
        int[] out = new int[list.size()];
        for (int i = 0; i < out.length; i++) out[i] = list.get(i).asInt();
        return out;
    }
}
