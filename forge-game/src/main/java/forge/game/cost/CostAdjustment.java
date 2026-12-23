package forge.game.cost;

import com.google.common.base.Strings;
import com.google.common.collect.Lists;
import com.google.common.collect.Maps;
import forge.card.CardStateName;
import forge.card.mana.ManaAtom;
import forge.card.mana.ManaCost;
import forge.card.mana.ManaCostShard;
import forge.game.Game;
import forge.game.GameObject;
import forge.game.ability.AbilityKey;
import forge.game.ability.AbilityUtils;
import forge.game.card.*;
import forge.game.keyword.Emerge;
import forge.game.keyword.Keyword;
import forge.game.keyword.KeywordInterface;
import forge.game.mana.ManaCostBeingPaid;
import forge.game.player.Player;
import forge.game.player.PlayerCollection;
import forge.game.spellability.SpellAbility;
import forge.game.spellability.SpellAbilityPredicates;
import forge.game.spellability.TargetChoices;
import forge.game.staticability.StaticAbility;
import forge.game.staticability.StaticAbilityMode;
import forge.game.trigger.TriggerType;
import forge.game.zone.Zone;
import forge.game.zone.ZoneType;
import org.apache.commons.lang3.StringUtils;

import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.function.Predicate;

public class CostAdjustment {

    public static Cost adjust(final Cost cost, final SpellAbility sa, boolean effect) {
        if (sa.isTrigger() || cost == null || effect) {
            sa.setMaxWaterbend(cost);
            return cost;
        }

        final Player activator = sa.getActivatingPlayer();
        final Card host = sa.getHostCard();
        final Game game = activator.getGame();
        Cost result = cost.copy();
        boolean isStateChangeToFaceDown = false;

        // Orb of Origin: a mono permanent's activated abilities cost an additional {T}, unless they already include it
        if (sa.isActivatedAbility() && host.getType().hasSupertype(forge.card.CardType.Supertype.Mono) && !result.hasTapCost()) {
            result.add(new Cost("T", false));
        }

        if (sa.isSpell()) {
            if (sa.isCastFaceDown() && !host.isFaceDown()) {
                // Turn face down to apply cost modifiers correctly
                host.turnFaceDownNoUpdate();
                isStateChangeToFaceDown = true;
            }

            // Commander Tax there
            if (host.isCommander() && host.getCastFrom() != null && ZoneType.Command.equals(host.getCastFrom().getZoneType())) {
                int n = activator.getCommanderTax(host);
                if (n > 0) {
                    result.add(new Cost(ManaCost.get(n), false));
                }
            }
        } else if (sa.hasParam("CommanderTaxApplies") && host.isCommander() && host.isInZone(ZoneType.Command)) {
            // Fixed commander ninjutsu, Commander Suspend: the tax applies to the ability too
            int n = activator.getCommanderTax(host);
            if (n > 0) {
                result.add(new Cost(ManaCost.get(n), false));
            }
        }

        CardCollection cardsOnBattlefield = new CardCollection(game.getCardsIn(ZoneType.Battlefield));
        cardsOnBattlefield.addAll(game.getCardsIn(ZoneType.Stack));
        cardsOnBattlefield.addAll(game.getCardsIn(ZoneType.Command));
        if (!cardsOnBattlefield.contains(host)) {
            cardsOnBattlefield.add(host);
        }
        final List<StaticAbility> raiseAbilities = Lists.newArrayList();

        // Sort abilities to apply them in proper order
        for (Card c : cardsOnBattlefield) {
            for (final StaticAbility stAb : c.getStaticAbilities()) {
                if (stAb.checkMode(StaticAbilityMode.RaiseCost)) {
                    raiseAbilities.add(stAb);
                }
            }
        }

        if (sa.hasParam("RaiseCost")) {
            String raise = sa.getParam("RaiseCost");
            Cost inc;
            if (sa.hasSVar(raise)) {
                inc = new Cost(ManaCost.get(AbilityUtils.calculateAmount(host, raise, sa)), false);
            } else {
                inc = new Cost(raise, false);
            }
            result.add(inc);
        }

        // Tax Taker: how much of the increase each player's permanents and spells make (user ruling 2026-10-22)
        final Map<Player, Integer> raisedBy = Maps.newLinkedHashMap();
        for (final StaticAbility stAb : raiseAbilities) {
            final int before = result.getTotalMana().getCMC();
            applyRaiseCostAbility(result, sa, stAb);
            final int raised = result.getTotalMana().getCMC() - before;
            if (raised > 0) {
                raisedBy.merge(stAb.getHostCard().getController(), raised, Integer::sum);
            }
        }
        sa.setCostRaisedBy(raisedBy);

        // Reset card state (if changed)
        if (isStateChangeToFaceDown) {
            host.setState(CardStateName.Original, false);
            host.setFaceDown(false);
        }

        sa.setMaxWaterbend(result);

        return result;
    }

    private static void applyRaiseCostAbility(final Cost cost, final SpellAbility sa, final StaticAbility st) {
        final Card hostCard = st.getHostCard();

        if (!checkRequirement(sa, st)) {
            return;
        }

        final String scost = st.getParamOrDefault("Cost", "1");
        int count = 0;

        if (st.hasParam("ForEachShard")) {
            ManaCost mc = ManaCost.ZERO;
            if (sa.isSpell()) {
                mc = sa.getHostCard().getManaCost();
            } else if (sa.isAbility() && sa.getPayCosts().hasManaCost()) {
                // TODO check for AlternateCost$, it should always be part of the activation cost too
                mc = sa.getPayCosts().getCostMana().getMana();
            }
            byte atom = ManaAtom.fromName(st.getParam("ForEachShard").toLowerCase());
            for (ManaCostShard shard : mc) {
                if ((shard.getColorMask() & atom) != 0) {
                    ++count;
                }
            }
        } else if (st.hasParam("Amount")) {
            String amount = st.getParam("Amount");
            if ("Escalate".equals(amount)) {
                SpellAbility tail = sa.getTailAbility();
                if (tail.hasSVar("CharmOrder")) {
                    count = tail.getSVarInt("CharmOrder") - 1;
                }
            } else if ("Strive".equals(amount)) {
                for (TargetChoices tc : sa.getAllTargetChoices()) {
                    count += tc.size();
                }
                --count;
            } else if ("Spree".equals(amount) || "Tiered".equals(amount)) {
                SpellAbility sub = sa;
                while (sub != null) {
                    if (sub.hasParam("ModeCost")) {
                        Cost part = new Cost(sub.getParam("ModeCost"), sa.isAbility(), sa.getHostCard().equals(hostCard));
                        cost.mergeTo(part, count, sa);
                    }
                    sub = sub.getSubAbility();
                }
            } else if (StringUtils.isNumeric(amount)) {
                count = Integer.parseInt(amount);
            } else if (st.hasParam("Relative")) {
                // grab SVar here already to avoid potential collision when SA has one with same name
                count = AbilityUtils.calculateAmount(hostCard, st.hasSVar(amount) ? st.getSVar(amount) : amount, sa);
            } else {
                count = AbilityUtils.calculateAmount(hostCard, amount, st);
            }
        } else {
            // Amount 1 as default
            count = 1;
        }
        if (count > 0) {
            Cost part = new Cost(scost, sa.isAbility(), sa.getHostCard().equals(hostCard));
            cost.mergeTo(part, count, sa);
        }
    }

    // If cardsToDelveOut is null, will immediately exile the delved cards and remember them on the host card.
    // Otherwise, will return them in cardsToDelveOut and the caller is responsible for doing the above.
    public static boolean adjust(ManaCostBeingPaid cost, final SpellAbility sa, final Player payer, CardCollection cardsToDelveOut, boolean test, boolean effect) {
        // The Asker of More Mana taxes every mana payment, triggers and effects included, so this goes ahead of the
        // early return below; a cost of no mana at all isn't a payment of mana and is left alone
        if (payer != null && !cost.isPaid()) {
            final int tax = forge.game.staticability.StaticAbilityManaPaymentTax.additionalMana(payer);
            if (tax > 0) {
                cost.increaseGenericMana(tax);
            }
        }
        if (effect) {
            adjustCostByWaterbend(cost, sa, payer, test);
        }
        if (effect || sa.isTrigger() || sa.isReplacementAbility()) {
            return true;
        }

        final Player activator = sa.getActivatingPlayer();
        final Game game = activator.getGame();
        final Card host = sa.getHostCard();

        boolean isStateChangeToFaceDown = false;
        if (sa.isSpell() && sa.isCastFaceDown() && !host.isFaceDown()) {
            // Turn face down to apply cost modifiers correctly
            host.turnFaceDownNoUpdate();
            isStateChangeToFaceDown = true;
        }

        CardCollection cardsOnBattlefield = new CardCollection(game.getCardsIn(ZoneType.Battlefield));
        cardsOnBattlefield.addAll(game.getCardsIn(ZoneType.Stack));
        cardsOnBattlefield.addAll(game.getCardsIn(ZoneType.Command));
        if (!cardsOnBattlefield.contains(host)) {
            cardsOnBattlefield.add(host);
        }
        final List<StaticAbility> reduceAbilities = Lists.newArrayList();
        final List<StaticAbility> setAbilities = Lists.newArrayList();

        // Sort abilities to apply them in proper order
        for (Card c : cardsOnBattlefield) {
            for (final StaticAbility stAb : c.getStaticAbilities()) {
                if (stAb.checkMode(StaticAbilityMode.ReduceCost) && checkRequirement(sa, stAb)
                        && (!stAb.hasParam("HonorAsk") || honorAsk(stAb, sa, activator, test))) {
                    reduceAbilities.add(stAb);
                }
                else if (stAb.checkMode(StaticAbilityMode.SetCost)) {
                    setAbilities.add(stAb);
                }
            }
        }

        // Look at Me, I'm R&D swaps the printed generic part of the cost before anything modifies
        // it, so a {2} spell really is a {3} spell for reductions and increases alike
        if (game.hasNumberChange()) {
            final int printedGeneric = cost.getGenericManaAmount();
            final int swappedHalves = game.changeHalves(printedGeneric * 2);
            // a fractional result keeps its half rather than rounding away: {2} becoming {1 1/2} is
            // set to {2} and then reduced by a half, leaving the same remainder Cheap Ass produces
            final boolean leftoverHalf = Math.floorMod(swappedHalves, 2) != 0;
            final int swapped = Math.floorDiv(swappedHalves, 2) + (leftoverHalf ? 1 : 0);
            if (swapped > printedGeneric) {
                cost.increaseGenericMana(swapped - printedGeneric);
            } else if (swapped < printedGeneric) {
                cost.decreaseGenericMana(printedGeneric - swapped);
            }
            if (leftoverHalf) {
                cost.reduceByHalf();
            }
        }

        int sumGeneric = 0;
        if (sa.hasParam("ReduceCost")) {
            String cst = sa.getParam("ReduceCost");
            String amt = sa.getParamOrDefault("ReduceAmount", cst);
            int num = AbilityUtils.calculateAmount(host, amt, sa);

            if (sa.hasParam("ReduceAmount") && num > 0) {
                cost.subtractManaCost(new ManaCost(Strings.repeat(cst + " ", num)));
            } else {
                sumGeneric += num;
            }
        }
        if (sa.isPowerUp() && host.enteredThisTurn()) {
            // TODO handle hybrid ManaCost
            cost.subtractManaCost(host.getManaCost());
        }

        // Cheap Ass reduces by {1/2}, so two of them are worth {1} and an odd one leaves a real
        // half in the cost - paid with a whole mana, with the other half floating for later.
        int sumHalves = 0;
        while (!reduceAbilities.isEmpty()) {
            StaticAbility choice = activator.getController().chooseSingleStaticAbility(reduceAbilities);
            reduceAbilities.remove(choice);
            if (choice.hasParam("Half")) {
                sumHalves += applyReduceCostAbility(choice, sa, cost, sumGeneric);
            } else {
                sumGeneric += applyReduceCostAbility(choice, sa, cost, sumGeneric);
            }
        }
        sumGeneric += sumHalves / 2;
        final boolean leftoverHalf = sumHalves % 2 != 0;
        // need to reduce generic extra because of 2 hybrid mana
        cost.decreaseGenericMana(sumGeneric);
        if (leftoverHalf) {
            cost.reduceByHalf();
        }

        if (sa.isSpell()) {
            for (String pip : sa.getPipsToReduce()) {
                cost.decreaseShard(ManaCostShard.parseNonGeneric(pip), 1);
            }
        }

        if (sa.isSpell() && sa.isOffering()) {
            adjustCostByOffering(cost, sa);
        }
        if (sa.isSpell() && sa.isEmerge() && sa.getKeyword() instanceof Emerge emerge) {
            adjustCostByEmerge(cost, sa, emerge);
        }

        // Set cost (only used by Trinisphere) is applied last
        for (final StaticAbility stAb : setAbilities) {
            applySetCostAbility(stAb, sa, cost);
        }

        if (sa.isSpell()) {
            if (host.hasKeyword(Keyword.ASSIST) && !adjustCostByAssist(cost, sa, test)) {
                return false;
            }
            // All-Star Kicker's assist kicker: another player may help pay only the kicker part (rulings)
            if (host.hasSVar("AssistKicker") && sa.isKicked() && !test) {
                final int kicker = Integer.parseInt(host.getSVar("AssistKicker"));
                final int genericLeft = Math.min(kicker, cost.getUnpaidShards(ManaCostShard.GENERIC));
                if (genericLeft > 0) {
                    final Player assistant = sa.getActivatingPlayer().getController().choosePlayerToAssistPayment(
                            sa.getActivatingPlayer().getAllOtherPlayers(), sa, "Choose a player to help pay the kicker cost", genericLeft);
                    if (assistant != null && !assistant.getController().helpPayForAssistSpell(cost, sa, genericLeft, genericLeft)) {
                        return false;
                    }
                }
            }

            if (host.hasKeyword(Keyword.DELVE)) {
                host.clearDelved();

                final CardZoneTable table = new CardZoneTable();
                final CardCollection mutableGrave = new CardCollection(activator.getCardsIn(ZoneType.Graveyard));
                final CardCollectionView toExile = activator.getController().chooseCardsToDelve(cost.getUnpaidShards(ManaCostShard.GENERIC), mutableGrave);
                for (final Card c : toExile) {
                    cost.decreaseGenericMana(1);
                    if (cardsToDelveOut != null) {
                        cardsToDelveOut.add(c);
                    } else if (!test) {
                        host.addDelved(c);
                        final Card d = game.getAction().exile(c, null, null);
                        host.addExiledCard(d);
                        d.setExiledWith(host);
                        d.setExiledBy(host.getController());
                        d.setExiledSA(sa);
                        table.put(ZoneType.Graveyard, d.getZone().getZoneType(), d);
                    }
                }
                table.triggerChangesZoneAll(game, sa);
            }
            if (host.hasKeyword(Keyword.CONVOKE)) {
                adjustCostByConvokeOrImprovise(cost, sa, activator, false, true, test);
            }
            if (host.hasKeyword(Keyword.UNTAP_CONVOKE)) {
                adjustCostByUntapConvoke(cost, sa, activator, test);
            }
            if (host.hasKeyword(Keyword.IMPROVISE)) {
                adjustCostByConvokeOrImprovise(cost, sa, activator, true, false, test);
            }
        }

        if (sa.hasParam("AnyPlayerHelpsPay") && !test) {
            helpPayByAnyPlayer(cost, sa);
        }

        if (sa.hasParam("TapCreaturesForMana")) {
            adjustCostByConvokeOrImprovise(cost, sa, activator, false, true, test);
        }

        adjustCostByWaterbend(cost, sa, payer, test);

        // Reset card state (if changed)
        if (isStateChangeToFaceDown) {
            host.setFaceDown(false);
            host.setState(CardStateName.Original, false);
        }

        return true;
    }
    // GetSpellCostChange

    private static boolean adjustCostByAssist(ManaCostBeingPaid cost, final SpellAbility sa, boolean test) {
        // 702.132a Assist is a static ability that modifies the rules of paying for the spell with assist (see rules 601.2g-h).
        // If the total cost to cast a spell with assist includes a generic mana component, before you activate mana abilities while casting it, you may choose another player.
        // That player has a chance to activate mana abilities. Once that player chooses not to activate any more mana abilities, you have a chance to activate mana abilities.
        // Before you begin to pay the total cost of the spell, the player you chose may pay for any amount of the generic mana in the spell’s total cost.
        int genericLeft = cost.getUnpaidShards(ManaCostShard.GENERIC);
        if (genericLeft == 0) {
            return true;
        }

        Player activator = sa.getActivatingPlayer();
        PlayerCollection otherPlayers = activator.getAllOtherPlayers();

        Player assistant = activator.getController().choosePlayerToAssistPayment(otherPlayers, sa, "Choose a player to assist paying this spell", genericLeft);
        if (assistant == null) {
            return true;
        }
        int requestedAmount = genericLeft;
        // TODO: Nice to have. Ask the player how much mana you are hoping someone will pay.
        return assistant.getController().helpPayForAssistSpell(cost, sa, genericLeft, requestedAmount);
    }

    // Nightmare Moon's "Anypony may ... help pay the cost": Assist's way of paying (702.132a), but every other player is
    // offered in turn order, not one the activator picks
    private static void helpPayByAnyPlayer(ManaCostBeingPaid cost, final SpellAbility sa) {
        Player activator = sa.getActivatingPlayer();
        sa.getPaymentHelpers().clear();
        for (Player p : activator.getGame().getPlayersInTurnOrder(activator)) {
            int genericLeft = cost.getUnpaidShards(ManaCostShard.GENERIC);
            if (genericLeft == 0) {
                return;
            }
            if (p.equals(activator)) {
                continue;
            }
            p.getController().helpPayForAssistSpell(cost, sa, genericLeft, genericLeft);
            if (cost.getUnpaidShards(ManaCostShard.GENERIC) < genericLeft) {
                sa.addPaymentHelper(p);
            }
        }
    }

    private static void adjustCostByWaterbend(ManaCostBeingPaid cost, SpellAbility sa, Player payer, boolean test) {
        Integer maxWaterbend = sa.getMaxWaterbend();
        if (maxWaterbend != null && maxWaterbend > 0) {
            adjustCostByConvokeOrImprovise(cost, sa, payer, true, true, test);
        }
    }

    private static void adjustCostByConvokeOrImprovise(ManaCostBeingPaid cost, final SpellAbility sa, final Player payer, boolean artifacts, boolean creatures, boolean test) {
        if (creatures && !artifacts) {
            sa.clearTappedForConvoke();
        }

        CardCollectionView untappedCards = CardLists.filter(payer.getCardsIn(ZoneType.Battlefield),
                CardPredicates.CAN_TAP);

        Integer maxReduction = null;
        if (artifacts && creatures) {
            maxReduction = sa.getMaxWaterbend();
            Predicate <Card> isArtifactOrCreature = card -> card.isArtifact() || card.isCreature();
            untappedCards = CardLists.filter(untappedCards, isArtifactOrCreature);
        } else if (artifacts) {
            untappedCards = CardLists.filter(untappedCards, CardPredicates.ARTIFACTS);
        } else {
            untappedCards = CardLists.filter(untappedCards, CardPredicates.CREATURES);
        }

        if (untappedCards.isEmpty()) {
            return;
        }

        Map<Card, ManaCostShard> convokedCards = payer.getController().chooseCardsForConvokeOrImprovise(sa,
                cost.toManaCost(), untappedCards, artifacts, creatures, maxReduction);

        CardCollection tapped = new CardCollection();
        for (final Entry<Card, ManaCostShard> conv : convokedCards.entrySet()) {
            Card c = conv.getKey();
            if (creatures && !artifacts) {
                sa.addTappedForConvoke(c);
            }
            cost.decreaseShard(conv.getValue(), 1);
            if (!test) {
                if (c.tap(sa, payer)) tapped.add(c);
            }
        }
        if (!tapped.isEmpty()) {
            final Map<AbilityKey, Object> runParams = AbilityKey.newMap();
            runParams.put(AbilityKey.Cards, tapped);
            payer.getGame().getTriggerHandler().runTrigger(TriggerType.TapAll, runParams, false);
        }
    }

    /** Shadowmoor Draw Spell: tapped creatures are untapped to pay, as convoke taps untapped ones; it counts as convoke. */
    private static void adjustCostByUntapConvoke(ManaCostBeingPaid cost, final SpellAbility sa, final Player payer, boolean test) {
        if (!sa.getHostCard().hasKeyword(Keyword.CONVOKE)) {
            sa.clearTappedForConvoke();
        }
        final CardCollectionView tappedCreatures = CardLists.filter(payer.getCreaturesInPlay(), Card::isTapped);
        if (tappedCreatures.isEmpty()) {
            return;
        }
        // untapping costs the AI nothing, so it uses every tapped creature that still has something to pay
        final Map<Card, ManaCostShard> convoked = payer.getController().isAI() ? untapConvokeAll(cost, tappedCreatures)
                : payer.getController().chooseCardsForConvokeOrImprovise(sa, cost.toManaCost(), tappedCreatures, false, true, null);
        for (final Entry<Card, ManaCostShard> conv : convoked.entrySet()) {
            final Card c = conv.getKey();
            sa.addTappedForConvoke(c);
            cost.decreaseShard(conv.getValue(), 1);
            if (!test) {
                sa.addUntappedForConvoke(c);
                c.untap(null, payer);
            }
        }
    }

    private static Map<Card, ManaCostShard> untapConvokeAll(final ManaCostBeingPaid cost, final CardCollectionView creatures) {
        final ManaCostBeingPaid left = new ManaCostBeingPaid(cost);
        final Map<Card, ManaCostShard> result = new java.util.HashMap<>();
        for (final Card c : creatures) {
            ManaCostShard pays = null;
            for (final ManaCostShard shard : left.getDistinctShards()) {
                if (shard != ManaCostShard.GENERIC && c.getColor().hasAnyColor(shard.getColorMask())) {
                    pays = shard;
                    break;
                }
            }
            if (pays == null && left.getUnpaidShards(ManaCostShard.GENERIC) > 0) {
                pays = ManaCostShard.GENERIC;
            }
            if (pays != null) {
                left.decreaseShard(pays, 1);
                result.put(c, pays);
            }
        }
        return result;
    }

    private static void adjustCostByOffering(final ManaCostBeingPaid cost, final SpellAbility sa) {
        String offeringType = "";
        for (KeywordInterface inst : sa.getHostCard().getKeywords(Keyword.OFFERING)) {
            final String kw = inst.getOriginal();
            offeringType = kw.split(":")[1];
            break;
        }

        CardCollectionView canOffer = CardLists.filter(sa.getActivatingPlayer().getCardsIn(ZoneType.Battlefield),
                CardPredicates.isType(offeringType), CardPredicates.canBeSacrificedBy(sa, false));

        final CardCollectionView toSacList = sa.getHostCard().getController().getController().choosePermanentsToSacrifice(sa, 0, 1, canOffer, offeringType);

        if (toSacList.isEmpty()) {
            return;
        }
        Card toSac = toSacList.getFirst();

        cost.subtractManaCost(toSac.getManaCost());

        sa.setSacrificedAsOffering(toSac);
        toSac.setUsedToPay(true); //stop it from interfering with mana input
    }

    private static void adjustCostByEmerge(final ManaCostBeingPaid cost, final SpellAbility sa, final Emerge emerge) {
        String validStr = emerge.getValidType();
        Player p = sa.getActivatingPlayer();
        CardCollectionView canEmerge = CardLists.filter(p.getCardsIn(ZoneType.Battlefield),
                CardPredicates.restriction(validStr, p, sa.getHostCard(), sa),
                CardPredicates.canBeSacrificedBy(sa, false));

        final CardCollectionView toSacList = p.getController().choosePermanentsToSacrifice(sa, 0, 1, canEmerge, validStr);

        if (toSacList.isEmpty()) {
            return;
        }
        Card toSac = toSacList.getFirst();

        cost.decreaseGenericMana(toSac.getCMC());

        sa.setSacrificedAsEmerge(toSac);
        toSac.setUsedToPay(true); //stop it from interfering with mana input
    }
    /**
     * Applies applyRaiseCostAbility ability.
     * 
     * @param staticAbility
     *            a StaticAbility
     * @param sa
     *            the SpellAbility
     * @param manaCost
     *            a ManaCost
     */
    private  static void applySetCostAbility(final StaticAbility staticAbility, final SpellAbility sa, final ManaCostBeingPaid manaCost) {
        final String amount = staticAbility.getParam("Amount");

        if (!checkRequirement(sa, staticAbility)) {
            return;
        }

        int value = Integer.parseInt(amount);

        if (staticAbility.hasParam("RaiseTo")) {
            value = Math.max(value - manaCost.getConvertedManaCost(), 0);
        }

        manaCost.increaseGenericMana(value);
    }

    /**
     * Applies applyReduceCostAbility ability.
     * 
     * @param staticAbility
     *            a StaticAbility
     * @param sa
     *            the SpellAbility
     * @param manaCost
     *            a ManaCost
     */
    private static int applyReduceCostAbility(final StaticAbility staticAbility, final SpellAbility sa, final ManaCostBeingPaid manaCost, int sumReduced) {
        //Can't reduce zero cost
        if (manaCost.toString().equals("{0}")) {
            return 0;
        }
        final Card hostCard = staticAbility.getHostCard();
        final Card card = sa.getHostCard();
        final String amount = staticAbility.getParam("Amount");

        int value;
        if ("AffectedX".equals(amount)) {
            value = AbilityUtils.calculateAmount(card, amount, staticAbility);
        } else if ("Undaunted".equals(amount)) {
            value = card.getController().getOpponents().size();
        } else if (staticAbility.hasParam("Relative")) {
            // TODO: update cards with "This spell costs X less to cast...if you..."
            // The caster is sa.getActivatingPlayer()
            // cards like Hostage Taker can cast spells from other players.
            value = AbilityUtils.calculateAmount(hostCard, staticAbility.hasSVar(amount) ? staticAbility.getSVar(amount) : amount, sa);
        } else {
            value = AbilityUtils.calculateAmount(hostCard, amount, staticAbility);
        }

        if (staticAbility.hasParam("UpTo")) {
            value = sa.getActivatingPlayer().getController().chooseNumberForCostReduction(sa, 0, value);
        }

        // Lona, Tracker of the Known: {W}, {U}, {B}, {R}, or {G} less - one colored mana symbol the spell has
        if ("AnyOneColored".equals(staticAbility.getParam("Color"))) {
            for (final ManaCostShard shard : manaCost.getDistinctShards()) {
                if (shard.getColorMask() != 0 && !shard.isPhyrexian()) {
                    manaCost.decreaseShard(shard, 1);
                    break;
                }
            }
            return 0;
        }
        if (staticAbility.hasParam("Color")) {
            final String color = staticAbility.getParam("Color");
            int sumGeneric = 0;
            // might be problematic for weird hybrid combinations
            for (final String cost : color.split(" ")) {
                if (StringUtils.isNumeric(cost)) {
                    sumGeneric += Integer.parseInt(cost) * value;
                } else if (staticAbility.hasParam("IgnoreGeneric")) {
                    manaCost.decreaseShard(ManaCostShard.parseNonGeneric(cost), value);
                } else {
                    manaCost.subtractManaCost(new ManaCost(Strings.repeat(cost + " ", value)));
                }
            }
            return sumGeneric;
        } else {
            int minMana = 0;
            if (staticAbility.hasParam("MinMana")) {
                minMana = Integer.parseInt(staticAbility.getParam("MinMana"));
            }

            final int maxReduction = manaCost.getConvertedManaCost() - minMana - sumReduced;
            if (maxReduction > 0) {
                return Math.min(value, maxReduction);
            }
        }
        return 0;
    }    

    /**
     * Minnea, Planar Tourist: a reduction only the caster can vouch for (honor system) is asked when the cost is
     * really paid, not while it's only being estimated; the AI never claims it (user ruling 2026-10-21).
     */
    private static boolean honorAsk(final StaticAbility st, final SpellAbility sa, final Player activator, final boolean test) {
        if (test || activator.getController().isAI()) {
            return false;
        }
        final String question = st.getParam("HonorAsk").replace("CARDNAME", sa.getHostCard().getTranslatedName())
                .replace("CHOSENTYPE", st.getHostCard().getChosenType());
        return activator.getController().confirmAction(sa, null, question, null);
    }

    private static boolean checkRequirement(final SpellAbility sa, final StaticAbility st) {
        if (!st.checkConditions()) {
            return false;
        }

        final Card hostCard = st.getHostCard();
        final Player controller = hostCard.getController();
        final Player activator = sa.getActivatingPlayer();
        final Card card = sa.getHostCard();
        final Game game = hostCard.getGame();

        if (!st.matchesValidParam("ValidCard", card)) {
            return false;
        }
        if (!st.matchesValidParam("ValidSpell", sa)) {
            return false;
        }
        if (!st.matchesValidParam("Activator", activator)) {
            return false;
        }

        if (st.hasParam("Type")) {
            switch (st.getParam("Type")) {
                case "Spell" -> {
                    if (!sa.isSpell()) {
                        return false;
                    }
                    if (st.hasParam("OnlyFirstSpell")) {
                        if (activator == null) {
                            return false;
                        }
                        List<Card> list;
                        if (st.hasParam("ValidCard")) {
                            list = CardUtil.getThisTurnCast(st.getParam("ValidCard"), hostCard, st, controller);
                        } else {
                            list = game.getStack().getSpellCardsCastThisTurn();
                        }

                        if (st.hasParam("ValidSpell")) {
                            list = CardLists.filterAsList(list, CardPredicates.castSA(
                                    SpellAbilityPredicates.isValid(st.getParam("ValidSpell").split(","), controller, hostCard, st))
                            );
                        }

                        if (!CardLists.filterControlledBy(list, activator).isEmpty()) return false;
                    }
                }
                case "Ability" -> {
                    if (!sa.isActivatedAbility() || sa.isReplacementAbility()) {
                        return false;
                    }
                }
                case "Foretell" -> {
                    if (!sa.isForetelling()) {
                        return false;
                    }
                    if (st.hasParam("FirstForetell") && activator.getNumForetoldThisTurn() > 0) {
                        return false;
                    }
                }
            }

        }
        if (st.hasParam("AffectedZone")) {
            List<ZoneType> zones = ZoneType.listValueOf(st.getParam("AffectedZone"));
            if (sa.isSpell() && card.wasCast()) {
                if (!zones.contains(card.getCastFrom().getZoneType())) {
                    return false;
                }
            } else {
                Zone z = card.getLastKnownZone();
                if (z == null || !zones.contains(z.getZoneType())) {
                    return false;
                }
            }
        }
        if (st.hasParam("ValidTarget")) {
            SpellAbility curSa = sa;
            boolean targetValid = false;
            outer: while (curSa != null) {
                if (!curSa.usesTargeting()) {
                    curSa = curSa.getSubAbility();
                    continue;
                }
                for (GameObject target : curSa.getTargets()) {
                    if (target.isValid(st.getParam("ValidTarget").split(","), controller, hostCard, curSa)) {
                        targetValid = true;
                        break outer;
                    }
                }
                curSa = curSa.getSubAbility();
            }
            if (st.hasParam("UnlessValidTarget")) {
                if (targetValid) {
                    return false;
                }
            } else if (!targetValid) {
                return false;
            }
        }
        return true;
    }
}
