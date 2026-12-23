package forge.ai;

import java.util.Map;

import org.testng.AssertJUnit;
import org.testng.annotations.Test;

import forge.card.CardRules;
import forge.game.Game;
import forge.game.ability.AbilityFactory;
import forge.game.ability.AbilityKey;
import forge.game.ability.AbilityUtils;
import forge.game.card.Card;
import forge.game.card.CardCollection;
import forge.game.card.CounterEnumType;
import forge.game.card.CounterType;
import forge.game.combat.Combat;
import forge.game.keyword.Keyword;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.trigger.TriggerType;
import forge.game.zone.ZoneType;
import forge.item.PaperCard;
import forge.model.FModel;

/** Unknown Event's November 2026 cards, and Feldon's Candy Cane. */
public class UnknownEvent202611Test extends AITest {

    private Game game;
    private Player ai;
    private Player opp;

    private void start() {
        game = initAndCreateGame();
        opp = game.getPlayers().get(0);
        ai = game.getPlayers().get(1);
        for (Player p : game.getPlayers()) {
            fillLibrary(p, 20);
        }
        game.getPhaseHandler().devModeSet(PhaseType.MAIN1, ai);
        sba();
    }

    private void sba() {
        game.getAction().checkStateEffects(true);
    }

    /** Resolves the stack without letting the game move on to another step. */
    private void resolveStack() {
        sba();
        game.getTriggerHandler().runWaitingTriggers();
        game.getStack().addAllTriggeredAbilitiesToStack();
        while (!game.getStack().isEmpty()) {
            game.getStack().resolveStack();
            sba();
            game.getTriggerHandler().runWaitingTriggers();
            game.getStack().addAllTriggeredAbilitiesToStack();
        }
    }

    private SpellAbility svar(Card c, String name) {
        SpellAbility sa = AbilityFactory.getAbility(c, name);
        sa.setActivatingPlayer(c.getController());
        return sa;
    }

    private void run(SpellAbility sa) {
        AbilityUtils.handleRemembering(sa);
        AbilityUtils.resolve(sa);
        sba();
    }

    private void cast(Card c, Card target) {
        SpellAbility sa = c.getFirstSpellAbility();
        sa.setActivatingPlayer(c.getOwner());
        if (target != null) {
            sa.getTargets().add(target);
        }
        AssertJUnit.assertTrue("cast " + c, ComputerUtil.handlePlayingSpellAbility(c.getOwner(), sa, null));
        resolveStack();
    }

    private SpellAbility ability(Card c, String part) {
        for (SpellAbility sa : c.getSpellAbilities()) {
            if (sa.isActivatedAbility() && sa.toString().contains(part)) {
                sa.setActivatingPlayer(c.getController());
                return sa;
            }
        }
        throw new AssertionError(c + " has no ability with " + part + ": " + c.getSpellAbilities());
    }

    private void use(SpellAbility sa) {
        AssertJUnit.assertTrue("can play " + sa, sa.canPlay());
        AssertJUnit.assertTrue("paid for " + sa, ComputerUtil.handlePlayingSpellAbility(sa.getActivatingPlayer(), sa, null));
        resolveStack();
    }

    private static CardRules rules(String name) {
        PaperCard c = FModel.getMagicDb().getCommonCards().getCard(name);
        AssertJUnit.assertNotNull(name, c);
        return c.getRules();
    }

    @Test
    public void redSmotheringTithe() {
        start();
        addCard("Red Smothering Tithe", ai);
        sba();
        int life = opp.getLife();
        opp.drawCards(1);
        resolveStack();
        boolean paid = opp.getLife() == life - 2;
        AssertJUnit.assertEquals(paid ? 0 : 1, countCardsWithName(game, "Treasure Token"));
        AssertJUnit.assertTrue(paid || opp.getLife() == life);
        opp.setLife(1, null);
        int treasures = countCardsWithName(game, "Treasure Token");
        opp.drawCards(1);
        resolveStack();
        AssertJUnit.assertEquals("not at one life", treasures + 1, countCardsWithName(game, "Treasure Token"));
        ai.drawCards(1);
        resolveStack();
        AssertJUnit.assertEquals(treasures + 1, countCardsWithName(game, "Treasure Token"));
    }

    @Test
    public void throwShade() {
        start();
        addCards("Swamp", 5, ai);
        Card giant = addCard("Hill Giant", opp);
        cast(addCardToZone("Throw Shade", ai, ZoneType.Hand), null);
        Card shade = findCardWithName(game, "Shade Token");
        AssertJUnit.assertTrue(shade.hasKeyword(Keyword.HASTE) && shade.isBlack() && shade.isRed());
        for (int i = 0; i < 2; i++) {
            use(ability(shade, "+1/+1"));
        }
        AssertJUnit.assertEquals(3, shade.getNetPower());
        game.getPhaseHandler().devModeSet(PhaseType.END_OF_TURN, ai);
        game.getTriggerHandler().runTrigger(TriggerType.Phase, phase(PhaseType.END_OF_TURN, ai), false);
        resolveStack();
        AssertJUnit.assertNull(findCardWithName(game, "Shade Token"));
        AssertJUnit.assertTrue("3 damage", game.getCardState(giant).isInZone(ZoneType.Graveyard));
    }

    private Map<AbilityKey, Object> phase(PhaseType type, Player active) {
        Map<AbilityKey, Object> params = AbilityKey.mapFromPlayer(active);
        params.put(AbilityKey.Phase, type.nameForScripts);
        return params;
    }

    @Test
    public void proudParentGivesCommandersOffspring() {
        start();
        addCard("Proud Parent", ai);
        addCards("Forest", 9, ai);
        Card isamaru = addCardToZone("Isamaru, Hound of Konda", ai, ZoneType.Command);
        addCards("Plains", 3, ai);
        ai.addCommander(isamaru);
        sba();
        cast(isamaru, null);
        AssertJUnit.assertTrue(game.getCardState(isamaru).isInPlay());
        AssertJUnit.assertEquals("the offspring stays", 2, countCardsWithName(game, "Isamaru, Hound of Konda"));
        for (Card c : ai.getCreaturesInPlay()) {
            AssertJUnit.assertEquals(c.isToken(), !c.getType().isLegendary());
            AssertJUnit.assertEquals(c.isToken() ? 1 : 2, c.getNetPower());
        }
        cast(addCardToZone("Grizzly Bears", ai, ZoneType.Hand), null);
        AssertJUnit.assertEquals("only commanders", 1, countCardsWithName(game, "Grizzly Bears"));
    }

    @Test
    public void candyCaneCountsOnlyEatenFood() {
        start();
        Card cane = addCard("Feldon's Candy Cane", ai);
        addCards("Plains", 4, ai);
        Card dead = addCardToZone("Hill Giant", ai, ZoneType.Graveyard);
        sba();
        SpellAbility leave = AbilityFactory.getAbility("DB$ ChangeZoneAll | ChangeType$ Card.YouOwn | Origin$ Graveyard | Destination$ Exile", cane);
        leave.setActivatingPlayer(ai);
        run(leave);
        AssertJUnit.assertTrue(game.getCardState(dead).isInZone(ZoneType.Exile));
        resolveStack();
        Card food = findCardWithName(game, "Food Token");
        AssertJUnit.assertNotNull(food);
        food.setSickness(false);
        Card top = ai.getCardsIn(ZoneType.Library).get(0);
        use(ability(food, "3 life"));
        AssertJUnit.assertEquals(23, ai.getLife());
        AssertJUnit.assertTrue("eaten", game.getCardState(top).isInZone(ZoneType.Exile));
        AssertJUnit.assertFalse(game.getCardState(top).mayPlay(ai).isEmpty());

        Card second = addToken("c_a_food_sac", ai);
        addCard("Camellia, the Seedmiser", ai);
        Card outlet = addCard("Krark-Clan Ironworks", ai);
        sba();
        top = ai.getCardsIn(ZoneType.Library).get(0);
        SpellAbility sac = outlet.getManaAbilities().get(0);
        Map<AbilityKey, Object> params = AbilityKey.newMap();
        params.put(AbilityKey.Card, second);
        params.put(AbilityKey.Cause, sac);
        params.put(AbilityKey.Player, ai);
        game.getTriggerHandler().runTrigger(TriggerType.Sacrificed, params, false);
        resolveStack();
        AssertJUnit.assertTrue("not eaten", game.getCardState(top).isInZone(ZoneType.Library));
        AssertJUnit.assertTrue(cane.isInPlay());
    }

    @Test
    public void filmStudentIsPreparedByALegend() {
        start();
        Card student = addCard("Strixhaven Film Student", ai);
        AssertJUnit.assertFalse(student.isPrepared());
        run(svar(student, "TrigPrepare"));
        AssertJUnit.assertTrue(student.isPrepared());
    }

    @Test
    public void noManaBardTurnsTreasuresIntoLifeLoss() {
        start();
        Card bard = addCard("The No Mana Bard", ai);
        Card giant = addCardToZone("Hill Giant", ai, ZoneType.Hand);
        sba();
        SpellAbility tokens = AbilityFactory.getAbility("DB$ Token | TokenScript$ c_a_treasure_sac | TokenAmount$ 3", bard);
        for (Player p : new Player[] {ai, opp}) {
            int life = opp.getLife();
            tokens.setActivatingPlayer(p);
            AbilityUtils.resolve(tokens);
            sba();
            AssertJUnit.assertEquals(0, countCardsWithName(game, "Treasure Token"));
            AssertJUnit.assertEquals("two for each", life - 6, opp.getLife());
        }
        SpellAbility food = AbilityFactory.getAbility("DB$ Token | TokenScript$ c_a_food_sac", bard);
        food.setActivatingPlayer(ai);
        AbilityUtils.resolve(food);
        AssertJUnit.assertEquals(1, countCardsWithName(game, "Food Token"));
        AssertJUnit.assertEquals(8, opp.getLife());
        AssertJUnit.assertTrue(giant.isInZone(ZoneType.Hand));
    }

    @Test
    public void gravymaker() {
        start();
        Card maker = addCard("The Radioactive Gravymaker", ai);
        Card mine = addCard("Grizzly Bears", ai);
        Card theirs = addCard("Hill Giant", opp);
        sba();
        SpellAbility put = svar(maker, "TrigPutCounter");
        put.getTargets().add(mine);
        AssertJUnit.assertFalse("one per player", put.canTarget(maker));
        AssertJUnit.assertTrue(put.canTarget(theirs));
        put.getTargets().add(theirs);
        put.resolve();
        CounterType gravy = CounterType.getType("GRAVY");
        AssertJUnit.assertEquals(1, theirs.getCounters(gravy));
        theirs.setCounters(gravy, 3);
        SpellAbility rad = svar(maker, "TrigRadiation");
        rad.setTriggeringObject(AbilityKey.Card, theirs);
        rad.resolve();
        AssertJUnit.assertEquals(3, opp.getCounters(CounterEnumType.RAD));
        AssertJUnit.assertEquals(0, ai.getCounters(CounterEnumType.RAD));
    }

    @Test
    public void shroomsdayAndItsFood() {
        start();
        Card shroom = addCard("Shroomsday, Feast Spoiler", ai);
        SpellAbility make = svar(shroom, "TrigToken");
        make.setTriggeringObject(AbilityKey.Player, opp);
        run(make);
        Card food = findCardWithName(game, "Food Token");
        AssertJUnit.assertEquals(opp, food.getController());
        AssertJUnit.assertEquals(2, food.getCounters(CounterEnumType.TIME));
        for (int i = 0; i < 2; i++) {
            food.subtractCounter(CounterEnumType.TIME, 1, opp);
            resolveStack();
            AssertJUnit.assertEquals(i == 0 ? 20 : 17, opp.getLife());
        }
        AssertJUnit.assertEquals(2, opp.getPoisonCounters());
        AssertJUnit.assertNull(findCardWithName(game, "Food Token"));
        AssertJUnit.assertEquals(6, shroom.getNetPower());
        ai.setPoisonCounters(1, ai);
        sba();
        AssertJUnit.assertEquals(8, shroom.getNetToughness());
    }

    @Test
    public void raccoonForagesOnlyOnYourTurn() {
        start();
        Card raccoon = addCard("Raccoon", ai);
        addToken("c_a_food_sac", ai);
        sba();
        SpellAbility forage = ability(raccoon, "forage");
        AssertJUnit.assertTrue(forage.canPlay());
        AssertJUnit.assertEquals("the AI sees no use in it", AiPlayDecision.CantPlayAi,
                ((PlayerControllerAi) ai.getController()).getAi().canPlaySa(forage));
        use(forage);
        AssertJUnit.assertNull(findCardWithName(game, "Food Token"));
        game.getPhaseHandler().devModeSet(PhaseType.MAIN1, opp);
        addToken("c_a_food_sac", ai);
        sba();
        AssertJUnit.assertFalse(forage.canPlay());
    }

    @Test
    public void urzaFinder() {
        start();
        Card finder = addCard("The Urza Finder", ai);
        sba();
        AssertJUnit.assertEquals("itself", 1, finder.getNetPower());
        addCard("Urza's Mine", ai);
        addCard("Urza's Mine", ai);
        addCard("Urza's Tower", opp);
        sba();
        AssertJUnit.assertEquals("Urza's Mine once", 2, finder.getNetPower());
        for (String n : finder.getSVar("TrigCast").replaceAll(".*Names:([^|]*) \\|.*", "$1").split(",")) {
            String name = n.replace(";", ",");
            AssertJUnit.assertTrue(name, name.contains("Urza"));
            AssertJUnit.assertFalse(name, rules(name).getType().isLand());
        }
    }

    private Combat attack(Card attacker, Player defender) {
        attacker.setSickness(false);
        game.getPhaseHandler().devModeSet(PhaseType.COMBAT_DECLARE_ATTACKERS, attacker.getController());
        sba();
        Combat combat = new Combat(attacker.getController());
        combat.addAttacker(attacker, defender);
        game.getPhaseHandler().setCombat(combat);
        return combat;
    }

    @Test
    public void critterAndTheCamera() {
        start();
        Card critter = addCard("Critter, Behind the Camera", ai);
        run(svar(critter, "TrigToken"));
        Card camera = findCardWithName(game, "Camera");
        AssertJUnit.assertTrue(camera.getType().isEquipment());
        AssertJUnit.assertEquals(critter, camera.getEquipping());
        Card mine = addCardToZone("Hill Giant", ai, ZoneType.Graveyard);
        Card theirs = addCardToZone("Serra Angel", opp, ZoneType.Graveyard);
        SpellAbility exile = svar(critter, "TrigExile");
        exile.setTriggeringObject(AbilityKey.Target, opp);
        AssertJUnit.assertFalse(exile.canTarget(mine));
        AssertJUnit.assertTrue(exile.canTarget(theirs));
        exile.getTargets().add(theirs);
        run(exile);
        Card recorded = game.getCardState(theirs);
        AssertJUnit.assertEquals(1, recorded.getCounters(CounterType.getType("RECORDING")));
        critter.setSickness(false);
        sba();
        use(ability(critter, "recording counter"));
        AssertJUnit.assertNull(findCardWithName(game, "Camera"));
        AssertJUnit.assertTrue(game.getCardState(theirs).isInPlay());
        AssertJUnit.assertEquals(ai, game.getCardState(theirs).getController());
    }

    @Test
    public void queenOfWolves() {
        start();
        AssertJUnit.assertTrue(rules("The Queen of Wolves").canBePartnerCommander());
        AssertJUnit.assertFalse(rules("The Queen of Wolves").canBePartnerCommanders(rules("Atreus, Impulsive Son")));
        Card queen = addCard("The Queen of Wolves", ai);
        attack(queen, opp);
        // before the copy: the random Wolf can be one that pumps other Wolves
        AssertJUnit.assertEquals(5, queen.getNetPower());
        run(svar(queen, "TrigCopy"));
        CardCollection made = new CardCollection(ai.getCreaturesInPlay());
        made.remove(queen);
        AssertJUnit.assertEquals(1, made.size());
        Card wolf = made.get(0);
        AssertJUnit.assertTrue(wolf.isToken() && wolf.isTapped() && wolf.getType().hasCreatureType("Wolf"));
        AssertJUnit.assertTrue(game.getCombat().isAttacking(wolf));
    }

    @Test
    public void sabertoothWizard() {
        start();
        Card wizard = addCard("The Sabertooth Wizard", ai);
        Card isamaru = addCard("Isamaru, Hound of Konda", ai);
        sba();
        AssertJUnit.assertEquals(4, wizard.getNetPower());
        AssertJUnit.assertEquals("every legend gets it", 3, isamaru.getNetPower());
        SpellAbility mill = svar(wizard, "TrigMill");
        mill.setTriggeringObject(AbilityKey.Attacker, wizard);
        run(mill);
        AssertJUnit.assertEquals(4, ai.getCardsIn(ZoneType.Graveyard).size());
        AssertJUnit.assertEquals("nothing to choose", 1, countCardsWithName(game, "Treasure Token"));
        addCardToZone("Thelon of Havenwood", ai, ZoneType.Graveyard);
        Card queen = addCardToZone("The Queen of Wolves", ai, ZoneType.Graveyard);
        run(mill);
        AssertJUnit.assertEquals(1, countCardsWithName(game, "Treasure Token"));
        AssertJUnit.assertTrue("couldn't pay", game.getCardState(queen).isInZone(ZoneType.Hand));
        queen = addCardToZone("The Queen of Wolves", ai, ZoneType.Graveyard);
        for (String land : new String[] {"Plains", "Island", "Swamp", "Mountain", "Forest"}) {
            addCard(land, ai);
        }
        sba();
        run(mill);
        AssertJUnit.assertTrue("paid", game.getCardState(queen).isInPlay());
        AssertJUnit.assertTrue(findCardWithName(game, "Thelon of Havenwood") == null);
    }
}
