package com.nosfabrica.graperank.grape;

import com.fasterxml.jackson.databind.JsonNode;
import com.nosfabrica.graperank.algorithm.PreparedRun;
import com.nosfabrica.graperank.algorithm.RunContext;
import com.nosfabrica.graperank.algorithm.RunRequest;
import com.nosfabrica.graperank.algorithm.ScoreAlgorithm;
import com.nosfabrica.graperank.db.Edges;
import com.nosfabrica.graperank.db.IncomingRelationships;
import com.nosfabrica.graperank.db.PubkeyGraphDB;
import com.nosfabrica.graperank.db.PubkeyIncoming;
import com.nosfabrica.graperank.db.PubkeyRelationshipsCache;
import com.nosfabrica.graperank.db.ReachableUser;
import com.nosfabrica.graperank.db.RelationshipInfo;
import com.nosfabrica.graperank.db.StoredScore;
import com.nosfabrica.graperank.db.StoredScores;
import com.nosfabrica.graperank.db.Walk;
import com.nosfabrica.graperank.db.WorkerGraph;
import com.nosfabrica.graperank.exceptions.UnknownRelationshipException;
import com.nosfabrica.graperank.rank.ScoreCard;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Runs {@link GrapeRankAlgorithm} on a fixture named by pubkey: gives each pubkey a User id on
 * first sight (the Observer first, then the reached users in pubkey order) and names the result
 * by pubkey again. {@link #order()} is the run's row order, for the reference implementation.
 */
public final class PubkeyRun {

    private final PubkeyGraphDB graph;
    private final PubkeyRelationshipsCache cache;
    private final Map<String, Integer> ids = new HashMap<>();
    private final List<String> pubkeys = new ArrayList<>();
    private int readsOfAllStoredScores;

    public PubkeyRun(PubkeyGraphDB graph, PubkeyRelationshipsCache cache) {
        this.graph = graph;
        this.cache = cache;
    }

    /** How many times a run read all of the Observer's stored scores. */
    public int readsOfAllStoredScores() {
        return readsOfAllStoredScores;
    }

    synchronized int idOf(String pubkey) {
        return ids.computeIfAbsent(pubkey, p -> {
            pubkeys.add(p);
            return pubkeys.size() - 1;
        });
    }

    synchronized String pubkeyOf(int id) {
        return pubkeys.get(id);
    }

    /** Pubkeys in User id order. */
    Comparator<String> order() {
        return Comparator.comparingInt(this::idOf);
    }

    PubkeyResult graperankAllSteps(String observer) {
        return graperankAllSteps(observer, Constants.DEFAULT_PARAMS);
    }

    PubkeyResult graperankAllSteps(String observer, GrapeRankParams params) {
        return graperankAllSteps(observer, params, List.of());
    }

    PubkeyResult graperankAllSteps(String observer, GrapeRankParams params, Collection<String> designated) {
        return graperankAllSteps(observer, params, designated, List.of());
    }

    PubkeyResult graperankAllSteps(String observer, GrapeRankParams params, Collection<String> designated,
                                   Collection<String> compromised) {
        int observerId = idOf(observer);
        Graph graph = new Graph(observer);
        return named(observer, new GrapeRankAlgorithm(graph, graph)
                .graperankAllSteps(observerId, params, idsOf(designated), idsOf(compromised)));
    }

    /** The same fixture through a registered algorithm, as the worker runs it. */
    public <P> PubkeyResult run(ScoreAlgorithm<P> algorithm, JsonNode params, String observer,
                                Collection<String> designated, Collection<String> compromised) {
        int observerId = idOf(observer);
        Graph graph = new Graph(observer);
        return named(observer, algorithm.prepare(params)
                .run(new RunRequest(observerId, idsOf(designated), idsOf(compromised)), new RunContext(graph, graph)));
    }

    /** A prepared run's result by User id, as the worker holds it. */
    public GrapeRankResult scored(PreparedRun prepared, String observer) {
        Graph graph = new Graph(observer);
        return prepared.run(new RunRequest(idOf(observer), List.of(), List.of()), new RunContext(graph, graph));
    }

    private PubkeyResult named(String observer, GrapeRankResult result) {
        Map<String, ScoreCard> cards = new LinkedHashMap<>();
        result.scorecardsById().forEach((id, card) -> {
            card.setObserver(observer);
            card.setObservee(pubkeyOf(id));
            card.setContext("not a bot");
            cards.put(pubkeyOf(id), card);
        });
        return new PubkeyResult(cards, result.rounds(), result.durationSeconds(),
                result.success(), pubkeysOf(result.changedScoreIds()),
                pubkeysOf(result.droppedBelowCutoffIds()), pubkeysOf(result.writeIds()),
                pubkeysOf(result.clearIds()), result.persistFloor(), result.error());
    }

    private List<Integer> idsOf(Collection<String> keys) {
        List<Integer> out = new ArrayList<>();
        if (keys != null) for (String key : keys) out.add(key == null ? null : idOf(key));
        return out;
    }

    private List<String> pubkeysOf(List<Integer> list) {
        if (list == null) return null;
        List<String> out = new ArrayList<>(list.size());
        for (int id : list) out.add(pubkeyOf(id));
        return out;
    }

    /** The fixture as the graph and the stored scores: what it says of each user, asked once. */
    private final class Graph implements WorkerGraph, StoredScores {
        private final String observer;
        private final Map<String, ReachableUser> known = new HashMap<>();

        Graph(String observer) {
            this.observer = observer;
        }

        @Override
        public String type() {
            return "fixture";
        }

        @Override
        public Walk walk(int observerId) {
            Map<String, ReachableUser> reached = new TreeMap<>(graph.getReachableUsers(pubkeyOf(observerId)));
            known.putAll(reached);
            reached.remove(observer);
            int[] ids = new int[reached.size()];
            int[] hops = new int[reached.size()];
            int i = 0;
            for (Map.Entry<String, ReachableUser> entry : reached.entrySet()) {
                ids[i] = idOf(entry.getKey());
                hops[i++] = entry.getValue().hops();
            }
            return new Walk(ids, hops, 0);
        }

        private synchronized ReachableUser user(int id) {
            String pubkey = pubkeyOf(id);
            if (!known.containsKey(pubkey)) {
                Map<String, ReachableUser> unreached = graph.getUnreachedUsers(observer, List.of(pubkey));
                known.put(pubkey, unreached == null ? null : unreached.get(pubkey));
            }
            return known.get(pubkey);
        }

        @Override
        public Map<Integer, String> penalisedNip05Of(int[] ids) {
            Map<Integer, String> out = new HashMap<>();
            for (int id : ids) {
                ReachableUser user = user(id);
                if (user != null && user.nip05Status() != null) out.put(id, user.nip05Status());
            }
            return out;
        }

        @Override
        public Map<Integer, StoredScore> scoresOf(int observerId) {
            readsOfAllStoredScores++;
            Map<Integer, StoredScore> out = new HashMap<>();
            known.forEach((pubkey, user) -> {
                StoredScore score = stored(user);
                if (score != null) out.put(idOf(pubkey), score);
            });
            return out;
        }

        @Override
        public Map<Integer, StoredScore> scoresFor(int observerId, Collection<Integer> observees) {
            Map<Integer, StoredScore> out = new HashMap<>();
            for (int id : observees) {
                StoredScore score = stored(user(id));
                if (score != null) out.put(id, score);
            }
            return out;
        }

        private static StoredScore stored(ReachableUser user) {
            if (user == null || (user.storedInfluence() == null && user.storedHops() == null
                    && user.storedTrustedFollowers() == null)) return null;
            return new StoredScore(user.storedInfluence(), user.storedHops(), user.storedTrustedFollowers());
        }

        @Override
        public int parallelism() {
            return cache.maxConcurrentFetches();
        }

        @Override
        public IncomingRelationships incoming(int[] ratees) {
            List<String> keys = new ArrayList<>();
            for (int id : ratees) keys.add(pubkeyOf(id));
            PubkeyIncoming incoming = cache.getIncomingBulk(keys);
            return new IncomingRelationships(edges(ratees, incoming.follows(), "FOLLOWS"),
                    edges(ratees, incoming.mutes(), "MUTES"), edges(ratees, incoming.reports(), "REPORTS"));
        }

        /** Each ratee's raters together and ascending, as the real readers give them. */
        private Edges edges(int[] ratees, List<RelationshipInfo> relationships, String type) {
            Map<Integer, List<Integer>> raters = new HashMap<>();
            for (RelationshipInfo rel : relationships) {
                if (!rel.getRelationship().equals(type)) throw new UnknownRelationshipException(rel.getRelationship());
                raters.computeIfAbsent(idOf(rel.getTarget()), k -> new ArrayList<>()).add(idOf(rel.getSource()));
            }
            Edges edges = new Edges();
            for (int ratee : ratees) {
                List<Integer> of = raters.get(ratee);
                if (of != null) edges.addAll(ratee, of.stream().mapToInt(Integer::intValue).toArray());
            }
            return edges;
        }

        @Override
        public Map<Integer, int[]> designations(int[] designators) {
            List<String> keys = new ArrayList<>();
            for (int id : designators) keys.add(pubkeyOf(id));
            Map<Integer, int[]> out = new HashMap<>();
            for (Map.Entry<String, Set<String>> entry : cache.getDesignationsBulk(keys).entrySet()) {
                if (entry.getValue() == null || entry.getValue().isEmpty()) continue;
                out.put(idOf(entry.getKey()), entry.getValue().stream().mapToInt(PubkeyRun.this::idOf).sorted().toArray());
            }
            return out;
        }
    }
}
