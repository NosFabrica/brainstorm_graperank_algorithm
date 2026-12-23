package com.nosfabrica.graperank.algorithm;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.nosfabrica.graperank.db.Input;
import com.nosfabrica.graperank.db.Walk;

import java.util.List;
import java.util.Set;

/** About the smallest algorithm there is: everyone the Observer reaches, at an Influence that
 * falls with distance, compromised keys at 0. It reads the follow walk and gives no extras. The worked example of
 * `docs/adding-an-algorithm.md`, held to the contract tests. */
public final class ByDistance implements ScoreAlgorithm<Void> {
    public String name() { return "by_distance"; }
    public int revision() { return 1; }
    public Declaration declaration() {
        return new Declaration(false, Set.of(Input.FOLLOW_WALK), List.of(), null);
    }
    public Set<String> requiredParams() { return Set.of(); }
    public ObjectNode defaultParams() { return JsonNodeFactory.instance.objectNode(); }
    public Void parseParams(JsonNode payload) {
        if (payload == null || payload.isNull()) throw new IllegalArgumentException("params missing");
        return null;
    }
    public ScoredRun run(RunRequest request, Void params, RunContext context) {
        Walk walk = context.graph().walk(request.observer());
        int n = walk.ids().length;
        int[] ids = new int[n + 1];
        double[] influence = new double[n + 1];
        int[] hops = new int[n + 1];
        ids[0] = request.observer();
        influence[0] = 1.0;
        for (int i = 0; i < n; i++) {
            ids[i + 1] = walk.ids()[i];
            hops[i + 1] = walk.hops()[i];
            // A compromised key is held at 0. Nobody rates anybody here, so that is all of it.
            influence[i + 1] = request.compromised().contains(walk.ids()[i]) ? 0.0 : 1.0 / (1 + walk.hops()[i]);
        }
        return new ScoredRun(new Scorecards(ids, influence, hops), 0, n > 0, null);
    }
    public double verifiedLine(Void params) { return 0.02; }

    @Override
    public String toString() { return name(); }
}
