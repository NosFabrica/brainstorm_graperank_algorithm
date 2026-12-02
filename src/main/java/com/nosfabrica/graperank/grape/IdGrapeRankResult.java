package com.nosfabrica.graperank.grape;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.nosfabrica.graperank.rank.ScoreCard;

import java.util.List;
import java.util.Map;

/**
 * A run's result, users named by User id. The Observer's pubkey is carried once; each Scorecard
 * is keyed by the Observee's id and names no one. The server turns it back into
 * [GrapeRankResult]'s shape when it reads the message.
 *
 * Its field names differ from [GrapeRankResult]'s on purpose (`scorecardsById`, `…Ids`): the
 * server tells the two apart by them, and an id is never read as a pubkey.
 */
public class IdGrapeRankResult extends GrapeRankResult {

    private String observer;
    private final Map<Integer, ScoreCard> scorecardsById;
    private final List<Integer> changedScoreIds;
    private final List<Integer> droppedBelowCutoffIds;
    private List<Integer> neo4jWriteIds;
    private List<Integer> neo4jClearIds;

    public IdGrapeRankResult(Map<Integer, ScoreCard> scorecardsById, Integer rounds, double durationSeconds,
                             boolean success, List<Integer> changedScoreIds, List<Integer> droppedBelowCutoffIds,
                             GrapeRankError error) {
        super(null, rounds, durationSeconds, success, error);
        setChangedScorePubkeys(null);
        setDroppedBelowCutoffPubkeys(null);
        setNeo4jClearPubkeys(null);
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

    @JsonProperty("neo4jWriteIds")
    public List<Integer> getNeo4jWriteIds() {
        return neo4jWriteIds;
    }

    public void setNeo4jWriteIds(List<Integer> neo4jWriteIds) {
        this.neo4jWriteIds = neo4jWriteIds;
    }

    @JsonProperty("neo4jClearIds")
    public List<Integer> getNeo4jClearIds() {
        return neo4jClearIds;
    }

    public void setNeo4jClearIds(List<Integer> neo4jClearIds) {
        this.neo4jClearIds = neo4jClearIds;
    }
}
