package com.nosfabrica.graperank.snapshot;

import com.nosfabrica.graperank.db.Edges;
import com.nosfabrica.graperank.db.IncomingRelationships;
import com.nosfabrica.graperank.db.Input;
import com.nosfabrica.graperank.db.Walk;
import com.nosfabrica.graperank.db.WorkerGraph;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/** The graph read from one mapped snapshot, kept for the whole run. Users without a User id are
 * not in a snapshot, so a path through one is not walked. */
public final class SnapshotWorkerGraph implements WorkerGraph {

    /** The inputs this graph provides. */
    public static final Set<Input> INPUTS = Set.of(
            Input.FOLLOW_WALK, Input.INCOMING_RELATIONSHIPS, Input.DESIGNATIONS, Input.NIP05_STATUS);

    private final GraphSnapshot snapshot;
    private final int parallelism;

    public SnapshotWorkerGraph(GraphSnapshot snapshot, int parallelism) {
        this.snapshot = snapshot;
        this.parallelism = parallelism;
    }

    @Override
    public String type() {
        return "snapshot";
    }

    GraphSnapshot snapshot() {
        return snapshot;
    }

    /** Breadth first over follows: each user's first distance is its shortest. */
    @Override
    public Walk walk(int observer) {
        if (!snapshot.holds(observer)) return new Walk(new int[0], new int[0], 0);
        return walk(observer, snapshot.section(Section.FOLLOWS).of(observer));
    }

    /** The walk with [firstHop] as the Observer's follows, ascending. Ids the snapshot does not
     * hold are reached at hop 1 and go no further. */
    Walk walk(int observer, int[] firstHop) {
        int n = snapshot.userCount();
        Adjacency follows = snapshot.section(Section.FOLLOWS);
        int[] hops = new int[n];
        Arrays.fill(hops, -1);
        if (snapshot.holds(observer)) hops[observer] = 0;
        int[] queue = new int[n + firstHop.length];
        int head = 0, tail = 0;
        for (int next : firstHop) {
            if (next == observer) continue;
            if (snapshot.holds(next)) {
                if (hops[next] >= 0) continue;
                hops[next] = 1;
            }
            queue[tail++] = next;
        }
        while (head < tail) {
            int user = queue[head++];
            int distance = hopOf(hops, user);
            for (int i = follows.start(user), end = follows.end(user); i < end; i++) {
                int next = follows.member(i);
                if (hops[next] < 0) {
                    hops[next] = distance + 1;
                    queue[tail++] = next;
                }
            }
        }
        int[] ids = Arrays.copyOf(queue, tail);
        int[] distances = new int[ids.length];
        for (int i = 0; i < ids.length; i++) distances[i] = hopOf(hops, ids[i]);
        return new Walk(ids, distances, 0);
    }

    /** A first hop the snapshot does not hold sits at 1. */
    private int hopOf(int[] hops, int user) {
        return snapshot.holds(user) ? hops[user] : 1;
    }

    @Override
    public Map<Integer, String> penalisedNip05Of(int[] ids) {
        Map<Integer, String> out = new HashMap<>();
        for (int id : ids) {
            String status = snapshot.nip05Status(id);
            if (status != null) out.put(id, status);
        }
        return out;
    }

    @Override
    public IncomingRelationships incoming(int[] ratees) {
        return new IncomingRelationships(edges(Section.FOLLOWERS, ratees), edges(Section.MUTERS, ratees),
                edges(Section.REPORTERS, ratees));
    }

    private Edges edges(Section section, int[] ratees) {
        Adjacency raters = snapshot.section(section);
        Edges edges = new Edges();
        int[] ascending = ratees.clone();
        Arrays.sort(ascending);
        for (int ratee : ascending) {
            for (int i = raters.start(ratee), end = raters.end(ratee); i < end; i++) edges.add(ratee, raters.member(i));
        }
        return edges;
    }

    @Override
    public Map<Integer, int[]> designations(int[] designators) {
        Map<Integer, int[]> out = new HashMap<>();
        for (int designator : designators) {
            int[] designated = snapshot.section(Section.DESIGNATED).of(designator);
            int[] signers = snapshot.section(Section.ZAP_SIGNERS).of(designator);
            if (designated.length + signers.length == 0) continue;
            int[] both = Arrays.copyOf(designated, designated.length + signers.length);
            System.arraycopy(signers, 0, both, designated.length, signers.length);
            out.put(designator, Arrays.stream(both).sorted().distinct().toArray());
        }
        return out;
    }

    @Override
    public long asOfMillis() {
        return snapshot.builtAtMillis();
    }

    @Override
    public int parallelism() {
        return parallelism;
    }
}
