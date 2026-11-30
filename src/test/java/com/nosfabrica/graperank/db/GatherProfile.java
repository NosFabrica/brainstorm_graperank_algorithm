package com.nosfabrica.graperank.db;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.neo4j.driver.Driver;
import org.neo4j.driver.Record;
import org.neo4j.driver.Session;
import org.neo4j.driver.Value;
import org.neo4j.driver.Values;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;

/**
 * A tool, not a test: where the Neo4j gather's time goes, for one Observer's reach, read-only.
 * PROFILE_OBSERVER_ID=<User id>, PROFILE_NEO4J, PROFILE_NEO4J_PASSWORD, optional PROFILE_SESSIONS (8).
 */
@EnabledIfEnvironmentVariable(named = "PROFILE_OBSERVER_ID", matches = "[0-9]+")
class GatherProfile {

    private static final String BASE = "UNWIND $ids AS id MATCH (t:NostrUser {user_id: id}) RETURN id, "
            + "[(s:NostrUser)-[:FOLLOWS]->(t) WHERE s.user_id IS NOT NULL | s.user_id] AS followers, "
            + "[(s:NostrUser)-[:MUTES]->(t) WHERE s.user_id IS NOT NULL | s.user_id] AS muters, "
            + "[(s:NostrUser)-[:REPORTS]->(t) WHERE s.user_id IS NOT NULL | s.user_id] AS reporters";
    private static final String NO_FILTER = "UNWIND $ids AS id MATCH (t:NostrUser {user_id: id}) RETURN id, "
            + "[(s:NostrUser)-[:FOLLOWS]->(t) | s.user_id] AS followers, "
            + "[(s:NostrUser)-[:MUTES]->(t) | s.user_id] AS muters, "
            + "[(s:NostrUser)-[:REPORTS]->(t) | s.user_id] AS reporters";

    private static List<Integer> boxed(int[] ids) {
        List<Integer> out = new ArrayList<>(ids.length);
        for (int id : ids) out.add(id);
        return out;
    }

    private static int[] ints(Value list) {
        int[] out = new int[list.size()];
        for (int i = 0; i < out.length; i++) out[i] = list.get(i).asInt();
        return out;
    }

    /** Wall time of reading every batch with [read] on [sessions] threads; returns edges seen. */
    private static double timed(String label, List<int[]> batches, int sessions, Function<int[], Long> read) throws Exception {
        long start = System.nanoTime();
        AtomicLong edges = new AtomicLong();
        ExecutorService pool = Executors.newFixedThreadPool(sessions);
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int[] batch : batches) futures.add(pool.submit(() -> edges.addAndGet(read.apply(batch))));
            for (Future<?> future : futures) future.get();
        } finally {
            pool.shutdownNow();
        }
        double seconds = (System.nanoTime() - start) / 1e9;
        System.out.printf("PROFILE %-58s %6.2f s  %,d edges%n", label, seconds, edges.get());
        return seconds;
    }

    @Test
    void profile() throws Exception {
        int observer = Integer.parseInt(System.getenv("PROFILE_OBSERVER_ID"));
        int sessions = Integer.parseInt(System.getenv().getOrDefault("PROFILE_SESSIONS", "8"));
        try (Neo4jHelper graph = new Neo4jHelper(System.getenv("PROFILE_NEO4J"), "neo4j", System.getenv("PROFILE_NEO4J_PASSWORD"))) {
            Driver driver = graph.driver();
            Walk walk = graph.walk(observer);
            int[] ratees = Arrays.copyOf(walk.ids(), walk.ids().length + 1);
            ratees[walk.ids().length] = observer;
            Arrays.sort(ratees);
            List<int[]> batches = new ArrayList<>();
            for (int i = 0; i < ratees.length; i += 1000) batches.add(Arrays.copyOfRange(ratees, i, Math.min(i + 1000, ratees.length)));
            System.out.println("PROFILE " + ratees.length + " ratees, " + batches.size() + " batches, " + sessions + " sessions");

            for (int pass = 1; pass <= 2; pass++) {
                System.out.println("PROFILE pass " + pass);
                timed("1 query only, auto-commit, records consumed", batches, sessions, batch -> {
                    try (Session session = driver.session()) {
                        var result = session.run(BASE, Values.parameters("ids", boxed(batch)));
                        long n = 0;
                        while (result.hasNext()) {
                            Record r = result.next();
                            n += r.get("followers").size() + r.get("muters").size() + r.get("reporters").size();
                        }
                        return n;
                    }
                });
                timed("2 + ids decoded to int[] (prototype experiment)", batches, sessions, batch -> {
                    try (Session session = driver.session()) {
                        var result = session.run(BASE, Values.parameters("ids", boxed(batch)));
                        long n = 0;
                        while (result.hasNext()) {
                            Record r = result.next();
                            n += ints(r.get("followers")).length + ints(r.get("muters")).length + ints(r.get("reporters")).length;
                        }
                        return n;
                    }
                });
                timed("3 + asList(Value::asInt) instead of get(i)", batches, sessions, batch -> {
                    try (Session session = driver.session()) {
                        var result = session.run(BASE, Values.parameters("ids", boxed(batch)));
                        long n = 0;
                        while (result.hasNext()) {
                            Record r = result.next();
                            n += r.get("followers").asList(Value::asInt).size() + r.get("muters").asList(Value::asInt).size()
                                    + r.get("reporters").asList(Value::asInt).size();
                        }
                        return n;
                    }
                });
                timed("4 no user_id filter on raters", batches, sessions, batch -> {
                    try (Session session = driver.session()) {
                        var result = session.run(NO_FILTER, Values.parameters("ids", boxed(batch)));
                        long n = 0;
                        while (result.hasNext()) {
                            Record r = result.next();
                            n += ints(r.get("followers")).length + ints(r.get("muters")).length + ints(r.get("reporters")).length;
                        }
                        return n;
                    }
                });
                timed("5 ORDER BY id", batches, sessions, batch -> {
                    try (Session session = driver.session()) {
                        var result = session.run(BASE + " ORDER BY id", Values.parameters("ids", boxed(batch)));
                        long n = 0;
                        while (result.hasNext()) {
                            Record r = result.next();
                            n += ints(r.get("followers")).length + ints(r.get("muters")).length + ints(r.get("reporters")).length;
                        }
                        return n;
                    }
                });
                timed("6 Neo4jHelper.incoming (executeRead, ORDER BY, sort, Edges)", batches, sessions, batch -> {
                    IncomingRelationships in = graph.incoming(batch);
                    return (long) in.follows().size() + in.mutes().size() + in.reports().size();
                });
            }
        }
    }
}
