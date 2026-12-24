package com.nosfabrica.graperank.algorithm;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.nosfabrica.graperank.db.Input;
import com.nosfabrica.graperank.grape.GrapeRankResult;

import java.util.Set;

/** One way of scoring an Observer's network, registered under a unique name. `P` is its params. */
public interface ScoreAlgorithm<P> {

    /** Unique, never reused: what a run and its result name. */
    String name();

    /** Goes up only when scores can change. */
    int revision();

    Declaration declaration();

    /** The params a run must send. */
    Set<String> requiredParams();

    /** Params every run can fall back on, as a run would send them. */
    ObjectNode defaultParams();

    /** @throws IllegalArgumentException when the payload is absent or a required param is missing. */
    P parseParams(JsonNode payload);

    /** Scores the request's Observer's network. */
    ScoredRun run(RunRequest request, P params, RunContext context);

    /** The Influence a user must be above for the tier bands to apply, under these params. */
    double verifiedLine(P params);

    /** Reads the payload once, so a malformed one is refused before anything is opened. */
    default PreparedRun prepare(JsonNode payload) {
        P params = parseParams(payload);
        return new PreparedRun() {
            @Override
            public GrapeRankResult run(RunRequest request, RunContext context) {
                long startedAt = System.currentTimeMillis();
                long graphAsOf = context.graph().asOfMillis();
                Declaration declaration = declaration();
                // One read of the stored scores for the algorithm and for what follows it.
                RememberedScores remembered = new RememberedScores(context.storedScores());
                ScoredRun scored = ScoreAlgorithm.this.run(request.keeping(declaration), params,
                        new RunContext(context.graph(), remembered).only(declaration.inputs()));
                // An algorithm that reads stored scores decides what is read; for one that does not, they are read here.
                if (!declaration.inputs().contains(Input.STORED_SCORES)) remembered.scoresOf(request.observer());
                scored.scores().requireZero(request.compromised(), request.observer());
                // What it declared, and nothing else, goes on from here.
                ScoredRun declared = new ScoredRun(scored.scores().declared(declaration.extras()),
                        scored.rounds(), scored.success(), scored.error());
                return PostRun.complete(declared, remembered::held, startedAt, remembered.storedIds(), graphAsOf);
            }

            @Override
            public double verifiedLine() {
                return ScoreAlgorithm.this.verifiedLine(params);
            }
        };
    }
}
