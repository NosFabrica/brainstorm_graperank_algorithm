package com.nosfabrica.graperank.stream;

/** Which graph a run reads. An admin request may name one (`worker_graph`); anything else takes
 * the snapshot when one is available, else Neo4j. A named graph that is unknown or not available
 * fails the run: a bench must not silently read another one. */
final class GraphChoice {

    static final String NEO4J = "neo4j";
    static final String SNAPSHOT = "snapshot";

    private GraphChoice() {}

    static String resolve(String requested, boolean snapshotAvailable) {
        if (requested == null) return snapshotAvailable ? SNAPSHOT : NEO4J;
        return switch (requested) {
            case NEO4J -> NEO4J;
            case SNAPSHOT -> {
                if (!snapshotAvailable) throw new IllegalArgumentException("worker_graph=snapshot: no snapshot is available");
                yield SNAPSHOT;
            }
            default -> throw new IllegalArgumentException("worker_graph must be neo4j or snapshot, got: " + requested);
        };
    }
}
