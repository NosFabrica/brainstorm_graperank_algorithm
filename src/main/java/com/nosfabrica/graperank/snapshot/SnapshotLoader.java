package com.nosfabrica.graperank.snapshot;

import org.neo4j.driver.Driver;
import org.neo4j.driver.Record;
import org.neo4j.driver.Session;
import org.neo4j.driver.Value;
import org.neo4j.driver.Values;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Writes the whole graph from Neo4j to a snapshot file: id ranges over several sessions, found
 * through the `user_id` constraint, of which only a few are on the heap at a time. Nodes without
 * a `user_id`, and edges to or from them, are left out and counted. Users added after the load
 * began are left out too: the id space is fixed first.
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

    /** The snapshot as a new temporary file in `dir`, for {@link SnapshotFile#stamp}. */
    public Path build(Path dir) throws IOException, InterruptedException {
        try (Session session = driver.session()) {
            Value max = session.run("MATCH (u:NostrUser) WHERE u.user_id IS NOT NULL RETURN max(u.user_id) AS id")
                    .single().get("id");
            return build(dir, max.isNull() ? 0 : max.asInt() + 1);
        }
    }

    /** Reads ids below `userCount`; members at or above it are dropped. */
    Path build(Path dir, int userCount) throws IOException, InterruptedException {
        long start = System.nanoTime();
        long withoutId;
        try (Session session = driver.session()) {
            withoutId = session.run("MATCH (u:NostrUser) WHERE u.user_id IS NULL RETURN count(u) AS n")
                    .single().get("n").asLong();
        }

        ExecutorService pool = Executors.newFixedThreadPool(sessions);
        try (StreamingSnapshotWriter writer = new StreamingSnapshotWriter(dir, userCount)) {
            Deque<Future<Chunk>> inFlight = new ArrayDeque<>();
            int next = 0;
            while (next < userCount || !inFlight.isEmpty()) {
                while (next < userCount && inFlight.size() < 2 * sessions) {
                    int low = next;
                    int high = (int) Math.min((long) low + idsPerQuery, userCount);
                    inFlight.add(pool.submit(() -> readRange(low, high, userCount)));
                    next = high;
                }
                Chunk chunk = inFlight.remove().get();
                for (int c = 0; c < LOADED.length; c++) writer.append(LOADED[c], chunk.counts[c], chunk.members[c].values);
                writer.appendNip05(chunk.nip05);
            }
            Path file = writer.finish();
            StringBuilder counts = new StringBuilder();
            for (Section section : Section.values()) {
                counts.append(' ').append(section.name().toLowerCase()).append('=').append(writer.memberCount(section));
            }
            System.out.printf("Graph snapshot loaded in %.1f s: %d user ids,%s; %d nodes without user_id left out%n",
                    (System.nanoTime() - start) / 1e9, userCount, counts, withoutId);
            return file;
        } catch (ExecutionException e) {
            throw new IllegalStateException("Graph snapshot load failed", e.getCause());
        } finally {
            pool.shutdownNow();
        }
    }

    private Chunk readRange(int lo, int hi, int userCount) {
        Chunk chunk = new Chunk(hi - lo);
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
        final int[][] counts;
        final IntList[] members;
        final byte[] nip05;

        Chunk(int ids) {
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
