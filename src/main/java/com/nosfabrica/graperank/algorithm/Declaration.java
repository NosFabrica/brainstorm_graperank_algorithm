package com.nosfabrica.graperank.algorithm;

/**
 * What an algorithm says it does with what every run is handed. The contract tests hold it to this.
 *
 * `honoursCompromisedKeys`: a key the server marks compromised is held at Influence 0 and nothing
 * it rates counts. `honoursDesignations`: the Observer's designated keys are scored whether or not
 * the walk reaches them.
 */
public record Declaration(boolean honoursCompromisedKeys, boolean honoursDesignations) {
}
