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
 * One run's reads of the Observer's stored scores, kept: the algorithm and the stage that runs
 * after it compare against the same values, read once. One Observer per run.
 */
public final class RememberedScores implements StoredScores {

    private final StoredScores store;
    private final Map<Integer, StoredScore> held = new HashMap<>();
    private final Set<Integer> askedFor = new HashSet<>();
    private boolean readAll;

    public RememberedScores(StoredScores store) {
        this.store = store;
    }

    @Override
    public synchronized Map<Integer, StoredScore> scoresOf(int observer) {
        if (!readAll) {
            held.putAll(store.scoresOf(observer));
            readAll = true;
        }
        return Collections.unmodifiableMap(held);
    }

    /** From what is held; an id never seen is asked of the store, once. */
    @Override
    public synchronized Map<Integer, StoredScore> scoresFor(int observer, Collection<Integer> observees) {
        List<Integer> unseen = new ArrayList<>();
        for (Integer id : observees) {
            if (!held.containsKey(id) && askedFor.add(id)) unseen.add(id);
        }
        if (!unseen.isEmpty()) held.putAll(store.scoresFor(observer, unseen));
        Map<Integer, StoredScore> out = new HashMap<>();
        for (Integer id : observees) {
            StoredScore score = held.get(id);
            if (score != null) out.put(id, score);
        }
        return out;
    }

    /** Whether the Observer's scores were read in full. */
    public synchronized boolean readAll() {
        return readAll;
    }

    /** Every stored score read so far in this run. */
    public synchronized Map<Integer, StoredScore> held() {
        return Collections.unmodifiableMap(held);
    }
}
