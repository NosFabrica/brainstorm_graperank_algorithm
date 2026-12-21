package com.nosfabrica.graperank.grape;

import com.nosfabrica.graperank.rank.ScoreCard;

import java.util.List;
import java.util.Map;

/** A {@link GrapeRankResult} named by pubkey, as the fixtures and the reference implementation are.
 * The reference leaves the write and clear sets and the floor null. */
public record PubkeyResult(
        Map<String, ScoreCard> scorecards,
        Integer rounds,
        double durationSeconds,
        boolean success,
        List<String> changedScorePubkeys,
        List<String> droppedBelowCutoffPubkeys,
        List<String> writePubkeys,
        List<String> clearPubkeys,
        Double persistFloor,
        GrapeRankError error) {
}
