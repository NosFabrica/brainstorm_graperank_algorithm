package com.nosfabrica.graperank.grape;

import com.nosfabrica.graperank.db.PubkeyGraphDB;
import com.nosfabrica.graperank.db.PubkeyRelationshipsCache;
import com.nosfabrica.graperank.db.ReachableUser;
import com.nosfabrica.graperank.db.RelationshipInfo;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/** A random graph that is the same for the same seed: reach with stored scores on the rounding
 * edges, follows, mutes, reports, outsiders who rate without being reached, and designated keys
 * (the Observer, two reached users and the first outsider). */
public record SeededGraph(String observer, PubkeyGraphDB graph, PubkeyRelationshipsCache cache, List<String> designated,
                          List<String> pubkeys, List<String> outsiders) {

    private static final double[] PREVIOUS_ON_ROUNDING_EDGES = {0.0149, 0.015, 0.0195, 0.02, 0.025, 0.5};

    private static String pubkey(Random random, int i) {
        return String.format("%016x%016x%016x%016x", random.nextLong(), random.nextLong(), random.nextLong(), i);
    }

    public static SeededGraph of(long seed, int users, int meanFollows, boolean connected) {
        Random random = new Random(seed);
        List<String> pubkeys = new ArrayList<>();
        for (int i = 0; i < users; i++) pubkeys.add(pubkey(random, i));
        List<String> outsiders = new ArrayList<>();
        for (int i = 0; i < users / 10 + 1; i++) outsiders.add(pubkey(random, users + i));
        String observer = pubkeys.get(0);

        Map<String, ReachableUser> reachable = new HashMap<>();
        if (connected) {
            reachable.put(observer, new ReachableUser(0, random.nextBoolean() ? 1.0 : null, null, null));
            for (int i = 1; i < users; i++) {
                int hops = 1 + random.nextInt(Constants.MAX_HOPS + 2);
                double roll = random.nextDouble();
                Double previous = roll < 0.3 ? null
                        : roll < 0.5 ? PREVIOUS_ON_ROUNDING_EDGES[random.nextInt(PREVIOUS_ON_ROUNDING_EDGES.length)]
                        : random.nextDouble();
                reachable.put(pubkeys.get(i), new ReachableUser(hops, previous, null, null));
            }
        }

        Map<String, List<String>> followedBy = new HashMap<>();
        Map<String, List<String>> mutedBy = new HashMap<>();
        Map<String, List<String>> reportedBy = new HashMap<>();
        List<String> sources = new ArrayList<>(pubkeys);
        sources.addAll(outsiders);
        for (String source : sources) {
            int follows = source.equals(observer) ? 40 : random.nextInt(2 * meanFollows + 1);
            for (int k = 0; k < follows; k++) {
                String target = pubkeys.get((int) (users * Math.pow(random.nextDouble(), 2)));
                followedBy.computeIfAbsent(target, x -> new ArrayList<>()).add(source);
            }
            if (random.nextDouble() < 0.15) {
                mutedBy.computeIfAbsent(pubkeys.get(random.nextInt(users)), x -> new ArrayList<>()).add(source);
            }
            if (random.nextDouble() < 0.05) {
                reportedBy.computeIfAbsent(pubkeys.get(random.nextInt(users)), x -> new ArrayList<>()).add(source);
            }
        }

        List<String> designated = List.of(observer, pubkeys.get(3), pubkeys.get(users - 1), outsiders.get(0));

        PubkeyGraphDB graph = o -> new HashMap<>(reachable);
        PubkeyRelationshipsCache cache = new PubkeyRelationshipsCache() {
            @Override
            public List<RelationshipInfo> getIncomingFollowsBulk(List<String> batch) {
                return edges(batch, followedBy, "FOLLOWS");
            }

            @Override
            public List<RelationshipInfo> getIncomingMutesBulk(List<String> batch) {
                return edges(batch, mutedBy, "MUTES");
            }

            @Override
            public List<RelationshipInfo> getIncomingReportsBulk(List<String> batch) {
                return edges(batch, reportedBy, "REPORTS");
            }
        };
        return new SeededGraph(observer, graph, cache, designated, List.copyOf(pubkeys), List.copyOf(outsiders));
    }

    private static List<RelationshipInfo> edges(List<String> batch, Map<String, List<String>> by, String type) {
        List<RelationshipInfo> out = new ArrayList<>();
        for (String target : batch) {
            for (String source : by.getOrDefault(target, List.of())) {
                out.add(new RelationshipInfo(source, type, target));
            }
        }
        return out;
    }
}
