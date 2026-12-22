package com.nosfabrica.graperank.stream;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.nosfabrica.graperank.algorithm.AlgorithmRegistry;
import com.nosfabrica.graperank.algorithm.GrapeRankScoreAlgorithm;
import com.nosfabrica.graperank.algorithm.UnknownAlgorithmException;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Which algorithm a request is run with, and with which params. */
class RequestedRunTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private final AlgorithmRegistry served = AlgorithmRegistry.standard();
    private final ObjectNode defaults = new GrapeRankScoreAlgorithm().defaultParams();

    private ObjectNode request() {
        ObjectNode request = MAPPER.createObjectNode();
        request.put("private_id", 7);
        return request;
    }

    private ObjectNode params(double verifiedCutoff) {
        ObjectNode params = defaults.deepCopy();
        params.put("verifiedFollowersInfluenceCutoff", verifiedCutoff);
        return params;
    }

    @Test
    void aRequestThatNamesNoAlgorithmRunsGraperank() {
        JsonNode request = request().set("graperank_params", params(0.02));

        assertEquals("graperank", RequestedRun.of(request, served).algorithm().name());
    }

    @Test
    void aRequestRunsTheAlgorithmItNames() {
        ObjectNode request = request().put("algorithm", "graperank");
        request.set("params", params(0.02));

        RequestedRun run = RequestedRun.of(request, served);

        assertEquals("graperank", run.algorithm().name());
        assertEquals(1, run.algorithm().revision());
    }

    @Test
    void anAlgorithmThisWorkerDoesNotServeIsRefusedByName() {
        ObjectNode request = request().put("algorithm", "graperank_v2");
        request.set("params", params(0.02));

        UnknownAlgorithmException e = assertThrows(UnknownAlgorithmException.class, () -> RequestedRun.of(request, served));
        assertTrue(e.getMessage().contains("graperank_v2"), e.getMessage());
    }

    @Test
    void paramsAreReadFromParamsWhenTheRequestHasThem() {
        ObjectNode request = request();
        request.set("params", params(0.07));
        request.set("graperank_params", params(0.02));

        assertEquals(0.07, RequestedRun.of(request, served).run().verifiedLine());
    }

    @Test
    void aRequestFromAnOlderServerStillRunsOnItsGraperankParams() {
        JsonNode request = request().set("graperank_params", params(0.05));

        assertEquals(0.05, RequestedRun.of(request, served).run().verifiedLine());
    }

    @Test
    void aRequestWithNoParamsAtAllIsMalformed() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> RequestedRun.of(request(), served));
        assertEquals(IllegalArgumentException.class, e.getClass());
    }

    @Test
    void aWorkerServesOnlyTheAlgorithmsItIsToldTo() {
        assertEquals(List.of("graperank"), ServedAlgorithms.parse(null));
        assertEquals(List.of("graperank"), ServedAlgorithms.parse("  "));
        assertEquals(List.of("graperank", "graperank_v2"), ServedAlgorithms.parse("graperank, graperank_v2"));
    }

    @Test
    void aWorkerToldToServeAnAlgorithmItDoesNotHaveDoesNotStart() {
        UnknownAlgorithmException e = assertThrows(UnknownAlgorithmException.class,
                () -> AlgorithmRegistry.standard().only(List.of("graperank", "graperank_v2")));
        assertTrue(e.getMessage().contains("graperank_v2"), e.getMessage());
    }
}
