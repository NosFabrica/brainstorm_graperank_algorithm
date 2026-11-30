package com.nosfabrica.graperank.db;

import java.util.Collection;
import java.util.Map;

/** An Observer's reach, by User id. */
public interface IGraphDB {
    /** Everyone the Observer reaches by follows, plus the Observer; empty if none. */
    Map<Integer, ReachableUser> getReachableUsers(int observer);

    /** For [ids] the follow walk does not reach (keys reached only by designation): the
     * Observer's stored scores and a penalised NIP-05 status, at hops `UNREACHABLE_HOPS`.
     * Users with neither are absent. */
    default Map<Integer, ReachableUser> getUnreachedUsers(int observer, Collection<Integer> ids) {
        return Map.of();
    }
}
