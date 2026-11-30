package com.nosfabrica.graperank.db;

import java.util.Collection;
import java.util.Map;

/** The Scorecards an Observer's last run stored, by Observee id. */
public interface StoredScores {
    /** All of them; none for a first-time Observer. */
    Map<Integer, StoredScore> scoresOf(int observer);

    /** Those of [observees]; the ones with none are absent. */
    Map<Integer, StoredScore> scoresFor(int observer, Collection<Integer> observees);
}
