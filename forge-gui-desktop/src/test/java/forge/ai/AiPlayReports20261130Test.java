package forge.ai;

import java.util.List;

import org.testng.AssertJUnit;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

import forge.game.Game;
import forge.game.ability.ApiType;
import forge.game.card.Card;
import forge.game.card.CardCollectionView;
import forge.game.card.CounterEnumType;
import forge.game.combat.Combat;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;

/** AI misplays reported from play on 2026-11-30, each set up the way it happened. */
public class AiPlayReports20261130Test extends AITest {
    private static final int LONG_TIMEOUT_MS = 240_000;

    private Game game;
    private Player ai;
    private Player opp;

    @DataProvider(name = "modes")
    public Object[][] modes() {
        return new Object[][] { { false }, { true } };
    }

    private void setUp(final boolean flatMc) {
        game = initAndCreateGame();
        game.AI_FLAT_MONTE_CARLO = flatMc;
        game.AI_FLAT_MONTE_CARLO_MAX = flatMc;
        game.AI_TIMEOUT = 20;
        ai = game.getPlayers().get(1);
        opp = game.getPlayers().get(0);
        ai.setTeam(0);
        opp.setTeam(1);
        for (int i = 0; i < 10; i++) {
            addCardToZone("Forest", ai, ZoneType.Library);
            addCardToZone("Plains", opp, ZoneType.Library);
        }
    }

    private Card ready(final String name, final Player owner) {
        final Card c = addCard(name, owner);
        c.setSickness(false);
        return c;
    }

    private SpellAbility nextPlay() {
        final AiController brain = ((PlayerControllerAi) ai.getController()).getAi();
        final List<SpellAbility> plays = brain.chooseSpellAbilityToPlay();
        return plays == null || plays.isEmpty() ? null : plays.get(0);
    }

    // ------------------------------------------------------------------------------------------ Gigantomancer

    // five 7/7s (Gigantomancer) all went at a 4-loyalty planeswalker, none at the player: the opponent needs its blockers
    // to survive the ones aimed at it, so one or two are enough for the planeswalker
    @Test
    public void testHugeAttackersDoNotAllPileOntoAPlaneswalker() {
        setUp(false);
        opp.setLife(40, null); // three unblocked Brontodons don't kill: no all-out assault
        for (int i = 0; i < 5; i++) {
            ready("Ancient Brontodon", ai);
        }
        ready("Grizzly Bears", opp);
        ready("Grizzly Bears", opp);
        final Card ajani = ready("Ajani Goldmane", opp);
        ajani.setCounters(CounterEnumType.LOYALTY, 4);
        game.getPhaseHandler().devModeSet(PhaseType.COMBAT_DECLARE_ATTACKERS, ai, false);
        game.getAction().checkStateEffects(true);
        final Combat combat = new Combat(ai);
        new AiAttackController(ai).declareAttackers(combat);
        final int atAjani = combat.getAttackersOf(ajani).size();
        final int atOpp = combat.getAttackersOf(opp).size();
        AssertJUnit.assertTrue("at Ajani " + atAjani + ", at the player " + atOpp, atAjani >= 1 && atOpp >= 3);
    }

    // ------------------------------------------------------------------------------------------ the race to an empty library

    // a 60-card deck drew every extra card it could and decked out against a 40-card deck with two cards left
    private SpellAbility divination(final int aiLibrary, final int oppLibrary) {
        game = initAndCreateGame();
        game.AI_FLAT_MONTE_CARLO = false;
        game.AI_FLAT_MONTE_CARLO_MAX = false;
        ai = game.getPlayers().get(1);
        opp = game.getPlayers().get(0);
        ai.setTeam(0);
        opp.setTeam(1);
        for (int i = 0; i < aiLibrary; i++) {
            addCardToZone("Island", ai, ZoneType.Library);
        }
        for (int i = 0; i < oppLibrary; i++) {
            addCardToZone("Plains", opp, ZoneType.Library);
        }
        for (int i = 0; i < 3; i++) {
            ready("Island", ai);
        }
        final Card divination = addCardToZone("Divination", ai, ZoneType.Hand);
        game.getPhaseHandler().devModeSet(PhaseType.MAIN2, ai, false);
        game.getAction().checkStateEffects(true);
        final SpellAbility sa = divination.getFirstSpellAbility();
        sa.setActivatingPlayer(ai);
        return sa;
    }

    @Test
    public void testNoExtraDrawsThatLoseTheDeckRace() {
        // after the AI's draw step the opponent draws next: 10 cards against 9 wins the race, 8 against 9 loses it
        divination(10, 9);
        AssertJUnit.assertFalse("one card keeps the race", forge.ai.simulation.DeckRaceGuard.losesRace(ai, 1));
        AssertJUnit.assertTrue("two cards lose it", forge.ai.simulation.DeckRaceGuard.losesRace(ai, 2));
        final SpellAbility sa = divination(10, 9);
        AssertJUnit.assertNotSame(AiPlayDecision.WillPlay, ((PlayerControllerAi) ai.getController()).getAi().canPlaySa(sa));
    }

    @Test
    public void testExtraDrawsWhileTheOpponentIsFarFromDecking() {
        final SpellAbility sa = divination(10, 20);
        AssertJUnit.assertFalse(forge.ai.simulation.DeckRaceGuard.losesRace(ai, 2));
        AssertJUnit.assertEquals(AiPlayDecision.WillPlay, ((PlayerControllerAi) ai.getController()).getAi().canPlaySa(sa));
    }

    // ------------------------------------------------------------------------------------------ Nissa, Genesis Mage

    // the +2 activated before any mana was spent: with every land untapped there is nothing to untap
    @Test
    public void testNissaWithEveryLandUntappedTargetsNone() {
        setUp(false);
        for (int i = 0; i < 4; i++) {
            ready("Forest", ai);
        }
        final Card nissa = ready("Nissa, Genesis Mage", ai);
        nissa.setCounters(CounterEnumType.LOYALTY, 5);
        game.getPhaseHandler().devModeSet(PhaseType.MAIN1, ai, false);
        game.getAction().checkStateEffects(true);
        final SpellAbility plus = nissa.getSpellAbilities().stream()
                .filter(sa -> sa.isActivatedAbility() && sa.getApi() == ApiType.Untap).findFirst().orElseThrow();
        plus.setActivatingPlayer(ai);
        AssertJUnit.assertTrue(ComputerUtil.handlePlayingSpellAbility(ai, plus, null));
        AssertJUnit.assertTrue("untapped lands targeted: " + plus.getSubAbility().getTargets().getTargetCards(),
                plus.getSubAbility().getTargets().getTargetCards().isEmpty());
        game.getStack().resolveStack();
    }

    // the AI untapped the same two (untapped) Forests with Nissa's +2 every turn while other lands sat tapped
    @Test(dataProvider = "modes", timeOut = LONG_TIMEOUT_MS)
    public void testNissaUntapsTappedLands(final boolean flatMc) {
        setUp(flatMc);
        final Card untappedA = ready("Forest", ai);
        final Card untappedB = ready("Forest", ai);
        final Card tappedA = ready("Forest", ai);
        final Card tappedB = ready("Forest", ai);
        tappedA.setTapped(true);
        tappedB.setTapped(true);
        ready("Grizzly Bears", ai); // a creature for the first half to (not) untap

        final Card nissa = ready("Nissa, Genesis Mage", ai);
        nissa.setCounters(CounterEnumType.LOYALTY, 5);
        // a + ability with nothing better to do waits for main 2 (ComputerUtil.activateForCost)
        game.getPhaseHandler().devModeSet(PhaseType.MAIN2, ai, false);
        game.getAction().checkStateEffects(true);
        SpellAbility play = nextPlay();
        final String picked = String.valueOf(play);
        if (play == null || play.getHostCard() != nissa || play.getApi() != ApiType.Untap) {
            // the timing isn't the point here: the +2 as it is played
            play = nissa.getSpellAbilities().stream().filter(sa -> sa.isActivatedAbility() && sa.getApi() == ApiType.Untap)
                    .findFirst().orElseThrow();
            play.setActivatingPlayer(ai);
            AssertJUnit.assertEquals("[flatMc=" + flatMc + "] picked " + picked, AiPlayDecision.WillPlay,
                    ((PlayerControllerAi) ai.getController()).getAi().canPlaySa(play));
        }
        AssertJUnit.assertTrue(ComputerUtil.handlePlayingSpellAbility(ai, play, null));
        final CardCollectionView targets = play.getSubAbility().getTargets().getTargetCards();
        game.getStack().resolveStack();
        AssertJUnit.assertFalse("[flatMc=" + flatMc + "] untapped Forest targeted: " + targets,
                targets.contains(untappedA) || targets.contains(untappedB));
        AssertJUnit.assertTrue("[flatMc=" + flatMc + "] tapped Forests left tapped: " + targets,
                !tappedA.isTapped() && !tappedB.isTapped());
    }

    // Flat MC's play comes with whatever land targets its rollouts tried: the untapped ones are swapped for tapped ones
    @Test
    public void testSettlingNissasLandTargets() {
        setUp(true);
        final Card untappedA = ready("Forest", ai);
        final Card untappedB = ready("Forest", ai);
        final Card tappedA = ready("Forest", ai);
        final Card tappedB = ready("Forest", ai);
        tappedA.setTapped(true);
        tappedB.setTapped(true);
        final Card nissa = ready("Nissa, Genesis Mage", ai);
        nissa.setCounters(CounterEnumType.LOYALTY, 5);
        game.getPhaseHandler().devModeSet(PhaseType.MAIN1, ai, false);
        game.getAction().checkStateEffects(true);
        final SpellAbility plus = nissa.getSpellAbilities().stream()
                .filter(sa -> sa.isActivatedAbility() && sa.getApi() == ApiType.Untap).findFirst().orElseThrow();
        plus.setActivatingPlayer(ai);
        final SpellAbility lands = plus.getSubAbility();
        lands.getTargets().add(untappedA);
        lands.getTargets().add(untappedB);
        forge.ai.ability.UntapAi.settleUpToTargets(ai, plus);
        final CardCollectionView targets = lands.getTargets().getTargetCards();
        AssertJUnit.assertTrue("targets " + targets, targets.size() == 2 && targets.contains(tappedA) && targets.contains(tappedB));
    }
}
