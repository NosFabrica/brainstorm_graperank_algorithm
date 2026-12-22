package com.nosfabrica.graperank.algorithm;

/** A name no registered algorithm has, or none that this worker serves. */
public final class UnknownAlgorithmException extends IllegalArgumentException {
    public UnknownAlgorithmException(String name) {
        super("Unknown algorithm: " + name);
    }
}
