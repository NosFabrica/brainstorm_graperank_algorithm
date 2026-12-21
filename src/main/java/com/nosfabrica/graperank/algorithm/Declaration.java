package com.nosfabrica.graperank.algorithm;

import com.nosfabrica.graperank.db.Input;

import java.util.Set;

/**
 * What an algorithm says it does with what every run is handed. The contract tests hold it to this.
 *
 * `honoursCompromisedKeys`: a key the server marks compromised is held at Influence 0 and nothing
 * it rates counts. `honoursDesignations`: the Observer's designated keys are scored whether or not
 * the walk reaches them. An algorithm that does not honour one is not handed those keys.
 * `inputs`: what it reads; a run gives it nothing else.
 */
public record Declaration(boolean honoursCompromisedKeys, boolean honoursDesignations, Set<Input> inputs) {
}
