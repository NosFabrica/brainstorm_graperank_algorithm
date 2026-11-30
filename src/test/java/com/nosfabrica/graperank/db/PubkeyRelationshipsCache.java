package com.nosfabrica.graperank.db;

import java.util.List;
import java.util.Map;
import java.util.Set;

/** A test fixture's relationships, named by pubkey; `PubkeyRun` turns it into {@link IRelationshipsCache}. */
public interface PubkeyRelationshipsCache {
    List<RelationshipInfo> getIncomingFollowsBulk(List<String> pubkeys);

    List<RelationshipInfo> getIncomingMutesBulk(List<String> pubkeys);

    List<RelationshipInfo> getIncomingReportsBulk(List<String> pubkeys);

    default int maxConcurrentFetches() {
        return 4;
    }

    default PubkeyIncoming getIncomingBulk(List<String> pubkeys) {
        return new PubkeyIncoming(getIncomingFollowsBulk(pubkeys), getIncomingMutesBulk(pubkeys), getIncomingReportsBulk(pubkeys));
    }

    default Map<String, Set<String>> getDesignationsBulk(List<String> designators) {
        return Map.of();
    }
}
