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
 * account, or one whose follows changed since the build, is scored on its current ones. */
public final class ObserverOverlayGraph implements WorkerGraph {

    private final SnapshotWorkerGraph snapshot;
    private final IntFunction<ObserverRelationships> fresh;
    private final Runnable requestRefresh;
    private volatile int observer = -1;
    private volatile ObserverRelationships own = ObserverRelationships.NONE;

    /** [fresh] reads the Observer's relationships; [requestRefresh] asks for a newer snapshot. */
    public ObserverOverlayGraph(SnapshotWorkerGraph snapshot, IntFunction<ObserverRelationships> fresh,
                                Runnable requestRefresh) {
        this.snapshot = snapshot;
        this.fresh = fresh;
        this.requestRefresh = requestRefresh;
    }

    @Override
    public String type() {
        return "snapshot";
    }

    @Override
    public Walk walk(int observer) {
        long start = System.currentTimeMillis();
        ObserverRelationships read = fresh.apply(observer);
        this.own = read;
        this.observer = observer;
        GraphSnapshot graph = snapshot.snapshot();
        boolean held = observer >= 0 && observer < graph.userCount();
        int[] diff = new int[2];
        compare(graph.section(Section.FOLLOWS).of(observer), read.follows(), diff);
        if (held) {
            compare(rateesOf(graph.section(Section.MUTERS), observer, graph.userCount()), read.mutes(), diff);
            compare(rateesOf(graph.section(Section.REPORTERS), observer, graph.userCount()), read.reports(), diff);
        } else {
            diff[0] += read.mutes().length + read.reports().length;
        }
        compare(snapshotDesignations(observer), read.designations(), diff);
        if (!held || diff[0] + diff[1] > 0) requestRefresh.run();
        System.out.println("TIMING observer overlay: +" + diff[0] + " -" + diff[1] + " edges (in snapshot: "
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

    /** Adds to [diff] how many of [now] are not in [then], and how many of [then] are not in [now]. */
    private static void compare(int[] then, int[] now, int[] diff) {
        for (int id : now) if (Arrays.binarySearch(then, id) < 0) diff[0]++;
        for (int id : then) if (Arrays.binarySearch(now, id) < 0) diff[1]++;
    }

    @Override
    public Map<Integer, String> penalisedNip05Of(int[] ids) {
        return snapshot.penalisedNip05Of(ids);
    }

    @Override
    public IncomingRelationships incoming(int[] ratees) {
        IncomingRelationships stale = snapshot.incoming(ratees);
        if (observer < 0) return stale;
        int[] ascending = ratees.clone();
        Arrays.sort(ascending);
        return new IncomingRelationships(overlay(stale.follows(), ascending, own.follows()),
                overlay(stale.mutes(), ascending, own.mutes()), overlay(stale.reports(), ascending, own.reports()));
    }

    /** [stale] without the Observer as a rater, with it again for each ratee in [rated]. */
    private Edges overlay(Edges stale, int[] ascendingRatees, int[] rated) {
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
        int observer = this.observer;
        if (observer < 0 || Arrays.stream(designators).noneMatch(d -> d == observer)) return out;
        if (own.designations().length == 0) out.remove(observer);
        else out.put(observer, own.designations());
        return out;
    }

    @Override
    public int parallelism() {
        return snapshot.parallelism();
    }
}
