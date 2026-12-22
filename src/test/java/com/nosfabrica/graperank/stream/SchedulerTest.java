package com.nosfabrica.graperank.stream;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The lanes a worker drains, in the order it takes from them. Names match the server's `scheduler_lanes.py`. */
class SchedulerTest {

    @Test
    void graperankAloneWithLanesOffIsTodaysSingleQueue() {
        assertEquals(List.of("message_queue"), Scheduler.lanes(List.of("graperank"), 0));
    }

    @Test
    void graperankKeepsTodaysLaneNamesAndOrder() {
        assertEquals(List.of("sched:admin", "sched:house", "message_queue", "sched:2", "sched:1", "sched:0"),
                Scheduler.lanes(List.of("graperank"), 2));
    }

    @Test
    void anotherAlgorithmHasItsOwnLanesBesideEachOfGraperanks() {
        assertEquals(List.of(
                        "sched:admin", "graperank_v2:sched:admin",
                        "sched:house", "graperank_v2:sched:house",
                        "message_queue", "graperank_v2:message_queue",
                        "sched:1", "graperank_v2:sched:1",
                        "sched:0", "graperank_v2:sched:0"),
                Scheduler.lanes(List.of("graperank", "graperank_v2"), 1));
    }

    @Test
    void aWorkerThatDoesNotServeGraperankLeavesItsLanesAlone() {
        assertEquals(List.of("graperank_v2:message_queue"), Scheduler.lanes(List.of("graperank_v2"), 0));
    }
}
