package com.nosfabrica.graperank.stream;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class GraphChoiceTest {

    @Test
    void withoutARequestTheSnapshotWhenThereIsOne() {
        assertEquals("snapshot", GraphChoice.resolve(null, true));
        assertEquals("neo4j", GraphChoice.resolve(null, false));
    }

    @Test
    void aRequestedGraphIsTaken() {
        assertEquals("neo4j", GraphChoice.resolve("neo4j", true));
        assertEquals("snapshot", GraphChoice.resolve("snapshot", true));
    }

    @Test
    void aRequestedSnapshotThatIsNotThereFailsTheRun() {
        assertThrows(IllegalArgumentException.class, () -> GraphChoice.resolve("snapshot", false));
    }

    @Test
    void anUnknownGraphFailsTheRun() {
        assertThrows(IllegalArgumentException.class, () -> GraphChoice.resolve("redis", true));
        assertThrows(IllegalArgumentException.class, () -> GraphChoice.resolve("", false));
    }
}
