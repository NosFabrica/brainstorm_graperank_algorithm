package com.nosfabrica.graperank.grape;

import java.util.concurrent.ForkJoinPool;

/** How a round updates Influence: in place, each user reading what earlier users in the same
 * round were given, or synchronously, every user reading the round before. */
public final class Sweep {

    public static final Sweep IN_PLACE = new Sweep(false, 1);

    final boolean synchronous;
    private final int threads;
    /** Shared by every run of the algorithm that holds this sweep; null on one thread. */
    final ForkJoinPool pool;

    private Sweep(boolean synchronous, int threads) {
        this.synchronous = synchronous;
        this.threads = threads;
        this.pool = threads > 1 ? new ForkJoinPool(threads) : null;
    }

    /** A synchronous round spread over [threads] threads; the scores are the same on any number. */
    public static Sweep synchronous(int threads) {
        if (threads < 1) throw new IllegalArgumentException("threads must be at least 1, got " + threads);
        return new Sweep(true, threads);
    }

    public int threads() {
        return threads;
    }
}
