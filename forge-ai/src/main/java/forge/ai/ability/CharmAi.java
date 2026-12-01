package forge.ai.ability;

import com.google.common.collect.Lists;
import forge.ai.*;
import forge.game.GameActionUtil;
import forge.game.ability.AbilityUtils;
import forge.game.ability.effects.CharmEffect;
import forge.game.card.Card;
import forge.game.keyword.Keyword;
import forge.game.player.Player;
import forge.game.spellability.AbilitySub;
import forge.game.spellability.OptionalCost;
import forge.game.spellability.OptionalCostValue;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;
import forge.util.Aggregates;
import forge.util.MyRandom;
import forge.util.collect.FCollection;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;

public class CharmAi extends SpellAbilityAi {
    @Override
    protected AiAbilityDecision checkApiLogic(Player ai, SpellAbility sa) {
        if (ai.equals(sa.getActivatingPlayer()) && sa.hasParam("PhoneAFriend")) {
            // Phone a Friend: the friend picks (CharmEffect), so no chosen list. Every mode helps, but drawing seven
            // from a short library could lose the game, and the friend might pick it
            sa.setChosenList(null);
            sa.setSubAbility(null);
            return ai.getCardsIn(ZoneType.Library).size() > 10
                    ? new AiAbilityDecision(100, AiPlayDecision.WillPlay)
                    : new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
        }
        if (ai.equals(sa.getActivatingPlayer()) && "TruthOrDare".equals(sa.getParam("AILogic"))) {
            // the target opponent chooses and either mode helps; no chosen list, or the opponent's AI would reuse it.
            // Targets are set once they've chosen (ComputerUtil.handlePlayingSpellAbility)
            // (an opponent down to ten cards would just take Dare for free)
            sa.setChosenList(null);
            sa.setSubAbility(null);
            return ai.getOpponents().stream().anyMatch(o -> o.getCardsIn(ZoneType.Library).size() > 10)
                    ? new AiAbilityDecision(100, AiPlayDecision.WillPlay)
                    : new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
        }
        final Card source = sa.getHostCard();
        List<AbilitySub> choices = CharmEffect.makePossibleOptions(sa);

        int num;
        int min;
        if (sa.isEntwine()) {
            num = min = choices.size();
        } else {
            num = AbilityUtils.calculateAmount(source, sa.getParamOrDefault("CharmNum", "1"), sa);
            min = sa.hasParam("MinCharmNum") ? AbilityUtils.calculateAmount(source, sa.getParam("MinCharmNum"), sa) : num;
            num += sa.getExtraCharmModes();
        }

        boolean timingRight = sa.isTrigger(); //is there a reason to play the charm now?
        boolean choiceForOpp = !ai.equals(sa.getActivatingPlayer());
        // Far Out: CharmEffect lets the AI take one or more different modes, so it may pick every mode it wants
        // (a random modal spell is chosen at random anyway)
        if (!sa.isEntwine() && !choiceForOpp && !sa.hasParam("Random")
                && CharmEffect.canChooseAnyNumberOfModes(sa, ai, choices.size(), min, num, sa.hasParam("CanRepeatModes"))) {
            num = choices.size();
            min = 1;
        }

        // Reset the chosen list otherwise it will be locked in forever by earlier calls
        sa.setChosenList(null);
        sa.setSubAbility(null);
        List<AbilitySub> chosenList;

        if (choiceForOpp && "TruthOrDare".equals(sa.getParam("AILogic"))) {
            // Dare (mill all but the bottom ten) is free once the library is down to ten; otherwise a revealed hand
            // costs far less than ten turns' clock
            boolean dareIsFree = ai.getCardsIn(ZoneType.Library).size() <= 10;
            chosenList = Lists.newArrayList(choices.get(dareIsFree ? 1 : 0));
        } else if (choiceForOpp && sa.hasParam("PhoneAFriend")) {
            chosenList = Lists.newArrayList(phoneAFriendForOpponent(ai, sa.getActivatingPlayer(), choices));
        } else if (choiceForOpp) {
            // This branch is for "An Opponent chooses" Charm spells from Alliances
            // Current just choose the first available spell, which seem generally less disastrous for the AI.
            chosenList = choices.subList(1, choices.size());
        } else if (sa.hasParam("PawprintExact")) {
            chosenList = chooseExactTotal(sa, choices, ai);
        } else if (sa.hasParam("Pawprint") && sa.hasParam("CanRepeatModes")) {
            // High and Dry Black Market: "up to" a total with repeats - spend as much of it as fits
            chosenList = Lists.newArrayList();
            final int limit = AbilityUtils.calculateAmount(sa.getHostCard(), sa.getParam("Pawprint"), sa);
            for (int total = limit; total > 0 && chosenList.isEmpty(); total--) {
                chosenList = chooseExactTotal(sa, choices, ai, total);
            }
        } else if ("Triskaidekaphobia".equals(ComputerUtilAbility.getAbilitySourceName(sa))) {
            chosenList = chooseTriskaidekaphobia(choices, ai);
        } else if (num == 1 && min <= 1 && forge.ai.simulation.FlickerLoopPlan.untapsMana(sa.getHostCard()) > 0
                && forge.ai.simulation.FlickerLoopPlan.lotusLoop(ai) && untapMode(choices) != null) {
            // the flicker loop: the creature that came back untaps the big mana source
            chosenList = Lists.newArrayList(untapMode(choices));
        } else if (UnCardAi.handlesCharm(sa)) {
            chosenList = UnCardAi.chooseNight(ai, choices);
        } else if (choices.stream().anyMatch(c -> c.hasParam("AIPreferred"))) {
            // the script names the mode the AI wants (Shellephant defines itself as a 3/3)
            chosenList = Lists.newArrayList();
            for (final AbilitySub c : choices) {
                if (c.hasParam("AIPreferred") && chosenList.size() < num) {
                    chosenList.add(c);
                }
            }
        } else {
            // only randomize if not all possible together
            if (num < choices.size()) {
                Collections.shuffle(choices, MyRandom.getRandom());
            }

            /*
             * The generic chooseOptionsAi uses canPlayAi() to determine good choices
             * which means most "bonus" effects like life-gain and random pumps will
             * usually not be chosen. This is designed to force the AI to only select
             * the best choice(s) since it does not actually know if it can pay for
             * "bonus" choices (eg. Entwine/Escalate).
             * chooseMultipleOptionsAi() uses "AILogic$Good" tags to manually identify
             * bonus choice(s) for the AI otherwise it might be too hard to ever fulfil
             * minimum choice requirements with canPlayAi() alone.
             */
            chosenList = min > 1 ? chooseMultipleOptionsAi(sa, choices, ai, min)
                    : chooseOptionsAi(sa, choices, ai, timingRight, num, min);
            // Your Wish Is My Command: the picks above stop at the minimum, so top up with any extra mode it wants
            if (sa.getExtraCharmModes() > 0 && chosenList != null && chosenList.size() >= min) {
                for (final AbilitySub sub : choices) {
                    if (chosenList.size() >= num) {
                        break;
                    }
                    if (chosenList.contains(sub)) {
                        continue;
                    }
                    sub.setActivatingPlayer(ai);
                    if (SpellApiToAi.Converter.get(sub).canPlayWithSubs(ai, sub).willingToPlay()
                            && canPayForAdditionalMode(sa, chosenList, sub, ai)) {
                        chosenList.add(sub);
                    }
                }
            }
        }

        if (chosenList.isEmpty()) {
            if (timingRight) {
                // Set minimum choices for triggers where chooseMultipleOptionsAi() returns null
                chosenList = chooseOptionsAi(sa, choices, ai, true, num, min);
                if (chosenList.isEmpty() && min != 0) {
                    return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
                }
            } else {
                return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
            }
        }

        if (num > 1 && !chosenList.isEmpty() && forge.ai.simulation.FlickerLoopPlan.untapsMana(sa.getHostCard()) > 0
                && forge.ai.simulation.FlickerLoopPlan.lotusLoop(ai) && untapMode(choices) != null
                && !chosenList.contains(untapMode(choices))) {
            // the flicker loop with several modes to choose: the number stays, the Untap mode takes the first place
            chosenList = new ArrayList<>(chosenList);
            chosenList.set(0, untapMode(choices));
        }

        // store the choices so they'll get reused
        sa.setChosenList(chosenList);

        if (choiceForOpp) {
            return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
        }

        if (sa.isSpell()) {
            // prebuild chain to improve cost calculation accuracy
            CharmEffect.chainAbilities(sa, chosenList);
        }

        if (chosenList.size() < num) {
            if (sa.isEntwine()) {
                return new AiAbilityDecision(0, AiPlayDecision.CostNotAcceptable);
            }
            // TODO return lower score since the SA wouldn't be used to its full effectiveness
        }

        return super.checkApiLogic(ai, sa);
    }

    private static AbilitySub untapMode(final List<AbilitySub> choices) {
        for (final AbilitySub sub : choices) {
            if (sub.getApi() == forge.game.ability.ApiType.Untap) {
                return sub;
            }
        }
        return null;
    }

    /**
     * Pick Your Poison: modes worth exactly the total. Fills greedily from the costliest mode (usually the strongest),
     * first with modes worth playing on their own, then with ones merely acceptable as an add-on.
     */
    private List<AbilitySub> chooseExactTotal(SpellAbility sa, List<AbilitySub> choices, final Player ai) {
        return chooseExactTotal(sa, choices, ai, AbilityUtils.calculateAmount(sa.getHostCard(), sa.getParam("Pawprint"), sa));
    }

    private List<AbilitySub> chooseExactTotal(SpellAbility sa, List<AbilitySub> choices, final Player ai, final int total) {
        final boolean repeat = sa.hasParam("CanRepeatModes");
        final List<AbilitySub> byValue = Lists.newArrayList(choices);
        byValue.sort((a, b) -> CharmEffect.pawprintValue(b) - CharmEffect.pawprintValue(a));
        final List<AbilitySub> good = Lists.newArrayList();
        final List<AbilitySub> acceptable = Lists.newArrayList();
        for (AbilitySub sub : byValue) {
            sub.setActivatingPlayer(ai);
            if (SpellApiToAi.Converter.get(sub).canPlayWithSubs(ai, sub).willingToPlay()) {
                good.add(sub);
                acceptable.add(sub);
            } else if (SpellApiToAi.Converter.get(sub).chkDrawbackWithSubs(ai, sub).willingToPlay()) {
                acceptable.add(sub);
            }
        }
        for (List<AbilitySub> pool : List.of(good, acceptable)) {
            final List<AbilitySub> chosen = Lists.newArrayList();
            int left = total;
            for (int i = 0; i < pool.size() && left > 0; i++) {
                final AbilitySub sub = pool.get(i);
                final int v = CharmEffect.pawprintValue(sub);
                final List<Integer> rest = Lists.newArrayList();
                for (int j = repeat ? i : i + 1; j < pool.size(); j++) {
                    rest.add(CharmEffect.pawprintValue(pool.get(j)));
                }
                while (v <= left && CharmEffect.canTotalExactly(rest, left - v, repeat)) {
                    chosen.add(sub);
                    left -= v;
                    if (!repeat) {
                        break;
                    }
                }
            }
            if (left == 0 && !chosen.isEmpty()) {
                return chosen;
            }
        }
        return Lists.newArrayList();
    }

    private List<AbilitySub> chooseOptionsAi(SpellAbility sa, List<AbilitySub> choices, final Player ai, boolean isTrigger, int num, int min) {
        List<AbilitySub> chosen = Lists.newArrayList();
        AiController aic = ((PlayerControllerAi) ai.getController()).getAi();

        // TODO the AI doesn't know how to effectively handle repeated choices from CanRepeatModes yet.
        final int pawprintLimit = sa.hasParam("Pawprint") ? AbilityUtils.calculateAmount(sa.getHostCard(), sa.getParam("Pawprint"), sa) : 0;
        if (pawprintLimit > 0) {
            // try to pay for the more expensive subs first
            Collections.reverse(choices);
        }
        int pawprintAmount = 0;

        // First pass using standard canPlayAi() for good choices
        for (AbilitySub sub : choices) {
            handleDependentModes(sa, chosen, sub);
            sub.setActivatingPlayer(ai);
            // TODO instead of shuffling check all to sort by AiAbilityDecision rating
            if (SpellApiToAi.Converter.get(sub).canPlayWithSubs(ai, sub).willingToPlay() && canPayForAdditionalMode(sa, chosen, sub, ai)) {
                if (pawprintLimit > 0) {
                    int curPawprintAmount = AbilityUtils.calculateAmount(sub.getHostCard(), sub.getParamOrDefault("Pawprint", "0"), sub);
                    if (pawprintAmount + curPawprintAmount > pawprintLimit) {
                        continue;
                    }
                    pawprintAmount += curPawprintAmount;
                }
                chosen.add(sub);
                if (chosen.size() == num) {
                    // maximum choices reached
                    break;
                }
            }
        }
        if (isTrigger && chosen.size() < min) {
            // Second pass using doTrigger(false) to fulfill minimum choice
            choices.removeAll(chosen);
            for (AbilitySub sub : choices) {
                handleDependentModes(sa, chosen, sub);
                if (aic.doTrigger(sub, false)) {
                    chosen.add(sub);
                    if (chosen.size() == min) {
                        break;
                    }
                }
            }
            // Third pass using doTrigger(true) to force fill minimum choices
            if (chosen.size() < min) {
                choices.removeAll(chosen);
                for (AbilitySub sub : choices) {
                    handleDependentModes(sa, chosen, sub);
                    if (aic.doTrigger(sub, true)) {
                        chosen.add(sub);
                        if (chosen.size() == min) {
                            break;
                        }
                    }
                }
            }
        }
        if (!isTrigger && !chosen.isEmpty() && chosen.size() < num && min < num) {
            // Optional extra modes can be worth adding even when canPlaySa() is too strict for a standalone mode.
            choices.removeAll(chosen);
            for (AbilitySub sub : choices) {
                handleDependentModes(sa, chosen, sub);
                sub.setActivatingPlayer(ai);
                if (SpellApiToAi.Converter.get(sub).chkDrawbackWithSubs(ai, sub).willingToPlay()
                        && canPayForAdditionalMode(sa, chosen, sub, ai)) {
                    chosen.add(sub);
                    if (chosen.size() == num) {
                        break;
                    }
                }
            }
        }
        if (chosen.size() < min) {
            // not enough choices
            chosen.clear();
        }
        sa.setSubAbility(null);
        return chosen;
    }

    /**
     * Phone a Friend, when nobody answered and the AI is the opponent who chooses: the mode that helps the caster least.
     * Drawing seven from a library of six or fewer loses them the game; otherwise each mode is weighed roughly - a stolen
     * creature by its value, two copies by twice theirs, and an extra turn and seven cards as big fixed amounts.
     */
    private static AbilitySub phoneAFriendForOpponent(final Player ai, final Player caster, final List<AbilitySub> choices) {
        AbilitySub best = choices.get(0);
        int lowest = Integer.MAX_VALUE;
        for (final AbilitySub mode : choices) {
            int value;
            switch (mode.getApi()) {
                case Draw -> value = caster.getCardsIn(ZoneType.Library).size() < 7 ? -1 : 700;
                case GainControl -> {
                    final Card mine = ComputerUtilCard.getBestCreatureAI(ai.getCreaturesInPlay());
                    value = mine == null ? 0 : ComputerUtilCard.evaluateCreature(mine);
                }
                case CopyPermanent -> {
                    final Card theirs = ComputerUtilCard.getBestCreatureAI(caster.getCreaturesInPlay());
                    value = theirs == null ? 0 : 2 * ComputerUtilCard.evaluateCreature(theirs);
                }
                case AddTurn -> value = 500;
                default -> value = 600;
            }
            if (value < lowest) {
                lowest = value;
                best = mode;
            }
        }
        return best;
    }

    private List<AbilitySub> chooseTriskaidekaphobia(List<AbilitySub> choices, final Player ai) {
        List<AbilitySub> chosenList = Lists.newArrayList();
        if (choices == null || choices.isEmpty()) { return chosenList; }

        AbilitySub gain = choices.get(0);
        AbilitySub lose = choices.get(1);
        FCollection<Player> opponents = ai.getOpponents();

        boolean oppTainted = false;
        boolean allyTainted = ai.isCardInPlay("Tainted Remedy");
        final int aiLife = ai.getLife(); 

        //Check if Opponent controls Tainted Remedy
        for (Player p : opponents) {
            if (p.isCardInPlay("Tainted Remedy")) {
                oppTainted = true;
                break;
            }
        }
        // if ai or ally of ai does control Tainted Remedy, prefer gain life instead of lose
        if (!allyTainted) {
            for (Player p : ai.getAllies()) {
                if (p.isCardInPlay("Tainted Remedy")) {
                    allyTainted = true;
                    break;
                }
            }
        }
        
        if (!ai.canLoseLife() || ai.cantLose()) {
            // ai can't lose life, or can't lose the game, don't think about others
            chosenList.add(allyTainted ? gain : lose);
        } else if (oppTainted || ai.getGame().isCardInPlay("Rain of Gore")) {
            // Rain of Gore does negate lifegain, so don't benefit the others
            // same for if a opponent does control Tainted Remedy
            // but if ai can't gain life, the effects are negated
            chosenList.add(ai.canGainLife() ? lose : gain);
        } else if (ai.getGame().isCardInPlay("Sulfuric Vortex")) {
            // no life gain, but extra life loss.
            if (aiLife >= 17)
                chosenList.add(lose);
            // try to prevent to get to 13 with extra lose
            else if (aiLife < 13 || ((aiLife - 13) % 2) == 1) {
                chosenList.add(gain);
            } else {
                chosenList.add(lose);
            }
        } else if (ai.canGainLife() && aiLife <= 5) {
            // critical Life try to gain more
            chosenList.add(gain);
        } else if (!ai.canGainLife() && aiLife == 14) {
            // ai can't gain life, but try to avoid falling to 13
            // but if a opponent does control Tainted Remedy its irrelevant
            chosenList.add(oppTainted ? lose : gain);
        } else if (allyTainted) {
            // Tainted Remedy negation logic, try gain instead of lose
            // because negation does turn it into lose for opponents
            boolean oppCritical = false;
            // an opponent is Critical = 14, and can't gain life, try to lose life instead
            // but only if ai doesn't kill itself with that.
            if (aiLife != 14) {
                for (Player p : opponents) {
                    if (p.getLife() == 14 && !p.canGainLife() && p.canLoseLife()) {
                        oppCritical = true;
                        break;
                    }
                }
            }
            chosenList.add(aiLife == 12 || oppCritical ? lose : gain);
        } else {
            // normal logic, try to gain life if its critical
            boolean oppCritical = false;
            // an opponent is Critical = 12, and can gain life, try to gain life instead
            // but only if ai doesn't kill itself with that.
            if (aiLife != 12) {
                for (Player p : opponents) {
                    if (p.getLife() == 12 && p.canGainLife()) {
                        oppCritical = true;
                        break;
                    }
                }
            }
            chosenList.add(aiLife == 14 || aiLife <= 10 || oppCritical ? gain : lose);
        }
        return chosenList;
    }

    // Choice selection for charms that require multiple choices (e.g. Cryptic Command)
    private List<AbilitySub> chooseMultipleOptionsAi(SpellAbility sa, List<AbilitySub> choices, final Player ai, int min) {
        AbilitySub goodChoice = null;
        List<AbilitySub> chosen = Lists.newArrayList();
        AiController aic = ((PlayerControllerAi) ai.getController()).getAi();
        for (AbilitySub sub : choices) {
            handleDependentModes(sa, chosen, sub);
            sub.setActivatingPlayer(ai);
            // Assign generic good choice to fill up choices if necessary 
            if ("Good".equals(sub.getParam("AILogic")) && aic.doTrigger(sub, false)) {
                goodChoice = sub;
            } else if (SpellApiToAi.Converter.get(sub).canPlayWithSubs(ai, sub).willingToPlay()) {
                chosen.add(sub);
                if (chosen.size() == min) {
                    break; // enough choices
                }
            }
        }
        // Add generic good choice if one more choice is needed
        if (chosen.size() == min - 1 && goodChoice != null) {
            chosen.add(0, goodChoice);  // hack to make Dromoka's Command fight targets work
        }
        if (chosen.size() != min) {
            chosen.clear();
        }
        sa.setSubAbility(null);
        return chosen;
    }

    private void handleDependentModes(SpellAbility sa, List<AbilitySub> chosen, AbilitySub sub) {
        // ensure once one mode found a viable X others reuse it to avoid screwing up
        if (chosen.isEmpty() && sa.costHasManaX()) {
            sa.setXManaCostPaid(null);
        }
        // support "Each mode must target a different..."
        if (!chosen.isEmpty() && sub.hasParam("TargetUnique")) {
            sa.setSubAbility(null);
            CharmEffect.chainAbilities(sa, chosen);
            sa.appendSubAbility(sub);
        }
    }

    private boolean canPayForAdditionalMode(SpellAbility sa, List<AbilitySub> chosen, AbilitySub sub, Player ai) {
        Card source = sa.getHostCard();
        if (!source.hasKeyword(Keyword.ESCALATE) && !source.hasKeyword(Keyword.SPREE) && !source.hasKeyword(Keyword.TIERED)) {
            return true;
        }
        try {
            List<AbilitySub> testModes = Lists.newArrayList(chosen);
            testModes.add(sub);
            sa.setSubAbility(null);
            CharmEffect.chainAbilities(sa, testModes);
            return ComputerUtilCost.canPayCost(sa, ai, false);
        } finally {
            sa.setSubAbility(null);
        }
    }

    @Override
    public Player chooseSinglePlayer(Player ai, SpellAbility sa, Iterable<Player> opponents, Map<String, Object> params) {
        return Aggregates.random(opponents);
    }

    @Override
    public List<OptionalCostValue> chooseOptionalCosts(Player payer, SpellAbility chosen, List<OptionalCostValue> optionalCostValues) {
        List<OptionalCostValue> chosenCosts = super.chooseOptionalCosts(payer, chosen, optionalCostValues);

        Optional<OptionalCostValue> entwine = chosenCosts.stream().filter(c -> c.getType() == OptionalCost.Entwine).findFirst();
        if (entwine.isPresent()) {
            SpellAbility entwined = GameActionUtil.addOptionalCosts(chosen, chosenCosts);
            if (!checkApiLogic(payer, entwined).willingToPlay()) {
                chosenCosts.remove(entwine.get());
            }
        }

        return chosenCosts;
    }

    @Override
    public AiAbilityDecision chkDrawbackWithSubs(Player aiPlayer, AbilitySub ab) {
        // choices were already targeted
        if (ab.getRootAbility().getChosenList() != null) {
            return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
        }
        return super.chkDrawbackWithSubs(aiPlayer, ab);
    }

    @Override
    protected AiAbilityDecision doTriggerNoCost(final Player aiPlayer, final SpellAbility sa, final boolean mandatory) {
        // trying to retarget a copy, so leave the modes alone
        if (sa.isCopied()) {
            return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
        }
        return super.doTriggerNoCost(aiPlayer, sa, mandatory);
    }

}
