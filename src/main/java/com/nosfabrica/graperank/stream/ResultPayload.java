package com.nosfabrica.graperank.stream;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import redis.clients.jedis.Jedis;
import redis.clients.jedis.Transaction;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Stores each result queue's part of a run under its own key and queues a small reference to it.
 * The server deletes a payload once it has handled it; the TTL only catches leaks.
 */
public final class ResultPayload {

    // Starts at write time, so it must outlast the longest plausible consumer outage.
    static final long TTL_SECONDS = 7L * 24 * 60 * 60;

    // One SET would make Redis hold the whole command buffer next to the stored value.
    static final int WRITE_CHUNK_BYTES = 8 * 1024 * 1024;

    private static final ObjectMapper mapper = new ObjectMapper();

    private ResultPayload() {}

    // UUID: a re-run of the same privateId must not append to a key still queued.
    static String newKey(int privateId) {
        return "graperank:result:" + privateId + ":" + UUID.randomUUID();
    }

    static String envelope(int privateId, String key) throws JsonProcessingException {
        return mapper.writeValueAsString(Map.of("private_id", privateId, "result_key", key));
    }

    static void publish(Jedis redis, int privateId, Map<String, String> jsonByQueue) throws JsonProcessingException {
        // Every payload is written before any envelope points at one, so a partial run is never read.
        Map<String, String> envelopes = new LinkedHashMap<>();
        for (Map.Entry<String, String> message : jsonByQueue.entrySet()) {
            String key = newKey(privateId);
            store(redis, key.getBytes(StandardCharsets.UTF_8), message.getValue().getBytes(StandardCharsets.UTF_8));
            envelopes.put(message.getKey(), envelope(privateId, key));
        }
        Transaction tx = redis.multi();
        envelopes.forEach(tx::rpush);
        tx.exec();
    }

    private static void store(Jedis redis, byte[] key, byte[] payload) {
        for (int start = 0; start < payload.length; start += WRITE_CHUNK_BYTES) {
            redis.append(key, Arrays.copyOfRange(payload, start, Math.min(payload.length, start + WRITE_CHUNK_BYTES)));
            if (start == 0) {
                redis.expire(key, TTL_SECONDS); // a worker dying mid-write leaves only an expiring key
            }
        }
    }
}
