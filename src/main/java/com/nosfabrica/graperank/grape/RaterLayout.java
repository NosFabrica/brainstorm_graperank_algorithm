package com.nosfabrica.graperank.grape;

import java.util.Arrays;
import java.util.concurrent.ForkJoinPool;
import java.util.function.IntConsumer;
import java.util.stream.IntStream;

/**
 * The edges of a {@link ScoreGraph.Csr}, arranged for sweeps that work every row out from the round
 * before. Most users rate nobody, so no other row reads theirs: such a row can wait until the
 * raters have settled. Raters are numbered by how many edges they have, most first, so the values
 * a sweep reads most lie together, and an edge names its rater by that number. A row's edges keep
 * their order, so each sum rounds as it did.
 */
final class RaterLayout {

    /** Edges, and rows counted as a few edges each, to a task. */
    private static final int WORK_PER_TASK = 60_000;
    private static final int WORK_PER_ROW = 16;

    final int[] off;
    /** Per edge its rater's number. */
    final int[] rater;
    final byte[] kind;
    /** Per row where its leading plain follows end. */
    final int[] followsEnd;
    /** Per rater number its row. */
    final int[] raterRows;
    /** Rows that rate nobody, ascending. */
    final int[] otherRows;
    /** Per row its rater number, or -1. */
    final int[] numberOf;
    /** Per rater number its edges, of any kind. */
    final int[] edgesOf;
    /** Whether a row is among its own raters. */
    final boolean[] ratesItself;
    private final int[] raterTasks;
    private final int[] otherTasks;

    /** Numbers the edges in place: [src] holds rows before and rater numbers after. */
    RaterLayout(int[] off, int[] src, byte[] kind, ForkJoinPool pool) {
        this.off = off;
        this.rater = src;
        this.kind = kind;
        int n = off.length - 1;

        int[] edges = edgesByRow(src, n, pool);
        int most = 0;
        int raters = 0;
        for (int count : edges) {
            most = Math.max(most, count);
            if (count > 0) raters++;
        }
        // Counting sort, most edges first, rows ascending among equals.
        int[] cursor = new int[most + 2];
        for (int count : edges) if (count > 0) cursor[most - count + 1]++;
        for (int k = 0; k <= most; k++) cursor[k + 1] += cursor[k];
        raterRows = new int[raters];
        otherRows = new int[n - raters];
        numberOf = new int[n];
        int other = 0;
        for (int i = 0; i < n; i++) {
            if (edges[i] == 0) {
                otherRows[other++] = i;
                numberOf[i] = -1;
            } else {
                numberOf[i] = cursor[most - edges[i]]++;
                raterRows[numberOf[i]] = i;
            }
        }
        edgesOf = new int[raters];
        for (int k = 0; k < raters; k++) edgesOf[k] = edges[raterRows[k]];
        raterTasks = tasks(raterRows);
        otherTasks = tasks(otherRows);

        followsEnd = new int[n];
        ratesItself = new boolean[n];
        countOverRaters(pool, (first, last) -> number(raterRows, first, last));
        countOverOthers(pool, (first, last) -> number(otherRows, first, last));
    }

    /** Each part of the edges is counted on its own thread, into its own array. */
    private static int[] edgesByRow(int[] src, int n, ForkJoinPool pool) {
        int parts = pool == null || src.length < WORK_PER_TASK ? 1 : pool.getParallelism();
        int[][] byPart = new int[parts][];
        eachTask(pool, parts, p -> {
            int[] count = new int[n];
            for (int e = (int) ((long) src.length * p / parts), end = (int) ((long) src.length * (p + 1) / parts); e < end; e++) {
                count[src[e]]++;
            }
            byPart[p] = count;
        });
        int[] edges = byPart[0];
        for (int p = 1; p < parts; p++) for (int i = 0; i < n; i++) edges[i] += byPart[p][i];
        return edges;
    }

    private long number(int[] rows, int first, int last) {
        for (int k = first; k < last; k++) {
            int i = rows[k];
            int end = off[i + 1];
            int e = off[i];
            while (e < end && kind[e] == ScoreGraph.FOLLOW) e++;
            followsEnd[i] = e;
            boolean itself = false;
            for (e = off[i]; e < end; e++) {
                itself |= rater[e] == i;
                rater[e] = numberOf[rater[e]];
            }
            ratesItself[i] = itself;
        }
        return 0;
    }

    private int[] tasks(int[] rows) {
        int[] ends = new int[rows.length + 1];
        int count = 0;
        long work = 0;
        for (int k = 0; k < rows.length; k++) {
            work += WORK_PER_ROW + off[rows[k] + 1] - off[rows[k]];
            if (work >= WORK_PER_TASK || k == rows.length - 1) {
                ends[++count] = k + 1;
                work = 0;
            }
        }
        return Arrays.copyOf(ends, count + 1);
    }

    /** Work on the positions from (inclusive) to (exclusive), giving a value to be added up. */
    interface Range<T> {
        T over(int from, int to);
    }

    /** Runs [range] over the positions of {@link #raterRows}, on [pool] or on the calling thread
     * when it is null, and adds up what it gives in position order: a parallel sum would round
     * differently from run to run. */
    double sumOverRaters(ForkJoinPool pool, Range<Double> range) {
        double[] byTask = new double[raterTasks.length - 1];
        eachTask(pool, byTask.length, t -> byTask[t] = range.over(raterTasks[t], raterTasks[t + 1]));
        double sum = 0;
        for (double value : byTask) sum += value;
        return sum;
    }

    long countOverRaters(ForkJoinPool pool, Range<Long> range) {
        return count(pool, raterTasks, range);
    }

    /** As {@link #countOverRaters}, over the positions of {@link #otherRows}. */
    long countOverOthers(ForkJoinPool pool, Range<Long> range) {
        return count(pool, otherTasks, range);
    }

    private static long count(ForkJoinPool pool, int[] tasks, Range<Long> range) {
        long[] byTask = new long[tasks.length - 1];
        eachTask(pool, byTask.length, t -> byTask[t] = range.over(tasks[t], tasks[t + 1]));
        return Arrays.stream(byTask).sum();
    }

    private static void eachTask(ForkJoinPool pool, int tasks, IntConsumer task) {
        if (pool == null) {
            for (int t = 0; t < tasks; t++) task.accept(t);
        } else {
            pool.submit(() -> IntStream.range(0, tasks).parallel().forEach(task)).join();
        }
    }
}
