package com.nosfabrica.graperank.grape;

import com.nosfabrica.graperank.rank.ScoreCard;

import java.util.List;
import java.util.Map;

/**
 * A run's result, users named by User id: each Scorecard is keyed by the Observee's id and names
 * no one. Not sent as is: each result queue's message (stream.RunSummary, RunAssertions,
 * RunScorecards) takes its part of it.
 */
public record GrapeRankResult(
        Map<Integer, ScoreCard> scorecardsById,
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
        GrapeRankError error) {
}
