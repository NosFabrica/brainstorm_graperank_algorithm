package com.nosfabrica.graperank.stream;

import com.nosfabrica.graperank.grape.GrapeRankResult;
import com.nosfabrica.graperank.rank.ScoreCard;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The `run:scorecards` message: the cards to store and the stored scores to clear. */
record RunScorecards(String observer, boolean success, boolean fullScores,
                     Map<Integer, ScoreCard> scorecardsById, List<Integer> clearIds) {

    /** `fullScores`: the server asked for every score above the persist floor, not only the
     * changed ones. */
    static RunScorecards of(GrapeRankResult run, String observer, boolean fullScores) {
        Map<Integer, ScoreCard> cards = run.scorecardsById();
        Map<Integer, ScoreCard> stored = new LinkedHashMap<>();
        if (fullScores) {
            cards.forEach((id, card) -> {
                if (card.getInfluence() > run.persistFloor()) stored.put(id, card);
            });
        } else {
            for (Integer id : run.writeIds()) stored.put(id, cards.get(id));
        }
        return new RunScorecards(observer, run.success(), fullScores, stored, run.clearIds());
    }
}
