package forge.ai;

import java.util.ArrayList;
import java.util.List;

import org.testng.AssertJUnit;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

import forge.game.Game;
import forge.game.card.Card;
import forge.game.combat.Combat;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;

/** AI misplays reported from play on 2026-12-11, each set up the way it happened. */
public class AiPlayReports20261211Test extends AITest {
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
            addCardToZone("Mountain", ai, ZoneType.Library);
            addCardToZone("Forest", opp, ZoneType.Library);
        }
    }

    private Card ready(final String name, final Player owner) {
        final Card c = addCard(name, owner);
        c.setSickness(false);
        return c;
    }

    private List<SpellAbility> plays() {
        final AiController brain = ((PlayerControllerAi) ai.getController()).getAi();
        final List<SpellAbility> plays = brain.chooseSpellAbilityToPlay();
        return plays == null ? new ArrayList<>() : plays;
    }

    // ------------------------------------------------------------------------------------------ Shroofus Sproutsire

    // a 4/1 Shroofus Sproutsire makes four Saprolings when it connects: the AI trades a creature for it rather than let
    // the token engine through
    @Test(dataProvider = "modes")
    public void testBlocksAPumpedShroofus(final boolean flatMc) {
        setUp(flatMc);
        final Card shroofus = ready("Shroofus Sproutsire", opp);
        shroofus.setBasePower(4);
        final Card wurm = ready("Craw Wurm", ai); // worth more than Shroofus itself, less than Shroofus and four Saprolings
        game.getPhaseHandler().devModeSet(PhaseType.COMBAT_DECLARE_ATTACKERS, opp, false);
        game.getAction().checkStateEffects(true);
        final Combat combat = new Combat(opp);
        combat.addAttacker(shroofus, ai);
        game.getPhaseHandler().setCombat(combat);
        new AiBlockController(ai, false).assignBlockersForCombat(combat);
        AssertJUnit.assertTrue("the Wurm should block Shroofus", combat.getBlockers(shroofus).contains(wurm));
    }

    // ------------------------------------------------------------------------------------------ Improvised Arsenal

    private boolean copiesArsenal(final List<SpellAbility> plays) {
        return plays.stream().anyMatch(sa -> sa.getApi() == forge.game.ability.ApiType.CopyPermanent);
    }

    private SpellAbility copyAbility(final Card arsenal) {
        for (final SpellAbility sa : arsenal.getSpellAbilities()) {
            if (sa.getApi() == forge.game.ability.ApiType.CopyPermanent) {
                sa.setActivatingPlayer(ai);
                return sa;
            }
        }
        throw new AssertionError("Improvised Arsenal has no copy ability");
    }

    // at 3 life with lethal damage across the table, the AI sank its mana into copies of Improvised Arsenal again and
    // again with no creature to wear one
    @Test(dataProvider = "modes")
    public void testNoArsenalCopiesWithoutACreatureToWearThem(final boolean flatMc) {
        setUp(flatMc);
        ai.setLife(3, null);
        for (int i = 0; i < 3; i++) {
            ready("Hill Giant", opp);
        }
        for (int i = 0; i < 10; i++) {
            ready("Mountain", ai);
        }
        ready("Improvised Arsenal", ai);
        game.getPhaseHandler().devModeSet(PhaseType.MAIN2, ai, false);
        game.getAction().checkStateEffects(true);
        final List<SpellAbility> plays = plays();
        AssertJUnit.assertFalse("no creature to equip, but the AI copied Improvised Arsenal: " + plays, copiesArsenal(plays));
    }

    // one creature and one unattached Arsenal: the creature wears the one already there, a copy would lie idle
    @Test
    public void testArsenalCopyIsIdleUntilTheCreaturesWearTheCopies() {
        setUp(false);
        final Card arsenal = ready("Improvised Arsenal", ai);
        final Card bear = ready("Grizzly Bears", ai);
        game.getAction().checkStateEffects(true);
        AssertJUnit.assertTrue(forge.ai.ability.CopyPermanentAi.isIdleEquipmentCopy(ai, copyAbility(arsenal)));
        // worn, each copy is one more artifact for the creature's bonus
        arsenal.attachToEntity(bear, null);
        game.getAction().checkStateEffects(true);
        AssertJUnit.assertFalse(forge.ai.ability.CopyPermanentAi.isIdleEquipmentCopy(ai, copyAbility(arsenal)));
    }

    // ------------------------------------------------------------------------------------------ The Faction Dragon

    // its mana cost exists only when it is someone's commander: random decks of other formats leave it out
    @Test
    public void testFactionDragonStaysOutOfNonCommanderRandomDecks() {
        final forge.item.PaperCard dragon = forge.StaticData.instance().getCommonCards().getCard("The Faction Dragon");
        AssertJUnit.assertNotNull(dragon);
        AssertJUnit.assertTrue(dragon.getRules().getAiHints().getRemNonCommanderDecks());
    }
}
