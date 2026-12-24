package com.nosfabrica.graperank.algorithm;

import com.fasterxml.jackson.core.JsonGenerator;
import com.nosfabrica.graperank.rank.ScoreCard;

import java.io.IOException;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A run's Scorecards as columns: row `i` is the user `id(i)`, in the order the algorithm scored
 * them. Every algorithm gives Influence and hops; the counts it gives beyond them are its extras,
 * each a column under its name. A per-user {@link ScoreCard} is built only when asked for.
 */
public final class Scorecards {

    /** The extra the Scorecard database stores; an algorithm without it stores 0. */
    public static final String TRUSTED_FOLLOWERS = "trusted_followers";
    /** The extra tiers are counted with; an algorithm without it flags nobody. */
    public static final String TRUSTED_REPORTERS = "trusted_reporters";
    public static final String TRUSTED_MUTERS = "trusted_muters";

    private final int[] ids;
    private final double[] influence;
    private final int[] hops;
    private final Map<String, int[]> extras = new LinkedHashMap<>();
    // GrapeRank's working values and its verified flag: for a caller that asks for cards, never sent.
    private double[] averageScore;
    private double[] input;
    private double[] confidence;
    private boolean[] verified;
    private Map<Integer, ScoreCard> cards;

    /** The arrays are kept, not copied. */
    public Scorecards(int[] ids, double[] influence, int[] hops) {
        if (influence.length != ids.length || hops.length != ids.length) {
            throw new IllegalArgumentException("columns of different lengths");
        }
        this.ids = ids;
        this.influence = influence;
        this.hops = hops;
    }

    public Scorecards withExtra(String name, int[] column) {
        if (column.length != ids.length) throw new IllegalArgumentException(name + " has " + column.length + " rows, not " + ids.length);
        extras.put(name, column);
        return this;
    }

    public Scorecards withDetail(double[] averageScore, double[] input, double[] confidence, boolean[] verified) {
        this.averageScore = averageScore;
        this.input = input;
        this.confidence = confidence;
        this.verified = verified;
        return this;
    }

    /** Columns from per-user cards, with GrapeRank's three counts as extras. */
    public static Scorecards of(Map<Integer, ScoreCard> cards) {
        int n = cards.size();
        int[] ids = new int[n];
        double[] influence = new double[n];
        int[] hops = new int[n];
        int[] followers = new int[n];
        int[] reporters = new int[n];
        int[] muters = new int[n];
        int i = 0;
        for (Map.Entry<Integer, ScoreCard> entry : cards.entrySet()) {
            ScoreCard card = entry.getValue();
            ids[i] = entry.getKey();
            influence[i] = card.getInfluence();
            hops[i] = card.getHops();
            followers[i] = card.getTrustedFollowers();
            reporters[i] = card.getTrustedReporters();
            muters[i] = card.getTrustedMuters();
            i++;
        }
        Scorecards scores = new Scorecards(ids, influence, hops)
                .withExtra(TRUSTED_FOLLOWERS, followers)
                .withExtra(TRUSTED_REPORTERS, reporters)
                .withExtra(TRUSTED_MUTERS, muters);
        scores.cards = cards;
        return scores;
    }

    public int size() {
        return ids.length;
    }

    public int id(int row) {
        return ids[row];
    }

    public double influence(int row) {
        return influence[row];
    }

    public int hops(int row) {
        return hops[row];
    }

    /** The extra's value for a row, 0 when the algorithm does not give that extra. */
    public int extra(String name, int row) {
        int[] column = extras.get(name);
        return column == null ? 0 : column[row];
    }

    public List<String> extraNames() {
        return List.copyOf(extras.keySet());
    }

    /**
     * These Scorecards with exactly the extras an algorithm declares, as the pipeline carries
     * them. Refuses a run that lacks a declared extra, or whose Influence is not within 0..1.
     */
    public Scorecards declared(Collection<String> declaredExtras) {
        for (int i = 0; i < ids.length; i++) {
            if (!(influence[i] >= 0.0 && influence[i] <= 1.0)) {
                throw new IllegalStateException("Influence " + influence[i] + " for user " + ids[i] + " is not within 0..1");
            }
        }
        Scorecards out = new Scorecards(ids, influence, hops);
        for (String name : declaredExtras) {
            int[] column = extras.get(name);
            if (column == null) throw new IllegalStateException("The algorithm declares " + name + " and did not return it");
            out.extras.put(name, column);
        }
        out.withDetail(averageScore, input, confidence, verified);
        if (out.extras.keySet().equals(extras.keySet())) out.cards = cards;
        return out;
    }

    /** Refuses a run that gave a compromised key any Influence. The Observer is never one: a run
     * is its own perspective. */
    public void requireZero(Collection<Integer> compromised, int observer) {
        if (compromised == null || compromised.isEmpty()) return;
        java.util.Set<Integer> held = new java.util.HashSet<>(compromised);
        held.remove(observer);
        held.remove(null);
        if (held.isEmpty()) return;
        for (int i = 0; i < ids.length; i++) {
            if (influence[i] != 0.0 && held.contains(ids[i])) {
                throw new IllegalStateException("The compromised key " + ids[i] + " was given Influence " + influence[i]);
            }
        }
    }

    /** One row as the result messages carry it: hops, Influence and the extras. */
    public void writeCard(JsonGenerator json, int row) throws IOException {
        json.writeStartObject();
        json.writeNumberField("hops", hops[row]);
        json.writeNumberField("influence", influence[row]);
        for (Map.Entry<String, int[]> extra : extras.entrySet()) json.writeNumberField(extra.getKey(), extra.getValue()[row]);
        json.writeEndObject();
    }

    /** Per-user cards by User id, in row order; built once, on the first call. */
    public Map<Integer, ScoreCard> toCards() {
        if (cards == null) {
            Map<Integer, ScoreCard> built = new LinkedHashMap<>(ids.length * 4 / 3 + 1);
            for (int i = 0; i < ids.length; i++) {
                ScoreCard card = new ScoreCard(null, null, hops[i]);
                card.setContext(null);
                card.setInfluence(influence[i]);
                if (averageScore != null) card.setAverageScore(averageScore[i]);
                if (input != null) card.setInput(input[i]);
                if (confidence != null) card.setConfidence(confidence[i]);
                if (verified != null) card.setVerified(verified[i]);
                card.setTrustedFollowers(extra(TRUSTED_FOLLOWERS, i));
                card.setTrustedReporters(extra(TRUSTED_REPORTERS, i));
                card.setTrustedMuters(extra(TRUSTED_MUTERS, i));
                built.put(ids[i], card);
            }
            cards = built;
        }
        return cards;
    }
}
