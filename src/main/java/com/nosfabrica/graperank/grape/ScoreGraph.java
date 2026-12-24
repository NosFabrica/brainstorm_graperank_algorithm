package com.nosfabrica.graperank.grape;

import com.nosfabrica.graperank.algorithm.Scorecards;

import java.util.Arrays;
import java.util.concurrent.ForkJoinPool;
import java.util.function.IntToLongFunction;
import java.util.stream.IntStream;

/** One GrapeRank run as primitive columns. Row `i` is the user `userIds[i]`, ascending by User
 * id; edges are CSR, grouped by ratee. The sweep updates in place, so the row order is part of
 * the result. */
final class ScoreGraph {

    final int observer;
    final int[] userIds;
    /** Row of each User id up to the largest in the run, -1 for ids not in it. */
    private final int[] rowOf;

    final double[] hops;
    final double[] averageScore;
    final double[] input;
    final double[] confidence;
    final double[] influence;
    final boolean[] pinned;
    /** Multiplies each computed Influence: the NIP-05 penalty or a compromised key's 0, 1.0 for
     * nearly everyone. */
    final double[] factor;

    int[] trustedFollowers;
    int[] trustedReporters;
    int[] trustedMuters;

    /** [users]: the run's User ids, ascending, without repeats. [hopsByRow]: each one's follow
     * distance, kept as it is; the Observer's own is 0 whatever it says. */
    ScoreGraph(int observer, int[] users, double[] hopsByRow) {
        this.observer = observer;
        userIds = users;
        int n = users.length;
        rowOf = new int[n == 0 ? 0 : users[n - 1] + 1];
        Arrays.fill(rowOf, -1);
        for (int i = 0; i < n; i++) rowOf[users[i]] = i;

        hops = hopsByRow;
        averageScore = new double[n];
        input = new double[n];
        confidence = new double[n];
        influence = new double[n];
        pinned = new boolean[n];
        factor = new double[n];
        Arrays.fill(factor, 1.0);
        for (int i = 0; i < n; i++) {
            if (users[i] == observer) {
                averageScore[i] = 1.0;
                input[i] = Double.POSITIVE_INFINITY;
                confidence[i] = 1.0;
                influence[i] = 1.0;
                pinned[i] = true;
                hops[i] = 0;
            }
        }
    }

    /** The row of a User id, -1 if the run does not score it. */
    int row(int userId) {
        return userId >= 0 && userId < rowOf.length ? rowOf[userId] : -1;
    }

    int size() {
        return userIds.length;
    }

    /** Seed a designated key at the fixed designated Influence; it is never recomputed. */
    void pin(int id) {
        averageScore[id] = Constants.DESIGNATED_KEY_INFLUENCE;
        input[id] = Double.POSITIVE_INFINITY;
        confidence[id] = 1.0;
        influence[id] = Constants.DESIGNATED_KEY_INFLUENCE;
        pinned[id] = true;
    }

    /** Scale a user's computed Influence every round. Pinned users — the Observer and the keys the
     * Observer designated — are the Observer's own choice and are never scaled. */
    void penalize(int id, double f) {
        if (!pinned[id]) factor[id] = f;
    }

    /** A compromised key (brainstorm_server `compromised_pubkey`): Influence 0 from the first
     * sweep and every round after, so nothing it rates — follows, mutes, reports, designations —
     * carries any weight. Unlike {@link #penalize}, it overrides a designation pin: whoever holds
     * the key now is not who the Observer designated. */
    void compromise(int id) {
        pinned[id] = false;
        averageScore[id] = 0.0;
        input[id] = 0.0;
        confidence[id] = 0.0;
        influence[id] = 0.0;
        factor[id] = 0.0;
    }

    /** Sweep until no Influence moves by more than the loop-break threshold. Returns rounds. */
    int iterate(Csr ratings, GrapeRankParams params) {
        final int[] off = ratings.off;
        final int[] src = ratings.src;
        final byte[] kind = ratings.kind;
        final double[] ratingConfidence = {
                params.followConfidence(), params.followConfidenceOfObserver(),
                params.muteConfidence(), params.reportConfidence(), params.followConfidence()};
        final double[] rating = {
                params.followRating(), params.followRating(), params.muteRating(), params.reportRating(),
                Constants.DESIGNATION_RATING};
        final double attenuation = params.attenuationFactor();
        final double rigor = params.rigor();
        int rounds = 0;

        while (true) {
            boolean shouldBreak = true;
            for (int i = 0; i < userIds.length; i++) {
                if (pinned[i]) continue;

                double sumOfWeights = 0;
                double sumOfWxr = 0;
                for (int e = off[i], end = off[i + 1]; e < end; e++) {
                    double weight = ratingConfidence[kind[e]] * influence[src[e]] * attenuation;
                    sumOfWeights += weight;
                    sumOfWxr += weight * rating[kind[e]];
                }

                double avgScore = (sumOfWeights != 0) ? sumOfWxr / sumOfWeights : 0;
                averageScore[i] = avgScore;
                input[i] = sumOfWeights;
                confidence[i] = GrapeRankAlgorithm.convertInputToConfidence(sumOfWeights, rigor);

                // Inside the sweep, so a penalised user's ratings carry the reduced weight too.
                double computedInfluence = Math.max(avgScore * confidence[i], 0) * factor[i];
                if (Math.abs(computedInfluence - influence[i])
                        > Constants.THRESHOLD_OF_LOOP_BREAK_GIVEN_MINIMUM_DELTA_INFLUENCE) {
                    shouldBreak = false;
                }
                influence[i] = computedInfluence;
            }

            rounds++;
            System.out.println("NUMBER OF ROUNDS: " + rounds);
            if (shouldBreak) return rounds;
        }
    }

    private static final int ROWS_PER_TASK = 2048;

    /** A group growing slower than this a round settles near 0.02, the default verified line. */
    static final double SETTLED_SHARE = 0.01;
    /** Most rounds a run with a ceiling goes on after no Influence moves by more than the
     * loop-break delta: mutes can make a tiny one swing to and from 0 for good. */
    static final int MAX_SLOW_ROUNDS = 200;
    /** In a range's count: a row past the loop-break delta, above the rows past the share alone. */
    private static final long PAST_DELTA = 1L << 32;

    /** {@link #iterate} with every user's Influence worked out from the round before, so the row
     * order is not part of the result. A round is split into row ranges on [pool], or run on the
     * calling thread when it is null: each user's sum is taken in the same order either way, so
     * the scores are the same on any number of threads. [ceiling]: the most Influence each row may
     * be given before its `factor`, null for no ceiling; pinned rows are not held to it.
     *
     * A run with a ceiling also goes on while any Influence still moves by more than
     * {@link #SETTLED_SHARE} of itself: a group that lifts itself grows by a share each round, and
     * while small it moves by less than the loop-break delta. Without that, whether it takes off
     * depends on how long unrelated accounts keep the run going. Returns rounds. */
    int iterateSynchronous(Csr ratings, GrapeRankParams params, ForkJoinPool pool, double[] ceiling) {
        final int[] off = ratings.off;
        final int[] src = ratings.src;
        final byte[] kind = ratings.kind;
        final double[] ratingConfidence = {
                params.followConfidence(), params.followConfidenceOfObserver(),
                params.muteConfidence(), params.reportConfidence(), params.followConfidence()};
        final double[] rating = {
                params.followRating(), params.followRating(), params.muteRating(), params.reportRating(),
                Constants.DESIGNATION_RATING};
        final double attenuation = params.attenuationFactor();
        final double rigor = params.rigor();
        final int n = userIds.length;
        final int tasks = (n + ROWS_PER_TASK - 1) / ROWS_PER_TASK;
        // Pinned rows are never written, so they keep their value in both.
        final double[] next = Arrays.copyOf(influence, n);
        int rounds = 0;
        int slowRounds = 0;

        while (true) {
            // Counted, not any-match: every range must be computed.
            IntToLongFunction range = task -> {
                long moved = 0;
                for (int i = task * ROWS_PER_TASK, last = Math.min(n, i + ROWS_PER_TASK); i < last; i++) {
                    if (pinned[i]) continue;

                    double sumOfWeights = 0;
                    double sumOfWxr = 0;
                    for (int e = off[i], end = off[i + 1]; e < end; e++) {
                        double weight = ratingConfidence[kind[e]] * influence[src[e]] * attenuation;
                        sumOfWeights += weight;
                        sumOfWxr += weight * rating[kind[e]];
                    }

                    double avgScore = (sumOfWeights != 0) ? sumOfWxr / sumOfWeights : 0;
                    averageScore[i] = avgScore;
                    input[i] = sumOfWeights;
                    confidence[i] = GrapeRankAlgorithm.convertInputToConfidence(sumOfWeights, rigor);

                    double earned = Math.max(avgScore * confidence[i], 0);
                    if (ceiling != null) earned = Math.min(earned, ceiling[i]);
                    double computedInfluence = earned * factor[i];
                    double delta = Math.abs(computedInfluence - influence[i]);
                    if (delta > Constants.THRESHOLD_OF_LOOP_BREAK_GIVEN_MINIMUM_DELTA_INFLUENCE) {
                        moved += PAST_DELTA;
                    } else if (ceiling != null && delta > SETTLED_SHARE * computedInfluence) {
                        moved++;
                    }
                    next[i] = computedInfluence;
                }
                return moved;
            };
            long moved = pool == null
                    ? IntStream.range(0, tasks).mapToLong(range).sum()
                    : pool.submit(() -> IntStream.range(0, tasks).parallel().mapToLong(range).sum()).join();
            System.arraycopy(next, 0, influence, 0, n);

            rounds++;
            System.out.println("NUMBER OF ROUNDS: " + rounds);
            if (moved == 0) return rounds;
            if (moved < PAST_DELTA && ++slowRounds >= MAX_SLOW_ROUNDS) {
                System.out.println("Stopped with " + moved + " tiny Influences still moving");
                return rounds;
            }
        }
    }

    /** Back to before the first round: everyone not pinned at Influence 0. */
    void restart() {
        for (int i = 0; i < userIds.length; i++) if (!pinned[i]) influence[i] = 0.0;
    }

    /** The share of its trust each row may pass on given how it is rated, from a finished run: 1
     * for a row nobody with Influence mutes or reports, else its average rating against that of an
     * account that is only followed, down to 0. Pinned rows are the Observer's choice: 1. Null
     * when every row's is 1. */
    double[] standing(Csr ratings, GrapeRankParams params) {
        double[] standing = null;
        double followed = params.followRating() > 0 ? params.followRating() : 1.0;
        for (int i = 0; i < userIds.length; i++) {
            if (pinned[i]) continue;
            boolean disputed = false;
            for (int e = ratings.off[i], end = ratings.off[i + 1]; e < end && !disputed; e++) {
                byte k = ratings.kind[e];
                disputed = (k == MUTE || k == REPORT) && influence[ratings.src[e]] > 0;
            }
            if (!disputed) continue;
            double share = Math.min(1.0, Math.max(averageScore[i] / followed, 0.0));
            if (share == 1.0) continue;
            if (standing == null) {
                standing = new double[userIds.length];
                Arrays.fill(standing, 1.0);
            }
            standing[i] = share;
        }
        return standing;
    }

    /** Dead zone: an Influence that moved less than `width` from its stored value takes the
     * stored value, so every cutoff, rounding and diff after this reads the same number as
     * last run. [stored] is aligned with the rows; no stored value is 0, so a score is stored once it reaches `width`; at
     * or below `floor` nothing is held, so it is cleared. Pinned users keep their fixed value.
     * Returns how many were held. */
    int holdInfluence(double[] stored, double width, double floor) {
        int held = 0;
        for (int i = 0; i < userIds.length; i++) {
            if (pinned[i] || influence[i] <= floor) continue;
            double prev = stored[i];
            if (prev != influence[i] && Math.abs(influence[i] - prev) < width) {
                influence[i] = prev;
                held++;
            }
        }
        return held;
    }

    /** Per ratee, how many followers / muters / reporters clear their preset cutoff — held
     * Influence ({@link #holdInfluence}), strict `>`. The Observer's own follows count as follows;
     * designations count as none of them. */
    void countTrustedRaters(Csr ratings, GrapeRankParams params) {
        double[] cutoff = {
                params.verifiedFollowersInfluenceCutoff(), params.verifiedFollowersInfluenceCutoff(),
                params.verifiedMutersInfluenceCutoff(), params.verifiedReportersInfluenceCutoff(),
                Double.POSITIVE_INFINITY};
        int n = userIds.length;
        trustedFollowers = new int[n];
        trustedMuters = new int[n];
        trustedReporters = new int[n];
        for (int i = 0; i < n; i++) {
            int followers = 0, muters = 0, reporters = 0;
            for (int e = ratings.off[i]; e < ratings.off[i + 1]; e++) {
                byte k = ratings.kind[e];
                if (influence[ratings.src[e]] > cutoff[k]) {
                    switch (k) {
                        case FOLLOW, OBSERVER_FOLLOW -> followers++;
                        case MUTE -> muters++;
                        case REPORT -> reporters++;
                        default -> { }
                    }
                }
            }
            trustedFollowers[i] = followers;
            trustedMuters[i] = muters;
            trustedReporters[i] = reporters;
        }
    }

    /** The run's Scorecards, rows ascending by User id. Influence and GrapeRank's working values
     * are this graph's own arrays, not copies. */
    Scorecards toScores(double verifiedCutoff) {
        int n = userIds.length;
        int[] wholeHops = new int[n];
        boolean[] verified = new boolean[n];
        for (int i = 0; i < n; i++) {
            wholeHops[i] = (int) hops[i];
            verified[i] = influence[i] > verifiedCutoff;
        }
        return new Scorecards(userIds, influence, wholeHops)
                .withExtra(Scorecards.TRUSTED_FOLLOWERS, trustedFollowers)
                .withExtra(Scorecards.TRUSTED_REPORTERS, trustedReporters)
                .withExtra(Scorecards.TRUSTED_MUTERS, trustedMuters)
                .withDetail(averageScore, input, confidence, verified);
    }

    /** Edge kinds: index into the per-run confidence / rating / cutoff tables. */
    static final byte FOLLOW = 0;
    static final byte OBSERVER_FOLLOW = 1;
    static final byte MUTE = 2;
    static final byte REPORT = 3;
    static final byte DESIGNATE = 4;

    /** Compressed sparse rows: row `i`'s edges are `src[off[i] .. off[i + 1])`, with each edge's kind
     * at the same position. */
    static final class Csr {
        final int[] off;
        final int[] src;
        final byte[] kind;

        private Csr(int[] off, int[] src, byte[] kind) {
            this.off = off;
            this.src = src;
            this.kind = kind;
        }
    }

    /** Edges appended in arrival order; {@link #toCsr} groups them by row, keeping that order,
     * and releases the buffers. */
    static final class EdgeList {
        private int[] rows = new int[1024];
        private int[] cols = new int[1024];
        private byte[] kinds = new byte[1024];
        private int size;

        private static final int MAX_CAPACITY = Integer.MAX_VALUE - 8;

        void add(int row, int col, byte kind) {
            if (size == rows.length) grow();
            rows[size] = row;
            cols[size] = col;
            kinds[size++] = kind;
        }

        int size() {
            return size;
        }

        private void grow() {
            int capacity = (int) Math.min(2L * rows.length, MAX_CAPACITY);
            if (capacity == size) throw new IllegalStateException("more than " + MAX_CAPACITY + " edges");
            rows = Arrays.copyOf(rows, capacity);
            cols = Arrays.copyOf(cols, capacity);
            kinds = Arrays.copyOf(kinds, capacity);
        }

        /** Stable counting sort by row. */
        Csr toCsr(int rowCount) {
            int[] off = new int[rowCount + 1];
            for (int e = 0; e < size; e++) off[rows[e] + 1]++;
            for (int i = 0; i < rowCount; i++) off[i + 1] += off[i];

            int[] cursor = Arrays.copyOf(off, rowCount);
            int[] src = new int[size];
            byte[] kind = new byte[size];
            for (int e = 0; e < size; e++) {
                int p = cursor[rows[e]]++;
                src[p] = cols[e];
                kind[p] = kinds[e];
            }
            rows = cols = null;
            kinds = null;
            return new Csr(off, src, kind);
        }
    }
}
