package com.nosfabrica.graperank.db;

import java.util.Collection;
import java.util.Map;

/** A test fixture's reach, named by pubkey; `PubkeyRun` turns it into {@link IGraphDB}. */
public interface PubkeyGraphDB {
    Map<String, ReachableUser> getReachableUsers(String observer);

    default Map<String, ReachableUser> getUnreachedUsers(String observer, Collection<String> pubkeys) {
        return Map.of();
    }
}
