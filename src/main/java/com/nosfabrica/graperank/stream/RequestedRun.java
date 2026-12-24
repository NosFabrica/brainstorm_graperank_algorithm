package com.nosfabrica.graperank.stream;

import com.fasterxml.jackson.databind.JsonNode;
import com.nosfabrica.graperank.algorithm.AlgorithmRegistry;
import com.nosfabrica.graperank.algorithm.PreparedRun;
import com.nosfabrica.graperank.algorithm.ScoreAlgorithm;

/** The algorithm a request names and its params, read: what the worker runs. */
record RequestedRun(ScoreAlgorithm<?> algorithm, PreparedRun run) {

    /**
     * A request that names no algorithm (an older server) runs the default. Params come from
     * `params`, else from `graperank_params`, which an older server sends alone.
     *
     * @throws com.nosfabrica.graperank.algorithm.UnknownAlgorithmException for an algorithm [served] does not hold
     * @throws IllegalArgumentException for params the algorithm refuses
     */
    static RequestedRun of(JsonNode request, AlgorithmRegistry served) {
        ScoreAlgorithm<?> algorithm = served.resolve(RequestFields.text(request, "algorithm"));
        JsonNode params = request.get("params");
        if (params == null || params.isNull()) params = request.get("graperank_params");
        return new RequestedRun(algorithm, algorithm.prepare(params));
    }
}
