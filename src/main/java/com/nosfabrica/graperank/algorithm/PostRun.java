package com.nosfabrica.graperank.algorithm;

import com.nosfabrica.graperank.db.StoredScore;
import com.nosfabrica.graperank.grape.Constants;
import com.nosfabrica.graperank.grape.GrapeRankResult;
import com.nosfabrica.graperank.rank.ScoreCard;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.IntFunction;

/**
 * What every run needs after its algorithm has scored, whichever algorithm it was: the scores to
 * publish again, the Scorecards to store and the stored ones to clear, all against what the
 * Observer's last run stored.
 */
public final class PostRun {

    private PostRun() {}

    /** [stored]: what the Observer's last run stored for a user, as this run read it, or null.
     * [startedAtMillis]: when the run began. */
    public static GrapeRankResult complete(ScoredRun scored, IntFunction<StoredScore> stored, long startedAtMillis) {
        Map<Integer, ScoreCard> scorecards = scored.scorecardsById();

        long diffStartTime = System.currentTimeMillis();
        List<Integer> changedScoreIds = new ArrayList<>();
        List<Integer> droppedBelowCutoffIds = new ArrayList<>();
        double cutoff = Constants.PUBLISH_CUTOFF;

        for (Map.Entry<Integer, ScoreCard> entry : scorecards.entrySet()) {
            int id = entry.getKey();
            double newScore = entry.getValue().getInfluence();
            double newRounded = Math.round(newScore * 100.0) / 100.0;

            StoredScore previous = stored.apply(id);
            Double prev = previous == null ? null : previous.influence();
            boolean hasPrev = prev != null;
            double prevRounded = hasPrev ? Math.round(prev * 100.0) / 100.0 : 0.0;

            // Compare on the 2-decimal rounded value, matching the publish/index
            // gates (`round(influence, 2) >= cutoff` on both the relay and Vespa
            // sides). Using the raw score here would miss a new score like 0.0195
            // that rounds to 0.02 (published, but not flagged as changed).
            if (hasPrev && prevRounded >= cutoff && newRounded < cutoff) {
                droppedBelowCutoffIds.add(id);
            } else if (hasPrev) {
                if (Double.compare(newRounded, prevRounded) != 0) {
                    changedScoreIds.add(id);
                }
            } else if (newRounded >= cutoff) {
                changedScoreIds.add(id);
            }
        }

        System.out.println("TIMING changed/dropped diff took "
                + (System.currentTimeMillis() - diffStartTime) / 1000.0 + " seconds");

        List<Integer> writeIds = writeIds(scorecards, stored, Constants.PERSIST_FLOOR);
        List<Integer> clearIds = clearIds(scorecards, stored, Constants.PERSIST_FLOOR);
        System.out.println("TIMING scorecard write set: " + writeIds.size() + " of " + scorecards.size()
                + ", clear set: " + clearIds.size());

        long finalTime = System.currentTimeMillis() - startedAtMillis;
        System.out.println("Entire process took " + (finalTime) / 1000.0 + " seconds");

        return new GrapeRankResult(scorecards, scored.rounds(), finalTime / 1000.0, scored.success(), changedScoreIds,
                droppedBelowCutoffIds, writeIds, clearIds, Constants.PERSIST_FLOOR, scored.error());
    }

    /** Scorecards above the persist floor whose persisted fields differ from what is stored, or
     * that have none stored. Influence is compared exactly: the dead zone already returned the
     * stored value for noise, and the stored value must follow every move past it, or the next
     * run's dead zone would measure from a stale value and flip the cutoffs back. */
    public static List<Integer> writeIds(Map<Integer, ScoreCard> scorecards, IntFunction<StoredScore> stored,
                                         double floor) {
        List<Integer> out = new ArrayList<>();
        for (Map.Entry<Integer, ScoreCard> entry : scorecards.entrySet()) {
            ScoreCard card = entry.getValue();
            if (card.getInfluence() <= floor) continue;
            StoredScore prev = stored.apply(entry.getKey());
            if (prev == null
                    || prev.influence() == null
                    || Double.compare(prev.influence(), card.getInfluence()) != 0
                    || !Long.valueOf(card.getHops()).equals(prev.hops())
                    || !Long.valueOf(card.getTrustedFollowers()).equals(prev.trustedFollowers())) {
                out.add(entry.getKey());
            }
        }
        return out;
    }

    /** Scorecards at or below the persist floor that still have any score stored. */
    public static List<Integer> clearIds(Map<Integer, ScoreCard> scorecards, IntFunction<StoredScore> stored,
                                         double floor) {
        List<Integer> out = new ArrayList<>();
        for (Map.Entry<Integer, ScoreCard> entry : scorecards.entrySet()) {
            if (entry.getValue().getInfluence() > floor) continue;
            StoredScore prev = stored.apply(entry.getKey());
            if (prev != null && (prev.influence() != null || prev.hops() != null
                    || prev.trustedFollowers() != null)) {
                out.add(entry.getKey());
            }
        }
        return out;
    }
}
