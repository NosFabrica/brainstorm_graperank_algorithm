package com.nosfabrica.graperank.snapshot;

import com.nosfabrica.graperank.db.Edges;
import com.nosfabrica.graperank.db.IncomingRelationships;
import com.nosfabrica.graperank.db.ObserverRelationships;
import com.nosfabrica.graperank.db.Walk;
import com.nosfabrica.graperank.db.WorkerGraph;

import java.util.Arrays;
import java.util.Map;
import java.util.function.IntFunction;

/** A snapshot with the Observer's own relationships, read fresh at the walk, laid over it: a new
 * Observer, or one whose follows changed since the build, is scored on its current ones. */
public final class ObserverOverlayGraph implements WorkerGraph {

    private final SnapshotWorkerGraph snapshot;
    private final IntFunction<ObserverRelationships> reader;
    private final Runnable requestRefresh;
    private volatile Overlaid current = new Overlaid(-1, ObserverRelationships.NONE);

    private record Overlaid(int observer, ObserverRelationships own) {}

    private record Diff(int added, int removed) {
        Diff plus(Diff other) {
            return new Diff(added + other.added, removed + other.removed);
        }
    }

    /** [reader] reads the Observer's relationships; [requestRefresh] asks for a newer snapshot. */
    public ObserverOverlayGraph(SnapshotWorkerGraph snapshot, IntFunction<ObserverRelationships> reader,
                                Runnable requestRefresh) {
        this.snapshot = snapshot;
        this.reader = reader;
        this.requestRefresh = requestRefresh;
    }

    @Override
    public String type() {
        return snapshot.type();
    }

    @Override
    public Walk walk(int observer) {
        long start = System.currentTimeMillis();
        ObserverRelationships read = reader.apply(observer);
        current = new Overlaid(observer, read);
        GraphSnapshot graph = snapshot.snapshot();
        boolean held = graph.holds(observer);
        Diff diff = compare(graph.section(Section.FOLLOWS).of(observer), read.follows());
        if (held) {
            diff = diff.plus(compare(rateesOf(graph.section(Section.MUTERS), observer, graph.userCount()), read.mutes()))
                    .plus(compare(rateesOf(graph.section(Section.REPORTERS), observer, graph.userCount()), read.reports()));
        } else {
            diff = diff.plus(new Diff(read.mutes().length + read.reports().length, 0));
        }
        diff = diff.plus(compare(snapshotDesignations(observer), read.designations()));
        if (!held || diff.added() + diff.removed() > 0) requestRefresh.run();
        System.out.println("TIMING observer overlay: +" + diff.added() + " -" + diff.removed() + " edges (in snapshot: "
                + (held ? "yes" : "no") + ") took " + (System.currentTimeMillis() - start) / 1000.0 + " seconds");
        return snapshot.walk(observer, read.follows());
    }

    private int[] snapshotDesignations(int observer) {
        int[] designated = snapshot.designations(new int[]{observer}).get(observer);
        return designated == null ? new int[0] : designated;
    }

    /** The ratees [raters] lists the Observer under: the snapshot has no forward mutes or reports. */
    private static int[] rateesOf(Adjacency raters, int observer, int userCount) {
        int[] found = new int[16];
        int count = 0;
        for (int ratee = 0; ratee < userCount; ratee++) {
            int lo = raters.start(ratee), hi = raters.end(ratee) - 1;
            while (lo <= hi) {
                int mid = (lo + hi) >>> 1;
                int rater = raters.member(mid);
                if (rater < observer) lo = mid + 1;
                else if (rater > observer) hi = mid - 1;
                else {
                    if (count == found.length) found = Arrays.copyOf(found, count * 2);
                    found[count++] = ratee;
                    break;
                }
            }
        }
        return Arrays.copyOf(found, count);
    }

    /** How many of [now] are not in [then], and how many of [then] are not in [now]. */
    private static Diff compare(int[] then, int[] now) {
        int added = 0, removed = 0;
        for (int id : now) if (Arrays.binarySearch(then, id) < 0) added++;
        for (int id : then) if (Arrays.binarySearch(now, id) < 0) removed++;
        return new Diff(added, removed);
    }

    @Override
    public Map<Integer, String> penalisedNip05Of(int[] ids) {
        return snapshot.penalisedNip05Of(ids);
    }

    @Override
    public IncomingRelationships incoming(int[] ratees) {
        IncomingRelationships stale = snapshot.incoming(ratees);
        Overlaid overlaid = current;
        if (overlaid.observer() < 0) return stale;
        int[] ascending = ratees.clone();
        Arrays.sort(ascending);
        ObserverRelationships own = overlaid.own();
        int observer = overlaid.observer();
        return new IncomingRelationships(overlay(stale.follows(), ascending, observer, own.follows()),
                overlay(stale.mutes(), ascending, observer, own.mutes()),
                overlay(stale.reports(), ascending, observer, own.reports()));
    }

    /** [stale] without [observer] as a rater, with it again for each ratee in [rated]. */
    private static Edges overlay(Edges stale, int[] ascendingRatees, int observer, int[] rated) {
        Edges out = new Edges();
        int e = 0;
        for (int ratee : ascendingRatees) {
            boolean add = Arrays.binarySearch(rated, ratee) >= 0;
            for (; e < stale.size() && stale.ratee(e) == ratee; e++) {
                int rater = stale.rater(e);
                if (rater == observer) continue;
                if (add && rater > observer) {
                    out.add(ratee, observer);
                    add = false;
                }
                out.add(ratee, rater);
            }
            if (add) out.add(ratee, observer);
        }
        return out;
    }

    @Override
    public Map<Integer, int[]> designations(int[] designators) {
        Map<Integer, int[]> out = snapshot.designations(designators);
        Overlaid overlaid = current;
        int observer = overlaid.observer();
        if (observer < 0 || Arrays.stream(designators).noneMatch(d -> d == observer)) return out;
        int[] designated = overlaid.own().designations();
        if (designated.length == 0) out.remove(observer);
        else out.put(observer, designated);
        return out;
    }

    /** The snapshot's: everyone but the Observer is read from it. */
    @Override
    public long asOfMillis() {
        return snapshot.asOfMillis();
    }

    @Override
    public int parallelism() {
        return snapshot.parallelism();
    }
}
