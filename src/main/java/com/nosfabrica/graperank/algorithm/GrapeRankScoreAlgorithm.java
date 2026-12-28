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
import com.nosfabrica.graperank.grape.Sweep;
import com.nosfabrica.graperank.grape.TrustCeiling;

import java.lang.reflect.RecordComponent;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** GrapeRank. `graperank` is it as it has always run, under the name every request already
 * carries; `graperank_jacobi` is the same inputs, params and rule with synchronous rounds;
 * `graperank_v2` is that again, with each user's Influence held to the trust that reaches them
 * from the Observer ({@link TrustCeiling}), so accounts that follow each other cannot lift
 * themselves. */
public final class GrapeRankScoreAlgorithm implements ScoreAlgorithm<GrapeRankParams> {

    public static final String NAME = "graperank";
    public static final String JACOBI_NAME = "graperank_jacobi";
    public static final String V2_NAME = "graperank_v2";
    /** A user at or below the verified line with this many trusted reporters is flagged. */
    public static final int FLAGGED_REPORTERS = 2;

    private final String name;
    private final Sweep sweep;
    private final TrustCeiling ceiling;

    public GrapeRankScoreAlgorithm() {
        this(NAME, Sweep.IN_PLACE, null);
    }

    private GrapeRankScoreAlgorithm(String name, Sweep sweep, TrustCeiling ceiling) {
        this.name = name;
        this.sweep = sweep;
        this.ceiling = ceiling;
    }

    /** `graperank_jacobi` on every core this JVM may use. */
    public static GrapeRankScoreAlgorithm jacobi() {
        return jacobi(Runtime.getRuntime().availableProcessors());
    }

    public static GrapeRankScoreAlgorithm jacobi(int threads) {
        return new GrapeRankScoreAlgorithm(JACOBI_NAME, Sweep.synchronous(threads), null);
    }

    /** `graperank_v2` on every core this JVM may use. */
    public static GrapeRankScoreAlgorithm v2() {
        return v2(Runtime.getRuntime().availableProcessors());
    }

    public static GrapeRankScoreAlgorithm v2(int threads) {
        return v2(threads, TrustCeiling.DEFAULT_UNIT);
    }

    /** With another ceiling, to see how much scores depend on it: never registered, since the
     * name and revision stand for the default constants. */
    public static GrapeRankScoreAlgorithm v2(int threads, double ceilingUnit) {
        return v2(threads, ceilingUnit, TrustCeiling.DEFAULT_PASSED_ON);
    }

    public static GrapeRankScoreAlgorithm v2(int threads, double ceilingUnit, double passedOn) {
        return new GrapeRankScoreAlgorithm(V2_NAME, Sweep.synchronous(threads), new TrustCeiling(passedOn, ceilingUnit));
    }

    /** Threads a round is spread over. */
    public int threads() {
        return sweep.threads();
    }

    private static final ObjectMapper MAPPER = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
            .configure(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES, true);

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
        return new Declaration(true, EnumSet.allOf(Input.class),
                List.of(Scorecards.TRUSTED_FOLLOWERS, Scorecards.TRUSTED_REPORTERS, Scorecards.TRUSTED_MUTERS),
                FLAGGED_REPORTERS);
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
    public ScoredRun run(RunRequest request, GrapeRankParams params, RunContext context) {
        return new GrapeRankAlgorithm(context.graph(), context.storedScores(), sweep, ceiling)
                .score(request.observer(), params, request.designated(), request.compromised());
    }

    @Override
    public double verifiedLine(GrapeRankParams params) {
        return params.verifiedFollowersInfluenceCutoff();
    }
}
