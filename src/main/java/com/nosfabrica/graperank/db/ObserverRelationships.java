package com.nosfabrica.graperank.db;

/** The Observer's own outgoing relationships by User id, each ascending and distinct.
 * `designations`: its kind-10040 keys and the signer of its zap receipts. */
public record ObserverRelationships(int[] follows, int[] mutes, int[] reports, int[] designations) {

    public static final ObserverRelationships NONE = new ObserverRelationships(new int[0], new int[0], new int[0], new int[0]);
}
