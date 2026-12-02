package com.nosfabrica.graperank.db;

/** A batch's incoming follows, mutes and reports. */
public record IncomingRelationships(Edges follows, Edges mutes, Edges reports) {
}
