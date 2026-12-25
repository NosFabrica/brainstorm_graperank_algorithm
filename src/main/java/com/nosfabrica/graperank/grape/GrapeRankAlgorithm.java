package com.nosfabrica.graperank.grape;

import com.nosfabrica.graperank.algorithm.PostRun;
import com.nosfabrica.graperank.algorithm.RememberedScores;
import com.nosfabrica.graperank.algorithm.ScoredRun;
import com.nosfabrica.graperank.db.Edges;
import com.nosfabrica.graperank.db.IncomingRelationships;
import com.nosfabrica.graperank.db.StoredScore;
import com.nosfabrica.graperank.db.StoredScores;
import com.nosfabrica.graperank.db.Walk;
import com.nosfabrica.graperank.db.WorkerGraph;
import com.nosfabrica.graperank.exceptions.ErrorCode;
import com.nosfabrica.graperank.algorithm.Scorecards;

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

    private final Sweep sweep;
    /** Null for GrapeRank without one. */
    private final TrustCeiling ceiling;

    public GrapeRankAlgorithm(WorkerGraph graph, StoredScores scores) {
        this(graph, scores, Sweep.IN_PLACE);
    }

    public GrapeRankAlgorithm(WorkerGraph graph, StoredScores scores, Sweep sweep) {
        this(graph, scores, sweep, null);
    }

    /** [ceiling] holds each computed Influence to the trust that reaches the user; it needs a
     * synchronous [sweep]. */
    public GrapeRankAlgorithm(WorkerGraph graph, StoredScores scores, Sweep sweep, TrustCeiling ceiling) {
        if (ceiling != null && !sweep.synchronous) {
            throw new IllegalArgumentException("a trust ceiling needs a synchronous sweep");
        }
        this.sweep = sweep;
        this.ceiling = ceiling;
        this.graph = graph;
        this.scores = scores;
    }

    /** Everyone the Observer reaches by follows, plus the Observer, ascending by User id with
     * each one's follow distance beside it; nobody when the walk reached nobody. */
    private record Reached(int[] ids, int[] hops) {

        static Reached of(int observer, Walk walk) {
            int n = walk.ids().length;
            if (n == 0) return new Reached(new int[0], new int[0]);
            // Sorted by id; where an id comes twice the later one stands, the Observer first of all.
            long[] packed = new long[n + 1];
            packed[0] = (long) observer << 32;
            for (int i = 0; i < n; i++) packed[i + 1] = ((long) walk.ids()[i] << 32) | (i + 1);
            Arrays.sort(packed);
            int[] ids = new int[n + 1];
            int[] hops = new int[n + 1];
            int size = 0;
            for (int k = 0; k <= n; k++) {
                int id = (int) (packed[k] >>> 32);
                int from = (int) packed[k];
                if (size > 0 && ids[size - 1] == id) size--;
                ids[size] = id;
                hops[size++] = from == 0 ? 0 : walk.hops()[from - 1];
            }
            return size == n + 1 ? new Reached(ids, hops) : new Reached(Arrays.copyOf(ids, size), Arrays.copyOf(hops, size));
        }

        int size() {
            return ids.length;
        }

        /** Where [id] is, or negative. */
        int indexOf(int id) {
            return Arrays.binarySearch(ids, id);
        }
    }

    /** [reached] and [extra] as one ascending list without repeats. */
    private static int[] merged(int[] reached, TreeSet<Integer> extra) {
        int[] out = new int[reached.length + extra.size()];
        int size = 0;
        int i = 0;
        for (int next : extra) {
            while (i < reached.length && reached[i] < next) out[size++] = reached[i++];
            if (i < reached.length && reached[i] == next) i++;
            out[size++] = next;
        }
        while (i < reached.length) out[size++] = reached[i++];
        return size == out.length ? out : Arrays.copyOf(out, size);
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
            for (Future<Map<Integer, int[]>> batch : batches) designations.putAll(await(batch::get));
        } finally {
            fetchers.shutdownNow();
        }
        return designations;
    }

    /** Each relevant user's NIP-05 penalty (ADR 0006), from the status read for the users the
     * walk reached and the one looked up for the rest. Returns how many apply. */
    private static int applyNip05Penalties(ScoreGraph graph, Map<Integer, String> reached, Map<Integer, String> unreached) {
        if (reached.isEmpty() && unreached.isEmpty()) return 0;
        int applied = 0;
        for (int i = 0; i < graph.size(); i++) {
            String status = reached.get(graph.userIds[i]);
            if (status == null) status = unreached.get(graph.userIds[i]);
            if (status == null) continue;
            double f = Constants.nip05Factor(status);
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

    private interface Blocking<T> {
        T get() throws InterruptedException, ExecutionException;
    }

    private static <T> T await(Blocking<T> blocking) {
        try {
            return blocking.get();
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

    public GrapeRankResult graperankAllSteps(int observer) {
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
    public ScoredRun score(int observer, GrapeRankParams params,
                           Collection<Integer> designated, Collection<Integer> compromised) {

        long reachStartTime = System.currentTimeMillis();
        Walk walk = graph.walk(observer);
        if (walk.withoutId() > 0) System.out.println("Follow walk: " + walk.withoutId() + " reached nodes without a user_id left out");
        Reached reached = Reached.of(observer, walk);
        Map<Integer, String> penalised = Map.of();
        Map<Integer, StoredScore> storedScores = Map.of();
        int withinMaxHops = 0;
        if (reached.size() > 0) {
            penalised = graph.penalisedNip05Of(reached.ids());
            storedScores = scores.scoresOf(observer);
            for (int hops : reached.hops()) if (hops <= Constants.MAX_HOPS) withinMaxHops++;
        }
        int[] designators = reached.ids();
        System.out.println("TIMING reachable-users fetch (graph=" + graph.type() + ") took "
                + (System.currentTimeMillis() - reachStartTime) / 1000.0
                + " seconds (" + designators.length + " reachable users, "
                + withinMaxHops + " within " + Constants.MAX_HOPS + " hops)");

        long designationStartTime = System.currentTimeMillis();
        int parallelism = graph.parallelism();
        // The Observer's own are read even when the follow walk returned nothing (no follows yet):
        // a zap signer is known only from the graph.
        int[] designationsToRead = designators;
        if (reached.size() == 0) designationsToRead = new int[] {observer};
        Map<Integer, int[]> designations = fetchDesignations(designationsToRead, parallelism);
        Set<Integer> designatedUsers = designatedUsersOf(observer, designated);
        designatedUsers.addAll(designatedUsersOf(observer, boxed(designations.get(observer))));

        TreeSet<Integer> beyondTheWalk = new TreeSet<>(designatedUsers);
        for (int designator : designators) {
            int[] keys = designations.get(designator);
            if (keys != null) for (int key : keys) beyondTheWalk.add(key);
        }
        int[] relevantUsers = merged(reached.ids(), beyondTheWalk);
        System.out.println("TIMING designations fetch took "
                + (System.currentTimeMillis() - designationStartTime) / 1000.0
                + " seconds (" + designations.size() + " designators, "
                + relevantUsers.length + " relevant users)");

        long initStartTime = System.currentTimeMillis();
        int n = relevantUsers.length;
        // Aligned with the run's rows: hops, and the Influence the last run stored (0 for none).
        double[] hopsByRow = new double[n];
        double[] storedInfluence = new double[n];
        List<Integer> unreached = new ArrayList<>();
        for (int row = 0; row < n; row++) {
            int id = relevantUsers[row];
            int at = reached.indexOf(id);
            if (at < 0) {
                hopsByRow[row] = Constants.UNREACHABLE_HOPS;
                unreached.add(id);
                continue;
            }
            int hops = reached.hops()[at];
            hopsByRow[row] = hops <= Constants.MAX_HOPS ? hops : Constants.UNREACHABLE_HOPS;
            StoredScore score = storedScores.get(id);
            if (score != null && score.influence() != null) storedInfluence[row] = score.influence();
        }
        // Keys reached only by designation: what is stored for them, and their status, looked up.
        Map<Integer, String> penalisedUnreached = new HashMap<>();
        int unreachedKnown = 0;
        for (int from = 0; from < unreached.size(); from += BATCH_SIZE) {
            List<Integer> batch = unreached.subList(from, Math.min(from + BATCH_SIZE, unreached.size()));
            Map<Integer, StoredScore> stored = scores.scoresFor(observer, batch);
            Map<Integer, String> statuses = this.graph.penalisedNip05Of(batch.stream().mapToInt(Integer::intValue).toArray());
            penalisedUnreached.putAll(statuses);
            for (Integer id : batch) {
                StoredScore score = stored.get(id);
                if (score != null || statuses.containsKey(id)) unreachedKnown++;
                if (score != null && score.influence() != null) {
                    storedInfluence[Arrays.binarySearch(relevantUsers, id)] = score.influence();
                }
            }
        }
        ScoreGraph graph = new ScoreGraph(observer, relevantUsers, hopsByRow);
        for (int id : designatedUsers) graph.pin(graph.row(id));
        int penalties = applyNip05Penalties(graph, penalised, penalisedUnreached);
        int compromisedCount = applyCompromised(graph, compromised);
        System.out.println("TIMING scorecard init took "
                + (System.currentTimeMillis() - initStartTime) / 1000.0 + " seconds ("
                + unreached.size() + " unreached, "
                + unreachedKnown + " of them stored, "
                + penalties + " NIP-05 penalties, " + compromisedCount + " compromised)");

        ScoreGraph.EdgeList ratings = new ScoreGraph.EdgeList();

        long gatherStartTime = System.currentTimeMillis();
        long fetchMillis = 0;
        long waitMillis = 0;
        long edgeCount = 0;
        // Each ratee is in one batch, so batches are taken as they finish; one queued per thread keeps threads busy.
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
                TimedFetch timed = await(() -> done.take().get());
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
        int rounds;
        if (sweep.synchronous) {
            double[] ceilings = ceiling == null ? null : ceiling.of(graph, ratingsByUser, sweep.pool);
            rounds = graph.iterateSynchronous(ratingsByUser, params, sweep.pool, ceilings);
        }
        else rounds = graph.iterate(ratingsByUser, params);
        long algoEndTime = System.currentTimeMillis();
        System.out.println("Algorithm took " + (algoEndTime - algoStartTime) / 1000.0 + " seconds"
                + (sweep.synchronous ? " (synchronous, " + sweep.threads() + " threads)" : ""));

        // Before anything reads Influence: counts, verified, the publish diff and the write set.
        int held = graph.holdInfluence(storedInfluence, Constants.INFLUENCE_DEAD_ZONE, Constants.PERSIST_FLOOR);
        System.out.println("TIMING influence dead zone: held " + held + " of " + n);

        System.out.println("Getting trusted followers for each user...");
        long trustedStartTime = System.currentTimeMillis();
        graph.countTrustedRaters(ratingsByUser, params);

        System.out.println("TIMING trusted follower/reporter counts took "
                + (System.currentTimeMillis() - trustedStartTime) / 1000.0 + " seconds");

        Scorecards scorecards = graph.toScores(params.verifiedFollowersInfluenceCutoff());

        // Graph users only: designated keys are added regardless of the graph, so an
        // Observer with no follows but a kind-10040 is still "not connected".
        boolean success = reached.size() > 1;
        GrapeRankError error = success
                ? null
                : new GrapeRankError(ErrorCode.NO_ELIGIBLE_USERS, "Observer is not connected to any other users in the graph");

        return new ScoredRun(scorecards, rounds, success, error);
    }

    /** {@link #score} and what the pipeline works out after it ({@link PostRun}), for a caller
     * that runs GrapeRank on its own. */
    public GrapeRankResult graperankAllSteps(int observer, GrapeRankParams params,
                                               Collection<Integer> designated, Collection<Integer> compromised) {
        long startTime = System.currentTimeMillis();
        RememberedScores remembered = new RememberedScores(scores);
        ScoredRun scored = new GrapeRankAlgorithm(graph, remembered, sweep, ceiling).score(observer, params, designated, compromised);
        return PostRun.complete(scored, remembered::held, startTime, remembered.storedIds(), graph.asOfMillis());
    }
}
