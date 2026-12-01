package com.nosfabrica.graperank.snapshot;

import org.neo4j.driver.Driver;
import org.neo4j.driver.Record;
import org.neo4j.driver.Session;
import org.neo4j.driver.Value;
import org.neo4j.driver.Values;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Reads the whole graph from Neo4j into {@link GraphArrays}: id ranges over several sessions,
 * found through the `user_id` constraint. Nodes without a `user_id`, and edges to or from them,
 * are left out and counted. Users added after the load began are left out too: the id space is fixed first.
 */
public final class SnapshotLoader {

    /** The sections read from Neo4j, in query column order; {@link Section#FOLLOWS} is derived. */
    private static final Section[] LOADED = {
            Section.FOLLOWERS, Section.MUTERS, Section.REPORTERS, Section.DESIGNATED, Section.ZAP_SIGNERS};

    private static final String RANGE_QUERY =
            "MATCH (u:NostrUser) WHERE u.user_id >= $lo AND u.user_id < $hi RETURN u.user_id AS id, "
                    + "[(s:NostrUser)-[:FOLLOWS]->(u) WHERE s.user_id < $users | s.user_id] AS c0, "
                    + "[(s:NostrUser)-[:MUTES]->(u) WHERE s.user_id < $users | s.user_id] AS c1, "
                    + "[(s:NostrUser)-[:REPORTS]->(u) WHERE s.user_id < $users | s.user_id] AS c2, "
                    + "[(u)-[:DESIGNATES]->(d:NostrUser) WHERE d.user_id < $users | d.user_id] AS c3, "
                    + "[(u)-[:ZAPS_VIA]->(z:NostrUser) WHERE z.user_id < $users | z.user_id] AS c4, "
                    + "CASE WHEN u.nip05_status IN $penalised THEN u.nip05_status END AS nip05 ORDER BY id";

    private final Driver driver;
    private final int sessions;
    private final int idsPerQuery;

    public SnapshotLoader(Driver driver, int sessions, int idsPerQuery) {
        this.driver = driver;
        this.sessions = sessions;
        this.idsPerQuery = idsPerQuery;
    }

    public GraphArrays load() throws InterruptedException {
        try (Session session = driver.session()) {
            Value max = session.run("MATCH (u:NostrUser) WHERE u.user_id IS NOT NULL RETURN max(u.user_id) AS id")
                    .single().get("id");
            return load(max.isNull() ? 0 : max.asInt() + 1);
        }
    }

    /** Loads ids below `userCount`; members at or above it are dropped. */
    GraphArrays load(int userCount) throws InterruptedException {
        long start = System.nanoTime();
        long withoutId;
        try (Session session = driver.session()) {
            withoutId = session.run("MATCH (u:NostrUser) WHERE u.user_id IS NULL RETURN count(u) AS n")
                    .single().get("n").asLong();
        }

        List<Chunk> chunks = new ArrayList<>();
        ExecutorService pool = Executors.newFixedThreadPool(sessions);
        try {
            List<Future<Chunk>> futures = new ArrayList<>();
            for (int lo = 0; lo < userCount; lo += idsPerQuery) {
                int low = lo;
                int high = (int) Math.min((long) lo + idsPerQuery, userCount);
                futures.add(pool.submit(() -> readRange(low, high, userCount)));
            }
            for (Future<Chunk> future : futures) chunks.add(future.get());
        } catch (ExecutionException e) {
            throw new IllegalStateException("Graph snapshot load failed", e.getCause());
        } finally {
            pool.shutdownNow();
        }

        int sectionCount = Section.values().length;
        int[][] offsets = new int[sectionCount][];
        int[][] members = new int[sectionCount][];
        byte[] nip05 = new byte[userCount];
        for (int c = 0; c < LOADED.length; c++) {
            long total = 0;
            for (Chunk chunk : chunks) total += chunk.members[c].size;
            if (total > Integer.MAX_VALUE - 8) throw new IllegalStateException(LOADED[c] + " has " + total + " edges, more than a section holds");
            int[] sectionOffsets = new int[userCount + 1];
            int[] sectionMembers = new int[(int) total];
            int at = 0;
            for (Chunk chunk : chunks) {
                for (int i = 0; i < chunk.counts[c].length; i++) {
                    sectionOffsets[chunk.lo + i + 1] = sectionOffsets[chunk.lo + i] + chunk.counts[c][i];
                }
                System.arraycopy(chunk.members[c].values, 0, sectionMembers, at, chunk.members[c].size);
                at += chunk.members[c].size;
            }
            offsets[LOADED[c].ordinal()] = sectionOffsets;
            members[LOADED[c].ordinal()] = sectionMembers;
        }
        for (Chunk chunk : chunks) System.arraycopy(chunk.nip05, 0, nip05, chunk.lo, chunk.nip05.length);
        chunks.clear();

        int followers = Section.FOLLOWERS.ordinal();
        int[][] follows = GraphArrays.invert(userCount, offsets[followers], members[followers]);
        offsets[Section.FOLLOWS.ordinal()] = follows[0];
        members[Section.FOLLOWS.ordinal()] = follows[1];

        GraphArrays graph = new GraphArrays(userCount, offsets, members, nip05);
        StringBuilder counts = new StringBuilder();
        for (Section section : Section.values()) {
            counts.append(' ').append(section.name().toLowerCase()).append('=').append(members[section.ordinal()].length);
        }
        System.out.printf("Graph snapshot loaded in %.1f s: %d user ids,%s; %d nodes without user_id left out%n",
                (System.nanoTime() - start) / 1e9, userCount, counts, withoutId);
        return graph;
    }

    private Chunk readRange(int lo, int hi, int userCount) {
        Chunk chunk = new Chunk(lo, hi - lo);
        try (Session session = driver.session()) {
            session.executeRead(tx -> {
                var result = tx.run(RANGE_QUERY, Values.parameters(
                        "lo", lo, "hi", hi, "users", userCount, "penalised", GraphArrays.NIP05_STATUSES));
                while (result.hasNext()) {
                    Record record = result.next();
                    int index = record.get("id").asInt() - lo;
                    for (int c = 0; c < LOADED.length; c++) {
                        chunk.counts[c][index] = chunk.members[c].addSorted(record.get("c" + c));
                    }
                    Value nip05 = record.get("nip05");
                    chunk.nip05[index] = nip05.isNull() ? 0 : GraphArrays.nip05Code(nip05.asString());
                }
                return null;
            });
        }
        return chunk;
    }

    /** One id range's lists, appended in id order. */
    private static final class Chunk {
        final int lo;
        final int[][] counts;
        final IntList[] members;
        final byte[] nip05;

        Chunk(int lo, int ids) {
            this.lo = lo;
            this.counts = new int[LOADED.length][ids];
            this.members = new IntList[LOADED.length];
            for (int c = 0; c < LOADED.length; c++) members[c] = new IntList();
            this.nip05 = new byte[ids];
        }
    }

    private static final class IntList {
        int[] values;
        int size;

        IntList() {
            values = new int[1024];
        }

        int addSorted(Value list) {
            int count = list.size();
            if (size + count > values.length) values = Arrays.copyOf(values, Math.max(values.length * 2, size + count));
            for (int i = 0; i < count; i++) values[size + i] = list.get(i).asInt();
            Arrays.sort(values, size, size + count);
            size += count;
            return count;
        }
    }
}
