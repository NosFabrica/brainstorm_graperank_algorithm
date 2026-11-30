package com.nosfabrica.graperank.db;

/** Users the follow walk reached, by User id, and their follow distance; the Observer is not
 * among them. `withoutId` counts reached nodes left out because they have no User id. */
public record Walk(int[] ids, int[] hops, int withoutId) {
}
