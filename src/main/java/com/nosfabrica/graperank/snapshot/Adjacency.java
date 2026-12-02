package com.nosfabrica.graperank.snapshot;

/** One section: for each User id, its members at `[start(id), end(id))`, sorted ascending. */
public final class Adjacency {

    private final IntArray offsets;
    private final IntArray members;

    Adjacency(IntArray offsets, IntArray members) {
        this.offsets = offsets;
        this.members = members;
    }

    /** An id the snapshot does not hold has no members. */
    public int start(int id) {
        return id >= 0 && id < offsets.length() - 1 ? offsets.get(id) : 0;
    }

    public int end(int id) {
        return id >= 0 && id < offsets.length() - 1 ? offsets.get(id + 1) : 0;
    }

    public int member(int index) {
        return members.get(index);
    }

    public int[] of(int id) {
        int start = start(id);
        int[] out = new int[end(id) - start];
        for (int i = 0; i < out.length; i++) out[i] = members.get(start + i);
        return out;
    }

    public int size() {
        return members.length();
    }
}
