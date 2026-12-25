# Brainstorm Graperank Algorithm in Java

Build

```sh
docker build -t graperank .
```

Running

```sh
docker run -d -e REDIS_HOST=host.docker.internal   -e REDIS_PORT=6379  -e NEO4J_URL=neo4j://host.docker.internal:7687 -e  NEO4J_USERNAME=neo4j -e NEO4J_PASSWORD=password  graperank 
```

## Where a run reads from

A run reads the graph by User id through a `WorkerGraph`: the graph snapshot when one is available,
else Neo4j (`GraphChoice`; an admin request can name one with `worker_graph`). Either way:

1. The follow walk gives each reached user's `user_id` and distance.
2. Follows, mutes, reports and designations come from the same graph.
3. NIP-05 statuses: only the penalised ones are read. The snapshot reads them in its own node scan;
   the Neo4j path in one query through the `nostr_user_nip05_status` index the server creates.
4. Stored Scorecards come from the Scorecard database (`PostgresHelper`, `WHERE observer_id = ?`,
   one range, no join). The five `SCORECARD_DB_*` settings are required; without them the worker
   refuses to start.

Each result queue gets its own message, holding only what its consumer acts on (`ResultMessages`).
All carry `observer` (the one pubkey) and `success`; everyone else is named by User id, and
`scorecardsById` cards carry no `observer`, `observee` or `context`.

| Queue | Carries |
|---|---|
| `run:summary` | `countValues` (tier counts, `TierCounts`), `rounds`, `duration_seconds`, `error` |
| `run:assertions` | cards at or near `publishCutoff` and up, `changedScoreIds` |
| `run:scorecards` | cards to store (the changed ones, or every one above the persist floor when the request has `full_scores`: `fullScores`), `clearIds` |

A run that failed sends one inline message, to `run:summary` only.

## Algorithms and their inputs

Adding one: [docs/adding-an-algorithm.md](docs/adding-an-algorithm.md).

The worker runs an algorithm it finds in `AlgorithmRegistry` by name: `graperank`, which a
run that names none gets, `graperank_jacobi` and `graperank_v2`. An algorithm is a `ScoreAlgorithm`: a unique name, a revision
that goes up only when scores can change, its params, and a `Declaration` of what it uses.

- **Which algorithm a request gets.** The request's `algorithm` names it; one that names none
  (an older server) gets `graperank`. Its params come from `params`, else from
  `graperank_params`. The run's summary names the algorithm and its revision.
- **What a Scorecard carries.** Every algorithm gives Influence and hops; the counts beyond them
  are its extras, declared by name (`graperank`: `trusted_followers`, `trusted_reporters`,
  `trusted_muters`). A run's Scorecards are columns (`Scorecards`), not one object per user. A run
  that lacks a declared extra, or has an Influence outside 0..1, fails before anything is sent.
  `run:assertions` and `run:scorecards` name the algorithm, its revision and the extras, and each
  card carries hops, Influence and those extras; brainstorm_server refuses a message that lacks an
  extra its own declaration of the algorithm lists. `run:assertions` holds a card per user;
  `run:scorecards` holds the scores as one array per field (`columns`: `ids`, `influence`, `hops`,
  each extra), which the server writes by User id.
- **Stored scores a run no longer reaches.** After any algorithm the worker names the stored
  scores for users it did not score at all (`unreachedIds` on `run:scorecards`) and how fresh its
  graph was (`graphAsOf`: now for the live graph, the build time for a snapshot). The server clears
  them only when that is no older than the Observer's last write. A run that reached nobody, or
  that did not read every stored score, names none.
- **Tiers** are the same for every algorithm. The one part an algorithm declares is its flagged
  rule: how many trusted reporters flag a user at or below the verified line (`graperank`: 2;
  none declared flags nobody). The run's tier counts use it; the server declares the same rule.
- **`graperank_jacobi`** is GrapeRank with synchronous rounds: every user's Influence comes from
  the round before, so the order users are held in moves no score beyond rounding, and a round is
  spread over every core the JVM may use (`availableProcessors`). Same inputs and params as
  `graperank`; about twice the rounds. Users who mute each other can swing between two Influences
  for good, all high and then all muted: the run then ends and gives each user the lower of the two.
  Registered, and no Observer is on it.
- **`graperank_v2`** is `graperank_jacobi` with a ceiling on each user's Influence: the trust that
  reaches them from the Observer (`TrustCeiling`). Before scoring, the Observer's 1.0 of trust is
  passed along follows and designations, each account handing on 0.85 of its own divided among
  everyone it follows; `1e-7` of trust allows an Influence of 1.0. Accounts that all follow each
  other can share what enters from outside but not add to it, so a ring cannot lift itself. Mutes
  and reports count in a user's own score, with the same weights as in `graperank`, and not in the
  trust passed on. A follow of oneself carries no trust. The run goes on
  until the smallest scores settle too, so whether a group takes off does not depend on others. The
  Observer and the keys they designated are exempt. Same inputs and params. Registered, and no
  Observer is on it.
- **Lanes are shared.** Every algorithm's requests go through the same lanes, and every worker
  runs every algorithm in the registry. A request for one this worker does not have (an older
  worker) fails with `UNKNOWN_ALGORITHM`.
- **Inputs.** An algorithm declares the `Input`s it reads (`follow-walk`, `incoming-relationships`,
  `designations`, `nip05-status`, `stored-scores`). A run hands it only those: reading another one
  fails the run. At startup the worker checks every algorithm against the inputs each graph it can
  open provides (`WorkerInputs`), and does not start if one is missing.
- **Adding an input:** a new `Input`; the read on `WorkerGraph` (or a new store) with an adapter in
  every graph that can provide it, and its name in that graph's `INPUTS`; the guard in
  `DeclaredGraph`. An algorithm then declares it.
- **After any algorithm** the worker works out what to publish again, store and clear against
  the Observer's stored scores (`PostRun`): an algorithm only scores. Those stored scores are
  read once per run and kept (`RememberedScores`), for the algorithm and for that step.
- **Designated and compromised keys** come with the request. An algorithm that declares it does
  not honour designations is not handed the designated keys. Compromised keys are not a choice:
  every algorithm is handed them and must hold each at Influence 0; a run that scores one above
  0 fails.
- **Tests every algorithm passes:** `AlgorithmContractTest`, and `GoldenScoresTest`, which keeps
  each algorithm's scores on three fixed graphs under `src/test/resources/golden/<name>@<revision>/`.
  After a change meant to move scores, raise `revision()` and run the tests once with
  `-Dgolden.write=true`, in the same change.

## Adding a new GrapeRank param

Python (`brainstorm_server`) is the source of truth for preset values. Changes touch both repos — see the full checklist in [`brainstorm_server/README.md`](../brainstorm_server/README.md#adding--removing-a-graperank-preset-param).

On the Java side:
- `src/main/java/.../grape/GrapeRankParams.java` — add `@JsonProperty(required = true) double newField` (camelCase, matches Python).
- `src/main/java/.../grape/Constants.java` — add default + include it in `DEFAULT_PARAMS`.
- Wire into the algorithm.

Missing required fields in the Redis payload throw at `Main.resolveParams`; the request is pushed back with `success: false` and the Python server marks it `FAILED`.

## How a run is held in memory (`ScoreGraph`)

A run scores ~250k users over ~12M ratings, ~40 rounds. To keep that fast and small:

- **Int ids.** Each pubkey gets an index `0..n-1` once; everything after works on ints, not pubkey strings.
- **SoA (struct of arrays).** Instead of one `ScoreCard` object per user, each field is its own array:
  `influence[i]`, `confidence[i]`, `hops[i]`, … for user `i`. `ScoreCard`s are only built at the end for the JSON.
- **CSR (compressed sparse rows).** The incoming ratings of user `i` sit in `src[off[i] .. off[i+1])`
  (rater ids), with `ratingConfidence[]` / `rating[]` at the same positions. Followers, muters and
  reporters (for the trusted counts) use the same layout.
- **Pinned users** — the Observer, their designated (kind-10040) keys, and the key that signs their
  zap receipts (`zaps_via:<observer>`, read even when the follow walk returns nothing) — are seeded
  once and never recomputed (`pinned[i]`).
- **Designations** — everyone else's kind-10040 keys and NIP-57 zap signers, read from the forward
  `designates:<pubkey>` and `zaps_via:<pubkey>` sets (the latter written by brainstorm_profile_resolver)
  for every reachable user before the graph is built — are one more rating kind (`DESIGNATE`): rating
  `DESIGNATION_RATING` (0.95) at follow confidence, appended after each ratee's follows, mutes and
  reports. A designated key joins the run even when no follow reaches it (hops `UNREACHABLE_HOPS`).

- **NIP-05 penalties** (brainstorm_server ADR 0006) — `factor[i]` multiplies each computed Influence
  inside the sweep: 0 for a confirmed impersonation (the domain gives the user's claimed name to another
  key), 0.5 for a claim the domain does not back, 1 for everyone else. Inside the sweep, not on the
  published number, so what a penalised user passes to the people they follow shrinks with it. Statuses
  (`nip05_status`, written by brainstorm_profile_resolver) come from the snapshot's node scan, or on the
  Neo4j path from one indexed read of every penalised user. Pinned users are never penalised.

- **Compromised keys** — the calc request's `compromised_pubkeys` (brainstorm_server's
  `compromised_pubkey` table, read when the run is queued) are held at Influence 0 from the first
  sweep (`ScoreGraph.compromise`): factor 0, so nothing they rate — follows, mutes, reports,
  designations — carries weight, and they count toward nobody's trusted followers, muters or
  reporters. Unlike a NIP-05 penalty this overrides a designation pin: whoever holds the key now is
  not who the Observer designated. A run whose Observer is on the list is refused
  (`COMPROMISED_OBSERVER`): its perspective is whoever holds the key now. brainstorm_server also cuts
  the key's own follows, mutes, reports and designations from Neo4j and Redis when it is marked, so
  the follow walk stops at it. A request without the field (an older server) zeroes nothing; a
  malformed one zeroes nothing and is logged.

The loop updates Influence in place, so the order users are visited in, and the order of each user's
ratings (follows → mutes → reports), change the result. Keep both as they are, or
`GrapeRankEquivalenceTest` fails.
