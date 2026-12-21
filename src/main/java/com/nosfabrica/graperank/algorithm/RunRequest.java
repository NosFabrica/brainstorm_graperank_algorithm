package com.nosfabrica.graperank.algorithm;

import java.util.List;

/** What a run was asked for, by User id: the Observer, the keys they designated and the keys the
 * server marks compromised. */
public record RunRequest(int observer, List<Integer> designated, List<Integer> compromised) {

    /** The request as an algorithm with [declaration] is handed it. */
    RunRequest keeping(Declaration declaration) {
        return new RunRequest(observer,
                declaration.honoursDesignations() ? designated : List.of(),
                declaration.honoursCompromisedKeys() ? compromised : List.of());
    }
}
