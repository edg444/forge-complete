package forge.ai;

import org.testng.AssertJUnit;
import org.testng.annotations.Test;

import forge.game.Game;
import forge.game.PlanarDice;
import forge.game.ability.AbilityKey;
import forge.game.card.Card;
import forge.game.card.CardCollection;
import forge.game.card.CardLists;
import forge.game.card.CardPredicates;
import forge.game.card.CounterEnumType;
import forge.game.card.CounterKeywordType;
import forge.game.keyword.Keyword;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.trigger.TriggerType;
import forge.game.zone.ZoneType;
import forge.item.PaperCard;
import forge.model.FModel;

/**
 * Black Lotus Unknown Planechase (OUNK), December 2026, first part: 22 planes and phenomena built from mechanics Forge
 * already had. Oracle text checked against Scryfall 2026-12-22 (no rulings).
 */
public class BlackLotusUnknownPlanechase202612Test extends AITest {

    private static Card planeswalk(final Game game, final Player p, final String name) {
        final PaperCard pc = FModel.getMagicDb().getVariantCards().getCard(name);
        AssertJUnit.assertNotNull("no plane card " + name, pc);
        final Card plane = Card.fromPaperCard(pc, p);
        if (p.getZone(ZoneType.PlanarDeck).isEmpty()) {
            p.getZone(ZoneType.PlanarDeck).add(Card.fromPaperCard(FModel.getMagicDb().getVariantCards().getCard("Bicycle Rack"), p));
        }
        p.getZone(ZoneType.PlanarDeck).add(plane, 0);
        p.leaveCurrentPlane();
        p.planeswalkTo(null, new CardCollection(plane));
        resolveAll(game);
        return game.getCardState(plane);
    }

    private static void resolveAll(final Game game) {
        game.getAction().checkStateEffects(true);
        game.getStack().addAllTriggeredAbilitiesToStack();
        while (!game.getStack().isEmpty()) {
            game.getStack().resolveStack();
            game.getAction().checkStateEffects(true);
            game.getStack().addAllTriggeredAbilitiesToStack();
        }
        game.getAction().checkStateEffects(true);
    }

    private static void chaos(final Game game, final Player p) {
        PlanarDice.roll(p, PlanarDice.Chaos);
        resolveAll(game);
    }

    private Game start() {
        final Game game = initAndCreateGame();
        game.getPhaseHandler().devModeSet(PhaseType.MAIN1, game.getPlayers().get(1));
        return game;
    }

    private static int count(final Player p, final String name) {
        return CardLists.count(p.getCardsIn(ZoneType.Battlefield), CardPredicates.nameEquals(name));
    }

    private static int tokens(final Player p, final String type) {
        return CardLists.count(p.getCardsIn(ZoneType.Battlefield), c -> c.isToken() && c.getType().hasStringType(type));
    }

    private static void cast(final Game game, final Player p, final SpellAbility sa) {
        sa.setActivatingPlayer(p);
        AssertJUnit.assertTrue(ComputerUtil.handlePlayingSpellAbility(p, sa, null));
        resolveAll(game);
    }

    private static void enter(final Game game, final Card c) {
        game.getAction().moveToPlay(c, null, AbilityKey.newMap());
        resolveAll(game);
    }

    @Test
    public void testAleshasArena() {
        final Game game = start();
        final Player ai = game.getPlayers().get(1);
        final Card bear = addCard("Runeclaw Bear", ai);
        planeswalk(game, ai, "Alesha's Arena");
        chaos(game, ai);
        AssertJUnit.assertEquals(3, bear.getCounters(CounterEnumType.P1P1));
        AssertJUnit.assertTrue(bear.hasKeyword(Keyword.FIRST_STRIKE));
    }

    @Test
    public void testBagelValley() {
        final Game game = start();
        final Player ai = game.getPlayers().get(1);
        final Card bear = addCard("Runeclaw Bear", ai);
        planeswalk(game, ai, "Bagel Valley");
        AssertJUnit.assertEquals(1, bear.getCounters(CounterEnumType.EVERYTHING));
        AssertJUnit.assertTrue(bear.getType().hasCreatureType("Goblin"));
        chaos(game, ai);
        AssertJUnit.assertEquals("a copy of the one permanent with a counter", 2, count(ai, "Runeclaw Bear"));
    }

    @Test
    public void testElvishImpersonationContest() {
        final Game game = start();
        final Player opp = game.getPlayers().get(0);
        final Player ai = game.getPlayers().get(1);
        planeswalk(game, ai, "Elvish Impersonation Contest (Phenomenon)");
        AssertJUnit.assertTrue(ai.isMonarch());
        for (final Player p : new Player[] {ai, opp}) {
            AssertJUnit.assertEquals(1, count(p, "Elvish Impersonators"));
            final Card elf = findIn(p, "Elvish Impersonators");
            AssertJUnit.assertTrue(elf.isToken());
            AssertJUnit.assertTrue("rolled as it entered: " + elf.getNetPower() + "/" + elf.getNetToughness(),
                    elf.getNetPower() >= 1 && elf.getNetPower() <= 6 && elf.getNetToughness() >= 1 && elf.getNetToughness() <= 6);
        }
        AssertJUnit.assertFalse("then planeswalk away", ai.getCardsIn(ZoneType.Command).anyMatch(c -> c.getType().isPhenomenon()));
    }

    private static Card findIn(final Player p, final String name) {
        return p.getCardsIn(ZoneType.Battlefield).stream().filter(CardPredicates.nameEquals(name)).findFirst().orElse(null);
    }

    @Test
    public void testJalirasShowroom() {
        final Game game = start();
        final Player opp = game.getPlayers().get(0);
        final Player ai = game.getPlayers().get(1);
        fillLibrary(ai, 10);
        addCards("Forest", 4, ai);
        planeswalk(game, ai, "Jalira's Showroom");
        final Card cub = addCardToZone("Runeclaw Bear", ai, ZoneType.Hand);
        game.getAction().checkStateEffects(true);
        final int grave = ai.getCardsIn(ZoneType.Graveyard).size();
        cast(game, ai, cub.getFirstSpellAbility());
        AssertJUnit.assertEquals("drew, then discarded", grave + 1, ai.getCardsIn(ZoneType.Graveyard).size());

        addCard("Colossal Dreadmaw", opp);
        addCardToZone("Island", opp, ZoneType.Library);
        final Card dragon = addCardToZone("Shivan Dragon", opp, ZoneType.Library);
        chaos(game, ai);
        AssertJUnit.assertEquals(0, count(opp, "Colossal Dreadmaw"));
        AssertJUnit.assertTrue(game.getCardState(dragon).isInZone(ZoneType.Battlefield));
        AssertJUnit.assertEquals(opp, game.getCardState(dragon).getController());
    }

    @Test
    public void testSamutsTrainingGrounds() {
        final Game game = start();
        final Player opp = game.getPlayers().get(0);
        final Player ai = game.getPlayers().get(1);
        final Card bear = addCard("Runeclaw Bear", ai);
        final Card blocker = addCard("Grizzly Bears", opp);
        final Card fast = addCard("Raging Goblin", opp);
        addCard("Forest", ai);
        planeswalk(game, ai, "Samut's Training Grounds");
        final Card inHand = addCardToZone("Grizzly Bears", ai, ZoneType.Hand);
        game.getAction().checkStateEffects(true);
        AssertJUnit.assertTrue(bear.hasKeyword(Keyword.HASTE));
        AssertJUnit.assertFalse(blocker.hasKeyword(Keyword.HASTE));
        final SpellAbility cast = inHand.getFirstSpellAbility();
        cast.setActivatingPlayer(ai);
        AssertJUnit.assertTrue("one Forest pays for it", ComputerUtilMana.canPayManaCost(cast, ai, 0, false));
        chaos(game, ai);
        AssertJUnit.assertFalse(forge.game.combat.CombatUtil.canBlock(bear, blocker));
        AssertJUnit.assertTrue(forge.game.combat.CombatUtil.canBlock(bear, fast));
    }

    @Test
    public void testUrenisLair() {
        final Game game = start();
        final Player ai = game.getPlayers().get(1);
        addCards("Forest", 4, ai);
        planeswalk(game, ai, "Ureni's Lair");
        final Card bear = addCardToZone("Runeclaw Bear", ai, ZoneType.Hand);
        cast(game, ai, bear.getFirstSpellAbility());
        final Card dragon = game.getCardState(bear);
        AssertJUnit.assertEquals(5, dragon.getNetPower());
        AssertJUnit.assertTrue(dragon.getType().hasCreatureType("Bear"));
        AssertJUnit.assertTrue(dragon.getType().hasCreatureType("Spirit"));
        AssertJUnit.assertTrue(dragon.getType().hasCreatureType("Dragon"));
        AssertJUnit.assertTrue("a flying counter", dragon.hasKeyword(Keyword.FLYING));
        final Card second = addCardToZone("Grizzly Bears", ai, ZoneType.Hand);
        cast(game, ai, second.getFirstSpellAbility());
        AssertJUnit.assertEquals("once each turn", 2, game.getCardState(second).getNetPower());
        chaos(game, ai);
        AssertJUnit.assertTrue(dragon.hasKeyword(Keyword.MENACE) && dragon.hasKeyword(Keyword.HASTE));
        AssertJUnit.assertFalse(game.getCardState(second).hasKeyword(Keyword.MENACE));
    }

    @Test
    public void testYouEncounterABeholder() {
        final Game game = start();
        final Player opp = game.getPlayers().get(0);
        final Player ai = game.getPlayers().get(1);
        fillLibrary(ai, 5);
        fillLibrary(opp, 5);
        final int hands = ai.getCardsIn(ZoneType.Hand).size() + opp.getCardsIn(ZoneType.Hand).size();
        planeswalk(game, ai, "You Encounter a Beholder!");
        AssertJUnit.assertEquals(1, ai.getNumRollsThisTurn());
        AssertJUnit.assertEquals(1, opp.getNumRollsThisTurn());
        final int gained = tokens(ai, "Treasure") + tokens(opp, "Treasure")
                + ai.getCardsIn(ZoneType.Hand).size() + opp.getCardsIn(ZoneType.Hand).size() - hands
                + ai.getCardsIn(ZoneType.Battlefield).size() + opp.getCardsIn(ZoneType.Battlefield).size() - tokens(ai, "Treasure") - tokens(opp, "Treasure");
        AssertJUnit.assertTrue("each player got something: " + gained, gained >= 2 && gained <= 4);

        final Card commander = addCard("Isamaru, Hound of Konda", ai);
        commander.setCommander(true);
        ai.addCommander(commander);
        ai.resetNumRollsThisTurn();
        opp.resetNumRollsThisTurn();
        // or walking away from this one would lead back to the first
        ai.getZone(ZoneType.PlanarDeck).removeAllCards(true);
        planeswalk(game, ai, "You Encounter a Beholder!");
        AssertJUnit.assertEquals("with advantage", 2, ai.getNumRollsThisTurn());
        AssertJUnit.assertEquals(1, opp.getNumRollsThisTurn());
    }

    @Test
    public void testGeorgiaTechnicalInstitute() {
        final Game game = start();
        final Player ai = game.getPlayers().get(1);
        final Card dreadmaw = addCard("Colossal Dreadmaw", ai);
        final Card tarmo = addCard("Tattered Mummy", ai);
        final Card bear = addCard("Runeclaw Bear", ai);
        addCard("Forest", ai);
        planeswalk(game, ai, "Georgia Technical Institute");
        AssertJUnit.assertTrue(tarmo.hasKeyword(Keyword.TRAMPLE));
        AssertJUnit.assertFalse(bear.hasKeyword(Keyword.TRAMPLE));
        AssertJUnit.assertNotNull(dreadmaw);
        final int life = ai.getLife();
        chaos(game, ai);
        // TaTTered Mummy has three, ForesT one
        AssertJUnit.assertEquals(life + 4, ai.getLife());
    }

    @Test
    public void testGravitationalCapture() {
        final Game game = start();
        final Player opp = game.getPlayers().get(0);
        final Player ai = game.getPlayers().get(1);
        final Card mine = addCardToZone("Shivan Dragon", ai, ZoneType.Library);
        final Card myBear = addCardToZone("Runeclaw Bear", ai, ZoneType.Library);
        final Card land = addCardToZone("Island", ai, ZoneType.Library);
        final Card theirs = addCardToZone("Grizzly Bears", opp, ZoneType.Library);
        ai.getZone(ZoneType.Library).remove(land);
        ai.getZone(ZoneType.Library).add(land, 0);
        planeswalk(game, ai, "Gravitational Capture");
        final boolean dragonOnTop = game.getCardState(mine).isInZone(ZoneType.Battlefield);
        AssertJUnit.assertFalse("mana value 6", dragonOnTop);
        AssertJUnit.assertTrue(game.getCardState(myBear).isInZone(ZoneType.Battlefield));
        AssertJUnit.assertEquals("under the player to the left", opp, game.getCardState(myBear).getController());
        AssertJUnit.assertEquals(ai, game.getCardState(theirs).getController());
        AssertJUnit.assertEquals(opp, game.getCardState(theirs).getOwner());
        AssertJUnit.assertTrue(game.getCardState(land).isInZone(ZoneType.Library));
    }

    @Test
    public void testLorwynArena() {
        final Game game = start();
        final Player opp = game.getPlayers().get(0);
        final Player ai = game.getPlayers().get(1);
        for (int i = 0; i < 3; i++) {
            addCardToZone("Shivan Dragon", ai, ZoneType.Library);
            addCardToZone("Island", opp, ZoneType.Library);
        }
        planeswalk(game, ai, "Lorwyn Arena");
        AssertJUnit.assertEquals("won, drew the Dragon and cast it", 1, count(ai, "Shivan Dragon"));
        chaos(game, ai);
        AssertJUnit.assertEquals(2, count(ai, "Shivan Dragon"));
    }

    @Test
    public void testTerminus() {
        final Game game = start();
        final Player opp = game.getPlayers().get(0);
        final Player ai = game.getPlayers().get(1);
        final Card bear = addCard("Runeclaw Bear", ai);
        final Card ox = addCard("Grizzly Bears", opp);
        final Card dragon = addCardToZone("Shivan Dragon", ai, ZoneType.Hand);
        planeswalk(game, ai, "Terminus, End of the Line");
        AssertJUnit.assertTrue(game.getCardState(bear).isInZone(ZoneType.Library));
        AssertJUnit.assertTrue(game.getCardState(ox).isInZone(ZoneType.Library));
        AssertJUnit.assertTrue(game.getCardState(dragon).hasKeyword(Keyword.MIRACLE));

        // {4}{R}{R} minus {4}: two Mountains pay for the miracle
        addCards("Mountain", 2, ai);
        final Card top = addCardToZone("Shivan Dragon", ai, ZoneType.Library);
        ai.getZone(ZoneType.Library).remove(top);
        ai.getZone(ZoneType.Library).add(top, 0);
        ai.drawCard();
        resolveAll(game);
        AssertJUnit.assertTrue(game.getCardState(top).isInZone(ZoneType.Battlefield));
    }

    @Test
    public void testWaffleHovel() {
        final Game game = start();
        final Player opp = game.getPlayers().get(0);
        final Player ai = game.getPlayers().get(1);
        fillLibrary(ai, 5);
        fillLibrary(opp, 5);
        final Card dreadmaw = addCard("Colossal Dreadmaw", ai);
        final Card victim = addCard("Grizzly Bears", opp);
        addCards("Forest", 5, ai);
        final Card plane = planeswalk(game, ai, "Waffle Hovel");
        final SpellAbility fight = plane.getSpellAbilities().stream().filter(SpellAbility::isActivatedAbility).findFirst().orElse(null);
        AssertJUnit.assertNotNull(fight);
        fight.setActivatingPlayer(ai);
        fight.resetTargets();
        fight.getTargets().add(dreadmaw);
        fight.getSubAbility().resetTargets();
        fight.getSubAbility().getTargets().add(victim);
        AssertJUnit.assertTrue(ComputerUtil.handlePlayingSpellAbility(ai, fight, null));
        resolveAll(game);
        AssertJUnit.assertTrue(game.getCardState(victim).isInZone(ZoneType.Graveyard));
        AssertJUnit.assertEquals("a creature you control fought", 1, tokens(ai, "Food"));

        final int hand = ai.getCardsIn(ZoneType.Hand).size();
        final int oppHand = opp.getCardsIn(ZoneType.Hand).size();
        planeswalk(game, ai, "Bicycle Rack");
        AssertJUnit.assertEquals(hand + 2, ai.getCardsIn(ZoneType.Hand).size());
        AssertJUnit.assertEquals(oppHand, opp.getCardsIn(ZoneType.Hand).size());
    }

    @Test
    public void testFlamekinVillageSquare() {
        final Game game = start();
        final Player ai = game.getPlayers().get(1);
        addCards("Mountain", 3, ai);
        planeswalk(game, ai, "Flamekin Village Square");
        final Card dragon = addCardToZone("Shivan Dragon", ai, ZoneType.Hand);
        final Card bolt = addCardToZone("Lightning Bolt", ai, ZoneType.Hand);
        game.getAction().checkStateEffects(true);
        final SpellAbility evoke = evoke(dragon, ai);
        AssertJUnit.assertNotNull(evoke);
        AssertJUnit.assertEquals("{1}{R}{R}", evoke.getPayCosts().getTotalMana().toString());
        AssertJUnit.assertNull(evoke(bolt, ai));
        AssertJUnit.assertTrue(ComputerUtil.handlePlayingSpellAbility(ai, evoke, null));
        resolveAll(game);
        AssertJUnit.assertTrue("sacrificed when it entered", game.getCardState(dragon).isInZone(ZoneType.Graveyard));
        chaos(game, ai);
        AssertJUnit.assertTrue("returned, and not sacrificed this time", game.getCardState(dragon).isInZone(ZoneType.Battlefield));
    }

    private static SpellAbility evoke(final Card card, final Player p) {
        return card.getAllPossibleAbilities(p, true).stream().filter(SpellAbility::isEvoke).findFirst().orElse(null);
    }

    @Test
    public void testIkoriAllYouCanEat() {
        final Game game = start();
        final Player opp = game.getPlayers().get(0);
        final Player ai = game.getPlayers().get(1);
        final Card bear = addCardToZone("Runeclaw Bear", ai, ZoneType.Library);
        final Card human = addCard("Elite Vanguard", opp);
        planeswalk(game, ai, "Ikori-All-You-Can-Eat");
        final Card inHand = game.getCardState(bear);
        AssertJUnit.assertTrue(inHand.isInZone(ZoneType.Hand));
        AssertJUnit.assertTrue(inHand.hasKeyword(Keyword.MUTATE));
        AssertJUnit.assertTrue("castable for it", inHand.getSpellAbilities().anyMatch(SpellAbility::isMutate));
        enter(game, inHand);
        AssertJUnit.assertTrue("perpetually", game.getCardState(bear).hasKeyword(Keyword.MUTATE));
        chaos(game, ai);
        AssertJUnit.assertTrue(game.getCardState(human).isInZone(ZoneType.Graveyard));
        AssertJUnit.assertTrue(game.getCardState(bear).isInZone(ZoneType.Battlefield));
    }

    @Test
    public void testPizzaParlor() {
        final Game game = start();
        final Player ai = game.getPlayers().get(1);
        planeswalk(game, ai, "Pizza Parlor");
        final Card bear = addCardToZone("Runeclaw Bear", ai, ZoneType.Hand);
        enter(game, bear);
        AssertJUnit.assertEquals(1, tokens(ai, "Food"));
        chaos(game, ai);
        final int sacrificed = 1 - tokens(ai, "Food");
        AssertJUnit.assertEquals(2 + sacrificed, game.getCardState(bear).getNetPower());
        AssertJUnit.assertTrue(game.getCardState(bear).hasKeyword(Keyword.HASTE));
    }

    @Test
    public void testCatCafe() {
        final Game game = start();
        final Player ai = game.getPlayers().get(1);
        planeswalk(game, ai, "Cat Café");
        AssertJUnit.assertEquals(1, tokens(ai, "Food"));
        final Card bear = addCard("Runeclaw Bear", ai);
        game.getAction().checkStateEffects(true);
        ai.gainLife(3, null, null);
        resolveAll(game);
        AssertJUnit.assertEquals(3, bear.getCounters(CounterEnumType.P1P1));
        AssertJUnit.assertTrue(bear.hasKeyword(Keyword.TRAMPLE));
        chaos(game, ai);
        AssertJUnit.assertEquals(1, tokens(ai, "Cat"));
        final Card cat = CardLists.getType(ai.getCardsIn(ZoneType.Battlefield), "Cat").get(0);
        AssertJUnit.assertEquals("3/3", cat.getNetPower() + "/" + cat.getNetToughness());
        AssertJUnit.assertTrue(cat.hasKeyword(Keyword.HASTE) && cat.isRed());
    }

    @Test
    public void testGrachtengordel() {
        final Game game = start();
        final Player opp = game.getPlayers().get(0);
        final Player ai = game.getPlayers().get(1);
        fillLibrary(ai, 5);
        final Card forest = addCard("Forest", opp);
        planeswalk(game, ai, "Grachtengordel");
        AssertJUnit.assertEquals(1, tokens(ai, "Vehicle"));
        AssertJUnit.assertEquals(1, tokens(opp, "Vehicle"));
        final Card boat = CardLists.getType(ai.getCardsIn(ZoneType.Battlefield), "Vehicle").get(0);
        AssertJUnit.assertEquals("Rondvaartboot", boat.getName());
        AssertJUnit.assertTrue(boat.hasKeyword(Keyword.LANDWALK));
        AssertJUnit.assertTrue(boat.getTriggers().anyMatch(t -> t.getMode() == TriggerType.DamageDone));
        final int hand = ai.getCardsIn(ZoneType.Hand).size();
        chaos(game, ai);
        AssertJUnit.assertEquals(1, forest.getCounters(CounterEnumType.FLOOD));
        AssertJUnit.assertTrue(forest.getType().hasSubtype("Island") && forest.getType().hasSubtype("Forest"));
        AssertJUnit.assertEquals(hand + 1, ai.getCardsIn(ZoneType.Hand).size());
    }

    @Test
    public void testOverstuffedBicycleRack() {
        final Game game = start();
        final Player opp = game.getPlayers().get(0);
        final Player ai = game.getPlayers().get(1);
        final Card bear = addCard("Runeclaw Bear", ai);
        fillLibrary(ai, 10);
        final Card theirs = addCardToZone("Grizzly Bears", opp, ZoneType.Hand);
        planeswalk(game, ai, "Overstuffed Bicycle Rack");
        AssertJUnit.assertTrue("each player's hand", game.getCardState(theirs).hasKeyword(Keyword.CYCLING));
        final int drawn = ai.getNumDrawnThisTurn();
        chaos(game, ai);
        AssertJUnit.assertEquals(2 + drawn, bear.getNetPower());
        AssertJUnit.assertEquals(2 + drawn, bear.getNetToughness());
    }

    @Test
    public void testForbiddenPeachOrchard() {
        final Game game = start();
        final Player opp = game.getPlayers().get(0);
        final Player ai = game.getPlayers().get(1);
        for (int i = 0; i < 3; i++) {
            addCardToZone("Island", ai, ZoneType.Library);
            addCardToZone("Runeclaw Bear", opp, ZoneType.Library);
        }
        final int lands = CardLists.count(ai.getCardsIn(ZoneType.Battlefield), Card::isLand);
        planeswalk(game, ai, "Forbidden Peach Orchard");
        AssertJUnit.assertEquals("drew an Island and put it in", lands + 1, CardLists.count(ai.getCardsIn(ZoneType.Battlefield), Card::isLand));
        final Card mill = addCard("Mishra's Factory", ai);
        final SpellAbility mana = mill.getManaAbilities().get(0);
        mana.setActivatingPlayer(ai);
        AssertJUnit.assertTrue(ComputerUtil.handlePlayingSpellAbility(ai, mana, null));
        resolveAll(game);
        AssertJUnit.assertEquals(1, tokens(opp, "Food"));
        chaos(game, ai);
        AssertJUnit.assertEquals(1, tokens(ai, "Worm"));
        final Card worm = CardLists.getType(ai.getCardsIn(ZoneType.Battlefield), "Worm").get(0);
        AssertJUnit.assertEquals(1, worm.getCounters(CounterEnumType.P1P1));
        AssertJUnit.assertTrue(worm.hasKeyword(Keyword.TRAMPLE));
    }

    @Test
    public void testJacesCapenna() {
        final Game game = start();
        final Player opp = game.getPlayers().get(0);
        final Player ai = game.getPlayers().get(1);
        final Card rock = addCard("Mind Stone", opp);
        planeswalk(game, ai, "Jace's Capenna");
        AssertJUnit.assertEquals(1, tokens(ai, "Angel"));
        game.getAction().destroy(CardLists.getType(ai.getCardsIn(ZoneType.Battlefield), "Angel").get(0), null, false, AbilityKey.newMap());
        resolveAll(game);
        AssertJUnit.assertTrue("the Angel's controller chose", game.getCardState(rock).isInZone(ZoneType.Graveyard));
        PlanarDice.roll(ai, PlanarDice.Blank);
        chaos(game, ai);
        AssertJUnit.assertEquals("two rolls this turn", 2, tokens(ai, "Angel"));
    }

    @Test
    public void testNewCoopenna() {
        final Game game = start();
        final Player ai = game.getPlayers().get(1);
        final Card plane = planeswalk(game, ai, "New Coopenna");
        AssertJUnit.assertTrue(plane.getType().isKindred() && plane.getType().isPlane());
        AssertJUnit.assertTrue(plane.getType().hasSubtype("New Coopenna"));
        AssertJUnit.assertTrue(plane.getType().hasCreatureType("Pigeon"));
        AssertJUnit.assertEquals(3, tokens(ai, "Pigeon"));
        chaos(game, ai);
        final Card pigeon = CardLists.getType(ai.getCardsIn(ZoneType.Battlefield), "Pigeon").get(0);
        AssertJUnit.assertTrue(pigeon.hasKeyword(Keyword.ANNIHILATOR) && pigeon.hasKeyword(Keyword.FLYING));
    }

    @Test
    public void testPhoenixNest() {
        final Game game = start();
        final Player ai = game.getPlayers().get(1);
        final Card bear = addCard("Runeclaw Bear", ai);
        final Card bird = addCard("Storm Crow", ai);
        planeswalk(game, ai, "Phoenix Nest");
        AssertJUnit.assertTrue(game.getCardState(bear).isInZone(ZoneType.Graveyard));
        AssertJUnit.assertTrue(game.getCardState(bird).isInZone(ZoneType.Battlefield));
        AssertJUnit.assertTrue(bird.hasKeyword(Keyword.LIFELINK));
        chaos(game, ai);
        final Card back = game.getCardState(bear);
        AssertJUnit.assertTrue(back.isInZone(ZoneType.Battlefield));
        AssertJUnit.assertEquals(1, back.getCounters(CounterKeywordType.get("Flying")));
        AssertJUnit.assertTrue(back.hasKeyword(Keyword.FLYING) && back.hasKeyword(Keyword.LIFELINK) && back.hasKeyword(Keyword.HASTE));
    }
}
