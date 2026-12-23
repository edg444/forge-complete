package forge.ai;

import java.util.List;
import java.util.Map;

import org.testng.AssertJUnit;
import org.testng.annotations.Test;

import forge.card.CardRules;
import forge.card.MagicColor;
import forge.game.Game;
import forge.game.ability.AbilityFactory;
import forge.game.ability.AbilityUtils;
import forge.game.card.Card;
import forge.game.card.CardCollection;
import forge.game.card.CounterEnumType;
import forge.game.combat.Combat;
import forge.game.keyword.Keyword;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.player.PlayerActionConfirmMode;
import forge.game.spellability.SpellAbility;
import forge.game.trigger.WrappedAbility;
import forge.game.zone.ZoneType;
import forge.item.PaperCard;
import forge.model.FModel;

/** Unknown Event's November 2026 cards, second batch, and Southport Keep. */
public class UnknownEvent202611Batch2Test extends AITest {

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

    /** From here on the player says yes to everything they're asked. */
    private void saysYes(Player p) {
        p.dangerouslySetController(new PlayerControllerAi(game, p, p.getLobbyPlayer()) {
            @Override
            public boolean confirmTrigger(WrappedAbility wrapper) {
                return true;
            }

            @Override
            public boolean confirmAction(SpellAbility sa, PlayerActionConfirmMode mode, String message, List<String> options,
                    Card cardToShow, Map<String, Object> params) {
                return true;
            }
        });
    }

    private Card enter(String name, Player p) {
        Card c = addCardToZone(name, p, ZoneType.Hand);
        c = game.getAction().moveToPlay(c, p, null, null);
        resolveStack();
        return c;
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

    private void cast(String name, Player p) {
        cast(addCardToZone(name, p, ZoneType.Hand), null);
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

    private void run(Card host, String effect) {
        SpellAbility sa = AbilityFactory.getAbility(effect, host);
        sa.setActivatingPlayer(host.getController());
        AbilityUtils.resolve(sa);
        resolveStack();
    }

    private void step(PhaseType type, Player active) {
        game.getPhaseHandler().devModeSet(type, active);
        game.getTriggerHandler().resetActiveTriggers();
        final Map<forge.game.ability.AbilityKey, Object> params = forge.game.ability.AbilityKey.mapFromPlayer(active);
        params.put(forge.game.ability.AbilityKey.Phase, type.nameForScripts);
        game.getTriggerHandler().runTrigger(forge.game.trigger.TriggerType.Phase, params, false);
        resolveStack();
    }

    private void hit(Player defender, Card... attackers) {
        Combat combat = new Combat(attackers[0].getController());
        for (Card c : attackers) {
            c.setSickness(false);
            combat.addAttacker(c, defender);
        }
        game.getPhaseHandler().devModeSet(PhaseType.COMBAT_DAMAGE, attackers[0].getController());
        game.getPhaseHandler().setCombat(combat);
        sba();
        combat.assignCombatDamage(false);
        combat.dealAssignedDamage();
        resolveStack();
    }

    private static CardRules rules(String name) {
        PaperCard c = FModel.getMagicDb().getCommonCards().getCard(name);
        AssertJUnit.assertNotNull(name, c);
        return c.getRules();
    }

    private int hand(Player p) {
        return p.getCardsIn(ZoneType.Hand).size();
    }

    @Test
    public void lorwynLizardDrawsForNewTypes() {
        start();
        addCards("Forest", 9, ai);
        Card lizard = addCard("The Lorwyn Lizard", ai);
        lizard.setSickness(false);
        addCard("Goblin Piker", opp);
        sba();
        int cards = hand(ai);
        cast("Llanowar Elves", ai);
        AssertJUnit.assertEquals("first Elf", cards + 1, hand(ai));
        cast("Fyndhorn Elves", ai);
        AssertJUnit.assertEquals("an Elf already", cards + 1, hand(ai));
        cast("Grizzly Bears", ai);
        AssertJUnit.assertEquals("not a Lorwyn type", cards + 1, hand(ai));
        cast("Woodland Changeling", ai);
        AssertJUnit.assertEquals("a changeling is a Giant too", cards + 2, hand(ai));
        Card giant = addCard("Hill Giant", ai);
        sba();
        AssertJUnit.assertEquals("Kithkin, Elf, Giant; no changeling", 3,
                AbilityUtils.calculateAmount(lizard, "X", ability(lizard, "different Lorwyn")));
        AssertJUnit.assertNotNull(giant);
        AssertJUnit.assertEquals(MagicColor.ALL_COLORS, rules("The Lorwyn Lizard").getColorIdentity().getColor());
    }

    @Test
    public void lorwynLizardWithAllEight() {
        start();
        Card lizard = addCard("The Lorwyn Lizard", ai);
        lizard.setSickness(false);
        for (String n : new String[] {"Hill Giant", "Llanowar Elves", "Goblin Piker", "Air Elemental", "Coral Merfolk", "Cloud Sprite"}) {
            addCard(n, ai);
        }
        sba();
        SpellAbility mana = ability(lizard, "different Lorwyn");
        AssertJUnit.assertEquals(7, AbilityUtils.calculateAmount(lizard, "X", mana));
        mana.getManaPart().setExpressChoice("G");
        AbilityUtils.resolve(mana);
        AssertJUnit.assertEquals(7, ai.getManaPool().totalMana());
        ai.getManaPool().clearPool(false);
        addCard("Indomitable Ancients", ai);
        sba();
        mana.getManaPart().setExpressChoice("G");
        AbilityUtils.resolve(mana);
        AssertJUnit.assertEquals("8 + 10", 18, ai.getManaPool().totalMana());
        AssertJUnit.assertEquals(10, ai.getManaPool().getAmountOfColor(MagicColor.GREEN));
        AssertJUnit.assertEquals(2, ai.getManaPool().getAmountOfColor(MagicColor.WHITE));
    }

    @Test
    public void kingOfGrixis() {
        start();
        saysYes(ai);
        AssertJUnit.assertTrue(rules("The King of Grixis").canBePartnerCommanders(rules("The Queen of Wolves")));
        Card king = addCard("The King of Grixis", ai);
        Card bears = addCard("Grizzly Bears", ai);
        Card piker = addCard("Goblin Piker", ai);
        Card home = addCard("Hill Giant", ai);
        Card grixis = addCardToZone("Thraximundar", ai, ZoneType.Hand);
        Card twoColor = addCardToZone("Dreadbore", ai, ZoneType.Hand);
        hit(opp, king, bears, piker);
        AssertJUnit.assertTrue(king.hasKeyword(Keyword.DEATHTOUCH) && !home.hasKeyword(Keyword.DEATHTOUCH));
        AssertJUnit.assertEquals("one of the two that hit", 1, (bears.isInPlay() ? 1 : 0) + (piker.isInPlay() ? 1 : 0));
        AssertJUnit.assertTrue(king.isInPlay() && home.isInPlay());
        AssertJUnit.assertTrue("Grixis spell cast for free", game.getCardState(grixis).isInPlay());
        AssertJUnit.assertTrue(game.getCardState(twoColor).isInZone(ZoneType.Hand));
        AssertJUnit.assertTrue(king.getRemembered().toString(), !king.hasRemembered());
    }

    @Test
    public void kingOfGrixisFindsARandomCard() {
        start();
        saysYes(ai);
        final List<String> seen = new java.util.ArrayList<>();
        ai.dangerouslySetController(new PlayerControllerAi(game, ai, ai.getLobbyPlayer()) {
            @Override
            public boolean confirmAction(SpellAbility sa, PlayerActionConfirmMode mode, String message, List<String> options,
                    Card cardToShow, Map<String, Object> params) {
                return true;
            }

            @Override
            public boolean playSaFromPlayEffect(SpellAbility tgtSA) {
                AssertJUnit.assertEquals(MagicColor.BLUE | MagicColor.BLACK | MagicColor.RED, tgtSA.getHostCard().getColor().getColor());
                seen.add(tgtSA.getHostCard().getName());
                return false;
            }
        });
        Card king = addCard("The King of Grixis", ai);
        for (int i = 0; i < 8; i++) {
            Card bears = addCard("Grizzly Bears", ai);
            hit(opp, bears);
            AssertJUnit.assertFalse(bears.isInPlay());
            opp.setLife(20, null);
        }
        AssertJUnit.assertTrue("offered " + seen, seen.size() >= 3);
        AssertJUnit.assertTrue("different ones " + seen, seen.stream().distinct().count() > 1);
        AssertJUnit.assertTrue(king.isInPlay());
    }

    @Test
    public void countessMakesNails() {
        start();
        addCards("Island", 12, ai);
        addCard("The Countess of Counterspells", ai);
        sba();
        cast("Coral Merfolk", ai);
        AssertJUnit.assertFalse("the AI keeps its creature", findCardWithName(game, "Coral Merfolk").isToken());
        saysYes(ai);
        Card spell = addCardToZone("Azure Mage", ai, ZoneType.Hand);
        cast(spell, null);
        Card nail = findCardWithName(game, "Azure Mage");
        AssertJUnit.assertTrue(nail.isToken() && nail.isInPlay());
        AssertJUnit.assertTrue(game.getCardState(spell).isInZone(ZoneType.Graveyard));
        AssertJUnit.assertTrue(nail.getType().toString(), nail.isArtifact() && !nail.isCreature() && nail.getType().hasSubtype("Nail"));
        AssertJUnit.assertFalse(nail.getType().hasSubtype("Wizard"));
        AssertJUnit.assertFalse("still has its ability", ability(nail, "Draw a card").toString().isEmpty());
        Card aura = addCardToZone("Flight", ai, ZoneType.Hand);
        cast(aura, findCardWithName(game, "Coral Merfolk"));
        Card auraNail = findCardWithName(game, "Flight");
        AssertJUnit.assertTrue("an Aura becomes a Nail that stays", auraNail != null && auraNail.isArtifact() && !auraNail.isEnchantment());
    }

    @Test
    public void countessCountersWithTenNails() {
        start();
        Card countess = addCard("The Countess of Counterspells", ai);
        sba();
        SpellAbility counter = ability(countess, "ten or more Nails");
        addCards("Island", 2, ai);
        for (int i = 0; i < 10; i++) {
            AssertJUnit.assertFalse(counter.getRestrictions().checkOtherRestrictions(countess, counter, ai));
            run(countess, "DB$ CopyPermanent | DefinedName$ Ornithopter");
            Card thopter = new CardCollection(ai.getCardsIn(ZoneType.Battlefield)).filter(c -> c.getName().equals("Ornithopter")).getLast();
            run(thopter, "DB$ Animate | Defined$ Self | Types$ Nail | Duration$ Permanent");
        }
        AssertJUnit.assertTrue(counter.getRestrictions().checkOtherRestrictions(countess, counter, ai));
    }

    @Test
    public void unhitCounterLeavesNoNail() {
        start();
        addCards("Forest", 6, ai);
        addCard("The Countess of Counterspells", ai);
        sba();
        saysYes(ai);
        Card spell = addCardToZone("Gaea's Revenge", ai, ZoneType.Hand);
        addCards("Forest", 3, ai);
        cast(spell, null);
        AssertJUnit.assertEquals("can't be countered, so no token", 1, countCardsWithName(game, "Gaea's Revenge"));
        AssertJUnit.assertFalse(findCardWithName(game, "Gaea's Revenge").isToken());
    }

    @Test
    public void kinnanHirer() {
        start();
        addCards("Forest", 7, ai);
        addCards("Island", 7, ai);
        Card hirer = enter("The Kinnan Hirer", ai);
        Card kinnan = findCardWithName(game, "Kinnan, Bonder Prodigy");
        AssertJUnit.assertTrue(kinnan.isToken() && !kinnan.getType().isLegendary() && kinnan.getType().hasSubtype("Druid"));
        hit(opp, hirer);
        AssertJUnit.assertEquals("no legend rule", 2, countCardsWithName(game, "Kinnan, Bonder Prodigy"));
        addCard("Kinnan, Bonder Prodigy", opp);
        for (int i = 0; i < 12; i++) {
            Card bears = createCard("Grizzly Bears", ai);
            ai.getZone(ZoneType.Library).add(bears, 0);
        }
        game.getPhaseHandler().devModeSet(PhaseType.MAIN2, ai);
        sba();
        int library = ai.getCardsIn(ZoneType.Library).size();
        SpellAbility all = ability(hirer, "of each creature named");
        AssertJUnit.assertTrue("the AI sees a use for it", SpellApiToAi.Converter.get(all).canPlayWithSubs(ai, all).willingToPlay());
        use(all);
        AssertJUnit.assertEquals("both of yours", 2, countCardsWithName(game, "Grizzly Bears"));
        AssertJUnit.assertEquals(library - 2, ai.getCardsIn(ZoneType.Library).size());
    }

    @Test
    public void roamingGuildPack() {
        start();
        addCards("Tundra", 4, ai);
        addCards("Badlands", 4, ai);
        addCards("Bayou", 4, ai);
        Card pack = addCard("The Roaming Guild Pack", ai);
        sba();
        AssertJUnit.assertEquals(MagicColor.ALL_COLORS, pack.getColor().getColor());
        AssertJUnit.assertEquals(MagicColor.ALL_COLORS, rules("The Roaming Guild Pack").getColorIdentity().getColor());
        step(PhaseType.UPKEEP, ai);
        AssertJUnit.assertEquals("no guild", 20, ai.getLife());
        game.getPhaseHandler().devModeSet(PhaseType.MAIN1, ai);
        cast("Grizzly Bears", ai);
        AssertJUnit.assertNull("one color", ai.getGuild());
        cast("Azorius First-Wing", ai);
        AssertJUnit.assertEquals("Azorius", ai.getGuild());
        AssertJUnit.assertEquals("left no guild", 0, pack.getCounters(CounterEnumType.P1P1));
        int cards = hand(ai);
        int life = opp.getLife();
        step(PhaseType.UPKEEP, ai);
        AssertJUnit.assertEquals(22, ai.getLife());
        AssertJUnit.assertEquals(cards + 1, hand(ai));
        AssertJUnit.assertEquals(life, opp.getLife());
        ai.setGuild("Rakdos");
        step(PhaseType.UPKEEP, ai);
        AssertJUnit.assertEquals(22, ai.getLife());
        AssertJUnit.assertEquals(life - 2, opp.getLife());
        AssertJUnit.assertEquals(1, countCardsWithName(game, "Goblin Token"));
        AssertJUnit.assertEquals(1, ai.getMaxLandPlays());
        ai.setGuild("Golgari");
        step(PhaseType.UPKEEP, ai);
        AssertJUnit.assertEquals("green", 2, ai.getMaxLandPlays());
    }

    @Test
    public void leavingAGuildGrowsThePack() {
        start();
        addCards("Tundra", 4, ai);
        Card pack = addCard("The Roaming Guild Pack", ai);
        sba();
        ai.setGuild("Golgari");
        cast("Azorius First-Wing", ai);
        AssertJUnit.assertEquals("Azorius", ai.getGuild());
        AssertJUnit.assertEquals(2, pack.getCounters(CounterEnumType.P1P1));
        cast("Azorius First-Wing", ai);
        AssertJUnit.assertEquals("same guild again", 2, pack.getCounters(CounterEnumType.P1P1));
    }

    @Test
    public void rhysticFriends() {
        start();
        Card friends = enter("The Rhystic Friends", ai);
        AssertJUnit.assertEquals("one each", 2, countCardsWithName(game, "Rhystic Study"));
        AssertJUnit.assertEquals(1, new CardCollection(opp.getCardsIn(ZoneType.Battlefield)).filter(c -> c.getName().equals("Rhystic Study")).size());
        game.getPhaseHandler().devModeSet(PhaseType.MAIN1, opp);
        addCard("Forest", opp);
        sba();
        int counters = friends.getCounters(CounterEnumType.P1P1);
        AssertJUnit.assertEquals(0, counters);
        cast("Llanowar Elves", opp);
        AssertJUnit.assertEquals("couldn't pay for Rhystic Study", 1, friends.getCounters(CounterEnumType.P1P1));
    }

    @Test
    public void rhysticFriendsAndOtherCosts() {
        start();
        Card friends = addCard("The Rhystic Friends", ai);
        Card bears = addCard("Grizzly Bears", ai);
        sba();
        run(bears, "DB$ Draw | UnlessCost$ 2 | UnlessPayer$ You");
        AssertJUnit.assertEquals("a cost of {2}", 0, friends.getCounters(CounterEnumType.P1P1));
        run(bears, "DB$ Draw | UnlessCost$ 1 | UnlessPayer$ Player");
        AssertJUnit.assertEquals("both players", 2, friends.getCounters(CounterEnumType.P1P1));
        Card kicked = addCard("Forest", ai);
        AssertJUnit.assertNotNull(kicked);
        addCard("Forest", ai);
        sba();
        // Tide Shaper, kicker {1}, cast without it
        addCard("Island", ai);
        sba();
        Card spell = addCardToZone("Tide Shaper", ai, ZoneType.Hand);
        cast(spell, null);
        AssertJUnit.assertEquals("unkicked", 3, friends.getCounters(CounterEnumType.P1P1));
        // an optional trigger cost of {1}
        Card token = addCard("Hill Giant", ai);
        token.addTrigger(forge.game.trigger.TriggerHandler.parseTrigger(
                "Mode$ Phase | Phase$ Upkeep | ValidPlayer$ You | TriggerZones$ Battlefield | TriggerDescription$ pay one", token, true));
        token.getTriggers().getLast().setOverridingAbility(AbilityFactory.getAbility("AB$ GainLife | Cost$ 1 | LifeAmount$ 1", token));
        for (Card land : ai.getLandsInPlay()) {
            land.setTapped(true);
        }
        sba();
        step(PhaseType.UPKEEP, ai);
        AssertJUnit.assertEquals("trigger cost unpaid", 4, friends.getCounters(CounterEnumType.P1P1));
        AssertJUnit.assertEquals(20, ai.getLife());
    }

    @Test
    public void hamSandwichUntaps() {
        start();
        Card ham = addCard("Ham Sandwich", ai);
        Card land = addCard("Forest", ai);
        Card food = addToken("c_a_food_sac", ai);
        Card theirs = addCard("Forest", opp);
        sba();
        SpellAbility mana = ability(ham, "Add one mana");
        AssertJUnit.assertTrue(mana.isManaAbility());
        mana.getManaPart().setExpressChoice("G");
        use(mana);
        AssertJUnit.assertEquals(19, opp.getLife());
        AssertJUnit.assertEquals(20, ai.getLife());
        AssertJUnit.assertTrue(ham.isTapped());
        run(land, "DB$ Untap | Defined$ Self");
        AssertJUnit.assertTrue("already untapped", ham.isTapped());
        land.setTapped(true);
        run(land, "DB$ Untap | Defined$ Self");
        AssertJUnit.assertFalse("you untapped a land", ham.isTapped());
        ham.setTapped(true);
        land.setTapped(true);
        run(theirs, "DB$ UntapAll | ValidCards$ Forest");
        AssertJUnit.assertTrue("an opponent untapped it", ham.isTapped());
        food.setTapped(true);
        run(food, "DB$ Untap | Defined$ Self");
        AssertJUnit.assertTrue("a Food", ham.isTapped());
        run(theirs, "DB$ Mill | Defined$ You | NumCards$ 1");
        AssertJUnit.assertTrue("they milled", ham.isTapped());
        run(land, "DB$ Mill | Defined$ You | NumCards$ 3");
        AssertJUnit.assertFalse("you milled", ham.isTapped());
        ham.setTapped(true);
        run(theirs, "DB$ Token | TokenScript$ r_1_1_goblin");
        AssertJUnit.assertTrue(ham.isTapped());
        run(land, "DB$ Token | TokenScript$ r_1_1_goblin | TokenAmount$ 2");
        AssertJUnit.assertFalse(ham.isTapped());
    }

    @Test
    public void hamSandwichAndUntapSteps() {
        start();
        Card ham = addCard("Ham Sandwich", ai);
        Card land = addCard("Forest", ai);
        sba();
        ham.setTapped(true);
        land.setTapped(true);
        game.getPhaseHandler().devModeSet(PhaseType.UNTAP, ai);
        land.untap(ai, ai);
        resolveStack();
        AssertJUnit.assertTrue("your untap step", ham.isTapped());
        land.setTapped(true);
        game.getPhaseHandler().devModeSet(PhaseType.UNTAP, opp);
        land.untap(opp, ai);
        resolveStack();
        AssertJUnit.assertFalse("another player's (Seedborn Muse)", ham.isTapped());
    }

    @Test
    public void hamSandwichRemovesACounter() {
        start();
        Card ham = addCard("Ham Sandwich", ai);
        Card bears = addCard("Grizzly Bears", ai);
        bears.addCounterInternal(CounterEnumType.P1P1, 1, ai, false, null, null);
        sba();
        SpellAbility mana = ability(ham, "Add one mana");
        mana.getManaPart().setExpressChoice("G");
        use(mana);
        AssertJUnit.assertEquals("the AI keeps its counter", 1, bears.getCounters(CounterEnumType.P1P1));
        saysYes(ai);
        ham.setTapped(false);
        mana.getManaPart().setExpressChoice("G");
        use(mana);
        AssertJUnit.assertEquals(0, bears.getCounters(CounterEnumType.P1P1));
        AssertJUnit.assertEquals(18, opp.getLife());
        ham.setTapped(false);
        addCards("Forest", 2, ai);
        sba();
        use(ability(ham, "gain 3 life"));
        AssertJUnit.assertEquals(23, ai.getLife());
    }

    @Test
    public void bumbleflowerIsTheHeadChef() {
        start();
        Card ms = enter("Ms. Bumbleflower, No Longer Kind", ai);
        AssertJUnit.assertTrue(ai.isHeadChef());
        addCards("Forest", 4, ai);
        Card angel = addCard("Serra Angel", opp);
        sba();
        cast("Llanowar Elves", ai);
        AssertJUnit.assertEquals(1, angel.getCounters(CounterEnumType.M1M1));
        AssertJUnit.assertFalse(angel.hasKeyword(Keyword.FLYING));
        AssertJUnit.assertTrue(angel.hasKeyword(Keyword.VIGILANCE));
        AssertJUnit.assertEquals("first spell", 0, opp.getPoisonCounters());
        cast("Llanowar Elves", ai);
        AssertJUnit.assertEquals("second spell", 1, opp.getPoisonCounters());
        cast("Llanowar Elves", ai);
        AssertJUnit.assertEquals("third spell", 1, opp.getPoisonCounters());
        AssertJUnit.assertEquals(3, angel.getCounters(CounterEnumType.M1M1));
        AssertJUnit.assertFalse(ms.hasRemembered());
        step(PhaseType.END_OF_TURN, opp);
        AssertJUnit.assertEquals(0, countCardsWithName(game, "Food Token"));
        step(PhaseType.END_OF_TURN, ai);
        AssertJUnit.assertEquals(1, countCardsWithName(game, "Food Token"));
        hit(ai, addCard("Hill Giant", opp));
        AssertJUnit.assertTrue("combat damage takes the kitchen", opp.isHeadChef() && !ai.isHeadChef());
        step(PhaseType.END_OF_TURN, ai);
        AssertJUnit.assertEquals(1, countCardsWithName(game, "Food Token"));
        step(PhaseType.END_OF_TURN, opp);
        AssertJUnit.assertEquals(2, countCardsWithName(game, "Food Token"));
    }

    @Test
    public void bumbleflowerWithoutTheKitchen() {
        start();
        addCard("Ms. Bumbleflower, No Longer Kind", ai);
        addCards("Forest", 4, ai);
        sba();
        cast("Llanowar Elves", ai);
        cast("Llanowar Elves", ai);
        AssertJUnit.assertEquals("not the head chef", 0, opp.getPoisonCounters());
    }

    @Test
    public void southportKeep() {
        start();
        Card keep = addCard("Southport Keep", ai);
        sba();
        SpellAbility hybrid = ability(keep, "hybrid symbol");
        AssertJUnit.assertTrue(hybrid.isManaAbility());
        AbilityUtils.resolve(hybrid);
        AssertJUnit.assertEquals("no hybrid symbol", 0, ai.getManaPool().totalMana());
        addCard("Kitchen Finks", opp);
        AbilityUtils.resolve(hybrid);
        AssertJUnit.assertEquals("not yours", 0, ai.getManaPool().totalMana());
        addCard("Kitchen Finks", ai);
        AbilityUtils.resolve(hybrid);
        AssertJUnit.assertEquals("{G/W}", 1, ai.getManaPool().getAmountOfColor(MagicColor.GREEN));
        AssertJUnit.assertEquals(1, ai.getManaPool().getAmountOfColor(MagicColor.WHITE));
        AssertJUnit.assertEquals(2, ai.getManaPool().totalMana());
        ai.getManaPool().clearPool(false);
        addCards("Forest", 5, ai);
        sba();
        use(ability(keep, "4/4 red Dragon"));
        AssertJUnit.assertTrue(keep.isLand() && keep.isCreature() && keep.getType().hasCreatureType("Dragon"));
        AssertJUnit.assertEquals(4, keep.getNetPower());
        AssertJUnit.assertTrue(keep.hasKeyword(Keyword.FLYING) && keep.hasKeyword(Keyword.VIGILANCE));
        AssertJUnit.assertEquals(MagicColor.RED, keep.getColor().getColor());
    }

    @Test
    public void southportKeepReadsTextBoxes() {
        start();
        Card keep = addCard("Southport Keep", ai);
        addCard("Graven Cairns", ai);
        sba();
        AbilityUtils.resolve(ability(keep, "hybrid symbol"));
        AssertJUnit.assertEquals("{B/R} in its text", 1, ai.getManaPool().getAmountOfColor(MagicColor.BLACK));
        AssertJUnit.assertEquals(1, ai.getManaPool().getAmountOfColor(MagicColor.RED));
    }

    @Test
    public void rainbowCardsAreAllColors() {
        start();
        for (String n : new String[] {"The Sayer of Don't", "The Stylish Spellslayer", "Gigi Wellplayed", "The Alien Spellslayer"}) {
            AssertJUnit.assertEquals(n, MagicColor.ALL_COLORS, rules(n).getColorIdentity().getColor());
            Card c = addCardToZone(n, ai, ZoneType.Hand);
            AssertJUnit.assertEquals(n, MagicColor.ALL_COLORS, c.getColor().getColor());
        }
        addCards("Forest", 7, ai);
        SpellAbility sa = addCardToZone("The Sayer of Don't", ai, ZoneType.Hand).getFirstSpellAbility();
        sa.setActivatingPlayer(ai);
        sba();
        AssertJUnit.assertFalse("Forests only", ComputerUtilMana.canPayManaCost(sa, ai, 0, false));
        addCard("Bayou", ai);
        sba();
        AssertJUnit.assertTrue("a dual pays {Z}", ComputerUtilMana.canPayManaCost(sa, ai, 0, false));
    }

    @Test
    public void sayerOfDont() {
        start();
        Card sayer = addCard("The Sayer of Don't", ai);
        addCard("Forest", ai);
        sba();
        cast("Llanowar Elves", ai);
        AssertJUnit.assertEquals("basic land", 0, sayer.getCounters(CounterEnumType.DONT));
        addCards("Bayou", 2, ai);
        findCardWithName(game, "Llanowar Elves").setSickness(true);
        sba();
        cast("Fyndhorn Elves", ai);
        AssertJUnit.assertEquals("dual land", 1, sayer.getCounters(CounterEnumType.DONT));
        AssertJUnit.assertEquals("Don't", CounterEnumType.DONT.getName());
        SpellAbility counter = ability(sayer, "Counter target spell");
        AssertJUnit.assertFalse(ComputerUtilCost.canPayCost(counter, ai, false));
        sayer.addCounterInternal(CounterEnumType.P1P1, 1, ai, false, null, null);
        AssertJUnit.assertTrue("any two counters", ComputerUtilCost.canPayCost(counter, ai, false));
    }

    @Test
    public void stylishSpellslayer() {
        start();
        Card slayer = addCard("The Stylish Spellslayer", ai);
        Card bears = addCard("Grizzly Bears", ai);
        Card thopter = addCard("Ornithopter", ai);
        Card theirs = addCard("Grizzly Bears", opp);
        sba();
        AssertJUnit.assertEquals("green", 3, bears.getNetPower());
        AssertJUnit.assertEquals("colorless", 0, thopter.getNetPower());
        AssertJUnit.assertEquals(2, theirs.getNetPower());
        AssertJUnit.assertEquals("not itself", 4, slayer.getNetPower());
        bears.addCounterInternal(CounterEnumType.STYLE, 2, ai, false, null, null);
        sba();
        AssertJUnit.assertEquals("two of one name", 4, bears.getNetPower());
        bears.addCounterInternal(CounterEnumType.STUN, 1, ai, false, null, null);
        sba();
        AssertJUnit.assertEquals(5, bears.getNetPower());
        AssertJUnit.assertEquals(5, bears.getNetToughness());
        addCards("Bayou", 2, ai);
        game.getPhaseHandler().devModeSet(PhaseType.END_OF_TURN, opp);
        sba();
        SpellAbility style = ability(slayer, "style counter");
        AssertJUnit.assertTrue(SpellApiToAi.Converter.get(style).canPlayWithSubs(ai, style).willingToPlay());
        AssertJUnit.assertEquals("one without a style counter yet", thopter, style.getTargetCard());
        use(style);
        AssertJUnit.assertEquals(1, thopter.getNetPower());
    }

    @Test
    public void gigiFlips() {
        start();
        Card gigi = addCard("Gigi Wellplayed", ai);
        sba();
        int treasures = 0;
        for (int i = 0; i < 12; i++) {
            step(PhaseType.COMBAT_BEGIN, ai);
        }
        treasures = countCardsWithName(game, "Treasure Token");
        AssertJUnit.assertTrue("some wins in 12 tries", treasures > 0);
        AssertJUnit.assertTrue(new CardCollection(game.getCardsIn(ZoneType.Battlefield)).filter(Card::isToken).allMatch(c -> c.getController() == ai));
        step(PhaseType.COMBAT_BEGIN, opp);
        AssertJUnit.assertEquals("your turn only", treasures, countCardsWithName(game, "Treasure Token"));
        AssertJUnit.assertTrue(gigi.isInPlay());
    }

    @Test
    public void alienSpellslayer() {
        start();
        Card bears = addCard("Grizzly Bears", ai);
        Card angel = addCard("Serra Angel", opp);
        sba();
        Card alien = enter("The Alien Spellslayer", ai);
        AssertJUnit.assertEquals("the AI picks its own", 1, bears.getCounters(CounterEnumType.TRANSFORMATION));
        AssertJUnit.assertEquals(0, angel.getCounters(CounterEnumType.TRANSFORMATION));
        AssertJUnit.assertTrue(bears.getType().hasCreatureType("Alien") && !bears.getType().hasCreatureType("Bear"));
        AssertJUnit.assertEquals(MagicColor.ALL_COLORS, bears.getColor().getColor());
        bears.subtractCounter(CounterEnumType.TRANSFORMATION, 1, ai);
        sba();
        AssertJUnit.assertTrue("not tied to the counter", bears.getType().hasCreatureType("Alien"));
        CardCollection attackers = new CardCollection(List.of(alien, bears));
        game.getPhaseHandler().devModeSet(PhaseType.COMBAT_DECLARE_ATTACKERS, ai);
        Combat combat = new Combat(ai);
        for (Card c : attackers) {
            c.setSickness(false);
            combat.addAttacker(c, opp);
        }
        game.getPhaseHandler().setCombat(combat);
        AssertJUnit.assertTrue(forge.game.combat.CombatUtil.canBlock(bears, angel));
        for (Card c : attackers) {
            forge.game.combat.CombatUtil.checkDeclaredAttacker(game, c, combat, true);
        }
        resolveStack();
        AssertJUnit.assertFalse(forge.game.combat.CombatUtil.canBlock(bears, angel));
        AssertJUnit.assertFalse(forge.game.combat.CombatUtil.canBlock(alien, angel));
        Card giant = addCard("Hill Giant", ai);
        sba();
        AssertJUnit.assertTrue(forge.game.combat.CombatUtil.canBlock(giant, angel));
    }
}
