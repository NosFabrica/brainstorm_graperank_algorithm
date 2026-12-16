package com.nosfabrica.graperank.grape;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.nosfabrica.graperank.rank.ScoreCard;

import java.util.List;
import java.util.Map;

/**
 * A run's result, users named by User id. The Observer's pubkey is carried once; each Scorecard
 * is keyed by the Observee's id and names no one. Not sent as is: ResultMessages picks each
 * queue's part of it.
 */
public class IdGrapeRankResult extends GrapeRankResult {

    private String observer;
    private final Map<Integer, ScoreCard> scorecardsById;
    private final List<Integer> changedScoreIds;
    private final List<Integer> droppedBelowCutoffIds;
    private List<Integer> writeIds;
    private List<Integer> clearIds;

    public IdGrapeRankResult(Map<Integer, ScoreCard> scorecardsById, Integer rounds, double durationSeconds,
                             boolean success, List<Integer> changedScoreIds, List<Integer> droppedBelowCutoffIds,
                             GrapeRankError error) {
        super(null, rounds, durationSeconds, success, error);
        setChangedScorePubkeys(null);
        setDroppedBelowCutoffPubkeys(null);
        setClearPubkeys(null);
        this.scorecardsById = scorecardsById;
        this.changedScoreIds = changedScoreIds;
        this.droppedBelowCutoffIds = droppedBelowCutoffIds;
    }

    public String getObserver() {
        return observer;
    }

    /** The Observer's pubkey, the one pubkey on the wire. */
    public void setObserver(String observer) {
        this.observer = observer;
    }

    @JsonProperty("scorecardsById")
    public Map<Integer, ScoreCard> getScorecardsById() {
        return scorecardsById;
    }

    public List<Integer> getChangedScoreIds() {
        return changedScoreIds;
    }

    public List<Integer> getDroppedBelowCutoffIds() {
        return droppedBelowCutoffIds;
    }

    @JsonProperty("writeIds")
    public List<Integer> getWriteIds() {
        return writeIds;
    }

    public void setWriteIds(List<Integer> writeIds) {
        this.writeIds = writeIds;
    }

    @JsonProperty("clearIds")
    public List<Integer> getClearIds() {
        return clearIds;
    }

    public void setClearIds(List<Integer> clearIds) {
        this.clearIds = clearIds;
    }
}
