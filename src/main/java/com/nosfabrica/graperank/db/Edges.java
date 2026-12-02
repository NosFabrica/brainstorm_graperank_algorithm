package com.nosfabrica.graperank.db;

import java.util.Arrays;

/** (ratee, rater) pairs of one kind, by User id, in the order added. No object per edge. */
public final class Edges {

    private int[] ratees = new int[256];
    private int[] raters = new int[256];
    private int size;

    public void add(int ratee, int rater) {
        if (size == ratees.length) {
            ratees = Arrays.copyOf(ratees, size * 2);
            raters = Arrays.copyOf(raters, size * 2);
        }
        ratees[size] = ratee;
        raters[size++] = rater;
    }

    /** Adds every rater of one ratee, ascending. Sorts [sortedInPlace]. */
    public void addAll(int ratee, int[] sortedInPlace) {
        Arrays.sort(sortedInPlace);
        for (int rater : sortedInPlace) add(ratee, rater);
    }

    public int size() {
        return size;
    }

    public int ratee(int index) {
        return ratees[index];
    }

    public int rater(int index) {
        return raters[index];
    }
}
