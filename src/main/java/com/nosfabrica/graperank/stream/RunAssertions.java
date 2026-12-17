package com.nosfabrica.graperank.stream;

import com.nosfabrica.graperank.grape.Constants;
import com.nosfabrica.graperank.grape.GrapeRankResult;
import com.nosfabrica.graperank.rank.ScoreCard;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The `run:assertions` message: every card the server could publish, and which of them changed. */
record RunAssertions(String observer, boolean success, double publishCutoff,
                     Map<Integer, ScoreCard> scorecardsById, List<Integer> changedScoreIds) {

    // The server rounds to 2 decimals and applies the cutoff itself; one rank step of margin
    // keeps every card it could round up.
    static final double PUBLISH_MARGIN = 0.01;

    static RunAssertions of(GrapeRankResult run, String observer) {
        Map<Integer, ScoreCard> publishable = new LinkedHashMap<>();
        run.scorecardsById().forEach((id, card) -> {
            if (card.getInfluence() >= Constants.PUBLISH_CUTOFF - PUBLISH_MARGIN) publishable.put(id, card);
        });
        return new RunAssertions(observer, run.success(), Constants.PUBLISH_CUTOFF, publishable,
                run.changedScoreIds().stream().filter(publishable::containsKey).toList());
    }
}
