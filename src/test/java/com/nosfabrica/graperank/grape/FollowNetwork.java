package com.nosfabrica.graperank.grape;

import com.nosfabrica.graperank.algorithm.ScoreAlgorithm;
import com.nosfabrica.graperank.db.PubkeyRelationshipsCache;
import com.nosfabrica.graperank.db.ReachableUser;
import com.nosfabrica.graperank.db.RelationshipInfo;
import com.nosfabrica.graperank.rank.ScoreCard;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/** A network written out follow by follow. Who the Observer reaches, and how far, comes from its
 * follows as in the real walk, so a test cannot claim a user nobody follows. */
final class FollowNetwork {

    static final String OBSERVER = "observer";

    private final Map<String, Set<String>> follows = new HashMap<>();
    private final Map<String, Set<String>> followers = new HashMap<>();
    private final Map<String, Set<String>> muters = new HashMap<>();
    private final Map<String, Set<String>> designations = new HashMap<>();
    private final Map<String, String> nip05 = new HashMap<>();

    private static void put(Map<String, Set<String>> map, String key, String value) {
        map.computeIfAbsent(key, k -> new TreeSet<>()).add(value);
    }

    FollowNetwork follow(String follower, String followed) {
        put(follows, follower, followed);
        put(followers, followed, follower);
        return this;
    }

    FollowNetwork follow(String follower, Collection<String> followed) {
        followed.forEach(f -> follow(follower, f));
        return this;
    }

    FollowNetwork mute(String muter, String muted) {
        put(muters, muted, muter);
        return this;
    }

    FollowNetwork designate(String designator, String key) {
        put(designations, designator, key);
        return this;
    }

    FollowNetwork nip05(String user, String status) {
        nip05.put(user, status);
        return this;
    }

    /** `count` names under one prefix. */
    static List<String> names(String prefix, int count) {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < count; i++) out.add(String.format("%s-%05d", prefix, i));
        return out;
    }

    private Map<String, ReachableUser> walk(String observer) {
        Map<String, ReachableUser> reached = new HashMap<>();
        if (!follows.containsKey(observer)) return reached;
        ArrayDeque<String> queue = new ArrayDeque<>(List.of(observer));
        reached.put(observer, new ReachableUser(0, null));
        while (!queue.isEmpty()) {
            String user = queue.remove();
            for (String next : follows.getOrDefault(user, Set.of())) {
                if (reached.containsKey(next)) continue;
                reached.put(next, new ReachableUser(reached.get(user).hops() + 1, null, nip05.get(next)));
                queue.add(next);
            }
        }
        return reached;
    }

    PubkeyResult result(ScoreAlgorithm<?> algorithm, Collection<String> designated, Collection<String> compromised) {
        PubkeyRelationshipsCache cache = new PubkeyRelationshipsCache() {
            @Override
            public List<RelationshipInfo> getIncomingFollowsBulk(List<String> pubkeys) {
                return edges(pubkeys, followers, "FOLLOWS");
            }

            @Override
            public List<RelationshipInfo> getIncomingMutesBulk(List<String> pubkeys) {
                return edges(pubkeys, muters, "MUTES");
            }

            @Override
            public List<RelationshipInfo> getIncomingReportsBulk(List<String> pubkeys) {
                return List.of();
            }

            @Override
            public Map<String, Set<String>> getDesignationsBulk(List<String> designators) {
                Map<String, Set<String>> out = new HashMap<>();
                for (String d : designators) if (designations.containsKey(d)) out.put(d, designations.get(d));
                return out;
            }
        };
        return new PubkeyRun(this::walk, cache)
                .run(algorithm, algorithm.defaultParams(), OBSERVER, designated, compromised);
    }

    Map<String, ScoreCard> scores(ScoreAlgorithm<?> algorithm) {
        return result(algorithm, List.of(), List.of()).scorecards();
    }

    private static List<RelationshipInfo> edges(List<String> batch, Map<String, Set<String>> by, String type) {
        List<RelationshipInfo> out = new ArrayList<>();
        for (String target : batch) {
            for (String source : by.getOrDefault(target, Set.of())) out.add(new RelationshipInfo(source, type, target));
        }
        return out;
    }
}
