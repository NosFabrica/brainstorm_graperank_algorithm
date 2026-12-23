package com.nosfabrica.graperank.db;

import java.util.Map;

/** The graph as one run reads it, by User id. Opened at a run's start, closed at its end. */
public interface WorkerGraph extends AutoCloseable {

    /** `neo4j` or `snapshot`, for the logs. */
    String type();

    /** Everyone the Observer reaches by follows and how far; empty when nobody. */
    Walk walk(int observer);

    /** The penalised NIP-05 status of each of [ids] that has one. */
    Map<Integer, String> penalisedNip05Of(int[] ids);

    /** Who follows, mutes and reports each of [ratees]: ratees ascending, each one's raters together and ascending.
     * Raters may be users the run does not score. Called from up to {@link #parallelism()} threads. */
    IncomingRelationships incoming(int[] ratees);

    /** The ids each of [designators] chose, ascending: their kind-10040 keys and the signer of
     * their zap receipts. One with none is absent. Called from up to {@link #parallelism()} threads. */
    Map<Integer, int[]> designations(int[] designators);

    /** How fresh this graph is, as epoch millis: now for a live graph, the build time for a
     * snapshot. A run on an older graph than the Observer's last write must not delete what that
     * write stored. */
    default long asOfMillis() {
        return System.currentTimeMillis();
    }

    /** How many batches the run may read at once. */
    int parallelism();

    @Override
    default void close() {
    }
}
