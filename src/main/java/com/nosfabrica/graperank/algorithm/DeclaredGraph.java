package com.nosfabrica.graperank.algorithm;

import com.nosfabrica.graperank.db.IncomingRelationships;
import com.nosfabrica.graperank.db.Input;
import com.nosfabrica.graperank.db.Walk;
import com.nosfabrica.graperank.db.WorkerGraph;

import java.util.Map;
import java.util.Set;

/** A run's graph as one algorithm may read it: the inputs it declared, and a refusal for the rest. */
final class DeclaredGraph implements WorkerGraph {

    private final WorkerGraph graph;
    private final Set<Input> declared;

    DeclaredGraph(WorkerGraph graph, Set<Input> declared) {
        this.graph = graph;
        this.declared = declared;
    }

    static void require(Set<Input> declared, Input input) {
        if (!declared.contains(input)) {
            throw new IllegalStateException(input.label() + " is not among the algorithm's declared inputs");
        }
    }

    @Override
    public String type() {
        return graph.type();
    }

    @Override
    public Walk walk(int observer) {
        require(declared, Input.FOLLOW_WALK);
        return graph.walk(observer);
    }

    @Override
    public Map<Integer, String> penalisedNip05Of(int[] ids) {
        require(declared, Input.NIP05_STATUS);
        return graph.penalisedNip05Of(ids);
    }

    @Override
    public IncomingRelationships incoming(int[] ratees) {
        require(declared, Input.INCOMING_RELATIONSHIPS);
        return graph.incoming(ratees);
    }

    @Override
    public Map<Integer, int[]> designations(int[] designators) {
        require(declared, Input.DESIGNATIONS);
        return graph.designations(designators);
    }

    @Override
    public long asOfMillis() {
        return graph.asOfMillis();
    }

    @Override
    public int parallelism() {
        return graph.parallelism();
    }
}
