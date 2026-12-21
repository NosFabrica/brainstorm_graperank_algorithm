package com.nosfabrica.graperank.algorithm;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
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

    /** One full run for the request's Observer. */
    GrapeRankResult run(RunRequest request, P params, RunContext context);

    /** The Influence a user must be above for the tier bands to apply, under these params. */
    double verifiedLine(P params);

    /** Reads the payload once, so a malformed one is refused before anything is opened. */
    default PreparedRun prepare(JsonNode payload) {
        P params = parseParams(payload);
        return new PreparedRun() {
            @Override
            public GrapeRankResult run(RunRequest request, RunContext context) {
                Declaration declaration = declaration();
                return ScoreAlgorithm.this.run(request.keeping(declaration), params, context.only(declaration.inputs()));
            }

            @Override
            public double verifiedLine() {
                return ScoreAlgorithm.this.verifiedLine(params);
            }
        };
    }
}
