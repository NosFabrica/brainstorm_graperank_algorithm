package com.nosfabrica.graperank.algorithm;

import com.nosfabrica.graperank.db.StoredScore;
import com.nosfabrica.graperank.grape.Constants;
import com.nosfabrica.graperank.grape.GrapeRankResult;
import com.nosfabrica.graperank.rank.ScoreCard;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
        return complete(scored, stored, startedAtMillis, Set.of(), null);
    }

    /** [storedIds]: every Observee the Observer has a stored score for, or none when they were
     * not all read. [graphAsOfMillis]: how fresh the run's graph was. */
    public static GrapeRankResult complete(ScoredRun scored, IntFunction<StoredScore> stored, long startedAtMillis,
                                           Collection<Integer> storedIds, Long graphAsOfMillis) {
        Scorecards scores = scored.scores();

        long diffStartTime = System.currentTimeMillis();
        List<Integer> changedScoreIds = new ArrayList<>();
        List<Integer> droppedBelowCutoffIds = new ArrayList<>();
        double cutoff = Constants.PUBLISH_CUTOFF;

        for (int row = 0; row < scores.size(); row++) {
            int id = scores.id(row);
            double newRounded = Math.round(scores.influence(row) * 100.0) / 100.0;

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

        List<Integer> writeIds = writeIds(scores, stored, Constants.PERSIST_FLOOR);
        List<Integer> clearIds = clearIds(scores, stored, Constants.PERSIST_FLOOR);
        System.out.println("TIMING scorecard write set: " + writeIds.size() + " of " + scores.size()
                + ", clear set: " + clearIds.size());

        long finalTime = System.currentTimeMillis() - startedAtMillis;
        System.out.println("Entire process took " + (finalTime) / 1000.0 + " seconds");

        List<Integer> unreachedIds = scored.success() ? unreachedIds(scores, storedIds) : List.of();
        if (!unreachedIds.isEmpty()) System.out.println("TIMING stored scores no longer reached: " + unreachedIds.size());

        return new GrapeRankResult(scores, scored.rounds(), finalTime / 1000.0, scored.success(), changedScoreIds,
                droppedBelowCutoffIds, writeIds, clearIds, Constants.PERSIST_FLOOR, scored.error(),
                unreachedIds, graphAsOfMillis);
    }

    /** Stored scores for users the run did not score at all. A run that reached nobody is not
     * asked: it says nothing about who the Observer reaches. */
    static List<Integer> unreachedIds(Scorecards scores, Collection<Integer> storedIds) {
        if (storedIds.isEmpty()) return List.of();
        BitSet scored = new BitSet();
        for (int row = 0; row < scores.size(); row++) scored.set(scores.id(row));
        List<Integer> out = new ArrayList<>();
        for (int id : storedIds) if (!scored.get(id)) out.add(id);
        return out;
    }

    /** Scorecards above the persist floor whose persisted fields differ from what is stored, or
     * that have none stored. Influence is compared exactly: the dead zone already returned the
     * stored value for noise, and the stored value must follow every move past it, or the next
     * run's dead zone would measure from a stale value and flip the cutoffs back. */
    public static List<Integer> writeIds(Scorecards scores, IntFunction<StoredScore> stored, double floor) {
        List<Integer> out = new ArrayList<>();
        for (int row = 0; row < scores.size(); row++) {
            double influence = scores.influence(row);
            if (influence <= floor) continue;
            StoredScore prev = stored.apply(scores.id(row));
            if (prev == null
                    || prev.influence() == null
                    || Double.compare(prev.influence(), influence) != 0
                    || !Long.valueOf(scores.hops(row)).equals(prev.hops())
                    || !Long.valueOf(scores.extra(Scorecards.TRUSTED_FOLLOWERS, row)).equals(prev.trustedFollowers())) {
                out.add(scores.id(row));
            }
        }
        return out;
    }

    public static List<Integer> writeIds(Map<Integer, ScoreCard> scorecards, IntFunction<StoredScore> stored,
                                         double floor) {
        return writeIds(Scorecards.of(scorecards), stored, floor);
    }

    /** Scorecards at or below the persist floor that still have any score stored. */
    public static List<Integer> clearIds(Scorecards scores, IntFunction<StoredScore> stored, double floor) {
        List<Integer> out = new ArrayList<>();
        for (int row = 0; row < scores.size(); row++) {
            if (scores.influence(row) > floor) continue;
            StoredScore prev = stored.apply(scores.id(row));
            if (prev != null && (prev.influence() != null || prev.hops() != null
                    || prev.trustedFollowers() != null)) {
                out.add(scores.id(row));
            }
        }
        return out;
    }

    public static List<Integer> clearIds(Map<Integer, ScoreCard> scorecards, IntFunction<StoredScore> stored,
                                         double floor) {
        return clearIds(Scorecards.of(scorecards), stored, floor);
    }
}
