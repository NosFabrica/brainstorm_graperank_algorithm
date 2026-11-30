package com.nosfabrica.graperank.db;

import com.nosfabrica.graperank.grape.Constants;

import java.util.Collection;
import java.util.HashMap;
import java.util.Map;

/**
 * An Observer's reach, by User id: Neo4j answers who and how far, Postgres gives the stored
 * scores. A NIP-05 status reads as none unless it is penalised (only a penalised one changes a
 * score).
 */
public class ScorecardGraphDB implements IGraphDB {

    private final Neo4jHelper graph;
    private final PostgresHelper postgres;

    public ScorecardGraphDB(Neo4jHelper graph, PostgresHelper postgres) {
        this.graph = graph;
        this.postgres = postgres;
    }

    @Override
    public Map<Integer, ReachableUser> getReachableUsers(int observer) {
        Map<Integer, ReachableUser> result = new HashMap<>();
        Neo4jHelper.Walk walk = graph.walk(observer);
        if (walk.withoutId() > 0) System.out.println("Follow walk: " + walk.withoutId() + " reached nodes without a user_id left out");
        if (walk.ids().length == 0) return result;

        Map<Integer, String> penalised = graph.penalisedNip05();
        Map<Integer, StoredScore> stored = postgres.scoresOf(observer);
        result.put(observer, reachableUser(0, stored.get(observer), penalised.get(observer)));
        for (int i = 0; i < walk.ids().length; i++) {
            int id = walk.ids()[i];
            result.put(id, reachableUser(walk.hops()[i], stored.get(id), penalised.get(id)));
        }
        return result;
    }

    @Override
    public Map<Integer, ReachableUser> getUnreachedUsers(int observer, Collection<Integer> ids) {
        Map<Integer, ReachableUser> result = new HashMap<>();
        if (ids == null || ids.isEmpty()) return result;
        Map<Integer, StoredScore> stored = postgres.scoresFor(observer, ids);
        Map<Integer, String> penalised = graph.penalisedNip05Of(ids);
        int unreachable = (int) Constants.UNREACHABLE_HOPS;
        for (Integer id : ids) {
            if (stored.containsKey(id) || penalised.containsKey(id)) {
                result.put(id, reachableUser(unreachable, stored.get(id), penalised.get(id)));
            }
        }
        return result;
    }

    private static ReachableUser reachableUser(int hops, StoredScore score, String nip05Status) {
        if (score == null) return new ReachableUser(hops, null, null, null, nip05Status);
        return new ReachableUser(hops, score.influence(), score.hops(), score.trustedFollowers(), nip05Status);
    }
}
