package forge.ai;

import java.util.ArrayList;
import java.util.List;

import org.testng.AssertJUnit;
import org.testng.annotations.Test;

import forge.game.Game;
import forge.game.GameActionUtil;
import forge.game.card.Card;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;

/** Previewed cards scripted ahead of release (2026-12-22): Nauctis: The Sunken Realm Commander. */
public class PreviewCards20261222Test extends AITest {

    private Game mainPhaseGame() {
        Game game = initAndCreateGame();
        for (Player p : game.getPlayers()) {
            fillLibrary(p, 20);
        }
        game.getPhaseHandler().devModeSet(PhaseType.MAIN1, game.getPlayers().get(1));
        game.getAction().checkStateEffects(true);
        return game;
    }

    private void resolveAll(Game game) {
        do {
            playUntilStackClear(game);
            game.getAction().checkStateEffects(true);
        } while (game.getStack().addAllTriggeredAbilitiesToStack());
    }

    private SpellAbility emerge(Card c, Player p) {
        SpellAbility spell = c.getFirstSpellAbility();
        spell.setActivatingPlayer(p);
        // a printed emerge is one of the card's own spells, a granted one is offered with the alternative costs
        List<SpellAbility> costs = new ArrayList<>(c.getSpellAbilities());
        costs.addAll(GameActionUtil.getAlternativeCosts(spell, p, false));
        return costs.stream().filter(SpellAbility::isEmerge).findFirst().orElse(null);
    }

    private void cast(Player p, SpellAbility sa) {
        sa.setActivatingPlayer(p);
        AssertJUnit.assertTrue(ComputerUtil.handlePlayingSpellAbility(p, sa, null));
    }

    @Test
    public void xekethGivesOnlySeaMonsterSpellsEmerge() {
        Game game = mainPhaseGame();
        Player ai = game.getPlayers().get(1);
        addCard("Hill Giant", ai);
        Card serpent = addCardToZone("Deep-Sea Serpent", ai, ZoneType.Hand);
        AssertJUnit.assertNull("no emerge without Xeketh", emerge(serpent, ai));

        addCard("Xeketh, Revenist Faithful", ai);
        game.getAction().checkStateEffects(true);
        AssertJUnit.assertEquals("{4}{U}{U}", emerge(serpent, ai).getPayCosts().getTotalMana().toString());
        for (String name : new String[] {"Kraken Hatchling", "Killer Whale", "Kiora's Dambreaker", "Octopus Umbra"}) {
            Card c = addCardToZone(name, ai, ZoneType.Hand);
            boolean seaMonster = c.getType().hasCreatureType("Kraken") || c.getType().hasCreatureType("Whale")
                    || c.getType().hasCreatureType("Leviathan");
            AssertJUnit.assertEquals(name, seaMonster, emerge(c, ai) != null);
        }
        AssertJUnit.assertNull("Squids aren't sea monsters",
                emerge(addCardToZone("Xeketh, Revenist Faithful", ai, ZoneType.Hand), ai));
        Player opp = game.getPlayers().get(0);
        addCard("Hill Giant", opp);
        AssertJUnit.assertNull("only your spells", emerge(addCardToZone("Deep-Sea Serpent", opp, ZoneType.Hand), opp));
    }

    @Test
    public void xekethDrawsTwoAndDiscardsWhenASeaMonsterEmerged() {
        Game game = mainPhaseGame();
        Player ai = game.getPlayers().get(1);
        Card xeketh = addCard("Xeketh, Revenist Faithful", ai);
        Card giant = addCard("Hill Giant", ai);
        addCards("Island", 2, ai);
        Card serpent = addCardToZone("Deep-Sea Serpent", ai, ZoneType.Hand);
        game.getAction().checkStateEffects(true);
        // six mana less the Giant's four is what the two Islands make
        cast(ai, emerge(serpent, ai));
        resolveAll(game);
        AssertJUnit.assertTrue(game.getCardState(giant).isInZone(ZoneType.Graveyard));
        AssertJUnit.assertTrue(game.getCardState(xeketh).isInZone(ZoneType.Battlefield));
        AssertJUnit.assertTrue(game.getCardState(serpent).isInZone(ZoneType.Battlefield));
        AssertJUnit.assertEquals("drew two, discarded one", 1, ai.getCardsIn(ZoneType.Hand).size());
        AssertJUnit.assertEquals("the Giant and the discard", 2, ai.getCardsIn(ZoneType.Graveyard).size());
        AssertJUnit.assertEquals(18, ai.getCardsIn(ZoneType.Library).size());
    }

    @Test
    public void xekethSeesACreatureWithItsOwnEmerge() {
        Game game = mainPhaseGame();
        Player ai = game.getPlayers().get(1);
        addCard("Xeketh, Revenist Faithful", ai);
        addCard("Hill Giant", ai);
        addCards("Island", 2, ai);
        Card gryff = addCardToZone("Wretched Gryff", ai, ZoneType.Hand);
        game.getAction().checkStateEffects(true);
        cast(ai, emerge(gryff, ai));
        resolveAll(game);
        AssertJUnit.assertTrue(game.getCardState(gryff).isInZone(ZoneType.Battlefield));
        // one from the Gryff's own cast trigger
        AssertJUnit.assertEquals(17, ai.getCardsIn(ZoneType.Library).size());
    }

    @Test
    public void xekethIgnoresASeaMonsterCastNormally() {
        Game game = mainPhaseGame();
        Player ai = game.getPlayers().get(1);
        addCard("Xeketh, Revenist Faithful", ai);
        addCards("Island", 6, ai);
        Card serpent = addCardToZone("Deep-Sea Serpent", ai, ZoneType.Hand);
        game.getAction().checkStateEffects(true);
        cast(ai, serpent.getFirstSpellAbility());
        resolveAll(game);
        AssertJUnit.assertTrue(game.getCardState(serpent).isInZone(ZoneType.Battlefield));
        AssertJUnit.assertEquals(20, ai.getCardsIn(ZoneType.Library).size());
        AssertJUnit.assertEquals(0, ai.getCardsIn(ZoneType.Graveyard).size());
    }

    private void toUpkeepOf(Game game, Player p) {
        do {
            playUntilPhase(game, PhaseType.UPKEEP);
        } while (!game.getPhaseHandler().isPlayerTurn(p));
        resolveAll(game);
    }

    @Test
    public void nobleSerpentMillsAtYourFirstUpkeepOnly() {
        Game game = mainPhaseGame();
        Player ai = game.getPlayers().get(1);
        Player opp = game.getPlayers().get(0);
        addCardToZone("The Noble Serpent", opp, ZoneType.Command);
        AssertJUnit.assertEquals(0, opp.getTurn());
        toUpkeepOf(game, opp);
        AssertJUnit.assertEquals(1, opp.getTurn());
        AssertJUnit.assertEquals(4, opp.getCardsIn(ZoneType.Graveyard).size());
        AssertJUnit.assertEquals("not the opponent", 0, ai.getCardsIn(ZoneType.Graveyard).size());
        toUpkeepOf(game, ai);
        toUpkeepOf(game, opp);
        AssertJUnit.assertEquals(2, opp.getTurn());
        AssertJUnit.assertEquals("second upkeep", 0, opp.getCardsIn(ZoneType.Library).size() - (20 - 4 - 1));
    }

    @Test
    public void nobleSerpentDoesNotMillFromTheBattlefield() {
        Game game = mainPhaseGame();
        Player opp = game.getPlayers().get(0);
        addCard("The Noble Serpent", opp);
        toUpkeepOf(game, opp);
        AssertJUnit.assertEquals(1, opp.getTurn());
        AssertJUnit.assertEquals(20, opp.getCardsIn(ZoneType.Library).size());
    }

    @Test
    public void nobleSerpentReturnsASeaMonsterAtYourEndStep() {
        Game game = mainPhaseGame();
        Player ai = game.getPlayers().get(1);
        addCard("The Noble Serpent", ai);
        Card giant = addCardToZone("Hill Giant", ai, ZoneType.Graveyard);
        Card whale = addCardToZone("Killer Whale", ai, ZoneType.Graveyard);
        Card theirs = addCardToZone("Deep-Sea Serpent", game.getPlayers().get(0), ZoneType.Graveyard);
        playUntilPhase(game, PhaseType.END_OF_TURN);
        resolveAll(game);
        AssertJUnit.assertTrue(game.getCardState(whale).isInZone(ZoneType.Battlefield));
        AssertJUnit.assertTrue(game.getCardState(giant).isInZone(ZoneType.Graveyard));
        AssertJUnit.assertTrue(game.getCardState(theirs).isInZone(ZoneType.Graveyard));
    }
}
