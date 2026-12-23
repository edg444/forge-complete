package forge.game.ability.effects;

import com.google.common.collect.Iterables;
import com.google.common.collect.Lists;
import com.google.common.collect.Maps;
import forge.game.PlanarDice;
import forge.game.ability.AbilityKey;
import forge.game.ability.AbilityUtils;
import forge.game.ability.SpellAbilityEffect;
import forge.game.card.*;
import forge.game.cost.Cost;
import forge.game.event.GameEventRollDice;
import forge.game.event.GameEventRollDie;
import forge.game.player.Player;
import forge.game.player.PlayerCollection;
import forge.game.player.PlayerController;
import forge.game.replacement.ReplacementType;
import forge.game.spellability.SpellAbility;
import forge.game.trigger.TriggerType;
import forge.game.zone.ZoneType;
import forge.game.staticability.StaticAbility;
import forge.game.staticability.StaticAbilityMode;
import forge.game.staticability.StaticAbilityRollDiceMod;
import forge.game.Game;
import forge.game.GameLogEntryType;
import forge.util.Lang;
import forge.util.Localizer;
import forge.util.MyRandom;
import org.apache.commons.lang3.StringUtils;

import java.util.*;
import java.util.function.Consumer;

import static forge.game.staticability.StaticAbilityMode.RollDiceIncrement;
import static forge.game.staticability.StaticAbilityMode.RollDiceReplace;
import static forge.game.staticability.StaticAbilityMode.RollDiceReroll;

public class RollDiceEffect extends SpellAbilityEffect {

    public static String makeFormatedDescription(SpellAbility sa) {
        StringBuilder sb = new StringBuilder();
        final String key = "ResultSubAbilities";
        if (sa.hasParam(key)) {
            String [] diceAbilities = sa.getParam(key).split(",");
            for (String ab : diceAbilities) {
                String [] kv = ab.split(":");
                String desc = sa.getAdditionalAbility(kv[0]).getDescription();
                if (!desc.isEmpty()) {
                    sb.append("\n").append(desc);
                }
            }
        }

        return sb.toString();
    }

    public static class DieRollResult {
        private int index;
        private int naturalValue;
        private int modifiedValue;
        private int sides;
        private Player player;
        private PlanarDice planarDice;
        private List<Integer> combinedDice;

        public DieRollResult(int index, int naturalValue, int modifiedValue, int sides, Player player) {
            this.index =index;
            this.naturalValue = naturalValue;
            this.modifiedValue = modifiedValue;
            this.sides = sides;
            this.player = player;
        }

        public DieRollResult(PlanarDice planarDice, Player player) {
            this.planarDice = planarDice;
            this.player = player;
            this.sides = 6;
        }

        public int getIndex() {
            return index;
        }

        public void setIndex(int index) {
            this.index = index;
        }

        public Player getPlayer() {
            return player;
        }

        public void setPlayer(Player player) {
            this.player = player;
        }

        public int getNaturalValue() {
            return naturalValue;
        }
        /** The Big Idea: the physical dice whose total is this one result, or null for an ordinary die. */
        public List<Integer> getCombinedDice() {
            return combinedDice;
        }
        public void setCombinedDice(List<Integer> combinedDice) {
            this.combinedDice = combinedDice;
        }
        public int getModifiedValue() {
            return modifiedValue;
        }

        public void setNaturalValue(int naturalValue) {
            this.naturalValue = naturalValue;
        }
        public void setModifiedValue(int modifiedValue) {
            this.modifiedValue = modifiedValue;
        }

        public int getSides() {
            return sides;
        }

        public void setSides(int sides) {
            this.sides = sides;
        }

        public PlanarDice getPlanarDice() { return planarDice; }
        public void setPlanarDice (PlanarDice planarDice) { this.planarDice = planarDice; }

        public boolean equals(Object otherResult) {
            return otherResult instanceof DieRollResult && this.index == ((DieRollResult) otherResult).index;
        }

        @Override
        public String toString() {
            return planarDice != null ? planarDice.toString() : String.valueOf(modifiedValue);
        }
    }

    public static List<DieRollResult> getResultsList(List<Integer> naturalResults, int sides, Player player) {
        List<DieRollResult> results = new ArrayList<>();
        for (int i = 0; i < naturalResults.size(); i++) {
            int r = naturalResults.get(i);
            results.add(new DieRollResult(i, r, r, sides, player));
        }
        return results;
    }

    public static List<Integer> getNaturalResults(List<DieRollResult> results) {
        List<Integer> naturalResults = new ArrayList<>();
        for (DieRollResult r : results) {
            naturalResults.add(r.getNaturalValue());
        }
        return naturalResults;
    }

    public static List<Integer> getFinalResults(List<DieRollResult> results) {
        List<Integer> naturalResults = new ArrayList<>();
        for (DieRollResult r : results) {
            naturalResults.add(r.getModifiedValue());
        }
        return naturalResults;
    }

    public static List<Integer> getFinalResults(List<DieRollResult> results, Player player) {
        List<Integer> naturalResults = new ArrayList<>();
        for (DieRollResult r : results) {
            if (r.getPlayer().equals(player)) {
                naturalResults.add(r.getModifiedValue());
            }
        }
        return naturalResults;
    }

    /** Each physical die's result: a combined result counts as the dice it was made of (The Big Idea rulings). */
    public static List<Integer> getPhysicalResults(List<DieRollResult> results) {
        List<Integer> physical = new ArrayList<>();
        for (DieRollResult r : results) {
            if (r.getCombinedDice() == null) {
                physical.add(r.getModifiedValue());
            } else {
                physical.addAll(r.getCombinedDice());
            }
        }
        return physical;
    }

    /* (non-Javadoc)
     * @see forge.card.abilityfactory.SpellEffect#getStackDescription(java.util.Map, forge.card.spellability.SpellAbility)
     */
    @Override
    protected String getStackDescription(SpellAbility sa) {
        final PlayerCollection player = getTargetPlayers(sa);

        if(sa.hasParam("ToVisitYourAttractions")) {
            if (player.size() == 1 && player.get(0).equals(sa.getActivatingPlayer()))
                return "Roll to Visit Your Attractions.";
            else
                return String.format("%s %s to visit their Attractions.", Lang.joinHomogenous(player), Lang.joinVerb(player, "roll"));
        }

        StringBuilder stringBuilder = new StringBuilder();
        if (player.size() == 1 && player.get(0).equals(sa.getActivatingPlayer())) {
            stringBuilder.append("Roll ");
        } else {
            stringBuilder.append(player).append(" rolls ");
        }
        stringBuilder.append(sa.getParamOrDefault("Amount", "a")).append(" d");
        stringBuilder.append(sa.getParamOrDefault("Sides", "6"));
        if (sa.hasParam("IgnoreLower")) {
            stringBuilder.append(" and ignore the lower roll");
        }
        stringBuilder.append(".");
        return stringBuilder.toString();
    }

    public static int rollDiceForPlayer(SpellAbility sa, Player player, int amount, int sides) {
        boolean toVisitAttractions = sa != null && sa.hasParam("ToVisitYourAttractions");
        return rollDiceForPlayer(sa, player, amount, sides, 0, 0, null, toVisitAttractions);
    }
    public static int rollDiceForPlayerToVisitAttractions(Player player) {
        return rollDiceForPlayer(null, player, 1, 6, 0, 0, null, true);
    }
    private static int rollDiceForPlayer(SpellAbility sa, Player player, int amount, int sides, int ignore, int modifier, List<Integer> rollsResult, boolean toVisitAttractions) {
        if (amount == 0) {
            return 0;
        }

        // Pokey, the Scallywagg: a coin instead of each d20, tails 1 and heads 20. It's a flip, not a roll, so no
        // roll triggers or modifications (rulings)
        if (sides == 20 && !player.getController().isAI()
                && forge.game.staticability.StaticAbilityCoinDieSwap.applies(player, forge.game.staticability.StaticAbilityMode.D20AsCoinFlip)
                && player.getController().confirmAction(sa, null, "Flip a coin instead of rolling the d20? (tails is 1, heads is 20)", null)) {
            int total = modifier;
            forge.game.staticability.StaticAbilityCoinDieSwap.setSwapping(true);
            try {
                for (int i = 0; i < amount; i++) {
                    final boolean heads = forge.util.MyRandom.getRandom().nextBoolean();
                    player.getGame().fireEvent(new forge.game.event.GameEventFlipCoin(player.getView(), heads, false));
                    player.getGame().getAction().notifyOfValue(sa, player, heads ? "Heads (20)" : "Tails (1)", null);
                    player.flip();
                    final int value = heads ? 20 : 1;
                    total += value;
                    if (rollsResult != null) {
                        rollsResult.add(value);
                    }
                }
            } finally {
                forge.game.staticability.StaticAbilityCoinDieSwap.setSwapping(false);
            }
            return total;
        }

        Map<Player, Integer> ignoreChosenMap = Maps.newHashMap();
        Set<Card> dicePTExchanges = new HashSet<>();

        List<Integer> ignored = new ArrayList<>();
        List<List<Integer>> combinedRolls = new ArrayList<>();
        List<Integer> naturalRolls = rollAction(amount, sides, ignore, ignored, ignoreChosenMap, dicePTExchanges, combinedRolls, player);

        if (sa != null && sa.hasParam("UseHighestRoll")) {
            naturalRolls.subList(0, naturalRolls.size() - 1).clear();
        }

        List<DieRollResult> resultsList = getResultsList(naturalRolls, sides, player);
        List<StaticAbility> modsUsed = new ArrayList<>();

        // A combined total can have been ignored away since, so only one still in the results is matched
        for (List<Integer> combined : combinedRolls) {
            final int total = combined.stream().reduce(0, Integer::sum);
            for (DieRollResult result : resultsList) {
                if (result.getCombinedDice() == null && result.getNaturalValue() == total) {
                    result.setCombinedDice(combined);
                    break;
                }
            }
        }

        // Reroll Phase:
        for (Player p: player.getGame().getPlayersInTurnOrder(player)) {
            List<StaticAbility> canRerollDice = StaticAbilityRollDiceMod.getDiceRerollAbilities(player, p, resultsList);
            StringBuilder sb = new StringBuilder();
            if (!canRerollDice.isEmpty()) {
                String rollResults = StringUtils.join(getNaturalResults(resultsList), ", ");
                String resultMessage = toVisitAttractions ? "lblAttractionRollResult" : "lblPlayerRolledResult";
                sb.append(Localizer.getInstance().getMessage(resultMessage, player, rollResults));
                p.getController().notifyOfValue(sa, player, sb.toString());
            }
            String message = Localizer.getInstance().getMessage("lblChooseRerollCard");
            doModifications(message, resultsList, RollDiceReroll, player, p, modsUsed);
        }

        // Goblin Bookie: {R}, {T}: Reflip any coin or reroll any die. The coin half is in FlipCoinEffect.flipCoin and
        // finds the card by the same keyword; having to untap it is what limits it.
        String goblinBookieKeyword = "{R}, {T}: Reflip any coin or reroll any die. (Activate only any time it makes sense.)";
        CardCollection canRerollDiceBookie = player.getController().isAI() ? new CardCollection() : getRerollCards(player, goblinBookieKeyword);
        while (!canRerollDiceBookie.isEmpty()) {
            List<DieRollResult> diceToReroll = player.getController().chooseDiceToReroll(resultsList, 0, 1);
            if (diceToReroll.isEmpty()) {break;}

            String message = Localizer.getInstance().getMessage("lblChooseRerollCard");
            Card c = canRerollDiceBookie.size() == 1 ? canRerollDiceBookie.getFirst()
                    : player.getController().chooseSingleEntityForEffect(canRerollDiceBookie, sa, message, null);
            if (!player.getController().payCostDuringRoll(new Cost(c.getSVar("RollRerollCost"), false), c.getFirstSpellAbility())) {
                break;
            }
            rerollResults(diceToReroll);
            canRerollDiceBookie.remove(c);
        }

        // Modification Phase:
        for (Player p: player.getGame().getPlayersInTurnOrder(player)) {
            String message = Localizer.getInstance().getMessage("lblChooseRollIncrementCard");
            doModifications(message, resultsList, RollDiceIncrement, player, p, modsUsed);
        }

        // Socketed Sprocketer
        for (Player p: player.getGame().getPlayersInTurnOrder(player)) {
            String message = Localizer.getInstance().getMessage("lblChooseRollIncrementCard");
            doModifications(message, resultsList, RollDiceReplace, player, p, modsUsed);
        }

        boolean hasBeenModified = false;

        // Squirrel-Powered Scheme: the result goes up, the natural roll doesn't
        final int flatIncrease = rollResultIncrease(player);
        if (flatIncrease != 0) {
            for (DieRollResult result : resultsList) {
                result.setModifiedValue(result.getModifiedValue() + flatIncrease);
            }
            hasBeenModified = true;
        }

        // Snickering Squirrel: decided once the result is seen, and any number can go on one die
        for (DieRollResult result : resultsList) {
            final int increase = tapToIncrease(player, result.getModifiedValue(), sides);
            if (increase > 0) {
                result.setModifiedValue(result.getModifiedValue() + increase);
                hasBeenModified = true;
            }
        }

        // Vedalken Exchange
        CardCollection vedalkenSwaps = new CardCollection(dicePTExchanges);
        if (!vedalkenSwaps.isEmpty()) {
            DieRollResult rollToSwap;
            do {
                rollToSwap = player.getController().chooseRollToSwap(resultsList);
                if (rollToSwap == null) {break;}

                String message = Localizer.getInstance().getMessage("lblChooseCardToDiceSwap", rollToSwap.getModifiedValue());
                Card c = player.getController().chooseSingleEntityForEffect(vedalkenSwaps, sa, message, null);
                int cPower = c.getCurrentPower();
                int cToughness = c.getCurrentToughness();
                String labelPower = Localizer.getInstance().getMessage("lblPower");
                String labelToughness = Localizer.getInstance().getMessage("lblToughness");
                List<String> choices = Arrays.asList(labelPower, labelToughness);
                String powerOrToughness = player.getController().chooseRollSwapValue(choices, rollToSwap.getModifiedValue(), cPower, cToughness);
                if (powerOrToughness != null) {
                    int tempRollValue = rollToSwap.getModifiedValue();
                    if (powerOrToughness.equals(labelPower)) {
                        rollToSwap.setModifiedValue(cPower);
                        c.addNewPT(tempRollValue, cToughness, player.getGame().getNextTimestamp(), 0);
                    } else if (powerOrToughness.equals(labelToughness)) {
                        rollToSwap.setModifiedValue(cToughness);
                        c.addNewPT(cPower, tempRollValue, player.getGame().getNextTimestamp(), 0);
                    } else {
                        throw new IllegalStateException("Unexpected value: " + powerOrToughness);
                    }
                    vedalkenSwaps.remove(c);
                }
            } while (!vedalkenSwaps.isEmpty());
        }

        //Notify of results
        if (amount > 0) {
            StringBuilder sb = new StringBuilder();
            String rollResults = StringUtils.join(getFinalResults(resultsList), ", ");
            String resultMessage = toVisitAttractions ? "lblAttractionRollResult" : "lblPlayerRolledResult";
            sb.append(Localizer.getInstance().getMessage(resultMessage, player, rollResults));
            if (!ignored.isEmpty()) {
                sb.append("\r\n").append(Localizer.getInstance().getMessage("lblIgnoredRolls",
                        StringUtils.join(ignored, ", ")));
            }
            if (hasBeenModified || !modsUsed.isEmpty()) {
                sb.append("\r\n").append(Localizer.getInstance().getMessage("lblNaturalRolls",
                        StringUtils.join(getNaturalResults(resultsList), ", ")));
            }
            for (DieRollResult result : resultsList) {
                if (result.getCombinedDice() != null) {
                    sb.append("\r\n").append("Rolled ").append(result.getCombinedDice().size()).append(" dice for one: ")
                            .append(StringUtils.join(result.getCombinedDice(), " + ")).append(" = ").append(result.getNaturalValue());
                }
            }
            player.getGame().getAction().notifyOfValue(sa, player, sb.toString(), null);
            player.addDieRollThisTurn(getPhysicalResults(resultsList));
        }

        List<Integer> rolls = Lists.newArrayList();
        int oddResults = 0;
        int evenResults = 0;
        int differentResults = 0;
        int countMaxRolls = 0;
        for (DieRollResult i : resultsList) {
            int naturalRoll = i.getNaturalValue();
            final int modifiedRoll = i.getModifiedValue() + modifier;

            i.setModifiedValue(modifiedRoll);

            if (!rolls.contains(modifiedRoll)) {
                differentResults++;
            }
            rolls.add(modifiedRoll);
            if (modifiedRoll % 2 == 0) {
                evenResults++;
            } else {
                oddResults++;
            }
            if (naturalRoll == sides) {
                countMaxRolls++;
            }
        }
        if (sa != null) {
            if (sa.hasParam("EvenOddResults")) {
                sa.setSVar("EvenResults", Integer.toString(evenResults));
                sa.setSVar("OddResults", Integer.toString(oddResults));
            }
            if (sa.hasParam("DifferentResults")) {
                sa.setSVar("DifferentResults", Integer.toString(differentResults));
            }
            if (sa.hasParam("MaxRollsResults")) {
                sa.setSVar("MaxRolls", Integer.toString(countMaxRolls));
            }
        }

        SpellAbility sourceSA = sa != null ? sa.getRootAbility() : null;
        // The Big Idea rulings: "whenever you roll a die" triggers for each of the dice rolled for one, and sees
        // each die's own result rather than the total
        int extraDice = 0;
        for (DieRollResult roll : resultsList) {
            if (roll.getCombinedDice() != null) {
                extraDice += roll.getCombinedDice().size() - 1;
            }
        }
        int rollNum = 1;
        for (DieRollResult roll : resultsList) {
            final Player p = roll.getPlayer();
            final List<Integer> dice = roll.getCombinedDice();
            for (int d = 0; d < (dice == null ? 1 : dice.size()); d++) {
                final Map<AbilityKey, Object> runParams = AbilityKey.mapFromPlayer(p);
                runParams.put(AbilityKey.Sides, sides);
                runParams.put(AbilityKey.Result, dice == null ? roll.getModifiedValue() : dice.get(d));
                runParams.put(AbilityKey.NaturalResult, dice == null ? roll.getNaturalValue() : dice.get(d));
                runParams.put(AbilityKey.RolledToVisitAttractions, toVisitAttractions);
                runParams.put(AbilityKey.Number, p.getNumRollsThisTurn() - amount - extraDice + rollNum);
                runParams.put(AbilityKey.SourceSA, sourceSA);
                p.getGame().getTriggerHandler().runTrigger(TriggerType.RolledDie, runParams, false);
                rollNum++;
            }
        }
        for (Player p: player.getGame().getPlayersInTurnOrder(player)) {
            List<Integer> finalResultsForPlayer = getFinalResults(resultsList, p);
            if (finalResultsForPlayer.isEmpty()) continue;
            final Map<AbilityKey, Object> runParams = AbilityKey.mapFromPlayer(p);
            runParams.put(AbilityKey.Sides, sides);
            runParams.put(AbilityKey.Result, finalResultsForPlayer);
            runParams.put(AbilityKey.RolledToVisitAttractions, toVisitAttractions);
            runParams.put(AbilityKey.SourceSA, sourceSA);
            p.getGame().getTriggerHandler().runTrigger(TriggerType.RolledDieOnce, runParams, false);
        }
        List<Integer> finalResults;
        if (rollsResult != null) {
            rollsResult.addAll(getFinalResults(resultsList));
            finalResults = rollsResult;
        } else {
            finalResults = getFinalResults(resultsList);
        }
        return finalResults.stream().reduce(0, Integer::sum);
    }

    /** The player's permanents with this reroll keyword (Goblin Bookie, for dice here and coins in FlipCoinEffect). */
    public static CardCollection getRerollCards(Player player, String keyword) {
        return CardLists.getKeyword(player.getCardsIn(ZoneType.Battlefield), keyword).filter(card -> {
            String activationLimit = card.getSVar("RollModificationsLimit");
            String[] parts = card.getSVar("ModsThisTurn").split("\\$");
            int activationsThisTurn = Integer.parseInt(parts[1]);
            return (activationLimit.equals("None") || activationsThisTurn < Integer.parseInt(activationLimit));
        });
    }

    /**
     * Performs the dice rolling action with support for replacements, ignoring rolls, and tracking results.
     *
     * @param amount          number of dice to roll
     * @param sides           number of sides on each die
     * @param ignore          number of lowest rolls to automatically ignore
     * @param ignored         list to store ignored roll results
     * @param ignoreChosenMap mapping of players to number of rolls they can choose to ignore
     * @param player          the player performing the roll
     * @return list of final roll results after applying ignores and replacements, sorted in ascending order
     */
    @SuppressWarnings("unchecked")
    private static List<Integer> rollAction(int amount, int sides, int ignore, List<Integer> ignored, Map<Player, Integer> ignoreChosenMap, Set<Card> dicePTExchanges, List<List<Integer>> combinedRolls, Player player) {
        final Map<AbilityKey, Object> repParams = AbilityKey.mapFromAffected(player);
        int combined = 0;
        repParams.put(AbilityKey.Sides, sides);
        repParams.put(AbilityKey.CombinedDice, combined);
        repParams.put(AbilityKey.Number, amount);
        repParams.put(AbilityKey.Ignore, ignore);
        repParams.put(AbilityKey.DicePTExchanges, dicePTExchanges);
        repParams.put(AbilityKey.IgnoreChosen, ignoreChosenMap);
        switch (player.getGame().getReplacementHandler().run(ReplacementType.RollDice, repParams)) {
            case NotReplaced:
                break;
            case Updated: {
                amount = (int) repParams.get(AbilityKey.Number);
                ignore = (int) repParams.get(AbilityKey.Ignore);
                //noinspection unchecked
                ignoreChosenMap = (Map<Player, Integer>) repParams.get(AbilityKey.IgnoreChosen);
                combined = (int) repParams.get(AbilityKey.CombinedDice);
                break;
            }
            default:
                break;
        }

        List<Integer> naturalRolls = new ArrayList<>();
        List<Integer> rolled = new ArrayList<>();

        for (int i = 0; i < amount; i++) {
            if (i == 0 && combined > 0) {
                // The Big Idea: one die is replaced by more dice, and their total is that die's result. A second
                // such replacement applies to the dice the first one rolled (614.5), so they all add up to one.
                final List<Integer> dice = new ArrayList<>();
                for (int d = 0; d <= combined; d++) {
                    dice.add(rollPhysicalDie(player, sides, rolled));
                }
                combinedRolls.add(dice);
                naturalRolls.add(dice.stream().reduce(0, Integer::sum));
            } else {
                naturalRolls.add(rollPhysicalDie(player, sides, rolled));
            }
        }
        player.getGame().fireEvent(new GameEventRollDice(sides, rolled));

        naturalRolls.sort(null);

        // Ignore lowest rolls
        if (ignore > 0) {
            for (int i = ignore - 1; i >= 0; --i) {
                ignored.add(naturalRolls.get(i));
                naturalRolls.remove(i);
            }
        }
        // Player chooses to ignore rolls
        for (Player chooser : ignoreChosenMap.keySet()) {
            for (int ig = 0; ig < ignoreChosenMap.get(chooser); ig++) {
                Integer ign = chooser.getController().chooseRollToIgnore(naturalRolls);
                ignored.add(ign);
                naturalRolls.remove(ign);
            }
        }

        return naturalRolls;
    }

    // rolled collects the face each die finally lands on, for the dice animation — after any Wall of Fortune
    // rerolls, but before an installed result replaces it, since that number never came up on a die.
    private static int rollPhysicalDie(final Player player, final int sides, final List<Integer> rolled) {
        int roll = rollCountedDie(player, sides);
        player.roll();
        while (true) {
            final String what = roll + " on a " + sides + "-sided die";
            Player reroller = null;
            if (tapWallToReroll(player, roll, sides, what)) {
                reroller = player;
            } else {
                reroller = payToRerollAnyDie(player, roll, sides, what);
            }
            if (reroller == null) {
                break;
            }
            roll = rollCountedDie(reroller, sides);
            reroller.roll();
            if (!reroller.equals(player)) {
                // Pippa's ruling: the reroll still counts for what the roller rolled for, but the reroller's
                // "whenever you roll a die" abilities trigger
                final Map<AbilityKey, Object> runParams = AbilityKey.mapFromPlayer(reroller);
                runParams.put(AbilityKey.Sides, sides);
                runParams.put(AbilityKey.Result, roll);
                runParams.put(AbilityKey.NaturalResult, roll);
                runParams.put(AbilityKey.RolledToVisitAttractions, false);
                runParams.put(AbilityKey.Number, reroller.getNumRollsThisTurn());
                reroller.getGame().getTriggerHandler().runTrigger(TriggerType.RolledDie, runParams, false);
            }
        }
        rolled.add(roll);
        return useInstalledResult(player, roll);
    }

    /** Krark's Other Thumb: how many of its "roll two, ignore one" replacements apply to this player's dice. */
    public static int rollTwoKeepOneCount(final Player roller) {
        int count = 0;
        for (final Card ca : roller.getGame().getCardsIn(ZoneType.STATIC_ABILITIES_SOURCE_ZONES)) {
            for (final StaticAbility stAb : ca.getStaticAbilities()) {
                if (stAb.checkConditions(StaticAbilityMode.RollTwoKeepOne) && stAb.matchesValidParam("ValidPlayer", roller)) {
                    count++;
                }
            }
        }
        return count;
    }

    /**
     * One die's worth of rolling - the die that counts. Krark's Other Thumb: "If you would roll a die, instead roll two
     * of those dice and ignore one of those results" - for each die, rerolls included, and the roller picks (rulings).
     * The ignored roll never happened as far as anything else is concerned, so only the kept one is counted by the
     * caller. A second Thumb applies to each of the two dice the first one rolls, and so on.
     */
    private static int rollCountedDie(final Player player, final int sides) {
        return rollCountedDie(player, sides, rollTwoKeepOneCount(player));
    }
    private static int rollCountedDie(final Player player, final int sides, final int thumbs) {
        if (thumbs <= 0) {
            // Judge Tower: the die rolled is the one on the table
            final Integer tableDie = player.getGame().getJudge() == null || player.getGame().getJudge().getTableLink() == null ? null
                    : player.getGame().getJudge().getTableLink().nextDie(sides);
            final int roll = tableDie != null ? tableDie : MyRandom.getRandom().nextInt(sides) + 1;
            player.getGame().fireEvent(new GameEventRollDie(sides, roll));
            return roll;
        }
        final int first = rollCountedDie(player, sides, thumbs - 1);
        final int second = rollCountedDie(player, sides, thumbs - 1);
        final Integer ignored = player.getController().chooseRollToIgnore(Lists.newArrayList(first, second));
        final int kept = ignored != null && ignored == first ? second : first;
        player.getGame().getGameLog().add(GameLogEntryType.INFORMATION, player + " rolled " + first + " and " + second
                + " and ignored the " + (kept == second ? first : second) + ".");
        return kept;
    }

    /**
     * Wall of Fortune: "You may tap an untapped Wall you control to have any player reroll a die that player rolled."
     * Decided after seeing the result, by anyone with the permission, and again with another Wall after the reroll
     * (Unstable rulings) - the caller rerolls and asks again while this returns true. It's not an activated
     * ability, so a Wall that just came under your control can be tapped. value is -1 for the planar die.
     */
    public static boolean tapWallToReroll(final Player roller, final int value, final int sides, final String rolled) {
        final Game game = roller.getGame();
        for (final Player p : game.getPlayersInTurnOrder(game.getPhaseHandler().getPlayerTurn())) {
            Card permission = null;
            for (final Card c : p.getCardsIn(ZoneType.Battlefield)) {
                if (c.getStaticAbilities().stream().anyMatch(st -> st.checkConditions(StaticAbilityMode.RerollWithWall))) {
                    permission = c;
                    break;
                }
            }
            if (permission == null) {
                continue;
            }
            final CardCollection walls = CardLists.filter(p.getCardsIn(ZoneType.Battlefield),
                    c -> c.getType().hasCreatureType("Wall") && c.isUntapped());
            if (walls.isEmpty()) {
                continue;
            }
            final String who = p.equals(roller) ? "You" : roller.getName();
            if (!p.getController().confirmStaticApplication(permission, null,
                    who + " rolled " + rolled + ". Tap an untapped Wall to have " + (p.equals(roller) ? "you" : "them")
                            + " reroll it?",
                    "WallReroll:" + (p.equals(roller) ? "own" : "opp") + ":" + value + ":" + sides)) {
                continue;
            }
            final Card wall = walls.size() == 1 || p.getController().isAI() ? walls.getFirst()
                    : p.getController().chooseSingleEntityForEffect(walls, null, "Choose a Wall to tap", null);
            if (wall == null) {
                continue;
            }
            wall.tap(null, p);
            game.getGameLog().add(GameLogEntryType.INFORMATION, p + " taps " + wall.getName() + " to have " + roller
                    + " reroll a " + rolled + ".");
            return true;
        }
        return false;
    }

    /**
     * Pippa, Duchess of Dice: "{2}{U}, {T}: Reroll any die. (Activate only any time it makes sense.)" Offered after any
     * player's die roll (ruling: anyone's roll) to each player in turn order with a permanent whose static
     * RerollAnyDie carries the cost, paid right then the way Goblin Bookie's is. Returns who rerolls, or null.
     */
    public static Player payToRerollAnyDie(final Player roller, final int value, final int sides, final String rolled) {
        final Game game = roller.getGame();
        for (final Player p : game.getPlayersInTurnOrder(game.getPhaseHandler().getPlayerTurn())) {
            for (final Card c : p.getCardsIn(ZoneType.Battlefield)) {
                for (final StaticAbility st : c.getStaticAbilities()) {
                    if (!st.checkConditions(StaticAbilityMode.RerollAnyDie)) {
                        continue;
                    }
                    final Cost cost = new Cost(st.getParam("Cost"), true);
                    final SpellAbility payFor = new SpellAbility.EmptySa(c, p);
                    if (!cost.canPay(payFor, p, false)) {
                        continue;
                    }
                    final String who = p.equals(roller) ? "You" : roller.getName();
                    if (!p.getController().confirmStaticApplication(c, null, who + " rolled " + rolled + ". Pay "
                            + cost.toSimpleString() + " (" + c.getName() + ") to reroll it?",
                            "WallReroll:" + (p.equals(roller) ? "own" : "opp") + ":" + value + ":" + sides)) {
                        continue;
                    }
                    if (p.getController().payRerollCost(cost, payFor)) {
                        game.getGameLog().add(GameLogEntryType.INFORMATION, p + " uses " + c.getName() + " to reroll "
                                + (p.equals(roller) ? "their" : roller + "'s") + " " + rolled + ".");
                        return p;
                    }
                }
            }
        }
        return null;
    }

    /** Squirrel-Powered Scheme: "Increase the result of each die you roll by 2." Every such static adds its own. */
    public static int rollResultIncrease(final Player roller) {
        int total = 0;
        for (final Card ca : roller.getGame().getCardsIn(ZoneType.STATIC_ABILITIES_SOURCE_ZONES)) {
            for (final StaticAbility stAb : ca.getStaticAbilities()) {
                if (stAb.checkConditions(StaticAbilityMode.IncreaseRollResult) && stAb.matchesValidParam("ValidPlayer", roller)) {
                    total += AbilityUtils.calculateAmount(ca, stAb.getParamOrDefault("Amount", "1"), stAb);
                }
            }
        }
        return total;
    }

    /**
     * Snickering Squirrel: "You may tap this creature to increase the result of a die any player rolled by 1." Each
     * untapped creature with the permission is offered to its controller in turn order, again after every increase,
     * so several can go on one die and a 6 can become a 7 (Unstable rulings). It isn't an activated ability, so one
     * that just came under your control can be tapped. Returns how much the result went up.
     */
    public static int tapToIncrease(final Player roller, final int value, final int sides) {
        final Game game = roller.getGame();
        int increase = 0;
        for (final Player p : game.getPlayersInTurnOrder(game.getPhaseHandler().getPlayerTurn())) {
            while (true) {
                Card squirrel = null;
                for (final Card c : p.getCardsIn(ZoneType.Battlefield)) {
                    if (c.isUntapped() && c.getStaticAbilities().stream()
                            .anyMatch(st -> st.checkConditions(StaticAbilityMode.TapToIncreaseRoll))) {
                        squirrel = c;
                        break;
                    }
                }
                if (squirrel == null) {
                    break;
                }
                final int now = value + increase;
                final String who = p.equals(roller) ? "You" : roller.getName();
                if (!p.getController().confirmStaticApplication(squirrel, null,
                        who + " rolled " + now + " on a " + sides + "-sided die. Tap " + squirrel.getName()
                                + " to make it " + (now + 1) + "?",
                        "TapToIncrease:" + (p.equals(roller) ? "own" : "opp") + ":" + now + ":" + sides)) {
                    break;
                }
                squirrel.tap(null, p);
                increase++;
                game.getGameLog().add(GameLogEntryType.INFORMATION, p + " taps " + squirrel.getName() + " to make "
                        + roller + "'s " + now + " a " + (now + 1) + ".");
            }
        }
        return increase;
    }

    /**
     * Socketed Sprocketer: "You may uninstall a result from this creature to use it for a die you rolled." The roll
     * is seen first (Unstable ruling), then each installed result on a permanent you control may take its place.
     */
    private static int useInstalledResult(final Player player, final int roll) {
        for (final Card c : player.getCardsIn(ZoneType.Battlefield)) {
            if (c.getInstalledResults().isEmpty() || c.getStaticAbilities().stream()
                    .noneMatch(st -> st.checkConditions(StaticAbilityMode.UseInstalledResult))) {
                continue;
            }
            for (final Integer installed : Lists.newArrayList(c.getInstalledResults())) {
                if (player.getController().confirmStaticApplication(c, null,
                        "You rolled a " + roll + ". Uninstall the " + installed + " from " + c.getName() + " to use it instead?",
                        "InstalledResult:" + installed + ":" + roll)) {
                    c.uninstallResult(installed);
                    player.getGame().getGameLog().add(GameLogEntryType.INFORMATION, player + " uses the " + installed
                            + " installed on " + c.getName() + " instead of a rolled " + roll + ".");
                    return installed;
                }
            }
        }
        return roll;
    }

    private static void resolveSub(SpellAbility sa, int num) {
        Map<String, SpellAbility> diceAbilities = sa.getAdditionalAbilities();
        SpellAbility resultAbility = null;
        for (Map.Entry<String, SpellAbility> e : diceAbilities.entrySet()) {
            String diceKey = e.getKey();
            if (diceKey.contains("-")) {
                String[] ranges = diceKey.split("-");
                if (Integer.parseInt(ranges[0]) <= num && Integer.parseInt(ranges[1]) >= num) {
                    resultAbility = e.getValue();
                    break;
                }
            } else if (diceKey.endsWith("+") && StringUtils.isNumeric(diceKey.substring(0, diceKey.length() - 1))) {
                // "N+" for "on an N or higher": roll modifiers (Snickering Squirrel, The Big Idea's combined dice,
                // d20 bonuses) can go past the die's printed maximum, which a closed range would drop
                if (num >= Integer.parseInt(diceKey.substring(0, diceKey.length() - 1))) {
                    resultAbility = e.getValue();
                    break;
                }
            } else if (StringUtils.isNumeric(diceKey) && Integer.parseInt(diceKey) == num) {
                resultAbility = e.getValue();
                break;
            }
        }
        // NotifyMessage on these branches is handled centrally now (AbilityUtils.resolveApiAbility),
        // so it works for any ability rather than only a roll result
        if (resultAbility != null) {
            AbilityUtils.resolve(resultAbility);
        } else if (sa.hasAdditionalAbility("Else")) {
            AbilityUtils.resolve(sa.getAdditionalAbility("Else"));
        }
    }

    public static void doModifications(String message, List<DieRollResult> resultsList, StaticAbilityMode mode, Player affected, Player controller, List<StaticAbility> modsUed) {
        doModifications(message, resultsList, mode, affected, controller, modsUed,
                RollDiceEffect::rerollResults);
    }

    /** Roll these dice again, each by the player whose die it is and like any other die (Krark's Other Thumb and so on). */
    private static void rerollResults(final List<DieRollResult> rerolls) {
        final List<Integer> rolled = new ArrayList<>();
        for (DieRollResult r : rerolls) {
            final int roll = rollPhysicalDie(r.getPlayer(), r.getSides(), rolled);
            r.setNaturalValue(roll);
            r.setModifiedValue(roll);
            r.setCombinedDice(null);
        }
        if (!rerolls.isEmpty()) {
            rerolls.get(0).getPlayer().getGame().fireEvent(new GameEventRollDice(rerolls.get(0).getSides(), rolled));
        }
    }

    public static void doModifications(String message, List<DieRollResult> resultsList, StaticAbilityMode mode, Player affected, Player controller, List<StaticAbility> modsUed, Consumer<List<DieRollResult>> rerollFunction) {
        List<StaticAbility> modifications = StaticAbilityRollDiceMod.getDiceModAbilities(mode, affected, controller,  resultsList, modsUed, false);
        boolean mandatory = false;
        do {
            while (!modifications.isEmpty()) {
                StaticAbility st;
                if (mandatory) {
                    st = modifications.get(0);
                } else {
                    st = controller.getController().chooseAbilityToModifyWith(modifications, message);
                    if (st == null) break;
                }
                Card c = st.getHostCard();
                List<DieRollResult> filteredResults = StaticAbilityRollDiceMod.affectedRolls(st, resultsList);
                List<DieRollResult> chosenDice;
                if (st.hasParam("AsManyAsPossible")) {
                    chosenDice = filteredResults;
                } else {
                    int max = 1;
                    if (st.hasParam("OneOrMore")) {
                        max = filteredResults.size();
                    }
                    int min = 0;
                    if (st.hasParam("Mandatory")) {
                        min = 1;
                    }
                    chosenDice = controller.getController().chooseDiceToReroll(filteredResults, min, max);
                    if (chosenDice.isEmpty()) {
                        break;
                    }
                }
                boolean paid = true;
                if (st.hasParam("Cost")) {
                    final SpellAbility fakeSA = new SpellAbility.EmptySa(c, c.getController());
                    fakeSA.setCardState(c.getCurrentState());
                    Cost cost = new Cost(st.getParam("Cost"), false);
                    paid = controller.getController().payCostDuringRoll(cost, fakeSA);
                }
                if (paid) {
                    modsUed.add(st);
                    if (st.hasParam("NewRoller")) {
                        Player newRoller = AbilityUtils.getDefinedPlayers(c, st.getParam("NewRoller"), st).getFirst();
                        for (DieRollResult r : chosenDice) {
                            r.setPlayer(newRoller);
                        }
                    }
                    if (st.hasParam("ModsLimit")) {
                        st.incMayPlayTurn();
                    }
                    if (RollDiceReroll.equals(mode)) {
                        rerollFunction.accept(chosenDice);
                    }
                    if (RollDiceIncrement.equals(mode)) {
                        for (DieRollResult rollToModify : chosenDice) {
                            boolean isPositive = true;
                            int byAmount = AbilityUtils.calculateAmount(c, st.getParamOrDefault("ByAmount", "1"), st);
                            if (!st.hasParam("CantDecrement")) {
                                message = Localizer.getInstance().getMessage("lblChooseRollIncrement", rollToModify, byAmount);
                                isPositive = rollToModify.getPlayer().getController().chooseBinary(null, message, PlayerController.BinaryChoiceType.IncreaseOrDecrease);
                            }
                            int increment = isPositive ? byAmount : -byAmount;
                            rollToModify.setModifiedValue(rollToModify.getModifiedValue() + increment);
                        }
                    }
                    if (RollDiceReplace.equals(mode)) {
                        for (DieRollResult rollToModify : chosenDice) {
                            if (st.hasParam("NewResult")) {
                                int replaceWith = AbilityUtils.calculateAmount(c, st.getParamOrDefault("NewResult", "1"), st);
                                rollToModify.setModifiedValue(replaceWith);
                            }
                        }
                    }
                }
                modifications = StaticAbilityRollDiceMod.getDiceModAbilities(mode, affected, controller, resultsList, modsUed, mandatory);
            }
            mandatory = true;
            modifications = StaticAbilityRollDiceMod.getDiceModAbilities(mode, affected, controller, resultsList, modsUed, mandatory);
        } while (!modifications.isEmpty());
    }

    /** Ol' Buzzbark: each counted die comes to rest somewhere, and DieLandedSubAbility runs for it once it has. */
    private static void landDice(final SpellAbility sa, final Player player, final Card aim, final List<Integer> rolls) {
        final Card host = sa.getHostCard();
        final Game game = player.getGame();
        final int height = AbilityUtils.calculateAmount(host, sa.getParam("OntoBattlefield"), sa);
        final List<CardCollection> landings = DiceLanding.land(aim, rolls.size(), height);
        final SpellAbility each = sa.getAdditionalAbility("DieLandedSubAbility");
        for (int i = 0; i < rolls.size(); i++) {
            final CardCollection touched = landings.get(i);
            // the throw animation, drawn as this die landing on what it touches (where DiceLanding put it)
            final List<forge.game.card.CardView> touchedViews = new java.util.concurrent.CopyOnWriteArrayList<>();
            for (final Card t : touched) {
                touchedViews.add(t.getView());
            }
            final forge.game.card.CardView aimView = aim != null ? aim.getView() : host.getView();
            final forge.game.event.TossStyle die = forge.game.event.TossStyle.die(rolls.get(i));
            game.fireEvent(new forge.game.event.GameEventFlipOntoBattlefield(host.getView(), aimView, touchedViews, 2, false, die));
            game.fireEvent(new forge.game.event.GameEventFlipOntoBattlefield(host.getView(), aimView, touchedViews, 2, true, die));
            final String where = touched.isEmpty() ? "comes to rest touching no creature"
                    : "comes to rest touching " + Lang.joinHomogenous(touched);
            final String message = "Die " + (i + 1) + " (" + rolls.get(i) + ") " + where + ".";
            game.getGameLog().add(GameLogEntryType.STACK_RESOLVE, player + "'s die " + (i + 1) + " (" + rolls.get(i) + ") " + where + ".");
            game.getAction().notifyOfValue(sa, host, message, null);
            if (each == null || touched.isEmpty()) {
                continue;
            }
            sa.setSVar("DieResult", Integer.toString(rolls.get(i)));
            host.addRemembered(touched);
            AbilityUtils.resolve(each);
            host.removeRemembered(touched);
        }
    }

    private int rollDice(SpellAbility sa, Player player, int amount, int sides) {
        final Card host = sa.getHostCard();
        final int modifier = AbilityUtils.calculateAmount(host, sa.getParamOrDefault("Modifier", "0"), sa);
        final int ignore = AbilityUtils.calculateAmount(host, sa.getParamOrDefault("IgnoreLower", "0"), sa);

        // Ol' Buzzbark: the dice are aimed before they leave the hand
        Card aim = null;
        if (sa.hasParam("OntoBattlefield") && amount > 0) {
            final CardCollection creatures = CardLists.filter(player.getGame().getCardsIn(ZoneType.Battlefield), Card::isCreature);
            if (!creatures.isEmpty()) {
                aim = player.getController().chooseSingleEntityForEffect(creatures, sa,
                        Localizer.getInstance().getMessage("lblAimTheDice"), null);
            }
        }

        List<Integer> rolls = new ArrayList<>();
        int total = rollDiceForPlayer(sa, player, amount, sides, ignore, modifier, rolls, sa.hasParam("ToVisitYourAttractions"));

        if (sa.hasParam("OntoBattlefield")) {
            landDice(sa, player, aim, rolls);
        }

        if (sa.hasParam("UseDifferenceBetweenRolls")) {
            total = Collections.max(rolls) - Collections.min(rolls);
        }

        if (sa.hasParam("StoreResults")) {
            host.addStoredRolls(rolls);
        }
        if (sa.hasParam("ResultSVar")) {
            sa.setSVar(sa.getParam("ResultSVar"), Integer.toString(total));
        }
        if (sa.hasParam("ChosenSVar")) {
            int chosen = player.getController().chooseNumber(sa, Localizer.getInstance().getMessage("lblChooseAResult"), rolls, player);
            String message = Localizer.getInstance().getMessage("lblPlayerChooseValue", player, chosen);
            player.getGame().getAction().notifyOfValue(sa, player, message, player);
            sa.setSVar(sa.getParam("ChosenSVar"), Integer.toString(chosen));
            // Souvenir T-Shirt: the results it keeps are its own, for its static ability to read
            if (sa.hasParam("ChosenOnHost")) {
                sa.getHostCard().setSVar(sa.getParam("ChosenSVar"), "Number$" + chosen);
            }
            if (sa.hasParam("SecondChosenSVar")) {
                // Souvenir T-Shirt: a second result, from the ones left
                final List<Integer> left = Lists.newArrayList(rolls);
                left.remove(Integer.valueOf(chosen));
                if (!left.isEmpty()) {
                    final int second = player.getController().chooseNumber(sa, Localizer.getInstance().getMessage("lblChooseAResult"), left, player);
                    player.getGame().getAction().notifyOfValue(sa, player,
                            Localizer.getInstance().getMessage("lblPlayerChooseValue", player, second), player);
                    sa.setSVar(sa.getParam("SecondChosenSVar"), Integer.toString(second));
                    if (sa.hasParam("ChosenOnHost")) {
                        sa.getHostCard().setSVar(sa.getParam("SecondChosenSVar"), "Number$" + second);
                    }
                }
            }
            if (sa.hasParam("OtherSVar")) {
                int other = rolls.get(0);
                for (int i = 1; i < rolls.size(); ++i) {
                    if (rolls.get(i) != chosen) {
                        other = rolls.get(i);
                        break;
                    }
                }
                sa.setSVar(sa.getParam("OtherSVar"), Integer.toString(other));
            }
        }

        if (sa.hasParam("SubsForEach")) {
            for (Integer roll : rolls) {
                resolveSub(sa, roll);
            }
        } else {
            resolveSub(sa, total);
        }

        if (sa.hasParam("NoteDoubles")) {
            Set<Integer> unique = new HashSet<>();
            boolean doubles = false;
            for (Integer roll : rolls) {
                if (!unique.add(roll)) {
                    doubles = true;
                }
            }
            // Set explicitly every roll (not just on a hit) so a later non-doubles roll this turn
            // doesn't keep reading a stale "1" left over from an earlier doubles roll.
            sa.setSVar("Doubles", doubles ? "1" : "0");
        }

        // Free-Range Chicken: "If the total... is equal to any other total you have rolled this
        // turn for this ability, sacrifice it." Remembers every total rolled this turn on the host
        // card (cleared each turn by a TurnBegin trigger on the card script) and flags whether the
        // CURRENT total is a repeat of an earlier one - checked before adding the current total, so
        // a total never counts as a repeat of itself. Set explicitly every roll, same reason as
        // NoteDoubles above.
        if (sa.hasParam("NoteRepeatTotal")) {
            sa.setSVar("RepeatedTotal", Iterables.contains(host.getRemembered(), total) ? "1" : "0");
            host.addRemembered(total);
        }

        return total;
    }

    /* (non-Javadoc)
     * @see forge.card.ability.SpellAbilityEffect#resolve(forge.card.spellability.SpellAbility)
     */
    @Override
    public void resolve(SpellAbility sa) {
        final Card host = sa.getHostCard();

        int amount = finiteAmount(sa, AbilityUtils.calculateAmount(host, sa.getParamOrDefault("Amount", "1"), sa), "dice");
        int sides = AbilityUtils.calculateAmount(host, sa.getParamOrDefault("Sides", "6"), sa);
        boolean rememberHighest = sa.hasParam("RememberHighestPlayer");
        boolean rememberLowest = sa.hasParam("RememberLowestPlayer");

        final PlayerCollection playersToRoll = getTargetPlayers(sa);
        List<Integer> results = new ArrayList<>(playersToRoll.size());

        for (Player player : playersToRoll) {
            if (sa.hasParam("RerollResults")) {
                rerollDice(sa, host, player, sides);
            } else {
                int result = rollDice(sa, player, amount, sides);
                results.add(result);
                if (sa.hasParam("ToVisitYourAttractions")) {
                    player.visitAttractions(result);
                }
            }
        }
        if (rememberHighest) {
            int highest = 0;
            for (Integer result : results) {
                if (highest < result) {
                    highest = result;
                }
            }
            for (int i = 0; i < results.size(); ++i) {
                if (highest == results.get(i)) {
                    host.addRemembered(playersToRoll.get(i));
                }
            }
        }
        if (rememberLowest) {
            // Ricochet: "each player rolls a die... the player with the lowest result... Reroll to
            // break ties, if necessary." Only the players still tied for lowest reroll each pass,
            // not the whole field, until a single lowest player remains.
            PlayerCollection remainingPlayers = playersToRoll;
            List<Integer> remainingResults = results;
            while (true) {
                int lowest = Integer.MAX_VALUE;
                for (Integer result : remainingResults) {
                    if (result < lowest) {
                        lowest = result;
                    }
                }
                PlayerCollection tiedForLowest = new PlayerCollection();
                for (int i = 0; i < remainingPlayers.size(); ++i) {
                    if (remainingResults.get(i) == lowest) {
                        tiedForLowest.add(remainingPlayers.get(i));
                    }
                }
                if (tiedForLowest.size() <= 1) {
                    if (!tiedForLowest.isEmpty()) {
                        host.addRemembered(tiedForLowest.getFirst());
                    }
                    break;
                }
                remainingPlayers = tiedForLowest;
                remainingResults = new ArrayList<>(remainingPlayers.size());
                for (Player player : remainingPlayers) {
                    remainingResults.add(rollDice(sa, player, amount, sides));
                }
            }
        }
    }

    private void rerollDice(SpellAbility sa, Card host, Player roller, int sides) {
        List<DieRollResult> storedResults = getResultsList(host.getStoredRolls(), sides, roller);
        List<DieRollResult> toReroll = roller.getController().chooseDiceToReroll(storedResults, 0, storedResults.size());
        if (toReroll.isEmpty()) {
            return;
        }

        List<Integer> rerolls = new ArrayList<>();
        rollDiceForPlayer(sa, roller, toReroll.size(), sides, 0, 0, rerolls, false);

        storedResults.removeAll(toReroll);
        for (DieRollResult r: storedResults) {
            rerolls.add(r.getModifiedValue());
        }
        host.replaceStoredRoll(rerolls);
    }
}
