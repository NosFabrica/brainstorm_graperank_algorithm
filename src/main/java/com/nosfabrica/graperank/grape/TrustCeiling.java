package com.nosfabrica.graperank.grape;

import java.util.Arrays;
import java.util.concurrent.ForkJoinPool;
import java.util.function.IntToDoubleFunction;
import java.util.stream.IntStream;

/** The most Influence each user may be given: the trust that reaches them from the Observer along
 * follows and designations, in units of [unit].
 *
 * The Observer holds 1.0 of trust. Every account passes on [passedOn] of what reaches it, divided
 * equally among everyone it follows or designates, so accounts that follow each other share what
 * enters from outside and cannot add to it. A follow of oneself carries nothing. Mutes and reports
 * carry no trust, but an account that is muted or reported passes on less ({@link #score}).
 *
 * [passedOn]: the share of its trust an account hands on, in (0, 1). [unit]: the trust that allows
 * an Influence of 1.0. */
public record TrustCeiling(double passedOn, double unit) {

    /** Both are part of the algorithm, not preset parameters: a new value is a new revision. */
    public static final double DEFAULT_PASSED_ON = 0.85;
    public static final double DEFAULT_UNIT = 1e-7;

    /** The pass ends when all trust together moved by less than this in a round. */
    static final double SETTLED = 1e-9;
    /** Never met: what still moves shrinks by at least [passedOn] a round. */
    static final int MAX_ROUNDS = 500;

    private static final int ROWS_PER_TASK = 2048;

    public TrustCeiling {
        if (!(passedOn > 0 && passedOn < 1)) {
            throw new IllegalArgumentException("passedOn must be between 0 and 1, got " + passedOn);
        }
        if (!(unit > 0 && unit < Double.POSITIVE_INFINITY)) {
            throw new IllegalArgumentException("unit must be above 0, got " + unit);
        }
    }

    /** Scores [graph] under the ceiling, twice when anyone is muted or reported: how much of its
     * trust such an account passes on is its {@link ScoreGraph#standing}, known only once it is
     * scored. The second time starts over, since a ring that was let in would otherwise hold
     * itself up. Returns the rounds of both. */
    int score(ScoreGraph graph, ScoreGraph.Csr ratings, GrapeRankParams params, ForkJoinPool pool) {
        double[] ceilings = of(graph, ratings, pool);
        int rounds = graph.iterateSynchronous(ratings, params, pool, ceilings);
        double[] standing = graph.standing(ratings, params);
        if (standing == null) return rounds;

        ceilings = of(graph, ratings, pool, standing, ceilings);
        graph.restart();
        return rounds + graph.iterateSynchronous(ratings, params, pool, ceilings);
    }

    double[] of(ScoreGraph graph, ScoreGraph.Csr ratings, ForkJoinPool pool) {
        return of(graph, ratings, pool, null, null);
    }

    /** Each row's ceiling. [standing]: the share of its trust each row passes on, null for all of
     * it. [from]: ceilings to start from, only to get there sooner, or null. A compromised key passes nothing on and an NIP-05 penalised account
     * its reduced share: both are the row's `factor`. A round is split into row ranges on [pool],
     * or run on the calling thread when it is null, with the same result to the last bit. */
    double[] of(ScoreGraph graph, ScoreGraph.Csr ratings, ForkJoinPool pool, double[] standing, double[] from) {
        long startTime = System.currentTimeMillis();
        final int n = graph.size();
        final int observer = graph.row(graph.observer);
        final int[] off = ratings.off;
        final int[] src = ratings.src;
        final byte[] kind = ratings.kind;

        // What each row hands to one account it follows, per unit of its own trust.
        final double[] share = new double[n];
        final int[] out = new int[n];
        for (int i = 0; i < n; i++) {
            for (int e = off[i], end = off[i + 1]; e < end; e++) if (src[e] != i && carriesTrust(kind[e])) out[src[e]]++;
        }
        for (int i = 0; i < n; i++) {
            if (out[i] > 0) share[i] = passedOn * graph.factor[i] * (standing == null ? 1.0 : standing[i]) / out[i];
        }

        final double[] trust = new double[n];
        final double[] next = new double[n];
        // What each row hands to each account it follows this round: one read an edge, not two.
        final double[] given = new double[n];
        if (from != null) {
            for (int i = 0; i < n; i++) trust[i] = from[i] * unit;
        } else if (observer >= 0) {
            // A run nobody was reached in may not hold the Observer: then no trust enters it.
            trust[observer] = 1.0;
        }

        final int tasks = (n + ROWS_PER_TASK - 1) / ROWS_PER_TASK;
        final double[] movedByTask = new double[tasks];
        IntToDoubleFunction range = task -> {
            double moved = 0;
            for (int i = task * ROWS_PER_TASK, last = Math.min(n, i + ROWS_PER_TASK); i < last; i++) {
                double sum = i == observer ? 1.0 : 0.0;
                for (int e = off[i], end = off[i + 1]; e < end; e++) {
                    if (src[e] != i && carriesTrust(kind[e])) sum += given[src[e]];
                }
                next[i] = sum;
                moved += Math.abs(sum - trust[i]);
            }
            return moved;
        };

        int rounds = 0;
        double moved;
        do {
            for (int i = 0; i < n; i++) given[i] = share[i] * trust[i];
            if (pool == null) {
                for (int task = 0; task < tasks; task++) movedByTask[task] = range.applyAsDouble(task);
            } else {
                pool.submit(() -> IntStream.range(0, tasks).parallel()
                        .forEach(task -> movedByTask[task] = range.applyAsDouble(task))).join();
            }
            // Added up in task order: a parallel sum would round differently from run to run, and
            // this one decides when to stop.
            moved = 0;
            for (double byTask : movedByTask) moved += byTask;
            System.arraycopy(next, 0, trust, 0, n);
            rounds++;
        } while (moved >= SETTLED && rounds < MAX_ROUNDS);

        System.out.println("TIMING trust pass took " + (System.currentTimeMillis() - startTime) / 1000.0
                + " seconds (" + rounds + " rounds" + (moved < SETTLED ? "" : ", NOT settled: still moving " + moved)
                + ", " + Arrays.stream(trust).filter(t -> t > 0).count() + " of " + n + " users reached by trust)");

        for (int i = 0; i < n; i++) trust[i] /= unit;
        return trust;
    }

    private static boolean carriesTrust(byte kind) {
        return kind == ScoreGraph.FOLLOW || kind == ScoreGraph.OBSERVER_FOLLOW || kind == ScoreGraph.DESIGNATE;
    }
}
