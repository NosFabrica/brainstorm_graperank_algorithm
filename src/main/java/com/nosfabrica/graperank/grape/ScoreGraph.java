package com.nosfabrica.graperank.grape;

import com.nosfabrica.graperank.algorithm.Scorecards;

import java.util.Arrays;
import java.util.concurrent.ForkJoinPool;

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
        final int[] src = ratings.raterRows();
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

    /** A group growing slower than this a round settles near 0.02, the default verified line. */
    static final double SETTLED_SHARE = 0.01;
    /** Most rounds a run goes on while no rater's Influence moves by more than the loop-break delta. */
    static final int MAX_SLOW_ROUNDS = 200;
    /** Rounds in a row in which all that moved went back to where it was two rounds before, after
     * which a run ends. */
    static final int FLIPPING_ROUNDS = 10;
    /** Most rounds in all. The slowest growth {@link #SETTLED_SHARE} lets go on takes about 900
     * from where it moves by the loop-break delta to an Influence of 1.0. */
    static final int MAX_ROUNDS = 1500;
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
     * depends on how long unrelated accounts keep the run going.
     *
     * Users who mute each other can swing between two Influences for good: all high, so all muted
     * to nothing, so nobody muted. Such a run ends after {@link #FLIPPING_ROUNDS}, and one that
     * does not settle otherwise after a limit; each user is then given the lower of their last two
     * Influences. Returns rounds. */
    int iterateSynchronous(Csr ratings, GrapeRankParams params, ForkJoinPool pool, double[] ceiling) {
        final RaterLayout layout = ratings.layout(pool);
        final int[] rows = layout.raterRows;
        final int[] others = layout.otherRows;
        Raters now = new Raters(rows.length);
        Raters next = new Raters(rows.length);
        Raters previous = new Raters(rows.length);
        for (int k = 0; k < rows.length; k++) now.set(k, influence[rows[k]], params);
        boolean othersCurrent = true;
        int rounds = 0;
        int slowRounds = 0;
        int flippingRounds = 0;

        while (true) {
            final Raters from = now;
            final Raters to = next;
            final Raters earlier = previous;
            // Counted, not any-match: every range must be computed.
            long moved = layout.countOverRaters(pool, (first, last) -> {
                long count = 0;
                for (int k = first; k < last; k++) {
                    double value = pinned[rows[k]] ? from.influence[k] : rate(rows[k], from, layout, params, ceiling);
                    count += movement(value, from.influence[k], ceiling != null);
                    to.set(k, value, params);
                }
                return count;
            });
            rounds++;
            System.out.println("NUMBER OF ROUNDS: " + rounds);

            if (moved < PAST_DELTA) slowRounds++;
            flippingRounds = moved > 0 && rounds > 1 && allThatMovedWentBack(layout, pool, earlier, from, to, ceiling != null)
                    ? flippingRounds + 1 : 0;
            if (flippingRounds >= FLIPPING_ROUNDS || slowRounds >= MAX_SLOW_ROUNDS || rounds >= MAX_ROUNDS) {
                System.out.println("Stopped after " + rounds + " rounds with Influences still moving");
                keepLower(layout, pool, earlier, from, to, params, ceiling);
                return rounds;
            }

            if (moved == 0) {
                // Nobody reads the others' Influence, so theirs is worked out only once it can end
                // the run. After rounds without them, what they held follows from the round before.
                final boolean current = othersCurrent;
                moved = layout.countOverOthers(pool, (first, last) -> {
                    long count = 0;
                    for (int k = first; k < last; k++) {
                        int i = others[k];
                        if (pinned[i]) continue;
                        double held = current ? influence[i] : rate(i, earlier, layout, params, ceiling);
                        influence[i] = rate(i, from, layout, params, ceiling);
                        count += movement(influence[i], held, ceiling != null);
                    }
                    return count;
                });
                if (moved == 0) {
                    for (int k = 0; k < rows.length; k++) influence[rows[k]] = to.influence[k];
                    return rounds;
                }
                othersCurrent = true;
            } else {
                othersCurrent = false;
            }
            next = previous;
            previous = from;
            now = to;
        }
    }

    private static boolean allThatMovedWentBack(RaterLayout layout, ForkJoinPool pool, Raters earlier, Raters from,
                                                Raters to, boolean untilSettled) {
        return 0 == layout.countOverRaters(pool, (first, last) -> {
            long count = 0;
            for (int k = first; k < last; k++) {
                if (movement(to.influence[k], from.influence[k], untilSettled) != 0
                        && movement(to.influence[k], earlier.influence[k], untilSettled) != 0) count++;
            }
            return count;
        });
    }

    /** Gives every user the lower of their Influences in the last two rounds, [from] and [to], with
     * the values it came from: [from] was worked out from [earlier], and [to] from [from]. */
    private void keepLower(RaterLayout layout, ForkJoinPool pool, Raters earlier, Raters from, Raters to,
                           GrapeRankParams params, double[] ceiling) {
        layout.countOverRaters(pool, (first, last) -> {
            for (int k = first; k < last; k++) {
                int i = layout.raterRows[k];
                influence[i] = !pinned[i] && from.influence[k] < to.influence[k]
                        ? rate(i, earlier, layout, params, ceiling) : to.influence[k];
            }
            return 0L;
        });
        layout.countOverOthers(pool, (first, last) -> {
            for (int k = first; k < last; k++) {
                int i = layout.otherRows[k];
                if (pinned[i]) continue;
                double before = rate(i, earlier, layout, params, ceiling);
                influence[i] = rate(i, from, layout, params, ceiling);
                if (before < influence[i]) influence[i] = rate(i, earlier, layout, params, ceiling);
            }
            return 0L;
        });
    }

    /** Raters' Influence in one round, by rater number, and the weight a plain follow of theirs has. */
    private static final class Raters {
        final double[] influence;
        final double[] followWeight;

        Raters(int count) {
            influence = new double[count];
            followWeight = new double[count];
        }

        void set(int k, double value, GrapeRankParams params) {
            influence[k] = value;
            followWeight[k] = params.followConfidence() * value * params.attenuationFactor();
        }
    }

    private static long movement(double value, double held, boolean untilSettled) {
        double delta = Math.abs(value - held);
        if (delta > Constants.THRESHOLD_OF_LOOP_BREAK_GIVEN_MINIMUM_DELTA_INFLUENCE) return PAST_DELTA;
        return untilSettled && delta > SETTLED_SHARE * value ? 1 : 0;
    }

    /** Row `i`'s Influence given its raters', keeping the values it came from. */
    private double rate(int i, Raters raters, RaterLayout layout, GrapeRankParams params, double[] ceiling) {
        final int[] rater = layout.rater;
        final byte[] kind = layout.kind;
        final double[] followWeight = raters.followWeight;
        double sumOfWeights = 0;
        double sumOfWxr = 0;
        int e = layout.off[i];
        final int end = layout.off[i + 1];
        // Rated 1.0, a follow adds the same to both sums.
        if (params.followRating() == 1.0) {
            for (int followsEnd = layout.followsEnd[i]; e < followsEnd; e++) sumOfWeights += followWeight[rater[e]];
            sumOfWxr = sumOfWeights;
        }
        for (; e < end; e++) {
            double weight = confidenceOf(kind[e], params) * raters.influence[rater[e]] * params.attenuationFactor();
            sumOfWeights += weight;
            sumOfWxr += weight * ratingOf(kind[e], params);
        }

        double avgScore = (sumOfWeights != 0) ? sumOfWxr / sumOfWeights : 0;
        averageScore[i] = avgScore;
        input[i] = sumOfWeights;
        confidence[i] = GrapeRankAlgorithm.convertInputToConfidence(sumOfWeights, params.rigor());

        double earned = Math.max(avgScore * confidence[i], 0);
        if (ceiling != null) earned = Math.min(earned, ceiling[i]);
        return earned * factor[i];
    }

    private static double confidenceOf(byte kind, GrapeRankParams params) {
        return switch (kind) {
            case OBSERVER_FOLLOW -> params.followConfidenceOfObserver();
            case MUTE -> params.muteConfidence();
            case REPORT -> params.reportConfidence();
            default -> params.followConfidence();
        };
    }

    private static double ratingOf(byte kind, GrapeRankParams params) {
        return switch (kind) {
            case MUTE -> params.muteRating();
            case REPORT -> params.reportRating();
            case DESIGNATE -> Constants.DESIGNATION_RATING;
            default -> params.followRating();
        };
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
                if (influence[ratings.raterRow(e)] > cutoff[k]) {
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

    /** Compressed sparse rows: row `i`'s edges are at `[off[i], off[i + 1])`. */
    static final class Csr {
        final int[] off;
        private final int[] src;
        final byte[] kind;
        private RaterLayout layout;

        private Csr(int[] off, int[] src, byte[] kind) {
            this.off = off;
            this.src = src;
            this.kind = kind;
        }

        int raterRow(int edge) {
            return layout == null ? src[edge] : layout.raterRows[src[edge]];
        }

        /** Every edge's rater as a row. Not once {@link #layout} was asked for. */
        int[] raterRows() {
            if (layout != null) throw new IllegalStateException("the edges are numbered by rater");
            return src;
        }

        /** The same edges for a synchronous sweep. It takes over their array: a second one of
         * tens of millions of edges is too much to hold. */
        RaterLayout layout(ForkJoinPool pool) {
            if (layout == null) layout = new RaterLayout(off, src, kind, pool);
            return layout;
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
