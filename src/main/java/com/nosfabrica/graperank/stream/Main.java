package com.nosfabrica.graperank.stream;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nosfabrica.graperank.algorithm.AlgorithmRegistry;
import com.nosfabrica.graperank.algorithm.RunContext;
import com.nosfabrica.graperank.algorithm.RunRequest;
import com.nosfabrica.graperank.algorithm.UnknownAlgorithmException;
import com.nosfabrica.graperank.db.Neo4jHelper;
import com.nosfabrica.graperank.db.Neo4jWorkerGraph;
import com.nosfabrica.graperank.db.PostgresHelper;
import com.nosfabrica.graperank.db.WorkerGraph;
import com.nosfabrica.graperank.snapshot.GraphSnapshot;
import com.nosfabrica.graperank.snapshot.ObserverOverlayGraph;
import com.nosfabrica.graperank.snapshot.SnapshotBuilder;
import com.nosfabrica.graperank.snapshot.SnapshotLoader;
import com.nosfabrica.graperank.snapshot.SnapshotStore;
import com.nosfabrica.graperank.snapshot.SnapshotWorkerGraph;
import redis.clients.jedis.Jedis;
import redis.clients.jedis.exceptions.JedisConnectionException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Map;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import com.nosfabrica.graperank.exceptions.ErrorCode;
import com.nosfabrica.graperank.exceptions.GrapeRankAlgorithmException;
import com.nosfabrica.graperank.grape.GrapeRankError;
import com.nosfabrica.graperank.grape.GrapeRankResult;

public class Main {

    private static final List<String> SERVED = ServedAlgorithms.parse(System.getenv("SERVED_ALGORITHMS"));
    private static final String[] QUEUE_NAMES = Scheduler.resolve(SERVED);
    private static final String JOB_STARTED_QUEUE_NAME = "job_started_queue";

    private static final String REDIS_HOST = System.getenv("REDIS_HOST");
    private static final int REDIS_PORT = Integer.parseInt(System.getenv("REDIS_PORT"));
    // Jedis defaults to 2s; a busy Redis took longer than that to ack a large result write.
    private static final int RESULT_WRITE_TIMEOUT_MS = 60_000;

    private static final String NEO4J_URL = System.getenv("NEO4J_URL");
    private static final String NEO4J_USERNAME = System.getenv("NEO4J_USERNAME");
    private static final String NEO4J_PASSWORD = System.getenv("NEO4J_PASSWORD");

    private static final ObjectMapper mapper = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
            .configure(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES, true);
    private static final AlgorithmRegistry ALGORITHMS = AlgorithmRegistry.standard().only(SERVED);
    private static final ExecutorService executor = Executors.newFixedThreadPool(4);
    // Heartbeats for the running job and the stale-claim reaper (JobLease).
    private static final ScheduledExecutorService leaseTimer = Executors.newScheduledThreadPool(1, r -> {
        Thread t = new Thread(r, "job-lease");
        t.setDaemon(true);
        return t;
    });

    // One driver per process: a driver per message leaked its pool and native buffers.
    private static final Neo4jHelper neo4jHelper = new Neo4jHelper(NEO4J_URL, NEO4J_USERNAME, NEO4J_PASSWORD);
    // Stored scores and User ids live in the Scorecard database; the worker refuses to start without it.
    private static final PostgresHelper postgresHelper = PostgresHelper.fromEnv(System.getenv());
    private static final int NEO4J_GATHER_SESSIONS =
            Integer.parseInt(System.getenv().getOrDefault("NEO4J_GATHER_SESSIONS", "8").trim());

    // Unset: no snapshots, every run reads Neo4j.
    private static final String GRAPH_SNAPSHOT_DIR = System.getenv("GRAPH_SNAPSHOT_DIR");
    private static final long GRAPH_SNAPSHOT_MIN_GAP_MS = 1000L * Long.parseLong(
            System.getenv().getOrDefault("GRAPH_SNAPSHOT_MIN_GAP_SECONDS", "60").trim());
    private static final int GRAPH_SNAPSHOT_LOAD_SESSIONS =
            Integer.parseInt(System.getenv().getOrDefault("GRAPH_SNAPSHOT_LOAD_SESSIONS", "8").trim());
    private static final int SNAPSHOT_IDS_PER_QUERY = 5000;
    private static final int SNAPSHOT_GATHER_THREADS = 4;
    private static final SnapshotStore snapshots = GRAPH_SNAPSHOT_DIR == null || GRAPH_SNAPSHOT_DIR.isBlank() ? null
            : new SnapshotStore(Path.of(GRAPH_SNAPSHOT_DIR), () -> new Jedis(REDIS_HOST, REDIS_PORT));

    /** The graph a run reads (see {@link GraphChoice}): a snapshot with the Observer's own
     * relationships read fresh from Neo4j. Without a snapshot here a default run reads Neo4j and asks for one. */
    static WorkerGraph openGraph(String requested) {
        GraphSnapshot snapshot = snapshots == null ? null : snapshots.current();
        String type = GraphChoice.resolve(requested, snapshot != null);
        if (GraphChoice.SNAPSHOT.equals(type)) {
            System.out.println("Graph snapshot generation " + snapshot.generation() + ", built "
                    + (System.currentTimeMillis() - snapshot.builtAtMillis()) / 1000 + " s ago");
            return new ObserverOverlayGraph(new SnapshotWorkerGraph(snapshot, SNAPSHOT_GATHER_THREADS),
                    neo4jHelper::observerRelationships, snapshots::requestRefresh);
        }
        if (snapshots != null && snapshot == null) snapshots.requestRefresh();
        return new Neo4jWorkerGraph(neo4jHelper, NEO4J_GATHER_SESSIONS);
    }

    /** The User ids of [pubkeys]; those without one are left out and counted in the log. */
    private static List<Integer> idsOf(List<String> pubkeys, Map<String, Integer> ids, String what) {
        List<Integer> out = new ArrayList<>(pubkeys.size());
        for (String pubkey : pubkeys) {
            Integer id = ids.get(pubkey);
            if (id != null) out.add(id);
        }
        if (out.size() < pubkeys.size()) {
            System.out.println("Ignoring " + (pubkeys.size() - out.size()) + " " + what + " keys without a User id");
        }
        return out;
    }

    public static void main(String[] args) {
        // A worker that cannot feed an algorithm it serves does not start.
        ALGORITHMS.requireInputs(WorkerInputs.bySource(snapshots != null));
        Runtime.getRuntime().addShutdownHook(new Thread(neo4jHelper::close));
        if (snapshots != null) {
            try {
                new SnapshotBuilder(snapshots, new SnapshotLoader(neo4jHelper.driver(),
                        GRAPH_SNAPSHOT_LOAD_SESSIONS, SNAPSHOT_IDS_PER_QUERY)::build, GRAPH_SNAPSHOT_MIN_GAP_MS)
                        // Its own thread: a build must not hold up the job lease heartbeats.
                        .start(Executors.newSingleThreadScheduledExecutor(r -> {
                            Thread t = new Thread(r, "graph-snapshot");
                            t.setDaemon(true);
                            return t;
                        }));
                System.out.println("Graph snapshots in " + GRAPH_SNAPSHOT_DIR);
            } catch (Exception e) {
                System.err.println("Graph snapshots off, the builder did not start: " + e);
            }
        }
        leaseTimer.scheduleAtFixedRate(Main::requeueStaleClaims, 0, JobLease.REAP_EVERY_MS, TimeUnit.MILLISECONDS);

        while (true) { // reconnect loop
            try (Jedis redis = new Jedis(REDIS_HOST, REDIS_PORT)) {
                System.out.println("Connected to Redis. Waiting for priority queues: " + Arrays.toString(QUEUE_NAMES));

                while (true) { // consume loop
                    try {
                        // timeout = 30 seconds instead of 0
                        List<String> result = redis.blpop(30, QUEUE_NAMES);

                        if (result != null && result.size() == 2) {
                            runClaimed(redis, result.get(0), result.get(1));
                        }

                    } catch (JedisConnectionException e) {
                        System.err.println("Redis connection lost, will reconnect: " + e.getMessage());
                        break; // exit inner loop to reconnect
                    } catch (Exception e) {
                        System.err.println("Error processing message:");
                        e.printStackTrace();
                    }
                }

            } catch (Exception e) {
                System.err.println("Failed to connect to Redis, retrying in 2s...");
                e.printStackTrace();
                try {
                    Thread.sleep(2000);
                } catch (InterruptedException ignored) {}
            }
        }
    }

    /** Runs a job under a claim (JobLease): released only once its result or failure is published,
     * so a worker that dies mid-run leaves the job for another worker to pick up again. */
    private static void runClaimed(Jedis redis, String lane, String message) throws Exception {
        int privateId;
        try {
            privateId = mapper.readTree(message).get("private_id").asInt();
        } catch (Exception e) {
            processMessage(message); // unparseable: nothing to claim it by
            return;
        }

        long attempts = JobLease.claim(redis, privateId, lane, message, System.currentTimeMillis());
        if (attempts > JobLease.MAX_ATTEMPTS) {
            System.err.println("Job " + privateId + " picked up " + attempts + " times without finishing, marking FAILED");
            GrapeRankError error = new GrapeRankError(ErrorCode.WORKER_LOST,
                    "the worker running this job was lost " + (attempts - 1) + " times");
            if (pushFailureResult(redis, privateId, error)) {
                JobLease.release(redis, privateId);
            }
            return;
        }

        ScheduledFuture<?> beat = leaseTimer.scheduleAtFixedRate(() -> heartbeat(privateId),
                JobLease.HEARTBEAT_MS, JobLease.HEARTBEAT_MS, TimeUnit.MILLISECONDS);
        boolean done;
        try {
            done = processMessage(message);
        } finally {
            beat.cancel(false);
        }
        if (done) {
            JobLease.release(redis, privateId);
        }
    }

    private static void heartbeat(int privateId) {
        try (Jedis redis = new Jedis(REDIS_HOST, REDIS_PORT)) {
            JobLease.heartbeat(redis, privateId, System.currentTimeMillis());
        } catch (Exception e) {
            System.err.println("Heartbeat failed for job " + privateId + ": " + e.getMessage());
        }
    }

    private static void requeueStaleClaims() {
        try (Jedis redis = new Jedis(REDIS_HOST, REDIS_PORT)) {
            List<String> requeued = JobLease.requeueStale(redis, System.currentTimeMillis());
            if (!requeued.isEmpty()) {
                System.out.println("Re-queued jobs whose worker was lost: " + requeued);
            }
        } catch (Exception e) {
            System.err.println("Stale-claim reaper failed: " + e.getMessage());
        }
    }

    private static boolean pushFailureResult(Jedis redis, int privateId, GrapeRankError error) {
        return pushFailureResult(redis, privateId, null, error);
    }

    /** [requested]: the run that failed, when the request got as far as naming one. */
    private static boolean pushFailureResult(Jedis redis, int privateId, RequestedRun requested, GrapeRankError error) {
        try {
            String algorithm = requested == null ? null : requested.algorithm().name();
            Integer revision = requested == null ? null : requested.algorithm().revision();
            redis.rpush(ResultMessages.SUMMARY_QUEUE, ResultMessages.failure(privateId, error, algorithm, revision));
            System.err.println("Pushed failure result for privateId " + privateId + ": " + error.getCode() + " - " + error.getMessage());
            return true;
        } catch (Exception e) {
            System.err.println("Failed to push failure result for privateId " + privateId + ": " + e.getMessage());
            return false;
        }
    }

    private static void processJobStarted(int privateId) {
        try (Jedis redis = new Jedis(REDIS_HOST, REDIS_PORT)) {
            System.out.println("Setting job as ongoing: " + privateId);
            Map<String, Object> payload = new HashMap<>();
            payload.put("id", privateId);

            String finalJson = mapper.writeValueAsString(payload);

            redis.rpush(JOB_STARTED_QUEUE_NAME, finalJson);
            System.out.println("Finished setting job as ongoing: " + privateId);
        } catch (JedisConnectionException e) {
            System.err.println("Redis connection lost during job started:");
            e.printStackTrace();
        } catch (Exception e) {
            System.err.println("Error setting job as ongoing:");
            e.printStackTrace();
        }
    }

    /** True once the run's result or failure is published. */
    private static boolean processMessage(String message) {
        try (Jedis redis = new Jedis(REDIS_HOST, REDIS_PORT, RESULT_WRITE_TIMEOUT_MS)) {
            JsonNode parsed = mapper.readTree(message);
            int privateId = parsed.get("private_id").asInt();
            String observer = parsed.get("parameters").asText();

            RequestedRun requested;
            try {
                requested = RequestedRun.of(parsed, ALGORITHMS);
            } catch (UnknownAlgorithmException e) {
                System.err.println("Refusing privateId " + privateId + ": " + e.getMessage());
                return pushFailureResult(redis, privateId, new GrapeRankError(ErrorCode.UNKNOWN_ALGORITHM, e.getMessage()));
            } catch (Exception e) {
                System.err.println("Malformed graperank_params for privateId " + privateId + ", marking FAILED: " + e.getMessage());
                return pushFailureResult(redis, privateId, new GrapeRankError(ErrorCode.MALFORMED_PARAMS, e.getMessage()));
            }

            List<String> designatedPubkeys = RequestFields.pubkeys(parsed, "designated_pubkeys");
            // Keys brainstorm_server marks compromised: held at Influence 0. Absent from an older server.
            List<String> compromisedPubkeys = RequestFields.pubkeys(parsed, "compromised_pubkeys");
            if (RequestFields.observerIsCompromised(observer, compromisedPubkeys)) {
                System.err.println("Observer " + observer + " is compromised, refusing privateId " + privateId);
                return pushFailureResult(redis, privateId, requested, new GrapeRankError(ErrorCode.COMPROMISED_OBSERVER,
                        "The Observer's key is marked compromised"));
            }

            System.out.println("Processing message: " + privateId
                    + " (" + designatedPubkeys.size() + " designated keys, "
                    + compromisedPubkeys.size() + " compromised keys)");

            WorkerGraph graph;
            try {
                graph = openGraph(RequestFields.text(parsed, "worker_graph"));
            } catch (IllegalArgumentException e) {
                System.err.println("Refusing privateId " + privateId + ": " + e.getMessage());
                return pushFailureResult(redis, privateId, requested, new GrapeRankError(ErrorCode.MALFORMED_PARAMS, e.getMessage()));
            }

            processJobStarted(privateId);


            GrapeRankResult result;
            List<Integer> compromisedIds;
            try (graph) {
                List<String> pubkeys = new ArrayList<>(designatedPubkeys);
                pubkeys.addAll(compromisedPubkeys);
                pubkeys.add(observer);
                Map<String, Integer> ids = postgresHelper.idsOf(pubkeys);
                Integer observerId = ids.get(observer);
                if (observerId == null) {
                    System.err.println("Observer " + observer + " has no User id, marking FAILED: " + privateId);
                    return pushFailureResult(redis, privateId, requested, new GrapeRankError(ErrorCode.NO_ELIGIBLE_USERS,
                            "The Observer is not in the graph"));
                }
                compromisedIds = idsOf(compromisedPubkeys, ids, "compromised");
                result = requested.run().run(new RunRequest(observerId, idsOf(designatedPubkeys, ids, "designated"), compromisedIds),
                        new RunContext(graph, postgresHelper));
            } catch (Exception e) {
                System.err.println("Algorithm failed for privateId " + privateId + ", marking FAILED: " + e.getMessage());
                e.printStackTrace();
                return pushFailureResult(redis, privateId, requested, GrapeRankAlgorithmException.fromThrowable(e).toError());
            }


            long publishStart = System.currentTimeMillis();
            Map<String, String> messages = ResultMessages.of(result, observer,
                    requested.run().verifiedLine(), compromisedIds, RequestFields.flag(parsed, "full_scores"),
                    requested.algorithm().name(), requested.algorithm().revision());
            ResultPayload.publish(redis, privateId, messages);
            System.out.println("TIMING result messages took "
                    + (System.currentTimeMillis() - publishStart) / 1000.0 + " seconds");

            System.out.println("Finished processing: " + privateId);
            return true;

        } catch (JedisConnectionException e) {
            System.err.println("Redis connection lost during message processing:");
            e.printStackTrace();
        } catch (Exception e) {
            System.err.println("Error processing message:");
            e.printStackTrace();
        }
        return false;
    }
}
