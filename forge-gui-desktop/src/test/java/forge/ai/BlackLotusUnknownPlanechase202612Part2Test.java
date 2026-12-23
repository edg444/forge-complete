package forge.ai;

import org.testng.AssertJUnit;
import org.testng.annotations.Test;

import forge.game.Game;
import forge.game.GameActionUtil;
import forge.game.PlanarDice;
import forge.game.ability.AbilityKey;
import forge.game.card.Card;
import forge.game.card.CardCollection;
import forge.game.card.CardLists;
import forge.game.card.CardPredicates;
import forge.game.card.CounterEnumType;
import forge.game.combat.Combat;
import forge.game.combat.CombatUtil;
import forge.game.keyword.Keyword;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.OptionalCost;
import forge.game.spellability.OptionalCostValue;
import forge.game.spellability.SpellAbility;
import forge.game.trigger.TriggerType;
import forge.game.zone.ZoneType;
import forge.item.PaperCard;
import forge.model.FModel;

/**
 * Black Lotus Unknown Planechase (OUNK), December 2026, second part: 16 planes and phenomena that needed small additions to
 * the engine. Oracle text checked against Scryfall 2026-12-22 (no rulings).
 */
public class BlackLotusUnknownPlanechase202612Part2Test extends AITest {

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

    private static Card findIn(final Player p, final String name) {
        return p.getCardsIn(ZoneType.Battlefield).stream().filter(CardPredicates.nameEquals(name)).findFirst().orElse(null);
    }

    private static SpellAbility activated(final Card c) {
        return c.getSpellAbilities().stream().filter(SpellAbility::isActivatedAbility).findFirst().orElseThrow();
    }

    private static void side(final Player p, final Card plane, final String side) {
        for (final String s : new String[] {"Abzan", "Jeskai", "Sultai", "Mardu", "Temur", "Lorehold", "Prismari", "Quandrix",
                "Silverquill", "Witherbloom", "SuperHero", "SuperVillain"}) {
            p.clearNotesForName(s);
        }
        p.addNoteForName(side, "Id:" + plane.getId());
    }

    private static Combat attack(final Game game, final Player p, final Card attacker, final Player defender) {
        attacker.setSickness(false);
        game.getPhaseHandler().devModeSet(PhaseType.COMBAT_DECLARE_ATTACKERS, p);
        final Combat combat = new Combat(p);
        combat.addAttacker(attacker, defender);
        game.getPhaseHandler().setCombat(combat);
        CombatUtil.checkDeclaredAttacker(game, attacker, combat, true);
        final java.util.Map<AbilityKey, Object> params = AbilityKey.newMap();
        params.put(AbilityKey.Attackers, new CardCollection(attacker));
        params.put(AbilityKey.AttackingPlayer, p);
        params.put(AbilityKey.AttackedTarget, java.util.List.of(defender));
        game.getTriggerHandler().runTrigger(TriggerType.AttackersDeclared, params, false);
        final java.util.Map<AbilityKey, Object> one = AbilityKey.newMap();
        one.put(AbilityKey.Attackers, new CardCollection(attacker));
        one.put(AbilityKey.AttackingPlayer, p);
        one.put(AbilityKey.AttackedTarget, java.util.Collections.singletonList(defender));
        game.getTriggerHandler().runTrigger(TriggerType.AttackersDeclaredOneTarget, one, false);
        resolveAll(game);
        return combat;
    }

    @Test
    public void testJacesBloomburrow() {
        final Game game = start();
        final Player opp = game.getPlayers().get(0);
        final Player ai = game.getPlayers().get(1);
        final Card dreadmaw = addCard("Colossal Dreadmaw", ai);
        final Card small = addCard("Grizzly Bears", opp);
        final Card big = addCard("Colossal Dreadmaw", opp);
        addCards("Forest", 5, ai);
        planeswalk(game, ai, "Jace's Bloomburrow");
        AssertJUnit.assertFalse("lesser power", CombatUtil.canBlock(dreadmaw, small));
        AssertJUnit.assertTrue("equal power", CombatUtil.canBlock(dreadmaw, big));

        final Card bear = addCardToZone("Runeclaw Bear", ai, ZoneType.Hand);
        game.getAction().checkStateEffects(true);
        final SpellAbility spell = bear.getFirstSpellAbility();
        spell.setActivatingPlayer(ai);
        final java.util.List<OptionalCostValue> costs = GameActionUtil.getOptionalCostValues(spell);
        AssertJUnit.assertEquals(1, costs.size());
        AssertJUnit.assertEquals(OptionalCost.Bite, costs.get(0).getType());
        cast(game, ai, GameActionUtil.addOptionalCosts(spell, costs));
        AssertJUnit.assertTrue(game.getCardState(bear).isInZone(ZoneType.Battlefield));
        AssertJUnit.assertTrue("bitten", game.getCardState(small).isInZone(ZoneType.Graveyard) || big.getDamage() == 2);

        chaos(game, ai);
        AssertJUnit.assertEquals("1/1", big.getNetPower() + "/" + big.getNetToughness());
        AssertJUnit.assertEquals(6, dreadmaw.getNetPower());
    }

    @Test
    public void testSerrasJacesRealm() {
        final Game game = start();
        final Player opp = game.getPlayers().get(0);
        final Player ai = game.getPlayers().get(1);
        for (int i = 0; i < 6; i++) {
            addCardToZone("Lightning Bolt", ai, ZoneType.Library);
            addCardToZone("Island", opp, ZoneType.Library);
        }
        addCard("Mountain", ai);
        planeswalk(game, ai, "Serra's Jace's Realm");
        AssertJUnit.assertEquals(3, ai.getCardsIn(ZoneType.Graveyard).size());
        AssertJUnit.assertEquals(4, opp.getCardsIn(ZoneType.Graveyard).size());
        final Card bolt = ai.getCardsIn(ZoneType.Hand).get(ai.getCardsIn(ZoneType.Hand).size() - 1);
        AssertJUnit.assertEquals("Lightning Bolt", bolt.getName());
        final SpellAbility sa = bolt.getFirstSpellAbility();
        sa.setActivatingPlayer(ai);
        sa.getTargets().add(opp);
        cast(game, ai, sa);
        final Card angel = findIn(ai, "Phantasmal Angel");
        AssertJUnit.assertNotNull(angel);
        AssertJUnit.assertTrue(angel.getNetPower() == 4 && angel.hasKeyword(Keyword.FLYING) && angel.isBlue());
        final Card land = CardLists.getType(ai.getCardsIn(ZoneType.Battlefield), "Mountain").get(0);
        AssertJUnit.assertTrue(land.isTapped());
        chaos(game, ai);
        AssertJUnit.assertFalse(game.getCardState(land).isTapped());
    }

    @Test
    public void testNeonGraveyard() {
        final Game game = start();
        final Player ai = game.getPlayers().get(1);
        addCards("Mountain", 5, ai);
        final Card goblin = addCardToZone("Raging Goblin", ai, ZoneType.Graveyard);
        final Card second = addCardToZone("Mons's Goblin Raiders", ai, ZoneType.Graveyard);
        final Card bear = addCardToZone("Runeclaw Bear", ai, ZoneType.Graveyard);
        planeswalk(game, ai, "Neon Graveyard");
        AssertJUnit.assertFalse(goblin.mayPlay(ai).isEmpty());
        AssertJUnit.assertFalse(bear.mayPlay(ai).isEmpty());
        final SpellAbility sa = goblin.getAllPossibleAbilities(ai, true).stream().filter(SpellAbility::isSpell).findFirst().orElse(null);
        AssertJUnit.assertNotNull(sa);
        cast(game, ai, sa);
        final Card cast = game.getCardState(goblin);
        AssertJUnit.assertTrue(cast.isInZone(ZoneType.Battlefield));
        AssertJUnit.assertEquals(1, cast.getCounters(CounterEnumType.FINALITY));
        AssertJUnit.assertFalse("one red spell a turn", second.getAllPossibleAbilities(ai, true).stream().anyMatch(SpellAbility::isSpell));

        final Card growth = addCardToZone("Giant Growth", ai, ZoneType.Graveyard);
        chaos(game, ai);
        AssertJUnit.assertEquals("one mana of each color", 5, ai.getManaPool().totalMana());
        final SpellAbility pump = growth.getAllPossibleAbilities(ai, true).stream().filter(SpellAbility::isSpell).findFirst().orElse(null);
        AssertJUnit.assertNotNull("a green spell is still allowed", pump);
        pump.getTargets().add(cast);
        cast(game, ai, pump);
        AssertJUnit.assertEquals(4, cast.getNetPower());
        AssertJUnit.assertEquals("paid with the plane's mana", 4, ai.getManaPool().totalMana());
        AssertJUnit.assertTrue("exiled instead", game.getCardState(growth).isInZone(ZoneType.Exile));
    }

    @Test
    public void testColaBottlingPlant() {
        final Game game = start();
        final Player ai = game.getPlayers().get(1);
        for (int i = 0; i < 5; i++) {
            addCardToZone("Runeclaw Bear", ai, ZoneType.Library);
        }
        final int exiled = ai.getCardsIn(ZoneType.Exile).size();
        planeswalk(game, ai, "Cola Bottling Plant");
        AssertJUnit.assertEquals(exiled + 1, ai.getCardsIn(ZoneType.Exile).size());
        final Card bottled = ai.getCardsIn(ZoneType.Exile).get(exiled);
        AssertJUnit.assertFalse(bottled.mayPlay(ai).isEmpty());
        final Card land = addCardToZone("Forest", ai, ZoneType.Hand);
        enter(game, land);
        AssertJUnit.assertEquals(exiled + 2, ai.getCardsIn(ZoneType.Exile).size());
        chaos(game, ai);
        AssertJUnit.assertEquals(2, tokens(ai, "Plant"));
        AssertJUnit.assertEquals(2, ai.getCardsIn(ZoneType.Graveyard).size());
        AssertJUnit.assertEquals(exiled, ai.getCardsIn(ZoneType.Exile).size());
        enter(game, addCardToZone("Forest", ai, ZoneType.Hand));
        planeswalk(game, ai, "Bicycle Rack");
        AssertJUnit.assertEquals("and on the way out", 3, tokens(ai, "Plant"));
        AssertJUnit.assertEquals(exiled, ai.getCardsIn(ZoneType.Exile).size());
    }

    @Test
    public void testLobbyCon() {
        final Game game = start();
        final Player opp = game.getPlayers().get(0);
        final Player ai = game.getPlayers().get(1);
        final Card bear = addCard("Runeclaw Bear", ai);
        final Card foe = addCard("Grizzly Bears", opp);
        addCards("Forest", 2, ai);
        planeswalk(game, ai, "LobbyCon");
        final Card token = findIn(ai, "Sleep Deprived");
        AssertJUnit.assertNotNull(token);
        chaos(game, ai);
        AssertJUnit.assertEquals("an ordinary night", 7, bear.getCounters(CounterEnumType.P1P1));
        final SpellAbility tap = activated(token);
        tap.setActivatingPlayer(ai);
        tap.getTargets().add(foe);
        cast(game, ai, tap);
        AssertJUnit.assertTrue(foe.isTapped());
        AssertJUnit.assertEquals(1, foe.getCounters(CounterEnumType.STUN));
    }

    @Test
    public void testJacesThunderJunction() {
        final Game game = start();
        final Player opp = game.getPlayers().get(0);
        final Player ai = game.getPlayers().get(1);
        final Card pirate = addCard("Fathom Fleet Cutthroat", opp);
        final Card bear = addCard("Runeclaw Bear", ai);
        final Card theirs = addCard("Grizzly Bears", opp);
        final Card bolt = addCardToZone("Lightning Bolt", ai, ZoneType.Hand);
        final Card grave = addCardToZone("Island", opp, ZoneType.Graveyard);
        planeswalk(game, ai, "Jace's Thuuuuunder Junction");
        AssertJUnit.assertTrue(game.getCardState(pirate).isInZone(ZoneType.Exile));
        final SpellAbility sa = bolt.getFirstSpellAbility();
        sa.setActivatingPlayer(ai);
        AssertJUnit.assertFalse(sa.canTarget(opp));
        AssertJUnit.assertFalse(sa.canTarget(theirs));
        AssertJUnit.assertTrue(sa.canTarget(bear));
        AssertJUnit.assertTrue(sa.canTarget(ai));
        AssertJUnit.assertTrue(forge.game.zone.MagicStack.isForbiddenCrime(ai, grave));
        chaos(game, ai);
        AssertJUnit.assertEquals("one, and one for the outlaw", 2, bear.getCounters(CounterEnumType.P1P1));
        planeswalk(game, ai, "Bicycle Rack");
        AssertJUnit.assertTrue(game.getCardState(pirate).isInZone(ZoneType.Battlefield));
        AssertJUnit.assertEquals(opp, game.getCardState(pirate).getController());
        AssertJUnit.assertTrue(sa.canTarget(opp));
    }

    @Test
    public void testCrimeScene() {
        final Game game = start();
        final Player opp = game.getPlayers().get(0);
        final Player ai = game.getPlayers().get(1);
        final Card dreadmaw = addCard("Colossal Dreadmaw", ai);
        final Card dragon = addCard("Shivan Dragon", opp);
        planeswalk(game, ai, "Crime Scene");
        AssertJUnit.assertEquals(1, ai.getAdditionalOptionalVotesAmount());
        AssertJUnit.assertEquals(0, opp.getAdditionalOptionalVotesAmount());
        int dead = 0;
        for (final Card c : new Card[] {dreadmaw, dragon}) {
            if (game.getCardState(c).isInZone(ZoneType.Graveyard)) {
                dead++;
            } else {
                final int counters = game.getCardState(c).getCounters(CounterEnumType.P1P1);
                AssertJUnit.assertTrue("voted for or not: " + counters, counters == 0 || counters == 2);
            }
        }
        AssertJUnit.assertTrue("the most votes", dead >= 1);
    }

    @Test
    public void testGoldengrave() {
        final Game game = start();
        final Player opp = game.getPlayers().get(0);
        final Player ai = game.getPlayers().get(1);
        fillLibrary(ai, 6);
        fillLibrary(opp, 6);
        final Card bear = addCard("Runeclaw Bear", ai);
        final Card plane = planeswalk(game, ai, "Goldengrave");
        int chosen = 0;
        for (final String clan : new String[] {"Abzan", "Jeskai", "Sultai", "Mardu", "Temur"}) {
            chosen += ai.getNotesForName(clan).size() + opp.getNotesForName(clan).size();
        }
        AssertJUnit.assertEquals("each player joined one", 2, chosen);

        side(ai, plane, "Abzan");
        side(opp, plane, "Abzan");
        attack(game, ai, bear, opp);
        AssertJUnit.assertEquals("a clanmate", 2, bear.getNetPower());
        side(opp, plane, "Mardu");
        attack(game, ai, bear, opp);
        AssertJUnit.assertEquals(4, bear.getNetPower());

        final int hand = ai.getCardsIn(ZoneType.Hand).size();
        final int oppHand = opp.getCardsIn(ZoneType.Hand).size();
        chaos(game, ai);
        AssertJUnit.assertEquals(hand + 2, ai.getCardsIn(ZoneType.Hand).size());
        AssertJUnit.assertEquals(oppHand, opp.getCardsIn(ZoneType.Hand).size());
        AssertJUnit.assertEquals(1, tokens(ai, "Treasure"));
        planeswalk(game, ai, "Bicycle Rack");
        AssertJUnit.assertTrue("only while it's face up", ai.getNotesForName("Abzan").isEmpty());
    }

    @Test
    public void testStrixhavenRivalry() {
        final Game game = start();
        final Player ai = game.getPlayers().get(1);
        addCards("Forest", 2, ai);
        addCards("Mountain", 2, ai);
        final Card dreadmaw = addCard("Colossal Dreadmaw", ai);
        final Card plane = planeswalk(game, ai, "Strixhaven Rivalry");
        side(ai, plane, "Quandrix");
        final Card bear = addCardToZone("Runeclaw Bear", ai, ZoneType.Hand);
        cast(game, ai, bear.getFirstSpellAbility());
        AssertJUnit.assertEquals(1, dreadmaw.getCounters(CounterEnumType.P1P1) + game.getCardState(bear).getCounters(CounterEnumType.P1P1));
        final Card goblin = addCardToZone("Raging Goblin", ai, ZoneType.Hand);
        cast(game, ai, goblin.getFirstSpellAbility());
        AssertJUnit.assertEquals("red isn't Quandrix", 1, dreadmaw.getCounters(CounterEnumType.P1P1) + game.getCardState(bear).getCounters(CounterEnumType.P1P1));
        chaos(game, ai);
        AssertJUnit.assertEquals(2, dreadmaw.getCounters(CounterEnumType.P1P1) + game.getCardState(bear).getCounters(CounterEnumType.P1P1));
    }

    @Test
    public void testShowdownOfTheSupers() {
        final Game game = start();
        final Player opp = game.getPlayers().get(0);
        final Player ai = game.getPlayers().get(1);
        final Card bear = addCard("Runeclaw Bear", ai);
        final Card plane = planeswalk(game, ai, "Showdown of the Supers");
        side(ai, plane, "SuperHero");
        side(opp, plane, "SuperVillain");
        attack(game, ai, bear, opp);
        AssertJUnit.assertEquals(4, bear.getNetPower());
        AssertJUnit.assertTrue(bear.hasKeyword(Keyword.FIRST_STRIKE));
        final int life = ai.getLife();
        opp.commitCrime();
        resolveAll(game);
        AssertJUnit.assertEquals(life - 2, ai.getLife());
        ai.commitCrime();
        resolveAll(game);
        AssertJUnit.assertEquals(life - 2, ai.getLife());
    }

    @Test
    public void testSandboxBlackMarket() {
        final Game game = start();
        final Player opp = game.getPlayers().get(0);
        final Player ai = game.getPlayers().get(1);
        final Card dragon = addCard("Shivan Dragon", opp);
        planeswalk(game, ai, "Sandbox Black Market");
        AssertJUnit.assertTrue(game.getCardState(dragon).isInZone(ZoneType.Battlefield));
        AssertJUnit.assertEquals("cast by you", ai, game.getCardState(dragon).getController());
        addCard("Colossal Dreadmaw", opp);
        chaos(game, ai);
        AssertJUnit.assertEquals("each player cast one", 1, CardLists.count(ai.getCardsIn(ZoneType.Battlefield), Card::isCreature));
        AssertJUnit.assertEquals(1, CardLists.count(opp.getCardsIn(ZoneType.Battlefield), Card::isCreature));
    }

    @Test
    public void testClashMeOutside() {
        final Game game = start();
        final Player opp = game.getPlayers().get(0);
        final Player ai = game.getPlayers().get(1);
        for (int i = 0; i < 3; i++) {
            addCardToZone("Island", ai, ZoneType.Library);
            addCardToZone("Shivan Dragon", opp, ZoneType.Library);
        }
        planeswalk(game, ai, "Clash Me Outside");
        AssertJUnit.assertEquals("the opponent won", 1, tokens(opp, "Omenpath"));
        AssertJUnit.assertEquals(0, tokens(ai, "Omenpath"));
        chaos(game, ai);
        AssertJUnit.assertEquals(1, count(opp, "Shivan Dragon"));
        final Card path = findIn(opp, "Omenpath Token");
        final SpellAbility leave = activated(path);
        AssertJUnit.assertEquals("planeswalk, or chaos", 2, leave.getAdditionalAbilityList("Choices").size());
        leave.setActivatingPlayer(opp);
        AssertJUnit.assertFalse("only as a sorcery", leave.canPlay());
        game.getPhaseHandler().devModeSet(PhaseType.MAIN1, opp);
        AssertJUnit.assertTrue(leave.canPlay());
    }

    @Test
    public void testMysteriousPlanet() {
        final Game game = start();
        final Player opp = game.getPlayers().get(0);
        final Player ai = game.getPlayers().get(1);
        final Card dreadmaw = addCard("Colossal Dreadmaw", ai);
        final Card bear = addCard("Runeclaw Bear", ai);
        dreadmaw.setSickness(false);
        final Card plane = planeswalk(game, ai, "Mysterious Planet");
        attack(game, ai, bear, opp);
        AssertJUnit.assertEquals("not yet", 0, tokens(ai, "Lander"));
        game.getPhaseHandler().devModeSet(PhaseType.MAIN2, ai);
        bear.setTapped(true);
        final SpellAbility station = plane.getSpellAbilities().stream().filter(s -> s.isKeyword(Keyword.STATION)).findFirst().orElse(null);
        AssertJUnit.assertNotNull(station);
        station.setActivatingPlayer(ai);
        AssertJUnit.assertTrue("from the command zone", station.canPlay());
        cast(game, ai, station);
        AssertJUnit.assertEquals(6, game.getCardState(plane).getCounters(CounterEnumType.CHARGE));
        bear.setTapped(false);
        attack(game, ai, bear, opp);
        AssertJUnit.assertEquals(1, tokens(ai, "Lander"));
        chaos(game, ai);
        AssertJUnit.assertEquals(1, dreadmaw.getCounters(CounterEnumType.P1P1));
        AssertJUnit.assertFalse(dreadmaw.isTapped());
    }

    @Test
    public void testJacesZendikar() {
        final Game game = start();
        final Player opp = game.getPlayers().get(0);
        final Player ai = game.getPlayers().get(1);
        final Card mountain = addCard("Mountain", ai);
        final Card forest = addCard("Forest", opp);
        forest.setTapped(true);
        planeswalk(game, ai, "Jace's Zendikar");
        final SpellAbility mana = mountain.getManaAbilities().get(0);
        mana.setActivatingPlayer(ai);
        AssertJUnit.assertTrue(ComputerUtil.handlePlayingSpellAbility(ai, mana, null));
        resolveAll(game);
        AssertJUnit.assertEquals("and one more", 2, ai.getManaPool().totalMana());
        ai.getManaPool().clearPool(false);
        final int life = opp.getLife();
        chaos(game, ai);
        AssertJUnit.assertTrue(forest.isTapped());
        AssertJUnit.assertEquals("two green, burned for", life - 2, opp.getLife());
        AssertJUnit.assertEquals(2, ai.getManaPool().totalMana());
    }

    @Test
    public void testUltimateTeamUp() {
        final Game game = start();
        final Player opp = game.getPlayers().get(0);
        final Player ai = game.getPlayers().get(1);
        final Card mystic = addCard("Llanowar Elves", ai);
        mystic.setSickness(false);
        addCard("Mountain", ai);
        final Card bear = addCard("Runeclaw Bear", ai);
        planeswalk(game, ai, "Ultimate Team-Up");
        final int life = opp.getLife();
        final Card bolt = addCardToZone("Lightning Bolt", ai, ZoneType.Hand);
        final SpellAbility plain = bolt.getFirstSpellAbility();
        plain.setActivatingPlayer(ai);
        plain.getTargets().add(opp);
        AssertJUnit.assertTrue(ComputerUtil.handlePlayingSpellAbility(ai, plain, null));
        resolveAll(game);
        AssertJUnit.assertEquals("no creature helped", life - 3, opp.getLife());

        final Card growth = addCardToZone("Giant Growth", ai, ZoneType.Hand);
        final SpellAbility sa = growth.getFirstSpellAbility();
        sa.setActivatingPlayer(ai);
        sa.getTargets().add(bear);
        AssertJUnit.assertTrue(ComputerUtil.handlePlayingSpellAbility(ai, sa, null));
        resolveAll(game);
        AssertJUnit.assertEquals("the Elves' mana paid for it, so it was copied", 8, bear.getNetPower());

        final Card dreadmaw = addCard("Colossal Dreadmaw", ai);
        dreadmaw.setSickness(false);
        addCard("Forest", ai);
        final Card again = addCardToZone("Giant Growth", ai, ZoneType.Hand);
        final SpellAbility base = again.getFirstSpellAbility();
        base.setActivatingPlayer(ai);
        final java.util.List<OptionalCostValue> costs = GameActionUtil.getOptionalCostValues(base);
        AssertJUnit.assertEquals("teamwork 4", 1, costs.size());
        AssertJUnit.assertEquals(OptionalCost.Teamwork, costs.get(0).getType());
        final SpellAbility team = GameActionUtil.addOptionalCosts(base, costs);
        team.getTargets().add(bear);
        cast(game, ai, team);
        AssertJUnit.assertTrue("helped", dreadmaw.isTapped() || bear.isTapped());
        AssertJUnit.assertEquals("copied only once each turn", 11, bear.getNetPower());
    }

    @Test
    public void testFracturedRealities() {
        final Game game = start();
        final Player ai = game.getPlayers().get(1);
        for (final String name : new String[] {"Jace's Capenna", "Bicycle Rack", "New Coopenna"}) {
            ai.getZone(ZoneType.PlanarDeck).add(Card.fromPaperCard(FModel.getMagicDb().getVariantCards().getCard(name), ai));
        }
        planeswalk(game, ai, "Fractured Realities");
        AssertJUnit.assertEquals("both planes at once", 2, game.getActivePlanes().size());
        AssertJUnit.assertEquals("its trigger on arrival, twice", 2, tokens(ai, "Angel"));
        ai.leaveCurrentPlane();
        ai.planeswalk(null);
        resolveAll(game);
        AssertJUnit.assertEquals("back to normal", 3, tokens(ai, "Pigeon"));
    }

    @Test
    public void testRule1043a() {
        final Game game = start();
        final Player opp = game.getPlayers().get(0);
        final Player ai = game.getPlayers().get(1);
        planeswalk(game, ai, "Rule 104.3a");
        final int crypts = count(ai, "Mana Crypt");
        AssertJUnit.assertEquals("one or the other", 1, crypts + tokens(opp, "Treasure"));
        if (crypts == 1) {
            AssertJUnit.assertTrue(findIn(ai, "Mana Crypt").isToken());
        }

        // the opponent can't draw an opening hand in the subgame, so the AI wins it
        for (int i = 0; i < 15; i++) {
            addCardToZone("Forest", ai, ZoneType.Library);
        }
        for (int i = 0; i < 3; i++) {
            addCardToZone("Island", opp, ZoneType.Library);
        }
        final int aiLife = ai.getLife();
        final int oppLife = opp.getLife();
        chaos(game, ai);
        AssertJUnit.assertEquals(aiLife, ai.getLife());
        AssertJUnit.assertEquals(oppLife - (oppLife + 1) / 2, opp.getLife());
        AssertJUnit.assertFalse(game.isGameOver());
    }
}
