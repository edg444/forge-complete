package forge.ai;

import java.util.List;
import java.util.Map;

import org.testng.AssertJUnit;
import org.testng.annotations.Test;

import forge.deck.Deck;
import forge.deck.DeckFormat;
import forge.deck.DeckSection;
import forge.game.Game;
import forge.game.ability.AbilityFactory;
import forge.game.ability.AbilityUtils;
import forge.game.card.Card;
import forge.game.card.CardCollection;
import forge.game.card.CounterEnumType;
import forge.game.keyword.Keyword;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.player.PlayerActionConfirmMode;
import forge.game.spellability.SpellAbility;
import forge.game.trigger.WrappedAbility;
import forge.game.zone.ZoneType;
import forge.item.PaperCard;
import forge.model.FModel;

/** Unknown Event's November 2026 cards, third batch, and Heroes of Bloomburrow. */
public class UnknownEvent202611Batch3Test extends AITest {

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

    private void trigger(Card c, String svar) {
        SpellAbility sa = AbilityFactory.getAbility(c, svar);
        sa.setActivatingPlayer(c.getController());
        AbilityUtils.resolve(sa);
        resolveStack();
    }

    private PaperCard paper(String name, String set) {
        PaperCard pc = FModel.getMagicDb().getCommonCards().getCard(name, set);
        AssertJUnit.assertNotNull(name + " " + set, pc);
        AssertJUnit.assertEquals(set, pc.getEdition());
        return pc;
    }

    private Deck commanderDeck(String commander, Object... cards) {
        Deck deck = new Deck("test");
        deck.getOrCreate(DeckSection.Commander).add(FModel.getMagicDb().getCommonCards().getCard(commander));
        for (int i = 0; i < cards.length; i += 2) {
            PaperCard pc = cards[i] instanceof PaperCard given ? given : FModel.getMagicDb().getCommonCards().getCard((String) cards[i]);
            deck.getMain().add(pc, (Integer) cards[i + 1]);
        }
        return deck;
    }

    private String problem(Deck deck) {
        return DeckFormat.Commander.getDeckConformanceProblem(deck);
    }

    private int count(Player p, ZoneType zone, String name) {
        return (int) p.getCardsIn(zone).stream().filter(c -> c.getName().equals(name)).count();
    }

    // ---- The Bird Pool

    @Test
    public void birdPoolCostsManaToPlay() {
        start();
        Card pool = addCardToZone("The Bird Pool", ai, ZoneType.Hand);
        AssertJUnit.assertTrue(pool.isBlue());
        SpellAbility land = pool.getSpellAbilities().stream().filter(SpellAbility::isLandAbility).findFirst().orElseThrow();
        AssertJUnit.assertTrue("not a spell", pool.getSpellAbilities().stream().noneMatch(SpellAbility::isSpell));
        land.setActivatingPlayer(ai);
        land.resolve();
        AssertJUnit.assertTrue("can't pay", pool.isInZone(ZoneType.Hand));
        addCards("Island", 2, ai);
        sba();
        land.resolve();
        AssertJUnit.assertEquals(1, count(ai, ZoneType.Battlefield, "The Bird Pool"));
        AssertJUnit.assertTrue(ai.getCardsIn(ZoneType.Battlefield).stream().filter(c -> c.getName().equals("Island")).allMatch(Card::isTapped));
        Card out = ai.getCardsIn(ZoneType.Battlefield).stream().filter(c -> c.getName().equals("The Bird Pool")).findFirst().orElseThrow();
        AssertJUnit.assertTrue(out.isSick());
        AssertJUnit.assertTrue(out.hasKeyword(Keyword.FLYING));
        AssertJUnit.assertEquals(1, ai.getLandsPlayedThisTurn());
    }

    @Test
    public void birdPoolDrawsWithSevenCards() {
        start();
        Card pool = addCard("The Bird Pool", ai);
        pool.setSickness(false);
        for (int i = 0; i < 6; i++) {
            addCardToZone("Forest", ai, ZoneType.Hand);
        }
        sba();
        SpellAbility tap = pool.getManaAbilities().get(0);
        tap.setActivatingPlayer(ai);
        use(tap);
        AssertJUnit.assertEquals(6, ai.getCardsIn(ZoneType.Hand).size());
        addCardToZone("Forest", ai, ZoneType.Hand);
        pool.setTapped(false);
        use(tap);
        AssertJUnit.assertEquals(8, ai.getCardsIn(ZoneType.Hand).size());
    }

    @Test
    public void birdPoolCounters() {
        start();
        Card pool = addCard("The Bird Pool", ai);
        pool.setSickness(false);
        addCards("Island", 3, ai);
        addCards("Forest", 5, opp);
        sba();
        Card wurm = addCardToZone("Vorstclaw", opp, ZoneType.Hand);
        game.getPhaseHandler().devModeSet(PhaseType.MAIN1, opp);
        addCards("Forest", 1, opp);
        sba();
        SpellAbility sa = wurm.getFirstSpellAbility();
        sa.setActivatingPlayer(opp);
        AssertJUnit.assertTrue(ComputerUtil.handlePlayingSpellAbility(opp, sa, null));
        SpellAbility counter = ability(pool, "Counter target spell");
        int hand = opp.getCardsIn(ZoneType.Hand).size();
        AssertJUnit.assertTrue("the AI counters it", SpellApiToAi.Converter.get(counter).canPlayWithSubs(ai, counter).willingToPlay());
        use(counter);
        AssertJUnit.assertEquals(1, count(opp, ZoneType.Graveyard, "Vorstclaw"));
        AssertJUnit.assertEquals(hand + 3, opp.getCardsIn(ZoneType.Hand).size());
    }

    // ---- The Tale of Jimothy

    @Test
    public void jimothyIsAlsoYourCommander() {
        start();
        PaperCard paper = FModel.getMagicDb().getCommonCards().getCard("The Tale of Jimothy");
        AssertJUnit.assertTrue(DeckFormat.Commander.isLegalCommander(paper.getRules()));
        Card tale = addCard("The Tale of Jimothy", ai);
        trigger(tale, "DBToken");
        Card jimothy = ai.getCardsIn(ZoneType.Battlefield).stream().filter(Card::isToken).findFirst().orElseThrow();
        AssertJUnit.assertEquals("Jimothy", jimothy.getName());
        AssertJUnit.assertFalse(jimothy.isCommander());
        AssertJUnit.assertTrue(jimothy.getType().isLegendary());
        run(tale, "DB$ Mill | Defined$ You | NumCards$ 2");
        AssertJUnit.assertEquals(2, jimothy.getCounters(CounterEnumType.P1P1));

        ai.addCommander(tale);
        run(tale, "DB$ ChangeZoneAll | ChangeType$ Creature.token | Origin$ Battlefield | Destination$ Graveyard");
        trigger(tale, "DBToken");
        jimothy = ai.getCardsIn(ZoneType.Battlefield).stream().filter(Card::isToken).findFirst().orElseThrow();
        AssertJUnit.assertTrue("also your commander", jimothy.isCommander());
        opp.addDamageAfterPrevention(5, jimothy, null, true, new forge.game.GameEntityCounterTable());
        AssertJUnit.assertEquals(5, opp.getCommanderDamage(jimothy));
        run(tale, "DB$ ChangeZoneAll | ChangeType$ Creature.token | Origin$ Battlefield | Destination$ Graveyard");
        AssertJUnit.assertTrue("no token in the command zone", ai.getCardsIn(ZoneType.Command).stream().noneMatch(Card::isToken));
        AssertJUnit.assertTrue(game.getCardsIn(ZoneType.Graveyard).stream().noneMatch(Card::isToken));
        AssertJUnit.assertEquals("still counts", 5, opp.getCommanderDamage(jimothy));
    }

    @Test
    public void taleOfJimothyRunsThreeChapters() {
        start();
        Card tale = enter("The Tale of Jimothy", ai);
        AssertJUnit.assertEquals(1, tale.getCounters(CounterEnumType.LORE));
        AssertJUnit.assertEquals(1, count(ai, ZoneType.Battlefield, "Jimothy"));
        run(tale, "DB$ PutCounter | Defined$ Self | CounterType$ LORE | CounterNum$ 1");
        AssertJUnit.assertTrue(tale.isInPlay());
        run(tale, "DB$ PutCounter | Defined$ Self | CounterType$ LORE | CounterNum$ 1");
        AssertJUnit.assertEquals(1, count(ai, ZoneType.Graveyard, "The Tale of Jimothy"));
    }

    // ---- Heroes of Bloomburrow

    @Test
    public void heroesShareAnAnimalsKeyword() {
        start();
        addCard("Serra Angel", opp);
        addCard("Giant Spider", opp);
        Card bears = addCard("Grizzly Bears", ai);
        Card elves = addCard("Llanowar Elves", ai);
        sba();
        Card heroes = enter("Heroes of Bloomburrow", ai);
        CardCollection all = new CardCollection(ai.getCardsIn(ZoneType.Battlefield));
        all.removeIf(c -> !c.getName().equals("Heroes of Bloomburrow"));
        AssertJUnit.assertEquals(3, all.size());
        for (Card c : all) {
            AssertJUnit.assertEquals(c == heroes ? 4 : 1, c.getNetPower());
            AssertJUnit.assertEquals(c == heroes, c.getType().isLegendary());
            AssertJUnit.assertTrue(c + " has reach", c.hasKeyword(Keyword.REACH));
            AssertJUnit.assertFalse("an Angel is no animal", c.hasKeyword(Keyword.FLYING) || c.hasKeyword(Keyword.VIGILANCE));
        }
        AssertJUnit.assertTrue(bears.hasKeyword(Keyword.REACH));
        AssertJUnit.assertFalse(elves.hasKeyword(Keyword.REACH));
    }

    @Test
    public void heroesWithNoKeywordToChoose() {
        start();
        addCard("Grizzly Bears", opp);
        sba();
        Card heroes = enter("Heroes of Bloomburrow", ai);
        AssertJUnit.assertTrue(heroes.getKeywords().isEmpty());
        Card swarm = addCard("Wall of Blossoms", ai);
        AssertJUnit.assertTrue(swarm.isInPlay());
    }

    @Test
    public void heroesTakeAWardWithItsCost() {
        start();
        Card rat = addCard("Grizzly Bears", opp);
        rat.addIntrinsicKeyword("Ward:2");
        sba();
        Card heroes = enter("Heroes of Bloomburrow", ai);
        AssertJUnit.assertTrue(heroes.hasKeyword(Keyword.WARD));
        AssertJUnit.assertEquals("Ward {2}", heroes.getKeywords(Keyword.WARD).iterator().next().getTitle());
    }

    // ---- The Charitable Kids

    @Test
    public void charitableKidsGiveACard() {
        start();
        Card kids = addCard("The Charitable Kids", ai);
        addCardToZone("Forest", ai, ZoneType.Sideboard);
        addCardToZone("Darksteel Colossus", ai, ZoneType.Sideboard);
        sba();
        int hand = ai.getCardsIn(ZoneType.Hand).size();
        step(PhaseType.MAIN1, ai);
        AssertJUnit.assertEquals("too good to give away", hand, ai.getCardsIn(ZoneType.Hand).size());
        AssertJUnit.assertEquals(2, ai.getCardsIn(ZoneType.Sideboard).size());

        addCardToZone("Grizzly Bears", ai, ZoneType.Sideboard);
        step(PhaseType.MAIN1, ai);
        AssertJUnit.assertEquals(1, count(opp, ZoneType.Battlefield, "Grizzly Bears"));
        Card bears = opp.getCardsIn(ZoneType.Battlefield).get(0);
        AssertJUnit.assertEquals(opp, bears.getOwner());
        AssertJUnit.assertEquals(opp, bears.getController());
        AssertJUnit.assertEquals(hand + 1, ai.getCardsIn(ZoneType.Hand).size());
        AssertJUnit.assertEquals(22, ai.getLife());
        AssertJUnit.assertEquals(2, kids.getCounters(CounterEnumType.P1P1));
        AssertJUnit.assertFalse(kids.hasRemembered());
    }

    @Test
    public void anUncastGiftStaysWithItsNewOwner() {
        start();
        Card kids = addCard("The Charitable Kids", ai);
        Card aura = addCardToZone("Pacifism", ai, ZoneType.Sideboard);
        AssertJUnit.assertNotNull(aura);
        opp.dangerouslySetController(new PlayerControllerAi(game, opp, opp.getLobbyPlayer()) {
            @Override
            public boolean playSaFromPlayEffect(SpellAbility tgtSA) {
                return false;
            }

            @Override
            public boolean confirmAction(SpellAbility sa, PlayerActionConfirmMode mode, String message, List<String> options,
                    Card cardToShow, Map<String, Object> params) {
                return false;
            }
        });
        sba();
        step(PhaseType.MAIN1, ai);
        AssertJUnit.assertEquals(2, kids.getCounters(CounterEnumType.P1P1));
        AssertJUnit.assertEquals(0, count(ai, ZoneType.Sideboard, "Pacifism"));
        AssertJUnit.assertEquals(1, count(opp, ZoneType.Sideboard, "Pacifism"));
        AssertJUnit.assertEquals(opp, opp.getCardsIn(ZoneType.Sideboard).get(0).getOwner());
    }

    // ---- The Gaming Explainer

    @Test
    public void explainersManaNeedsReminderText() {
        start();
        Card who = addCard("The Gaming Explainer", ai);
        String either = "Spell.HasReminderText,Activated.HasReminderText";
        Card cycler = addCardToZone("Rampaging Ferocidon", ai, ZoneType.Hand);
        AssertJUnit.assertFalse(valid(cycler.getFirstSpellAbility(), either, who));
        Card convoke = null;
        for (PaperCard pc : FModel.getMagicDb().getCommonCards().getUniqueCards()) {
            String text = pc.getRules().getOracleText();
            if (convoke == null && pc.getRules().getType().isArtifact() && !pc.getRules().getType().isCreature()
                    && text.matches("(?s).*\\\\nEquip \\{\\d\\} \\(.*")) {
                convoke = Card.fromPaperCard(pc, ai);
            }
        }
        AssertJUnit.assertNotNull("an Equipment that explains equip", convoke);
        AssertJUnit.assertTrue(valid(convoke.getFirstSpellAbility(), either, who));
        SpellAbility equip = convoke.getSpellAbilities().stream().filter(SpellAbility::isEquip).findFirst().orElseThrow();
        AssertJUnit.assertTrue(convoke + " equip", valid(equip, either, who));
        Card hammer = addCard("Loxodon Warhammer", ai);
        SpellAbility bare = hammer.getSpellAbilities().stream().filter(SpellAbility::isEquip).findFirst().orElseThrow();
        AssertJUnit.assertFalse("no reminder text", valid(bare, either, who));

        // an ability with its own reminder text beside one without
        Card treetop = addCard("Seal of Cleansing", ai);
        AssertJUnit.assertFalse(valid(treetop.getSpellAbilities().get(1), either, who));
    }

    private boolean valid(SpellAbility sa, String restriction, Card source) {
        sa.setActivatingPlayer(ai);
        return sa.isValid(restriction.split(","), ai, source, null);
    }

    @Test
    public void explainerUsesItsLoyalty() {
        start();
        Card who = addCard("The Gaming Explainer", ai);
        who.setCounters(CounterEnumType.LOYALTY, 5);
        Card bears = addCard("Grizzly Bears", opp);
        Card mine = addCard("Ornithopter", ai);
        Card sword = addCard("Forest", opp);
        sba();
        AssertJUnit.assertTrue(DeckFormat.Commander.isLegalCommander(who.getRules()));
        SpellAbility bounce = ability(who, "return up to one");
        AssertJUnit.assertTrue(bounce.canTarget(bears));
        AssertJUnit.assertFalse(bounce.canTarget(sword));
        bounce.getTargets().add(bears);
        bounce.getTargets().add(mine);
        AssertJUnit.assertTrue(bounce.isTargetNumberValid());
        AssertJUnit.assertFalse("one for each player", bounce.canTarget(addCard("Runeclaw Bear", opp)));
        use(bounce);
        AssertJUnit.assertEquals(1, count(opp, ZoneType.Hand, "Grizzly Bears"));
        AssertJUnit.assertEquals(1, count(ai, ZoneType.Hand, "Ornithopter"));
        AssertJUnit.assertEquals(2, who.getCounters(CounterEnumType.LOYALTY));

        who.resetActivationsPerTurn();
        int hand = ai.getCardsIn(ZoneType.Hand).size();
        trigger(who, "DBMana");
        AssertJUnit.assertEquals(2, ai.getManaPool().totalMana());
        AssertJUnit.assertEquals(hand, ai.getCardsIn(ZoneType.Hand).size());
        SpellAbility plain = addCardToZone("Memnite", ai, ZoneType.Hand).getFirstSpellAbility();
        AssertJUnit.assertFalse(ai.getManaPool().iterator().next().getManaAbility().meetsManaRestrictions(plain));
    }

    @Test
    public void explainerCastsSpellsWithReminderText() {
        start();
        saysYes(ai);
        Card who = addCard("The Gaming Explainer", ai);
        who.setCounters(CounterEnumType.LOYALTY, 8);
        ai.getZone(ZoneType.Library).setCards(new CardCollection());
        PaperCard reminder = null;
        for (PaperCard pc : FModel.getMagicDb().getCommonCards().getUniqueCards()) {
            if (pc.getRules().getType().isCreature() && pc.getRules().getOracleText().startsWith("Prowess (") && pc.getRules().getManaCost().getCMC() == 2) {
                reminder = pc;
                break;
            }
        }
        AssertJUnit.assertNotNull(reminder);
        for (int i = 0; i < 2; i++) {
            ai.getZone(ZoneType.Library).add(Card.fromPaperCard(reminder, ai));
            addCardToZone("Memnite", ai, ZoneType.Library);
        }
        for (int i = 0; i < 5; i++) {
            addCardToZone("Darksteel Relic", ai, ZoneType.Library);
        }
        sba();
        use(ability(who, "top seven"));
        AssertJUnit.assertEquals(2, count(ai, ZoneType.Battlefield, reminder.getName()));
        AssertJUnit.assertEquals(2, count(ai, ZoneType.Exile, "Memnite"));
        AssertJUnit.assertEquals(1, who.getCounters(CounterEnumType.LOYALTY));
        AssertJUnit.assertFalse(who.hasRemembered());
    }

    // ---- The Mystery Booster

    @Test
    public void mysteryBoosterDeck() {
        start();
        PaperCard set = null;
        PaperCard playtest = null;
        for (PaperCard pc : FModel.getMagicDb().getCommonCards().getAllCards()) {
            boolean black = pc.getRules().getColorIdentity().hasBlack() && pc.getRules().getManaCost() != null;
            if (set == null && black && pc.getEdition().equals("MB2")) {
                set = pc;
            }
            if (playtest == null && black && pc.getEdition().equals("UNK")
                    && forge.card.PrintingTraits.isPlaytest(pc.getEdition(), pc.getCollectorNumber())) {
                playtest = pc;
            }
        }
        AssertJUnit.assertNotNull("MB2 card", set);
        AssertJUnit.assertNotNull("playtest card", playtest);
        PaperCard other = paper("Doom Blade", "M10");
        AssertJUnit.assertNull(problem(commanderDeck("The Mystery Booster", set, 1, playtest, 1, "Swamp", 50, "Forest", 47)));
        String wrong = problem(commanderDeck("The Mystery Booster", set, 1, other, 1, "Swamp", 50, "Forest", 47));
        AssertJUnit.assertTrue(wrong, wrong != null && wrong.contains("Doom Blade") && !wrong.contains(set.getName()));
        wrong = problem(commanderDeck("The Mystery Booster", paper("Memnite", "SOM"), 1, "Swamp", 98));
        AssertJUnit.assertTrue("ONLY those cards: " + wrong, wrong != null && wrong.contains("Memnite"));

        var legal = DeckFormat.Commander.isLegalCardForCommanderPredicate(
                List.of(FModel.getMagicDb().getCommonCards().getCard("The Mystery Booster")));
        AssertJUnit.assertTrue(legal.test(set) && legal.test(playtest));
        AssertJUnit.assertFalse(legal.test(other) || legal.test(paper("Memnite", "SOM")));

        // as a companion: the deck fits it, so colors don't matter; a deck that doesn't fit has the usual rules
        Deck deck = commanderDeck("Isamaru, Hound of Konda", set, 1, "Plains", 98);
        AssertJUnit.assertNotNull(problem(deck));
        deck.getOrCreate(DeckSection.Sideboard).add(FModel.getMagicDb().getCommonCards().getCard("The Mystery Booster"));
        AssertJUnit.assertNull(problem(deck));
        deck.getMain().remove(FModel.getMagicDb().getCommonCards().getCard("Plains"), 1);
        deck.getMain().add(paper("Memnite", "SOM"));
        AssertJUnit.assertNotNull(problem(deck));
    }

    @Test
    public void mysteryBoosterCompanionAndAttack() {
        start();
        saysYes(ai);
        Card booster = addCard("The Mystery Booster", ai);
        ai.getZone(ZoneType.Library).setCards(new CardCollection());
        PaperCard thopter = null;
        PaperCard set = null;
        for (PaperCard pc : FModel.getMagicDb().getCommonCards().getAllCards()) {
            if (set == null && pc.getEdition().equals("MB2") && pc.getRules().getType().isCreature() && pc.getRules().getManaCost().getCMC() == 5) {
                set = pc;
            }
        }
        thopter = paper("Memnite", "SOM");
        ai.getZone(ZoneType.Library).add(Card.fromPaperCard(set, ai));
        AssertJUnit.assertTrue(ai.deckMatchesDeckRestriction(booster, companion(booster)));
        ai.getZone(ZoneType.Library).add(Card.fromPaperCard(thopter, ai));
        AssertJUnit.assertFalse(ai.deckMatchesDeckRestriction(booster, companion(booster)));
        fillLibrary(ai, 20);
        sba();
        trigger(booster, "TrigLook");
        AssertJUnit.assertEquals(1, count(ai, ZoneType.Battlefield, set.getName()));
        AssertJUnit.assertEquals(0, count(ai, ZoneType.Battlefield, "Memnite"));
        AssertJUnit.assertEquals("on the bottom", 21, ai.getCardsIn(ZoneType.Library).size());
        AssertJUnit.assertFalse("looked at 15, the 7 left stay on top", ai.getCardsIn(ZoneType.Library, 7).stream()
                .anyMatch(c -> c.getName().equals("Memnite")));
        AssertJUnit.assertFalse(booster.hasRemembered());
    }

    private static String companion(Card c) {
        return ((forge.game.keyword.Companion) c.getKeywords(Keyword.COMPANION).iterator().next()).getDeckRestriction();
    }

    // ---- The Wondrous Architect

    @Test
    public void architectsDeck() {
        start();
        AssertJUnit.assertNull(problem(commanderDeck("The Wondrous Architect", "Urza's Mine", 33, "Urza's Power Plant", 33, "Urza's Tower", 33)));
        AssertJUnit.assertNull("two kinds of basics become two lands",
                problem(commanderDeck("The Wondrous Architect", "Mountain", 33, "Urza's Power Plant", 33, "Forest", 33)));
        AssertJUnit.assertNotNull("three kinds, two lands missing",
                problem(commanderDeck("The Wondrous Architect", "Mountain", 33, "Urza's Power Plant", 33, "Forest", 32, "Island", 1)));
        AssertJUnit.assertNull("Wastes are colorless",
                problem(commanderDeck("The Wondrous Architect", "Mountain", 33, "Swamp", 33, "Forest", 32, "Wastes", 1)));
        AssertJUnit.assertNotNull("another commander", problem(commanderDeck("Karn, Silver Golem", "Urza's Mine", 33, "Wastes", 66)));
        AssertJUnit.assertNotNull(problem(commanderDeck("The Wondrous Architect", "Sol Ring", 2, "Wastes", 97)));
        AssertJUnit.assertTrue(DeckFormat.commanderAllowsAnyNumberOf(commanderDeck("The Wondrous Architect"),
                FModel.getMagicDb().getCommonCards().getCard("Urza's Tower")));
    }

    @Test
    public void basicsBecomeUrzasLands() throws Exception {
        start();
        Card architect = addCardToZone("The Wondrous Architect", ai, ZoneType.Command);
        ai.addCommander(architect);
        ai.getZone(ZoneType.Library).setCards(new CardCollection());
        for (int i = 0; i < 5; i++) {
            addCardToZone("Mountain", ai, ZoneType.Library);
            addCardToZone(i < 3 ? "Forest" : "Memnite", ai, ZoneType.Library);
        }
        addCardToZone("Urza's Tower", ai, ZoneType.Library);
        addCardToZone("Mountain", opp, ZoneType.Library);
        java.lang.reflect.Method before = forge.game.GameAction.class.getDeclaredMethod("runPreOpeningHandActions", Player.class);
        before.setAccessible(true);
        before.invoke(game.getAction(), ai);
        AssertJUnit.assertEquals(5, count(ai, ZoneType.Library, "Urza's Mine"));
        AssertJUnit.assertEquals(3, count(ai, ZoneType.Library, "Urza's Power Plant"));
        AssertJUnit.assertEquals(1, count(ai, ZoneType.Library, "Urza's Tower"));
        AssertJUnit.assertEquals(2, count(ai, ZoneType.Library, "Memnite"));
        AssertJUnit.assertEquals(11, ai.getCardsIn(ZoneType.Library).size());
        AssertJUnit.assertEquals(1, count(opp, ZoneType.Library, "Mountain"));
        ai.drawCards(5);
        AssertJUnit.assertTrue(ai.getCardsIn(ZoneType.Hand).stream().allMatch(c -> c.isInZone(ZoneType.Hand)));
    }

    @Test
    public void architectMakesRandomArtifacts() {
        start();
        Card architect = enter("The Wondrous Architect", ai);
        List<String> names = List.of("Dark Sphere", "Aladdin's Lamp", "Jayemdae Tome", "Chaos Orb", "Time Vault", "Sol Ring");
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (int i = 0; i < 60; i++) {
            trigger(architect, "TrigCopy");
        }
        int tokens = 0;
        for (Card c : ai.getCardsIn(ZoneType.Battlefield)) {
            if (c.isToken()) {
                tokens++;
                AssertJUnit.assertTrue(c.getName(), names.contains(c.getName()));
                seen.add(c.getName());
            }
        }
        AssertJUnit.assertEquals(61, tokens);
        AssertJUnit.assertEquals(6, seen.size());
    }
}
