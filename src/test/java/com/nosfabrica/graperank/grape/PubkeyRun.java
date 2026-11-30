package com.nosfabrica.graperank.grape;

import com.nosfabrica.graperank.db.Edges;
import com.nosfabrica.graperank.db.IGraphDB;
import com.nosfabrica.graperank.db.IRelationshipsCache;
import com.nosfabrica.graperank.db.IncomingRelationships;
import com.nosfabrica.graperank.db.PubkeyGraphDB;
import com.nosfabrica.graperank.db.PubkeyIncoming;
import com.nosfabrica.graperank.db.PubkeyRelationshipsCache;
import com.nosfabrica.graperank.db.ReachableUser;
import com.nosfabrica.graperank.db.RelationshipInfo;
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
final class PubkeyRun {

    private final PubkeyGraphDB graph;
    private final PubkeyRelationshipsCache cache;
    private final Map<String, Integer> ids = new HashMap<>();
    private final List<String> pubkeys = new ArrayList<>();

    PubkeyRun(PubkeyGraphDB graph, PubkeyRelationshipsCache cache) {
        this.graph = graph;
        this.cache = cache;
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

    GrapeRankResult graperankAllSteps(String observer) {
        return graperankAllSteps(observer, Constants.DEFAULT_PARAMS);
    }

    GrapeRankResult graperankAllSteps(String observer, GrapeRankParams params) {
        return graperankAllSteps(observer, params, List.of());
    }

    GrapeRankResult graperankAllSteps(String observer, GrapeRankParams params, Collection<String> designated) {
        return graperankAllSteps(observer, params, designated, List.of());
    }

    GrapeRankResult graperankAllSteps(String observer, GrapeRankParams params, Collection<String> designated,
                                      Collection<String> compromised) {
        int observerId = idOf(observer);
        IdGrapeRankResult result = new GrapeRankAlgorithm(new Graph(), new Cache())
                .graperankAllSteps(observerId, params, idsOf(designated), idsOf(compromised));
        Map<String, ScoreCard> cards = new LinkedHashMap<>();
        result.getScorecardsById().forEach((id, card) -> {
            card.setObserver(observer);
            card.setObservee(pubkeyOf(id));
            card.setContext("not a bot");
            cards.put(pubkeyOf(id), card);
        });
        GrapeRankResult named = new GrapeRankResult(cards, result.getRounds(), result.getDurationSeconds(),
                result.isSuccess(), pubkeysOf(result.getChangedScoreIds()),
                pubkeysOf(result.getDroppedBelowCutoffIds()), result.getError());
        named.setNeo4jWritePubkeys(pubkeysOf(result.getNeo4jWriteIds()));
        named.setNeo4jClearPubkeys(pubkeysOf(result.getNeo4jClearIds()));
        named.setNeo4jPersistFloor(result.getNeo4jPersistFloor());
        return named;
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

    private Map<Integer, ReachableUser> byId(Map<String, ReachableUser> users) {
        Map<Integer, ReachableUser> out = new HashMap<>();
        new TreeMap<>(users).forEach((pubkey, user) -> out.put(idOf(pubkey), user));
        return out;
    }

    private final class Graph implements IGraphDB {
        @Override
        public Map<Integer, ReachableUser> getReachableUsers(int observer) {
            return byId(graph.getReachableUsers(pubkeyOf(observer)));
        }

        @Override
        public Map<Integer, ReachableUser> getUnreachedUsers(int observer, Collection<Integer> unreached) {
            List<String> keys = new ArrayList<>();
            for (int id : unreached) keys.add(pubkeyOf(id));
            return byId(graph.getUnreachedUsers(pubkeyOf(observer), keys));
        }
    }

    private final class Cache implements IRelationshipsCache {
        @Override
        public int maxConcurrentFetches() {
            return cache.maxConcurrentFetches();
        }

        @Override
        public IncomingRelationships getIncomingBulk(int[] ratees) {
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
        public Map<Integer, int[]> getDesignationsBulk(int[] designators) {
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
