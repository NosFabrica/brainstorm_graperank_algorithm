package com.nosfabrica.graperank.db;

import java.sql.Array;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

/**
 * Read-only access to the Scorecard database: User ids (`nostr_user`) and stored Scorecards
 * (`scorecard`). A run turns its request's pubkeys into ids here, then reads by id.
 * One short-lived connection per call: a run makes a handful of them.
 */
public class PostgresHelper implements StoredScores {

    /** Ids per `= ANY(?)`: one array parameter, kept to a few hundred kilobytes. */
    static final int ID_BATCH = 50_000;
    private static final int FETCH_SIZE = 10_000;
    // Server-side cap per statement; the socket timeout catches a dead server or network.
    static final int STATEMENT_TIMEOUT_MS = 120_000;
    static final int SOCKET_TIMEOUT_S = 300;

    private final String url;
    private final Properties properties;

    public PostgresHelper(String host, String port, String database, String user, String password) {
        this.url = "jdbc:postgresql://" + host + ":" + port + "/" + database;
        this.properties = connectionProperties(user, password);
    }

    static Properties connectionProperties(String user, String password) {
        Properties properties = new Properties();
        properties.setProperty("user", user);
        properties.setProperty("password", password);
        properties.setProperty("options", "-c statement_timeout=" + STATEMENT_TIMEOUT_MS);
        properties.setProperty("socketTimeout", String.valueOf(SOCKET_TIMEOUT_S));
        return properties;
    }

    /** From the environment; the worker needs `SCORES_IN_POSTGRES` on and every setting. */
    public static PostgresHelper fromEnv(Map<String, String> env) {
        String flag = env.getOrDefault("SCORES_IN_POSTGRES", "false").trim().toLowerCase();
        if (!flag.equals("true") && !flag.equals("1")) {
            throw new IllegalStateException("SCORES_IN_POSTGRES must be on: the worker reads stored scores only from Postgres, got: " + flag);
        }
        List<String> missing = new ArrayList<>();
        for (String name : List.of("SCORECARD_DB_HOST", "SCORECARD_DB_PORT", "SCORECARD_DB_NAME",
                "SCORECARD_DB_USER", "SCORECARD_DB_PASSWORD")) {
            String value = env.get(name);
            if (value == null || value.isBlank()) missing.add(name);
        }
        if (!missing.isEmpty()) throw new IllegalStateException("SCORES_IN_POSTGRES needs " + missing);
        return new PostgresHelper(env.get("SCORECARD_DB_HOST"), env.get("SCORECARD_DB_PORT"),
                env.get("SCORECARD_DB_NAME"), env.get("SCORECARD_DB_USER"), env.get("SCORECARD_DB_PASSWORD"));
    }

    private Connection connect() throws SQLException {
        Connection connection = DriverManager.getConnection(url, properties);
        connection.setReadOnly(true);
        // Off, so a fetch size streams rows instead of buffering a whole Observer.
        connection.setAutoCommit(false);
        return connection;
    }

    /** Every Scorecard the Observer has stored, by Observee id; none for a first-time Observer. */
    @Override
    public Map<Integer, StoredScore> scoresOf(int observer) {
        Map<Integer, StoredScore> scores = new HashMap<>();
        try (Connection connection = connect();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT observee_id, influence, hops, verified_followers FROM scorecard WHERE observer_id = ?")) {
            statement.setFetchSize(FETCH_SIZE);
            statement.setInt(1, observer);
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) scores.put(rows.getInt(1), storedScore(rows, 2));
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Scorecard database read failed: " + e.getMessage(), e);
        }
        return scores;
    }

    /** The Observer's stored Scorecards for [observees]; those with none are absent. */
    @Override
    public Map<Integer, StoredScore> scoresFor(int observer, Collection<Integer> observees) {
        Map<Integer, StoredScore> scores = new HashMap<>();
        if (observees.isEmpty()) return scores;
        try (Connection connection = connect();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT observee_id, influence, hops, verified_followers FROM scorecard "
                             + "WHERE observer_id = ? AND observee_id = ANY(?)")) {
            Array array = connection.createArrayOf("integer", observees.toArray());
            statement.setInt(1, observer);
            statement.setArray(2, array);
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) scores.put(rows.getInt(1), storedScore(rows, 2));
            }
            array.free();
        } catch (SQLException e) {
            throw new IllegalStateException("Scorecard database read failed: " + e.getMessage(), e);
        }
        return scores;
    }

    /** The User id of each of [pubkeys] that has one. */
    public Map<String, Integer> idsOf(Collection<String> pubkeys) {
        Map<String, Integer> ids = new HashMap<>(pubkeys.size() * 2);
        if (pubkeys.isEmpty()) return ids;
        List<String> wanted = new ArrayList<>(pubkeys);
        try (Connection connection = connect();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT pubkey, id FROM nostr_user WHERE pubkey = ANY(?)")) {
            statement.setFetchSize(FETCH_SIZE);
            for (int from = 0; from < wanted.size(); from += ID_BATCH) {
                List<String> batch = wanted.subList(from, Math.min(from + ID_BATCH, wanted.size()));
                Array array = connection.createArrayOf("text", batch.toArray());
                statement.setArray(1, array);
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) ids.put(rows.getString(1), rows.getInt(2));
                }
                array.free();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Scorecard database read failed: " + e.getMessage(), e);
        }
        return ids;
    }

    private static StoredScore storedScore(ResultSet rows, int first) throws SQLException {
        Double influence = rows.getObject(first, Double.class);
        Number hops = (Number) rows.getObject(first + 1);
        Number followers = (Number) rows.getObject(first + 2);
        return new StoredScore(influence, hops == null ? null : hops.longValue(),
                followers == null ? null : followers.longValue());
    }
}
