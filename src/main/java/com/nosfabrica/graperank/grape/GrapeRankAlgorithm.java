package com.nosfabrica.graperank.grape;

import com.nosfabrica.graperank.db.Edges;
import com.nosfabrica.graperank.db.IncomingRelationships;
import com.nosfabrica.graperank.db.ReachableUser;
import com.nosfabrica.graperank.db.StoredScore;
import com.nosfabrica.graperank.db.StoredScores;
import com.nosfabrica.graperank.db.Walk;
import com.nosfabrica.graperank.db.WorkerGraph;
import com.nosfabrica.graperank.exceptions.ErrorCode;
import com.nosfabrica.graperank.rank.ScoreCard;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CompletionService;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;

/** One Observer's run, every user by User id: the graph from a {@link WorkerGraph}, the last
 * run's Scorecards from {@link StoredScores}. */
public class GrapeRankAlgorithm {
    private final WorkerGraph graph;
    private final StoredScores scores;

    public GrapeRankAlgorithm(WorkerGraph graph, StoredScores scores) {
        this.graph = graph;
        this.scores = scores;
    }

    private static ReachableUser reachableUser(int hops, StoredScore score, String nip05Status) {
        if (score == null) return new ReachableUser(hops, null, null, null, nip05Status);
        return new ReachableUser(hops, score.influence(), score.hops(), score.trustedFollowers(), nip05Status);
    }

    /** Everyone the Observer reaches by follows, plus the Observer, with what the last run stored
     * and any penalised NIP-05 status; empty when the Observer reaches nobody. */
    private Map<Integer, ReachableUser> reachable(int observer) {
        Map<Integer, ReachableUser> result = new HashMap<>();
        Walk walk = graph.walk(observer);
        if (walk.withoutId() > 0) System.out.println("Follow walk: " + walk.withoutId() + " reached nodes without a user_id left out");
        if (walk.ids().length == 0) return result;
        int[] users = Arrays.copyOf(walk.ids(), walk.ids().length + 1);
        users[walk.ids().length] = observer;
        Map<Integer, String> penalised = graph.penalisedNip05Of(users);
        Map<Integer, StoredScore> stored = scores.scoresOf(observer);
        result.put(observer, reachableUser(0, stored.get(observer), penalised.get(observer)));
        for (int i = 0; i < walk.ids().length; i++) {
            int id = walk.ids()[i];
            result.put(id, reachableUser(walk.hops()[i], stored.get(id), penalised.get(id)));
        }
        return result;
    }

    /** For [ids] the walk did not reach: what the last run stored and a penalised NIP-05 status,
     * at hops `UNREACHABLE_HOPS`. Users with neither are absent. */
    private Map<Integer, ReachableUser> unreached(int observer, List<Integer> ids) {
        Map<Integer, ReachableUser> result = new HashMap<>();
        if (ids.isEmpty()) return result;
        Map<Integer, StoredScore> stored = scores.scoresFor(observer, ids);
        Map<Integer, String> penalised = graph.penalisedNip05Of(ids.stream().mapToInt(Integer::intValue).toArray());
        int unreachable = (int) Constants.UNREACHABLE_HOPS;
        for (Integer id : ids) {
            if (stored.containsKey(id) || penalised.containsKey(id)) {
                result.put(id, reachableUser(unreachable, stored.get(id), penalised.get(id)));
            }
        }
        return result;
    }

    public static double convertInputToConfidence(double input, double rigor) {
        double rigority = -Math.log(rigor);
        double fooB = -input * rigority;
        double fooA = Math.exp(fooB);
        double confidence = 1 - fooA;
        return confidence;
    }

    /** Append each relationship between two users the run scores as a rating edge of [kind]; the
     * Observer's own follows are their own kind. Returns how many it kept. */
    private static int addRatings(Edges edges, byte kind, ScoreGraph graph, ScoreGraph.EdgeList ratings) {
        int added = 0;
        for (int e = 0; e < edges.size(); e++) {
            int rater = graph.row(edges.rater(e));
            int ratee = graph.row(edges.ratee(e));
            if (rater < 0 || ratee < 0) continue;
            byte k = kind == ScoreGraph.FOLLOW && edges.rater(e) == graph.observer ? ScoreGraph.OBSERVER_FOLLOW : kind;
            ratings.add(ratee, rater, k);
            added++;
        }
        return added;
    }

    /** Each designation by someone other than the Observer, as a rating of its kind: designators
     * and their keys ascending, so the edge order, part of the result, does not depend on fetch
     * order. The Observer's own are pinned instead. Returns how many it kept. */
    private static int addDesignations(int[] designators, Map<Integer, int[]> designations,
                                       ScoreGraph graph, ScoreGraph.EdgeList ratings) {
        int added = 0;
        for (int designator : designators) {
            int[] designated = designations.get(designator);
            if (designated == null || designator == graph.observer) continue;
            int rater = graph.row(designator);
            if (rater < 0) continue;
            for (int key : designated) {
                int ratee = graph.row(key);
                if (ratee < 0 || key == designator) continue;
                ratings.add(ratee, rater, ScoreGraph.DESIGNATE);
                added++;
            }
        }
        return added;
    }

    /** Every designator's chosen keys, fetched in batches on `parallelism` threads. */
    private Map<Integer, int[]> fetchDesignations(int[] designators, int parallelism) {
        Map<Integer, int[]> designations = new HashMap<>();
        ExecutorService fetchers = Executors.newFixedThreadPool(parallelism, daemonThreads());
        try {
            List<Future<Map<Integer, int[]>>> batches = new ArrayList<>();
            for (int[] batch : chunked(designators, BATCH_SIZE)) {
                batches.add(fetchers.submit(() -> graph.designations(batch)));
            }
            for (Future<Map<Integer, int[]>> batch : batches) designations.putAll(await(batch));
        } finally {
            fetchers.shutdownNow();
        }
        return designations;
    }

    /** The follow walk's users plus what is stored for the relevant users it did not reach
     * (keys reached only by designation), so every diff sees their stored scores. */
    private Map<Integer, ReachableUser> withUnreached(int observer, Map<Integer, ReachableUser> reachable, int[] relevantUsers) {
        List<Integer> unreached = new ArrayList<>();
        for (int id : relevantUsers) if (!reachable.containsKey(id)) unreached.add(id);
        Map<Integer, ReachableUser> stored = new HashMap<>(reachable);
        for (int from = 0; from < unreached.size(); from += BATCH_SIZE) {
            stored.putAll(unreached(observer, unreached.subList(from, Math.min(from + BATCH_SIZE, unreached.size()))));
        }
        return stored;
    }

    /** Each relevant user's NIP-05 penalty (ADR 0006), from the follow walk for users it reached
     * and the unreached lookup for the rest. Returns how many apply. */
    private static int applyNip05Penalties(ScoreGraph graph, Map<Integer, ReachableUser> stored) {
        int applied = 0;
        for (int i = 0; i < graph.size(); i++) {
            ReachableUser user = stored.get(graph.userIds[i]);
            if (user == null || user.nip05Status() == null) continue;
            double f = Constants.nip05Factor(user.nip05Status());
            if (f != 1.0 && !graph.pinned[i]) {
                graph.penalize(i, f);
                applied++;
            }
        }
        return applied;
    }

    /** Zero every compromised key the run holds, after the pins, so a designation pin is
     * overridden too. Returns how many apply. */
    static int applyCompromised(ScoreGraph graph, Collection<Integer> compromised) {
        if (compromised == null) return 0;
        int applied = 0;
        for (Integer id : new HashSet<>(compromised)) {
            if (id == null || id == graph.observer) continue;
            int row = graph.row(id);
            if (row >= 0) {
                graph.compromise(row);
                applied++;
            }
        }
        return applied;
    }

    /** Keys the Observer designated in their kind-10040 (the keys they trust to publish
     * assertions for them), minus the Observer. */
    static Set<Integer> designatedUsersOf(int observer, Collection<Integer> designated) {
        Set<Integer> out = new HashSet<>();
        if (designated != null) {
            for (Integer id : designated) if (id != null && id != observer) out.add(id);
        }
        return out;
    }

    private static List<Integer> boxed(int[] ids) {
        List<Integer> out = new ArrayList<>(ids == null ? 0 : ids.length);
        if (ids != null) for (int id : ids) out.add(id);
        return out;
    }

    private static final int BATCH_SIZE = 1000;
    private record TimedFetch(IncomingRelationships incoming, long fetchMillis) {}

    private static <T> Future<T> take(CompletionService<T> done) {
        try {
            return done.take();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while fetching relationships", e);
        }
    }

    private static <T> T await(Future<T> future) {
        try {
            return future.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while fetching relationships", e);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof RuntimeException runtime) throw runtime;
            if (cause instanceof Error error) throw error;
            throw new IllegalStateException(cause);
        }
    }

    private static ThreadFactory daemonThreads() {
        AtomicInteger count = new AtomicInteger();
        return runnable -> {
            Thread thread = new Thread(runnable, "relationship-fetch-" + count.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        };
    }

    static List<int[]> chunked(int[] ids, int size) {
        List<int[]> chunks = new ArrayList<>();
        for (int i = 0; i < ids.length; i += size) chunks.add(Arrays.copyOfRange(ids, i, Math.min(i + size, ids.length)));
        return chunks;
    }

    public IdGrapeRankResult graperankAllSteps(int observer) {
        return graperankAllSteps(observer, Constants.DEFAULT_PARAMS, List.of(), List.of());
    }

    /** `designated`: the keys the Observer listed in their kind-10040, as the request carries
     * them; the Observer's own designations add to them. They are scored at
     * {@link Constants#DESIGNATED_KEY_INFLUENCE} regardless of the graph, and scored even when the
     * Observer's graph never reaches them.
     *
     * Everyone else the Observer reaches rates their designated keys at
     * {@link Constants#DESIGNATION_RATING}, and those keys join the run even when no follow
     * reaches them. One level only: a key reached just by designation doesn't have its own
     * designations read.
     *
     * `compromised`: keys brainstorm_server marks compromised. Each is held at Influence 0 (see
     * {@link ScoreGraph#compromise}), so nothing it rates counts, even when the Observer designated
     * it. The Observer itself is never zeroed: a run is its own perspective. */
    public IdGrapeRankResult graperankAllSteps(int observer, GrapeRankParams params,
                                               Collection<Integer> designated, Collection<Integer> compromised) {
        long startTime = System.currentTimeMillis();

        long reachStartTime = System.currentTimeMillis();
        Map<Integer, ReachableUser> reachable = reachable(observer);
        Map<Integer, Double> storedInfluence = new HashMap<>();
        Map<Integer, Double> userDistanceMap = new HashMap<>();
        for (Map.Entry<Integer, ReachableUser> entry : reachable.entrySet()) {
            storedInfluence.put(entry.getKey(), entry.getValue().storedInfluence());
            if (entry.getValue().hops() <= Constants.MAX_HOPS) {
                userDistanceMap.put(entry.getKey(), (double) entry.getValue().hops());
            }
        }
        int[] designators = reachable.keySet().stream().mapToInt(Integer::intValue).sorted().toArray();
        System.out.println("TIMING reachable-users fetch (graph=" + graph.type() + ") took "
                + (System.currentTimeMillis() - reachStartTime) / 1000.0
                + " seconds (" + designators.length + " reachable users, "
                + userDistanceMap.size() + " within " + Constants.MAX_HOPS + " hops)");

        long designationStartTime = System.currentTimeMillis();
        int parallelism = graph.parallelism();
        // The Observer's own are read even when the follow walk returned nothing (no follows yet):
        // a zap signer is known only from the graph.
        int[] designationsToRead = designators;
        if (!reachable.containsKey(observer)) {
            designationsToRead = Arrays.copyOf(designators, designators.length + 1);
            designationsToRead[designators.length] = observer;
        }
        Map<Integer, int[]> designations = fetchDesignations(designationsToRead, parallelism);
        Set<Integer> designatedUsers = designatedUsersOf(observer, designated);
        designatedUsers.addAll(designatedUsersOf(observer, boxed(designations.get(observer))));

        TreeSet<Integer> relevant = new TreeSet<>(reachable.keySet());
        for (int designator : designators) {
            int[] keys = designations.get(designator);
            if (keys != null) for (int key : keys) relevant.add(key);
        }
        relevant.addAll(designatedUsers);
        int[] relevantUsers = relevant.stream().mapToInt(Integer::intValue).toArray();
        System.out.println("TIMING designations fetch took "
                + (System.currentTimeMillis() - designationStartTime) / 1000.0
                + " seconds (" + designations.size() + " designators, "
                + relevantUsers.length + " relevant users)");

        long initStartTime = System.currentTimeMillis();
        Map<Integer, ReachableUser> stored = withUnreached(observer, reachable, relevantUsers);
        for (Map.Entry<Integer, ReachableUser> entry : stored.entrySet()) {
            if (!reachable.containsKey(entry.getKey())) storedInfluence.put(entry.getKey(), entry.getValue().storedInfluence());
        }
        ScoreGraph graph = new ScoreGraph(observer, relevantUsers, userDistanceMap);
        for (int id : designatedUsers) graph.pin(graph.row(id));
        int penalised = applyNip05Penalties(graph, stored);
        int compromisedCount = applyCompromised(graph, compromised);
        int n = graph.size();
        System.out.println("TIMING scorecard init took "
                + (System.currentTimeMillis() - initStartTime) / 1000.0 + " seconds ("
                + (relevantUsers.length - reachable.size()) + " unreached, "
                + (stored.size() - reachable.size()) + " of them stored, "
                + penalised + " NIP-05 penalties, " + compromisedCount + " compromised)");

        ScoreGraph.EdgeList ratings = new ScoreGraph.EdgeList();

        long gatherStartTime = System.currentTimeMillis();
        long fetchMillis = 0;
        long waitMillis = 0;
        long edgeCount = 0;
        // Each ratee is in exactly one batch, so batches are taken as they finish: the CSR rows
        // come out the same. Twice the threads in flight, so no thread waits on a slow batch.
        List<int[]> batches = chunked(relevantUsers, BATCH_SIZE);
        ExecutorService fetchers = Executors.newFixedThreadPool(parallelism, daemonThreads());
        try {
            CompletionService<TimedFetch> done = new ExecutorCompletionService<>(fetchers);
            int next = 0;
            int inFlight = 0;
            for (int iteration = 0; iteration < batches.size(); iteration++) {
                while (next < batches.size() && inFlight < 2 * parallelism) {
                    int[] batch = batches.get(next++);
                    done.submit(() -> {
                        long start = System.currentTimeMillis();
                        IncomingRelationships fetched = this.graph.incoming(batch);
                        return new TimedFetch(fetched, System.currentTimeMillis() - start);
                    });
                    inFlight++;
                }

                long waitStart = System.currentTimeMillis();
                TimedFetch timed = await(take(done));
                inFlight--;
                waitMillis += System.currentTimeMillis() - waitStart;
                fetchMillis += timed.fetchMillis();
                IncomingRelationships incoming = timed.incoming();

                // Per ratee the sweep sums follows, then mutes, then reports; the order is part of the result.
                edgeCount += addRatings(incoming.follows(), ScoreGraph.FOLLOW, graph, ratings);
                edgeCount += addRatings(incoming.mutes(), ScoreGraph.MUTE, graph, ratings);
                edgeCount += addRatings(incoming.reports(), ScoreGraph.REPORT, graph, ratings);
            }
        } finally {
            fetchers.shutdownNow();
        }
        // After every batch, so each ratee's designations follow its follows, mutes and reports.
        edgeCount += addDesignations(designators, designations, graph, ratings);

        ScoreGraph.Csr ratingsByUser = ratings.toCsr(n);

        long gatherMillis = System.currentTimeMillis() - gatherStartTime;
        System.out.println("TIMING relationship gather (graph=" + this.graph.type() + ") took " + gatherMillis / 1000.0
                + " seconds (fetch " + fetchMillis / 1000.0
                + "s summed over " + parallelism + " threads, waited " + waitMillis / 1000.0
                + "s, build " + (gatherMillis - waitMillis) / 1000.0
                + "s, " + edgeCount + " edges)");

        long algoStartTime = System.currentTimeMillis();
        int rounds = graph.iterate(ratingsByUser, params);
        long algoEndTime = System.currentTimeMillis();
        System.out.println("Algorithm took " + (algoEndTime - algoStartTime) / 1000.0 + " seconds");

        // Before anything reads Influence: counts, verified, the publish diff and the write set.
        int held = graph.holdInfluence(storedInfluence, Constants.INFLUENCE_DEAD_ZONE, Constants.PERSIST_FLOOR);
        System.out.println("TIMING influence dead zone: held " + held + " of " + n);

        System.out.println("Getting trusted followers for each user...");
        long trustedStartTime = System.currentTimeMillis();
        graph.countTrustedRaters(ratingsByUser, params);

        System.out.println("TIMING trusted follower/reporter counts took "
                + (System.currentTimeMillis() - trustedStartTime) / 1000.0 + " seconds");

        long diffStartTime = System.currentTimeMillis();
        List<Integer> changedScoreIds = new ArrayList<>();
        List<Integer> droppedBelowCutoffIds = new ArrayList<>();
        double cutoff = 0.02;

        for (int i = 0; i < n; i++) {
            int id = graph.userIds[i];
            double newScore = graph.influence[i];
            double newRounded = Math.round(newScore * 100.0) / 100.0;

            Double prev = storedInfluence.get(id);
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

        Map<Integer, ScoreCard> scorecards = graph.toScorecards(params.verifiedFollowersInfluenceCutoff());
        List<Integer> neo4jWriteIds = neo4jWriteIds(scorecards, stored, Constants.PERSIST_FLOOR);
        List<Integer> neo4jClearIds = neo4jClearIds(scorecards, stored, Constants.PERSIST_FLOOR);
        System.out.println("TIMING neo4j write set: " + neo4jWriteIds.size() + " of " + scorecards.size()
                + ", clear set: " + neo4jClearIds.size());

        long finalTime = System.currentTimeMillis() - startTime;
        System.out.println("Entire process took " + (finalTime) / 1000.0 + " seconds");

        // Graph users only: designated keys are added regardless of the graph, so an
        // Observer with no follows but a kind-10040 is still "not connected".
        boolean success = reachable.size() > 1;
        GrapeRankError error = success
                ? null
                : new GrapeRankError(ErrorCode.NO_ELIGIBLE_USERS, "Observer is not connected to any other users in the graph");

        IdGrapeRankResult result = new IdGrapeRankResult(
                scorecards, rounds, finalTime / 1000.0, success, changedScoreIds, droppedBelowCutoffIds, error);
        result.setNeo4jWriteIds(neo4jWriteIds);
        result.setNeo4jClearIds(neo4jClearIds);
        result.setNeo4jPersistFloor(Constants.PERSIST_FLOOR);
        return result;
    }

    /** Scorecards above the persist floor whose persisted fields differ from what is stored, or
     * that have none stored. Influence is compared exactly: the dead zone already returned the
     * stored value for noise, and the stored value must follow every move past it, or the next
     * run's dead zone would measure from a stale value and flip the cutoffs back. */
    static List<Integer> neo4jWriteIds(Map<Integer, ScoreCard> scorecards, Map<Integer, ReachableUser> stored,
                                       double floor) {
        List<Integer> out = new ArrayList<>();
        for (Map.Entry<Integer, ScoreCard> entry : scorecards.entrySet()) {
            ScoreCard card = entry.getValue();
            if (card.getInfluence() <= floor) continue;
            ReachableUser prev = stored.get(entry.getKey());
            if (prev == null
                    || prev.storedInfluence() == null
                    || Double.compare(prev.storedInfluence(), card.getInfluence()) != 0
                    || !Long.valueOf(card.getHops()).equals(prev.storedHops())
                    || !Long.valueOf(card.getTrustedFollowers()).equals(prev.storedTrustedFollowers())) {
                out.add(entry.getKey());
            }
        }
        return out;
    }

    /** Scorecards at or below the persist floor that still have any score stored. */
    static List<Integer> neo4jClearIds(Map<Integer, ScoreCard> scorecards, Map<Integer, ReachableUser> stored,
                                       double floor) {
        List<Integer> out = new ArrayList<>();
        for (Map.Entry<Integer, ScoreCard> entry : scorecards.entrySet()) {
            if (entry.getValue().getInfluence() > floor) continue;
            ReachableUser prev = stored.get(entry.getKey());
            if (prev != null && (prev.storedInfluence() != null || prev.storedHops() != null
                    || prev.storedTrustedFollowers() != null)) {
                out.add(entry.getKey());
            }
        }
        return out;
    }
}
