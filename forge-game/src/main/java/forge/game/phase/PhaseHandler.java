/*
 * Forge: Play Magic: the Gathering.
 * Copyright (C) 2011  Forge Team
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */
package forge.game.phase;

import com.google.common.collect.ArrayListMultimap;
import com.google.common.collect.Iterables;
import com.google.common.collect.Lists;
import com.google.common.collect.Maps;
import com.google.common.collect.Multimap;
import com.google.common.collect.MultimapBuilder;

import forge.game.*;
import forge.game.ability.AbilityKey;
import forge.game.ability.effects.AddTurnEffect;
import forge.game.ability.effects.SkipPhaseEffect;
import forge.game.card.*;
import forge.game.combat.Combat;
import forge.game.combat.CombatUtil;
import forge.game.cost.CostEnlist;
import forge.game.cost.CostExert;
import forge.game.event.*;
import forge.game.keyword.Keyword;
import forge.game.judgetower.JudgeInfraction;
import forge.game.player.Player;
import forge.game.player.PlayerCollection;
import forge.game.player.PlayerView;
import forge.game.replacement.ReplacementResult;
import forge.game.replacement.ReplacementType;

import forge.game.spellability.SpellAbility;
import forge.game.staticability.StaticAbility;
import forge.game.staticability.StaticAbilityAttackDuringOpponentsTurn;
import forge.game.staticability.StaticAbilityAttacksItsController;
import forge.game.staticability.StaticAbilityNoCleanupDamage;
import forge.game.staticability.StaticAbilityMode;
import forge.game.staticability.StaticAbilityStayingPower;
import forge.game.trigger.Trigger;
import forge.game.trigger.TriggerType;
import forge.game.zone.Zone;
import forge.game.zone.ZoneType;
import forge.util.IHasForgeLog;
import forge.util.TextUtil;
import forge.util.collect.FCollection;

import org.apache.commons.lang3.time.StopWatch;

import java.util.*;


/**
 * <p>
 * Phase class.
 * </p>
 *
 * @author Forge
 * @version $Id: PhaseHandler.java 13001 2012-01-08 12:25:25Z Sloth $
 */
public class PhaseHandler implements IHasForgeLog {

    // used for debugging phase timing
    private final StopWatch sw = new StopWatch();

    // Start turn at 0, since we start even before first untap
    private PhaseType phase = null;
    private int turn = 0;

    private final Stack<ExtraTurn> extraTurns = new Stack<>();
    private final Map<PhaseType, Stack<ExtraPhase>> extraPhases = Maps.newEnumMap(PhaseType.class);

    private int nUpkeepsThisTurn = 0;
    private int nUpkeepsThisGame = 0;
    private int nCombatsThisTurn = 0;
    private int nMainsThisTurn = 0;
    private int nEndOfTurnsThisTurn = 0;
    private int planarDiceSpecialActionThisTurn = 0;

    private Player playerTurn = null;
    private Player playerPreviousTurn = null;

    // Unstable's Clocknapper: a phase stolen from a player's next turn happens as though it were the
    // thief's turn, so the thief is the active player for just that phase and the victim gets it back after
    public static final List<String> STEALABLE_PHASE_NAMES = List.of("Beginning", "Main1", "Combat", "Main2", "Ending");
    private static final List<List<PhaseType>> STEALABLE_PHASES = List.of(
            List.of(PhaseType.UNTAP, PhaseType.UPKEEP, PhaseType.DRAW),
            List.of(PhaseType.MAIN1),
            List.of(PhaseType.COMBAT_BEGIN, PhaseType.COMBAT_DECLARE_ATTACKERS, PhaseType.COMBAT_DECLARE_BLOCKERS,
                    PhaseType.COMBAT_FIRST_STRIKE_DAMAGE, PhaseType.COMBAT_DAMAGE, PhaseType.COMBAT_END),
            List.of(PhaseType.MAIN2),
            // Forge splits the ending phase into two groups (for Topsy Turvy), but it's one phase to steal
            List.of(PhaseType.END_OF_TURN, PhaseType.CLEANUP));
    private record StolenPhase(Player thief, Player victim, int victimTurn, int phaseIndex) {}
    private final List<StolenPhase> stolenPhases = Lists.newArrayList();
    private Player phaseStolenFrom = null;
    private List<PhaseType> stolenPhaseSteps = null;
    private boolean upkeepSwitched = false;

    // Runed Terror: players take their phases one after another. Each phase goes first to the leader (the active
    // player when it began), then to each next player in turn order. A player's turn runs from when they become
    // active until their cleanup step ends; turns of several players are under way at once (rulings).
    private Player seqLeader = null;
    private final Set<Player> seqTurnsUnderway = new HashSet<>();
    private PhaseType seqNextPhase = null;
    private boolean seqNewTurn = false;

    // priority player

    private Player pPlayerPriority = null;
    private Player pFirstPriority = null;
    private Combat combat = null;
    private boolean skipDamageSteps = false;
    private boolean bRepeatCleanup = false;
    // Unstable's last strike: the combat damage step is followed by another one, for creatures with last strike
    private boolean lastStrikeDamageStep = false;
    // Throat Wolf's firstest strike: the first-strike damage step happens twice, first for firstest strike
    private boolean firstestStrikeDamageStep = false;
    // Throat Wolf: how many combat phases each player has had as the active player this turn, and the creature that
    // alone may attack during a combat phase it added
    private final Map<Player, Integer> combatsAsActiveThisTurn = Maps.newHashMap();
    private Card onlyAttacker = null;
    private boolean aggressiveCombat = false;

    // Stack of Paperwork: combat damage uses the stack while it's on the battlefield
    private void dealOrStackCombatDamage() {
        final Card paperwork = forge.game.combat.CombatDamageOnStack.usesStackHost(game);
        if (paperwork != null) {
            combat.putAssignedDamageOnStack(paperwork);
        } else {
            combat.dealAssignedDamage();
        }
    }

    /** The need to next phase. */
    private boolean givePriorityToPlayer = false;

    // Do-Over: the game as it stood when this turn began, and a restart asked for by a resolving spell
    private TurnRestart turnStart = null;
    private Card pendingRestart = null;

    private final Game game;


    public PhaseHandler(final Game game0) {
        game = game0;
    }

    public final PhaseType getPhase() {
        return phase;
    }
    private void setPhase(final PhaseType phase0) {
        if (phase == phase0) { return; }
        phase = phase0;
        game.updatePhaseForView();
    }

    public final int getTurn() {
        return turn;
    }

    /** CR 805.4: on a Two-Headed Giant team it's every teammate's turn too. */
    public final boolean isPlayerTurn(final Player player) {
        if (player == null) {
            return false;
        }
        // a switched upkeep's player is active, but it's still the other player's turn (Chronobot's rulings)
        final Player turnPlayer = upkeepSwitched ? phaseStolenFrom : playerTurn;
        return player.equals(turnPlayer) || (turnPlayer != null && turnPlayer.sharesTurnWith(player));
    }

    /**
     * The players taking this turn: the active player alone, or their whole Two-Headed Giant team with the active
     * (primary) player first and the rest in seat order (CR 805.4, 805.6).
     */
    public final PlayerCollection getActivePlayers() {
        final PlayerCollection active = new PlayerCollection();
        if (playerTurn == null) {
            return active;
        }
        active.add(playerTurn);
        if (playerTurn.isOnGiantTeam()) {
            for (final Player p : game.getPlayersInTurnOrder(playerTurn)) {
                if (playerTurn.sharesTurnWith(p)) {
                    active.add(p);
                }
            }
        }
        return active;
    }

    public final Player getPlayerTurn() {
        return playerTurn;
    }
    public final void setPlayerTurn(final Player playerTurn0) {
        if (playerTurn == playerTurn0) { return; }
        playerTurn = playerTurn0;
        game.updatePlayerTurnForView();
        resetPriority();
    }

    /** True if the next turn is this player's, or under shared team turns their team's (CR 805.4). */
    public final boolean isPlayerNextTurn(final Player player) {
        return player.sharesTurnWith(getNextTurn());
    }

    public final Player getPreviousPlayerTurn() {
        return playerPreviousTurn;
    }

    public final Player getPriorityPlayer() {
        return pPlayerPriority;
    }
    public final void setPriority(final Player p) {
        pFirstPriority = p;
        pPlayerPriority = p;
    }
    public final void resetPriority() {
        setPriority(playerTurn);
    }

    public final boolean inCombat() { return combat != null; }
    public final Combat getCombat() { return combat; }

    private void advanceToNextPhase() {
        PhaseType oldPhase = phase;
        boolean isTopsy = playerTurn.isPhasesReversed();
        boolean turnEnded = false;

        game.getStack().clearUndoStack(); //can't undo action from previous phase

        if (bRepeatCleanup) { // for when Cleanup needs to repeat itself
            bRepeatCleanup = false;
        } else if (phase == PhaseType.COMBAT_DAMAGE && !lastStrikeDamageStep && inCombat() && combat.needsLastStrikeDamageStep()) {
            lastStrikeDamageStep = true;
        } else if (phase == PhaseType.COMBAT_FIRST_STRIKE_DAMAGE && firstestStrikeDamageStep) {
            // the step happens again, now for first strike
            firstestStrikeDamageStep = false;
        } else {
            lastStrikeDamageStep = false;
            if (phase == PhaseType.COMBAT_END) {
                aggressiveCombat = false;
                addCombatsAfterOpponentsFirst();
                addAggressiveCombat();
            }
            // If the phase that's ending has a stack of additional phases
            // Take the LIFO one and move to that instead of the normal one
            ExtraPhase extraPhase = null;
            if (extraPhases.containsKey(phase)) {
                extraPhase = extraPhases.get(phase).pop();
                PhaseType nextPhase = extraPhase.getPhase();
                // If no more additional phases are available, remove it from the map
                // and let the next add, reput the key
                if (extraPhases.get(phase).isEmpty()) {
                    extraPhases.remove(phase);
                }
                setPhase(nextPhase);
            } else if (seqNextPhase != null) {
                // Runed Terror: the next player takes this phase, or the leader takes the next one
                turnEnded = seqNewTurn;
                setPhase(seqNextPhase);
                seqNextPhase = null;
                seqNewTurn = false;
            } else {
                turnEnded = PhaseType.isLast(phase, isTopsy);
                if (turnEnded) {
                    // Do-Over restarts a turn from here: everything as it stood between the turns
                    turnStart = TurnRestart.anyCanRestart(game) ? TurnRestart.capture(game) : null;
                }
                setPhase(PhaseType.getNext(phase, isTopsy));
            }

            // the last step ending also covers an extra phase of the same kind following it (e.g. an
            // additional combat), which isn't the stolen one
            if (phaseStolenFrom != null && (turnEnded || !stolenPhaseSteps.contains(phase)
                    || oldPhase == stolenPhaseSteps.get(stolenPhaseSteps.size() - 1))) {
                endStolenPhase();
            }

            if (turnEnded) {
                turn++;
                extraPhases.clear();
                aggressiveCombat = false;
                game.updateTurnForView();
                game.fireEvent(new GameEventTurnBegan(PlayerView.get(playerTurn), turn));

                for (final Player active : getActivePlayers()) {
                    // Tokens starting game in play should suffer from Sum. Sickness
                    for (final Card c : active.getCardsIn(ZoneType.Battlefield, false)) {
                        if (active.getTurn() > 0 || !c.isStartsGameInPlay()) {
                            c.setSickness(false);
                        }
                    }
                    active.incrementTurn();
                    if (active == playerTurn && playerTurn.isExtraTurn()) {
                        playerTurn.incrementExtraTurnsPlayed();
                    }

                    final int lands = CardLists.count(active.getLandsInPlay(), CardPredicates.UNTAPPED);
                    active.setNumPowerSurgeLands(lands);
                }
            }

            // before BeginPhase replacements, so "skip your untap step" asks whoever's untap step it now is
            beginStolenPhase();
            beginSwitchedUpkeep();
            if (extraPhase != null && extraPhase.getOwner() != null) {
                beginOwnedCombat(extraPhase);
            }
            if (extraPhase != null && extraPhase.isAggressive()) {
                aggressiveCombat = true;
            }
            // CR-style ruling for firstest strike: decided as the declare blockers step ends
            firstestStrikeDamageStep = phase == PhaseType.COMBAT_FIRST_STRIKE_DAMAGE && inCombat() && combat.hasFirstestStrikers();

            // CR 805.8: a step or phase one player on the active team skips, the whole team skips
            ReplacementResult repres = ReplacementResult.NotReplaced;
            for (final Player active : getActivePlayers()) {
                final Map<AbilityKey, Object> repRunParams = AbilityKey.mapFromAffected(active);
                repRunParams.put(AbilityKey.Phase, phase);
                repres = game.getReplacementHandler().run(ReplacementType.BeginPhase, repRunParams);
                if (repres != ReplacementResult.NotReplaced) {
                    break;
                }
            }
            if (repres != ReplacementResult.NotReplaced) {
                // Currently there is no effect to skip entire beginning phase
                // If in the future that kind of effect is added, need to handle it too.
                // Handle skipping of entire combat phase
                if (phase == PhaseType.COMBAT_BEGIN) {
                    setPhase(PhaseType.COMBAT_END);
                }
                advanceToNextPhase();
                return;
            }

            if (extraPhase != null) {
                for (Trigger deltrig : extraPhase.getDelayedTriggers()) {
                    game.getTriggerHandler().registerThisTurnDelayedTrigger(deltrig);
                }
            }
        }

        String phaseType = lastStrikeDamageStep && phase == PhaseType.COMBAT_DAMAGE ? "Last strike: "
                : firstestStrikeDamageStep && phase == PhaseType.COMBAT_FIRST_STRIKE_DAMAGE ? "Firstest strike: " : oldPhase == phase ? "Repeat" : phase == PhaseType.getNext(oldPhase, isTopsy) ? "" : "Additional";
        game.fireEvent(new GameEventTurnPhase(playerTurn, phase, phaseType));
    }

    private boolean isSkippingPhase(final PhaseType phase) {
        switch (phase) {
            case DRAW:
                // CR 810.6: in Two-Headed Giant the team who plays first skips its first draw step too
                return turn == 1 && (game.getPlayers().size() == 2 || game.getRules().hasAppliedVariant(GameType.TwoHeadedGiant))
                        || forge.game.herospath.HerosPath.skipsDrawStep(playerTurn);

            case COMBAT_BEGIN:
            case COMBAT_DECLARE_ATTACKERS:
                return getActivePlayers().anyMatch(p -> !p.isInGame());

            case COMBAT_DECLARE_BLOCKERS:
                skipDamageSteps = !inCombat() || combat.getAttackers().isEmpty();
                //$FALL-THROUGH$
            case COMBAT_FIRST_STRIKE_DAMAGE:
            case COMBAT_DAMAGE:
                return skipDamageSteps;

            default:
                return false;
        }
    }

    private forge.game.judgetower.table.TableLink getTableLink() {
        return game.getJudge() == null ? null : game.getJudge().getTableLink();
    }

    /** State-based actions and triggers, as when a player would get priority; Judge Tower's table checks against this. */
    public void settleForTable() {
        checkStateBasedEffects();
    }

    private void onPhaseBegin() {
        runPhaseBegin();
        if (getTableLink() != null && !game.isGameOver()) {
            getTableLink().afterStepBegan();
        }
    }

    private void runPhaseBegin() {
        boolean skipped = false;

        game.getTriggerHandler().resetActiveTriggers();
        game.getUndoManager().barrier("Phase Begin.");
        if (isSkippingPhase(phase)) {
            skipped = true;
            givePriorityToPlayer = false;
        } else  {
            // Perform turn-based actions
            switch (phase) {
                case UNTAP:
                    givePriorityToPlayer = false;
                    game.getUntap().executeUntil(playerTurn);
                    game.getUntap().executeAt();
                    break;

                case UPKEEP:
                    nUpkeepsThisTurn++;
                    nUpkeepsThisGame++;
                    game.getUpkeep().executeUntil(playerTurn);
                    game.getUpkeep().executeAt();

                    for (final Player active : getActivePlayers()) {
                        if (active.getCardsIn(ZoneType.Battlefield).anyMatch(Card::isContraption)) {
                            active.advanceCrankCounter();
                        }
                    }

                    break;

                case DRAW:
                    for (Player p : game.getPlayers()) {
                        p.resetNumDrawnThisDrawStep();
                    }
                    // CR 805.4b: each player on the active team draws, in seat order (805.6a)
                    for (final Player active : getActivePlayers()) {
                        // a turn goes on after its player has left the game, but with nobody there to draw (CR 800.4j)
                        if (!active.hasLost()) {
                            active.drawCard();
                        }
                    }
                    break;

                case MAIN1:
                    nMainsThisTurn++;

                    if (playerTurn.isArchenemy()) {
                        playerTurn.setSchemeInMotion(null);
                    }

                    GameEntityCounterTable table = new GameEntityCounterTable();
                    // CR 703.4f
                    for (final Player active : getActivePlayers()) {
                        for (Card c : active.getCardsIn(ZoneType.Battlefield)) {
                            if (c.isSaga() && c.hasChapter() && !c.hasKeyword(Keyword.BEDTIME_STORY)) {
                                c.addCounter(CounterEnumType.LORE, 1, active, table);
                            }
                        }
                    }
                    table.replaceCounterEffect(game, null);

                    // CR 703.4g
                    for (final Player active : getActivePlayers()) {
                        if (active.getCardsIn(ZoneType.Battlefield).anyMatch(Card::isAttraction)) {
                            active.rollToVisitAttractions();
                        }
                    }

                    break;

                case COMBAT_BEGIN:
                    nCombatsThisTurn++;
                    combatsAsActiveThisTurn.merge(playerTurn, 1, Integer::sum);
                    combat = new Combat(playerTurn);
                    game.getBeginOfCombat().executeUntil(playerTurn);
                    //PhaseUtil.verifyCombat();
                    break;

                case COMBAT_DECLARE_ATTACKERS:
                    combat.initConstraints();
                    game.getStack().freezeStack(null);
                    declareAttackersTurnBasedAction();
                    game.getStack().unfreezeStack();

                    givePriorityToPlayer = inCombat();
                    break;

                case COMBAT_DECLARE_BLOCKERS:
                    combat.removeAbsentCombatants();
                    game.getStack().freezeStack(null);
                    declareBlockersTurnBasedAction();
                    game.getStack().unfreezeStack();
                    break;

                case COMBAT_FIRST_STRIKE_DAMAGE:
                    if (combat.removeAbsentCombatants()) {
                        game.updateCombatForView();
                    }

                    // no first strikers, skip this step
                    if (!(firstestStrikeDamageStep ? combat.assignFirstestStrikeCombatDamage() : combat.assignCombatDamage(true))) {
                        givePriorityToPlayer = false;
                    } else {
                        dealOrStackCombatDamage();
                    }
                    break;

                case COMBAT_DAMAGE:
                    if (combat.removeAbsentCombatants()) {
                        game.updateCombatForView();
                    }

                    if (!(lastStrikeDamageStep ? combat.assignLastStrikeCombatDamage() : combat.assignCombatDamage(false))) {
                        givePriorityToPlayer = false;
                    } else {
                        dealOrStackCombatDamage();
                    }
                    break;

                case COMBAT_END:
                    // End Combat always happens
                    for (final Card c : game.getCardsIn(ZoneType.Battlefield)) {
                        c.onEndOfCombat(playerTurn);
                    }
                    game.getEndOfCombat().executeAt();

                    //SDisplayUtil.showTab(EDocID.REPORT_STACK.getDoc());
                    break;

                case MAIN2:
                    nMainsThisTurn++;
                    //SDisplayUtil.showTab(EDocID.REPORT_STACK.getDoc());
                    break;

                case END_OF_TURN:
                    nEndOfTurnsThisTurn++;
                    // Bedtime story (Night of the Flying Merfolk): the lore counter comes at the beginning of the end step
                    final GameEntityCounterTable bedtime = new GameEntityCounterTable();
                    for (final Player active : getActivePlayers()) {
                        for (Card c : active.getCardsIn(ZoneType.Battlefield)) {
                            if (c.isSaga() && c.hasChapter() && c.hasKeyword(Keyword.BEDTIME_STORY)) {
                                c.addCounter(CounterEnumType.LORE, 1, active, bedtime);
                            }
                        }
                    }
                    bedtime.replaceCounterEffect(game, null);
                    game.getEndOfTurn().executeUntil(playerTurn);
                    for (final Player active : getActivePlayers()) {
                        active.getController().resetAtEndOfTurn();
                    }

                    game.getEndOfTurn().executeAt();
                    break;

                case CLEANUP:
                    // CR 514.1, for each player on the active team (805.6)
                    for (final Player active : getActivePlayers()) {
                        discardToMaximumHandSize(active);
                    }

                    // CR 514.2
                    for (final Card c : game.getCardsIncludePhasingIn(ZoneType.Battlefield)) {
                        if (!StaticAbilityNoCleanupDamage.damageNotRemoved(c)) {
                            c.setDamage(0);
                        }
                        c.setHasBeenDealtDeathtouchDamage(false);
                        c.clearHalfPreventShield();
                    }
                    for (final Player p : game.getPlayers()) {
                        p.clearHalfPreventShield();
                    }
                    // Staying Power holds every "until end of turn" and "this turn" effect open by
                    // leaving these commands registered - they run on the first cleanup after it's
                    // gone, exactly as the effects would end in paper once it leaves
                    if (!StaticAbilityStayingPower.anyStayingPower(game)) {
                        game.getEndOfTurn().executeUntil();
                        game.getEndOfTurn().executeScopedUntil(playerTurn);
                        game.getEndOfTurn().executeUntilEndOfPhase(playerTurn);
                    }
                    game.getEndOfTurn().registerUntilEndCommand(playerTurn);
                    game.getEndOfCombat().registerUntilEndCommand(playerTurn);

                    for (Player player : game.getPlayers()) {
                        player.getController().autoPassCancel(); // autopass won't wrap to next turn
                    }

                    nUpkeepsThisTurn = 0;
                    nCombatsThisTurn = 0;
                    combatsAsActiveThisTurn.clear();
                    nMainsThisTurn = 0;
                    nEndOfTurnsThisTurn = 0;
                    game.getStack().resetMaxDistinctSources();

                    // CR 514.3
                    givePriorityToPlayer = false;

                    // CR 514.3a - part for state-based actions
                    if (game.getAction().checkStateEffects(true)) {
                        bRepeatCleanup = true;
                        givePriorityToPlayer = true;
                    }
                    break;

                default:
                    break;
            }
        }

        if (!skipped) {
            // Run triggers if phase isn't being skipped - once for each player on the active team (CR 805.4d; see
            // TriggerPhase for the triggers that still go off only once)
            for (final Player active : getActivePlayers()) {
                final Map<AbilityKey, Object> runParams = AbilityKey.mapFromPlayer(active);
                game.getTriggerHandler().runTrigger(TriggerType.Phase, runParams, false);
            }
        }

        // This line fixes Combat Damage triggers not going off when they should
        game.getStack().unfreezeStack();

        // CR 514.3a
        if (phase == PhaseType.CLEANUP && game.getStack().hasSimultaneousStackEntries()) {
            bRepeatCleanup = true;
            givePriorityToPlayer = true;
        }
    }

    private void discardToMaximumHandSize(final Player active) {
        final int handSize = active.getZone(ZoneType.Hand).size();
        final int max = active.getMaxHandSize();
        // a negative maximum hand size still only means discarding the whole hand
        final int numDiscard = active.isUnlimitedHandSize() || handSize <= max ? 0 : handSize - Math.max(max, 0);
        if (numDiscard <= 0) {
            return;
        }

        final CardZoneTable zoneMovements = new CardZoneTable(game.getLastStateBattlefield(), game.getLastStateGraveyard());
        Map<AbilityKey, Object> moveParams = AbilityKey.newMap();
        AbilityKey.addCardZoneTableParams(moveParams, zoneMovements);

        final CardCollection discarded = new CardCollection();
        List<Card> discardedBefore = Lists.newArrayList(active.getDiscardedThisTurn());
        for (Card c : active.getController().chooseCardsToDiscardToMaximumHandSize(numDiscard)) {
            Card moved = active.discard(c, null, false, moveParams);
            if (moved != null) {
                discarded.add(moved);
            }
        }
        zoneMovements.triggerChangesZoneAll(game, null);

        if (!discarded.isEmpty()) {
            final Map<AbilityKey, Object> runParams = AbilityKey.mapFromPlayer(active);
            runParams.put(AbilityKey.Cards, discarded);
            runParams.put(AbilityKey.Cause, null);
            runParams.put(AbilityKey.DiscardedBefore, discardedBefore);
            game.getTriggerHandler().runTrigger(TriggerType.DiscardedAll, runParams, false);
        }
    }

    private void onPhaseEnd() {
        onPhaseEnd(true);
    }
    private void onPhaseEnd(final boolean priorityWasGiven) {
        // If the Stack isn't empty why is nextPhase being called?
        // (a step in which nobody received priority may end with objects on the stack: CR 502.4, CR 725.1f)
        if (priorityWasGiven && !game.getStack().isEmpty()) {
            throw new IllegalStateException("Phase.nextPhase() is called, but Stack isn't empty.");
        }

        final Map<Player, Integer> lossMap = Maps.newHashMap();
        for (Player p : game.getPlayers()) {
            // an unspent Unhinged half burns for 1/2 a life, so halves have to be counted before
            // clearPool empties them (they are never part of the cleared whole-mana list)
            final int halves = p.getManaPool().totalHalfMana();
            int burn = p.getManaPool().clearPool(true).size();
            // Mana Max, Afterburner: "Whenever a player loses one or more unspent mana"
            if (burn > 0 || halves > 0) {
                game.getTriggerHandler().runTrigger(TriggerType.ManaLost, AbilityKey.mapFromPlayer(p), false);
            }
            p.clearTapSymbols();

            if (p.getManaPool().hasBurn()) {
                // half mana burns too, so this goes through the halves path rather than loseLife
                final int oldLife = p.getLife();
                p.changeLifeByHalves(-(burn * 2 + halves), null, null, true);
                final int lost = oldLife - p.getLife();
                if (lost > 0) {
                    lossMap.put(p, lost);
                }
            }
        }
        if (!lossMap.isEmpty()) { // Run triggers if any player actually lost life
            final Map<AbilityKey, Object> runLifeLostParams = AbilityKey.mapFromPIMap(lossMap);
            game.getTriggerHandler().runTrigger(TriggerType.LifeLostAll, runLifeLostParams, false);
        }

        switch (phase) {
            case UPKEEP:
                for (Card c : game.getCardsIncludePhasingIn(ZoneType.Battlefield)) {
                    c.getDamageHistory().setNotAttackedSinceLastUpkeepOf(playerTurn);
                    c.getDamageHistory().setNotBlockedSinceLastUpkeepOf(playerTurn);
                    c.getDamageHistory().setNotBeenBlockedSinceLastUpkeepOf(playerTurn);
                    if (playerTurn.equals(c.getController()) && c.getTurnInZone() < game.getPhaseHandler().getTurn()) {
                        c.setCameUnderControlSinceLastUpkeep(false);
                    }
                }
                game.getUpkeep().executeUntilEndOfPhase(playerTurn);
                game.getUpkeep().registerUntilEndCommand(playerTurn);
                break;

            case UNTAP:
                game.getUntap().executeUntilEndOfPhase(playerTurn);
                break;

            case COMBAT_END:
                GameEventCombatEnded eventEndCombat = null;
                if (inCombat()) {
                    List<Card> attackers = combat.getAttackers();
                    List<Card> blockers = combat.getAllBlockers();
                    eventEndCombat = GameEventCombatEnded.fromCards(attackers, blockers);
                }
                endCombat();

                if (eventEndCombat != null) {
                    game.fireEvent(eventEndCombat);
                }
                break;

            case CLEANUP:
                if (!bRepeatCleanup && forge.game.herospath.HerosPath.checkEndOfTurn(game) && game.isGameOver()) {
                    break;
                }
                if (!bRepeatCleanup) {
                    // the turn passes on from whoever's turn it really was
                    endStolenPhase();
                    expireStolenPhases(playerTurn);
                    // only call onCleanupPhase when Cleanup is not repeated
                    game.onCleanupPhase();
                    if (!sequentialHandOff()) {
                        // set previous player
                        playerPreviousTurn = this.getPlayerTurn();
                        setPlayerTurn(handleNextTurn());
                        startTurnEffects();
                    }
                }
                planarDiceSpecialActionThisTurn = 0;
                // Play the End Turn sound
                game.fireEvent(new GameEventTurnEnded());
                game.getUndoManager().barrier("Turn Ended.");
                break;
            default: // no action
        }
        if (phase != PhaseType.CLEANUP && !bRepeatCleanup && !extraPhases.containsKey(phase)
                && !(phase == PhaseType.COMBAT_DAMAGE && lastStrikeDamageStep)) {
            sequentialHandOff();
        }
    }

    private void startTurnEffects() {
        // start effects for next turn (do this first for ControlPlayer)
        game.getCleanup().executeUntil();
        // done this after check state effects, so it only has effect next check
        game.getCleanup().executeUntil(playerTurn);

        handleMultiplayerEffects();

        // "Trigger" for begin turn to get around a phase skipping
        for (final Player active : getActivePlayers()) {
            final Map<AbilityKey, Object> runParams = AbilityKey.mapFromPlayer(active);
            game.getTriggerHandler().runTrigger(TriggerType.TurnBegin, runParams, false);
        }
    }

    /** Whether players are taking their phases one after another (Runed Terror). */
    public final boolean isSequentialPhases() {
        return seqLeader != null;
    }

    /**
     * Runed Terror: as the last step of a phase ends while one is on the battlefield, the next player in turn order
     * becomes the active player and takes that same phase; once every player has, the leader takes the next phase.
     * Without one, the active player just continues their turn (rulings). Returns whether the active player changed.
     */
    private boolean sequentialHandOff() {
        if (playerTurn == null || playerTurn.isPhasesReversed()) {
            return false;
        }
        int group = -1;
        for (int i = 0; i < STEALABLE_PHASES.size(); i++) {
            final List<PhaseType> steps = STEALABLE_PHASES.get(i);
            if (steps.get(steps.size() - 1) == phase) {
                group = i;
            }
        }
        if (group < 0) {
            return false;
        }
        final boolean terror = game.getCardsIn(ZoneType.Battlefield).anyMatch(c -> c.hasSVar("SequentialPhases"));
        if (!terror) {
            seqLeader = null;
            seqTurnsUnderway.clear();
            return false;
        }
        if (seqLeader == null) {
            seqLeader = playerTurn;
            seqTurnsUnderway.add(playerTurn);
            // "until end of turn" now means the end of the turn of whoever was active when the effect began
            game.getEndOfTurn().setTurnScope(() -> seqLeader != null ? playerTurn : null);
        } else if (!seqLeader.isInGame()) {
            seqLeader = playerTurn;
        }
        if (phase == PhaseType.CLEANUP) {
            seqTurnsUnderway.remove(playerTurn);
        }
        final Player next = game.getNextPlayerAfter(playerTurn);
        final int nextGroup = next.equals(seqLeader) ? (group + 1) % STEALABLE_PHASES.size() : group;
        seqNextPhase = STEALABLE_PHASES.get(nextGroup).get(0);
        seqNewTurn = seqTurnsUnderway.add(next);
        if (next.equals(playerTurn)) {
            return false;
        }
        playerPreviousTurn = playerTurn;
        setPlayerTurn(next);
        if (seqNewTurn) {
            startTurnEffects();
        }
        return true;
    }

    private void declareAttackersTurnBasedAction() {
        // CR 805.10b: a Two-Headed Giant team makes one combined attack - each player declares their own creatures
        // into the same combat, and the whole set has to be legal
        for (final Player active : getActivePlayers()) {
            if (game.isGameOver()) {
                return;
            }
            declareAttackersFor(active);
        }

        if (game.isGameOver()) { // they just like to close window at any moment
            return;
        }
        declareOpponentsTurnAttackers();
        if (game.isGameOver()) {
            return;
        }
        // Goblin Haberdasher: a hat gives menace, which matters from here on
        game.getAction().askHatInArt(combat.getAttackers());

        game.getTriggerHandler().resetActiveTriggers();

        // Prepare and fire event 'attackers declared'
        Multimap<GameEntity, Card> attackersMap = ArrayListMultimap.create();
        for (GameEntity ge : combat.getDefenders()) {
            attackersMap.putAll(ge, combat.getAttackersOf(ge));
        }
        game.fireEvent(new GameEventAttackersDeclared(playerTurn, attackersMap));

        // fire AttackersDeclared trigger, once for each player who attacked - the active player, and anyone attacking
        // during their turn with Party Crasher
        for (final Player attackingPlayer : game.getPlayersInTurnOrder(playerTurn)) {
            final CardCollection theirAttackers = CardLists.filterControlledBy(combat.getAttackers(), attackingPlayer);
            if (theirAttackers.isEmpty()) {
                continue;
            }
            List<GameEntity> attackedTarget = new ArrayList<>();
            for (GameEntity ge : combat.getDefenders()) {
                final CardCollection attackersOfGe = CardLists.filterControlledBy(combat.getAttackersOf(ge), attackingPlayer);
                if (!attackersOfGe.isEmpty()) {
                    final Map<AbilityKey, Object> runParams = AbilityKey.newMap();
                    runParams.put(AbilityKey.Attackers, attackersOfGe);
                    runParams.put(AbilityKey.AttackingPlayer, attackingPlayer);
                    runParams.put(AbilityKey.AttackedTarget, Collections.singletonList(ge));
                    attackedTarget.add(ge);
                    game.getTriggerHandler().runTrigger(TriggerType.AttackersDeclaredOneTarget, runParams, false);
                }
            }
            final Map<AbilityKey, Object> runParams = AbilityKey.newMap();
            runParams.put(AbilityKey.Attackers, theirAttackers);
            runParams.put(AbilityKey.AttackingPlayer, attackingPlayer);
            runParams.put(AbilityKey.AttackedTarget, attackedTarget);
            game.getTriggerHandler().runTrigger(TriggerType.AttackersDeclared, runParams, false);
        }

        for (final Card c : combat.getAttackers()) {
            CombatUtil.checkDeclaredAttacker(game, c, combat, true);
        }

        game.getTriggerHandler().resetActiveTriggers();
        game.updateCombatForView();
        game.fireEvent(new GameEventCombatChanged());
    }

    /** Judge Tower: having nothing legal to declare is for a human to see for themselves, and get wrong if they do. */
    private boolean isAskedAnyway(final Player declarer, final Player creaturesOf) {
        return game.getJudge() != null && game.getJudge().isJudging() && !declarer.getController().isAI()
                && !creaturesOf.getCreaturesInPlay().isEmpty();
    }

    private void declareAttackersFor(final Player active) {
        final Player whoDeclares = Objects.requireNonNullElse(active.getDeclaresAttackers(), active);
        // Over My Dead Bodies: creature cards in the attacker's graveyard can be declared too
        final CardCollection fromGraveyard = game.getAction().enlistGraveyardCombatants(active);

        if (CombatUtil.canAttack(active) || isAskedAnyway(whoDeclares, active)) {
            boolean success = false;
            do {
                if (game.isGameOver()) { // they just like to close window at any moment
                    return;
                }

                if (!game.getUndoManager().isOwner(whoDeclares)) {
                    game.getUndoManager().barrier("Opponent declared attackers");
                }
                final CardCollection attackingAlready = new CardCollection(combat.getAttackers());
                whoDeclares.getController().declareAttackers(active, combat);
                if (game.getJudge() != null && !whoDeclares.getController().isAI()) {
                    game.getJudge().checkAttackers(whoDeclares, active, combat, attackingAlready);
                }
                combat.removeAbsentCombatants();

                success = CombatUtil.validateAttackers(combat);
                if (!success && game.getJudge() != null && !whoDeclares.getController().isAI()) {
                    success = game.getJudge().checkAttack(whoDeclares);
                }
                if (!success) {
                    whoDeclares.getController().notifyOfValue(null, null, "Attack declaration invalid");
                    continue;
                }

                final CardCollection untapFromCancel = new CardCollection();
                // do a full loop first so attackers can't be used to pay for Propaganda
                for (final Card attacker : combat.getAttackers()) {
                    if (!attacker.attackVigilance()) {
                        // set tapped to true without firing triggers because it may affect propaganda costs
                        attacker.setTapped(true);
                        untapFromCancel.add(attacker);
                    }
                }

                // CR 508.1g
                List<Card> possibleExerters = CombatUtil.getOptionalAttackCostCreatures(combat.getAttackers(), CostExert.class);
                if (!possibleExerters.isEmpty()) {
                    possibleExerters = whoDeclares.getController().exertAttackers(possibleExerters);
                }

                List<Card> possibleEnlisters = CombatUtil.getOptionalAttackCostCreatures(combat.getAttackers(), CostEnlist.class);
                if (!possibleEnlisters.isEmpty()) {
                    // TODO might want to skip if can't be paid
                    possibleEnlisters = whoDeclares.getController().enlistAttackers(possibleEnlisters);
                    possibleExerters.addAll(possibleEnlisters);
                }

                for (final Card attacker : combat.getAttackers()) {
                    // TODO currently doesn't refund previous attackers (can really only happen if you cancel paying for a creature with an attack requirement that could be satisfied without a tax)
                    final boolean canAttack = CombatUtil.checkPropagandaEffects(game, attacker, combat, possibleExerters);

                    if (!canAttack) {
                        combat.removeFromCombat(attacker);
                        if (untapFromCancel.contains(attacker)) {
                            attacker.setTapped(false);
                        }
                        success = CombatUtil.validateAttackers(combat);
                        if (!success) {
                            for (Card c : untapFromCancel) {
                                c.setTapped(false);
                            }
                            // might have been sacrificed while paying
                            combat.removeAbsentCombatants();
                            combat.initConstraints();
                            break;
                        }
                    }
                }
            } while (!success);
            game.firePendingTaxes();
            for (final Card attacker : combat.getAttackers()) {
                if (combat.getDefenderByAttacker(attacker) instanceof Player defender && Player.isScary(attacker)) {
                    defender.becomeAfraidOf(attacker.getController());
                }
            }

            CardCollection tapped = new CardCollection();
            for (final Card attacker : combat.getAttackers()) {
                if (!attacker.attackVigilance()) {
                    attacker.setTapped(false);
                    if (attacker.tap(true, null, null)) tapped.add(attacker);
                }
            }
            if (!tapped.isEmpty()) {
                final Map<AbilityKey, Object> runParams = AbilityKey.newMap();
                runParams.put(AbilityKey.Cards, tapped);
                whoDeclares.getGame().getTriggerHandler().runTrigger(TriggerType.TapAll, runParams, false);
            }
        }
        game.getAction().dismissGraveyardCombatants(CardLists.filter(fromGraveyard, c -> !combat.isAttacking(c)));
    }

    /**
     * Party Crasher (rulings): in the declare attackers step, once the active player is done, each of their opponents
     * may declare creatures that can attack during an opponent's turn, attacking any of their own opponents (user,
     * 2026-10-02) - so the active player can end up a defending player. They pay attack costs and tap as usual.
     */
    private void declareOpponentsTurnAttackers() {
        final CardCollection tapped = new CardCollection();
        for (final Player p : game.getPlayersInTurnOrder(playerTurn)) {
            if (p == playerTurn || !p.isOpponentOf(playerTurn) || game.isGameOver()) {
                continue;
            }
            for (final Card c : CardLists.filter(p.getCreaturesInPlay(), StaticAbilityAttackDuringOpponentsTurn::qualifies)) {
                if (combat.isAttacking(c)) {
                    continue;
                }
                final FCollection<GameEntity> defenders = new FCollection<>();
                for (final GameEntity ge : CombatUtil.getAllPossibleDefenders(p)) {
                    if ((ge != p || StaticAbilityAttacksItsController.qualifies(c)) && CombatUtil.canAttack(c, ge)) {
                        defenders.add(ge);
                    }
                }
                if (defenders.isEmpty()) {
                    continue;
                }
                final GameEntity defender = p.getController().chooseAttackDuringOpponentsTurn(c, defenders, combat);
                if (defender == null || !defenders.contains(defender)) {
                    continue;
                }
                combat.addDefender(defender);
                combat.addAttacker(c, defender);
                final boolean taps = !c.attackVigilance();
                if (taps) {
                    // tapped first without triggers, so it can't help pay its own Propaganda cost
                    c.setTapped(true);
                }
                if (!CombatUtil.checkPropagandaEffects(game, c, combat, List.of())) {
                    combat.removeFromCombat(c);
                    if (taps) {
                        c.setTapped(false);
                    }
                    continue;
                }
                if (taps) {
                    c.setTapped(false);
                    if (c.tap(true, null, null)) {
                        tapped.add(c);
                    }
                }
            }
        }
        game.firePendingTaxes();
        if (!tapped.isEmpty()) {
            final Map<AbilityKey, Object> runParams = AbilityKey.newMap();
            runParams.put(AbilityKey.Cards, tapped);
            game.getTriggerHandler().runTrigger(TriggerType.TapAll, runParams, false);
        }
    }

    private void declareBlockersFor(final Player p) {
        // Apply Odric's effect here
        final Player whoDeclaresBlockers = Objects.requireNonNullElse(p.getDeclaresBlockers(), p);
        if (CombatUtil.canBlock(p, combat) || isAskedAnyway(whoDeclaresBlockers, p)) {
            // Replacement effects (for Camouflage)
            final Map<AbilityKey, Object> repRunParams = AbilityKey.mapFromAffected(p);
            repRunParams.put(AbilityKey.Player, whoDeclaresBlockers);
            ReplacementResult repres = game.getReplacementHandler().run(ReplacementType.DeclareBlocker, repRunParams);
            if (repres == ReplacementResult.NotReplaced) {
                if (!game.getUndoManager().isOwner(whoDeclaresBlockers)) {
                    game.getUndoManager().barrier("Opponent declared blockers");
                }
                // If not replaced, run normal declare blockers
                whoDeclaresBlockers.getController().declareBlockers(p, combat);
                if (game.getJudge() != null && !whoDeclaresBlockers.getController().isAI()) {
                    game.getJudge().checkBlocks(whoDeclaresBlockers, CombatUtil.validateBlocks(combat, p));
                }
            }
        }
    }

    private void declareBlockersTurnBasedAction() {
        Player p = playerTurn;
        final PlayerCollection declared = new PlayerCollection();
        final Map<Player, CardCollection> fromGraveyards = Maps.newHashMap();

        do {
            p = game.getNextPlayerAfter(p);
            // CR 805.10d: on a Two-Headed Giant team a player blocks for the whole defending team
            final PlayerCollection defendingTeam = p.getGiantTeam();
            if (!defendingTeam.anyMatch(combat::isPlayerAttacked)) {
                continue;
            }
            if (!declared.contains(p)) {
                declared.addAll(defendingTeam);
                for (final Player defender : defendingTeam) {
                    // Over My Dead Bodies: graveyard creatures can block only graveyard attackers, so they're offered only
                    // when one is attacking this player
                    if (combat.isPlayerAttacked(defender) && combat.getAttackers().anyMatch(a -> GameAction.isAlsoInGraveyard(a)
                            && defender.equals(combat.getDefenderPlayerByAttacker(a)))) {
                        fromGraveyards.put(defender, game.getAction().enlistGraveyardCombatants(defender));
                    }
                }
                // the team's block must be legal as a whole once all its players have declared, or they declare again
                for (int tries = 1; ; tries++) {
                    for (final Player defender : defendingTeam) {
                        declareBlockersFor(defender);
                        if (game.isGameOver()) { // they just like to close window at any moment
                            return;
                        }
                    }
                    final String teamError = defendingTeam.size() > 1 ? CombatUtil.validateTeamBlock(combat, p) : null;
                    if (teamError == null) {
                        break;
                    }
                    if (tries >= 10) {
                        // a team that can't settle on a legal block doesn't block
                        for (final Card blocker : CardLists.filterControlledBy(combat.getAllBlockers(), defendingTeam)) {
                            combat.undoBlockingAssignment(blocker);
                        }
                        break;
                    }
                    for (final Player defender : defendingTeam) {
                        Objects.requireNonNullElse(defender.getDeclaresBlockers(), defender).getController().notifyOfValue(null, null, teamError);
                    }
                }
            }
            final CardCollection fromGraveyard = fromGraveyards.getOrDefault(p, new CardCollection());

            // Handles removing cards like Mogg Flunkies from combat if group block didn't occur
            for (Card blocker : CardLists.filterControlledBy(combat.getAllBlockers(), p)) {
                final List<Card> attackers = combat.getAttackersBlockedBy(blocker);
                for (Card attacker : attackers) {
                    boolean hasPaid = CombatUtil.payRequiredBlockCosts(game, blocker, attacker);

                    if (!hasPaid) {
                        combat.removeBlockAssignment(attacker, blocker);
                    }
                }
            }
            game.firePendingTaxes();

            // We may need to do multiple iterations removing blockers, since removing one may invalidate
            // others. The loop below is structured so that if no blockers were removed, no extra passes
            // are needed.
            boolean reachedSteadyState;
            do {
                reachedSteadyState = true;
                // a teammate's blockers count too: the team blocks together (CR 805.10d)
                List<Card> remainingBlockers = CardLists.filterControlledBy(combat.getAllBlockers(), defendingTeam);
                for (Card c : remainingBlockers) {
                    boolean removeBlocker = false;
                    boolean cantBlockAlone = c.hasKeyword("CARDNAME can't attack or block alone.") || c.hasKeyword("CARDNAME can't block alone.");
                    if (remainingBlockers.size() < 2 && cantBlockAlone) {
                        removeBlocker = true;
                    } else if (remainingBlockers.size() < 3 && c.hasKeyword("CARDNAME can't block unless at least two other creatures block.")) {
                        removeBlocker = true;
                    } else if (c.hasKeyword("CARDNAME can't block unless a creature with greater power also blocks.")) {
                        removeBlocker = true;
                        int power = c.getNetPower();
                        // Note: This is O(n^2), but there shouldn't generally be many creatures with the above keyword.
                        for (Card c2 : remainingBlockers) {
                            if (c2.getNetPower() > power) {
                                removeBlocker = false;
                                break;
                            }
                        }
                    }
                    if (removeBlocker) {
                        combat.undoBlockingAssignment(c);
                        reachedSteadyState = false;
                    }
                }
            } while (!reachedSteadyState);
            game.getAction().dismissGraveyardCombatants(CardLists.filter(fromGraveyard, c -> !combat.isBlocking(c)));

            // Player is done declaring blockers - redraw UI at this point

            // map: defender => (many) attacker => (many) blocker
            Map<GameEntity, Multimap<Card, Card>> blockers = Maps.newHashMap();
            for (GameEntity ge : combat.getDefendersControlledBy(p)) {
                Multimap<Card, Card> protectThisDefender = MultimapBuilder.hashKeys().arrayListValues().build();
                for (Card att : combat.getAttackersOf(ge)) {
                    protectThisDefender.putAll(att, combat.getBlockers(att).isEmpty() ? List.of(att) : combat.getBlockers(att));
                }
                blockers.put(ge, protectThisDefender);
            }
            game.fireEvent(new GameEventBlockersDeclared(p, blockers));
        } while (p != playerTurn);

        // CR 509.2
        combat.orderBlockersForDamageAssignment();
        // CR 509.3
        combat.orderAttackersForDamageAssignment();

        combat.removeAbsentCombatants();

        combat.fireTriggersForUnblockedAttackers(game);

        final List<Card> declaredBlockers = combat.getAllBlockers();
        if (!declaredBlockers.isEmpty()) {
            final List<Card> blockedAttackers = Lists.newArrayList();
            for (final Card blocker : declaredBlockers) {
                for (final Card blockedAttacker : combat.getAttackersBlockedBy(blocker)) {
                    if (!blockedAttackers.contains(blockedAttacker)) {
                        blockedAttackers.add(blockedAttacker);
                    }
                }
            }
            final Map<AbilityKey, Object> bdRunParams = AbilityKey.newMap();
            bdRunParams.put(AbilityKey.Blockers, declaredBlockers);
            bdRunParams.put(AbilityKey.Attackers, blockedAttackers);
            game.getTriggerHandler().runTrigger(TriggerType.BlockersDeclared, bdRunParams, false);
        }

        for (final Card c1 : combat.getAllBlockers()) {
            if (c1.getDamageHistory().getCreatureBlockedThisCombat()) {
                continue;
            }

            final Map<AbilityKey, Object> runParams = AbilityKey.newMap();
            runParams.put(AbilityKey.Blocker, c1);
            runParams.put(AbilityKey.Attackers, combat.getAttackersBlockedBy(c1));
            game.getTriggerHandler().runTrigger(TriggerType.Blocks, runParams, false);

            c1.getDamageHistory().setCreatureBlockedThisCombat(true);
            c1.getDamageHistory().clearNotBlockedSinceLastUpkeepOf();
        }

        List<Card> blocked = Lists.newArrayList();
        Map<Integer, Card> lkiCache = Maps.newHashMap();

        for (final Card a : combat.getAttackers()) {
            if (combat.isBlocked(a)) {
                a.getDamageHistory().clearNotBeenBlockedSinceLastUpkeepOf();
            }

            final List<Card> blockers = combat.getBlockers(a);
            if (blockers.isEmpty()) {
                continue;
            }

            blocked.add(a);

            {
                final Map<AbilityKey, Object> runParams = AbilityKey.newMap();
                runParams.put(AbilityKey.Attacker, a);
                runParams.put(AbilityKey.Blockers, blockers);
                runParams.put(AbilityKey.Defender, combat.getDefenderByAttacker(a));
                runParams.put(AbilityKey.DefendingPlayer, combat.getDefenderPlayerByAttacker(a));
                game.getTriggerHandler().runTrigger(TriggerType.AttackerBlocked, runParams, false);
            }

            // Run this trigger once for each blocker
            for (final Card b : blockers) {
                b.addBlockedThisTurn(CardCopyService.getLKICopy(a, lkiCache));
                a.addBlockedByThisTurn(CardCopyService.getLKICopy(b, lkiCache));

            	final Map<AbilityKey, Object> runParams = AbilityKey.newMap();
                runParams.put(AbilityKey.Attacker, a);
                runParams.put(AbilityKey.Blocker, b);
            	game.getTriggerHandler().runTrigger(TriggerType.AttackerBlockedByCreature, runParams, false);
            }

            a.getDamageHistory().setCreatureGotBlockedThisCombat(true);
        }

        if (!blocked.isEmpty()) {
            final Map<AbilityKey, Object> runParams = AbilityKey.newMap();
            runParams.put(AbilityKey.Attackers, blocked);
            game.getTriggerHandler().runTrigger(TriggerType.AttackerBlockedOnce, runParams, false);
        }

        game.updateCombatForView();
        game.fireEvent(new GameEventCombatChanged());
    }

    public void restart() {
        extraPhases.clear();
        extraTurns.clear();
        stolenPhases.clear();
        phaseStolenFrom = null;
        stolenPhaseSteps = null;
        upkeepSwitched = false;
        turn = 0;
    }

    private Player handleNextTurn() {
        game.getStack().onNextTurn();

        game.getTriggerHandler().clearThisTurnDelayedTrigger();

        Player next = getNextActivePlayer();
        while (!next.isInGame()) {
            next = getNextActivePlayer();
        }

        game.getTriggerHandler().handlePlayerDefinedDelTriggers(next);

        for (final Card c : game.getCardsIncludePhasingIn(ZoneType.Battlefield)) {
            c.setStartedTheTurnUntapped(c.isUntapped());
        }

        game.setMonarchBeginTurn(game.getMonarch());

        // a plane reached outside Planechase (Seek Bolas's Counsel) changes hands the same way
        if (game.getActivePlanes() != null) {
            for (Card p :game.getActivePlanes()) {
                if (p != null) {
                    p.setController(next, 0);
                    game.getAction().controllerChangeZoneCorrection(p);
                }
            }
        }
        return next;
    }

    private Player getNextActivePlayer() {
        ExtraTurn extraTurn = !extraTurns.isEmpty() ? extraTurns.pop() : null;
        Player nextPlayer = extraTurn != null ? extraTurn.getPlayer() : nextTurnAfter(playerTurn);
        // The bottom of the extra turn stack is the normal turn
        boolean isExtraTurn = !extraTurns.isEmpty();

        nextPlayer.setExtraTurnCount(getExtraTurnForPlayer(nextPlayer));

        // CR 805.8: a turn that any player on a Two-Headed Giant team skips, the team skips
        ReplacementResult repres = ReplacementResult.NotReplaced;
        for (final Player member : nextPlayer.getGiantTeam()) {
            final Map<AbilityKey, Object> repRunParams = AbilityKey.mapFromAffected(member);
            repRunParams.put(AbilityKey.ExtraTurn, isExtraTurn);
            repres = game.getReplacementHandler().run(ReplacementType.BeginTurn, repRunParams);
            if (repres != ReplacementResult.NotReplaced) {
                break;
            }
        }
        if (repres != ReplacementResult.NotReplaced) {
            if (extraTurn == null) {
                setPlayerTurn(nextPlayer);
            }
            return getNextActivePlayer();
        }

        nextPlayer.setExtraTurn(isExtraTurn);
        if (extraTurn != null) {
            for (Trigger deltrig : extraTurn.getDelayedTriggers()) {
                game.getTriggerHandler().registerThisTurnDelayedTrigger(deltrig);
            }
            if (extraTurn.isSkipUntap()) {
                SkipPhaseEffect.createSkipPhaseEffect(extraTurn.getSkipUntapSA(), nextPlayer, null, null, "Untap");
            }
            if (extraTurn.isCantSetSchemesInMotion()) {
                AddTurnEffect.createCantSetSchemesInMotionEffect(extraTurn.getCantSetSchemesInMotionSA());
            }
        }
        return nextPlayer;
    }

    public final boolean is(final PhaseType phase0, final Player player0) {
        return phase == phase0 && isPlayerTurn(player0);
    }
    public final boolean is(final PhaseType phase0) {
        return phase == phase0;
    }

    /** The player whose turn follows this player's, passing over the rest of a Two-Headed Giant team (CR 805.4). */
    public final Player nextTurnAfter(final Player p) {
        Player next = game.getNextPlayerAfter(p);
        for (int i = 0; i < game.getRegisteredPlayers().size() && next != null && next != p && p.sharesTurnWith(next); i++) {
            next = game.getNextPlayerAfter(next);
        }
        return next;
    }

    public final Player getNextTurn() {
        if (extraTurns.isEmpty()) {
            return nextTurnAfter(getActualTurnPlayer());
        }
        return extraTurns.peek().getPlayer();
    }

    public final ExtraTurn addExtraTurn(final Player player) {
        Player previous = null;
        // use a stack to handle extra turns, make sure the bottom of the stack restores original turn order
        if (extraTurns.isEmpty()) {
            extraTurns.push(new ExtraTurn(nextTurnAfter(getActualTurnPlayer())));
        } else {
            previous = extraTurns.peek().getPlayer();
        }

        ExtraTurn result = extraTurns.push(new ExtraTurn(player));
        for (final Player p : game.getPlayers()) {
            p.setExtraTurnCount(getExtraTurnForPlayer(p));
        }

        // get all players where the view should be updated
        List<Player> toUpdate = Lists.newArrayList(player);
        if (previous != null) {
            toUpdate.add(previous);
        }
        game.fireEvent(new GameEventPlayerStatsChanged(toUpdate));

        return result;
    }

    /**
     * Add an extra phase between afterPhase and nextPhase
     * @param afterPhase The phase to add extra phase after
     * @param extraPhaseList The list of extra phase(s) to be added
     * @param nextPhase The original next phase following afterPhase, after extra phase the flow will return to this phase
     * @return returns the added ExtraPhase object
     */
    public final ExtraPhase addExtraPhase(final PhaseType afterPhase, final List<PhaseType> extraPhaseList, PhaseType nextPhase) {
        // 500.8. Some effects can add phases to a turn. They do this by adding the phases directly after the specified phase.
        // If multiple extra phases are created after the same phase, the most recently created phase will occur first.
        for (int i = 0; i < extraPhaseList.size(); i++) {
            PhaseType extra = extraPhaseList.get(i);
            if (!extraPhases.containsKey(extra)) {
                extraPhases.put(extra, new Stack<>());
            }
            if (i < extraPhaseList.size() - 1 ) {
                extraPhases.get(extra).push(new ExtraPhase(extraPhaseList.get(i + 1)));
            } else {
                if (extraPhases.containsKey(afterPhase) && !extraPhases.get(afterPhase).isEmpty()) {
                    // Extra phase(s) was inserted already, link to the first step of inserted extra phase(s)
                    extraPhases.get(extra).push(extraPhases.get(afterPhase).pop());
                } else {
                    extraPhases.get(extra).push(new ExtraPhase(nextPhase));
                }
            }
        }
        if (!extraPhases.containsKey(afterPhase)) {
            extraPhases.put(afterPhase, new Stack<>());
        }
        return extraPhases.get(afterPhase).push(new ExtraPhase(extraPhaseList.get(0)));
    }

    public final boolean hasExtraPhaseAfter(final PhaseType afterPhase, final PhaseType extraPhase) {
        final Stack<ExtraPhase> phases = extraPhases.get(afterPhase);
        return phases != null && !phases.isEmpty() && phases.peek().getPhase() == extraPhase;
    }

    public final boolean isFirstCombat() {
        return nCombatsThisTurn == 1;
    }
    public final int getNumCombat() {
        return nCombatsThisTurn;
    }

    public final int getNumUpkeep() {
        return nUpkeepsThisTurn;
    }

    public final boolean isFirstUpkeep() {
        return is(PhaseType.UPKEEP) && nUpkeepsThisTurn == 0;
    }

    public final boolean isFirstUpkeepThisGame() {
        return is(PhaseType.UPKEEP) && nUpkeepsThisGame == 0;
    }

    public final int getNumMain() {
        return nMainsThisTurn;
    }

    public final boolean beforeFirstPostCombatMainEnd() {
        return nMainsThisTurn <= (is(PhaseType.MAIN2) ? 2 : 1);
    }

    public final boolean skippedDeclareBlockers() {
        return skipDamageSteps;
    }

    public final int getNumEndOfTurn() {
        return nEndOfTurnsThisTurn;
    }

    private final static boolean DEBUG_PHASES = false;

    public void setupFirstTurn(Player goesFirst, Runnable startGameHook) {
        if (phase != null) {
            throw new IllegalStateException("Turns already started, call this only once per game");
        }

        setPlayerTurn(goesFirst);
        advanceToNextPhase();
        onPhaseBegin();

        // don't even offer priority, because it's untap of 1st turn now
        givePriorityToPlayer = false;

        if (startGameHook != null) {
            startGameHook.run();
            givePriorityToPlayer = true;
        }
    }

    public void startFirstTurn(Player goesFirst) {
        startFirstTurn(goesFirst, null);
    }
    public void startFirstTurn(Player goesFirst, Runnable startGameHook) {
        setupFirstTurn(goesFirst, startGameHook);
        mainGameLoop();
    }

    public void mainGameLoop() {
        // MAIN GAME LOOP
        while (!game.isGameOver() && game.getAge() != GameStage.RestartedByKarn) {
            mainLoopStep();
        }
    }

    public void mainLoopStep() {
        try {
            runLoopStep();
        } catch (final JudgeInfraction infraction) {
            game.getJudge().rule(infraction);
            // whoever had priority or would have it back may be gone now, and the rest pass all over again
            if (pPlayerPriority.hasLost() && !game.isGameOver()) {
                pPlayerPriority = game.getNextPlayerAfter(pPlayerPriority);
                pFirstPriority = pPlayerPriority;
            } else if (pFirstPriority.hasLost()) {
                pFirstPriority = pPlayerPriority;
            }
        }
    }

    private void runLoopStep() {
        if (givePriorityToPlayer) {
            if (DEBUG_PHASES) {
                sw.start();
            }

            List<SpellAbility> chosenSa = null;

            int loopCount = 0;
            do {
                // Noyd, Keeper of the Void: real-time timers are checked when a player would receive priority
                game.getAction().checkRealTimeTimers();
                if (checkStateBasedEffects()) {
                    // state-based effects check could lead to game over
                    return;
                }
                if (pPlayerPriority.hasLost()) {
                    // CR 800.4a If the player who left the game had priority at the time they left,
                    // priority passes to the next player in turn order who's still in the game.
                    break;
                }
                if (getTableLink() != null) {
                    getTableLink().beforePriority(pPlayerPriority);
                }
                // CR 117.3 A player receives priority once state-based actions are done, and again after each thing they do
                game.fireEvent(new GameEventPlayerPriority(PlayerView.get(playerTurn), phase, PlayerView.get(getPriorityPlayer())));
                game.stashGameState();
                if (game.getJudge() != null && !pPlayerPriority.getController().isAI()) {
                    game.getJudge().checkpoint();
                }

                final long priorityStart = System.nanoTime();
                chosenSa = pPlayerPriority.getController().chooseSpellAbilityToPlay();
                // Blue Screen of Death: real time a player holds priority during their own turn
                if (pPlayerPriority.equals(playerTurn)) {
                    pPlayerPriority.addPriorityNanosThisTurn(System.nanoTime() - priorityStart);
                }

                if (chosenSa == null) {
                    if (game.getJudge() != null && !pPlayerPriority.getController().isAI()) {
                        game.getJudge().checkPass(pPlayerPriority);
                    }
                    break; // that means 'I pass'
                }

                // An opponent (AI or remote human) acted: the player now knows something, so no undo past this point
                if (!game.getUndoManager().isOwner(pPlayerPriority)) {
                    game.getUndoManager().barrier("Opponent acted");
                }

                if (DEBUG_PHASES) {
                    System.out.print("... " + pPlayerPriority + " plays " + chosenSa);
                }

                boolean rollback = false;
                boolean acted = false;
                for (SpellAbility sa : chosenSa) {
                    Card saHost = sa.getHostCard();
                    final Zone originZone = saHost.getZone();
                    final CardZoneTable triggerList = new CardZoneTable(game.getLastStateBattlefield(), game.getLastStateGraveyard());

                    if (game.getJudge() != null && !pPlayerPriority.getController().isAI()) {
                        game.getJudge().checkPlay(pPlayerPriority, sa);
                    }
                    if (pPlayerPriority.getController().playChosenSpellAbility(sa)) {
                        // 117.3c If a player has priority when they cast a spell, activate an ability, [play a land]
                        // that player receives priority afterward.
                        pFirstPriority = pPlayerPriority; // all opponents have to pass before stack is allowed to resolve
                        acted = true;
                        if (getTableLink() != null && pPlayerPriority.getController().isAI()) {
                            getTableLink().afterAiAction();
                        }
                    } else if (game.EXPERIMENTAL_RESTORE_SNAPSHOT) {
                        rollback = true;
                    }

                    saHost = game.getCardState(saHost);
                    final Zone currentZone = saHost.getZone();

                    // Need to check if Zone did change
                    if (currentZone != null && originZone != null && !currentZone.equals(originZone) && (sa.isSpell() || sa.isLandAbility())) {
                        // currently there can be only one Spell put on the Stack at once, or Land Abilities be played
                        triggerList.put(originZone.getZoneType(), currentZone.getZoneType(), saHost);
                        triggerList.triggerChangesZoneAll(game, sa);
                    }
                }
                if (acted && pPlayerPriority.isOnGiantTeam()) {
                    // CR 805.5: teams have priority, so the acting player's whole team gets it back, from its first player
                    setPriority(pPlayerPriority.getGiantTeam().getFirst());
                    updatePriorityForView();
                }
                // Don't copy last state if we're in the middle of rolling back a spell...
                if (!rollback) {
                    game.copyLastState();
                }
                loopCount++;
            } while (loopCount < 999 || !pPlayerPriority.getController().isAI());

            if (loopCount >= 999 && pPlayerPriority.getController().isAI()) {
                aiLog.warn("AI looped too much with: " + chosenSa);
            }

            if (DEBUG_PHASES) {
                sw.stop();
                System.out.print("... passed in " + sw.getTime()/1000f + " s\n");
                System.out.println("\t\tStack: " + game.getStack());
                sw.reset();
            }
        }
        else if (DEBUG_PHASES) {
            System.out.print(" >> (no priority given to " + getPriorityPlayer() + ")\n");
        }

        Player nextPlayer = game.getNextPlayerAfter(getPriorityPlayer());

        if (game.isGameOver() || nextPlayer == null) {
            // conceded?
            return;
        }

        if (DEBUG_PHASES) {
            System.out.println(TextUtil.concatWithSpace(playerTurn.toString(),TextUtil.addSuffix(phase.toString(),":"), pPlayerPriority.toString(),"is active, previous was", nextPlayer.toString()));
        }
        boolean nobodyPassed = false;
        if (pFirstPriority.hasLost()) {
            // a player who left never receives priority again, so their successor takes their place as first
            pFirstPriority = game.getNextPlayerAfter(pFirstPriority);
            // if the holder left too and nobody between them remains, no player still in the game has passed
            nobodyPassed = pPlayerPriority.hasLost() && pFirstPriority == nextPlayer;
        }
        if (pFirstPriority == nextPlayer && !nobodyPassed) {
            // what's next can ask a human something: their decision shouldn't undo this much of the game
            if (game.getJudge() != null) {
                game.getJudge().checkpoint();
            }
            final boolean priorityWasGiven = givePriorityToPlayer;
            if (game.getStack().isEmpty() || !priorityWasGiven) {
                if (playerTurn.hasLost()) {
                    setPriority(game.getNextPlayerAfter(playerTurn));
                } else {
                    setPriority(playerTurn);
                }

                givePriorityToPlayer = true;
                onPhaseEnd(priorityWasGiven);
                advanceToNextPhase();
                onPhaseBegin();
            }
            else if (!game.getStack().hasSimultaneousStackEntries()) {
                if (getTableLink() != null) {
                    getTableLink().resolveTop();
                } else {
                    game.getStack().resolveStack();
                }
            }
        } else {
            pPlayerPriority = nextPlayer;
        }

        // If ever the karn's ultimate resolved
        if (game.getAge() == GameStage.RestartedByKarn) {
            setPhase(null);
            game.updatePhaseForView();
            game.fireEvent(new GameEventGameRestarted(PlayerView.get(playerTurn)));
            return;
        }

        updatePriorityForView();
    }

    private void updatePriorityForView() {
        for (final Player p : game.getPlayers()) {
            p.setHasPriority(getPriorityPlayer() == p);
        }
    }

    private boolean checkStateBasedEffects() {
        final Set<Card> allAffectedCards = new HashSet<>();
        do {
            // CR 704.3 Whenever a player would get priority, the game checks ... for state-based actions,
            game.getAction().checkStateEffects(false, allAffectedCards);
            if (game.isGameOver()) {
                // state-based effects check could lead to game over
                return true;
            }
        } while (game.getStack().addAllTriggeredAbilitiesToStack()); //loop so long as something was added to stack

        if (game.getStack().isEmpty()) {
            game.getStack().clearTriggerRepeats();
        }

        if (!allAffectedCards.isEmpty()) {
            game.fireEvent(new GameEventCardStatsChanged(allAffectedCards));
            // Update flashback views after static abilities have been recalculated,
            // so play-from-zone abilities (e.g. Bolas's Citadel) are reflected
            game.getPlayers().forEach(Player::updateFlashbackForView);
        }
        return false;
    }

    public final boolean devAdvanceToPhase(PhaseType targetPhase) {
        return devAdvanceToPhase(targetPhase, null);
    }

    /**
     * For AI simulation on a copy of the game that is in the declare attackers step: runs the declaration again (the
     * attacking player's controller is asked, attackers tap, attack triggers fire), after the caller has cleared the
     * attackers of the copied combat.
     */
    public final void devDeclareAttackers() {
        declareAttackersTurnBasedAction();
    }

    /**
     * For AI simulation on a copy of the game: plays on from the current phase through the end of this turn into the
     * given phase of the next turn (upkeep, draw step and so on all really happen, so the next player draws their
     * card). Like {@link #devAdvanceToPhase(PhaseType, Runnable)} it does not hand out priority.
     *
     * @return false if the game ended, state based effects ended it, or the turn order is reversed (not simulated)
     */
    public final boolean devAdvanceThroughTurnEnd(PhaseType targetPhase, Runnable resolver) {
        if (playerTurn.isPhasesReversed()) {
            return false;
        }
        final int startTurn = turn;
        int guard = 0;
        while (turn == startTurn || phase.isBefore(targetPhase, false)) {
            if (++guard > 60 || game.isGameOver() || checkStateBasedEffects()) {
                return false;
            }
            if (resolver != null) {
                resolver.run();
            }
            onPhaseEnd();
            // ending a phase (end of turn effects, cleanup) can put triggers on the stack: they must be gone before the next one
            for (int i = 0; resolver != null && i < 3 && !game.getStack().isEmpty() && !game.isGameOver(); i++) {
                resolver.run();
            }
            advanceToNextPhase();
            onPhaseBegin();
        }
        checkStateBasedEffects();
        return !game.isGameOver();
    }
    public final boolean devAdvanceToPhase(PhaseType targetPhase, Runnable resolver) {
        boolean isTopsy = playerTurn.isPhasesReversed();
        while (phase.isBefore(targetPhase, isTopsy)) {
            if (checkStateBasedEffects()) {
                return false;
            }
            if (resolver != null) {
                resolver.run();
                if (game.isGameOver()) {
                    // resolving the stack ended the game, leaving effects on it that nothing will ever resolve
                    return false;
                }
            }
            onPhaseEnd();
            advanceToNextPhase();
            onPhaseBegin();
        }
        checkStateBasedEffects();
        return true;
    }

    // this is a hack for the setup game state mode, do not use outside of devSetupGameState code
    // as it avoids calling any of the phase effects that may be necessary in a less enforced context
    public final void devModeSet(final PhaseType phase0, final Player player0, boolean endCombat, int cturn) {
        phaseStolenFrom = null;
        stolenPhaseSteps = null;
        upkeepSwitched = false;
        if (phase0 != null) {
            setPhase(phase0);
        }
        if (player0 != null) {
            setPlayerTurn(player0);
        }
        turn = cturn;

        game.fireEvent(new GameEventTurnPhase(playerTurn, phase, "dev"));
        if (endCombat) {
            endCombat(); // not-null can be created only when declare attackers phase begins
        }
    }
    public final void devModeSet(final PhaseType phase0, final Player player0) {
        devModeSet(phase0, player0, true, 1);
    }

    public final void devModeSet(final PhaseType phase0, final Player player0, int cturn) {
        devModeSet(phase0, player0, true, cturn);
    }

    public final void devModeSet(final PhaseType phase0, final Player player0, boolean endCombat) {
        devModeSet(phase0, player0, endCombat, 0);
    }

    public final void endCombatPhaseByEffect() {
        endCombat();
        game.getAction().checkStateEffects(true);
        setPhase(PhaseType.COMBAT_END);
        advanceToNextPhase();
    }

    public final void endTurnByEffect() {
        extraPhases.clear();
        endStolenPhase();
        setPhase(PhaseType.CLEANUP);
        // the cleanup step is still the ending phase, so a stolen ending phase begins here instead
        beginStolenPhase();
        game.fireEvent(new GameEventTurnPhase(playerTurn, phase, ""));
        onPhaseBegin();
    }

    public int getPlanarDiceSpecialActionThisTurn() {
        return planarDiceSpecialActionThisTurn;
    }
    public void incPlanarDiceSpecialActionThisTurn() {
        planarDiceSpecialActionThisTurn++;
    }

    public String debugPrintState(boolean hasPriority) {
        return String.format("%s's %s [%sP] %s", playerTurn, phase.nameForUi, hasPriority ? "+" : "-", getPriorityPlayer());
    }

    // just to avoid exposing variable to outer classes
    public void onStackResolved() {
        givePriorityToPlayer = true;
    }

    /** Whether this turn's start was kept, so the turn can be restarted. */
    public boolean canRestartTurn() {
        return turnStart != null;
    }

    /** Do-Over: the turn restarts once the spell finishes resolving, with that card in exile. */
    public void requestTurnRestart(final Card exiled) {
        pendingRestart = exiled;
    }

    /** Restarts the turn if a resolving spell asked to (called once the stack has finished resolving it). */
    public void runPendingTurnRestart() {
        final Card exiled = pendingRestart;
        if (exiled == null) {
            return;
        }
        pendingRestart = null;
        if (turnStart == null) {
            // the turn's start wasn't kept (the game had no card that could restart a turn until now)
            game.getGameLog().add(GameLogEntryType.STACK_RESOLVE, "The turn can't be restarted: how it began wasn't recorded.");
            if (!exiled.isCopiedSpell() && !exiled.isToken()) {
                game.getAction().exile(game.getCardState(exiled), null, null);
            }
            return;
        }
        turnStart.restore(game, exiled);
        game.getGameLog().add(GameLogEntryType.TURN, "The turn restarts (" + exiled.getName() + ").");
        advanceToNextPhase();
        onPhaseBegin();
    }

    public void endCombat() {
        game.getEndOfCombat().executeUntil();
        game.getEndOfCombat().executeUntilEndOfPhase(playerTurn);
        if (inCombat()) {
            combat.endCombat();
            combat = null;
        }
        // Over My Dead Bodies: the graveyard creatures go back to being just dead
        game.getAction().dismissGraveyardCombatants(CardLists.filter(game.getCardsIn(ZoneType.Battlefield),
                GameAction::isAlsoInGraveyard));
        game.updateCombatForView();
    }

    public void setCombat(Combat combat) {
        this.combat = combat;
    }

    /**
     * returns the continuous extra turn count
     * @param p
     * @return int
     */
    public int getExtraTurnForPlayer(final Player p) {
        if (this.extraTurns.isEmpty() || this.extraTurns.size() < 2) {
            return 0;
        }

        int count = 0;
        // skip the first element
        for (final ExtraTurn et : extraTurns.subList(1, extraTurns.size())) {
            if (!et.getPlayer().equals(p)) {
                break;
            }
            count += 1;
        }
        return count;
    }

    /**
     * Steal a phase from the victim's next turn (Clocknapper): as that phase begins, the thief becomes the
     * active player until it ends. A later steal of the same phase from the same turn replaces an earlier one.
     */
    public final void stealPhase(final Player thief, final Player victim, final String phaseName) {
        final int idx = STEALABLE_PHASE_NAMES.indexOf(phaseName);
        if (idx < 0) {
            throw new IllegalArgumentException("Unknown phase to steal: " + phaseName);
        }
        final int victimTurn = victim.getTurn() + 1;
        stolenPhases.removeIf(s -> s.victim().equals(victim) && s.victimTurn() == victimTurn && s.phaseIndex() == idx);
        stolenPhases.add(new StolenPhase(thief, victim, victimTurn, idx));
    }

    /** Whose turn it really is - differs from {@link #getPlayerTurn()} only during a stolen phase. */
    public final Player getActualTurnPlayer() {
        return phaseStolenFrom != null ? phaseStolenFrom : playerTurn;
    }

    public final boolean isPhaseStolen() {
        return phaseStolenFrom != null;
    }

    private void beginStolenPhase() {
        if (phaseStolenFrom != null || stolenPhases.isEmpty() || playerTurn == null) {
            return;
        }
        StolenPhase steal = null;
        for (StolenPhase s : stolenPhases) {
            if (s.victim().equals(playerTurn) && s.victimTurn() == playerTurn.getTurn()
                    && STEALABLE_PHASES.get(s.phaseIndex()).contains(phase)) {
                steal = s;
            }
        }
        if (steal == null) {
            return;
        }
        stolenPhases.remove(steal);
        if (!steal.thief().isInGame() || steal.thief().equals(playerTurn)) {
            return;
        }
        phaseStolenFrom = playerTurn;
        stolenPhaseSteps = STEALABLE_PHASES.get(steal.phaseIndex());
        setPlayerTurn(steal.thief());
        game.getGameLog().add(GameLogEntryType.PHASE, steal.thief() + " steals " + phaseStolenFrom + "'s "
                + stolenPhaseLabel(steal.phaseIndex()) + ".");
    }

    /**
     * Throat Wolf: as a combat phase ends that was its active player's first this turn, each Throat Wolf an opponent of
     * that player controls adds a combat phase right after it for its controller. Added in reverse turn order from the
     * player whose turn it is, so the nearest player's comes first (500.8: the most recently added happens first),
     * which gives its rulings' order when several players have one.
     */
    private void addCombatsAfterOpponentsFirst() {
        final Player combatPlayer = playerTurn;
        if (combatPlayer == null || combatsAsActiveThisTurn.getOrDefault(combatPlayer, 0) != 1) {
            return;
        }
        final List<Player> order = Lists.newArrayList(game.getPlayersInTurnOrder(getActualTurnPlayer()));
        java.util.Collections.reverse(order);
        for (final Player p : order) {
            if (!p.isOpponentOf(combatPlayer)) {
                continue;
            }
            for (final Card wolf : p.getCardsIn(ZoneType.Battlefield)) {
                for (final forge.game.staticability.StaticAbility st : wolf.getStaticAbilities()) {
                    if (st.checkConditions(forge.game.staticability.StaticAbilityMode.CombatAfterOpponentsFirst)) {
                        final ExtraPhase added = addExtraPhase(PhaseType.COMBAT_END, PhaseType.PHASE_GROUPS.get(2),
                                PhaseType.getNext(PhaseType.COMBAT_END, combatPlayer.isPhasesReversed()));
                        added.setOwner(p, wolf);
                    }
                }
            }
        }
    }

    /**
     * Aggressive: as the active player's first combat phase of their own turn ends, if they control a creature with
     * aggressive then, they get one more combat phase right after it (its rulings: one, however many have it, and
     * gaining one later in the turn is too late). Added after the Throat Wolves' so it happens first.
     */
    private void addAggressiveCombat() {
        final Player p = playerTurn;
        if (p == null || phaseStolenFrom != null || combatsAsActiveThisTurn.getOrDefault(p, 0) != 1
                || !p.getCreaturesInPlay().anyMatch(c -> c.hasKeyword(Keyword.AGGRESSIVE))) {
            return;
        }
        addExtraPhase(PhaseType.COMBAT_END, PhaseType.PHASE_GROUPS.get(2),
                PhaseType.getNext(PhaseType.COMBAT_END, p.isPhasesReversed())).setAggressive(true);
        game.getGameLog().add(GameLogEntryType.PHASE, p + " gets an aggressive combat phase.");
    }

    /** During an aggressive combat phase only creatures with aggressive can attack. */
    public final boolean isAggressiveCombat() {
        return aggressiveCombat;
    }

    /** A combat phase a Throat Wolf added: its controller is the active and attacking player until it ends. */
    private void beginOwnedCombat(final ExtraPhase extra) {
        final Player owner = extra.getOwner();
        if (!owner.isInGame() || owner.equals(playerTurn)) {
            return;
        }
        phaseStolenFrom = playerTurn;
        stolenPhaseSteps = STEALABLE_PHASES.get(2);
        setPlayerTurn(owner);
        onlyAttacker = extra.getOnlyAttacker();
        game.getGameLog().add(GameLogEntryType.PHASE, owner + " has a combat phase during " + phaseStolenFrom + "'s turn ("
                + extra.getOnlyAttacker() + ").");
    }

    /** During a combat phase a Throat Wolf added, the only creature that can attack - otherwise null. */
    public final Card getOnlyAttacker() {
        return onlyAttacker;
    }

    /**
     * Chronobot: whose upkeep this is, following the turn player's upkeep through each switch in timestamp order
     * (the same pair switching twice switches back). Settled as the step begins, so a Chronobot entering or leaving
     * during an upkeep doesn't change that one (its rulings). Its player is the active player until it ends.
     */
    private void beginSwitchedUpkeep() {
        if (phase != PhaseType.UPKEEP || phaseStolenFrom != null || playerTurn == null) {
            return;
        }
        final List<StaticAbility> switches = Lists.newArrayList();
        for (final Card c : game.getCardsIn(ZoneType.Command)) {
            for (final StaticAbility st : c.getStaticAbilities()) {
                if (st.checkConditions(StaticAbilityMode.SwitchUpkeep)) {
                    switches.add(st);
                }
            }
        }
        switches.sort(java.util.Comparator.comparingLong(st -> st.getHostCard().getLayerTimestamp()));
        Player owner = playerTurn;
        for (final StaticAbility st : switches) {
            final Player you = st.getHostCard().getController();
            final Player other = Iterables.getFirst(Iterables.filter(st.getHostCard().getRemembered(), Player.class), null);
            if (other == null) {
                continue;
            }
            if (owner.equals(you)) {
                owner = other;
            } else if (owner.equals(other)) {
                owner = you;
            }
        }
        if (owner.equals(playerTurn) || !owner.isInGame()) {
            return;
        }
        phaseStolenFrom = playerTurn;
        stolenPhaseSteps = List.of(PhaseType.UPKEEP);
        upkeepSwitched = true;
        setPlayerTurn(owner);
        game.getGameLog().add(GameLogEntryType.PHASE, owner + " takes their upkeep during " + phaseStolenFrom + "'s turn.");
    }

    private void endStolenPhase() {
        onlyAttacker = null;
        upkeepSwitched = false;
        if (phaseStolenFrom == null) {
            return;
        }
        final Player victim = phaseStolenFrom;
        phaseStolenFrom = null;
        stolenPhaseSteps = null;
        setPlayerTurn(victim);
    }

    private void expireStolenPhases(final Player endingTurn) {
        stolenPhases.removeIf(s -> !s.victim().isInGame() || s.victimTurn() < s.victim().getTurn()
                || (s.victim().equals(endingTurn) && s.victimTurn() == endingTurn.getTurn()));
    }

    public static String stolenPhaseLabel(final int idx) {
        return switch (idx) {
            case 0 -> "beginning phase";
            case 1 -> "first main phase";
            case 2 -> "combat phase";
            case 3 -> "postcombat main phase";
            default -> "ending phase";
        };
    }

    /** For game copies (AI simulation, snapshots): carry over pending and in-progress steals. */
    public final void copyStolenPhasesFrom(final PhaseHandler from, final java.util.function.Function<Player, Player> map) {
        if (from == this) {
            return;
        }
        stolenPhases.clear();
        for (StolenPhase s : from.stolenPhases) {
            stolenPhases.add(new StolenPhase(map.apply(s.thief()), map.apply(s.victim()), s.victimTurn(), s.phaseIndex()));
        }
        phaseStolenFrom = from.phaseStolenFrom == null ? null : map.apply(from.phaseStolenFrom);
        stolenPhaseSteps = from.stolenPhaseSteps;
        upkeepSwitched = from.upkeepSwitched;
    }

    private void handleMultiplayerEffects() {
        // CR 800.4m When a player leaves the game, any continuous effects with durations that last until that
        // player’s next turn or until a specific point in that turn will last until that turn would have begun
        int oldPlayerIdx = game.getRegisteredPlayers().indexOf(playerPreviousTurn);
        final int playerIdx = game.getRegisteredPlayers().indexOf(playerTurn);
        final int direction = game.getTurnOrder().getShift();
        while (oldPlayerIdx != playerIdx) {
            oldPlayerIdx += direction;
            if (oldPlayerIdx < 0) {
                oldPlayerIdx = game.getRegisteredPlayers().size() - 1;
            } else if (oldPlayerIdx > game.getRegisteredPlayers().size() - 1) {
                oldPlayerIdx = 0;
            }
            Player p = game.getRegisteredPlayers().get(oldPlayerIdx);
            if (p.hasLost()) {
                // CR 702.26n
                Untap.doPhasing(p);

                game.getUntap().executeUntil(p);
                game.getUpkeep().executeUntil(p);
                game.getUpkeep().executeUntilEndOfPhase(p);
                game.getEndOfCombat().executeUntilEndOfPhase(p);
                game.getEndOfTurn().executeUntil(p);
                game.getEndOfTurn().executeUntilEndOfPhase(p);
                game.getCleanup().executeUntil(p);
            }
        }
    }
}
