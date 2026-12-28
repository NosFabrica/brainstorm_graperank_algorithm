package com.nosfabrica.graperank.grape;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.concurrent.ForkJoinPool;

/**
 * Anderson mixing: picks the next values to try for `x = F(x)` from the last few rounds, in less
 * than half the rounds that feeding each result back in takes on a follow graph. From a round's
 * step and how the last steps differed, it takes the combination whose step is smallest.
 *
 * Every sum is taken in position order, so the values do not depend on the number of threads. If
 * steps grow, it forgets the past and feeds the result back in, which always converges here.
 */
final class FixedPointMixer {

    private static final int REMEMBERED = 5;
    /** Keeps the small system solvable when the last steps were nearly alike. */
    private static final double DAMPING = 1e-13;
    /** A step this many times the smallest so far is going the wrong way. */
    private static final double GROWN = 10.0;

    private final RaterLayout layout;
    private final ForkJoinPool pool;
    private final int size;
    private final ArrayDeque<double[]> resultChanges = new ArrayDeque<>();
    private final ArrayDeque<double[]> stepChanges = new ArrayDeque<>();
    private double[] lastResult;
    private double[] lastStep;
    private double smallest = Double.POSITIVE_INFINITY;

    FixedPointMixer(RaterLayout layout, ForkJoinPool pool, int size) {
        this.layout = layout;
        this.pool = pool;
        this.size = size;
    }

    /** What to try after [tried] gave [result], a step of [moved] in all. */
    double[] next(double[] tried, double[] result, double moved) {
        if (!(moved <= GROWN * smallest)) {
            resultChanges.clear();
            stepChanges.clear();
            lastResult = lastStep = null;
            smallest = moved;
            return result;
        }
        smallest = Math.min(smallest, moved);

        double[] step = difference(result, tried);
        if (lastStep != null) {
            resultChanges.add(difference(result, lastResult));
            stepChanges.add(difference(step, lastStep));
            if (stepChanges.size() > REMEMBERED) {
                resultChanges.remove();
                stepChanges.remove();
            }
        }
        lastResult = result;
        lastStep = step;
        if (stepChanges.isEmpty()) return result;

        double[][] changes = resultChanges.toArray(double[][]::new);
        double[] weights = weights(stepChanges.toArray(double[][]::new), step);
        double[] next = new double[size];
        layout.countOverRaters(pool, (first, last) -> {
            for (int k = first; k < last; k++) {
                double value = result[k];
                for (int c = 0; c < changes.length; c++) value -= weights[c] * changes[c][k];
                next[k] = value > 0 ? value : 0;
            }
            return 0L;
        });
        return next;
    }

    /** The least squares fit of [step] by [changes]; all 0, so no mixing, when there is none. */
    private double[] weights(double[][] changes, double[] step) {
        int m = changes.length;
        double[][] a = new double[m][m + 1];
        double trace = 0;
        for (int i = 0; i < m; i++) {
            for (int j = 0; j <= i; j++) a[i][j] = a[j][i] = dot(changes[i], changes[j]);
            a[i][m] = dot(changes[i], step);
            trace += a[i][i];
        }
        for (int i = 0; i < m; i++) a[i][i] += DAMPING * trace;
        for (int i = 0; i < m; i++) {
            for (int row = 0; row < m; row++) {
                if (row == i) continue;
                double by = a[row][i] / a[i][i];
                for (int j = i; j <= m; j++) a[row][j] -= by * a[i][j];
            }
        }
        double[] weights = new double[m];
        for (int i = 0; i < m; i++) weights[i] = a[i][m] / a[i][i];
        for (double weight : weights) if (!Double.isFinite(weight)) Arrays.fill(weights, 0);
        return weights;
    }

    private double[] difference(double[] a, double[] b) {
        double[] out = new double[size];
        layout.countOverRaters(pool, (first, last) -> {
            for (int k = first; k < last; k++) out[k] = a[k] - b[k];
            return 0L;
        });
        return out;
    }

    private double dot(double[] a, double[] b) {
        return layout.sumOverRaters(pool, (first, last) -> {
            double sum = 0;
            for (int k = first; k < last; k++) sum += a[k] * b[k];
            return sum;
        });
    }
}
