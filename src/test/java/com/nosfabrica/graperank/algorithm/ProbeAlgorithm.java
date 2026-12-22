package com.nosfabrica.graperank.algorithm;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.nosfabrica.graperank.rank.ScoreCard;

import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Function;

/** The smallest algorithm there is: it scores nobody unless told to, and hands what it was given to the test. */
final class ProbeAlgorithm implements ScoreAlgorithm<JsonNode> {

    private final String name;
    private final Declaration declaration;
    private final BiConsumer<RunRequest, RunContext> body;

    private final Function<RunRequest, Map<Integer, ScoreCard>> scores;

    ProbeAlgorithm(String name, Declaration declaration, BiConsumer<RunRequest, RunContext> body) {
        this(name, declaration, body, request -> Map.of());
    }

    /** One that does score: [scores] gives its Scorecards for a request. */
    ProbeAlgorithm(String name, Declaration declaration, BiConsumer<RunRequest, RunContext> body,
                   Function<RunRequest, Map<Integer, ScoreCard>> scores) {
        this.name = name;
        this.declaration = declaration;
        this.body = body;
        this.scores = scores;
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public int revision() {
        return 1;
    }

    @Override
    public Declaration declaration() {
        return declaration;
    }

    @Override
    public Set<String> requiredParams() {
        return Set.of();
    }

    @Override
    public ObjectNode defaultParams() {
        return JsonNodeFactory.instance.objectNode();
    }

    @Override
    public JsonNode parseParams(JsonNode payload) {
        if (payload == null || payload.isNull()) throw new IllegalArgumentException("params missing from payload");
        return payload;
    }

    @Override
    public ScoredRun run(RunRequest request, JsonNode params, RunContext context) {
        body.accept(request, context);
        return new ScoredRun(scores.apply(request), 0, true, null);
    }

    @Override
    public double verifiedLine(JsonNode params) {
        return 0.0;
    }
}
