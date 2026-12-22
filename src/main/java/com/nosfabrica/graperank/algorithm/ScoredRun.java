package com.nosfabrica.graperank.algorithm;

import com.nosfabrica.graperank.grape.GrapeRankError;
import com.nosfabrica.graperank.rank.ScoreCard;

import java.util.Map;

/** What an algorithm hands back: its Scorecards by Observee id, in the order it scored them, and
 * how the run went. What to publish, store and clear is worked out after it ({@link PostRun}). */
public record ScoredRun(Map<Integer, ScoreCard> scorecardsById, Integer rounds, boolean success, GrapeRankError error) {
}
