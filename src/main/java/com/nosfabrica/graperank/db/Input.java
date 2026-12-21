package com.nosfabrica.graperank.db;

/** Something a run can read. An algorithm declares the ones it uses; a graph says which it provides. */
public enum Input {
    /** Who the Observer reaches by follows, and how far. */
    FOLLOW_WALK("follow-walk"),
    /** Who follows, mutes and reports each user. */
    INCOMING_RELATIONSHIPS("incoming-relationships"),
    /** The keys each user designated: their kind-10040 keys and zap signer. */
    DESIGNATIONS("designations"),
    /** The penalised NIP-05 status of a user. */
    NIP05_STATUS("nip05-status"),
    /** What the Observer's last run stored. */
    STORED_SCORES("stored-scores");

    private final String label;

    Input(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }
}
