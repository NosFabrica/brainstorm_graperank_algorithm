package com.nosfabrica.graperank.grape;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.nosfabrica.graperank.algorithm.Scorecards;
import com.nosfabrica.graperank.rank.ScoreCard;

import java.util.List;
import java.util.Map;

/**
 * A run's result, users named by User id. Not sent as is: each result queue's message
 * (stream.ResultMessages) takes its part of it.
 */
public record GrapeRankResult(
        @JsonIgnore Scorecards scores,
        Integer rounds,
        double durationSeconds,
        boolean success,
        List<Integer> changedScoreIds,
        List<Integer> droppedBelowCutoffIds,
        // Scores above the persist floor that differ from what is stored.
        List<Integer> writeIds,
        // Stored scores now at or below the persist floor: the server clears them.
        List<Integer> clearIds,
        double persistFloor,
        GrapeRankError error,
        // Stored scores for users this run no longer scores at all: cleared by the server only
        // when this run's graph is no older than the Observer's last write.
        List<Integer> unreachedIds,
        // How fresh the graph was (epoch millis); null when the run cannot say.
        Long graphAsOfMillis) {

    /** From per-user cards, by Observee id. */
    public GrapeRankResult(Map<Integer, ScoreCard> scorecardsById, Integer rounds, double durationSeconds,
                           boolean success, List<Integer> changedScoreIds, List<Integer> droppedBelowCutoffIds,
                           List<Integer> writeIds, List<Integer> clearIds, double persistFloor, GrapeRankError error) {
        this(Scorecards.of(scorecardsById), rounds, durationSeconds, success, changedScoreIds, droppedBelowCutoffIds,
                writeIds, clearIds, persistFloor, error, List.of(), null);
    }

    /** Each Scorecard by the Observee's id; it names no one. Built on the first call. */
    @JsonProperty
    public Map<Integer, ScoreCard> scorecardsById() {
        return scores.toCards();
    }
}
