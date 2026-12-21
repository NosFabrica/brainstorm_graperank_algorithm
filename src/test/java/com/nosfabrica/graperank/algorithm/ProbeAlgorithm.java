package com.nosfabrica.graperank.algorithm;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.nosfabrica.graperank.grape.GrapeRankResult;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;

/** The smallest algorithm there is: it scores nobody, and hands what it was given to the test. */
final class ProbeAlgorithm implements ScoreAlgorithm<JsonNode> {

    private final String name;
    private final Declaration declaration;
    private final BiConsumer<RunRequest, RunContext> body;

    ProbeAlgorithm(String name, Declaration declaration, BiConsumer<RunRequest, RunContext> body) {
        this.name = name;
        this.declaration = declaration;
        this.body = body;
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
    public GrapeRankResult run(RunRequest request, JsonNode params, RunContext context) {
        body.accept(request, context);
        return new GrapeRankResult(Map.of(), 0, 0.0, true, List.of(), List.of(), List.of(), List.of(), 0.0, null);
    }

    @Override
    public double verifiedLine(JsonNode params) {
        return 0.0;
    }
}
