package com.nosfabrica.graperank.algorithm;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.nosfabrica.graperank.grape.Constants;
import com.nosfabrica.graperank.grape.GrapeRankParams;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GrapeRankParamsTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private final GrapeRankScoreAlgorithm graperank = new GrapeRankScoreAlgorithm();

    @Test
    void theDefaultParamsAreTodaysDefaults() {
        assertEquals(Constants.DEFAULT_PARAMS, graperank.parseParams(graperank.defaultParams()));
    }

    @Test
    void aServerPayloadIsReadAsBefore() throws Exception {
        JsonNode payload = MAPPER.readTree("""
                {"rigor": 0.5, "attenuationFactor": 0.85, "followRating": 1.0, "followConfidence": 0.03,
                 "muteRating": -0.1, "muteConfidence": 0.5, "reportRating": -0.1, "reportConfidence": 0.5,
                 "followConfidenceOfObserver": 0.5, "verifiedFollowersInfluenceCutoff": 0.02,
                 "verifiedReportersInfluenceCutoff": 0.1, "verifiedMutersInfluenceCutoff": 0.01,
                 "aFieldANewerServerAdded": 7}
                """);

        GrapeRankParams params = graperank.parseParams(payload);

        assertEquals(0.85, params.attenuationFactor());
        assertEquals(-0.1, params.muteRating());
        assertEquals(0.1, params.verifiedReportersInfluenceCutoff());
    }

    @Test
    void tiersAreCountedAboveThePresetsVerifiedFollowersCutoff() {
        ObjectNode payload = graperank.defaultParams().deepCopy();
        payload.put("verifiedFollowersInfluenceCutoff", 0.07);

        assertEquals(0.07, graperank.prepare(payload).verifiedLine());
    }

    @Test
    void aRunWithNoParamsIsRefused() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> graperank.parseParams(null));
        assertEquals("graperank_params missing from payload", e.getMessage());
    }

    @Test
    void everyParamIsRequired() {
        assertEquals(Set.of("rigor", "attenuationFactor", "followRating", "followConfidence", "muteRating",
                "muteConfidence", "reportRating", "reportConfidence", "followConfidenceOfObserver",
                "verifiedFollowersInfluenceCutoff", "verifiedReportersInfluenceCutoff",
                "verifiedMutersInfluenceCutoff"), graperank.requiredParams());
    }

    @Test
    void aPayloadMissingAParamIsRefusedAndNamesIt() {
        ObjectNode payload = graperank.defaultParams().deepCopy();
        payload.remove("muteConfidence");

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> graperank.parseParams(payload));
        assertTrue(e.getMessage().contains("muteConfidence"), e.getMessage());
    }
}
