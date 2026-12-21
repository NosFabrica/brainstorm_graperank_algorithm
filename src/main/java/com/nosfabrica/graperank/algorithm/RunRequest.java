package com.nosfabrica.graperank.algorithm;

import java.util.List;

/** What a run was asked for, by User id: the Observer, the keys they designated and the keys the
 * server marks compromised. */
public record RunRequest(int observer, List<Integer> designated, List<Integer> compromised) {
}
