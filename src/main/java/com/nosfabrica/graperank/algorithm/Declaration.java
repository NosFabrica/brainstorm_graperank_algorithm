package com.nosfabrica.graperank.algorithm;

import com.nosfabrica.graperank.db.Input;

import java.util.List;
import java.util.Set;

/**
 * What an algorithm says it does with what every run is handed, and what it gives back beyond
 * Influence and hops. The contract tests hold it to this.
 *
 * `honoursCompromisedKeys`: a key the server marks compromised is held at Influence 0 and nothing
 * it rates counts. `honoursDesignations`: the Observer's designated keys are scored whether or not
 * the walk reaches them. An algorithm that does not honour one is not handed those keys.
 * `inputs`: what it reads; a run gives it nothing else.
 * `extras`: the counts on each of its Scorecards, by name. A run that lacks one fails, and the
 * result messages carry these and no others. brainstorm_server declares the same names
 * (`algorithm_descriptors.py`).
 * `flaggedReporters`: how many trusted reporters flag a user at or below the verified line when a
 * run's tiers are counted; null flags nobody. The server declares the same rule.
 */
public record Declaration(boolean honoursCompromisedKeys, boolean honoursDesignations, Set<Input> inputs,
                          List<String> extras, Integer flaggedReporters) {
}
