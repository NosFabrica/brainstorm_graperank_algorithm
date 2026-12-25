package com.nosfabrica.graperank.grape;

import com.nosfabrica.graperank.algorithm.AlgorithmRegistry;
import com.nosfabrica.graperank.algorithm.GrapeRankScoreAlgorithm;
import com.nosfabrica.graperank.algorithm.ScoreAlgorithm;
import com.nosfabrica.graperank.rank.ScoreCard;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static com.nosfabrica.graperank.grape.FollowNetwork.OBSERVER;
import static com.nosfabrica.graperank.grape.FollowNetwork.names;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * `graperank_v2`: GrapeRank with each user's Influence held to the trust that reaches them from the
 * Observer, so accounts that follow each other cannot lift themselves.
 *
 * The ring: the Observer follows PEOPLE, forty of whom follow the whole CROWD and the GATE. The
 * gate follows the crowd too, and two accounts of a ring whose members all follow each other.
 * Nobody else follows the ring.
 */
class GraperankV2Test {

    private static final List<String> PEOPLE = names("person", 400);
    private static final List<String> CROWD = names("crowd", 4000);
    private static final String GATE = "gate";
    private static final int GATE_FOLLOWERS = 40;
    private static final int GATE_FOLLOWS_INTO_THE_RING = 2;

    /** What enters the ring, by hand: the Observer's trust over its follows, a person's over
     * theirs, the gate's over its own. */
    private static final double TRUST_ENTERING = trustEntering();

    private static double trustEntering() {
        double person = 0.85 / PEOPLE.size();
        double gate = GATE_FOLLOWERS * 0.85 * person / (CROWD.size() + 1);
        return GATE_FOLLOWS_INTO_THE_RING * 0.85 * gate / (CROWD.size() + GATE_FOLLOWS_INTO_THE_RING);
    }

    private static FollowNetwork networkWithRing(List<String> ring) {
        FollowNetwork network = new FollowNetwork().follow(OBSERVER, PEOPLE);
        for (String person : PEOPLE.subList(0, GATE_FOLLOWERS)) network.follow(person, CROWD).follow(person, GATE);
        network.follow(GATE, CROWD);
        network.follow(GATE, ring.subList(0, Math.min(ring.size(), GATE_FOLLOWS_INTO_THE_RING)));
        for (String bot : ring) for (String other : ring) if (!bot.equals(other)) network.follow(bot, other);
        return network;
    }

    private static ScoreAlgorithm<?> jacobi() {
        return GrapeRankScoreAlgorithm.jacobi(1);
    }

    private static ScoreAlgorithm<?> v2() {
        return GrapeRankScoreAlgorithm.v2(1);
    }

    private static double lowest(Map<String, ScoreCard> scores, Collection<String> users) {
        return users.stream().mapToDouble(u -> scores.get(u).getInfluence()).min().orElseThrow();
    }

    private static double highest(Map<String, ScoreCard> scores, Collection<String> users) {
        return users.stream().mapToDouble(u -> scores.get(u).getInfluence()).max().orElseThrow();
    }

    private static double total(Map<String, ScoreCard> scores, Collection<String> users) {
        return users.stream().mapToDouble(u -> scores.get(u).getInfluence()).sum();
    }

    private static void assertSameToTheLastBit(PubkeyResult expected, PubkeyResult actual) {
        assertEquals(expected.rounds(), actual.rounds());
        assertEquals(expected.scorecards().keySet(), actual.scorecards().keySet());
        expected.scorecards().forEach((user, card) -> {
            ScoreCard other = actual.scorecards().get(user);
            assertEquals(Double.doubleToLongBits(card.getInfluence()), Double.doubleToLongBits(other.getInfluence()),
                    user + ": " + card.getInfluence() + " vs " + other.getInfluence());
            assertEquals(card.getTrustedFollowers(), other.getTrustedFollowers(), user);
        });
    }

    @Test
    void itIsRegisteredBesideTheOthersAndIsNotTheDefault() {
        AlgorithmRegistry registry = AlgorithmRegistry.standard();
        assertEquals(List.of("graperank", "graperank_jacobi", "graperank_v2"), registry.names());
        assertEquals(1, registry.resolve("graperank_v2").revision());
        assertEquals("graperank", registry.resolve(null).name());
    }

    @Test
    void itTakesGraperanksParamsAndInputs() {
        ScoreAlgorithm<?> graperank = AlgorithmRegistry.standard().resolve("graperank");
        ScoreAlgorithm<?> v2 = AlgorithmRegistry.standard().resolve("graperank_v2");
        assertEquals(graperank.defaultParams(), v2.defaultParams());
        assertEquals(graperank.requiredParams(), v2.requiredParams());
        assertEquals(graperank.declaration(), v2.declaration());
    }

    @Test
    void aRingLiftsItselfToTheTopWithoutTheCeilingAndStaysTinyWithIt() {
        List<String> ring = names("bot", 200);
        FollowNetwork network = networkWithRing(ring);

        Map<String, ScoreCard> before = network.scores(jacobi());
        Map<String, ScoreCard> after = network.scores(v2());

        double gate = before.get(GATE).getInfluence();
        assertTrue(gate > 0.1 && gate < 0.6, "the gate has a middling Influence: " + gate);
        assertTrue(lowest(before, ring) > 0.9, "without the ceiling: " + lowest(before, ring));
        assertTrue(highest(after, ring) < Constants.DEFAULT_CUTOFF_OF_VALID_USER, "with it: " + highest(after, ring));
        assertEquals(gate, after.get(GATE).getInfluence(), "the gate itself is not held down");
    }

    @ParameterizedTest
    @ValueSource(ints = {100, 200, 400})
    void aLargerRingHasNoMoreInfluenceToShare(int size) {
        List<String> ring = names("bot", size);
        // What enters goes round, 0.85 of it each time: 1 / 0.15 of it in all.
        double most = TRUST_ENTERING / 0.15 / TrustCeiling.DEFAULT_UNIT;

        double total = total(networkWithRing(ring).scores(v2()), ring);

        assertTrue(total > 0 && total <= most * (1 + 1e-9), size + " bots hold " + total + ", at most " + most);
        assertTrue(total(networkWithRing(ring).scores(jacobi()), ring) > 10 * most, "the ring does pass it without the ceiling");
    }

    /** The golden graphs are too well connected for the ceiling to bind, so what it gives is held
     * here: a bot the gate does not follow has 0.85 of what the others hold, over the bots each
     * follows. */
    @Test
    void aBotInsideTheRingHasItsShareOfWhatTheRingHolds() {
        List<String> ring = names("bot", 100);
        double follows = ring.size() - 1;
        double expected = 0.85 * TRUST_ENTERING / 0.15 / (follows + 0.85) / 3e-7;
        // The pass stops with this much trust still moving, of which 0.85 / 0.15 would yet arrive,
        // spread over the ring.
        double yetToArrive = TrustCeiling.SETTLED * 0.85 / 0.15 / follows / 3e-7;

        Map<String, ScoreCard> scores = networkWithRing(ring).scores(v2());

        for (String bot : ring.subList(GATE_FOLLOWS_INTO_THE_RING, ring.size())) {
            double influence = scores.get(bot).getInfluence();
            assertTrue(influence <= expected * (1 + 1e-9) && influence >= expected - yetToArrive,
                    bot + ": " + influence + ", expected " + expected);
        }
    }

    /** One account follows a hundred others, with a unit at which they are held to the ceiling. */
    @Test
    void whoAPenalisedAccountFollowsHasAReducedCeiling() {
        List<String> followed = names("followed", 100);
        ScoreAlgorithm<?> algorithm = GrapeRankScoreAlgorithm.v2(1, 3.0);
        double ceiling = 0.85 * 0.85 / followed.size() / 3.0;

        FollowNetwork network = new FollowNetwork().follow(OBSERVER, "suspect").follow("suspect", followed);
        assertEquals(ceiling, network.scores(algorithm).get(followed.get(0)).getInfluence(), 1e-9);

        network.nip05("suspect", "NOT_LISTED");
        assertEquals(ceiling / 2, network.scores(algorithm).get(followed.get(0)).getInfluence(), 1e-9);
    }

    @Test
    void theCeilingUnitDecidesHowMuchAReachedTrustAllows() {
        List<String> ring = names("bot", 200);
        FollowNetwork network = networkWithRing(ring);

        double total = total(network.scores(GrapeRankScoreAlgorithm.v2(1, 1e-6)), ring);

        assertTrue(total > 0 && total <= TRUST_ENTERING / 0.15 / 1e-6, "" + total);
        assertTrue(total < total(network.scores(v2()), ring));
    }

    @Test
    void aRingsFollowsDoNotLiftARealUser() {
        List<String> ring = names("bot", 200);
        String real = "real-user";
        String theirFollower = PEOPLE.get(PEOPLE.size() - 1);
        FollowNetwork without = networkWithRing(ring).follow(theirFollower, real);
        FollowNetwork with = networkWithRing(ring).follow(theirFollower, real);
        for (String bot : ring) with.follow(bot, real);

        double alone = without.scores(v2()).get(real).getInfluence();
        assertTrue(alone > 0);
        assertTrue(with.scores(jacobi()).get(real).getInfluence() > alone + 0.5, "the ring lifts them without the ceiling");
        assertEquals(alone, with.scores(v2()).get(real).getInfluence(), 0.01, "less than a rank");
    }

    /** Nobody here is short of trust, so the ceiling binds nowhere. */
    @Test
    void anOrdinaryWellFollowedNetworkScoresAsWithoutTheCeiling() {
        Random random = new Random(5);
        List<String> users = names("user", 1500);
        FollowNetwork network = new FollowNetwork().follow(OBSERVER, users.subList(0, 60));
        for (String user : users) {
            int follows = 60 + random.nextInt(80);
            for (int k = 0; k < follows; k++) {
                String other = users.get(random.nextInt(users.size()));
                if (!other.equals(user)) network.follow(user, other);
            }
            if (random.nextDouble() < 0.1) network.mute(user, users.get(random.nextInt(users.size())));
        }
        users.subList(0, 20).forEach(user -> network.nip05(user, "NOT_LISTED"));

        PubkeyResult before = network.result(jacobi(), List.of(users.get(9)), List.of(users.get(8)));

        assertTrue(before.scorecards().values().stream().filter(c -> c.getInfluence() > 0.5).count() > 500);
        // It runs on until the smallest scores settle too, so not to the last bit.
        PubkeyResult after = network.result(v2(), List.of(users.get(9)), List.of(users.get(8)));
        before.scorecards().forEach((user, card) ->
                assertEquals(card.getInfluence(), after.scorecards().get(user).getInfluence(), 5e-4, user));
    }

    /** A unit so large that every ceiling is all but 0. */
    @Test
    void theObserverAndTheKeysTheyDesignatedAreNotHeldToTheCeiling() {
        FollowNetwork network = new FollowNetwork().follow(OBSERVER, List.of("alice", "bob"))
                .designate(OBSERVER, "own-signer");
        ScoreAlgorithm<?> strict = GrapeRankScoreAlgorithm.v2(1, 1e6);

        Map<String, ScoreCard> scores = network.result(strict, List.of("alice", "unreached"), List.of()).scorecards();

        assertEquals(1.0, scores.get(OBSERVER).getInfluence());
        for (String designated : List.of("alice", "unreached", "own-signer")) {
            assertEquals(Constants.DESIGNATED_KEY_INFLUENCE, scores.get(designated).getInfluence(), designated);
        }
        assertTrue(scores.get("bob").getInfluence() < 1e-6, "everyone else is");
    }

    @Test
    void aKeyReachedOnlyThroughSomeoneElsesDesignationIsScored() {
        FollowNetwork network = new FollowNetwork().follow(OBSERVER, "alice").designate("alice", "her-signer");

        ScoreCard signer = network.scores(v2()).get("her-signer");

        assertTrue(signer.getInfluence() > 0);
        assertEquals(Constants.UNREACHABLE_HOPS, signer.getHops());
        assertEquals(network.scores(jacobi()).get("her-signer").getInfluence(), signer.getInfluence());
    }

    @Test
    void aCompromisedGateLetsNothingIntoTheRing() {
        List<String> ring = names("bot", 50);

        Map<String, ScoreCard> scores = networkWithRing(ring).result(v2(), List.of(), List.of(GATE)).scorecards();

        assertEquals(0.0, scores.get(GATE).getInfluence());
        assertEquals(0.0, highest(scores, ring));
    }

    @Test
    void anObserverWithNoFollowsScoresOnlyTheKeysTheyDesignated() {
        PubkeyResult nobody = new FollowNetwork().result(v2(), List.of(), List.of());
        PubkeyResult designatedOnly = new FollowNetwork().result(v2(), List.of("signer"), List.of());

        assertFalse(nobody.success());
        assertFalse(designatedOnly.success());
        assertEquals(Constants.DESIGNATED_KEY_INFLUENCE, designatedOnly.scorecards().get("signer").getInfluence());
    }

    /** Several row ranges to a round, with a ring for the ceiling to bind on. */
    @Test
    void spreadOverThreadsItGivesTheSameScoresAsOnOne() {
        FollowNetwork network = networkWithRing(names("bot", 200));
        PubkeyResult onOne = network.result(v2(), List.of(), List.of());

        for (int threads : new int[] {2, 4, 7}) {
            ScoreAlgorithm<?> spread = GrapeRankScoreAlgorithm.v2(threads);
            for (int run = 0; run < 3; run++) assertSameToTheLastBit(onOne, network.result(spread, List.of(), List.of()));
        }
    }

    /** A ring one follow lets in, by an account the Observer trusts enough that no ceiling holds
     * it. It starts so slowly that no Influence moves by the loop-break delta in an early round. */
    @Test
    void whetherAGroupTakesOffDoesNotDependOnUnrelatedAccounts() {
        List<String> people = names("friend", 50);
        List<String> ring = names("bot", 300);
        FollowNetwork alone = new FollowNetwork().follow(OBSERVER, people).follow(people.get(0), ring.get(0));
        FollowNetwork besideOthers = new FollowNetwork().follow(OBSERVER, people).follow(people.get(0), ring.get(0));
        for (String bot : ring) {
            List<String> others = ring.stream().filter(b -> !b.equals(bot)).toList();
            alone.follow(bot, others);
            besideOthers.follow(bot, others);
        }
        for (String friend : people.subList(1, 50)) besideOthers.follow(friend, "stranger");
        for (int k = 0; k < 3; k++) besideOthers.follow(k == 0 ? "stranger" : "far" + (k - 1), "far" + k);

        double expected = besideOthers.scores(v2()).get(ring.get(7)).getInfluence();
        assertEquals(expected, alone.scores(v2()).get(ring.get(7)).getInfluence(), 1e-3);
        assertTrue(expected > 0.9, "the ceiling is not what decides here");
    }

    /** With a unit at which those followed are held to the ceiling, and no one else is. */
    @Test
    void aMuteLowersTheMutedAccountsScoreAndNotTheCeilingOfWhoItFollows() {
        List<String> people = names("friend", 20);
        String muted = people.get(0);
        List<String> followed = names("followed", 100);
        ScoreAlgorithm<?> algorithm = GrapeRankScoreAlgorithm.v2(1, 0.1);
        double ceiling = 0.85 * 0.85 / people.size() / followed.size() / 0.1;
        FollowNetwork network = new FollowNetwork().follow(OBSERVER, people).follow(muted, followed);
        Map<String, ScoreCard> before = network.scores(algorithm);

        network.mute(people.get(1), muted);
        Map<String, ScoreCard> after = network.scores(algorithm);

        assertTrue(after.get(muted).getInfluence() < before.get(muted).getInfluence());
        assertEquals(ceiling, before.get(followed.get(0)).getInfluence(), 1e-9);
        assertEquals(ceiling, after.get(followed.get(0)).getInfluence(), 1e-9);

        // Muted more, its follow weighs too little to reach that ceiling.
        for (String friend : people.subList(2, 6)) network.mute(friend, muted);
        double least = network.scores(algorithm).get(followed.get(0)).getInfluence();
        assertTrue(least > 0 && least < ceiling, "" + least);
    }

    /** One account the Observer follows lets in sixty that all mute each other. */
    @Test
    @Timeout(20)
    void accountsThatMuteEachOtherCannotKeepARunFromEnding() {
        List<String> muters = names("muter", 60);
        FollowNetwork network = new FollowNetwork().follow(OBSERVER, List.of("alice", "bob")).follow("alice", muters);
        for (String muter : muters) for (String other : muters) if (!other.equals(muter)) network.mute(muter, other);

        for (ScoreAlgorithm<?> algorithm : List.of(jacobi(), v2())) {
            PubkeyResult result = network.result(algorithm, List.of(), List.of());
            assertTrue(result.success());
            assertEquals(network.scores(jacobi()).get("bob").getInfluence(), result.scorecards().get("alice").getInfluence());
            assertEquals(0.0, highest(result.scorecards(), muters));
        }
    }

    @Test
    void theCeilingNeedsASynchronousSweep() {
        assertThrows(IllegalArgumentException.class, () -> new GrapeRankAlgorithm(null, null, Sweep.IN_PLACE,
                new TrustCeiling(TrustCeiling.DEFAULT_PASSED_ON, TrustCeiling.DEFAULT_UNIT)));
    }

    @Test
    void itUsesEveryCoreUnlessTold() {
        assertEquals(Runtime.getRuntime().availableProcessors(), GrapeRankScoreAlgorithm.v2().threads());
    }
}
