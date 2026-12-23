package forge.ai;

import java.util.List;

import org.testng.AssertJUnit;
import org.testng.annotations.Test;

import forge.card.CardRules;
import forge.deck.CardPool;
import forge.deck.Deck;
import forge.deck.DeckFormat;
import forge.deck.DeckSection;
import forge.game.Game;
import forge.game.ability.AbilityKey;
import forge.game.ability.AbilityUtils;
import forge.game.card.Card;
import forge.game.card.CounterEnumType;
import forge.game.card.CounterType;
import forge.game.keyword.Keyword;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;
import forge.item.PaperCard;
import forge.model.FModel;

/** Prismatic Pride (PUNK): every card but Alesha. */
public class PrismaticPrideTest extends AITest {

    private Game game;
    private Player ai;
    private Player opp;

    private void start(int players) {
        game = players == 3 ? initAndCreateThreePlayerGame() : initAndCreateGame();
        opp = game.getPlayers().get(0);
        ai = game.getPlayers().get(1);
        for (Player p : game.getPlayers()) {
            fillLibrary(p, 20);
        }
        game.getPhaseHandler().devModeSet(PhaseType.MAIN1, ai);
        game.getAction().checkStateEffects(true);
    }

    private void sba() {
        game.getAction().checkStateEffects(true);
    }

    private void resolveAll() {
        do {
            playUntilStackClear(game);
            sba();
        } while (game.getStack().addAllTriggeredAbilitiesToStack());
    }

    private Card walker(String name, int loyalty, Player p) {
        Card c = addCard(name, p);
        c.setCounters(CounterEnumType.LOYALTY, loyalty);
        c.setSickness(false);
        return c;
    }

    private SpellAbility ability(Card c, String part) {
        for (SpellAbility sa : c.getSpellAbilities()) {
            if (sa.isActivatedAbility() && sa.toString().contains(part)) {
                sa.setActivatingPlayer(ai);
                return sa;
            }
        }
        throw new AssertionError(c + " has no ability with " + part + ": " + c.getSpellAbilities());
    }

    /** Pays the cost and puts it on the stack, then resolves everything. */
    private void use(SpellAbility sa) {
        AssertJUnit.assertTrue("can play " + sa, sa.canPlay());
        AssertJUnit.assertTrue("paid for " + sa, ComputerUtil.handlePlayingSpellAbility(ai, sa, null));
        resolveAll();
    }

    /** Puts the card's trigger's effect straight onto resolution, with its targets chosen by the test. */
    private SpellAbility svar(Card c, String name) {
        SpellAbility sa = forge.game.ability.AbilityFactory.getAbility(c, name);
        sa.setActivatingPlayer(c.getController());
        return sa;
    }

    private Card only(String name) {
        Card c = findCardWithName(game, name);
        AssertJUnit.assertNotNull(name, c);
        return c;
    }

    private static CardRules rules(String name) {
        PaperCard c = FModel.getMagicDb().getCommonCards().getCard(name);
        AssertJUnit.assertNotNull(name, c);
        return c.getRules();
    }

    private static boolean pair(String a, String b) {
        boolean ab = rules(a).canBePartnerCommanders(rules(b));
        AssertJUnit.assertEquals(a + "/" + b, ab, rules(b).canBePartnerCommanders(rules(a)));
        return ab;
    }

    @Test
    public void commanderPairs() {
        initAndCreateGame();
        AssertJUnit.assertTrue(pair("Chandra, Pride of Avishkar", "Nissa, Pride of Zendikar"));
        AssertJUnit.assertTrue(pair("Huatli, Inventor's Inspiration", "Saheeli, Poet's Muse"));
        AssertJUnit.assertTrue(pair("Ral, Smitten with Order", "Tomik, Devoted to Chaos"));
        AssertJUnit.assertTrue(pair("Alena, Frontline Rush", "Halana, Covering Fire"));
        AssertJUnit.assertTrue(pair("King Kynaios of Meletis", "King Tiro of Meletis"));
        AssertJUnit.assertTrue("a walker that can't command alone", pair("Chandra, Pride of Avishkar", "Nissa, Who Shakes the World"));
        AssertJUnit.assertTrue("a legendary creature with the name", pair("Nissa, Pride of Zendikar", "Chandra, Fire of Kaladesh"));
        AssertJUnit.assertTrue(pair("Ral, Smitten with Order", "Tomik, Distinguished Advokist"));
        AssertJUnit.assertFalse("a possessive isn't a Nissa card", pair("Chandra, Pride of Avishkar", "Nissa's Revelation"));
        AssertJUnit.assertFalse(pair("Chandra, Pride of Avishkar", "Saheeli, Poet's Muse"));
        AssertJUnit.assertFalse(pair("Chandra, Pride of Avishkar", "Ral, Smitten with Order"));
        AssertJUnit.assertFalse("the old card with both kings", pair("King Tiro of Meletis", "Kynaios and Tiro of Meletis"));
        AssertJUnit.assertFalse(pair("Ashiok, Genderfear", "Nissa, Pride of Zendikar"));
        for (String n : new String[] {"Ashiok, Genderfear", "Chandra, Pride of Avishkar", "Nissa, Pride of Zendikar",
                "Huatli, Inventor's Inspiration", "Saheeli, Poet's Muse", "Ral, Smitten with Order"}) {
            AssertJUnit.assertTrue(n, DeckFormat.Commander.isLegalCommander(rules(n)));
        }
        AssertJUnit.assertFalse(DeckFormat.Commander.isLegalCommander(rules("Nissa, Who Shakes the World")));
    }

    private String deckProblem(String... commanders) {
        Deck d = new Deck("pride");
        CardPool cmd = d.getOrCreate(DeckSection.Commander);
        for (String c : commanders) {
            cmd.add(FModel.getMagicDb().getCommonCards().getCard(c));
        }
        return DeckFormat.Commander.getCommanderConformanceProblem(d);
    }

    @Test
    public void commanderPairsAreLegalInADeck() {
        initAndCreateGame();
        AssertJUnit.assertNull(deckProblem("Chandra, Pride of Avishkar", "Nissa, Who Shakes the World"));
        AssertJUnit.assertNull(deckProblem("Nissa, Who Shakes the World", "Chandra, Pride of Avishkar"));
        AssertJUnit.assertNull(deckProblem("King Kynaios of Meletis", "King Tiro of Meletis"));
        AssertJUnit.assertNull(deckProblem("Tomik, Devoted to Chaos", "Ral, Smitten with Order"));
        AssertJUnit.assertNull("Tomik names any Ral card", deckProblem("Tomik, Devoted to Chaos", "Ral, Izzet Viceroy"));
        AssertJUnit.assertNotNull(deckProblem("Nissa, Who Shakes the World"));
        AssertJUnit.assertNotNull(deckProblem("Chandra, Pride of Avishkar", "Saheeli, Poet's Muse"));
    }

    @Test
    public void alenaAndHalanaHelpAnotherCreature() {
        start(2);
        Card alena = addCard("Alena, Frontline Rush", ai);
        Card bears = addCard("Grizzly Bears", ai);
        SpellAbility pump = svar(alena, "TrigPump");
        AssertJUnit.assertFalse("another", pump.canTarget(alena));
        pump.getTargets().add(bears);
        pump.resolve();
        AssertJUnit.assertEquals(3, bears.getNetPower());
        AssertJUnit.assertTrue(bears.hasKeyword(Keyword.HASTE));

        Card halana = addCard("Halana, Covering Fire", ai);
        halana.setCounters(CounterEnumType.P1P1, 2);
        SpellAbility put = svar(halana, "TrigPutCounter");
        put.getTargets().add(bears);
        put.resolve();
        AssertJUnit.assertEquals(3, bears.getCounters(CounterEnumType.P1P1));
    }

    @Test
    public void kingsShareWithTheTargetOpponent() {
        start(3);
        Player third = game.getPlayers().get(2);
        SpellAbility draw = svar(addCard("King Kynaios of Meletis", ai), "TrigDraw");
        draw.getTargets().add(opp);
        draw.resolve();
        AssertJUnit.assertEquals(1, ai.getCardsIn(ZoneType.Hand).size());
        AssertJUnit.assertEquals(1, opp.getCardsIn(ZoneType.Hand).size());
        AssertJUnit.assertEquals(0, third.getCardsIn(ZoneType.Hand).size());

        addCardToZone("Forest", ai, ZoneType.Library);
        addCardToZone("Island", opp, ZoneType.Library);
        SpellAbility search = svar(addCard("King Tiro of Meletis", ai), "TrigSearch");
        search.getTargets().add(opp);
        search.resolve();
        AssertJUnit.assertTrue(only("Forest").isTapped());
        AssertJUnit.assertEquals(ai, only("Forest").getController());
        AssertJUnit.assertEquals(opp, only("Island").getController());
    }

    @Test
    public void chandra() {
        start(2);
        Card chandra = walker("Chandra, Pride of Avishkar", 4, ai);
        use(ability(chandra, "3/1 red"));
        Card el = only("Elemental Token");
        AssertJUnit.assertEquals(3, el.getNetPower());
        AssertJUnit.assertTrue("the new one too", el.hasKeyword(Keyword.HASTE));
        AssertJUnit.assertEquals(5, chandra.getCurrentLoyalty());

        chandra.setCounters(CounterEnumType.LOYALTY, 8);
        chandra.resetActivationsPerTurn();
        use(ability(chandra, "emblem"));
        Card giant = addCardToZone("Hill Giant", ai, ZoneType.Hand);
        Card bears = addCardToZone("Grizzly Bears", ai, ZoneType.Hand);
        sba();
        SpellAbility free = freeCast(giant);
        AssertJUnit.assertNotNull("one free spell", free);
        AssertJUnit.assertTrue(ComputerUtil.handlePlayingSpellAbility(ai, free, null));
        resolveAll();
        AssertJUnit.assertTrue(game.getCardState(giant).isInPlay());
        SpellAbility second = freeCast(bears);
        AssertJUnit.assertTrue("only once each turn", second == null || !second.canPlay());
        game.getPhaseHandler().devModeSet(PhaseType.MAIN1, opp);
        Card flash = addCardToZone("Shock", ai, ZoneType.Hand);
        sba();
        AssertJUnit.assertNull("not on another turn", freeCast(flash));
    }

    private SpellAbility freeCast(Card c) {
        for (SpellAbility sa : forge.game.GameActionUtil.getAlternativeCosts(c.getFirstSpellAbility(), ai, false)) {
            sa.setActivatingPlayer(ai);
            if (sa.getPayCosts().getTotalMana().isZero() && sa.getMayPlay() != null && sa.canPlay()) {
                return sa;
            }
        }
        return null;
    }

    @Test
    public void nissa() {
        start(2);
        Card nissa = walker("Nissa, Pride of Zendikar", 5, ai);
        Card chandra = walker("Chandra, Pride of Avishkar", 4, ai);
        use(ability(nissa, "2/2 green"));
        Card el = only("Elemental Token");
        AssertJUnit.assertTrue(el.isGreen());
        nissa.resetActivationsPerTurn();
        SpellAbility x = ability(nissa, "Put X");
        x.setXManaCostPaid(3);
        AssertJUnit.assertTrue(ComputerUtil.handlePlayingSpellAbility(ai, x, null));
        resolveAll();
        AssertJUnit.assertEquals(1, nissa.getCurrentLoyalty());
        AssertJUnit.assertEquals(3, el.getCounters(CounterEnumType.P1P1));
        AssertJUnit.assertEquals(7, chandra.getCurrentLoyalty());
    }

    @Test
    public void huatliAndSaheeliTradeNotes() {
        start(2);
        Card huatli = walker("Huatli, Inventor's Inspiration", 3, ai);
        Card saheeli = walker("Saheeli, Poet's Muse", 3, ai);
        use(ability(huatli, "green Note"));
        Card note = only("Note Token");
        AssertJUnit.assertTrue(note.isGreen() && note.isArtifact() && !note.isCreature() && note.getType().hasSubtype("Note"));
        use(ability(saheeli, "draw two"));
        AssertJUnit.assertEquals(2, ai.getCardsIn(ZoneType.Hand).size());
        AssertJUnit.assertNull(findCardWithName(game, "Note Token"));
        AssertJUnit.assertEquals("3 - 1 + 2 from Huatli's Note", 4, saheeli.getCurrentLoyalty());

        saheeli.resetActivationsPerTurn();
        use(ability(saheeli, "blue Note"));
        AssertJUnit.assertTrue(only("Note Token").isBlue());
        huatli.resetActivationsPerTurn();
        addCardToZone("Forest", ai, ZoneType.Library);
        addCardToZone("Forest", ai, ZoneType.Library);
        use(ability(huatli, "basic land"));
        AssertJUnit.assertTrue(only("Forest").isTapped());
        AssertJUnit.assertEquals("4 - 1 + 2", 5, huatli.getCurrentLoyalty());

        huatli.resetActivationsPerTurn();
        huatli.setCounters(CounterEnumType.LOYALTY, 5);
        use(ability(huatli, "basic land"));
        AssertJUnit.assertEquals("no Note, no land", 1, countCardsWithName(game, "Forest"));

        saheeli.resetActivationsPerTurn();
        saheeli.setCounters(CounterEnumType.LOYALTY, 9);
        use(ability(saheeli, "Dinosaur"));
        AssertJUnit.assertEquals(5, countCardsWithName(game, "Dinosaur Token"));
        Card dino = only("Dinosaur Token");
        AssertJUnit.assertTrue(dino.isColorless() && dino.isArtifact() && dino.getNetPower() == 3);
        addToken("c_a_food_sac", opp);
        huatli.resetActivationsPerTurn();
        huatli.setCounters(CounterEnumType.LOYALTY, 8);
        use(ability(huatli, "For each token"));
        AssertJUnit.assertEquals(10, countCardsWithName(game, "Dinosaur Token"));
        AssertJUnit.assertEquals("only yours", 1, countCardsWithName(game, "Food Token"));
    }

    @Test
    public void ral() {
        start(2);
        Card ral = walker("Ral, Smitten with Order", 4, ai);
        Card tomik = addCard("Tomik, Distinguished Advokist", ai);
        Card bears = addCard("Grizzly Bears", ai);
        for (Card c : new Card[] {tomik, bears}) {
            SpellAbility pump = ability(ral, "+1/+1");
            pump.resetTargets();
            pump.getTargets().add(c);
            AbilityUtils.resolve(pump);
        }
        AssertJUnit.assertTrue(tomik.hasKeyword(Keyword.DOUBLE_STRIKE));
        AssertJUnit.assertEquals(3, bears.getNetPower());
        AssertJUnit.assertFalse(bears.hasKeyword(Keyword.DOUBLE_STRIKE));

        Card shock = addCardToZone("Shock", ai, ZoneType.Graveyard);
        Card giant = addCardToZone("Hill Giant", ai, ZoneType.Graveyard);
        Card theirs = addCardToZone("Shock", opp, ZoneType.Graveyard);
        addCard("Mountain", ai);
        ral.setCounters(CounterEnumType.LOYALTY, 9);
        use(ability(ral, "flashback"));
        sba();
        AssertJUnit.assertTrue(shock.hasKeyword(Keyword.FLASHBACK));
        AssertJUnit.assertTrue(shock.hasKeyword(Keyword.STORM));
        AssertJUnit.assertFalse(giant.hasKeyword(Keyword.FLASHBACK));
        AssertJUnit.assertFalse(theirs.hasKeyword(Keyword.FLASHBACK));
        SpellAbility fb = null;
        for (SpellAbility sa : forge.game.GameActionUtil.getAlternativeCosts(shock.getFirstSpellAbility(), ai, false)) {
            if (sa.isFlashback()) {
                fb = sa;
            }
        }
        AssertJUnit.assertEquals("{1}", fb.getPayCosts().getTotalMana().toString());
        ai.addSpellCastThisTurn();
        fb.setActivatingPlayer(ai);
        fb.getTargets().add(opp);
        int life = opp.getLife();
        AssertJUnit.assertTrue(ComputerUtil.handlePlayingSpellAbility(ai, fb, null));
        game.getStack().addAllTriggeredAbilitiesToStack();
        AssertJUnit.assertTrue("storm triggered", game.getStack().size() > 1);
        resolveAll();
        AssertJUnit.assertTrue(opp.getLife() < life || ai.getGame().getCardState(shock).isInZone(ZoneType.Exile));
        AssertJUnit.assertTrue(game.getCardState(shock).isInZone(ZoneType.Exile));
    }

    @Test
    public void tomikRaisesOnlyRalsLoyalty() {
        start(2);
        addCard("Tomik, Devoted to Chaos", ai);
        Card ral = walker("Ral, Smitten with Order", 4, ai);
        Card nissa = walker("Nissa, Pride of Zendikar", 3, ai);
        SpellAbility pump = ability(ral, "+1/+1");
        pump.getTargets().add(only("Tomik, Devoted to Chaos"));
        use(pump);
        AssertJUnit.assertEquals(6, ral.getCurrentLoyalty());
        use(ability(nissa, "2/2 green"));
        AssertJUnit.assertEquals(2, nissa.getCurrentLoyalty());
    }

    @Test
    public void ashiokSpendsLoyaltyOnDeceit() {
        start(2);
        Card ashiok = walker("Ashiok, Genderfear", 4, ai);
        Card nissa = walker("Nissa, Pride of Zendikar", 3, ai);
        use(ability(ashiok, "top two"));
        AssertJUnit.assertEquals(2, opp.getCardsIn(ZoneType.Exile).size());
        AssertJUnit.assertEquals(18, opp.getCardsIn(ZoneType.Library).size());
        CounterType deceit = CounterType.getType("DECEIT");
        for (Card c : opp.getCardsIn(ZoneType.Exile)) {
            AssertJUnit.assertEquals(1, c.getCounters(deceit));
        }
        Card giant = addCard("Hill Giant", opp);
        ashiok.resetActivationsPerTurn();
        SpellAbility exile = ability(ashiok, "Exile target creature");
        exile.getTargets().add(giant);
        use(exile);
        Card exiled = game.getCardState(giant);
        AssertJUnit.assertTrue(exiled.isInZone(ZoneType.Exile));
        AssertJUnit.assertEquals(1, exiled.getCounters(deceit));
        AssertJUnit.assertEquals(2, ashiok.getCurrentLoyalty());

        Card plain = addCardToZone("Grizzly Bears", ai, ZoneType.Hand);
        sba();
        AssertJUnit.assertFalse("loyalty pays for nothing else",
                ComputerUtilMana.canPayManaCost(prepare(plain.getFirstSpellAbility()), ai, 0, false));
        SpellAbility cast = null;
        for (SpellAbility sa : forge.game.GameActionUtil.getAlternativeCosts(exiled.getFirstSpellAbility(), ai, false)) {
            if (sa.getMayPlay() != null) {
                cast = sa;
            }
        }
        AssertJUnit.assertNotNull(cast);
        cast.setActivatingPlayer(ai);
        AssertJUnit.assertTrue(cast.canPlay());
        AssertJUnit.assertTrue("four loyalty for {3}{R}", ComputerUtil.handlePlayingSpellAbility(ai, cast, null));
        resolveAll();
        AssertJUnit.assertEquals(ai, game.getCardState(giant).getController());
        int left = (game.getCardState(ashiok).isInPlay() ? ashiok.getCurrentLoyalty() : 0)
                + (game.getCardState(nissa).isInPlay() ? nissa.getCurrentLoyalty() : 0);
        AssertJUnit.assertEquals(1, left);

        game.getPhaseHandler().devModeSet(PhaseType.MAIN1, opp);
        sba();
        for (Card w : ai.getCardsIn(ZoneType.Battlefield)) {
            AssertJUnit.assertTrue(w.getManaAbilities().stream().noneMatch(m -> m.toString().contains("deceit")));
        }
    }

    @Test
    public void felotharVotes() {
        start(3);
        Card felothar = addCard("Felothar, Rights and Wrongs", ai);
        felothar.setSickness(false);
        SpellAbility vote = svar(felothar, "TrigVote");
        AbilityUtils.resolve(vote);
        int war = felothar.getCounters(CounterEnumType.P1P1);
        int peace = ai.getCardsIn(ZoneType.Hand).size();
        AssertJUnit.assertEquals(3, war + peace);
        AssertJUnit.assertEquals(20 - peace, ai.getLife());

        start(3);
        felothar = addCard("Felothar, Rights and Wrongs", ai);
        Player third = game.getPlayers().get(2);
        SpellAbility forWar = svar(felothar, "DBWar");
        felothar.addRemembered(third);
        AbilityUtils.resolve(forWar);
        felothar.clearRemembered();
        sba();
        AssertJUnit.assertEquals(1, felothar.getCounters(CounterEnumType.P1P1));
        AssertJUnit.assertEquals(List.of(third), forge.game.staticability.StaticAbilityMustAttack.entitiesMustAttack(felothar));
    }

    @Test
    public void nikoExilesUntilTheShardLeaves() {
        start(2);
        addCard("Grizzly Bears", ai);
        addCard("Hill Giant", ai);
        Card niko = addCard("Niko, Spark of Victory", ai);
        niko.setSickness(false);
        AbilityUtils.resolve(svar(niko, "TrigToken"));
        AssertJUnit.assertEquals(2, countCardsWithName(game, "Shard Token"));
        Card theirs = addCard("Serra Angel", opp);
        addCards("Plains", 4, ai);
        Card shard = only("Shard Token");
        sba();
        SpellAbility exile = ability(niko, "Exile another");
        exile.getTargets().add(theirs);
        exile.getSubAbility().getTargets().add(shard);
        use(exile);
        AssertJUnit.assertTrue(game.getCardState(theirs).isInZone(ZoneType.Exile));
        AssertJUnit.assertEquals("four mana for theirs", 4, ai.getCardsIn(ZoneType.Battlefield).stream().filter(c -> c.isLand() && c.isTapped()).count());
        game.getAction().destroy(shard, null, false, AbilityKey.newMap());
        resolveAll();
        AssertJUnit.assertTrue(game.getCardState(theirs).isInPlay());

        niko.setTapped(false);
        for (Card c : ai.getCardsIn(ZoneType.Battlefield)) {
            c.setTapped(false);
        }
        exile = ability(niko, "Exile another");
        exile.resetTargets();
        exile.getSubAbility().resetTargets();
        exile.getTargets().add(only("Hill Giant"));
        Card second = only("Shard Token");
        exile.getSubAbility().getTargets().add(second);
        AssertJUnit.assertTrue(ComputerUtil.handlePlayingSpellAbility(ai, exile, null));
        AssertJUnit.assertEquals("one mana for yours", 1, ai.getCardsIn(ZoneType.Battlefield).stream().filter(c -> c.isLand() && c.isTapped()).count());
        game.getAction().destroy(second, null, false, AbilityKey.newMap());
        resolveAll();
        AssertJUnit.assertTrue("the Shard was already gone", only("Hill Giant").isInPlay());
    }

    @Test
    public void roccoCountsTimesAnyoneGainedLife() {
        start(2);
        Card rocco = addCard("Rocco, Snack Supplier", ai);
        rocco.setSickness(false);
        AbilityUtils.resolve(svar(rocco, "TrigToken"));
        AssertJUnit.assertEquals(2, countCardsWithName(game, "Food Token"));
        Card food = only("Food Token");
        int life = opp.getLife();
        addCards("Plains", 6, ai);
        food.setSickness(false);
        use(ability(food, "3 life"));
        AssertJUnit.assertEquals(life + 3, opp.getLife());
        SpellAbility search = ability(rocco, "Search");
        AssertJUnit.assertEquals("twice, by different players", 2, AbilityUtils.calculateAmount(rocco, "X", search));
        addCardToZone("Hill Giant", ai, ZoneType.Library);
        use(search);
        AssertJUnit.assertTrue(only("Runeclaw Bear").isInPlay());
        AssertJUnit.assertNull(findCardWithName(game, "Hill Giant"));
    }

    @Test
    public void segante() {
        start(2);
        Card segante = addCard("Segante, Doing Crimes", ai);
        Card theirs = addCard("Hill Giant", opp);
        Card mine = addCard("Grizzly Bears", ai);
        addCards("Swamp", 3, ai);
        addCards("Forest", 1, ai);
        sba();
        SpellAbility pump = ability(segante, "-X/-X");
        pump.setXManaCostPaid(2);
        pump.getTargets().add(theirs);
        pump.getSubAbility().getTargets().add(mine);
        use(pump);
        AssertJUnit.assertEquals(1, theirs.getNetPower());
        AssertJUnit.assertEquals(4, mine.getNetToughness());

        opp.loseLife(4, false, false, null);
        SpellAbility gain = svar(segante, "TrigGainLife");
        gain.getTargets().add(ai);
        AbilityUtils.resolve(gain);
        AssertJUnit.assertEquals(24, ai.getLife());
        AssertJUnit.assertEquals("you gained it", 0, ai.getCardsIn(ZoneType.Hand).size());
        gain.resetTargets();
        gain.getTargets().add(opp);
        AbilityUtils.resolve(gain);
        AssertJUnit.assertEquals(20, opp.getLife());
        AssertJUnit.assertEquals(1, ai.getCardsIn(ZoneType.Hand).size());
        addCard("Erebos, God of the Dead", ai);
        sba();
        AbilityUtils.resolve(gain);
        AssertJUnit.assertEquals("nobody gained", 1, ai.getCardsIn(ZoneType.Hand).size());
    }

    @Test
    public void xantchaTakesANameAndATypeAndKeepsThem() {
        start(2);
        for (int i = 0; i < 30; i++) {
            addCardToZone("Llanowar Elves", ai, ZoneType.Library);
        }
        addCards("Swamp", 4, ai);
        addCards("Mountain", 2, ai);
        Card card = addCardToZone("Xantcha, Contains Multitudes", ai, ZoneType.Hand);
        sba();
        AssertJUnit.assertTrue(ComputerUtil.handlePlayingSpellAbility(ai, prepare(card.getFirstSpellAbility()), null));
        resolveAll();
        Card xantcha = game.getCardState(card);
        AssertJUnit.assertTrue(xantcha.isInPlay());
        AssertJUnit.assertEquals("Llanowar Elves", xantcha.getName());
        AssertJUnit.assertTrue(xantcha.getType().hasCreatureType("Elf") || xantcha.getType().hasCreatureType("Druid"));
        AssertJUnit.assertFalse(xantcha.getType().hasCreatureType("Phyrexian"));

        Card a = addCard("Grizzly Bears", ai);
        Card b = addCard("Grizzly Bears", ai);
        Card theirs = addCard("Grizzly Bears", opp);
        sba();
        use(ability(xantcha, "Choose a name"));
        AssertJUnit.assertEquals(3, a.getNetPower());
        AssertJUnit.assertEquals(3, b.getNetPower());
        AssertJUnit.assertEquals(2, theirs.getNetPower());
        AssertJUnit.assertEquals("she keeps the name she entered with", "Llanowar Elves", xantcha.getName());
        AssertJUnit.assertEquals(4, xantcha.getNetPower());
        AssertJUnit.assertTrue(a.hasKeyword(Keyword.DEATHTOUCH) || a.hasKeyword(Keyword.MENACE) || a.hasKeyword(Keyword.HASTE));
    }

    private SpellAbility prepare(SpellAbility sa) {
        sa.setActivatingPlayer(ai);
        return sa;
    }

    /** The active player attacks the other with a creature; returns whether Yahenni's trigger took 3 from them. */
    private boolean yahenni(Player attacker, int attackerLife, int defenderLife) {
        start(3);
        Card y = addCard("Yahenni, Slayer", ai);
        y.setCounters(CounterEnumType.TIME, 4);
        Player active = attacker == null ? ai : game.getPlayers().get(2);
        Player defender = game.getPlayers().get(0);
        active.setLife(attackerLife, null);
        defender.setLife(defenderLife, null);
        Card giant = addCard("Hill Giant", active);
        giant.setSickness(false);
        game.getPhaseHandler().devModeSet(PhaseType.COMBAT_DECLARE_ATTACKERS, active);
        sba();
        forge.game.combat.Combat combat = new forge.game.combat.Combat(active);
        combat.addAttacker(giant, defender);
        game.getPhaseHandler().setCombat(combat);
        java.util.Map<AbilityKey, Object> params = AbilityKey.newMap();
        params.put(AbilityKey.Attackers, new forge.game.card.CardCollection(giant));
        params.put(AbilityKey.AttackingPlayer, active);
        params.put(AbilityKey.AttackedTarget, List.of(defender));
        game.getTriggerHandler().runTrigger(forge.game.trigger.TriggerType.AttackersDeclaredOneTarget, params, false);
        game.getTriggerHandler().runWaitingTriggers();
        boolean queued = game.getStack().addAllTriggeredAbilitiesToStack();
        while (!game.getStack().isEmpty()) {
            game.getStack().resolveStack();
        }
        AssertJUnit.assertEquals(queued, active.getLife() == attackerLife - 3);
        return queued;
    }

    @Test
    public void yahenniPunishesBullies() {
        start(3);
        AssertJUnit.assertTrue(yahenni(game.getPlayers().get(2), 20, 10));
        AssertJUnit.assertFalse("same life", yahenni(game.getPlayers().get(2), 20, 20));
        AssertJUnit.assertFalse(yahenni(game.getPlayers().get(2), 10, 20));
        AssertJUnit.assertFalse("you aren't an opponent", yahenni(null, 20, 10));
    }

    @Test
    public void yumaPassesCountersToKirri() {
        start(2);
        Card yuma = addCard("Yuma, Plant Parent", ai);
        AbilityUtils.resolve(svar(yuma, "TrigToken"));
        Card kirri = only("Kirri");
        AssertJUnit.assertTrue(kirri.getType().isLegendary() && kirri.isGreen() && kirri.getNetPower() == 4 && kirri.getNetToughness() == 2);
        sba();
        forge.game.GameEntityCounterTable table = new forge.game.GameEntityCounterTable();
        yuma.addCounter(CounterEnumType.P1P1, 2, ai, table);
        yuma.addCounter(CounterEnumType.CHARGE, 1, ai, table);
        table.replaceCounterEffect(game, null);
        resolveAll();
        AssertJUnit.assertEquals(2, kirri.getCounters(CounterEnumType.P1P1));
        AssertJUnit.assertEquals(1, kirri.getCounters(CounterEnumType.CHARGE));
        AssertJUnit.assertEquals(2, yuma.getCounters(CounterEnumType.P1P1));
    }

    @Test
    public void zinniaIsLentOutGoadedInMultiplayer() {
        for (int players = 2; players <= 3; players++) {
            start(players);
            Card zinnia = addCard("Zinnia, Born for the Stage", ai);
            zinnia.setTapped(true);
            SpellAbility lend = svar(zinnia, "TrigGainControl");
            lend.setTriggeringObject(AbilityKey.Player, opp);
            AbilityUtils.resolve(lend);
            sba();
            AssertJUnit.assertEquals(players + " players", players == 3 ? opp : ai, zinnia.getController());
            AssertJUnit.assertEquals(players == 3, zinnia.isGoaded());
            AssertJUnit.assertEquals(players == 2, zinnia.isTapped());
        }
        Card bears = addCard("Grizzly Bears", ai);
        Card theirs = addCard("Hill Giant", opp);
        bears.setCounters(CounterEnumType.P1P1, 1);
        sba();
        SpellAbility flicker = svar(only("Zinnia, Born for the Stage"), "TrigExile");
        flicker.getTargets().add(bears);
        AbilityUtils.handleRemembering(flicker);
        AbilityUtils.resolve(flicker);
        Card back = game.getCardState(bears);
        AssertJUnit.assertTrue(back.isInPlay());
        AssertJUnit.assertEquals(0, back.getCounters(CounterEnumType.P1P1));
        AssertJUnit.assertTrue(theirs.isInPlay());
    }

    private static final java.util.Set<String> TRANS_CHARACTERS = java.util.Set.of("Alesha, Who Laughs at Fate",
            "Alesha, Who Makes History", "Alesha, Who Smiles at Death", "Arcee, Sharpshooter", "Cadira, Caller of the Small",
            "Felothar, Dawn of the Abzan", "Felothar, Rights and Wrongs", "Felothar the Steadfast",
            "Gray and Adira, Forever Joined", "Klement, Novice Acolyte", "Rose Noble", "Segante, Doing Crimes", "Xantcha, Contains Multitudes",
            "Xantcha, Sleeper Agent", "Yuma, Plant Parent", "Yuma, Proud Protector");

    /** The rule covers the ten approved characters' cards and nothing else in the card pool, a new card included. */
    @Test
    public void aleshaAllowsTransCharacters() {
        initAndCreateGame();
        java.util.List<forge.deck.DeckRuleColorIdentity> ciRules = new java.util.ArrayList<>();
        for (forge.deck.DeckRule r : forge.deck.DeckRule.parseAll(
                FModel.getMagicDb().getCommonCards().getCard("Alesha, Who Makes History"))) {
            if (r instanceof forge.deck.DeckRuleColorIdentity) {
                ciRules.add((forge.deck.DeckRuleColorIdentity) r);
            }
        }
        AssertJUnit.assertEquals(1, ciRules.size());
        java.util.Set<String> allowed = new java.util.TreeSet<>();
        for (PaperCard c : FModel.getMagicDb().getCommonCards().getUniqueCards()) {
            if (!c.getRules().getType().isBasicLand() && DeckFormat.allowsOffColorIdentity(ciRules, c)) {
                allowed.add(c.getName());
            }
        }
        AssertJUnit.assertEquals(new java.util.TreeSet<>(TRANS_CHARACTERS), allowed);
    }

    private String aleshaDeckProblem(String... cards) {
        Deck d = new Deck("alesha");
        d.getOrCreate(DeckSection.Commander).add(FModel.getMagicDb().getCommonCards().getCard("Alesha, Who Makes History"));
        for (String c : cards) {
            d.getMain().add(FModel.getMagicDb().getCommonCards().getCard(c));
        }
        d.getMain().add(FModel.getMagicDb().getCommonCards().getCard("Mountain"), 99 - cards.length);
        return DeckFormat.Commander.getDeckConformanceProblem(d);
    }

    @Test
    public void aleshaDecks() {
        initAndCreateGame();
        AssertJUnit.assertNull(aleshaDeckProblem("Cadira, Caller of the Small", "Rose Noble", "Yuma, Proud Protector",
                "Gray and Adira, Forever Joined", "Felothar the Steadfast", "Segante, Doing Crimes", "Forest", "Island"));
        AssertJUnit.assertNotNull("nonbinary characters aren't on the list", aleshaDeckProblem("Hallar, the Firefletcher"));
        AssertJUnit.assertNotNull(aleshaDeckProblem("Grizzly Bears"));
        AssertJUnit.assertNotNull(aleshaDeckProblem("Temple Garden"));
    }

    private Card returnWithAlesha(boolean attacking, boolean dies, String... blockers) {
        start(2);
        Card alesha = addCard("Alesha, Who Makes History", ai);
        alesha.setSickness(false);
        for (String b : blockers) {
            addCard(b, opp);
        }
        Card bears = addCardToZone("Grizzly Bears", ai, ZoneType.Graveyard);
        addCardToZone("Hill Giant", ai, ZoneType.Graveyard);
        addCardToZone("Grizzly Bears", opp, ZoneType.Graveyard);
        sba();
        if (attacking) {
            game.getPhaseHandler().devModeSet(PhaseType.COMBAT_DECLARE_ATTACKERS, ai);
            game.getPhaseHandler().setCombat(new forge.game.combat.Combat(ai));
            game.getCombat().addAttacker(alesha, opp);
        }
        SpellAbility back = svar(alesha, "TrigReturn");
        AssertJUnit.assertEquals("only your own small creature card", java.util.List.of(bears),
                new java.util.ArrayList<>(forge.game.card.CardUtil.getValidCardsToTarget(back)));
        back.getTargets().add(bears);
        if (dies) {
            game.getAction().destroy(alesha, null, false, forge.game.ability.AbilityKey.newMap());
            AssertJUnit.assertTrue(game.getCardState(alesha).isInZone(ZoneType.Graveyard));
        }
        AbilityUtils.resolve(back);
        Card now = game.getCardState(bears);
        AssertJUnit.assertTrue(now.isInZone(ZoneType.Battlefield));
        return now;
    }

    @Test
    public void aleshaReturnsAnAttacker() {
        Card c = returnWithAlesha(true, false);
        AssertJUnit.assertTrue(c.isTapped());
        AssertJUnit.assertEquals(opp, game.getCombat().getDefenderByAttacker(c));
        c = returnWithAlesha(true, true);
        AssertJUnit.assertTrue("she was attacking when she died", c.isTapped() && c.isAttacking());
    }

    @Test
    public void aleshaMayKeepItHome() {
        Card c = returnWithAlesha(false, false);
        AssertJUnit.assertFalse("she only entered", c.isTapped());
        c = returnWithAlesha(true, false, "Hill Giant");
        AssertJUnit.assertFalse("the AI won't throw it at a bigger blocker", c.isTapped() || c.isAttacking());
    }

    @Test
    public void aleshaTriggersOnEnteringAndAttacking() {
        start(2);
        addCardToZone("Grizzly Bears", ai, ZoneType.Graveyard);
        addCards("Badlands", 3, ai);
        addCards("Plateau", 2, ai);
        Card alesha = addCardToZone("Alesha, Who Makes History", ai, ZoneType.Hand);
        sba();
        use(alesha.getFirstSpellAbility());
        AssertJUnit.assertTrue(only("Grizzly Bears").isInZone(ZoneType.Battlefield));
        AssertJUnit.assertFalse(only("Grizzly Bears").isTapped());

        start(2);
        alesha = addCard("Alesha, Who Makes History", ai);
        alesha.setSickness(false);
        addCardToZone("Grizzly Bears", ai, ZoneType.Graveyard);
        sba();
        playUntilPhase(game, PhaseType.COMBAT_DECLARE_BLOCKERS);
        AssertJUnit.assertTrue("the AI attacked with her", alesha.isTapped());
        AssertJUnit.assertTrue(only("Grizzly Bears").isInZone(ZoneType.Battlefield));
        AssertJUnit.assertTrue(only("Grizzly Bears").isAttacking());
    }
}
