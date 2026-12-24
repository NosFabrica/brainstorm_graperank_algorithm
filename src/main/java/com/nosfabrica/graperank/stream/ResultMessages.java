package com.nosfabrica.graperank.stream;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nosfabrica.graperank.algorithm.GrapeRankScoreAlgorithm;
import com.nosfabrica.graperank.algorithm.Scorecards;
import com.nosfabrica.graperank.grape.Constants;
import com.nosfabrica.graperank.grape.GrapeRankError;
import com.nosfabrica.graperank.grape.GrapeRankResult;

import java.io.IOException;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.IntPredicate;

/** Which message each result queue is sent: only the part of a run its consumer acts on. The two
 * that carry Scorecards are written from the run's columns and name the algorithm and its extras:
 * `run:assertions` as a card per user, `run:scorecards` as one array per field. */
final class ResultMessages {

    static final String SUMMARY_QUEUE = "run:summary";
    static final String ASSERTIONS_QUEUE = "run:assertions";
    static final String SCORECARDS_QUEUE = "run:scorecards";

    // The server rounds to 2 decimals and applies the cutoff itself; one rank step of margin
    // keeps every card it could round up.
    static final double PUBLISH_MARGIN = 0.01;

    private static final ObjectMapper mapper = new ObjectMapper();

    private ResultMessages() {}

    /** JSON by queue, for a run whose algorithm is not named. */
    static Map<String, String> of(GrapeRankResult run, String observer, double verifiedLine,
                                  Collection<Integer> compromised, boolean fullScores) throws JsonProcessingException {
        return of(run, observer, verifiedLine, compromised, fullScores, null, null);
    }

    /** JSON by queue, tiers counted under GrapeRank's flagged rule. */
    static Map<String, String> of(GrapeRankResult run, String observer, double verifiedLine,
                                  Collection<Integer> compromised, boolean fullScores,
                                  String algorithm, Integer revision) throws JsonProcessingException {
        return of(run, observer, verifiedLine, compromised, fullScores, algorithm, revision,
                GrapeRankScoreAlgorithm.FLAGGED_REPORTERS);
    }

    /** JSON by queue. [algorithm], [revision]: what scored the run, named in each message.
     * [flaggedReporters]: the algorithm's declared flagged rule; null flags nobody. */
    static Map<String, String> of(GrapeRankResult run, String observer, double verifiedLine,
                                  Collection<Integer> compromised, boolean fullScores,
                                  String algorithm, Integer revision, Integer flaggedReporters)
            throws JsonProcessingException {
        Map<String, String> messages = new LinkedHashMap<>();
        messages.put(SUMMARY_QUEUE, json(RunSummary.of(run, observer, verifiedLine, compromised, algorithm, revision, flaggedReporters)));
        messages.put(ASSERTIONS_QUEUE, assertions(run, observer, algorithm, revision));
        messages.put(SCORECARDS_QUEUE, scorecards(run, observer, fullScores, algorithm, revision));
        return messages;
    }

    /** `run:assertions`: every card the server could publish, and which of them changed. */
    private static String assertions(GrapeRankResult run, String observer, String algorithm, Integer revision) {
        Scorecards scores = run.scores();
        double least = Constants.PUBLISH_CUTOFF - PUBLISH_MARGIN;
        Set<Integer> changed = new HashSet<>(run.changedScoreIds());
        return written(json -> {
            json.writeStringField("observer", observer);
            json.writeBooleanField("success", run.success());
            json.writeNumberField("publishCutoff", Constants.PUBLISH_CUTOFF);
            scoredBy(json, algorithm, revision);
            cards(json, scores, row -> scores.influence(row) >= least);
            json.writeArrayFieldStart("changedScoreIds");
            for (int row = 0; row < scores.size(); row++) {
                if (scores.influence(row) >= least && changed.contains(scores.id(row))) json.writeNumber(scores.id(row));
            }
            json.writeEndArray();
        });
    }

    /** `run:scorecards`: the scores to store, as one array per field by User id, and the stored
     * scores to clear. [fullScores]: the server asked for every score above the persist floor,
     * not only the changed ones. */
    private static String scorecards(GrapeRankResult run, String observer, boolean fullScores,
                                     String algorithm, Integer revision) {
        Scorecards scores = run.scores();
        Set<Integer> write = fullScores ? Set.of() : new HashSet<>(run.writeIds());
        return written(json -> {
            json.writeStringField("observer", observer);
            json.writeBooleanField("success", run.success());
            json.writeBooleanField("fullScores", fullScores);
            scoredBy(json, algorithm, revision);
            IntPredicate sent = fullScores
                    ? row -> scores.influence(row) > run.persistFloor()
                    : row -> write.contains(scores.id(row));
            columns(json, scores, sent);
            json.writeArrayFieldStart("clearIds");
            for (int id : run.clearIds()) json.writeNumber(id);
            json.writeEndArray();
            // The server clears these only if this graph is no older than the Observer's last write.
            json.writeArrayFieldStart("unreachedIds");
            for (int id : run.unreachedIds()) json.writeNumber(id);
            json.writeEndArray();
            if (run.graphAsOfMillis() != null) json.writeNumberField("graphAsOf", run.graphAsOfMillis());
        });
    }

    /** What scored the cards, so the server can hold them to that algorithm's declaration. */
    private static void scoredBy(JsonGenerator json, String algorithm, Integer revision) throws IOException {
        if (algorithm != null) json.writeStringField("algorithm", algorithm);
        if (revision != null) json.writeNumberField("revision", revision);
    }

    private static void cards(JsonGenerator json, Scorecards scores, IntPredicate sent) throws IOException {
        json.writeArrayFieldStart("extras");
        for (String name : scores.extraNames()) json.writeString(name);
        json.writeEndArray();
        json.writeObjectFieldStart("scorecardsById");
        for (int row = 0; row < scores.size(); row++) {
            if (!sent.test(row)) continue;
            json.writeFieldName(Integer.toString(scores.id(row)));
            scores.writeCard(json, row);
        }
        json.writeEndObject();
    }

    /** The same rows as {@link #cards}, one array per field: `ids`, `influence`, `hops`, then
     * each extra under its name. */
    private static void columns(JsonGenerator json, Scorecards scores, IntPredicate sent) throws IOException {
        json.writeArrayFieldStart("extras");
        for (String name : scores.extraNames()) json.writeString(name);
        json.writeEndArray();
        int[] rows = java.util.stream.IntStream.range(0, scores.size()).filter(sent).toArray();
        json.writeObjectFieldStart("columns");
        json.writeArrayFieldStart("ids");
        for (int row : rows) json.writeNumber(scores.id(row));
        json.writeEndArray();
        json.writeArrayFieldStart("influence");
        for (int row : rows) json.writeNumber(scores.influence(row));
        json.writeEndArray();
        json.writeArrayFieldStart("hops");
        for (int row : rows) json.writeNumber(scores.hops(row));
        json.writeEndArray();
        for (String name : scores.extraNames()) {
            json.writeArrayFieldStart(name);
            for (int row : rows) json.writeNumber(scores.extra(name, row));
            json.writeEndArray();
        }
        json.writeEndObject();
    }

    private interface Body {
        void write(JsonGenerator json) throws IOException;
    }

    private static String written(Body body) {
        StringWriter out = new StringWriter(1 << 16);
        try (JsonGenerator json = mapper.getFactory().createGenerator(out)) {
            json.writeStartObject();
            json.writeObjectFieldStart("result");
            body.write(json);
            json.writeEndObject();
            json.writeEndObject();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out.toString();
    }

    /** A failed run's message for the summary queue, small enough to be queued without a payload key. */
    static String failure(int privateId, GrapeRankError error) throws JsonProcessingException {
        return failure(privateId, error, null, null);
    }

    /** [algorithm], [revision]: what refused or failed the run, when it got that far. */
    static String failure(int privateId, GrapeRankError error, String algorithm, Integer revision)
            throws JsonProcessingException {
        return mapper.writeValueAsString(Map.of("private_id", privateId, "result",
                RunSummary.failed(error, algorithm, revision)));
    }

    private static String json(Record message) throws JsonProcessingException {
        return mapper.writeValueAsString(Map.of("result", message));
    }
}
