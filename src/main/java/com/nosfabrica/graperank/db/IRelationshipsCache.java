package com.nosfabrica.graperank.db;

import java.util.Map;

/** Who rates whom, by User id. Raters may be users the run does not score; the run drops them. */
public interface IRelationshipsCache {

    /** Who follows, mutes and reports each of [ratees]: each ratee's raters together, ascending.
     * Called from up to {@link #maxConcurrentFetches()} threads at once. */
    IncomingRelationships getIncomingBulk(int[] ratees);

    /** How many batches the gather may fetch at once. */
    default int maxConcurrentFetches() {
        return 4;
    }

    /** The ids each of [designators] chose, ascending: those named in their kind-10040 and the
     * signer of their zap receipts. A designator with none is absent. Called from up to
     * {@link #maxConcurrentFetches()} threads at once. */
    default Map<Integer, int[]> getDesignationsBulk(int[] designators) {
        return Map.of();
    }
}
