package com.nosfabrica.graperank.snapshot;

/** One adjacency list per User id. The order is the file's section order. */
public enum Section {
    /** Whom the user follows. */
    FOLLOWS,
    /** Who follows the user. */
    FOLLOWERS,
    /** Who mutes the user. */
    MUTERS,
    /** Who reports the user. */
    REPORTERS,
    /** Whom the user names in their kind 10040 (`DESIGNATES`). */
    DESIGNATED,
    /** The signer of the user's zap receipts (`ZAPS_VIA`). */
    ZAP_SIGNERS
}
