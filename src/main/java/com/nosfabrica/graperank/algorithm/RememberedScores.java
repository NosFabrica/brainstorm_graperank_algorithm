package com.nosfabrica.graperank.algorithm;

import com.nosfabrica.graperank.db.StoredScore;
import com.nosfabrica.graperank.db.StoredScores;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * One run's reads of the Observer's stored scores, kept: the algorithm and the step that runs
 * after it compare against the same values, read once. One Observer per run.
 *
 * What the store returned is kept as it came, not copied; scores looked up one by one sit beside it.
 */
public final class RememberedScores implements StoredScores {

    private final StoredScores store;
    private Map<Integer, StoredScore> all;
    private final Map<Integer, StoredScore> lookedUp = new HashMap<>();
    private final Set<Integer> askedFor = new HashSet<>();

    public RememberedScores(StoredScores store) {
        this.store = store;
    }

    @Override
    public synchronized Map<Integer, StoredScore> scoresOf(int observer) {
        if (all == null) all = store.scoresOf(observer);
        return Collections.unmodifiableMap(all);
    }

    /** From what is held; an id never seen is asked of the store, once. */
    @Override
    public synchronized Map<Integer, StoredScore> scoresFor(int observer, Collection<Integer> observees) {
        List<Integer> unseen = new ArrayList<>();
        for (Integer id : observees) {
            if (held(id) == null && askedFor.add(id)) unseen.add(id);
        }
        if (!unseen.isEmpty()) lookedUp.putAll(store.scoresFor(observer, unseen));
        Map<Integer, StoredScore> out = new HashMap<>();
        for (Integer id : observees) {
            StoredScore score = held(id);
            if (score != null) out.put(id, score);
        }
        return out;
    }

    /** What this run has read for [observee], or null. Reads nothing. */
    public synchronized StoredScore held(int observee) {
        StoredScore score = all == null ? null : all.get(observee);
        return score != null ? score : lookedUp.get(observee);
    }

    /** Every Observee the Observer has a stored score for, when all of them were read; none
     * when they were not, so nothing is concluded from a partial view. */
    public synchronized Set<Integer> storedIds() {
        return all == null ? Set.of() : Collections.unmodifiableSet(all.keySet());
    }
}
