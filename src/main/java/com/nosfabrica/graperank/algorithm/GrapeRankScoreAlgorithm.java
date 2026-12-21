package com.nosfabrica.graperank.algorithm;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.nosfabrica.graperank.db.Input;
import com.nosfabrica.graperank.grape.Constants;
import com.nosfabrica.graperank.grape.GrapeRankAlgorithm;
import com.nosfabrica.graperank.grape.GrapeRankParams;
import com.nosfabrica.graperank.grape.GrapeRankResult;

import java.lang.reflect.RecordComponent;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.Set;

/** GrapeRank as it has always run, under the name every request already carries. */
public final class GrapeRankScoreAlgorithm implements ScoreAlgorithm<GrapeRankParams> {

    public static final String NAME = "graperank";

    private static final ObjectMapper MAPPER = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
            .configure(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES, true);

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public int revision() {
        return 1;
    }

    @Override
    public Declaration declaration() {
        return new Declaration(true, true, EnumSet.allOf(Input.class));
    }

    @Override
    public Set<String> requiredParams() {
        Set<String> names = new LinkedHashSet<>();
        for (RecordComponent component : GrapeRankParams.class.getRecordComponents()) names.add(component.getName());
        return names;
    }

    @Override
    public ObjectNode defaultParams() {
        return MAPPER.valueToTree(Constants.DEFAULT_PARAMS);
    }

    @Override
    public GrapeRankParams parseParams(JsonNode payload) {
        if (payload == null || payload.isNull()) {
            throw new IllegalArgumentException("graperank_params missing from payload");
        }
        try {
            return MAPPER.treeToValue(payload, GrapeRankParams.class);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException(e.getMessage(), e);
        }
    }

    @Override
    public GrapeRankResult run(RunRequest request, GrapeRankParams params, RunContext context) {
        return new GrapeRankAlgorithm(context.graph(), context.storedScores())
                .graperankAllSteps(request.observer(), params, request.designated(), request.compromised());
    }

    @Override
    public double verifiedLine(GrapeRankParams params) {
        return params.verifiedFollowersInfluenceCutoff();
    }
}
