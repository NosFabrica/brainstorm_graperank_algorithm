# Adding a score algorithm

How to add a way of scoring an Observer's network without touching the pipeline around it. The
worker runs the algorithm; brainstorm_server holds a matching declaration
(its `docs/adding-a-score-algorithm.md`). The two are linked by the algorithm's name only.

## 1. Name and revision

- **Name**: unique, lower case, never reused: `graperank`, `graperank_jacobi`, `graperank_v2`.
  It is what a run's queue message, its result and its row name.
- **Revision**: an integer that starts at 1 and goes up **only when scores can change**. A
  refactor or a removed dead field is not a revision.
- **New name or new revision?** A new revision replaces the algorithm for everyone on it. A new
  name is registered beside it, and Observers are moved onto it one by one. Use a new name when
  the old behaviour must keep running.

## 2. Write it

Implement `algorithm.ScoreAlgorithm<P>`, where `P` is your params type:

| Method | What it gives |
|---|---|
| `name()`, `revision()` | As above. |
| `declaration()` | What it reads and what it gives back (section 3). |
| `requiredParams()`, `defaultParams()` | The params a run must send, and a full set to fall back on. |
| `parseParams(payload)` | Your params, or `IllegalArgumentException` when the payload is absent or a required one is missing. |
| `run(request, params, context)` | The scores (section 4). |
| `verifiedLine(params)` | The Influence a user must be above for the tier bands to apply. |

`run` gets a `RunRequest` (the Observer, the keys they designated, the keys the server marks
compromised, all by User id) and a `RunContext` (the graph and the stored scores). It returns a
`ScoredRun`.

Register it in `AlgorithmRegistry.standard()`. Nothing is discovered at run time.

## 3. The declaration

`Declaration` is checked, not trusted: the contract tests hold an algorithm to it.

| Field | Meaning | What the pipeline does with it |
|---|---|---|
| `inputs` | The `Input`s it reads: `follow-walk`, `incoming-relationships`, `designations`, `nip05-status`, `stored-scores`. | A run hands it only those; reading another fails the run. A worker that cannot provide one does not start. |
| `honoursDesignations` | The Observer's designated keys are scored whether or not the walk reaches them. | If false, the run is not handed them. |
| `extras` | The counts on each Scorecard beyond Influence and hops, by name. | A run lacking one fails. The result messages carry these and no others. |
| `flaggedReporters` | How many trusted reporters flag a user at or below the verified line. | Used for the run's tier counts. Null flags nobody. |

**Compromised keys are not a choice.** Every run is handed the keys the server marks compromised.
Hold each at Influence 0 and let nothing it rates count. A run that gives one any Influence fails,
and the server publishes each at rank 0 whatever arrived.

Tiers themselves are not yours to declare: the names and bands are the same for every algorithm.

### Adding an input

1. A new value in `db.Input`.
2. The read on `db.WorkerGraph` (or a new store), with an adapter in every graph that can provide
   it, and its name in that graph's `INPUTS`.
3. The guard in `algorithm.DeclaredGraph`.
4. Declare it.

## 4. What a run returns

A `ScoredRun` holding `Scorecards`: columns, one row per user, in the order you scored them.

- **Every algorithm**: the User id, **Influence within 0..1**, and hops (999 for a user the follow
  walk does not reach).
- **Extras**: one `int` column per declared name, added with `withExtra(name, column)`.
- An Influence outside 0..1, or a declared extra you did not return, fails the run before anything
  is sent.

`graperank`'s extras are `trusted_followers`, `trusted_reporters` and `trusted_muters`. The server
stores the first and publishes all three as the `followers`, `reporters` and `muters` tags of a
Trusted Assertion.

## 5. What you do not write

After any algorithm, `algorithm.PostRun` works out, against what the Observer's last run stored:

- which scores to publish again (the two-decimal rounded value moved, or crossed the publish cutoff);
- which Scorecards to store (above the persist floor and different from what is stored);
- which stored ones to clear (at or below the floor).

The stored scores are read once per run, whether or not you declare them. Also not yours: the tier
counts, the three result messages, the queue lanes (shared by every algorithm), the job lease.

If you read stored scores to hold values steady (GrapeRank's dead zone), that is part of your
algorithm, and it applies whichever algorithm stored them.

## 6. Tests it must pass

- **`AlgorithmContractTest`** runs over every registered algorithm: default params accepted, a
  run with no params or a missing required one refused, every Influence within 0..1, the same
  input giving the same scores to the last bit, exactly the declared extras returned, a
  compromised key held at 0, and a designated key scored when the declaration says so.
- **`GoldenScoresTest`** scores three fixed graphs and compares with what is checked in under
  `src/test/resources/golden/<name>@<revision>/`. A new algorithm, or a raised revision, has none:
  record them once with `-Dgolden.write=true`, in the same change. A score that moves without the
  revision going up fails the build.
- Its own tests for what makes it different.

Run them: `mvn test` (or the same in the `maven:3.9.9-eclipse-temurin-21` image).

To see it beside `graperank` on real data, read-only: `LocalRunComparison` with `COMPARE_JACOBI=1`
shows the pattern (rounds, largest Influence difference, ranks changed, verified flips).

## 7. A small algorithm

Everyone the Observer reaches, at an Influence that falls with distance, compromised keys at 0.
It reads the follow walk and gives no extras. It is `src/test/java/.../algorithm/ByDistance.java`, and the contract tests
run over it.

```java
public final class ByDistance implements ScoreAlgorithm<Void> {
    public String name() { return "by_distance"; }
    public int revision() { return 1; }
    public Declaration declaration() {
        return new Declaration(false, Set.of(Input.FOLLOW_WALK), List.of(), null);
    }
    public Set<String> requiredParams() { return Set.of(); }
    public ObjectNode defaultParams() { return JsonNodeFactory.instance.objectNode(); }
    public Void parseParams(JsonNode payload) {
        if (payload == null || payload.isNull()) throw new IllegalArgumentException("params missing");
        return null;
    }
    public ScoredRun run(RunRequest request, Void params, RunContext context) {
        Walk walk = context.graph().walk(request.observer());
        int n = walk.ids().length;
        int[] ids = new int[n + 1];
        double[] influence = new double[n + 1];
        int[] hops = new int[n + 1];
        ids[0] = request.observer();
        influence[0] = 1.0;
        for (int i = 0; i < n; i++) {
            ids[i + 1] = walk.ids()[i];
            hops[i + 1] = walk.hops()[i];
            // A compromised key is held at 0. Nobody rates anybody here, so that is all of it.
            influence[i + 1] = request.compromised().contains(walk.ids()[i]) ? 0.0 : 1.0 / (1 + walk.hops()[i]);
        }
        return new ScoredRun(new Scorecards(ids, influence, hops), 0, n > 0, null);
    }
    public double verifiedLine(Void params) { return 0.02; }
}
```

## 8. The server side, and rollout

1. Declare it on the server under the same name, with the same extras and flagged rule. A result
   naming an algorithm the server has no declaration of fails its stage.
2. Deploy server and worker together, with the result queues drained.
3. Registered and declared, nobody is on it. An Observer's algorithm is the `score_algorithm` on
   their account row; each run snapshots it and its result records the revision that scored it.
4. Before moving a real Observer: check who reads the tags the new algorithm does not publish.
