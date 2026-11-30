package com.nosfabrica.graperank.snapshot;

import com.nosfabrica.graperank.grape.Constants;

import java.util.Arrays;
import java.util.List;

/**
 * The graph on the heap as the loader builds it and the writer writes it: per {@link Section},
 * `n+1` offsets and the members, indexed by User id; and a penalised NIP-05 code per id
 * (0 none, else 1 + its index in {@link #NIP05_STATUSES}).
 */
public record GraphArrays(int userCount, int[][] offsets, int[][] members, byte[] nip05) {

    public static final List<String> NIP05_STATUSES = Constants.PENALISED_NIP05_STATUSES.stream().sorted().toList();

    public GraphArrays {
        int sections = Section.values().length;
        if (offsets.length != sections || members.length != sections) {
            throw new IllegalArgumentException("expected " + sections + " sections");
        }
        for (int s = 0; s < sections; s++) {
            if (offsets[s].length != userCount + 1 || offsets[s][userCount] != members[s].length) {
                throw new IllegalArgumentException("section " + Section.values()[s] + " does not match " + userCount + " users");
            }
        }
        if (nip05.length != userCount) throw new IllegalArgumentException("nip05 does not match " + userCount + " users");
    }

    public static byte nip05Code(String status) {
        int index = status == null ? -1 : NIP05_STATUSES.indexOf(status);
        return (byte) (index + 1);
    }

    /** The reverse lists: if `b` is among `a`'s members, `a` is among `b`'s. Sorted by construction. */
    public static int[][] invert(int userCount, int[] offsets, int[] members) {
        int[] reversedOffsets = new int[userCount + 1];
        for (int member : members) reversedOffsets[member + 1]++;
        for (int id = 0; id < userCount; id++) reversedOffsets[id + 1] += reversedOffsets[id];
        int[] cursor = Arrays.copyOf(reversedOffsets, userCount);
        int[] reversed = new int[members.length];
        for (int id = 0; id < userCount; id++) {
            for (int i = offsets[id]; i < offsets[id + 1]; i++) reversed[cursor[members[i]]++] = id;
        }
        return new int[][]{reversedOffsets, reversed};
    }
}
