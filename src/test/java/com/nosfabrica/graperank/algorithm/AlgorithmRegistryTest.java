package com.nosfabrica.graperank.algorithm;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AlgorithmRegistryTest {

    private final AlgorithmRegistry registry = AlgorithmRegistry.standard();

    @Test
    void aRunThatNamesNoAlgorithmGetsGraperank() {
        assertEquals("graperank", registry.resolve(null).name());
    }

    @Test
    void anAlgorithmIsFoundByItsName() {
        assertEquals("graperank", registry.resolve("graperank").name());
    }

    @Test
    void anUnknownNameIsRefusedAndNamed() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> registry.resolve("pagerank"));
        assertTrue(e.getMessage().contains("pagerank"), e.getMessage());
    }

    @Test
    void graperankStartsAtRevisionOne() {
        assertEquals(1, registry.resolve("graperank").revision());
    }
}
