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
package forge.game;

import forge.LobbyPlayer;
import forge.deck.Deck;
import com.google.common.collect.ArrayListMultimap;
import com.google.common.collect.HashBasedTable;
import com.google.common.collect.Lists;
import com.google.common.collect.Maps;
import com.google.common.collect.Multimap;
import com.google.common.collect.Sets;
import com.google.common.collect.Table;
import com.google.common.eventbus.EventBus;
import forge.GameCommand;
import forge.card.CardRarity;
import forge.card.CardStateName;
import forge.game.ability.AbilityKey;
import forge.game.card.*;
import forge.game.combat.Combat;
import forge.game.event.Event;
import forge.game.event.GameEventDayTimeChanged;
import forge.game.event.GameEventAddLog;
import forge.game.event.GameEventGameOutcome;
import forge.game.event.GameEventPlayerAdded;
import forge.game.phase.Phase;
import forge.game.phase.PhaseHandler;
import forge.game.phase.PhaseType;
import forge.game.phase.Untap;
import forge.game.player.*;
import forge.game.replacement.ReplacementHandler;
import forge.game.spellability.SpellAbility;
import forge.game.spellability.SpellAbilityStackInstance;
import forge.game.staticability.StaticAbility;
import forge.game.staticability.StaticAbilityCantChangeDayTime;
import forge.game.staticability.StaticAbilityMode;
import forge.game.trigger.TriggerHandler;
import forge.game.trigger.TriggerType;
import forge.game.undo.UndoManager;
import forge.game.zone.*;
import forge.trackable.Tracker;
import forge.util.*;
import forge.util.collect.FCollection;
import org.apache.commons.lang3.tuple.Pair;
import org.tinylog.Logger;
import org.tinylog.TaggedLogger;

import java.util.*;
import java.util.function.Predicate;

/**
 * Represents the state of a <i>single game</i>, a new instance is created for each game.
 */
public class Game {

    private static final TaggedLogger netLog = Logger.tag("NETWORK");

    private static int maxId = 0;
    private static int nextId() { return ++maxId; }

    private boolean noGUIUser;

    /** The ID. */
    private int id;
    private final GameRules rules;
    private final PlayerCollection allPlayers = new PlayerCollection();
    private final PlayerCollection ingamePlayers = new PlayerCollection();
    // CR 805/810: teams playing under Two-Headed Giant rules - every team in a Two-Headed Giant game, or the one
    // team Better Than One makes of "your side of the game" (Unstable FAQ) while everyone else plays on as before
    private final Set<Integer> giantTeams = Sets.newHashSet();
    // Dandan: the zone types every player shares one of
    private final Set<ZoneType> sharedZones = EnumSet.noneOf(ZoneType.class);
    // Judge Tower: null in any other game
    private forge.game.judgetower.Judge judge = null;
    private final PlayerCollection lostPlayers = new PlayerCollection();
    private GameEntityViewMap<Player, PlayerView> playerCache = new GameEntityViewMap<Player, PlayerView>();

    private List<Card> activePlanes = null;

    public final Untap untap;
    public final Phase upkeep;
    public final Phase beginOfCombat;
    public final Phase endOfCombat;
    public final Phase endOfTurn;
    public final Phase cleanup;

    // to execute commands for "current" phase each time state based action is checked
    public final List<GameCommand> sbaCheckedCommandList;
    public final MagicStack stack;
    public final CostPaymentStack costPaymentStack = new CostPaymentStack();
    private final PhaseHandler phaseHandler;
    private final StaticEffects staticEffects = new StaticEffects();
    private final TriggerHandler triggerHandler = new TriggerHandler(this);
    private final ReplacementHandler replacementHandler = new ReplacementHandler(this);
    private final EventBus events = new EventBus("game events");
    private final GameLog gameLog = new GameLog();

    private final Zone stackZone = new Zone(ZoneType.Stack, this);
    public int AI_TIMEOUT = 5;
    // Whether heuristic AI players may refine their main phase choices with flat Monte Carlo rollouts.
    // False here on purpose: it is really set by the Match/Preferences (MATCH_AI_FLAT_MONTE_CARLO, default true),
    // and games copied for AI simulation never inherit it, so rollouts cannot recurse into themselves.
    public boolean AI_FLAT_MONTE_CARLO = false;
    // Whether Monte Carlo may use its maximum strength settings (bigger budgets, more lines and samples). Set by the
    // Match when it runs on a desktop; mobile ports keep the conservative profile values. Never inherited by copies.
    public boolean AI_FLAT_MONTE_CARLO_MAX = false;
    // Whether Monte Carlo uses the phone/tablet settings: attack search and a cheap look at the opponent's next turn on
    // top of the conservative profile values. Set by the Match on mobile ports; ignored when MAX is on. Never inherited.
    public boolean AI_FLAT_MONTE_CARLO_LITE = false;

    public boolean EXPERIMENTAL_RESTORE_SNAPSHOT = false;

    // True for the games the AI copies to play out its choices (rollouts): nothing that only matters for the real
    // game (like taking a snapshot to roll an AI cast back) has to be done there.
    private boolean simulationCopy = false;
    public boolean isSimulationCopy() {
        return simulationCopy;
    }
    public void markAsSimulationCopy() {
        simulationCopy = true;
    }
    // While this is false here, its really set by the Match/Preferences

    // If this merges with LKI In the future, it will need to change forms
    private GameSnapshot previousGameState = null;
    private CardCollection lastStateBattlefield = new CardCollection();
    private CardCollection lastStateGraveyard = new CardCollection();

    private CardZoneTable untilHostLeavesPlayTriggerList = new CardZoneTable();

    private Table<CounterType, Player, List<Pair<Card, Integer>>> countersAddedThisTurn = HashBasedTable.create();
    private Multimap<CounterType, Pair<GameEntity, Integer>> countersRemovedThisTurn = ArrayListMultimap.create();

    private List<Card> leftBattlefieldThisTurn = Lists.newArrayList();
    private List<Card> leftGraveyardThisTurn = Lists.newArrayList();

    private FCollection<CardDamageHistory> globalDamageHistory = new FCollection<>();
    private IdentityHashMap<Pair<Integer, Boolean>, Pair<Card, GameEntity>> damageThisTurnLKI = new IdentityHashMap<>();

    private Map<Player, Card> topLibsCast = Maps.newHashMap();
    private Map<Card, Integer> facedownWhileCasting = Maps.newHashMap();

    private Player initiative;
    private Player monarch;
    private Player headChef;
    private Player monarchBeginTurn;
    private Player startingPlayer;

    // Grand Marshal Macie: the "until end of turn" effects not yet ended
    private final List<PausableUntil> pausableUntils = new java.util.ArrayList<>();

    // Backsies: while set, every counter is treated as a counter of this type
    private forge.game.card.CounterType countersTreatedAs = null;

    public forge.game.card.CounterType getCountersTreatedAs() {
        return countersTreatedAs;
    }

    public void setCountersTreatedAs(final forge.game.card.CounterType type) {
        countersTreatedAs = type;
    }

    public List<PausableUntil> getPausableUntils() {
        return java.util.Collections.unmodifiableList(pausableUntils);
    }

    public void addPausableUntil(final PausableUntil p) {
        pausableUntils.add(p);
    }

    public void removePausableUntil(final PausableUntil p) {
        pausableUntils.remove(p);
    }

    private Direction turnOrder = Direction.getDefaultDirection();

    private Boolean daytime = null;

    private int numPiledGuessedSA;

    // Look at Me, I'm R&D: every instance of one number becomes another, everywhere a number is
    // printed - rules text, mana cost, power, toughness, collector number. Rather than rewriting
    // card text, the swap is applied wherever a number is read, which is a handful of places and
    // keeps every card's script untouched. Per the rulings this replaces whole numbers, not digits,
    // so 20 is unaffected by a 2 -> 3 swap.
    // Both numbers are held in halves so a fraction can be chosen, as the rulings allow: 1 is 2,
    // 1/2 is 1, -1/2 is -1. Whole and half numbers are then the same kind of thing to compare.
    private Integer numberChangeFrom = null;
    private int numberChangeTo = 0;

    public void setNumberChange(final Integer fromHalves, final int toHalves) {
        numberChangeFrom = fromHalves;
        numberChangeTo = toHalves;
    }
    public boolean hasNumberChange() {
        return numberChangeFrom != null;
    }
    public Integer getNumberChangeFrom() {
        return numberChangeFrom;
    }
    public int getNumberChangeTo() {
        return numberChangeTo;
    }

    /** Apply the active number change to a printed number counted in halves. */
    public int changeHalves(final int printedHalves) {
        return numberChangeFrom != null && numberChangeFrom == printedHalves ? numberChangeTo : printedHalves;
    }
    /** Apply the active number change to a whole printed number, rounding a fractional result down. */
    public int changeNumber(final int printed) {
        return Math.floorDiv(changeHalves(printed * 2), 2);
    }
    /** True when swapping this whole printed number leaves a leftover half, e.g. 3 becoming 2 1/2. */
    public boolean changeLeavesHalf(final int printed) {
        return Math.floorMod(changeHalves(printed * 2), 2) != 0;
    }

    /**
     * Rewrite displayed rules text so the swap is visible, not just mechanical. A fractional printed
     * number never appears in real card text, so only a whole one is worth substituting.
     */
    public String applyNumberChangeToText(final String text) {
        if (numberChangeFrom == null || text == null || text.isEmpty()
                || Math.floorMod(numberChangeFrom, 2) != 0) {
            return text;
        }
        final int from = numberChangeFrom / 2;
        final int whole = Math.floorDiv(numberChangeTo, 2);
        final String to = Math.floorMod(numberChangeTo, 2) == 0 ? String.valueOf(whole)
                : (whole == -1 ? "-½" : (whole == 0 ? "½" : whole + "½"));
        // whole numbers only, so a 2 -> 3 swap leaves 20 and 12 alone
        return text.replaceAll("(?<![\\w/½])" + from + "(?![\\w/½])", to);
    }

    private long timestamp = 0;
    public final GameAction action;
    private final Match match;
    private GameStage age = GameStage.BeforeMulligan;
    private GameOutcome outcome;
    private DrawOffer drawOffer;

    private final Game maingame;
    private final GameView view;
    private final Tracker tracker = new Tracker();
    private final UndoManager undoManager = new UndoManager();

    /**
     * Gets the id.
     *
     * @return the id
     */
    public int getId() {
        return this.id;
    }

    // Tug of War: what a subgame does once mulligans are done, given its starting player
    private java.util.function.Consumer<Player> afterMulligans = null;

    public java.util.function.Consumer<Player> getAfterMulligans() {
        return afterMulligans;
    }

    public void setAfterMulligans(final java.util.function.Consumer<Player> run) {
        afterMulligans = run;
    }

    public Player getStartingPlayer() {
        return startingPlayer;
    }
    public void setStartingPlayer(final Player p) {
        startingPlayer = p;
    }

    public DrawOffer getDrawOffer() {
        return drawOffer;
    }
    public void setDrawOffer(final DrawOffer drawOffer) {
        this.drawOffer = drawOffer;
    }

    public Player getMonarch() {
        return monarch;
    }
    public void setMonarch(final Player p) {
        monarch = p;
    }

    /** Ms. Bumbleflower, No Longer Kind: like the monarch, but with Food. */
    public Player getHeadChef() {
        return headChef;
    }
    public void setHeadChef(final Player p) {
        headChef = p;
    }

    public Player getMonarchBeginTurn() {
        return monarchBeginTurn;
    }
    public void setMonarchBeginTurn(Player monarchBeginTurn) {
        this.monarchBeginTurn = monarchBeginTurn;
    }

    public Player getHasInitiative() {
        return initiative;
    }
    public void setHasInitiative(final Player p) {
        initiative = p;
    }

    public CardZoneTable getUntilHostLeavesPlayTriggerList() {
        return untilHostLeavesPlayTriggerList;
    }

    public CardCollectionView getLastStateBattlefield() {
        return lastStateBattlefield;
    }
    public CardCollectionView getLastStateGraveyard() {
        return lastStateGraveyard;
    }

    public UndoManager getUndoManager() {
        return undoManager;
    }

    public void stashGameState() {
        // Take a snapshot of the current state to restore to previous state
        if (EXPERIMENTAL_RESTORE_SNAPSHOT) {
            previousGameState = new GameSnapshot(this);
            previousGameState.makeCopy();
        }
    }

    public boolean restoreGameState() {
        // Restore game state snapshot
        if (previousGameState == null || !EXPERIMENTAL_RESTORE_SNAPSHOT) {
            return false;
        }

        previousGameState.restoreGameState(this);
        return true;
    }

    public void copyLastState() {
        lastStateBattlefield.clear();
        lastStateGraveyard.clear();
        Map<Integer, Card> cachedMap = Maps.newHashMap();
        for (final Player p : getPlayers()) {
            lastStateBattlefield.addAll(p.getZone(ZoneType.Battlefield).getLKICopy(cachedMap));
            lastStateGraveyard.addAll(p.getZone(ZoneType.Graveyard).getLKICopy(cachedMap));
        }
    }

    public CardCollectionView copyLastState(ZoneType type) {
        final CardCollection result = new CardCollection(0);
        final Map<Integer, Card> cachedMap = Maps.newHashMap();
        for (final Player p : getPlayers()) {
            // the LKI copies of different players' cards are distinct: no duplicate check needed
            result.addAllUnique(p.getZone(type).getLKICopy(cachedMap).getCards());
        }
        return result;
    }


    public CardCollectionView copyLastStateBattlefield() {
        return copyLastState(ZoneType.Battlefield);
    }

    public CardCollectionView copyLastStateGraveyard() {
        return copyLastState(ZoneType.Graveyard);
    }

    public void updateLastStateForCard(Card c) {
        if (c == null || c.getZone() == null) {
            return;
        }

        ZoneType zone = c.getZone().getZoneType();
        CardCollection lookup = zone.equals(ZoneType.Battlefield) ? lastStateBattlefield
                : zone.equals(ZoneType.Graveyard) ? lastStateGraveyard
                : null;

        if (lookup != null) {
            lastStateBattlefield.remove(c);
            lastStateGraveyard.remove(c);
            lookup.add(CardCopyService.getLKICopy(c));
        }
    }

    public Player getPlayer(PlayerView playerView) {
        return playerCache.get(playerView);
    }

    public Player getPlayer(int id) {
        for (Player p : allPlayers) {
            if (p.getId() == id) {
                return p;
            }
        }
        return null;
    }

    // methods that deal with saving, retrieving and clearing LKI information about cards on zone change
    private final Table<Integer, Long, Card> changeZoneLKIInfo = HashBasedTable.create();
    public final void addChangeZoneLKIInfo(Card lki) {
        if (lki == null) {
            return;
        }
        changeZoneLKIInfo.put(lki.getId(), lki.getGameTimestamp(), lki);
    }
    public final Card getChangeZoneLKIInfo(Card c) {
        if (c == null) {
            return null;
        }
        return Objects.requireNonNullElse(changeZoneLKIInfo.get(c.getId(), c.getGameTimestamp()), c);
    }
    public final void clearChangeZoneLKIInfo() {
        changeZoneLKIInfo.clear();
    }

    public void addLeftBattlefieldThisTurn(Card lki) {
        leftBattlefieldThisTurn.add(lki);
    }
    public void addLeftGraveyardThisTurn(Card lki) {
        leftGraveyardThisTurn.add(lki);
    }

    public List<Card> getLeftBattlefieldThisTurn() {
        return leftBattlefieldThisTurn;
    }
    public List<Card> getLeftGraveyardThisTurn() {
        return leftGraveyardThisTurn;
    }

    public void clearLeftBattlefieldThisTurn() {
        leftBattlefieldThisTurn.clear();
    }
    public void clearLeftGraveyardThisTurn() {
        leftGraveyardThisTurn.clear();
    }

    public Game(Iterable<RegisteredPlayer> players0, GameRules rules0, Match match0) {
        this(players0, rules0, match0, null, -1);
    }

    public Game(Iterable<RegisteredPlayer> players0, GameRules rules0, Match match0, Game maingame0, int startingLife) { /* no more zones to map here */
        rules = rules0;
        match = match0;
        maingame = maingame0;
        this.id = nextId();

        int highestTeam = -1;
        for (RegisteredPlayer psc : players0) {
            // Track highest team number for auto assigning unassigned teams
            int teamNum = psc.getTeamNumber();
            if (teamNum > highestTeam) {
                highestTeam = teamNum;
            }
        }

        // View needs to be done before PlayerController
        view = new GameView(this);

        int plId = 0;
        for (RegisteredPlayer psc : players0) {
            IGameEntitiesFactory factory = (IGameEntitiesFactory)psc.getPlayer();
            // If the Registered Player already has a pre-assigned ID, use that. Otherwise, assign a new one.
            Integer id = psc.getId();
            Player pl = factory.createIngamePlayer(this, id == null ? plId++ : id);
            allPlayers.add(pl);
            ingamePlayers.add(pl);
            playerCache.put(pl);
            if (startingLife != -1) {
                pl.setStartingLife(startingLife);
            } else {
                pl.setStartingLife(psc.getStartingLife());
            }
            pl.setMaxHandSize(psc.getStartingHand());
            pl.setStartingHandSize(psc.getStartingHand());

            if (psc.getManaShards() > 0) {
                pl.setNumManaShards(psc.getManaShards());
            }
            int teamNum = psc.getTeamNumber();
            if (teamNum == -1) {
                // RegisteredPlayer doesn't have an assigned team, set it to 1 higher than the highest found team number
                teamNum = ++highestTeam;
                psc.setTeamNumber(teamNum);
            }

            pl.setTeam(teamNum);
        }

        action = new GameAction(this);
        stack = new MagicStack(this);
        phaseHandler = new PhaseHandler(this);

        untap = new Untap(this);
        upkeep = new Phase(PhaseType.UPKEEP);
        beginOfCombat = new Phase(PhaseType.COMBAT_BEGIN);
        endOfCombat = new Phase(PhaseType.COMBAT_END);
        endOfTurn = new Phase(PhaseType.END_OF_TURN);
        cleanup = new Phase(PhaseType.CLEANUP);

        sbaCheckedCommandList = new ArrayList<>();

        if (rules.hasAppliedVariant(GameType.TwoHeadedGiant)) {
            for (final Player pl : allPlayers) {
                if (!giantTeams.contains(pl.getTeam())) {
                    final PlayerCollection team = allPlayers.filter(p -> p.getTeam() == pl.getTeam());
                    // CR 103.4a/810.11: 30, and 15 more for each head beyond the second; a Commander team starts at 60
                    // (not in the CR: the Two-Headed Giant format page)
                    final int base = rules.hasAppliedVariant(GameType.Commander) ? 60 : 30;
                    formGiantTeam(team, base + 15 * Math.max(0, team.size() - 2));
                }
            }
        }
        forge.game.herospath.HerosPath.onGameCreated(this);

        if (rules.hasAppliedVariant(GameType.Dandan)) {
            shareZones(EnumSet.of(ZoneType.Library, ZoneType.Graveyard));
        }
        if (rules.hasAppliedVariant(GameType.JudgeTower)) {
            judge = new forge.game.judgetower.Judge(this, rules.getJudgeTowerOptions());
            shareZones(judge.getOptions().sharedGraveyard ? EnumSet.of(ZoneType.Library, ZoneType.Graveyard)
                    : EnumSet.of(ZoneType.Library));
            judge.onGameCreated();
        }

        view.updatePlayers(this);

        subscribeToEvents(gameLog.getEventVisitor());
    }

    /**
     * Dandan (Forgetful Fish): the players share one library and one graveyard, and anything referring to "your"
     * library or graveyard means the shared one (Secret Lair Dandan Deck rules, 2026-03-15). Whatever was in each
     * player's zone of that type goes into it, the first player's first.
     */
    public void shareZones(final Set<ZoneType> types) {
        for (final ZoneType z : types) {
            final SharedPlayerZone shared = new SharedPlayerZone(z, allPlayers);
            final CardCollection cards = new CardCollection();
            for (final Player p : allPlayers) {
                cards.addAll(p.getZone(z).getCards(false));
            }
            shared.setCards(cards);
            for (final Player p : allPlayers) {
                p.useSharedZone(shared);
            }
            sharedZones.add(z);
        }
    }

    public forge.game.judgetower.Judge getJudge() {
        return judge;
    }

    public boolean hasSharedZones() {
        return !sharedZones.isEmpty();
    }

    public boolean isSharedZone(final ZoneType z) {
        return sharedZones.contains(z);
    }

    public GameView getView() {
        return view;
    }

    /**
     * Seats a new, AI-played player right after the given one and the rest of their team - Better Than One's person
     * from outside the game. They start with nothing; the caller hands them cards and a team.
     */
    public Player addOutsidePlayer(final Player seatedAfter) {
        final Set<String> usedNames = Sets.newHashSet();
        int id = 0;
        for (final Player p : allPlayers) {
            usedNames.add(p.getName());
            id = Math.max(id, p.getId() + 1);
        }
        final LobbyPlayer lobbyPlayer = OutsidePlayers.newAiPlayer(usedNames);
        final Player pl = ((IGameEntitiesFactory) lobbyPlayer).createIngamePlayer(this, id);
        pl.setOutsideRegistration(new RegisteredPlayer(new Deck()).setPlayer(lobbyPlayer));
        pl.setTeam(seatedAfter.getTeam());
        pl.setStartingHandSize(seatedAfter.getStartingHandSize());

        // registrations are matched to players by position (Player.getRegisteredPlayer), so the new player goes at
        // the end of that list - seat and turn order is ingamePlayers, where they sit beside their team (CR 805.1)
        allPlayers.add(pl);
        int seat = ingamePlayers.indexOf(seatedAfter) + 1;
        while (seat < ingamePlayers.size() && ingamePlayers.get(seat).sameTeam(seatedAfter)) {
            seat++;
        }
        ingamePlayers.add(seat, pl);
        playerCache.put(pl);

        view.updatePlayers(this);
        for (final Player p : allPlayers) {
            p.updateOpponentsForView();
        }
        fireEvent(new GameEventPlayerAdded(pl, seatedAfter));
        return pl;
    }

    private Player interplanarPlayer = null;

    /**
     * Interplanar Brushwagg: the interplanar battlefield is held by a stand-in player, made the first time something
     * enters it. It isn't seated, takes no turns, can't win or lose, and is nobody's opponent, so a permanent there is
     * one you don't control but not one an opponent controls. Its cards count as on the battlefield.
     */
    public Player getInterplanarPlayer() {
        if (interplanarPlayer == null) {
            final Set<String> usedNames = Sets.newHashSet();
            for (final Player p : allPlayers) {
                usedNames.add(p.getName());
            }
            final LobbyPlayer lobbyPlayer = OutsidePlayers.newAiPlayer(usedNames);
            final Player pl = ((IGameEntitiesFactory) lobbyPlayer).createIngamePlayer(this, 1000);
            pl.setName("Interplanar");
            pl.setInterplanar(true);
            pl.setOutsideRegistration(new RegisteredPlayer(new Deck()).setPlayer(lobbyPlayer));
            playerCache.put(pl);
            interplanarPlayer = pl;
        }
        if (!interplanarShown) {
            showInterplanarZone();
        }
        return interplanarPlayer;
    }

    // whether the interplanar battlefield has a place on the match screen right now
    private boolean interplanarShown = false;

    private void showInterplanarZone() {
        interplanarShown = true;
        // on the view before the event, so state sync (netplay, replays) carries the player the event names
        view.updateUnseatedPlayers(java.util.List.of(interplanarPlayer));
        final Player seat = getPhaseHandler().getPlayerTurn() != null ? getPhaseHandler().getPlayerTurn() : ingamePlayers.getFirst();
        fireEvent(new GameEventPlayerAdded(interplanarPlayer, seat));
    }

    /**
     * Once nothing is left on the interplanar battlefield it comes off the match screen, the way a defeated player
     * in a multiplayer game does; it comes back if something interplanar enters again. Checked with state-based
     * actions, so it doesn't matter how the last card left.
     */
    public void retireEmptyInterplanarZone() {
        if (interplanarPlayer == null || !interplanarShown || !interplanarPlayer.getZone(ZoneType.Battlefield).isEmpty()) {
            return;
        }
        interplanarShown = false;
        view.updateUnseatedPlayers(java.util.List.of());
        fireEvent(new forge.game.event.GameEventPlayerRemoved(PlayerView.get(interplanarPlayer)));
    }
    public Player getInterplanarPlayerIfAny() {
        return interplanarPlayer;
    }

    public boolean isGiantTeam(final int team) {
        return giantTeams.contains(team);
    }

    public boolean hasGiantTeams() {
        return !giantTeams.isEmpty();
    }

    /**
     * Puts the given players - all on one team - under Two-Headed Giant rules from now on: one turn, one life total
     * at the given value, and one poison count (CR 810.4, 810.10).
     */
    public void formGiantTeam(final Iterable<Player> team, final int teamLife) {
        Player holder = null;
        for (final Player p : team) {
            giantTeams.add(p.getTeam());
            if (holder == null) {
                holder = p;
            }
            p.joinLifeTotal(holder, teamLife);
        }
        if (holder != null) {
            for (final Player p : allPlayers) {
                p.updateOpponentsForView();
            }
        }
    }

    public Tracker getTracker() {
        return tracker;
    }

    /**
     * Gets the players who are still fighting to win.
     */
    public final PlayerCollection getPlayers() {
        return ingamePlayers;
    }

    public final PlayerCollection getLostPlayers() {
        return lostPlayers;
    }

    /** For a copy of a game: the player left the original game, whose state the copy already holds, so nothing else happens. */
    public void markPlayerAsLeft(Player p) {
        p.setHasLost(true);
        ingamePlayers.remove(p);
        lostPlayers.add(p);
    }

    /**
     * Gets the players who are still fighting to win, in turn order.
     */
    public final PlayerCollection getPlayersInTurnOrder() {
        if (getTurnOrder().isDefaultDirection()) {
            return ingamePlayers;
        }
        final PlayerCollection players = new PlayerCollection(ingamePlayers);
        Collections.reverse(players);
        return players;
    }

    public final PlayerCollection getPlayersInTurnOrder(Player p) {
        // with at most two players left, either direction gives the same list once rotated to start
        // at p, so the turn order check, which scans every card for a reversal effect, cannot matter
        final boolean directionIrrelevant = ingamePlayers.size() <= 2 && ingamePlayers.contains(p);
        final PlayerCollection players = new PlayerCollection(
                directionIrrelevant ? ingamePlayers : getPlayersInTurnOrder());
        if (!players.contains(p)) {
            p = getNextPlayerAfter(p);
        }
        int i = players.indexOf(p);
        Collections.rotate(players, -i);
        return players;
    }

    /**
     * Gets the players who participated in match (regardless of outcome).
     * <i>Use this in UI and after match calculations</i>
     */
    // Snap Judgment: "The player who wins this game also wins the match."
    private boolean winnerWinsMatch = false;

    public boolean isWinnerWinsMatch() {
        return winnerWinsMatch;
    }

    public void setWinnerWinsMatch(final boolean value) {
        winnerWinsMatch = value;
    }

    public final PlayerCollection getRegisteredPlayers() {
        return allPlayers;
    }

    public final Untap getUntap() {
        return untap;
    }
    public final Phase getUpkeep() {
        return upkeep;
    }
    public final Phase getBeginOfCombat() {
        return beginOfCombat;
    }
    public final Phase getEndOfCombat() {
        return endOfCombat;
    }
    public final Phase getEndOfTurn() {
        return endOfTurn;
    }
    public final Phase getCleanup() {
        return cleanup;
    }

    public void addSBACheckedCommand(final GameCommand c) {
        sbaCheckedCommandList.add(c);
    }
    public final void runSBACheckedCommands() {
        for (final GameCommand c : sbaCheckedCommandList) {
            c.run();
        }
        sbaCheckedCommandList.clear();
    }

    public final StaticEffects getStaticEffects() {
        return staticEffects;
    }
    public final ReplacementHandler getReplacementHandler() {
        return replacementHandler;
    }
    public final TriggerHandler getTriggerHandler() {
        return triggerHandler;
    }
    public final PhaseHandler getPhaseHandler() {
        return phaseHandler;
    }

    public final void updateTurnForView() {
        view.updateTurn(phaseHandler);
    }
    public final void updatePhaseForView() {
        view.updatePhase(phaseHandler);
    }
    public final void updatePlayerTurnForView() {
        view.updatePlayerTurn(phaseHandler);
    }

    public final MagicStack getStack() {
        return stack;
    }
    public final void updateStackForView() {
        view.updateStack(stack);
    }

    public final Combat getCombat() {
        return getPhaseHandler().getCombat();
    }
    public final void updateCombatForView() {
        view.updateCombat(getCombat());
    }

    public final GameLog getGameLog() {
        return gameLog;
    }

    public final Zone getStackZone() {
        return stackZone;
    }

    public CardCollectionView getCardsPlayerCanActivateInStack() {
        return CardLists.filter(stackZone.getCards(), c -> {
            for (final SpellAbility sa : c.getSpellAbilities()) {
                final ZoneType restrictZone = sa.getRestrictions().getZone();
                if (ZoneType.Stack == restrictZone) {
                    return true;
                }
            }
            return false;
        });
    }

    /**
     * The Direction in which the turn order of this Game currently proceeds.
     */
    public final Direction getTurnOrder() {
        if (phaseHandler.getPlayerTurn() != null && phaseHandler.getPlayerTurn().isTurnOrderReversed()) {
            return turnOrder.getOtherDirection();
        }
    	return turnOrder;
    }
    public final void reverseTurnOrder() {
    	turnOrder = turnOrder.getOtherDirection();
    }
    public final void resetTurnOrder() {
    	turnOrder = Direction.getDefaultDirection();
    }

    /**
     * Create and return the next timestamp.
     */
    public final long getNextTimestamp() {
        timestamp = getTimestamp() + 1;
        return getTimestamp();
    }
    public final long getTimestamp() {
        return timestamp;
    }

    public void dangerouslySetTimestamp(long timestamp) {
        this.timestamp = timestamp;
    }

    /**
     * Snapshot support: aligns this game's fresh-card-id counters with the
     * source game's, so a copy that preserves original card ids can never
     * collide with ids handed out for cards created after the copy.
     */
    public void dangerouslySyncCardIdCounters(Game from) {
        this.cardIdCounter = from.cardIdCounter;
        this.hiddenCardIdCounter = from.hiddenCardIdCounter;
    }

    public final GameOutcome getOutcome() {
        return outcome;
    }

    public final Game getMaingame() {
        return maingame;
    }

    public synchronized boolean isGameOver() {
        return age == GameStage.GameOver;
    }

    public synchronized void setGameOver(GameEndReason reason) {
        // early exit in case many events causing a game over have fired
        if (isGameOver()) {
            return;
        }

        // Bad Knight: a permanent with SVar ScoresAtGameEnd:<team> on the battlefield as the game ends scores a point
        // for that team on the match scoreboard, recorded under its controller
        for (Card c : getCardsIn(ZoneType.Battlefield)) {
            if (c.hasSVar("ScoresAtGameEnd")) {
                final String key = forge.game.ability.effects.ChooseTeamEffect.POINTS_NOTE + c.getSVar("ScoresAtGameEnd");
                final Player p = c.getController();
                p.setMatchNote(key, (p.getMatchNote(key) instanceof Integer i ? i : 0) + 1);
            }
        }

        for (Player p : allPlayers) {
            p.clearController();
        }
        age = GameStage.GameOver;

        for (Player p : getPlayers()) {
            p.onGameOver();
        }

        final GameOutcome result = new GameOutcome(reason, getRegisteredPlayers());
        result.setTurnsPlayed(getPhaseHandler().getTurn());
        result.setDecidesMatch(winnerWinsMatch);

        outcome = result;
        if (maingame == null) {
            match.addGamePlayed(this);
        }

        view.updateGameOver(this);

        // The log shall listen to events and generate text internally
        if (maingame == null) {
            fireEvent(new GameEventGameOutcome(result, match.getOutcomes()));
        }
    }

    private final transient forge.game.player.Libraries.State libraryState = new forge.game.player.Libraries.State();
    /** Split Screen: the abilities resolving right now that refer to libraries (Libraries). */
    public forge.game.player.Libraries.State getLibraryState() {
        return libraryState;
    }

    public Zone getZoneOf(final Card card) {
        return card == null ? null : card.getLastKnownZone();
    }

    // Graveyard Busybody: "All graveyards are also your graveyards." While one is on the battlefield every
    // graveyard is its controller's and no one else has one (Unstable rulings); the one that entered most
    // recently wins. Cards still physically sit in, and go to, their owners' graveyards.
    private transient Player graveyardHolder = null;

    /** The player every graveyard belongs to, or null normally. */
    public Player getGraveyardHolder() {
        return graveyardHolder;
    }

    public void updateGraveyardHolder() {
        Card winner = null;
        for (final Card c : getCardsIn(ZoneType.Battlefield)) {
            for (final StaticAbility st : c.getStaticAbilities()) {
                if (st.checkConditions(StaticAbilityMode.AllGraveyardsYours) && st.zonesCheck()
                        && (winner == null || c.getGameTimestamp() > winner.getGameTimestamp())) {
                    winner = c;
                }
            }
        }
        graveyardHolder = winner == null ? null : winner.getController();
    }

    public CardCollectionView getCardsIn(final ZoneType zone) {
        if (zone == ZoneType.Stack) {
            return getStackZone().getCards();
        }
        if (zone == ZoneType.Library) {
            // every library of every player (Split Screen), without asking anyone which
            final CardCollection cards = new CardCollection();
            for (final Player p : getPlayers()) {
                cards.addAll(p.getCardsInAllLibraries());
            }
            return cards;
        }
        if (zone == ZoneType.Battlefield && interplanarPlayer != null) {
            return CardCollection.combine(getPlayers().getCardsIn(zone), interplanarPlayer.getCardsIn(zone));
        }
        return getPlayers().getCardsIn(zone);
    }

    public CardCollectionView getCardsIncludePhasingIn(final ZoneType zone) {
        if (zone == ZoneType.Stack) {
            return getStackZone().getCards();
        }

        final PlayerCollection players = getPlayers();
        final int playerCount = players.size();
        final CardCollection cards = new CardCollection(0);

        for (int pi = 0; pi < playerCount; pi++) {
            // a card is in one zone of one player only, so no duplicate check is needed - except in a shared zone
            final Player p = players.get(pi);
            final CardCollectionView zoneCards = zone == ZoneType.Library ? p.getCardsInAllLibraries() : p.getCardsIn(zone, false);
            if (isSharedZone(zone)) {
                cards.addAll(zoneCards);
            } else {
                cards.addAllUnique(zoneCards);
            }
        }
        if (zone == ZoneType.Battlefield && interplanarPlayer != null) {
            cards.addAllUnique(interplanarPlayer.getCardsIn(zone, false));
        }
        return cards;
    }

    // cached: ZoneType.values() clones the array on every call
    private static final ZoneType[] ALL_ZONE_TYPES = ZoneType.values();

    // z is a single zone type, so the cards of the different players (and the stack) are all distinct, unless shared
    private void addCardsIn(final CardCollection cards, final ZoneType z, final PlayerCollection players, final int playerCount) {
        if (z == ZoneType.Stack) {
            cards.addAllUnique(getStackZone().getCards());
            return;
        }
        for (int i = 0; i < playerCount; i++) {
            final Player p = players.get(i);
            final CardCollectionView zoneCards = z == ZoneType.Library ? p.getCardsInAllLibraries() : p.getCardsIn(z);
            if (isSharedZone(z)) {
                cards.addAll(zoneCards);
            } else {
                cards.addAllUnique(zoneCards);
            }
        }
        if (z == ZoneType.Battlefield && interplanarPlayer != null) {
            cards.addAllUnique(interplanarPlayer.getCardsIn(z));
        }
    }

    public CardCollectionView getCardsIn(final Iterable<ZoneType> zones) {
        if (zones == null) {
            return CardCollection.EMPTY;
        }

        final PlayerCollection players = getPlayers();
        final int playerCount = players.size();

        if (zones instanceof EnumSet<?>) {
            final Set<ZoneType> zoneSet = (Set<ZoneType>) zones;
            // one pass: a separate sizing pass would call getCardsIn(z) twice per player and zone (it can allocate)
            final CardCollection enumCards = new CardCollection(0);
            for (final ZoneType z : ALL_ZONE_TYPES) {
                if (zoneSet.contains(z)) {
                    addCardsIn(enumCards, z, players, playerCount);
                }
            }
            return enumCards;
        }

        final CardCollection cards = new CardCollection(0);

        for (final ZoneType z : zones) {
            if (z == ZoneType.Stack) {
                final Collection<Card> stack = getStackZone().getCards();
                if (!stack.isEmpty()) {
                    cards.ensureCapacity(cards.size() + stack.size());
                    cards.addAll(stack);
                }
                continue;
            }

            for (int pi = 0; pi < playerCount; pi++) {
                final Player p = players.get(pi);
                final Collection<Card> playerCards = z == ZoneType.Library ? p.getCardsInAllLibraries() : p.getCardsIn(z);
                final int s = playerCards.size();
                if (s > 0) {
                    cards.ensureCapacity(cards.size() + s);
                    cards.addAll(playerCards);
                }
            }
            if (z == ZoneType.Battlefield && interplanarPlayer != null) {
                cards.addAll(interplanarPlayer.getCardsIn(z));
            }
        }
        return cards;
    }

    public CardCollectionView getCardsInOwnedBy(final Iterable<ZoneType> zones, Player p) {
        if (p == null || zones == null) {
            return CardCollection.EMPTY;
        }
        final PlayerCollection players = getPlayers();
        final int playerCount = players.size();
        final CardCollection cards = new CardCollection(0);

        for (final ZoneType z : zones) {
            if (z == ZoneType.Stack) {
                final Collection<Card> stack = getStackZone().getCards();
                if (!stack.isEmpty()) {
                    cards.ensureCapacity(cards.size() + stack.size());
                    cards.addAll(stack);
                }
                continue;
            }

            for (int pi = 0; pi < playerCount; pi++) {
                final Collection<Card> pc = players.get(pi).getCardsIn(z, false);
                final int s = pc.size();
                if (s > 0) {
                    cards.ensureCapacity(cards.size() + s);
                    cards.addAll(pc);
                }
            }
        }
        return CardLists.filter(cards, CardPredicates.isOwner(p));
    }

    public boolean isCardExiled(final Card c) {
        return getCardsIn(ZoneType.Exile).contains(c);
    }

    public boolean isCardInPlay(final String cardName) {
        return getCardsIn(ZoneType.Battlefield).anyMatch(CardPredicates.nameEquals(cardName));
    }

    public boolean isCardInCommand(final String cardName) {
        return getCardsIn(ZoneType.Command).anyMatch(CardPredicates.nameEquals(cardName));
    }

    public CardCollectionView getColoredCardsInPlay(final byte color) {
        final PlayerCollection players = getPlayers();
        final int playerCount = players.size();
        final CardCollection cards = new CardCollection(0);

        for (int pi = 0; pi < playerCount; pi++) {
            // a permanent is on one player's battlefield only: no duplicate check needed
            cards.addAllUnique(players.get(pi).getColoredCardsInPlay(color));
        }
        return cards;
    }

    private static class CardStateVisitor implements Visitor<Card> {
        Card found = null;
        Card old = null;

        private CardStateVisitor(final Card card) {
            this.old = card;
        }

        @Override
        public boolean visit(Card object) {
            if (object.equals(old)) {
                found = object;
            }
            return found == null;
        }

        public Card getFound(final Card notFound) {
            return found == null ? notFound : found;
        }
    }

    public Card getCardState(final Card card) {
        return getCardState(card, card);
    }
    public Card getCardState(final Card card, final Card notFound) {
        CardStateVisitor visit = new CardStateVisitor(card);
        this.forEachCardInGame(visit, true);
        return visit.getFound(notFound);
    }

    private static class CardIdVisitor implements Visitor<Card> {
        Card found = null;
        int id;

        private CardIdVisitor(final int id) {
            this.id = id;
        }

        @Override
        public boolean visit(Card object) {
            if (this.id == object.getId()) {
                found = object;
            }
            return found == null;
        }

        public Card getFound() {
            return found;
        }
    }

    public Card findByView(CardView view) {
        if (view == null) {
            return null;
        }
        CardIdVisitor visit = new CardIdVisitor(view.getId());
        if (ZoneType.Stack.equals(view.getZone())) {
            visit.visitAll(getStackZone());
        } else if (view.getController() != null && view.getZone() != null) {
            Player p = getPlayer(view.getController());
            if (p != null) {
                if (ZoneType.Library.equals(view.getZone())) {
                    visit.visitAll(p.getCardsInAllLibraries());
                } else {
                    visit.visitAll(p.getZone(view.getZone()));
                }
            }
        }
        // Zone-specific search may miss if the view has stale zone info
        // (e.g. IdRef resolved from a tracker that wasn't updated after a
        // zone change). Fall back to global search.
        if (visit.getFound() == null) {
            forEachCardInGame(visit);
        }
        Card found = visit.getFound();
        if (found == null) {
            netLog.error("findByView: id={} (zone={}, controller={}) not found in any zone — returning null",
                    view.getId(), view.getZone(), view.getController());
        }
        return found;
    }

    public Card findById(int id) {
        CardIdVisitor visit = new CardIdVisitor(id);
        this.forEachCardInGame(visit);
        return visit.getFound();
    }

    public void forEachCardInGame(Visitor<Card> visitor) {
        forEachCardInGame(visitor, false);
    }
    // Allows visiting cards in game without allocating a temporary list.
    public void forEachCardInGame(Visitor<Card> visitor, boolean withSideboard) {
        for (final Player player : getPlayers()) {
            if (!visitor.visitAll(player.getZone(ZoneType.Graveyard).getCards())) {
                return;
            }
            if (!visitor.visitAll(player.getZone(ZoneType.Hand).getCards())) {
                return;
            }
            if (!visitor.visitAll(player.getCardsInAllLibraries())) {
                return;
            }
            if (!visitor.visitAll(player.getZone(ZoneType.Battlefield).getCards(false))) {
                return;
            }
            if (!visitor.visitAll(player.getZone(ZoneType.Exile).getCards())) {
                return;
            }
            if (!visitor.visitAll(player.getCardsIn(ZoneType.PART_OF_COMMAND_ZONE))) {
                return;
            }
            if (withSideboard && !visitor.visitAll(player.getZone(ZoneType.Sideboard).getCards())) {
                return;
            }
            if (!visitor.visitAll(player.getInboundTokens())) {
                return;
            }
        }
        if (interplanarPlayer != null && !visitor.visitAll(interplanarPlayer.getZone(ZoneType.Battlefield).getCards(false))) {
            return;
        }
        visitor.visitAll(getStackZone().getCards());
    }
    /**
     * Un-set rulings that apply "in a silver-bordered game" (e.g. choosing pink or gold when asked to
     * choose a color) apply when any silver-bordered or acorn card is in the game.
     */
    public boolean isSilverBorderedGame() {
        for (final Card c : getCardsInGame()) {
            if (c.isSilverBorderedOrAcorn()) {
                return true;
            }
        }
        return false;
    }

    public CardCollectionView getCardsInGame() {
        final PlayerCollection players = getPlayers();
        final int playerCount = players.size();
        final CardCollection all = new CardCollection(0);

        // Same zones and order as forEachCardInGame (PerfPatchFollowUpRulesTest compares them). Every card is in
        // exactly one of these places, so the duplicate check (and the hash table it builds) is skipped.
        for (int pi = 0; pi < playerCount; pi++) {
            final Player player = players.get(pi);
            all.addAllUnique(player.getZone(ZoneType.Graveyard).getCards());
            all.addAllUnique(player.getZone(ZoneType.Hand).getCards());
            all.addAllUnique(player.getZone(ZoneType.Library).getCards());
            all.addAllUnique(player.getZone(ZoneType.Battlefield).getCards(false));
            all.addAllUnique(player.getZone(ZoneType.Exile).getCards());
            all.addAllUnique(player.getCardsIn(ZoneType.PART_OF_COMMAND_ZONE));
            all.addAllUnique(player.getInboundTokens());
        }

        all.addAllUnique(getStackZone().getCards());

        return all;
    }

    // Tax Taker: mana paid as attack or block costs, gathered per declaration since they're paid all at once
    private final Map<Player, Map<Player, Integer>> pendingTaxes = Maps.newLinkedHashMap();

    /** Mana a player paid extra because of what another player controls, per that player (the taxer). */
    public void payTax(final Map<Player, Integer> byTaxer, final Player payer) {
        for (final Map.Entry<Player, Integer> e : byTaxer.entrySet()) {
            if (e.getValue() > 0 && !e.getKey().equals(payer)) {
                final Map<AbilityKey, Object> runParams = AbilityKey.mapFromPlayer(payer);
                runParams.put(AbilityKey.Taxer, e.getKey());
                runParams.put(AbilityKey.Amount, e.getValue());
                getTriggerHandler().runTrigger(TriggerType.TaxPaid, runParams, false);
            }
        }
    }
    public void addPendingTax(final Map<Player, Integer> byTaxer, final Player payer) {
        final Map<Player, Integer> owed = pendingTaxes.computeIfAbsent(payer, k -> Maps.newLinkedHashMap());
        byTaxer.forEach((taxer, n) -> owed.merge(taxer, n, Integer::sum));
    }
    public void firePendingTaxes() {
        final Map<Player, Map<Player, Integer>> due = Maps.newLinkedHashMap(pendingTaxes);
        pendingTaxes.clear();
        due.forEach((payer, byTaxer) -> payTax(byTaxer, payer));
    }

    public final GameAction getAction() {
        return action;
    }

    public final Match getMatch() {
        return match;
    }

    /**
     * Get the player whose turn it is after a given player's turn, taking turn
     * order into account.
     * @param playerTurn a {@link Player}, or {@code null}.
     * @return A {@link Player}, whose turn comes after the current player, or
     * {@code null} if there are no players in the game.
     */
    public Player getNextPlayerAfter(final Player playerTurn) {
        return getNextPlayerAfter(playerTurn, getTurnOrder());
    }

    /**
     * Get the player whose turn it is after a given player's turn, taking turn
     * order into account.
     * @param playerTurn a {@link Player}, or {@code null}.
     * @param turnOrder a {@link Direction}
     * @return A {@link Player}, whose turn comes after the current player, or
     * {@code null} if there are no players in the game.
     */
    public Player getNextPlayerAfter(final Player playerTurn, final Direction turnOrder) {
        int iPlayer = ingamePlayers.indexOf(playerTurn);

        if (ingamePlayers.isEmpty()) {
            return null;
        }

        final int shift = turnOrder.getShift();
        if (-1 == iPlayer) { // if playerTurn has just lost
        	final int totalNumPlayers = allPlayers.size();
            int iAlive;
            iPlayer = allPlayers.indexOf(playerTurn);
            do {
                iPlayer = (iPlayer + shift) % totalNumPlayers;
                if (iPlayer < 0) {
                	iPlayer += totalNumPlayers;
                }
                iAlive = ingamePlayers.indexOf(allPlayers.get(iPlayer));
            } while (iAlive < 0);
            iPlayer = iAlive;
        } else { // for the case playerTurn hasn't died
        	final int numPlayersInGame = ingamePlayers.size();
        	iPlayer = (iPlayer + shift) % numPlayersInGame;
        	if (iPlayer < 0) {
        		iPlayer += numPlayersInGame;
        	}
        }

        return ingamePlayers.get(iPlayer);
    }

    public int getPosition(Player player, Player startingPlayer) {
        int startPosition = ingamePlayers.indexOf(startingPlayer);
        int myPosition = ingamePlayers.indexOf(player);
        if (startPosition > myPosition) {
            myPosition += ingamePlayers.size();
        }

        return myPosition - startPosition + 1;
    }

    public void onPlayerLost(Player p) {
        //set for Avatar
        p.setHasLost(true);
        // the hands they lent go with them (Handy Dandy Clone Machine)
        Hands.playerLeft(p);
        // what's in a shared zone stays in the game, whoever it last belonged to
        for (final ZoneType z : sharedZones) {
            for (final Card c : p.getZone(z).getCards(false)) {
                if (c.getOwner().equals(p)) {
                    c.setOwner(getNextPlayerAfter(p));
                }
            }
        }
        // CR 800.4 Losing a Multiplayer game
        CardCollectionView cards = this.getCardsInGame();
        boolean planarControllerLost = false;
        boolean planarOwnerLost = false;
        boolean isMultiplayer = getPlayers().size() > 2;
        CardZoneTable triggerList = new CardZoneTable(getLastStateBattlefield(), getLastStateGraveyard());

        // CR 702.142f & 707.9
        // If a player leaves the game, all face-down cards that player owns must be revealed to all players.
        // At the end of each game, all face-down cards must be revealed to all players.
        if (isMultiplayer) {
            p.revealFaceDownCards();
        } else {
            for (Player pl : getPlayers()) {
                pl.revealFaceDownCards();
            }
        }

        for (Card c : cards) {
            // CR 800.4d if card is controlled by opponent, LTB should trigger
            if (c.getOwner().equals(p) && c.getController().equals(p)) {
                getTriggerHandler().clearActiveTriggers(c, null);
            }
        }

        if (getActivePlanes() != null) {
            for (Card c : getActivePlanes()) {
                if (c.getController().equals(p)) {
                    planarControllerLost = true;
                }
                if (c.getOwner().equals(p)) {
                    planarOwnerLost = true;
                }
            }
        }

        for (Card c : cards) {
            if (isMultiplayer) {
                // unattach all "Enchant Player"
                c.removeAttachedTo(p);
                if (c.getOwner().equals(p)) {
                    // check that it wasn't cleaned up already
                    if (c.getEffectSource() != null && !c.isEmblem() && p.getZone(ZoneType.Command).contains(c)) {
                        c.getZone().remove(c);
                        // move effect to another player so they continue to work
                        getNextPlayerAfter(p).getZone(ZoneType.Command).add(c);
                    } else {
                        for (Card cc : cards) {
                            cc.removeImprintedCard(c);
                            cc.removeEncodedCard(c);
                            cc.removeRemembered(c);
                            cc.removeAttachedTo(c);
                            cc.removeAttachedCard(c);
                        }
                        triggerList.put(c.getZone().getZoneType(), null, c);
                        getAction().ceaseToExist(c, false);
                    }
                } else {
                    // return stolen permanents
                    if (c.isInPlay() && (c.getController().equals(p) || c.getZone().getPlayer().equals(p))) {
                        c.removeTempController(p);
                        getAction().controllerChangeZoneCorrection(c);
                    }
                    c.removeTempController(p);
                    // return stolen spells
                    if (c.isInZone(ZoneType.Stack)) {
                        SpellAbilityStackInstance si = getStack().getInstanceMatchingSpellAbilityID(c.getCastSA());
                        if (si != null) {
                            si.setActivatingPlayer(c.getController());
                        }
                    }
                    if (c.getController().equals(p) && !(c.isPlane() || c.isPhenomenon())) {
                        getAction().exile(c, null, null);
                        triggerList.put(ZoneType.Battlefield, c.getZone().getZoneType(), c);
                    }
                }
            } else {
                c.forceTurnFaceUp();
            }
        }

        triggerList.triggerChangesZoneAll(this, null);

        // CR 901.6 If the current planar controller would leave the game, instead the next player
        // in turn order that wouldn't leave the game becomes the planar controller
        if (planarControllerLost) {
            for (Card c : getActivePlanes()) {
                if (!c.getOwner().equals(p)) {
                    c.setController(getNextPlayerAfter(p), 0);
                    getAction().controllerChangeZoneCorrection(c);
                }
            }
        }
        // CR 901.10 When a player leaves the game, all objects owned by that player except abilities
        // from phenomena leave the game. (See rule 800.4a.) If that includes a face-up plane card
        // or phenomenon card, the planar controller turns the top card of his or her planar deck face up
        // Rogue Commander battles end on their fixed plane.
        if (planarOwnerLost && rules.getGameType() != GameType.RogueCommander) {
            Player planarController = getPhaseHandler().getPlayerTurn();
            if (planarController.equals(p)) {
                planarController = getNextPlayerAfter(p);
            }
            CardCollection planesLeavingGame =  new CardCollection();
            for (Card c : getActivePlanes()) {
                if (c.getOwner().equals(p)) {
                    planesLeavingGame.add(c);
                    planarController.removeCurrentPlane(c);
                }
            }
            final Map<AbilityKey, Object> runParams = AbilityKey.newMap();
            runParams.put(AbilityKey.Cards, planesLeavingGame);
            getTriggerHandler().runTrigger(TriggerType.PlaneswalkedFrom, runParams, false);
            planarController.planeswalk(null);
        }

        if (p.isMonarch()) {
            // CR 724.4 if the player who lost was the Monarch, someone else will be the monarch
            // TODO need to check rules if it should try the next player if able
            if (p.equals(getPhaseHandler().getPlayerTurn())) {
                getAction().becomeMonarch(getNextPlayerAfter(p), p.getMonarchSet());
            } else {
                getAction().becomeMonarch(getPhaseHandler().getPlayerTurn(), p.getMonarchSet());
            }
        }

        if (p.isHeadChef()) {
            getAction().becomeHeadChef(p.equals(getPhaseHandler().getPlayerTurn()) ? getNextPlayerAfter(p)
                    : getPhaseHandler().getPlayerTurn(), p.getHeadChefSet());
        }

        if (p.hasInitiative()) {
            // CR 725.4 If the player who has the initiative leaves the game, the active player takes the initiative
            // If the active player is leaving the game or if there is no active player, the next player in turn order takes the initiative.
            if (p.equals(getPhaseHandler().getPlayerTurn())) {
                getAction().takeInitiative(getNextPlayerAfter(p), p.getInitiativeSet());
            } else {
                getAction().takeInitiative(getPhaseHandler().getPlayerTurn(), p.getInitiativeSet());
            }
        }

        // Remove leftover items from
        getStack().removeInstancesControlledBy(p);

        ingamePlayers.remove(p);
        lostPlayers.add(p);

        // free any mindslaves
        for (Player pl : getPlayers()) {
            pl.removeController(p);
        }

        final Map<AbilityKey, Object> runParams = AbilityKey.mapFromPlayer(p);
        runParams.put(AbilityKey.LastStateBattlefield, triggerList.getLastStateBattlefield());
        getTriggerHandler().runTrigger(TriggerType.LosesGame, runParams, false);

        getTriggerHandler().onPlayerLost(p);
    }

    /**
     * Fire only the events after they became real for gamestate and won't get replaced.<br>
     * The events are sent to UI, log and sound system. Network listeners are under development.
     */
    public void fireEvent(final Event event) {
        events.post(event);
    }
    public void subscribeToEvents(final Object subscriber) {
        events.register(subscriber);
    }

    public GameRules getRules() {
        return rules;
    }

    public List<Card> getActivePlanes() {
        return activePlanes;
    }
    public void setActivePlanes(List<Card> activePlane0) {
        activePlanes = activePlane0;
    }

    public GameStage getAge() {
        return age;
    }
    public void setAge(GameStage value) {
        age = value;
    }

    private int cardIdCounter = 0, hiddenCardIdCounter = 0;
    public int nextCardId() {
        return ++cardIdCounter;
    }
    public int nextHiddenCardId() {
        return ++hiddenCardIdCounter;
    }

    public Multimap<Player, Card> chooseCardsForAnte(final boolean matchRarity, final boolean includeBasicLands) {
        Multimap<Player, Card> anteed = ArrayListMultimap.create();

        if (matchRarity) {
            boolean onePlayerHasTimeShifted = false;

            List<CardRarity> validRarities = new ArrayList<>(Arrays.asList(CardRarity.values()));
            for (final Player player : getPlayers()) {
                final Set<CardRarity> playerRarity = getValidRarities(player.getCardsIn(ZoneType.Library));
                if (!onePlayerHasTimeShifted) {
                    onePlayerHasTimeShifted = playerRarity.contains(CardRarity.Special);
                }
                validRarities.retainAll(playerRarity);
            }

            if (validRarities.size() == 0) { //If no possible rarity matches were found, use the original method to choose antes
                for (Player player : getPlayers()) {
                    chooseRandomCardsForAnte(player, anteed, includeBasicLands);
                }
                return anteed;
            }

            //If possible, don't ante basic lands (unless the option to include them is enabled)
            if (!includeBasicLands) {
                if (validRarities.size() > 1) {
                    validRarities.remove(CardRarity.BasicLand);
                } else if (validRarities.size() == 1 && validRarities.get(0) == CardRarity.BasicLand) {
                    for (Player player : getPlayers()) {
                        chooseRandomCardsForAnte(player, anteed, includeBasicLands);
                    }
                    return anteed;
                }
            }

            if (validRarities.contains(CardRarity.Special)) {
                onePlayerHasTimeShifted = false;
            }

            CardRarity anteRarity = validRarities.get(MyRandom.getRandom().nextInt(validRarities.size()));

            System.out.println("Rarity chosen for ante: " + anteRarity.name());

            for (final Player player : getPlayers()) {
                CardCollection library = new CardCollection(player.getCardsIn(ZoneType.Library));
                CardCollection toRemove = new CardCollection();

                //Remove all cards that aren't of the chosen rarity
                for (Card card : library) {
                    if (onePlayerHasTimeShifted && card.getRarity() == CardRarity.Special) {
                        //Since Time Shifted cards don't have a traditional rarity, they're wildcards
                        continue;
                    } else if (anteRarity == CardRarity.MythicRare || anteRarity == CardRarity.Rare) {
                        //Rare and Mythic Rare cards are considered the same rarity, just as in booster packs
                        //Otherwise it's possible to never lose Mythic Rare cards if you choose opponents carefully
                        //It also lets you win Mythic Rare cards when you don't have any to ante
                        if (card.getRarity() != CardRarity.MythicRare && card.getRarity() != CardRarity.Rare) {
                            toRemove.add(card);
                        }
                    } else {
                        if (card.getRarity() != anteRarity) {
                            toRemove.add(card);
                        }
                    }
                }

                library.removeAll(toRemove);

                if (library.size() > 0) { //Make sure that matches were found. If not, use the original method to choose antes
                    Card ante = library.get(MyRandom.getRandom().nextInt(library.size()));
                    anteed.put(player, ante);
                } else {
                    chooseRandomCardsForAnte(player, anteed, includeBasicLands);
                }
            }
        }
        else {
            for (Player player : getPlayers()) {
                chooseRandomCardsForAnte(player, anteed, includeBasicLands);
            }
        }
        return anteed;
    }

    private void chooseRandomCardsForAnte(final Player player, final Multimap<Player, Card> anteed, final boolean includeBasicLands) {
        final CardCollectionView lib = player.getCardsIn(ZoneType.Library);
        if (includeBasicLands) {
            Card ante = Aggregates.random(lib);
            if (ante != null) {
                anteed.put(player, ante);
            }
            return;
        }
        Predicate<Card> goodForAnte = CardPredicates.BASIC_LANDS.negate();
        Card ante = Aggregates.random(IterableUtil.filter(lib, goodForAnte));
        if (ante == null) {
            fireEvent(new GameEventAddLog(GameLogEntryType.ANTE, "Only basic lands found. Will ante one of them"));
            ante = Aggregates.random(lib);
        }
        anteed.put(player, ante);
    }

    private static Set<CardRarity> getValidRarities(final Iterable<Card> cards) {
        final Set<CardRarity> rarities = new HashSet<>();
        for (final Card card : cards) {
            if (card.getRarity() == CardRarity.Rare || card.getRarity() == CardRarity.MythicRare) {
                //Since both rare and mythic rare are considered the same, adding both rarities
                //massively increases the odds chances of the game picking rare cards to ante.
                //This is a little unfair, so we add just one of the two.
                rarities.add(CardRarity.Rare);
            } else {
                rarities.add(card.getRarity());
            }
        }
        return rarities;
    }

    public void clearCaches() {
        lastStateBattlefield.clear();
        lastStateGraveyard.clear();
        //playerCache.clear();
    }

    // Does the player control any cards that care about the order of cards in the graveyard?
    public boolean isGraveyardOrdered(final Player p) {
        for (Card c : p.getAllCards()) {
            if (c.hasSVar("NeedsOrderedGraveyard")) {
                return true;
            } else if (c.getOriginalState(CardStateName.Original).hasSVar("NeedsOrderedGraveyard")) {
                return true;
            }
        }
        for (Card c : p.getOpponents().getCardsIn(ZoneType.Battlefield)) {
            // Bone Dancer is important when an opponent has it active on the battlefield
            if ("opponent".equalsIgnoreCase(c.getSVar("NeedsOrderedGraveyard"))) {
                return true;
            }
        }
        return false;
    }

    public Player getControlVote() {
        Player result = null;
        long maxValue = 0;
        for (Player p : getPlayers()) {
            Long v = p.getHighestControlVote();
            if (v != null && v > maxValue) {
                maxValue = v;
                result = p;
            }
        }
        return result;
    }

    public void incPiledGuessedSA() {
        numPiledGuessedSA++;
    }
    public int getNumPiledGuessedSA() {
        return numPiledGuessedSA;
    }
    public void resetNumPiledGuessedSA() {
        numPiledGuessedSA = 0;
    }

    // The Game-Changing Host: the spells and abilities that resolved this turn, in order
    private final List<SpellAbility> resolvedThisTurn = Lists.newArrayList();
    public List<SpellAbility> getResolvedThisTurn() {
        return resolvedThisTurn;
    }

    public void onCleanupPhase() {
        if (judge != null) {
            judge.onEndOfTurn();
        }
        resolvedThisTurn.clear();
        resetNumPiledGuessedSA();
        clearLeftBattlefieldThisTurn();
        clearLeftGraveyardThisTurn();
        clearCountersThisTurn();
        clearGlobalDamageHistory();
        // some cards need this info updated even after a player lost, so don't skip them
        for (Player player : getRegisteredPlayers()) {
            // Runed Terror: other players' turns are still under way, so only this turn's player resets
            if (!getPhaseHandler().isSequentialPhases() || getPhaseHandler().isPlayerTurn(player)) {
                player.onCleanupPhase();
            }
        }
        for (final Card c : getCardsIncludePhasingIn(ZoneType.Battlefield)) {
            // under shared team turns this was also the turn of the card's controller
            c.onCleanupPhase(getPhaseHandler().isPlayerTurn(c.getController()) ? c.getController() : getPhaseHandler().getPlayerTurn());
        }
        for (final Card card : getCardsInGame()) {
            card.resetActivationsPerTurn();
        }
    }

    public void addCounterAddedThisTurn(Player putter, CounterType cType, Card card, Integer value) {
        if (putter == null || card == null || value <= 0) {
            return;
        }
        List<Pair<Card, Integer>> result = countersAddedThisTurn.get(cType, putter);
        if (result == null) {
            result = Lists.newArrayList();
            countersAddedThisTurn.put(cType, putter, result);
        }
        result.add(Pair.of(CardCopyService.getLKICopy(card), value));
    }

    public int getCounterAddedThisTurn(CounterType cType, String validPlayer, String validCard, Card source, Player sourceController, CardTraitBase ctb) {
        int result = 0;
        Set<CounterType> types;
        if (cType == null) {
            types = countersAddedThisTurn.rowKeySet();
        } else if (!countersAddedThisTurn.containsRow(cType)) {
            return result;
        } else {
            types = Sets.newHashSet(cType);
        }
        for (CounterType type : types) {
            for (Map.Entry<Player, List<Pair<Card, Integer>>> e : countersAddedThisTurn.row(type).entrySet()) {
                if (e.getKey().isValid(validPlayer.split(","), sourceController, source, ctb)) {
                    for (Pair<Card, Integer> p : e.getValue()) {
                        if (p.getKey().isValid(validCard.split(","), sourceController, source, ctb)) {
                            result += p.getValue();
                        }
                    }
                }
            }
        }
        return result;
    }
    public int getCounterAddedThisTurn(CounterType cType, Card card) {
        int result = 0;
        Set<CounterType> types;
        if (cType == null) {
            types = countersAddedThisTurn.rowKeySet();
        } else if (!countersAddedThisTurn.containsRow(cType)) {
            return result;
        } else {
            types = Sets.newHashSet(cType);
        }
        for (CounterType type : types) {
            for (List<Pair<Card, Integer>> l : countersAddedThisTurn.row(type).values()) {
                for (Pair<Card, Integer> p : l) {
                    if (p.getKey().equalsWithGameTimestamp(card)) {
                        result += p.getValue();
                    }
                }
            }
        }
        return result;
    }

    public void clearCountersThisTurn() {
        countersAddedThisTurn.clear();
        countersRemovedThisTurn.clear();
    }

    public void addCounterRemovedThisTurn(CounterType cType, Card card, Integer value) {
        countersRemovedThisTurn.put(cType, Pair.of(CardCopyService.getLKICopy(card), value));
    }
    public void addCounterRemovedThisTurn(CounterType cType, Player player, Integer value) {
        countersRemovedThisTurn.put(cType, Pair.of(player, value));
    }

    public int getCounterRemovedThisTurn(CounterType cType, String valid, Card source, Player sourceController, CardTraitBase ctb) {
        int result = 0;
        for (Pair<GameEntity, Integer> p : countersRemovedThisTurn.get(cType)) {
            if (p.getKey().isValid(valid.split(","), sourceController, source, ctb)) {
                result += p.getValue();
            }
        }
        return result;
    }

    /**
     * Gets the damage instances done this turn.
     * @param isCombat if true only combat damage matters, pass null for both
     * @param anyIsEnough if true returns early once result has an entry
     * @param validSourceCard
     * @param validTargetEntity
     * @param source
     * @param sourceController
     * @param ctb
     * @return List<Integer> for each source
     */
    public List<Integer> getDamageDoneThisTurn(Boolean isCombat, boolean anyIsEnough, String validSourceCard, String validTargetEntity, Card source, Player sourceController, CardTraitBase ctb) {
        final List<Integer> dmgList = Lists.newArrayList();
        for (CardDamageHistory cdh : globalDamageHistory) {
            int dmg = cdh.getDamageDoneThisTurn(isCombat, anyIsEnough, validSourceCard, validTargetEntity, source, sourceController, ctb);
            if (dmg == 0) {
                continue;
            }

            dmgList.add(dmg);

            if (anyIsEnough) {
                break;
            }
        }

        return dmgList;
    }

    public int getSingleMaxDamageDoneThisTurn() {
        return globalDamageHistory.stream().flatMap(cdh -> cdh.getAllDmgInstances().stream()).
                mapToInt(dmg -> dmg.getLeft()).max().orElse(0);
    }

    public void addGlobalDamageHistory(CardDamageHistory cdh, Pair<Integer, Boolean> dmg, Card source, GameEntity target) {
        globalDamageHistory.add(cdh);
        damageThisTurnLKI.put(dmg, Pair.of(source, target));
    }
    public void clearGlobalDamageHistory() {
        globalDamageHistory.clear();
        damageThisTurnLKI.clear();
    }

    public Pair<Card, GameEntity> getDamageLKI(Pair<Integer, Boolean> dmg) {
        return damageThisTurnLKI.get(dmg);
    }

    public Card getTopLibForPlayer(Player P) {
        return topLibsCast.get(P);
    }
    public void setTopLibsCast() {
        for (Player p : getPlayers()) {
            topLibsCast.put(p, p.getTopXCardsFromLibrary(1).isEmpty() ? null : p.getTopXCardsFromLibrary(1).get(0));
        }
    }
    public void clearTopLibsCast(SpellAbility sa) {
        // if nothing left to pay
        if (sa.getActivatingPlayer().getPaidForSA() == null) {
            topLibsCast.clear();
            for (Card c : facedownWhileCasting.keySet()) {
                // maybe it was discarded as payment?
                if (c.isInZone(ZoneType.Hand)) {
                    c.forceTurnFaceUp();

                    // If an effect allows or instructs a player to reveal the card as it’s being drawn,
                    // it’s revealed after the spell becomes cast or the ability becomes activated.
                    final Map<AbilityKey, Object> runParams = AbilityKey.mapFromCard(c);
                    runParams.put(AbilityKey.Number, facedownWhileCasting.get(c));
                    runParams.put(AbilityKey.Player, c.getOwner());
                    runParams.put(AbilityKey.CanReveal, true);
                    // need to hold trigger to clear list first
                    getTriggerHandler().runTrigger(TriggerType.Drawn, runParams, true);
                }
            }
            facedownWhileCasting.clear();
        }
    }
    public void addFacedownWhileCasting(Card c, int numDrawn) {
        facedownWhileCasting.put(c, numDrawn);
    }

    public boolean isDay() {
        return this.daytime != null && this.daytime == false;
    }
    public boolean isNight() {
        return this.daytime != null && this.daytime == true;
    }
    public boolean isNeitherDayNorNight() {
        return this.daytime == null;
    }

    public Boolean getDayTime() {
        return this.daytime;
    }
    public void setDayTime(Boolean value) {
        if (StaticAbilityCantChangeDayTime.cantChangeDay(this, value)) {
            return;
        }
        Boolean previous = this.daytime;
        this.daytime = value;

        if (previous != null && value != null && previous != value) {
            Map<AbilityKey, Object> params = AbilityKey.newMap();
            this.getTriggerHandler().runTrigger(TriggerType.DayTimeChanges, params, false);
        }
        if (!isNeitherDayNorNight())
            fireEvent(new GameEventDayTimeChanged(isDay()));
        else if (previous != null)
            fireEvent(new GameEventDayTimeChanged(null));
    }

    public boolean isVoid() {
        return getLeftBattlefieldThisTurn().stream().anyMatch(c -> !c.isLand()) ||
                getStack().getSpellsCastThisTurn().stream().anyMatch(SpellAbility::isWarp);
    }

    public int getAITimeout() {
        return AI_TIMEOUT;
    }
    public boolean getAIFlatMonteCarlo() {
        return AI_FLAT_MONTE_CARLO;
    }
    public boolean getAIFlatMonteCarloMax() {
        return AI_FLAT_MONTE_CARLO_MAX;
    }
    public boolean getAIFlatMonteCarloLite() {
        return AI_FLAT_MONTE_CARLO_LITE;
    }
    public boolean isNoGUIUser() {
        return noGUIUser;
    }
    public void setNoGUIUser() {
        noGUIUser = true;
    }
}
