package com.nosfabrica.graperank.db;

import java.util.Map;

/** Relationships read from the graph per batch, by User id, over several sessions. */
public class Neo4jRelationshipsCache implements IRelationshipsCache {

    private final Neo4jHelper graph;
    private final int sessions;

    public Neo4jRelationshipsCache(Neo4jHelper graph, int sessions) {
        this.graph = graph;
        this.sessions = sessions;
    }

    @Override
    public int maxConcurrentFetches() {
        return sessions;
    }

    @Override
    public IncomingRelationships getIncomingBulk(int[] ratees) {
        return graph.incoming(ratees);
    }

    @Override
    public Map<Integer, int[]> getDesignationsBulk(int[] designators) {
        return graph.designations(designators);
    }
}
