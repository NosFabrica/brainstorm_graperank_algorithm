package com.nosfabrica.graperank.db;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/** The graph read from Neo4j per batch over several sessions: the fallback when no snapshot exists. */
public class Neo4jWorkerGraph implements WorkerGraph {

    /** The inputs this graph provides. */
    public static final Set<Input> INPUTS = Set.of(
            Input.FOLLOW_WALK, Input.INCOMING_RELATIONSHIPS, Input.DESIGNATIONS, Input.NIP05_STATUS);

    private final Neo4jHelper graph;
    private final int sessions;

    public Neo4jWorkerGraph(Neo4jHelper graph, int sessions) {
        this.graph = graph;
        this.sessions = sessions;
    }

    @Override
    public String type() {
        return "neo4j";
    }

    @Override
    public Walk walk(int observer) {
        return graph.walk(observer);
    }

    /** One indexed read of everyone penalised (few users are), not one lookup per id. */
    @Override
    public Map<Integer, String> penalisedNip05Of(int[] ids) {
        Map<Integer, String> all = graph.penalisedNip05();
        Map<Integer, String> out = new HashMap<>();
        for (int id : ids) {
            String status = all.get(id);
            if (status != null) out.put(id, status);
        }
        return out;
    }

    @Override
    public IncomingRelationships incoming(int[] ratees) {
        return graph.incoming(ratees);
    }

    @Override
    public Map<Integer, int[]> designations(int[] designators) {
        return graph.designations(designators);
    }

    @Override
    public int parallelism() {
        return sessions;
    }
}
