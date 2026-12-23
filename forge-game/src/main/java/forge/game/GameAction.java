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

import com.google.common.collect.*;

import forge.GameCommand;
import forge.StaticData;
import forge.card.CardStateName;
import forge.card.CardType.Supertype;
import forge.card.ColorSet;
import forge.card.GamePieceType;
import forge.deck.DeckSection;
import forge.game.ability.AbilityFactory;
import forge.game.ability.AbilityKey;
import forge.game.ability.AbilityUtils;
import forge.game.ability.ApiType;
import forge.game.ability.SpellAbilityEffect;
import forge.game.card.*;
import forge.game.combat.Combat;
import forge.game.event.*;
import forge.game.extrahands.BackupPlanService;
import forge.game.judgetower.JudgeTowerOptions;
import forge.game.keyword.Keyword;
import forge.game.keyword.KeywordInterface;
import forge.game.mulligan.MulliganService;
import forge.game.player.*;
import forge.game.replacement.ReplacementEffect;
import forge.game.replacement.ReplacementResult;
import forge.game.replacement.ReplacementType;
import forge.game.spellability.SpellAbility;
import forge.game.spellability.SpellPermanent;
import forge.game.staticability.StaticAbilityCantDestroy;
import forge.game.staticability.StaticAbility;
import forge.game.staticability.StaticAbilityCountersRemain;
import forge.game.staticability.StaticAbilityLifelinkDamage;
import forge.game.staticability.StaticAbilityContinuous;
import forge.game.staticability.StaticAbilityGraveyardCombat;
import forge.game.staticability.StaticAbilityIgnoreStateBasedActions;
import forge.game.staticability.StaticAbilityLayer;
import forge.game.staticability.StaticAbilityMode;
import forge.game.staticability.StaticAbilityPlaceInProgram;
import forge.game.staticability.StaticAbilityTopLibraryOnBattlefield;
import forge.game.trigger.TriggerType;
import forge.game.zone.PlayerZone;
import forge.game.zone.PlayerZoneBattlefield;
import forge.game.zone.SharedPlayerZone;
import forge.game.zone.Zone;
import forge.game.zone.ZoneType;
import forge.item.PaperCard;
import forge.util.*;
import forge.util.collect.FCollection;
import forge.util.collect.FCollectionView;

import io.sentry.Breadcrumb;
import io.sentry.Sentry;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.tuple.ImmutablePair;
import org.jgrapht.alg.cycle.SzwarcfiterLauerSimpleCycles;
import org.jgrapht.graph.DefaultDirectedGraph;
import org.jgrapht.graph.DefaultEdge;

import java.util.*;
import java.util.function.Predicate;

/**
 * Methods for common actions performed during a game.
 *
 * @author Forge
 * @version $Id$
 */
public class GameAction {
    private final Game game;

    private boolean holdCheckingStaticAbilities = false;

    private final static Comparator<StaticAbility> effectOrder = Comparator.comparing(StaticAbility::isCharacteristicDefining).reversed()
            .thenComparing(StaticAbility::getTimestamp).thenComparing(StaticAbility::getId);

    // the layers whose card tables replay changes in (timestamp, static id) order, so application order shows
    private final static Set<StaticAbilityLayer> TABLE_ORDERED_LAYERS = EnumSet.of(StaticAbilityLayer.TYPE, StaticAbilityLayer.ABILITIES, StaticAbilityLayer.SETPT);
    // above any static id, so a late-applied effect sorts after everything else sharing its timestamp
    private final static long LATE_ORDER_BASE = 1L << 40;
    private long lateOrder = 0;

    public GameAction(Game game0) {
        game = game0;
    }

    public Card changeZone(final Zone zoneFrom, Zone zoneTo, final Card c, Integer position, SpellAbility cause) {
        return changeZone(zoneFrom, zoneTo, c, position, cause, null);
    }
    /**
     * The Grand Calcutron: a card put into the hand of a player whose hand is a program is revealed and placed
     * wherever in the program that player chooses.
     */
    private Integer programPosition(final Zone zoneTo, final Card c, final Integer position) {
        if (position != null || !zoneTo.is(ZoneType.Hand) || zoneTo.isEmpty()) {
            return position;
        }
        final Player p = zoneTo.getPlayer();
        if (p == null || !p.hasProgram() || !StaticAbilityPlaceInProgram.anyActive(game)) {
            return position;
        }
        final CardCollectionView program = zoneTo.getCards();
        final int index = Math.max(0, Math.min(program.size(), p.getController().chooseProgramPosition(c, program)));
        final String where = index == 0 ? "first" : index == program.size() ? "last"
                : "after " + program.get(index - 1).getName();
        game.getGameLog().add(GameLogEntryType.ZONE_CHANGE, p + " reveals " + c.getName() + " and places it " + where + " in their program.");
        return index;
    }

    private Card changeZone(final Zone zoneFrom, Zone zoneTo, final Card c, Integer position, SpellAbility cause, Map<AbilityKey, Object> params) {
        if (game.hasSharedZones() && zoneTo != null && !c.isToken()) {
            takeOwnership(zoneFrom, zoneTo, c, cause);
        }
        // Taught by ___: a commander enchantment stays attached to its commander as it moves between face-up zones
        final List<Card> followers = c.hasCardAttachments()
                ? CardLists.filter(c.getAttachedCards(), a -> a.hasSVar("CommanderEnchantment")) : List.of();
        final Card moved = changeZoneUnfollowed(zoneFrom, zoneTo, c, position, cause, params);
        if (moved != null) {
            for (final Card aura : followers) {
                followCommander(aura, moved);
            }
            if (moved.hasSVar("CommanderEnchantment") && moved.getEntityAttachedTo() instanceof Card commander) {
                followCommander(moved, commander);
            }
        }
        return moved;
    }

    /**
     * Dandan: the owner of a spell or of a permanent is the player who cast it (Secret Lair Dandan Deck rules,
     * 2026-03-15), and a card in a hand is that player's to cast. A permanent that wasn't cast (a land played, one put
     * onto the battlefield) is the one who put it there; a control change keeps the owner.
     */
    private void takeOwnership(final Zone zoneFrom, final Zone zoneTo, final Card c, final SpellAbility cause) {
        // Judge Tower's default is the same, "the player who last played it"; its house rules go by less
        final JudgeTowerOptions.Ownership model = game.getJudge() == null ? JudgeTowerOptions.Ownership.LAST_PLAYED
                : game.getJudge().getOptions().ownership;
        Player newOwner = null;
        if (zoneTo.is(ZoneType.Hand)) {
            newOwner = zoneTo.getPlayer();
        } else if (zoneTo.is(ZoneType.Battlefield)
                && (zoneFrom == null || !(zoneFrom.is(ZoneType.Stack) || zoneFrom.is(ZoneType.Battlefield)))) {
            if (model == JudgeTowerOptions.Ownership.LAST_PLAYED || (model == JudgeTowerOptions.Ownership.DREW_OR_REANIMATED
                    && zoneFrom != null && zoneFrom.is(ZoneType.Graveyard))) {
                newOwner = zoneTo.getPlayer();
            }
        } else if (zoneTo.is(ZoneType.Stack) && cause != null && cause.isSpell() && cause.getHostCard() == c
                && model == JudgeTowerOptions.Ownership.LAST_PLAYED) {
            newOwner = cause.getActivatingPlayer();
        }
        if (newOwner != null) {
            c.setOwner(newOwner);
        }
    }

    /**
     * Dandan: a card in the shared library or graveyard is every player's, so whoever takes it out by an effect that
     * goes by its owner ("return it to its owner's hand", "exile it") is taking their own card - it's theirs from then.
     */
    private void claimFromSharedZone(final Card c, final SpellAbility cause) {
        if (game.getJudge() != null && game.getJudge().getOptions().ownership != JudgeTowerOptions.Ownership.LAST_PLAYED) {
            return;
        }
        if (cause != null && cause.getActivatingPlayer() != null && c.getZone() instanceof SharedPlayerZone && !c.isToken()) {
            c.setOwner(cause.getActivatingPlayer());
        }
    }

    /**
     * Dandan: opening hands and cards several players draw at once are dealt from the shared library one at a time,
     * in turn order from whoever goes first or whose turn it is (Secret Lair Dandan Deck rules, 2026-03-15). counts
     * is in that order; returns what each player drew.
     */
    public Map<Player, CardCollection> dealCards(final Map<Player, Integer> counts, final SpellAbility cause,
            final Map<AbilityKey, Object> params) {
        final Map<Player, CardCollection> drawn = Maps.newLinkedHashMap();
        final Map<Player, Integer> left = Maps.newLinkedHashMap(counts);
        for (final Player p : counts.keySet()) {
            drawn.put(p, new CardCollection());
        }
        boolean dealing = true;
        while (dealing && !game.isGameOver()) {
            dealing = false;
            for (final Map.Entry<Player, Integer> e : left.entrySet()) {
                if (e.getValue() <= 0) {
                    continue;
                }
                final Player p = e.getKey();
                e.setValue(e.getValue() - 1);
                drawn.get(p).addAll(p.drawCards(1, cause, params == null ? AbilityKey.newMap() : params));
                dealing = true;
            }
        }
        return drawn;
    }

    /**
     * Puts a commander enchantment in the zone its commander is now in, still attached to it. A spell on the stack
     * leaves the Aura where it was; the library or a face-down card means it doesn't follow, and it falls off.
     */
    private void followCommander(final Card aura, final Card commander) {
        Card cur = game.getCardState(aura);
        final Zone to = commander.getZone();
        if (to == null || to.is(ZoneType.Library) || commander.isFaceDown() || !cur.isAura()) {
            if (cur.isAttachedToEntity() && cur.getEntityAttachedTo().equals(commander)) {
                cur.unattachFromEntity(commander);
            }
            return;
        }
        if (!to.is(ZoneType.Stack) && (cur.getZone() == null || !cur.getZone().is(to.getZoneType()))) {
            if (cur.isAttachedToEntity()) {
                cur.unattachFromEntity(cur.getEntityAttachedTo());
            }
            // attached first, so entering the battlefield doesn't ask what it enchants
            cur.attachToEntity(commander, null, true);
            cur = to.is(ZoneType.Battlefield) ? moveToPlay(cur, cur.getController(), null, null)
                    : moveTo(cur.getOwner().getZone(to.getZoneType()), cur, null);
            if (cur == null) {
                return;
            }
        }
        // the moved commander is a new object with the same id, which attachToEntity would take for the old one
        if (cur.getEntityAttachedTo() != commander) {
            if (cur.isAttachedToEntity()) {
                cur.unattachFromEntity(cur.getEntityAttachedTo());
            }
            cur.attachToEntity(commander, null, true);
        }
    }

    private Card changeZoneUnfollowed(final Zone zoneFrom, Zone zoneTo, final Card c, Integer position, SpellAbility cause, Map<AbilityKey, Object> params) {
        // 111.11. A copy of a permanent spell becomes a token as it resolves.
        // The token has the characteristics of the spell that became that token.
        // The token is not “created” for the purposes of any replacement effects or triggered abilities that refer to creating a token.
        if (c.isCopiedSpell() && zoneTo.is(ZoneType.Battlefield) && c.isPermanent() && cause != null && cause.isSpell() && c.equals(cause.getHostCard())) {
            c.setGamePieceType(GamePieceType.TOKEN);
        }

        if (c.isCopiedSpell() || (c.isImmutable() && zoneTo.is(ZoneType.Exile))) {
            // Remove Effect from command immediately, this is essential when some replacement
            // effects happen during the resolving of a spellability ("the next time ..." effect)
            if (zoneFrom != null) {
                zoneFrom.remove(c);
            }
            return c;
        }

        // dev mode
        if (zoneFrom == null && !c.isToken()) {
            zoneTo.add(c, programPosition(zoneTo, c, position), CardCopyService.getLKICopy(c));
            checkStaticAbilities();
            game.getTriggerHandler().registerActiveTrigger(c, true);
            game.fireEvent(new GameEventCardChangeZone(c, zoneFrom, zoneTo));
            return c;
        }

        // Interplanar: it enters onto the interplanar battlefield instead, whoever would have controlled it
        if (zoneTo.is(ZoneType.Battlefield) && (zoneFrom == null || !zoneFrom.is(ZoneType.Battlefield))
                && c.hasKeyword(Keyword.INTERPLANAR)) {
            zoneTo = game.getInterplanarPlayer().getZone(ZoneType.Battlefield);
        }
        boolean toBattlefield = zoneTo.is(ZoneType.Battlefield) || zoneTo.is(ZoneType.Merged);
        boolean fromBattlefield = zoneFrom != null && zoneFrom.is(ZoneType.Battlefield);
        boolean fromGraveyard = zoneFrom != null && zoneFrom.is(ZoneType.Graveyard);
        boolean wasFacedown = c.isFaceDown();
        // Masterful Ninja: abilities that care about a creature entering or leaving the battlefield don't notice
        // this move, so no replacement effects, zone-change triggers, or "entered/left this turn" records
        final boolean unnoticed = params != null && params.containsKey(AbilityKey.Unnoticed);

        // CR 800.4a objects owned by a player who left the game stay out of it
        if (c.getOwner() != null && !c.getOwner().isInGame()) {
            return c;
        }

        // Rule 111.8: A token that has left the battlefield can't move to another zone
        if (!c.isSpell() && c.isToken() && !fromBattlefield && zoneFrom != null && !zoneFrom.is(ZoneType.Stack)
                && (cause == null || !(cause instanceof SpellPermanent || cause.isCastFaceDown()) || !cause.isCastFromPlayEffect())
                && !forge.game.staticability.StaticAbilityTokensAreCards.applies(c)) {
            return c;
        }

        // Rules 304.4, 307.4: instants, sorceries can't enter the battlefield and remain
        // in their previous zone - unless a card says to put one there (Animate Spell; 101.1, the card wins).
        // One that also has a permanent type does enter (user ruling, Visitor from Planet Q's instant creatures)
        if (toBattlefield && (c.isInstant() || c.isSorcery()) && !c.getType().isPermanent()
                && (cause == null || !cause.hasParam("AllowNonPermanent"))) {
            return c;
        }

        // Yet Another Aether Vortex: a permanent put from the battlefield onto the top of its owner's
        // library never leaves the battlefield - it just becomes that library's top card as well, so
        // neither leave-the-battlefield nor enters-the-battlefield abilities trigger
        if (fromBattlefield && zoneTo.is(ZoneType.Library) && Integer.valueOf(0).equals(position)
                && c.getShadowZone() == null && !c.isToken()
                && c.getOwner().equals(zoneTo.getPlayer())
                && StaticAbilityTopLibraryOnBattlefield.qualifies(c)
                && StaticAbilityTopLibraryOnBattlefield.appliesTo(c.getOwner())) {
            zoneTo.addShadow(c, 0);
            return c;
        }

        // Masterful Ninja: a card that's on the battlefield and in its owner's hand at once is already where a
        // move between those two zones would put it, so it stays in both (Unsummon does nothing, for one)
        if (!unnoticed && fromBattlefield && isAlsoInHand(c) && (toBattlefield || zoneTo == c.getShadowZone())) {
            return c;
        }

        // Over My Dead Bodies: a creature card fighting from a graveyard is still only in that graveyard. Destroyed
        // or otherwise sent there, it's just removed from combat; sent anywhere else, it goes from the graveyard
        // (rulings: it never enters or leaves the battlefield)
        if (!unnoticed && fromBattlefield && isAlsoInGraveyard(c)) {
            final Zone graveyard = c.getShadowZone();
            final Card inGraveyard = endBattlefieldResidency(c);
            if (zoneTo == graveyard) {
                return inGraveyard;
            }
            return changeZone(graveyard, zoneTo, inGraveyard, position, cause, params);
        }

        CardCollectionView lastBattlefield = getLastState(AbilityKey.LastStateBattlefield, cause, params, false);
        CardCollectionView lastGraveyard = getLastState(AbilityKey.LastStateGraveyard, cause, params, false);

        //717.6. If a card with an Astrotorium card back would be put into a zone other than the battlefield, exile,
        //or the command zone from anywhere, instead its owner puts it into the junkyard.
        if ((c.getGamePieceType() == GamePieceType.ATTRACTION || c.getGamePieceType() == GamePieceType.CONTRAPTION)
                && !toBattlefield && !zoneTo.getZoneType().isPartOfCommandZone() && !zoneTo.is(ZoneType.Exile)) {
            //This should technically be a replacement effect, but with the "can apply more than once to the same event"
            //clause, this seems sufficient for now.
            //TODO: Figure out what on earth happens if you animate an attraction, mutate a creature/commander/token onto it, and it dies...
            return moveToJunkyard(c, cause, params);
        }

        if (c.isSplitCard() && toBattlefield && c.getCastSA() == null) {
            // need to set as empty room
            c.updateRooms();
        }

        boolean suppress = !c.isToken() && zoneFrom.equals(zoneTo);
        Card copied = null;
        Card lastKnownInfo = null;

        // get the LKI from above like ChangeZoneEffect
        if (params != null && params.containsKey(AbilityKey.CardLKI)) {
            lastKnownInfo = (Card) params.get(AbilityKey.CardLKI);
        } else if (toBattlefield && cause != null && cause.isReplacementAbility()) {
            // if to Battlefield and it is caused by an replacement effect,
            // try to get previous LKI if able
            ReplacementEffect re = cause.getReplacementEffect();
            if (ReplacementType.Moved.equals(re.getMode()) && cause.getReplacingObject(AbilityKey.CardLKI).equals(c)) {
                lastKnownInfo = (Card) cause.getReplacingObject(AbilityKey.CardLKI);
            }
        }

        // Don't copy Tokens, copy only cards leaving the battlefield
        // and returning to hand (to recreate their spell ability information)
        if (toBattlefield || (suppress && zoneTo.getZoneType().isHidden())) {
            copied = c;
            // Starting Town NPC's Adventure stays behind once the creature spell resolves (the same object)
            if (toBattlefield && c.getGrantedAdventure() != null) {
                Card.removeGrantedAdventure(c);
            }

            if (lastKnownInfo == null) {
                lastKnownInfo = CardCopyService.getLKICopy(c);
            }

            if (!StaticAbilityCountersRemain.countersRemain(lastKnownInfo, zoneTo)) {
                copied.clearCounters();
            }
            // a card turned face up before it enters was never a permanent turned face up
            copied.setTurnedFaceUpThisTurn(false);
        } else {
            // if from Battlefield to Graveyard and Card does exist in LastStateBattlefield
            // use that instead
            if (fromBattlefield) {
                int idx = lastBattlefield.indexOf(c);
                if (idx != -1) {
                    lastKnownInfo = lastBattlefield.get(idx);
                }
            }
            if (fromGraveyard) {
                int idx = lastGraveyard.indexOf(c);
                if (idx != -1) {
                    lastKnownInfo = lastGraveyard.get(idx);
                }
            }

            if (lastKnownInfo == null) {
                lastKnownInfo = CardCopyService.getLKICopy(c);
            }

            // LKI is only needed when something is moved from the battlefield.
            // also it does messup with Blink Effects like Eldrazi Displacer
            if (fromBattlefield && !zoneTo.is(ZoneType.Stack) && !zoneTo.is(ZoneType.Flashback)) {
                game.addChangeZoneLKIInfo(lastKnownInfo);
            }

            copied = new CardCopyService(c).copyCard(false);
            if (c.getBuiltOptions() != null) {
                applyBuild(copied, c.getBuiltOptions());
            }
            if (c.getGrantedAdventure() != null && (zoneTo.is(ZoneType.Stack)
                    || zoneTo.is(ZoneType.Exile) && zoneFrom != null && zoneFrom.is(ZoneType.Stack))) {
                Card.applyGrantedAdventure(copied, c.getGrantedAdventure());
            }

            copied.setGameTimestamp(c.getGameTimestamp());

            if (zoneTo.is(ZoneType.Stack)) {
                // try not to copy changed stats when moving to stack

                // copy exiled properties when adding to stack
                // will be cleanup later in MagicStack
                copied.setExiledWith(c.getExiledWith());
                copied.setExiledBy(c.getExiledBy());
                copied.setDrawnThisTurn(c.getDrawnThisTurn());

                // CR 707.12 casting of a card copy
                if (c.isRealToken()) {
                    copied.setCopiedPermanent(c.getCopiedPermanent());
                    //TODO: Feels like this should fit here and seems to work but it'll take a fair bit more testing to be sure.
                    //copied.setGamePieceType(GamePieceType.COPIED_SPELL);
                }

                if (cause != null && cause.isSpell() && c.equals(cause.getHostCard())) {
                    copied.setCastFrom(zoneFrom);
                    copied.setWasFirstOfProgram(zoneFrom != null && zoneFrom.is(ZoneType.Hand) && zoneFrom.getCards().indexOf(c) == 0);
                    copied.setCastSA(cause);
                    copied.setSplitStateToPlayAbility(cause);

                    // CR 112.2 A spell’s controller is, by default, the player who put it on the stack.
                    copied.setController(cause.getActivatingPlayer(), 0);

                    KeywordInterface kw = cause.getKeyword();
                    if (kw != null) {
                        copied.addKeywordForStaticAbility(kw);

                        // CR 400.7g If an effect grants a nonland card an ability that allows it to be cast,
                        // that ability will continue to apply to the new object that card became after it moved to the stack as a result of being cast this way.
                        if (!cause.isIntrinsic()) {
                            kw.setHostCard(copied);
                            copied.addChangedCardKeywordsInternal(List.of(kw), null, false, copied.getGameTimestamp(), kw.getStatic(), false);
                        }
                    }
                }
            } else if (c.isStaysTransformed()) {
                // Plant a Sapling: still upside down in its sleeve
                copied.setStaysTransformed(true);
                copied.setState(CardStateName.Backside, false);
                copied.setBackSide(true);
            } else if (copied.getCurrentStateName() != CardStateName.PreparedSpell) {
                // when a card leaves the battlefield, ensure it's in its original state
                copied.setState(CardStateName.Original, false);
                copied.setBackSide(false);
            }

            // need to copy counters when card enters another zone than hand or library
            if (StaticAbilityCountersRemain.countersRemain(lastKnownInfo, zoneTo)) {
                copied.setCounters(HashMultiset.create(lastKnownInfo.getCounters()));
            }

            // perpetual stuff
            if (c.hasIntensity()) {
                copied.setIntensity(c.getIntensity(false));
            }
            if (c.isSpecialized()) {
                copied.setState(c.getCurrentStateName(), false);
            }
            if (c.hasPerpetual()) {
                copied.setPerpetual(c);
            }
            // CR 123.5
            if (c.isStickered() && !zoneTo.getZoneType().isHidden()) {
                copied.setStickers(c);
            }
        }

        // ensure that any leftover keyword/type changes are cleared in the state view
        copied.updateStateForView();

        final Card staticEff = setupStaticEffect(copied, cause);

        // Aura entering indirectly
        // need to check before it enters
        if (copied.isAura() && !copied.isAttachedToEntity() && copied.getEnchantedZone() == null && toBattlefield
                && (zoneFrom == null || !zoneFrom.is(ZoneType.Stack))) {
            boolean found = false;
            if (game.getPlayers().stream().anyMatch(PlayerPredicates.canBeAttached(copied, null))) {
                found = true;
            }

            if (!found) {
                if (lastBattlefield.anyMatch(CardPredicates.canBeAttached(copied, null))) {
                    found = true;
                }
            }

            if (!found) {
                if (lastGraveyard.anyMatch(CardPredicates.canBeAttached(copied, null))) {
                    found = true;
                }
            }
            if (!found) {
                c.clearControllers();
                cleanStaticEffect(staticEff, copied);
                return c;
            }
        }

        GameEntityCounterTable table;
        if (params != null && params.containsKey(AbilityKey.CounterTable)) {
            table = (GameEntityCounterTable) params.get(AbilityKey.CounterTable);
        } else {
            table = new GameEntityCounterTable();
        }

        if (!suppress && !unnoticed) {
            // Temporary disable commander replacement effect
            // 903.9a
            if (fromBattlefield && !toBattlefield && c.isCommander() && c.hasMergedCard()) {
                c.getOwner().setCommanderReplacementSuppressed(true);
            }

            Map<AbilityKey, Object> repParams = AbilityKey.mapFromAffected(copied);
            repParams.put(AbilityKey.CardLKI, lastKnownInfo);
            repParams.put(AbilityKey.Cause, cause);
            repParams.put(AbilityKey.Origin, zoneFrom != null ? zoneFrom.getZoneType() : null);
            repParams.put(AbilityKey.Destination, zoneTo.getZoneType());
            if (toBattlefield) {
                repParams.put(AbilityKey.EffectOnly, true);
                repParams.put(AbilityKey.CounterTable, table);
                repParams.put(AbilityKey.CounterMap, table.column(copied));
            }
            if (params != null) {
                repParams.putAll(params);
            }

            // in addition to actual tokens, cards "made" by digital-only mechanics
            // are also added to inbound tokens so their etb replacements will work
            if (zoneFrom == null || zoneFrom.is(ZoneType.None)) {
                copied.getOwner().addInboundToken(copied);
            }
            ReplacementResult repres = game.getReplacementHandler().run(ReplacementType.Moved, repParams);
            copied.getOwner().removeInboundToken(copied);

            if (repres != ReplacementResult.NotReplaced && repres != ReplacementResult.Updated) {
                // reset failed manifested Cards back to original
                if ((c.isManifested() || c.isCloaked()) && !c.isInPlay()) {
                    c.forceTurnFaceUp();
                }

                if (repres == ReplacementResult.Prevented) {
                    c.clearControllers();
                    cleanStaticEffect(staticEff, copied);
                    if (cause != null) {
                        if (cause.hasParam("Transformed") || cause.hasParam("FaceDown")) {
                            c.setBackSide(false);
                            c.changeToState(CardStateName.Original);
                        }
                        unattachCardLeavingBattlefield(c, c);
                    }

                    if (c.isInZone(ZoneType.Stack) && !zoneTo.is(ZoneType.Graveyard)) {
                        return moveToGraveyard(c, cause, params);
                    }
                } else if (toBattlefield && !c.isInPlay()) {
                    // was replaced with another Zone Change
                    cleanStaticEffect(staticEff, copied);
                    if (c.removeChangedState()) {
                        c.updateStateForView();
                    }
                }

                return c;
            }
        }

        // CR 712.13a: an "enters transformed" replacement found this spell's back face is an instant or sorcery face
        if (copied.isTransformedEntryFailed()) {
            copied.setTransformedEntryFailed(false);
            if (toBattlefield && c.isInZone(ZoneType.Stack)) {
                c.clearControllers();
                cleanStaticEffect(staticEff, copied);
                return moveToGraveyard(c, cause, params);
            }
        }

        // Animate Library, Animate Graveyard: if the library or graveyard permanent would still go somewhere once
        // replacements have had their say, it doesn't - it just stops being a permanent, never a card in a zone
        if ((c.getGamePieceType() == GamePieceType.LIBRARY || c.getGamePieceType() == GamePieceType.GRAVEYARD) && !toBattlefield) {
            ceaseToExist(c, true);
            return c;
        }
        // Form of the Approach of the Second Sun: a player who is a card stops being one once they'd leave their library
        // (drawn, tutored, milled...). Drawing still sees them drawn, so the win trigger works.
        if (c.getGamePieceType() == GamePieceType.PERSON && !zoneTo.is(ZoneType.Library)) {
            ceaseToExist(c, true);
            return c;
        }

        if (!zoneTo.is(ZoneType.Stack)) {
            // reset timestamp in changezone effects so they have same timestamp if ETB simultaneously
            copied.setGameTimestamp(game.getNextTimestamp());
        }

        // Aura entering as Copy from stack
        // without targets it is sent to graveyard
        if (copied.isAura() && !copied.isAttachedToEntity() && copied.getEnchantedZone() == null && toBattlefield) {
            if (zoneFrom != null && zoneFrom.is(ZoneType.Stack) && game.getStack().isResolving(c)) {
                boolean found = false;
                if (game.getPlayers().stream().anyMatch(PlayerPredicates.canBeAttached(copied, null))) {
                    found = true;
                }
                if (lastBattlefield.anyMatch(CardPredicates.canBeAttached(copied, null))) {
                    found = true;
                }
                if (lastGraveyard.anyMatch(CardPredicates.canBeAttached(copied, null))) {
                    found = true;
                }
                if (!found) {
                    return moveToGraveyard(copied, cause, params);
                }
            }
            attachAuraOnIndirectETB(copied, params);
        }

        // Handle merged permanent here so all replacement effects are already applied.
        CardCollection mergedCards = null;
        // The Meld Hound: a creature spell melded with another card takes it along wherever the spell goes, too
        if ((fromBattlefield || zoneFrom != null && zoneFrom.is(ZoneType.Stack)) && !toBattlefield && c.hasMergedCard()) {
            mergedCards = new CardCollection(c.getMergedCards());
            // replace top card with copied card for correct name for human to choose
            mergedCards.set(mergedCards.indexOf(c), copied);
            // CR 725.3b
            if (cause != null && zoneTo.getZoneType() == ZoneType.Exile) {
                mergedCards = (CardCollection) cause.getHostCard().getController().getController().orderMoveToZoneList(mergedCards, zoneTo.getZoneType(), cause);
            } else {
                mergedCards = (CardCollection) c.getOwner().getController().orderMoveToZoneList(mergedCards, zoneTo.getZoneType(), cause);
            }
            // CR 123.5c
            if (copied.isStickered()) {
                Card keeper = c.getOwner().getController().chooseCardToKeepStickers(mergedCards);
                if (keeper != copied) {
                    keeper.takeStickersFrom(copied);
                }
            }
            mergedCards.set(mergedCards.indexOf(copied), c);
            if (cause != null) {
                // Replace sa targeting cards
                final SpellAbility saTargeting = cause.getSATargetingCard();
                if (saTargeting != null) {
                    saTargeting.getTargets().replaceTargetCard(c, mergedCards);
                }
                // Replace host remembered cards
                // But not replace RememberLKI, since it wants to refer to the last known info.
                Card hostCard = cause.getHostCard();
                if (!cause.hasParam("RememberLKI") && hostCard.isRemembered(c)) {
                    hostCard.removeRemembered(c);
                    hostCard.addRemembered(mergedCards);
                }
            }
        }

        if (zoneFrom != null) {
            if (fromBattlefield && game.getCombat() != null) {
                if (!toBattlefield) {
                    game.getCombat().saveLKI(lastKnownInfo);
                }
                game.getCombat().removeFromCombat(c);
            }
            if (zoneFrom.getZoneType().isDeck() && zoneFrom == zoneTo
                    && position.equals(zoneFrom.size()) && position != 0) {
                position--;
            }
            if (mergedCards != null) {
                for (final Card card : mergedCards) {
                    c.getOwner().getZone(ZoneType.Merged).remove(card);
                }
            }
            zoneFrom.remove(c);

            // cleanup Encoding
            if (c.hasEncodedCard()) {
                for (final Card e : c.getEncodedCards()) {
                    e.setEncodingCard(null);
                }
            }
            if (zoneFrom.is(ZoneType.Exile)) {
                Card e = c.getEncodingCard();
                if (e != null) {
                    e.removeEncodedCard(c);
                }
            }

            if (zoneFrom.is(ZoneType.Stack) && toBattlefield) {
                // CR 400.7b Effects from static abilities that grant an ability to a permanent spell that functions on the battlefield
                // continue to apply to the permanent that spell becomes
                Multimap<StaticAbility, KeywordInterface> addKw = MultimapBuilder.hashKeys().arrayListValues().build();
                for (KeywordInterface kw : c.getKeywords(Keyword.OFFSPRING)) {
                    if (!kw.isIntrinsic()) {
                        addKw.put(kw.getStatic(), kw);
                    }
                }
                if (!addKw.isEmpty()) {
                    for (Map.Entry<StaticAbility, Collection<KeywordInterface>> e : addKw.asMap().entrySet()) {
                        copied.addChangedCardKeywordsInternal(e.getValue(), null, false, copied.getGameTimestamp(), e.getKey(), true);
                    }
                }

                // CR 607.2q linked ability can find cards exiled as cost while it was a spell
                copied.addExiledCards(c.getExiledCards());
            }

            if (cause != null && cause.isCraft() && toBattlefield) { // retain cards crafted while ETB transformed
                copied.retainPaidList(cause, "ExiledCards");
            }
        }

        if (mergedCards != null) {
            // Move components of merged permanent here
            // Also handle 723.3e and 903.9a
            boolean wasToken = c.isToken();
            c.getOwner().setCommanderReplacementSuppressed(false);
            // Change zone of original card so components isToken() and isCommander() return correct value
            // when running replacement effects here
            c.setZone(zoneTo);
            for (final Card card : mergedCards) {
                if (card.isRealCommander()) {
                    card.setMoveToCommandZone(true);
                }
                // CR 727.3e & 903.9a
                if (wasToken && !card.isRealToken() || card.isRealCommander()) {
                    Map<AbilityKey, Object> repParams = AbilityKey.mapFromAffected(card);
                    repParams.put(AbilityKey.CardLKI, card);
                    repParams.put(AbilityKey.Cause, cause);
                    repParams.put(AbilityKey.Origin, zoneFrom != null ? zoneFrom.getZoneType() : null);
                    repParams.put(AbilityKey.Destination, zoneTo.getZoneType());

                    if (params != null) {
                        repParams.putAll(params);
                    }

                    ReplacementResult repres = game.getReplacementHandler().run(ReplacementType.Moved, repParams);
                    if (repres != ReplacementResult.NotReplaced) continue;
                }
                if (card == c) {
                    storeChangesZoneAll(copied, zoneFrom, zoneTo, params);
                    zoneTo.add(copied, programPosition(zoneTo, copied, position), toBattlefield ? null : lastKnownInfo); // the modified state of the card is also reported here (e.g. for Morbid + Awaken)
                } else {
                    // each card goes to its own owner's zone: Grusilda can combine cards from two graveyards, and an
                    // augment can go on another player's host
                    final Zone cardZoneTo = zoneTo.getPlayer() != null && !card.getOwner().equals(zoneTo.getPlayer())
                            ? card.getOwner().getZone(zoneTo.getZoneType()) : zoneTo;
                    storeChangesZoneAll(card, zoneFrom, cardZoneTo, params);
                    cardZoneTo.add(card, programPosition(cardZoneTo, card, position), CardCopyService.getLKICopy(card));
                    card.setState(CardStateName.Original, false);
                    card.setBackSide(false);
                    card.updateStateForView();
                    card.setZone(cardZoneTo);
                    continue;
                }
                card.setZone(zoneTo);
            }
            copied.clearMergedCards();
        } else {
            if (!suppress && !unnoticed) {
                storeChangesZoneAll(copied, zoneFrom, zoneTo, params);
            }
            // "enter the battlefield as a copy" - apply code here
            // but how to query for input here and continue later while the callers assume synchronous result?
            zoneTo.add(copied, programPosition(zoneTo, copied, position), toBattlefield ? null : lastKnownInfo); // the modified state of the card is also reported here (e.g. for Morbid + Awaken)
            c.setZone(zoneTo);
        }

        if (fromBattlefield) {
            if (!unnoticed) {
                game.addLeftBattlefieldThisTurn(lastKnownInfo);
            }
            // order here is important so it doesn't unattach cards that might have returned from UntilHostLeavesPlay
            unattachCardLeavingBattlefield(copied, c);
            c.runLeavesPlayCommands();
            separateBackFace(c, zoneTo, cause);

            if (copied.isTapped()) {
                copied.setTapped(false); //untap card after it leaves the battlefield if needed
                game.fireEvent(new GameEventCardTapped(c, false));
            }
        }
        if (fromGraveyard) {
            game.addLeftGraveyardThisTurn(lastKnownInfo);
        }

        if (c.hasMarkedColor()) {
            copied.setMarkedColors(c.getMarkedColors());
        }
        if (c.getLegacyWord() != null) {
            copied.setLegacyWord(c.getLegacyWord());
        }
        if (c.getMarkedNodes() > 0) {
            copied.setMarkedNodes(c.getMarkedNodes());
        }

        copied.updateStateForView();

        // we don't want always trigger before counters are placed
        game.getTriggerHandler().suppressMode(TriggerType.Always);
        // Need to apply any static effects to produce correct triggers
        checkStaticAbilities();

        // needed for counters + ascend
        if (!suppress && toBattlefield) {
            game.getTriggerHandler().registerActiveTrigger(copied, false);
        }

        // do ETB counters after zone add
        table.replaceCounterEffect(game, null, true, true, params);

        game.getTriggerHandler().clearSuppression(TriggerType.Always);

        // update static abilities after etb counters have been placed
        checkStaticAbilities();

        // CR 702.55c: a card stops haunting when it leaves exile (and Kaya, Ghost Haunter's ruling)
        if (zoneFrom != null && zoneFrom.is(ZoneType.Exile) && c.getHaunting() != null) {
            c.getHaunting().removeHauntedBy(c);
            c.setHaunting(null);
        }

        // Abian, Luvion Usurper: as it enters, with its loyalty on it, its controller becomes it
        if (toBattlefield && copied.isInPlay() && copied.getStaticAbilities().anyMatch(
                st -> st.checkMode(StaticAbilityMode.ControllerBecomesThis))) {
            becomeCard(copied.getController(), copied);
        }

        // CR 603.6b
        if (toBattlefield && !unnoticed) {
            zoneTo.saveLKI(copied, lastKnownInfo);
            if (Player.isScary(copied)) {
                for (final Player opp : copied.getController().getOpponents()) {
                    opp.becomeAfraidOf(copied.getController());
                }
            }
            if (copied.isRoom() && copied.getCastSA() != null) {
                copied.unlockRoom(copied.getCastSA().getActivatingPlayer(), copied.getCastSA().getCardStateName());
            }
        }

        // only now that the LKI preserved it
        if (!zoneTo.is(ZoneType.Stack)) {
            c.cleanupExiledWith();
        }

        if (c.isStickered() || copied.isStickered()) {
            Card.refreshSheetViews(copied.getOwner());
        }

        // play the change zone sound
        game.fireEvent(new GameEventCardChangeZone(c, zoneFrom, zoneTo));

        game.getTriggerHandler().clearActiveTriggers(copied, null);
        game.getTriggerHandler().registerActiveTrigger(copied, false);

        if (!suppress && !unnoticed) {
            final Map<AbilityKey, Object> runParams = AbilityKey.mapFromCard(copied);
            runParams.put(AbilityKey.CardLKI, lastKnownInfo);
            runParams.put(AbilityKey.Cause, cause);
            runParams.put(AbilityKey.Origin, zoneFrom != null ? zoneFrom.getZoneType().name() : null);
            runParams.put(AbilityKey.Destination, zoneTo.getZoneType().name());
            runParams.put(AbilityKey.IndividualCostPaymentInstance, game.costPaymentStack.peek());
            runParams.put(AbilityKey.MergedCards, mergedCards);
            if (params != null) {
                runParams.putAll(params);
            }
            game.getTriggerHandler().runTrigger(TriggerType.ChangesZone, runParams, true);
        }

        if (fromBattlefield && !zoneFrom.getPlayer().equals(zoneTo.getPlayer())) {
            final Map<AbilityKey, Object> runParams2 = AbilityKey.mapFromCard(lastKnownInfo);
            runParams2.put(AbilityKey.OriginalController, zoneFrom.getPlayer());
            if (params != null) {
                runParams2.putAll(params);
            }
            game.getTriggerHandler().runTrigger(TriggerType.ChangesController, runParams2, false);
        }

        if (zoneFrom == null) {
            return copied;
        }

        // CR 708.9 reveal face-down card leaving
        if (wasFacedown && (fromBattlefield || (zoneFrom.is(ZoneType.Stack) && !toBattlefield))) {
            Card revealLKI = CardCopyService.getLKICopy(c);
            revealLKI.forceTurnFaceUp();
            reveal(new CardCollection(revealLKI), revealLKI.getOwner(), true, "Face-down card leaves the " + zoneFrom.toString() + ": ");
        }

        if (fromBattlefield) {
            // Soulbond unpairing
            if (c.isPaired()) {
                c.getPairedWith().setPairedWith(null);
                if (!c.isRealToken()) {
                    c.setPairedWith(null);
                }
            }
            // Spin off Melded card
            if (c.getMeldedWith() != null) {
                // Other melded card needs to go "above" or "below" if Library or Graveyard
                Card unmeld = c.getMeldedWith();
                //c.setMeldedWith(null);
                ((PlayerZoneBattlefield)zoneFrom).removeFromMelded(unmeld);
                Integer unmeldPosition = position;
                if (unmeldPosition != null && (zoneTo.is(ZoneType.Library) || zoneTo.is(ZoneType.Graveyard))) {
                    // Ask controller if it wants to be on top or bottom of other meld.
                    unmeldPosition++;
                }
                // CR 123.5c
                boolean unmeldKeepsStickers = copied.isStickered() && c.getOwner().getController()
                        .chooseCardToKeepStickers(new CardCollection(List.of(copied, unmeld))) == unmeld;
                unmeld = changeZone(null, zoneTo, unmeld, position, cause, params);
                if (unmeldKeepsStickers && unmeld != null) {
                    unmeld.takeStickersFrom(copied);
                }
                storeChangesZoneAll(unmeld, zoneFrom, zoneTo, params);
            }
        } else if (toBattlefield) {
            for (Player p : game.getPlayers()) {
                copied.getDamageHistory().setNotAttackedSinceLastUpkeepOf(p);
                copied.getDamageHistory().setNotBlockedSinceLastUpkeepOf(p);
                copied.getDamageHistory().setNotBeenBlockedSinceLastUpkeepOf(p);
            }
        }

        // Cards not on the battlefield / stack should not have controller
        if (!zoneTo.is(ZoneType.Battlefield) && !zoneTo.is(ZoneType.Stack)) {
            copied.clearControllers();
        }
        // a spell resolving into a permanent keeps the same card object here, but it's a new object (CR 400.7),
        // so a number More or Less changed on the spell doesn't carry over
        if (!suppress) {
            copied.clearNumberNudges();
        }
        if (zoneTo.is(ZoneType.Library) && zoneTo.getPlayer() != null) {
            HeadBalance.cardsMayHaveGoneOnTop(zoneTo.getPlayer());
        }

        return copied;
    }

    private Card setupStaticEffect(Card copied, SpellAbility cause) {
        // CR 611.2e
        if (cause == null || !cause.hasParam("StaticEffect") || !copied.isPermanent()) {
            return null;
        }

        final Card source = cause.getHostCard();
        if (cause.hasParam("StaticEffectCheckSVar")) {
            String cmp = cause.getParamOrDefault("StaticEffectSVarCompare", "GE1");
            int lhs = AbilityUtils.calculateAmount(source, cause.getParam("StaticEffectCheckSVar"), cause);
            int rhs = AbilityUtils.calculateAmount(source, cmp.substring(2), cause);
            if (!Expressions.compare(lhs, cmp, rhs)) {
                return null;
            }
        }

        Long timestamp;
        // check if player ordered it manually
        if (cause.hasSVar("StaticEffectTimestamp"))  {
            // TODO the copied card won't have new timestamp yet
            timestamp = Long.parseLong(cause.getSVar("StaticEffectTimestamp"));
        } else {
            // else create default value (or realign)
            timestamp = game.getNextTimestamp();
            cause.setSVar("StaticEffectTimestamp", String.valueOf(timestamp));
        }
        String name = "Static Effect #" + cause.getId();
        // check if this isn't the first card being moved
        Optional<Card> opt = IterableUtil.tryFind(cause.getActivatingPlayer().getZone(ZoneType.Command).getCards(), CardPredicates.nameEquals(name));

        Card eff;
        if (opt.isPresent()) {
            eff = opt.get();
            // update in case player manually ordered
            eff.setLayerTimestamp(timestamp);
        } else {
            // otherwise create effect first
            eff = SpellAbilityEffect.createEffect(cause, source, cause.getActivatingPlayer(), name, source.getImageKey(), timestamp);
            eff.setRenderForUI(false);
            StaticAbility stAb = eff.addStaticAbility(AbilityUtils.getSVar(cause, cause.getParam("StaticEffect")));
            stAb.setActiveZone(EnumSet.of(ZoneType.Command));
            // needed for ETB lookahead like Bronzehide Lion
            stAb.putParam("AffectedZone", "All");
            eff.getOwner().getZone(ZoneType.Command).add(eff);
        }

        eff.addRemembered(copied);
        copied.addLeavesPlayCommand(() -> cleanStaticEffect(eff, copied));
        // refresh needed for canEnchant checks
        checkStaticAbilities(false, Sets.newHashSet(copied), new CardCollection(copied));
        return eff;
    }
    private void cleanStaticEffect(Card eff, Card copied) {
        if (eff != null) {
            eff.removeRemembered(copied);
            if (!eff.hasRemembered()) {
                exileEffect(eff);
            }
        }
    }

    private void storeChangesZoneAll(Card c, Zone zoneFrom, Zone zoneTo, Map<AbilityKey, Object> params) {
        if (params != null && params.containsKey(AbilityKey.InternalTriggerTable)) {
            ((CardZoneTable) params.get(AbilityKey.InternalTriggerTable)).put(zoneFrom != null ? zoneFrom.getZoneType() : null, zoneTo.getZoneType(), c);
        }
    }

    /**
     * Abian, Luvion Usurper: the player becomes the permanent - their life total becomes its loyalty, and from then on
     * each follows the other (its rulings) until it leaves the battlefield, when they're just a player again.
     */
    public void becomeCard(final Player p, final Card c) {
        if (p.getEmbodied() != null && p.getEmbodied() != c) {
            p.getEmbodied().setEmbodiedBy(null);
        }
        p.setEmbodied(c);
        p.setLife(c.getCounters(CounterEnumType.LOYALTY), null);
        c.setEmbodiedBy(p);
        c.syncLoyaltyToLife();
        game.getGameLog().add(GameLogEntryType.INFORMATION, p + " becomes " + c + ".");
    }

    private static void leaveEmbodiment(final Card c) {
        final Player p = c.getEmbodiedBy();
        if (p != null) {
            if (p.getEmbodied() != null && p.getEmbodied().equals(c)) {
                p.setEmbodied(null);
            }
            c.setEmbodiedBy(null);
        }
    }

    /** Werewhat: leaving the battlefield, the card that was its back face separates and goes to the same zone. */
    private void separateBackFace(final Card old, final Zone zoneTo, final SpellAbility cause) {
        final Card face = old.getBackFaceSource();
        if (face == null) {
            return;
        }
        old.setBackFaceSource(null);
        final Card current = game.getCardState(face, null);
        if (current != null && current.isInZone(ZoneType.Exile) && current.equalsWithGameTimestamp(face)) {
            moveTo(zoneTo.getZoneType(), current, cause, null);
        }
    }

    private static void unattachCardLeavingBattlefield(final Card copied, final Card old) {
        // Abian, Luvion Usurper: leaving the battlefield, you're just a player again; your life stays
        leaveEmbodiment(old);
        leaveEmbodiment(copied);
        // remove attachments from creatures
        copied.unAttachAllCards(old);

        // unenchant creature if moving aura
        if (copied.isAttachedToEntity()) {
            copied.unattachFromEntity(copied.getEntityAttachedTo());
        }
        // Soulmates: and the other creature it enchants
        old.unattachFromAllAlso();
        copied.unattachFromAllAlso();
    }

    public final Card moveTo(final Zone zoneTo, Card c, SpellAbility cause) {
        return moveTo(zoneTo, c, cause, AbilityKey.newMap());
    }
    public final Card moveTo(final Zone zoneTo, Card c, SpellAbility cause, Map<AbilityKey, Object> params) {
        // FThreads.assertExecutedByEdt(false); // This code must never be executed from EDT,
        // use FThreads.invokeInNewThread to run code in a pooled thread
        return moveTo(zoneTo, c, null, cause, params);
    }

    public final Card moveTo(final ZoneType name, final Card c, SpellAbility cause, Map<AbilityKey, Object> params) {
        return moveTo(name, c, 0, cause, params);
    }

    public final Card moveTo(final ZoneType name, final Card c, final int libPosition, SpellAbility cause, Map<AbilityKey, Object> params) {
        claimFromSharedZone(c, cause);
        // Call specific functions to set PlayerZone, then move onto moveTo
        try {
            return switch (name) {
                case Hand -> moveToHand(c, cause, params);
                case Library -> moveToLibrary(c, libPosition, cause, params);
                case Battlefield -> moveToPlay(c, c.getController(), cause, params);
                case Graveyard -> moveToGraveyard(c, cause, params);
                case Exile -> !c.canExiledBy(cause, true) ? null : exile(c, cause, params);
                case Stack -> moveToStack(c, cause, params);
                case PlanarDeck, SchemeDeck, AttractionDeck, ContraptionDeck, BoosterPile -> moveToVariantDeck(c, name, libPosition, cause, params);
                case Junkyard -> moveToJunkyard(c, cause, params);
                // keeps the params so the move is recorded for "until" returns (Side Quest sends a creature
                // out of the game until your next turn)
                case None -> moveTo(c.getOwner().getZone(name), c, cause, params);
                default -> moveTo(c.getOwner().getZone(name), c, cause); // sideboard will also get there
            };
        } catch (Exception e) {
            String msg = "GameAction:moveTo: Exception occurred";

            Breadcrumb bread = new Breadcrumb(msg);
            bread.setData("Card", c.getName());
            bread.setData("SA", cause.toString());
            bread.setData("ZoneType", name.name());
            bread.setData("Player", c.getOwner());
            Sentry.addBreadcrumb(bread);

            throw new RuntimeException("Error in GameAction moveTo " + c.getName() + " to Player Zone " + name.name(), e);
        }
    }

    private Card moveTo(final Zone zoneTo, Card c, Integer position, SpellAbility cause, Map<AbilityKey, Object> params) {
        // Ideally move to should never be called without a prevZone
        // Remove card from Current Zone, if it has one
        final Zone zoneFrom = game.getZoneOf(c);
        // String prevName = prev != null ? prev.getZoneName() : "";

        // Handle the case that one component of a merged permanent got take to the subgame
        if (zoneTo.is(ZoneType.Subgame) && (c.hasMergedCard() || c.isMerged())) {
            c.moveMergedToSubgame(cause);
        }

        c = changeZone(zoneFrom, zoneTo, c, position, cause, params);

        // need to refresh ability text for affected cards
        for (final StaticAbility stAb : c.getStaticAbilities()) {
            if (!stAb.checkConditions()) {
                continue;
            }

            if (stAb.checkMode(StaticAbilityMode.CantBlockBy)) {
                if (!stAb.hasParam("ValidAttacker") || (stAb.hasParam("ValidBlocker") && stAb.getParam("ValidBlocker").equals("Creature.Self"))) {
                    continue;
                }
                for (Card creature : IterableUtil.filter(game.getCardsIn(ZoneType.Battlefield), CardPredicates.CREATURES)) {
                    if (stAb.matchesValidParam("ValidAttacker", creature)) {
                        creature.updateAbilityTextForView();
                    }
                }
            }
            if (stAb.checkMode(StaticAbilityMode.MinMaxBlocker)) {
                for (Card creature : IterableUtil.filter(game.getCardsIn(ZoneType.Battlefield), CardPredicates.CREATURES)) {
                    if (stAb.matchesValidParam("ValidCard", creature)) {
                        creature.updateAbilityTextForView();
                    }
                }
            }
        }

        // CR 720.4a Move card in maingame if take card from subgame
        if (zoneFrom != null && zoneFrom.is(ZoneType.Sideboard) && game.getMaingame() != null) {
            Card maingameCard = c.getOwner().getMappingMaingameCard(c);
            if (maingameCard != null) {
                if (maingameCard.getZone().is(ZoneType.Stack)) {
                    game.getMaingame().getStack().remove(maingameCard);
                }
                game.getMaingame().getAction().moveTo(ZoneType.Subgame, maingameCard, null, params);
            }
        }

        if (c.isRealCommander()) {
            c.setMoveToCommandZone(true);
        }

        return c;
    }

    public final Card moveToStack(final Card c, SpellAbility cause) {
        Map<AbilityKey, Object> params = AbilityKey.newMap();
        params.put(AbilityKey.LastStateBattlefield, game.getLastStateBattlefield());
        params.put(AbilityKey.LastStateGraveyard, game.getLastStateGraveyard());
        return moveToStack(c, cause, params);
    }
    public final Card moveToStack(final Card c, SpellAbility cause, Map<AbilityKey, Object> params) {
        return moveTo(game.getStackZone(), c, cause, params);
    }

    public final Card moveToGraveyard(final Card c, SpellAbility cause) {
        return moveToGraveyard(c, cause, AbilityKey.newMap());
    }
    public final Card moveToGraveyard(final Card c, SpellAbility cause, Map<AbilityKey, Object> params) {
        final PlayerZone grave = c.getOwner().getZone(ZoneType.Graveyard);
        // must put card in OWNER's graveyard not controller's
        return moveTo(grave, c, cause, params);
    }

    public final Card moveToHand(final Card c, SpellAbility cause) {
        return moveToHand(c, cause, AbilityKey.newMap());
    }
    public final Card moveToHand(final Card c, SpellAbility cause, Map<AbilityKey, Object> params) {
        claimFromSharedZone(c, cause);
        final PlayerZone hand = c.getOwner().getZone(ZoneType.Hand);
        return moveTo(hand, c, cause, params);
    }

    public final Card moveToPlay(final Card c, SpellAbility cause, Map<AbilityKey, Object> params) {
        claimFromSharedZone(c, cause);
        return moveToPlay(c, c.getController(), cause, params);
    }
    public final Card moveToPlay(final Card c, final Player p, SpellAbility cause, Map<AbilityKey, Object> params) {
        // move to a specific player's Battlefield
        final PlayerZone play = p.getZone(ZoneType.Battlefield);
        return moveTo(play, c, cause, params);
    }

    /** Masterful Ninja: whether this permanent is also in its owner's hand right now. */
    public static boolean isAlsoInHand(final Card c) {
        return c.getShadowZone() != null && c.getShadowZone().is(ZoneType.Hand) && c.isInPlay();
    }

    /** Over My Dead Bodies: whether this permanent is a creature card fighting from its graveyard. */
    public static boolean isAlsoInGraveyard(final Card c) {
        return c.getShadowZone() != null && c.getShadowZone().is(ZoneType.Graveyard) && c.isInPlay();
    }

    /**
     * Masterful Ninja: "is on the battlefield and in your hand". The card really moves onto the battlefield and is
     * re-listed in the hand it came from, so it counts and can be chosen as a card in hand. Nothing notices it
     * entering (rulings). Returns the permanent, or null if it couldn't go.
     */
    public final Card putOntoBattlefieldAlsoInHand(final Card c, final Player controller, final SpellAbility cause) {
        if (c.getZone() == null || !c.getZone().is(ZoneType.Hand)) {
            return null;
        }
        return putOntoBattlefieldKeepingListing(c, controller, cause);
    }

    /** The card moves onto the battlefield unnoticed and stays listed where it was, at the same place. */
    private Card putOntoBattlefieldKeepingListing(final Card c, final Player controller, final SpellAbility cause) {
        final Zone from = c.getZone();
        if (from == null || c.getShadowZone() != null) {
            return null;
        }
        final int index = from.getCards().indexOf(c);
        final Map<AbilityKey, Object> params = AbilityKey.newMap();
        params.put(AbilityKey.Unnoticed, true);
        final Card inPlay = moveToPlay(c, controller, cause, params);
        if (inPlay == null || !inPlay.isInPlay()) {
            return null;
        }
        from.addShadow(inPlay, Math.min(Math.max(index, 0), from.size()));
        return inPlay;
    }

    /**
     * Masterful Ninja: the permanent stops being on the battlefield and is just a card in its owner's hand again,
     * keeping its place there. Nothing notices it leaving (rulings), but it is a new object as any card leaving
     * the battlefield is.
     */
    public final Card endAlsoInHand(final Card c) {
        if (!isAlsoInHand(c)) {
            return c;
        }
        return endBattlefieldResidency(c);
    }

    private Card endBattlefieldResidency(final Card c) {
        final Zone listing = c.getShadowZone();
        final int index = listing.getCards().indexOf(c);
        final Map<AbilityKey, Object> params = AbilityKey.newMap();
        params.put(AbilityKey.Unnoticed, true);
        // removing it from the battlefield ends its other listing as well, so that zone is one shorter
        return changeZone(c.getZone(), listing, c, Math.min(Math.max(index, 0), listing.size() - 1), null, params);
    }

    // Over My Dead Bodies: set while attackers or blockers are being declared, when graveyard creatures are on the
    // battlefield to be chosen without being in combat yet
    private boolean declaringGraveyardCombatants = false;

    /**
     * Goblin Haberdasher: "creatures you control wearing hats in their art have menace." Where the printing data can't
     * confirm a hat, the creature's controller is asked once (honor system; the answer stays with the card) - right
     * after attackers are declared, the first point menace matters, and only for an attacker a hat would actually
     * give something to.
     */
    public void askHatInArt(final Iterable<Card> attackers) {
        final List<StaticAbility> hatStatics = Lists.newArrayList();
        for (final Card ca : game.getCardsIn(ZoneType.STATIC_ABILITIES_SOURCE_ZONES)) {
            for (final StaticAbility st : ca.getStaticAbilities()) {
                if (st.checkConditions(StaticAbilityMode.Continuous) && st.getParamOrDefault("Affected", "").contains("HatInArt")) {
                    hatStatics.add(st);
                }
            }
        }
        if (hatStatics.isEmpty()) {
            return;
        }
        boolean answered = false;
        for (final Card c : attackers) {
            if (c.hasKnownHatInArt() || c.getHatInArtClaim() != null) {
                continue;
            }
            StaticAbility asker = null;
            c.setHatInArtClaim(true);
            for (final StaticAbility st : hatStatics) {
                if (c.isValid(st.getParam("Affected").split(","), st.getHostCard().getController(), st.getHostCard(), st)) {
                    asker = st;
                    break;
                }
            }
            c.setHatInArtClaim(null);
            if (asker == null) {
                continue;
            }
            final boolean hat = c.getController().getController().confirmStaticApplication(asker.getHostCard(), null,
                    "Is " + c.getName() + " wearing a hat in its art? (" + asker.getHostCard().getName() + ": a hat is "
                            + "worn on the head and isn't part of another garment - not a hood or a face mask - and a "
                            + "background character's doesn't count.)", "HatInArt");
            c.setHatInArtClaim(hat);
            game.getGameLog().add(GameLogEntryType.INFORMATION, c.getController() + (hat ? " says " : " says not: ")
                    + c.getName() + " is wearing a hat in its art.");
            answered = true;
        }
        if (answered) {
            checkStaticAbilities();
        }
    }

    /**
     * Over My Dead Bodies: puts the creature cards in this player's graveyard onto the battlefield, unnoticed and
     * still listed in the graveyard, so they can be declared as attackers or blockers. A card that has been in the
     * graveyard since before this turn isn't summoning sick. One that state-based actions would remove at once
     * can't attack or block (ruling), so it goes straight back. Call {@link #dismissGraveyardCombatants} with the
     * ones that weren't declared.
     */
    public final CardCollection enlistGraveyardCombatants(final Player p) {
        final CardCollection enlisted = new CardCollection();
        if (!StaticAbilityGraveyardCombat.anyActive(game)) {
            return enlisted;
        }
        declaringGraveyardCombatants = true;
        final int turn = game.getPhaseHandler().getTurn();
        for (final Card c : new CardCollection(p.getCardsIn(ZoneType.Graveyard))) {
            if (!c.isCreature() || c.getShadowZone() != null || c.getZone() == null || !c.getZone().is(ZoneType.Graveyard)) {
                continue;
            }
            final int since = c.getTurnInZone();
            final Card inPlay = putOntoBattlefieldKeepingListing(c, p, null);
            if (inPlay == null) {
                continue;
            }
            inPlay.setTurnInZone(since);
            inPlay.setSickness(since >= turn);
            enlisted.add(inPlay);
        }
        checkStaticAbilities();

        final CardCollection unfit = new CardCollection();
        for (final Card c : enlisted) {
            if (c.getNetToughness() <= 0) {
                unfit.add(c);
                continue;
            }
            if (c.getType().isLegendary()) {
                for (final Card other : p.getCardsIn(ZoneType.Battlefield)) {
                    if (other != c && !unfit.contains(other) && other.getType().isLegendary() && other.sharesNameWith(c)
                            && (!enlisted.contains(other) || enlisted.indexOf(other) < enlisted.indexOf(c))) {
                        unfit.add(c);
                        break;
                    }
                }
            }
        }
        for (final Card c : unfit) {
            endBattlefieldResidency(c);
            enlisted.remove(c);
        }
        return enlisted;
    }

    /** Over My Dead Bodies: these go back to being just creature cards in their graveyards. */
    public final void dismissGraveyardCombatants(final Iterable<Card> cards) {
        for (final Card c : new CardCollection(cards)) {
            if (isAlsoInGraveyard(c)) {
                endBattlefieldResidency(c);
            }
        }
        declaringGraveyardCombatants = false;
    }

    /**
     * Over My Dead Bodies: outside of declaring, a graveyard creature is on the battlefield only while it's
     * attacking or blocking and something still lets it fight. Removed from combat, at end of combat, or if Over My
     * Dead Bodies leaves, it's just dead again (rulings).
     */
    private boolean checkGraveyardCombatants() {
        if (declaringGraveyardCombatants) {
            return false;
        }
        final Combat combat = game.getCombat();
        final boolean fighting = combat != null && StaticAbilityGraveyardCombat.anyActive(game);
        final CardCollection idle = new CardCollection();
        for (final Card c : game.getCardsIn(ZoneType.Battlefield)) {
            if (isAlsoInGraveyard(c) && (!fighting || !(combat.isAttacking(c) || combat.isBlocking(c)))) {
                idle.add(c);
            }
        }
        for (final Card c : idle) {
            endBattlefieldResidency(c);
        }
        return !idle.isEmpty();
    }

    public final Card moveToBottomOfLibrary(final Card c, SpellAbility cause) {
        return moveToBottomOfLibrary(c, cause, AbilityKey.newMap());
    }
    public final Card moveToBottomOfLibrary(final Card c, SpellAbility cause, Map<AbilityKey, Object> params) {
        return moveToLibrary(c, -1, cause, params);
    }

    public final Card moveToLibrary(final Card c, SpellAbility cause) {
        return moveToLibrary(c, cause, AbilityKey.newMap());
    }
    public final Card moveToLibrary(final Card c, SpellAbility cause, Map<AbilityKey, Object> params) {
        return moveToLibrary(c, 0, cause, params);
    }
    public final Card moveToLibrary(Card c, int libPosition, SpellAbility cause) {
        return moveToLibrary(c, libPosition, cause, null);
    }
    public final Card moveToLibrary(Card c, int libPosition, SpellAbility cause, Map<AbilityKey, Object> params) {
        return moveToLibrary(c, c.getOwner().getZone(ZoneType.Library), libPosition, cause, params);
    }
    /** Into one particular library of its owner's (Split Screen). */
    public final Card moveToLibrary(Card c, final PlayerZone library, int libPosition, SpellAbility cause, Map<AbilityKey, Object> params) {
        // reordering within the library (Ponder, scry): where the card that was known to be on top is now, nobody is told
        if (c == c.getOwner().getKnownTopCard() && library.contains(c)) {
            c.getOwner().setKnownTopCard(null);
        }
        if (libPosition == -1 || libPosition > library.size()) {
            libPosition = library.size();
        }
        return changeZone(game.getZoneOf(c), library, c, libPosition, cause, params);
    }

    public final Card moveToVariantDeck(Card c, ZoneType zone, int deckPosition, SpellAbility cause, Map<AbilityKey, Object> params) {
        final PlayerZone deck = c.getOwner().getZone(zone);
        if (deckPosition == -1 || deckPosition > deck.size()) {
            deckPosition = deck.size();
        }
        return changeZone(game.getZoneOf(c), deck, c, deckPosition, cause, params);
    }

    public final Card moveToJunkyard(Card c, SpellAbility cause, Map<AbilityKey, Object> params) {
        final PlayerZone junkyard = c.getOwner().getZone(ZoneType.Junkyard);
        return moveTo(junkyard, c, cause, params);
    }

    public final CardCollection exile(final CardCollection cards, SpellAbility cause, Map<AbilityKey, Object> params) {
        CardCollection result = new CardCollection();
        for (Card card : cards) {
            result.add(exile(card, cause, params));
        }
        return result;
    }
    public final Card exile(final Card c, SpellAbility cause, Map<AbilityKey, Object> params) {
        final Zone origin = c.getZone();
        claimFromSharedZone(c, cause);
        final PlayerZone removed = c.getOwner().getZone(ZoneType.Exile);
        final Card copied = moveTo(removed, c, cause, params);

        if (c.isImmutable()) {
            return copied;
        }

        final Map<AbilityKey, Object> runParams = AbilityKey.mapFromCard(c);
        runParams.put(AbilityKey.Cause, cause);
        if (origin != null) { // is generally null when adding via dev mode
            runParams.put(AbilityKey.Origin, origin.getZoneType().name());
        }
        if (params != null) {
            runParams.putAll(params);
        }
        runParams.put(AbilityKey.CostStack, game.costPaymentStack);
        runParams.put(AbilityKey.IndividualCostPaymentInstance, game.costPaymentStack.peek());

        game.getTriggerHandler().runTrigger(TriggerType.Exiled, runParams, false);

        return copied;
    }

    public final Card exileEffect(final Card effect) {
        return exile(effect, null, null);
    }

    public final void moveToCommand(final Card effect, final SpellAbility sa) {
        game.getTriggerHandler().suppressMode(TriggerType.ChangesZone);
        moveTo(ZoneType.Command, effect, sa, null);
        effect.updateStateForView();
        game.getTriggerHandler().clearSuppression(TriggerType.ChangesZone);
    }

    public void ceaseToExist(Card c, boolean skipTrig) {
        if (c.isInZone(ZoneType.Stack)) {
            game.getStack().remove(c);
        }

        final Zone origin = c.getZone();
        // in some corner cases there's no zone yet (copied spell that failed targeting)
        if (origin != null) {
            origin.remove(c);
            c.setZone(c.getOwner().getZone(ZoneType.None));
            if (origin.is(ZoneType.Battlefield)) {
                c.runLeavesPlayCommands();
            }
        }

        // CR 603.6c other players LTB triggers should work
        if (!skipTrig) {
            CardCollectionView lastBattlefield = game.getLastStateBattlefield();
            int idx = lastBattlefield.indexOf(c);
            Card lki = null;
            if (idx != -1) {
                lki = lastBattlefield.get(idx);
            }
            if (lki == null) {
                lki = CardCopyService.getLKICopy(c);
            }
            game.addChangeZoneLKIInfo(lki);
            // CR 702.26k
            if (lki.isInPlay() && !lki.isPhasedOut()) {
                if (game.getCombat() != null) {
                    game.getCombat().saveLKI(lki);
                    game.getCombat().removeFromCombat(c);
                }
                // again, make sure no triggers run from cards leaving controlled by loser
                if (!lki.getController().equals(lki.getOwner())) {
                    game.getTriggerHandler().registerActiveLTBTrigger(lki);
                }
                final Map<AbilityKey, Object> runParams = AbilityKey.mapFromCard(c);
                runParams.put(AbilityKey.CardLKI, lki);
                runParams.put(AbilityKey.Origin, origin.getZoneType().name());
                game.getTriggerHandler().runTrigger(TriggerType.ChangesZone, runParams, false);
            }
        }
    }

    public final void controllerChangeZoneCorrection(final Card c) {
        System.out.println("Correcting zone for " + c.toString());
        final Player giver = c.takeControlGiver();
        final Zone oldBattlefield = game.getZoneOf(c);

        if (oldBattlefield == null || oldBattlefield.is(ZoneType.Stack)) {
            return;
        }

        final Player original = oldBattlefield.getPlayer();
        final Player controller = c.getController();
        if (original == null || controller == null || original.equals(controller)) {
            return;
        }
        final PlayerZone newBattlefield = controller.getZone(oldBattlefield.getZoneType());

        if (newBattlefield == null || oldBattlefield.equals(newBattlefield)) {
            return;
        }

        // 702.94e A paired creature becomes unpaired if any of the following occur:
        // another player gains control of it or the creature it’s paired with
        if (c.isPaired()) {
            Card partner = c.getPairedWith();
            c.setPairedWith(null);
            partner.setPairedWith(null);
            partner.updateStateForView();
        }

        // run Game Commands early
        c.runChangeControllerCommands();

        game.getTriggerHandler().suppressMode(TriggerType.ChangesZone);

        // a control change isn't a zone change, so a second residency (Masterful Ninja's hand, Yet Another
        // Aether Vortex's library) survives it; Zone.remove would otherwise end it
        final Zone shadow = c.getShadowZone();
        final int shadowIndex = shadow == null ? -1 : shadow.getCards().indexOf(c);
        oldBattlefield.remove(c);
        newBattlefield.add(c);
        if (shadow != null && shadowIndex >= 0) {
            shadow.addShadow(c, Math.min(shadowIndex, shadow.size()));
        }
        if (game.getPhaseHandler().inCombat()) {
            game.getCombat().removeFromCombat(c);
        }

        c.setCameUnderControlSinceLastUpkeep(true);
        c.handleChangedControllerSprocketReset();

        final Map<AbilityKey, Object> runParams = AbilityKey.mapFromCard(c);
        runParams.put(AbilityKey.OriginalController, original);
        if (original.equals(giver)) {
            runParams.put(AbilityKey.Donor, giver);
        }
        game.getTriggerHandler().runTrigger(TriggerType.ChangesController, runParams, false);

        game.getTriggerHandler().clearSuppression(TriggerType.ChangesZone);
    }

    // Temporarily disable (if mode = true) actively checking static abilities.
    private void setHoldCheckingStaticAbilities(boolean mode) {
        holdCheckingStaticAbilities = mode;
    }

    private boolean isCheckingStaticAbilitiesOnHold() {
        return holdCheckingStaticAbilities;
    }

    // This doesn't check layers or if the ability gets removed by other effects
    public boolean hasStaticAbilityAffectingZone(ZoneType zone, StaticAbilityLayer layer) {
        for (final Card ca : game.getCardsIn(ZoneType.STATIC_ABILITIES_SOURCE_ZONES)) {
            for (final StaticAbility stAb : ca.getStaticAbilities()) {
                if (!stAb.checkConditions(StaticAbilityMode.Continuous)) {
                    continue;
                }
                if (layer != null && !stAb.getLayers().contains(layer)) {
                    continue;
                }
                if (ZoneType.listValueOf(stAb.getParamOrDefault("AffectedZone", ZoneType.Battlefield.toString())).contains(zone)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Cheap pre-check for lookahead checks: does any continuous static ability that applies to {@code zone} (of any
     * layer) affect {@code card} as it is right now, for example a copy of a spell set up as if it were on the stack?
     * If none does, a full static check cannot change anything about that card. Deliberately conservative: it also
     * counts the card's own and hidden static abilities, and ignores layers, since an effect that does not touch the
     * card at first can only start to apply after another effect that does.
     */
    public boolean hasStaticAbilityAffectingCard(final ZoneType zone, final Card card) {
        final CardCollection preList = new CardCollection(card);
        for (final Card ca : Iterables.concat(game.getCardsIn(ZoneType.STATIC_ABILITIES_SOURCE_ZONES), preList)) {
            for (final StaticAbility stAb : Iterables.concat(ca.getStaticAbilities(), ca.getHiddenStaticAbilities())) {
                if (!stAb.checkConditions(StaticAbilityMode.Continuous)) {
                    continue;
                }
                if (!ZoneType.listValueOf(stAb.getParamOrDefault("AffectedZone", ZoneType.Battlefield.toString())).contains(zone)) {
                    continue;
                }
                if (StaticAbilityContinuous.getAffectedCards(stAb, preList).contains(card)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Cheap pre-check for the ETB replacement lookahead (CR 614.12): could a full static check with {@code lki} (the
     * card as it would be on the battlefield) substituted for {@code real} (the card where it is now) change
     * anything? It cannot when no continuous static ability applies to the LKI card, and neither version of the card
     * has continuous static abilities (or static commands) of its own that could start or stop affecting other
     * cards. Conservative: any doubt answers true.
     */
    public boolean canStaticLookaheadChangeAnything(final ZoneType zone, final Card lki, final Card real) {
        for (final Card c : new Card[] { lki, real }) {
            if (!c.getStaticCommandList().isEmpty()) {
                return true;
            }
            for (final StaticAbility stAb : Iterables.concat(c.getStaticAbilities(), c.getHiddenStaticAbilities())) {
                if (stAb.checkMode(StaticAbilityMode.Continuous)) {
                    return true;
                }
            }
        }
        return hasStaticAbilityAffectingCard(zone, lki);
    }

    public final void checkStaticAbilities() {
        checkStaticAbilities(true);
    }
    public final void checkStaticAbilities(final boolean runEvents) {
        checkStaticAbilities(runEvents, Sets.newHashSet(), CardCollection.EMPTY);
    }
    public final void checkStaticAbilities(final boolean runEvents, final Set<Card> affectedCards, final CardCollectionView preList) {
        checkStaticAbilities(runEvents, affectedCards, preList, null);
    }
    // Split Screen: no one is asked which library while continuous effects are being worked out
    private int checkingStaticAbilities = 0;
    public final boolean isCheckingStaticAbilities() {
        return checkingStaticAbilities > 0;
    }

    public final void checkStaticAbilities(final boolean runEvents, final Set<Card> affectedCards, final CardCollectionView preList, final Set<Card> enteringWith) {
        checkingStaticAbilities++;
        try {
            checkStaticAbilitiesNow(runEvents, affectedCards, preList, enteringWith);
        } finally {
            checkingStaticAbilities--;
        }
    }

    private void checkStaticAbilitiesNow(final boolean runEvents, final Set<Card> affectedCards, final CardCollectionView preList, final Set<Card> enteringWith) {
        if (isCheckingStaticAbilitiesOnHold()) {
            return;
        }
        if (game.isGameOver()) {
            return;
        }
        // before the layers, so Graveyard Busybody's own */* already counts every graveyard
        game.updateGraveyardHolder();
        game.getTracker().freeze(); //prevent views flickering during while updating for state-based effects

        final Map<StaticAbilityLayer, Set<Card>> affectedPerLayer = Maps.newHashMap();

        // remove old effects
        game.getStaticEffects().clearStaticEffects(affectedCards, affectedPerLayer);

        // search for cards with static abilities
        final FCollection<StaticAbility> staticAbilities = new FCollection<>();
        final CardCollection staticList = new CardCollection();
        Table<StaticAbility, StaticAbility, Set<StaticAbilityLayer>> dependencies = null;
        if (preList.isEmpty()) {
            dependencies = HashBasedTable.create();
        }

        game.forEachCardInGame(c -> {
            // need to get Card from preList if able
            final Card co = preList.get(c);
            for (StaticAbility stAb : co.getStaticAbilities()) {
                if (stAb.checkMode(StaticAbilityMode.Continuous) && stAb.zonesCheck()) {
                    staticAbilities.add(stAb);
                }
            }
            if (!co.getStaticCommandList().isEmpty()) {
                staticList.add(co);
            }
            for (StaticAbility stAb : co.getHiddenStaticAbilities()) {
                if (stAb.checkMode(StaticAbilityMode.Continuous) && stAb.zonesCheck()) {
                    staticAbilities.add(stAb);
                }
            }
            return true;
        }, true);

        staticAbilities.sort(effectOrder);

        final Map<StaticAbility, CardCollectionView> affectedPerAbility = Maps.newHashMap();
        for (final StaticAbilityLayer layer : StaticAbilityLayer.CONTINUOUS_LAYERS) {
            List<StaticAbility> toAdd = Lists.newArrayList();
            List<StaticAbility> staticsForLayer = Lists.newArrayList();
            long[] lastOrder = null;
            for (StaticAbility stAb : staticAbilities) {
                if (stAb.getLayers().contains(layer)) {
                    staticsForLayer.add(stAb);
                }
            }

            while (!staticsForLayer.isEmpty()) {
                StaticAbility stAb = staticsForLayer.get(0);
                // dependency with CDA seems unlikely
                if (!stAb.isCharacteristicDefining()) {
                    stAb = findStaticAbilityToApply(layer, staticsForLayer, preList, affectedPerAbility, dependencies);
                }
                staticsForLayer.remove(stAb);
                lastOrder = recordOrder(stAb, layer, lastOrder);
                final CardCollectionView previouslyAffected = affectedPerAbility.get(stAb);
                final CardCollectionView affectedHere;
                if (previouslyAffected == null) {
                    affectedHere = stAb.applyContinuousAbilityBefore(layer, enteringWith != null && enteringWith.contains(stAb.getHostCard()) ? CardCollection.EMPTY : preList);
                    if (affectedHere != null) {
                        affectedPerAbility.put(stAb, affectedHere);
                    }
                } else {
                    // CR 613.6 If an effect starts to apply in one layer and/or sublayer, it will continue to be applied
                    // to the same set of objects in each other applicable layer and/or sublayer,
                    // even if the ability generating the effect is removed during this process.
                    affectedHere = previouslyAffected;
                    stAb.applyContinuousAbility(layer, previouslyAffected);
                }
                if (affectedHere != null) {
                    affectedPerLayer.computeIfAbsent(layer, l -> Sets.newHashSet()).addAll(affectedHere);
                    for (final Card c : affectedHere) {
                        for (final StaticAbility st2 : c.getStaticAbilities()) {
                            if (!staticAbilities.contains(st2) && !toAdd.contains(st2) && st2.checkMode(StaticAbilityMode.Continuous) && st2.zonesCheck()) {
                                toAdd.add(st2);
                                // CR 613.7a: a gained ability waits its turn by its own timestamp among the effects still to apply here
                                if (st2.getLayers().contains(layer)) {
                                    int index = 0;
                                    while (index < staticsForLayer.size() && effectOrder.compare(staticsForLayer.get(index), st2) <= 0) {
                                        index++;
                                    }
                                    staticsForLayer.add(index, st2);
                                }
                            }
                        }
                    }
                }
                // CR 613.8c After each effect is applied, the order of remaining effects is reevaluated
                // and may change if an effect that has not yet been applied becomes
                // dependent on or independent of one or more other effects that have not yet been applied.
            }
            staticAbilities.addAll(toAdd);
            // gained abilities join the later layers in timestamp order, not after everything else
            staticAbilities.sort(effectOrder);
            for (Player p : game.getPlayers()) {
                p.afterStaticAbilityLayer(layer);
            }
        }

        for (final CardCollectionView affected : affectedPerAbility.values()) {
            if (affected != null) {
                affected.forEach(affectedCards::add);
            }
        }

        for (final Card c : staticList) {
            List<Object[]> toRemove = Lists.newArrayList();
            for (Object[] staticCheck : c.getStaticCommandList()) {
                final String leftVar = (String) staticCheck[0];
                final String rightVar = (String) staticCheck[1];
                final Card affected = (Card) staticCheck[2];
                // calculate the affected card
                final int sVar = AbilityUtils.calculateAmount(affected, leftVar, null);
                final String svarOperator = rightVar.substring(0, 2);
                final String svarOperand = rightVar.substring(2);
                final int operandValue = AbilityUtils.calculateAmount(c, svarOperand, null);
                if (Expressions.compare(sVar, svarOperator, operandValue)) {
                    ((GameCommand) staticCheck[3]).run();
                    toRemove.add(staticCheck);
                    affectedCards.add(c);
                }
            }
            c.getStaticCommandList().removeAll(toRemove);
        }

        // preList means that this is run by a pre Check with LKI objects
        // in that case Always trigger should not Run
        if (preList.isEmpty()) {
            for (Player p : game.getPlayers()) {
                for (Card c : p.getCardsIn(ZoneType.Battlefield).threadSafeIterable()) {
                    if (!c.getController().equals(p)) {
                        controllerChangeZoneCorrection(c);
                        affectedCards.add(c);
                    }
                    if (c.isCreature() && c.isPaired()) {
                        Card partner = c.getPairedWith();
                        // a battlebonded battle stays paired for as long as its controller controls both
                        if ((!partner.isCreature() && !partner.isBattle()) || c.getController() != partner.getController() || !c.isInPlay()) {
                            c.setPairedWith(null);
                            partner.setPairedWith(null);
                            affectedCards.add(c);
                        }
                    }
                }
            }

            final Map<AbilityKey, Object> runParams = AbilityKey.newMap();
            game.getTriggerHandler().runTrigger(TriggerType.Always, runParams, false);

            game.getTriggerHandler().runTrigger(TriggerType.Immediate, runParams, false);

            game.getView().setDependencies(dependencies);
        }

        CardCollection affectedKeywords = new CardCollection();
        CardCollection affectedPT = new CardCollection();
        if (affectedPerLayer.containsKey(StaticAbilityLayer.TEXT)) {
            affectedPerLayer.get(StaticAbilityLayer.TEXT).forEach(Card::updateNameforView);
            affectedKeywords.addAll(affectedPerLayer.get(StaticAbilityLayer.TEXT));
            affectedPT.addAll(affectedPerLayer.get(StaticAbilityLayer.TEXT));
        }
        if (affectedPerLayer.containsKey(StaticAbilityLayer.TYPE)) {
            affectedPerLayer.get(StaticAbilityLayer.TYPE).forEach(Card::updateTypesForView);
            // setting Basic Land Type case
            affectedKeywords.addAll(affectedPerLayer.get(StaticAbilityLayer.TYPE));
            affectedPT.addAll(affectedPerLayer.get(StaticAbilityLayer.TYPE));
        }
        if (affectedPerLayer.containsKey(StaticAbilityLayer.ABILITIES)) {
            affectedKeywords.addAll(affectedPerLayer.get(StaticAbilityLayer.ABILITIES));
        }
        // Update P/T and type in the view only once after all the cards have been processed, to avoid flickering
        if (affectedPerLayer.containsKey(StaticAbilityLayer.CHARACTERISTIC)) {
            affectedPT.addAll(affectedPerLayer.get(StaticAbilityLayer.CHARACTERISTIC));
        }
        if (affectedPerLayer.containsKey(StaticAbilityLayer.SETPT)) {
            affectedPT.addAll(affectedPerLayer.get(StaticAbilityLayer.SETPT));
        }
        if (affectedPerLayer.containsKey(StaticAbilityLayer.MODIFYPT)) {
            affectedPT.addAll(affectedPerLayer.get(StaticAbilityLayer.MODIFYPT));
        }
        /*
        if (affectedPerLayer.containsKey(StaticAbilityLayer.SWITCHPT)) {
            affectedPT.addAll(affectedPerLayer.get(StaticAbilityLayer.SWITCHPT));
        }
        //*/
        affectedPT.forEach(Card::updatePTforView);
        affectedKeywords.forEach(Card::updateKeywords);

        if (affectedPerLayer.containsKey(StaticAbilityLayer.RULES)) {
            affectedPerLayer.get(StaticAbilityLayer.RULES).forEach(Card::updateNonAbilityTextForView);
        }
        // TODO filter out old copies from zone change

        // after the layers, so it sees which permanents are creatures
        forge.game.staticability.StaticAbilityAreTokens.sync(game);

        if (runEvents && !affectedCards.isEmpty()) {
            game.fireEvent(new GameEventCardStatsChanged(affectedCards));
        }
        game.getTracker().unfreeze();
    }

    private StaticAbility findStaticAbilityToApply(StaticAbilityLayer layer, List<StaticAbility> staticsForLayer, CardCollectionView preList, Map<StaticAbility, CardCollectionView> affectedPerAbility,
                                                   Table<StaticAbility, StaticAbility, Set<StaticAbilityLayer>> dependencies) {
        StaticAbility first = staticsForLayer.get(0);
        if (staticsForLayer.size() == 1) {
            return first;
        }
        if (!StaticAbilityLayer.CONTINUOUS_LAYERS_WITH_DEPENDENCY.contains(layer)) {
            return first;
        }
        // CR 611.2c continuous effects from resolved abilities always affect the same objects the same way
        Predicate<StaticAbility> isResolved = stAb -> stAb.getHostCard().isImmutable() && !stAb.getHostCard().isEmblem();
        if (isResolved.test(first)) {
            return first;
        }

        DefaultDirectedGraph<StaticAbility, DefaultEdge> dependencyGraph = new DefaultDirectedGraph<>(DefaultEdge.class);

        for (StaticAbility stAb : staticsForLayer) {
            dependencyGraph.addVertex(stAb);

            if (isResolved.test(stAb)) {
                continue;
            }

            boolean exists = stAb.getHostCard().getStaticAbilities().contains(stAb);
            boolean compareAffected = false;
            final CardCollectionView previouslyAffected = affectedPerAbility.get(stAb);
            CardCollectionView affectedHere = previouslyAffected;
            if (affectedHere == null) {
                affectedHere = StaticAbilityContinuous.getAffectedCards(stAb, preList);
                compareAffected = true;
            }
            Iterable<Object> effectResults = generateContinuousEffectChanges(layer, stAb, preList, previouslyAffected);

            for (StaticAbility otherStAb : staticsForLayer) {
                if (stAb == otherStAb) {
                    continue;
                }

                boolean removeFull = true;
                CardCollectionView affectedOther = affectedPerAbility.get(otherStAb);
                if (affectedOther == null) {
                    affectedOther = otherStAb.applyContinuousAbilityBefore(layer, preList);
                    if (affectedOther == null) {
                        // ability was removed
                        continue;
                    }
                } else {
                    removeFull = false;
                    otherStAb.applyContinuousAbility(layer, affectedOther);
                }

                // CR 613.8a An effect is said to "depend on" another if
                // * (a) + (c) already handled *
                // (b) applying the other would change the text or the existence of the first effect...
                // (CR 613.6: once an effect has started applying in an earlier layer, losing its ability doesn't end it)
                boolean dependency = compareAffected && exists != stAb.getHostCard().getStaticAbilities().contains(stAb);
                // ...what it applies to...
                if (!dependency && compareAffected) {
                    CardCollectionView affectedAfterOther = StaticAbilityContinuous.getAffectedCards(stAb, preList);
                    dependency = !Iterators.elementsEqual(affectedHere.iterator(), affectedAfterOther.iterator());
                }
                // ...or what it does to any of the things it applies to
                if (!dependency) {
                    Iterable<Object> effectResultsAfterOther = generateContinuousEffectChanges(layer, stAb, preList, previouslyAffected);
                    dependency = !effectResults.equals(effectResultsAfterOther);
                }

                if (dependency) {
                    dependencyGraph.addVertex(otherStAb);
                    dependencyGraph.addEdge(stAb, otherStAb);
                    if (dependencies != null) {
                        if (dependencies.contains(stAb, otherStAb)) {
                            dependencies.get(stAb, otherStAb).add(layer);
                        } else {
                            dependencies.put(stAb, otherStAb, EnumSet.of(layer));
                        }
                    }
                }

                // undo changes and check next pair
                game.getStaticEffects().removeStaticEffect(otherStAb, layer, removeFull);
            }
            // when lucky the effect with the earliest timestamp has no dependency
            // then we can safely return it - otherwise we need to build the whole graph
            // because it might still be part of a loop
            if (dependencyGraph.edgeSet().isEmpty() && stAb == first) {
                return stAb;
            }
        }

        // CR 613.8b If several dependent effects form a dependency loop, then this rule is ignored
        List<List<StaticAbility>> cycles = new SzwarcfiterLauerSimpleCycles<>(dependencyGraph).findSimpleCycles();
        for (List<StaticAbility> cyc : cycles) {
            for (int i = 0 ; i < cyc.size() - 1 ; i++) {
                dependencyGraph.removeEdge(cyc.get(i), cyc.get(i + 1));
            }
            // remove final edge
            dependencyGraph.removeEdge(cyc.get(cyc.size() - 1), cyc.get(0));
        }

        // remove all effects that are still dependent on another
        Set<StaticAbility> toRemove = Sets.newHashSet();
        for (StaticAbility stAb : dependencyGraph.vertexSet()) {
            if (dependencyGraph.outDegreeOf(stAb) > 0) {
                toRemove.add(stAb);
            }
        }
        dependencyGraph.removeAllVertices(toRemove);

        // now the earliest one left is the correct choice
        List<StaticAbility> statics = Lists.newArrayList(dependencyGraph.vertexSet());
        statics.sort(Comparator.comparing(StaticAbility::getTimestamp));

        return statics.get(0);
    }

    private Iterable<Object> generateContinuousEffectChanges(StaticAbilityLayer layer, StaticAbility stAb, CardCollectionView preList, CardCollectionView previouslyAffected) {
        List<Object> result = Collections.emptyList();
        if (layer == StaticAbilityLayer.CONTROL) {
            result = Lists.newArrayList();
            result.addAll(AbilityUtils.getDefinedPlayers(stAb.getHostCard(), stAb.getParam("GainControl"), stAb));
        } else if (resultReadsSameLayer(layer, stAb)) {
            // apply it on its own and read back what it recorded for each object, then take it off again
            final CardCollectionView affected = previouslyAffected != null ? stAb.applyContinuousAbility(layer, previouslyAffected)
                    : stAb.applyContinuousAbilityBefore(layer, preList);
            if (affected == null) {
                return result;
            }
            final StaticEffect se = game.getStaticEffects().getStaticEffect(stAb);
            final long ts = se.getLayerTimestamp(layer);
            final long id = se.getLayerId(layer);
            result = Lists.newArrayList();
            for (final Card c : affected) {
                result.add(c);
                if (layer == StaticAbilityLayer.SETPT) {
                    result.add(c.getSetPTTable().get(ts, id));
                    continue;
                }
                final List<String> changes = Lists.newArrayList();
                final ICardTraitChanges traits = c.getChangedCardTraits().get(ts, id);
                if (traits != null) {
                    traits.applySpellAbility(Lists.newArrayList()).forEach(t -> changes.add(t.toString()));
                    traits.applyTrigger(Lists.newArrayList()).forEach(t -> changes.add(t.toString()));
                    traits.applyReplacementEffect(Lists.newArrayList()).forEach(t -> changes.add(t.toString()));
                    traits.applyStaticAbility(Lists.newArrayList()).forEach(t -> changes.add(t.toString()));
                }
                final forge.game.keyword.KeywordsChange keywords = c.getChangedCardKeywords().get(ts, id);
                if (keywords != null) {
                    keywords.getKeywords().forEach(k -> changes.add(k.getOriginal()));
                }
                Collections.sort(changes);
                result.add(changes);
            }
            game.getStaticEffects().removeStaticEffect(stAb, layer, previouslyAffected == null);
        }
        return result;
    }

    /**
     * CR 613.8a "what it does": in the ability and P/T-setting layers only an effect that copies other objects'
     * abilities or computes its values can do something different once another effect applies, so the rest
     * skip the extra trial application.
     */
    private static boolean resultReadsSameLayer(StaticAbilityLayer layer, StaticAbility stAb) {
        if (layer == StaticAbilityLayer.ABILITIES) {
            for (final String key : stAb.getMapParams().keySet()) {
                if (key.startsWith("Gains") || key.startsWith("Share")) {
                    return true;
                }
            }
            return false;
        }
        if (layer == StaticAbilityLayer.SETPT) {
            return !StringUtils.isNumeric(stAb.getParamOrDefault("SetPower", "0"))
                    || !StringUtils.isNumeric(stAb.getParamOrDefault("SetToughness", "0"));
        }
        return false;
    }

    /**
     * CR 613.8b: a dependent effect waits until just after the effects it depends on, even when its own
     * timestamp is earlier. The card tables replay changes in (timestamp, static id) order, so an effect applied
     * after one with a later key is recorded under a key just after it instead of its own.
     */
    private long[] recordOrder(StaticAbility stAb, StaticAbilityLayer layer, long[] lastOrder) {
        // characteristic-defining abilities have tables of their own and always come first
        if (!TABLE_ORDERED_LAYERS.contains(layer) || stAb.isCharacteristicDefining()) {
            return lastOrder;
        }
        final long ts = stAb.getTimestamp();
        final long id = stAb.getId();
        if (lastOrder == null || ts > lastOrder[0] || (ts == lastOrder[0] && id > lastOrder[1])) {
            return new long[] {ts, id};
        }
        final long[] order = {lastOrder[0], LATE_ORDER_BASE + ++lateOrder};
        game.getStaticEffects().getStaticEffect(stAb).setLayerOrder(layer, order[0], order[1]);
        return order;
    }

    public final boolean checkStateEffects(final boolean runEvents) {
        return checkStateEffects(runEvents, Sets.newHashSet());
    }
    /**
     * Yet Another Aether Vortex: reconcile each library's top card with the battlefield. The card is
     * really moved onto the battlefield and then re-listed in the library as a shadow resident, so
     * the library keeps its size and its top card while the permanent is genuinely in play.
     */
    private boolean checkTopLibraryPermanents(Map<AbilityKey, Object> params) {
        if (game.getAge() != GameStage.Play) {
            return false;
        }

        boolean changed = false;
        for (final Player p : game.getPlayers()) {
            // "a library": with Split Screen, every one of them (rulings)
            for (final PlayerZone library : p.getLibraryZones()) {
                Card wanted = null;
                if (StaticAbilityTopLibraryOnBattlefield.appliesTo(p) && !library.isEmpty()) {
                    final Card top = library.get(0);
                    if (StaticAbilityTopLibraryOnBattlefield.qualifies(top)) {
                        wanted = top;
                    }
                }

                // scan every battlefield, not just this player's: another player may have taken control.
                // More than one card can be shadowed here in passing, so collect them all rather than
                // trusting the first hit - anything that isn't the current top card has to go home.
                final CardCollection stale = new CardCollection();
                for (final Card c : game.getCardsIn(ZoneType.Battlefield)) {
                    if (c.getShadowZone() == library && c != wanted) {
                        stale.add(c);
                    }
                }

                if (!stale.isEmpty()) {
                    for (final Card c : stale) {
                        // put it back where the library already lists it, then let it leave the
                        // battlefield properly; the new top card is picked up on the next pass
                        final int index = Math.max(0, library.getCards().indexOf(c));
                        library.remove(c);
                        moveToLibrary(c, library, index, null, params);
                    }
                    changed = true;
                    continue;
                }

                if (wanted == null || wanted.getShadowZone() == library) {
                    continue;
                }

                final Card inPlay = moveToPlay(wanted, wanted.getOwner(), null, params);
                if (inPlay != null && inPlay.isInPlay()) {
                    library.addShadow(inPlay, 0);
                    changed = true;
                }
            }
        }
        return changed;
    }

    public boolean checkStateEffects(final boolean runEvents, final Set<Card> affectedCards) {
        // check game over early for win conditions such as Platinum Angel + Hurricane lethal for both players
        checkGameOverCondition();
        if (game.isGameOver()) {
            return false;
        }
        // The Grand Calcutron's programs end once it has left the battlefield
        for (final Player p : game.getPlayers()) {
            p.updateProgramForView();
        }

        // Split Screen: a library for each permanent whose continuous effects refer to one
        forge.game.player.Libraries.chooseForStatics(game);

        // Interplanar Brushwagg: an emptied interplanar battlefield comes off the screen
        game.retireEmptyInterplanarZone();

        final boolean refreeze = game.getStack().isFrozen();
        game.getStack().setFrozen(true);
        game.getTracker().freeze(); //prevent views flickering during while updating for state-based effects

        // do this multiple times, sometimes creatures/permanents will survive when they shouldn't
        boolean performedSBA = false;
        boolean orderedDesCreats = false;
        boolean orderedNoRegCreats = false;
        boolean orderedSacrificeList = false;

        for (int q = 0; q < 9; q++) {
            boolean checkAgain = false;

            checkStaticAbilities(false, affectedCards, CardCollection.EMPTY);

            if (performedSBA) {
                // CR 704.3 each check is a new event, look back to the result of the previous one
                game.copyLastState();
            }

            CardZoneTable table = new CardZoneTable(game.getLastStateBattlefield(), game.getLastStateGraveyard());
            Map<AbilityKey, Object> mapParams = AbilityKey.newMap();
            AbilityKey.addCardZoneTableParams(mapParams, table);

            checkAgain |= checkTopLibraryPermanents(mapParams);
            checkAgain |= checkGraveyardCombatants();
            checkAgain |= forge.game.staticability.StaticAbilityCountersAreTokens.sync(game);

            for (final Player p : game.getPlayers()) {
                p.checkKeywordCard();

                for (final ZoneType zt : ZoneType.values()) {
                    if (zt == ZoneType.Battlefield || zt == ZoneType.Flashback) {
                        continue;
                    }
                    for (final Card c : p.getCardsIn(zt).threadSafeIterable()) {
                        checkAgain |= stateBasedAction704_5d(c);
                        if (zt == ZoneType.Command) {
                            // Dungeon Card won't affect other cards, so don't need to set checkAgain
                            stateBasedAction_Dungeon(c);
                            stateBasedAction_Scheme(c);
                        }
                    }
                }
            }
            CardCollection noRegCreats = new CardCollection();
            CardCollection desCreats = null;
            CardCollection unAttachList = new CardCollection();
            CardCollection sacrificeList = new CardCollection();
            PlayerCollection spaceSculptors = new PlayerCollection();
            for (final Card c : game.getCardsIn(ZoneType.Battlefield)) {
                c.refreshHiddenMarker();
                if (c.hasKeyword(Keyword.SPACE_SCULPTOR)) {
                    spaceSculptors.add(c.getController());
                }
                final boolean ignoresSBA = StaticAbilityIgnoreStateBasedActions.ignoresStateBasedActions(c);
                if (ignoresSBA) {
                    // 704.5h only looks at deathtouch damage dealt "since the last time state-based actions were
                    // checked", so it has to lapse now or the creature would die the moment the protection ends
                    c.setHasBeenDealtDeathtouchDamage(false);
                }
                if (c.isCreature() && c.getDamage() > 0
                        && forge.game.staticability.StaticAbilityDamageLowersToughness.applies(c)) {
                    c.addPTBoost(0, -c.getDamage(), game.getNextTimestamp(), 0);
                    c.setDamage(0);
                    c.updatePTforView();
                }
                if (c.isCreature() && !ignoresSBA) {
                    // Rule 704.5f - Put into grave (no regeneration) for toughness <= 0
                    // (1/2 toughness is above 0, so Little Girl doesn't die on arrival)
                    if (c.getNetToughnessInHalves() <= 0 && !StaticAbilityIgnoreStateBasedActions.ignoresZeroToughness(c)) {
                        noRegCreats.add(c);
                        checkAgain = true;
                    } else if (c.hasKeyword(Keyword.INDESTRUCTIBLE)) {
                        //702.12b. A permanent with indestructible can't be destroyed.
                        // Such permanents aren't destroyed by lethal damage, and they
                        // ignore the state-based action that checks for lethal damage
                    } else if (c.hasKeyword("CARDNAME can't be destroyed by lethal damage unless lethal damage dealt by a single source is marked on it.")) {
                        if (c.getLethal() <= c.getMaxDamageFromSource() || c.hasBeenDealtDeathtouchDamage()) {
                            if (desCreats == null) {
                                desCreats = new CardCollection();
                            }
                            desCreats.add(c);
                            c.setHasBeenDealtDeathtouchDamage(false);
                            checkAgain = true;
                        }
                    }
                    // Rule 704.5g - Destroy due to lethal damage
                    // Rule 704.5h - Destroy due to deathtouch
                    else if (c.hasBeenDealtDeathtouchDamage()
                            || (c.getDamageInHalves() > 0 && c.getLethalInHalves() <= c.getDamageInHalves())
                            // Just Desserts' π, exactly: 3.14159... is lethal to toughness 3 but not 3 1/2
                            || (c.getPiDamage() > 0 && c.getLethalInHalves() / 2.0 <= c.getExactDamage())) {
                        if (desCreats == null) {
                            desCreats = new CardCollection();
                        }
                        desCreats.add(c);
                        c.setHasBeenDealtDeathtouchDamage(false);
                        checkAgain = true;
                    }
                }

                if (!ignoresSBA) {
                    checkAgain |= stateBasedAction_Saga(c, sacrificeList);
                    checkAgain |= stateBasedAction_Battle(c, noRegCreats);
                    checkAgain |= stateBasedAction_Contraption(c, noRegCreats);

                    checkAgain |= stateBasedAction704_5q(c); // annihilate +1/+1 counters with -1/-1 ones

                    checkAgain |= stateBasedAction704_5r(c);

                    // Unstable: cards with augment "can't exist by themselves on the battlefield" - one that isn't
                    // combined with a host goes to the graveyard (with its partner, if it was combined with a non-host)
                    if (c.isCreature() && c.hasKeyword(Keyword.AUGMENT) && !c.isAugmentedOntoHost()) {
                        noRegCreats.add(c);
                        checkAgain = true;
                    }
                }
                // these two run for every host: the Roles/attachments being judged may belong to someone else
                checkAgain |= stateBasedAction_Role(c, unAttachList);
                checkAgain |= stateBasedAction704_attach(c, unAttachList, ignoresSBA);

                if (c.hasKeyword("The number of loyalty counters on CARDNAME is equal to the number of Beebles you control.")) {
                    int beeble = CardLists.getValidCardCount(game.getCardsIn(ZoneType.Battlefield), "Beeble.YouCtrl", c.getController(), c, null);
                    int loyal = c.getCounters(CounterEnumType.LOYALTY);
                    if (loyal < beeble) {
                        GameEntityCounterTable counterTable = new GameEntityCounterTable();
                        c.addCounter(CounterEnumType.LOYALTY, beeble - loyal, c.getController(), counterTable);
                        counterTable.replaceCounterEffect(game, null);
                    } else if (loyal > beeble) {
                        c.subtractCounter(CounterEnumType.LOYALTY, loyal - beeble, null);
                    }
                    // Only check again if counters actually changed
                    if (c.getCounters(CounterEnumType.LOYALTY) != loyal) {
                        checkAgain = true;
                    }
                }

                // cleanup aura
                if (!ignoresSBA && c.isAura() && c.isInPlay() && !c.isEnchanting() && c.getEnchantedZone() == null) {
                    noRegCreats.add(c);
                    checkAgain = true;
                }
            }
            for (Card u : unAttachList) {
                u.unattachFromEntity(u.getEntityAttachedTo());

                // cleanup aura
                if (u.isAura() && u.isInPlay() && !u.isEnchanting() && u.getEnchantedZone() == null
                        && !StaticAbilityIgnoreStateBasedActions.ignoresStateBasedActions(u)) {
                    noRegCreats.add(u);
                    checkAgain = true;
                }
            }

            for (Player p : game.getPlayers()) {
                if (!spaceSculptors.isEmpty() && !spaceSculptors.contains(p)) {
                    checkAgain |= stateBasedAction704_5u(p);
                }
                checkAgain |= handleLegendRule(p, noRegCreats);

                if ((game.getRules().hasAppliedVariant(GameType.Commander)
                        || game.getRules().hasAppliedVariant(GameType.Brawl)
                        || game.getRules().hasAppliedVariant(GameType.DuelCommander)
                        || game.getRules().hasAppliedVariant(GameType.Planeswalker)) && !checkAgain) {
                    for (final Card c : p.getCardsIn(ZoneType.Graveyard).threadSafeIterable()) {
                        checkAgain |= stateBasedAction_Commander(c, mapParams);
                    }
                    for (final Card c : p.getCardsIn(ZoneType.Exile).threadSafeIterable()) {
                        checkAgain |= stateBasedAction_Commander(c, mapParams);
                    }
                }

                // 704.5z If a player controls a permanent with start your engines! and that player has no speed, that player’s speed becomes 1.
                if (p.getSpeed() == 0 && !StaticAbilityIgnoreStateBasedActions.ignoresStateBasedActions(p) && p.getCardsIn(ZoneType.Battlefield).anyMatch(c -> c.hasKeyword(Keyword.START_YOUR_ENGINES))) {
                    p.increaseSpeed();
                    checkAgain = true;
                }

                checkAgain |= handlePlaneswalkerRule(p, noRegCreats);
                checkAgain |= stateBasedAction_MaxCommanders(p);
            }
            for (Player p : spaceSculptors) {
                checkAgain |= stateBasedAction704_5u(p);
            }

            // 704.5m World rule
            checkAgain |= handleWorldRule(noRegCreats);

            // only check static abilities once after destroying all the creatures
            // (e.g. helpful for Erebos's Titan and another creature dealing lethal damage to each other simultaneously)
            setHoldCheckingStaticAbilities(true);

            if (noRegCreats.size() > 1 && !orderedNoRegCreats) {
                noRegCreats = (CardCollection) GameActionUtil.orderCardsByTheirOwners(game, noRegCreats, ZoneType.Graveyard, null);
                orderedNoRegCreats = true;
            }
            for (Card c : noRegCreats) {
                sacrificeDestroy(c, null, mapParams);
            }

            if (desCreats != null) {
                if (desCreats.size() > 1 && !orderedDesCreats) {
                    desCreats = CardLists.filter(desCreats, Card::canBeDestroyed);
                    if (!desCreats.isEmpty()) {
                        desCreats = (CardCollection) GameActionUtil.orderCardsByTheirOwners(game, desCreats, ZoneType.Graveyard, null);
                    }
                    orderedDesCreats = true;
                }
                for (Card c : desCreats) {
                    destroy(c, null, true, mapParams);
                }
            }

            if (sacrificeList.size() > 1 && !orderedSacrificeList) {
                sacrificeList = (CardCollection) GameActionUtil.orderCardsByTheirOwners(game, sacrificeList, ZoneType.Graveyard, null);
                orderedSacrificeList = true;
            }
            sacrifice(sacrificeList, null, true, mapParams);

            setHoldCheckingStaticAbilities(false);

            table.triggerChangesZoneAll(game, null);

            // important to collect first otherwise if a static fires it will mess up registered ones from LKI
            game.getTriggerHandler().collectTriggerForWaiting();
            if (game.getTriggerHandler().runWaitingTriggers()) {
                checkAgain = true;
            }

            if (game.getCombat() != null) {
                game.getCombat().removeAbsentCombatants();
            }

            if (checkAgain) {
                performedSBA = true;
            } else {
                break; // do not continue the loop
            }
        } // for q=0;q<9

        game.getTracker().unfreeze();

        if (runEvents && !affectedCards.isEmpty()) {
            game.fireEvent(new GameEventCardStatsChanged(affectedCards));
        }

        // recheck the game over condition at this point to make sure no other win conditions apply now.
        checkGameOverCondition();

        if (game.getAge() != GameStage.Play) {
            return false;
        }
        for (final Player p : game.getPlayers()) {
            p.updateWayBehind();
        }
        forge.game.player.Positioning.sync(game);
        syncGrantedAdventures();
        game.getTriggerHandler().resetActiveTriggers();
        // Resetting triggers may result in needing to check static abilities again. For example,
        // if the legendary rule was invoked on a Thespian's Stage that just copied Dark Depths, the
        // trigger reset above will activate the copy's Always trigger, which needs to be triggered at
        // this point.
        checkStaticAbilities(false, affectedCards, CardCollection.EMPTY);

        if (!refreeze) {
            game.getStack().unfreezeStack();
        }

        // Run all commands that are queued to run after state based actions are checked
        game.runSBACheckedCommands();

        return performedSBA;
    }

    private boolean stateBasedAction_Saga(Card c, CardCollection sacrificeList) {
        boolean checkAgain = false;
        if (!c.isSaga() || !c.hasChapter()) {
            return false;
        }
        // needs to be effect, because otherwise it might be a cost?
        if (!c.canBeSacrificedBy(null, true)) {
            return false;
        }
        if (c.getCounters(CounterEnumType.LORE) < c.getFinalChapterNr()) {
            return false;
        }
        if (!game.getStack().hasSourceOnStack(c, SpellAbility::isChapter)) {
            sacrificeList.add(c);
            checkAgain = true;
        }
        return checkAgain;
    }

    private boolean stateBasedAction_Battle(Card c, CardCollection removeList) {
        boolean checkAgain = false;
        if (!c.isBattle()) {
            return checkAgain;
        }
        Player battleController = c.getController();
        Player battleProtector = c.getProtectingPlayer();
        /*
         704.5w If a battle has no player in the game designated as its protector and no attacking creatures are currently
         attacking that battle, that battle’s controller chooses an appropriate player to be its protector based on its
         battle type. If no player can be chosen this way, the battle is put into its owner’s graveyard.

         704.5x If a Siege’s controller is also its designated protector, that player chooses an opponent to become its
         protector. If no player can be chosen this way, the battle is put into its owner’s graveyard.
         */
        if (((battleProtector == null || !battleProtector.isInGame()) &&
                (game.getCombat() == null || game.getCombat().getAttackersOf(c).isEmpty())) ||
                (c.getType().hasStringType("Siege") && battleController.equals(battleProtector))) {
            Player newProtector;
            if (c.getType().getBattleTypes().contains("Siege"))
                newProtector = battleController.getController().chooseSingleEntityForEffect(battleController.getOpponents(), new SpellAbility.EmptySa(ApiType.ChoosePlayer, c), "Choose an opponent to protect this battle", null);
            else {
                // Fall back to the controller. Technically should fall back to null per the above rules, but no official
                // cards should use this branch. For now this better supports custom cards. May need to revise this later.
                newProtector = battleController;
            }
            // seems unlikely unless range of influence gets implemented
            if (newProtector == null) {
                removeList.add(c);
            } else {
                c.setProtectingPlayer(newProtector);
            }
            checkAgain = true;
        }
        if (c.getCounters(CounterEnumType.DEFENSE) > 0) {
            return checkAgain;
        }
        // 704.5v If a battle has defense 0 and it isn't the source of an ability that has triggered but not yet left the stack,
        // it’s put into its owner’s graveyard.
        if (!game.getStack().hasSourceOnStack(c, SpellAbility::isTrigger)) {
            removeList.add(c);
            checkAgain = true;
        }
        return checkAgain;
    }

    /** The names of every face of a card (The Flavormancer's lists name each face of a double-faced card). */
    private static java.util.List<String> faceNames(final Card c) {
        final java.util.List<String> names = new java.util.ArrayList<>();
        for (final forge.card.CardStateName st : c.getStates()) {
            names.add(c.getState(st).getName());
        }
        return names;
    }

    /** Noyd, Keeper of the Void: a player's timer that ran out does what its card's TimerExpires SVar says. */
    public void checkRealTimeTimers() {
        for (final Player p : game.getPlayers()) {
            final Card source = p.takeExpiredTimer();
            if (source == null) {
                continue;
            }
            final Card current = game.getCardState(source, null);
            final Card host = current != null ? current : source;
            if (!host.hasSVar("TimerExpires")) {
                continue;
            }
            final SpellAbility expires = AbilityFactory.getAbility(host.getSVar("TimerExpires"), host);
            expires.setActivatingPlayer(p);
            game.getGameLog().add(GameLogEntryType.INFORMATION, p + "'s timer from " + host + " has run out.");
            AbilityUtils.resolve(expires);
        }
    }

    private boolean stateBasedAction_Role(Card c, CardCollection removeList) {
        // Maeve, Wearer of Many Hats: any number of Roles can be attached to it
        if (!c.hasCardAttachments() || c.hasSVar("AnyNumberOfRoles")) {
            return false;
        }
        boolean checkAgain = false;
        CardCollection roles = CardLists.filter(c.getAttachedCards(), CardPredicates.isType("Role"));
        if (roles.isEmpty()) {
            return false;
        }

        for (Player p : game.getPlayers()) {
            CardCollection rolesByPlayer = CardLists.filterControlledBy(roles, p);
            rolesByPlayer = CardLists.filter(rolesByPlayer, r -> !StaticAbilityIgnoreStateBasedActions.ignoresStateBasedActions(r));
            if (rolesByPlayer.size() <= 1) {
                continue;
            }
            rolesByPlayer.sort(CardPredicates.compareByGameTimestamp());
            removeList.addAll(rolesByPlayer.subList(0, rolesByPlayer.size() - 1));
            checkAgain = true;
        }
        return checkAgain;
    }

    private void stateBasedAction_Dungeon(Card c) {
        if (!c.getType().isDungeon() || !c.isInLastRoom()) {
            return;
        }
        if (!game.getStack().hasSourceOnStack(c, null)) {
            completeDungeon(c.getController(), c);
        }
    }

    private void stateBasedAction_Scheme(Card c) {
        if (!c.isScheme() || c.getType().hasSupertype(Supertype.Ongoing)) {
            return;
        }
        if (!game.getStack().hasSourceOnStack(c, null)) {
            moveTo(ZoneType.SchemeDeck, c, -1, null, AbilityKey.newMap());
        }
    }

    /**
     * Spice Rack: the chosen player's maximum Commander size is one. With more than one commander in their command
     * zone, they put the excess into their graveyard, keeping the one they choose.
     */
    private boolean stateBasedAction_MaxCommanders(final Player p) {
        final boolean limited = game.getCardsIn(ZoneType.Battlefield).anyMatch(c -> c.hasSVar("MaxOneCommander")
                && p.equals(c.getChosenPlayer()));
        if (!limited) {
            return false;
        }
        final CardCollection inCommand = CardLists.filter(p.getCardsIn(ZoneType.Command), Card::isCommander);
        if (inCommand.size() <= 1) {
            return false;
        }
        final Card keep = p.getController().chooseSingleEntityForEffect(inCommand,
                new SpellAbility.EmptySa(ApiType.ChooseCard, inCommand.get(0), p), "Choose the commander to keep in your command zone",
                Maps.newHashMap());
        for (final Card c : inCommand) {
            if (c != keep) {
                // put there for being over the maximum, so 903.9a doesn't offer it straight back
                final Card moved = moveToGraveyard(c, null);
                if (moved != null) {
                    moved.setMoveToCommandZone(false);
                }
            }
        }
        return true;
    }

    private boolean stateBasedAction704_attach(Card c, CardCollection unAttachList, boolean ignoresSBA) {
        boolean checkAgain = false;

        if (!ignoresSBA && c.isAttachedToEntity()) {
            final GameEntity ge = c.getEntityAttachedTo();
            // Rule 704.5q - Creature attached to an object or player, becomes unattached
            if (c.isCreature() || c.isBattle() || !ge.canBeAttached(c, null, true)) {
                unAttachList.add(c);
                checkAgain = true;
            }
            // Soulmates: if either creature it enchants is gone or can't be enchanted by it, it isn't enchanting two
            for (final GameEntity also : c.getAlsoAttachedTo()) {
                final boolean gone = also instanceof Card ac
                        && (!ac.isInPlay() || !ac.equalsWithGameTimestamp(game.getCardState(ac)));
                if (gone || !also.canBeAttached(c, null, true)) {
                    unAttachList.add(c);
                    checkAgain = true;
                    break;
                }
            }
        }

        if (c.hasCardAttachments()) {
            for (final Card attach : c.getAttachedCards()) {
                if (!attach.isInPlay()) {
                    unAttachList.add(attach);
                    checkAgain = true;
                }
            }
        }

        return checkAgain;
    }

    private boolean stateBasedAction_Contraption(Card c, CardCollection removeList) {
        if (!c.isContraption())
            return false;
        int currentSprocket = c.getSprocket();

        //A contraption that is in the battlefield without being assembled is put into the graveyard or junkyard.
        if (currentSprocket == 0) {
            removeList.add(c);
            return true;
        }

        //An assembled contraption that changes controller is reassembled onto a sprocket by its new controller.
        //A reassemble effect can handle that on its own. But if it changed controller due to some other effect,
        //we assign it here. A contraption uses sprocket -1 to signify it has been assembled previously but now needs
        //a new sprocket.
        if (currentSprocket > 0 && currentSprocket <= 3)
            return false;

        int sprocket = c.getController().getController().chooseSprocket(c);
        c.setSprocket(sprocket);
        return true;
    }

    private boolean stateBasedAction704_5u(Player p) {
        boolean checkAgain = false;

        CardCollection toAssign = new CardCollection();

        for (final Card c : p.getCreaturesInPlay().threadSafeIterable()) {
            if (!c.hasSector() && !StaticAbilityIgnoreStateBasedActions.ignoresStateBasedActions(c)) {
                toAssign.add(c);
                checkAgain = true;
            }
        }

        final StringBuilder sb = new StringBuilder();
        for (Card assignee : toAssign) { // probably would be nice for players to pick order of assigning?
            String sector = p.getController().chooseSector(assignee, "Assign");
            assignee.assignSector(sector);
            if (sb.length() == 0) {
                sb.append(p).append(" ").append(Localizer.getInstance().getMessage("lblAssigns")).append("\n");
            }
            String creature = assignee.getTranslatedName() + " (" + assignee.getId() + ")";
            sb.append(creature).append(" ").append(sector).append("\n");
        }
        if (sb.length() > 0) {
            notifyOfValue(null, p, sb.toString(), p);
        }

        return checkAgain;
    }

    private boolean stateBasedAction_Commander(Card c, Map<AbilityKey, Object> mapParams) {
        // CR 903.9a
        // Jimothy, a token that's your commander, would just cease to exist there
        if (c.isRealCommander() && !c.isToken() && c.canMoveToCommandZone()) {
            // FIXME: need to flush the tracker to make sure the Commander is properly updated
            game.getTracker().flush();

            c.setMoveToCommandZone(false);
            if (c.getOwner().getController().confirmAction(c.getCurrentState().getFirstSpellAbilityWithFallback(), PlayerActionConfirmMode.ChangeZoneToAltDestination, c.getDisplayName() + ": If a commander is in a graveyard or in exile and that card was put into that zone since the last time state-based actions were checked, its owner may put it into the command zone.", null)) {
                moveTo(c.getOwner().getZone(ZoneType.Command), c, null, mapParams);
                return true;
            }
        }
        return false;
    }

    private boolean stateBasedAction704_5q(Card c) {
        boolean checkAgain = false;
        final CounterType p1p1 = CounterEnumType.P1P1;
        final CounterType m1m1 = CounterEnumType.M1M1;
        int plusOneCounters = c.getCounters(p1p1);
        int minusOneCounters = c.getCounters(m1m1);
        if (plusOneCounters > 0 && minusOneCounters > 0) {
            if (!c.canRemoveCounters(p1p1) || !c.canRemoveCounters(m1m1)) {
                return checkAgain;
            }

            int remove = Math.min(plusOneCounters, minusOneCounters);
            // If a permanent has both a +1/+1 counter and a -1/-1 counter on it,
            // N +1/+1 and N -1/-1 counters are removed from it, where N is the
            // smaller of the number of +1/+1 and -1/-1 counters on it.
            // This should fire remove counters trigger
            c.subtractCounter(p1p1, remove, null);
            c.subtractCounter(m1m1, remove, null);
            checkAgain = true;
        }
        return checkAgain;
    }
    private boolean stateBasedAction704_5r(Card c) {
        final CounterType dreamType = CounterEnumType.DREAM;

        int old = c.getCounters(dreamType);
        if (old <= 0) {
            return false;
        }
        Integer max = c.getCounterMax(dreamType);
        if (max == null) {
            return false;
        }
        if (old > max) {
            if (!c.canRemoveCounters(dreamType)) {
                return false;
            }
            c.subtractCounter(dreamType,  old - max, null);
            return true;
        }
        return false;
    }

    // If a token is in a zone other than the battlefield, it ceases to exist.
    private boolean stateBasedAction704_5d(Card c) {
        boolean checkAgain = false;
        if (c.isRealToken()) {
            final Zone zoneFrom = game.getZoneOf(c);

            // card copies are allowed on the stack
            if (zoneFrom.is(ZoneType.Stack) && c.getCopiedPermanent() != null) {
                return false;
            }

            if (zoneFrom.is(ZoneType.Exile) && c.getCurrentStateName() == CardStateName.PreparedSpell) {
                return false;
            }
            // Split into Three Parts: tokens it makes in exile stay there (user ruling 2026-10-22)
            if (zoneFrom.is(ZoneType.Exile) && c.hasSVar("SurvivesInExile")) {
                return false;
            }

            // Claire D'Loon: a token that is also a card
            if (forge.game.staticability.StaticAbilityTokensAreCards.applies(c)) {
                return false;
            }

            if (!zoneFrom.is(ZoneType.Battlefield)) {
                zoneFrom.remove(c);
                checkAgain = true;
            }
        }
        return checkAgain;
    }

    public void checkGameOverCondition() {
        if (game.isGameOver()) {
            return;
        }
        forge.game.herospath.HerosPath.checkDefeated(game);

        // award loses as SBE
        GameEndReason reason = null;
        List<Player> losers = null;
        FCollectionView<Player> allPlayers = game.getPlayers();

        // Has anyone won by spelleffect?
        for (Player p : allPlayers) {
            if (!p.hasWon()) {
                continue;
            }

            // then the rest have lost!
            reason = GameEndReason.WinsGameSpellEffect;
            for (Player pl : allPlayers) {
                // CR 810.8a: a Two-Headed Giant team wins together; and when everypony wins
                // (Princess Twilight Sparkle), the other winners don't lose
                if (pl.equals(p) || pl.sharesTurnWith(p) || pl.hasWon()) {
                    continue;
                }

                if (!pl.loseConditionMet(GameLossReason.OpponentWon, p.getOutcome().altWinSourceName)) {
                    reason = null; // they cannot lose!
                } else {
                    if (losers == null) {
                        losers = Lists.newArrayListWithCapacity(3);
                    }
                    losers.add(pl);
                }
            }
            break;
        }

        if (reason == null) {
            for (Player p : allPlayers) {
                if (p.checkLoseCondition()) { // this will set appropriate outcomes
                    if (losers == null) {
                        losers = Lists.newArrayListWithCapacity(3);
                    }
                    losers.add(p);
                }
            }
        }

        if (losers != null) {
            // CR 810.8a: if either player on a Two-Headed Giant team loses the game, the team loses
            for (Player p : Lists.newArrayList(losers)) {
                for (Player mate : p.getGiantTeam()) {
                    if (losers.contains(mate) || mate.hasLost()) {
                        continue;
                    }
                    // CR 810.8b: a concession takes the team out at once
                    if (p.conceded()) {
                        mate.concede();
                        losers.add(mate);
                    } else if (mate.loseConditionMet(p.getOutcome().lossState, p.getOutcome().loseConditionSpell)) {
                        losers.add(mate);
                    }
                }
            }
            for (Player p : losers) {
                game.onPlayerLost(p);
            }
        }

        if (reason == null) {
            List<Player> notLost = Lists.newArrayList();
            Set<Integer> teams = Sets.newHashSet();
            for (Player p : allPlayers) {
                if (p.getOutcome() == null || p.getOutcome().hasWon()) {
                    notLost.add(p);
                    teams.add(p.getTeam());
                }
            }
            int cntNotLost = notLost.size();
            if (cntNotLost == 1) {
                reason = GameEndReason.AllOpponentsLost;
            }
            else if (cntNotLost == 0) {
                reason = GameEndReason.Draw;
            }
            else if (teams.size() == 1) {
                reason = GameEndReason.AllOpposingTeamsLost;
            }
            else {
                return;
            }
        }

        // Clear Simultaneous triggers at the end of the game
        game.setGameOver(reason);
        game.getStack().clearSimultaneousStack();
    }

    private boolean handlePlaneswalkerRule(Player p, CardCollection noRegCreats) {
        final List<Card> list = p.getPlaneswalkersInPlay();
        boolean recheck = false;

        for (Card c : list) {
            if (c.getCounters(CounterEnumType.LOYALTY) <= 0 && !c.ignorePlaneswalkerZeroLoyaltyRule()
                    && !StaticAbilityIgnoreStateBasedActions.ignoresStateBasedActions(c)) {
                noRegCreats.add(c);
                recheck = true;
            }
        }

        return recheck;
    }

    private boolean handleLegendRule(Player p, CardCollection noRegCreats) {
        final List<Card> a = Lists.newArrayList();

        // check for ignore legend rule
        for (Card c : CardLists.getType(p.getCardsIn(ZoneType.Battlefield), "Legendary")) {
            if (!c.ignoreLegendRule() && !StaticAbilityIgnoreStateBasedActions.ignoresStateBasedActions(c)) {
                a.add(c);
            }
        }

        if (a.isEmpty()) {
            return false;
        }
        boolean recheck = false;

        // Corner Case 1: Legendary with non legendary creature names
        CardCollection nonLegendaryNames = CardLists.filter(a, Card::hasNonLegendaryCreatureNames);

        // indexed by every name it has: Grusilda's combined creature has each of its cards' names
        Multimap<String, Card> uniqueLegends = ArrayListMultimap.create();
        for (final Card c : a) {
            for (final String n : c.getNames()) {
                uniqueLegends.put(n, c);
            }
        }
        CardCollection removed = new CardCollection();

        for (String name : uniqueLegends.keySet()) {
            // skip the ones with empty names
            if (name.isEmpty()) {
                continue;
            }
            CardCollection cc = new CardCollection(uniqueLegends.get(name));
            // check if it is a non legendary creature name
            // if yes, then add the other legendary with Spy Kit too
            if (!name.isEmpty() && StaticData.instance().getCommonCards().isNonLegendaryCreatureName(name)) {
                cc.addAll(nonLegendaryNames);
            }
            // a combined creature already put away under one of its names isn't chosen again under another
            cc.removeAll(removed);
            if (cc.size() < 2) {
                continue;
            }

            recheck = true;

            Card toKeep = p.getController().chooseSingleEntityForEffect(cc, new SpellAbility.EmptySa(ApiType.InternalLegendaryRule, new Card(-1, game), p),
                    "You have multiple legendary permanents named \""+name+"\" in play.\n\nChoose the one to stay on battlefield (the rest will be moved to graveyard)", null);
            cc.remove(toKeep);
            removed.addAll(cc);
        }

        // Corner Case 2: with all non legendary creature names
        CardCollection emptyNameAllNonLegendary = new CardCollection(nonLegendaryNames);
        // remove the ones that got already removed by other legend rule above
        emptyNameAllNonLegendary.removeAll(removed);
        if (emptyNameAllNonLegendary.size() > 1) {
            recheck = true;

            Card toKeep = p.getController().chooseSingleEntityForEffect(emptyNameAllNonLegendary, new SpellAbility.EmptySa(ApiType.InternalLegendaryRule, new Card(-1, game), p),
                    "You have multiple legendary permanents with non legendary creature names in play.\n\nChoose the one to stay on battlefield (the rest will be moved to graveyard)", null);
            emptyNameAllNonLegendary.remove(toKeep);
            removed.addAll(emptyNameAllNonLegendary);

        }
        noRegCreats.addAll(removed);

        return recheck;
    }

    private boolean handleWorldRule(CardCollection noRegCreats) {
        final List<Card> worlds = CardLists.filter(game.getCardsIn(ZoneType.Battlefield), c -> c.getType().hasSupertype(Supertype.World));
        if (worlds.size() <= 1) {
            return false;
        }

        List<Card> toKeep = Lists.newArrayList();
        long ts = 0;

        for (final Card crd : worlds) {
            long crdTs = crd.getWorldTimestamp();
            if (crdTs > ts) {
                ts = crdTs;
                toKeep.clear();
            }
            if (crdTs == ts) {
                toKeep.add(crd);
            }
        }

        if (toKeep.size() == 1) {
            worlds.removeAll(toKeep);
        }
        // protected worlds still count when deciding which one is newest; they just don't leave
        worlds.removeIf(StaticAbilityIgnoreStateBasedActions::ignoresStateBasedActions);
        if (worlds.isEmpty()) {
            return false;
        }

        noRegCreats.addAll(worlds);

        return true;
    }

    public final CardCollection sacrifice(final Iterable<Card> list, final SpellAbility source, final boolean effect, Map<AbilityKey, Object> params) {
        Multimap<Player, Card> lki = MultimapBuilder.hashKeys().arrayListValues().build();
        final boolean showRevealDialog = source != null && source.hasParam("ShowSacrificedCards");

        CardCollection result = new CardCollection();
        for (Card c : list) {
            if (c == null) {
                continue;
            }

            if (!c.canBeSacrificedBy(source, effect)) {
                continue;
            }

            Card lkiCopy = ((CardCollection) params.get(AbilityKey.LastStateBattlefield)).get(c);
            c.getController().addSacrificedThisTurn(lkiCopy, source);
            lki.put(c.getController(), lkiCopy);

            Card changed = sacrificeDestroy(c, source, params);
            if (changed != null) {
                result.add(changed);
            }
            if (showRevealDialog) {
                final String message = Localizer.getInstance().getMessage("lblSacrifice");
                reveal(result, ZoneType.Graveyard, c.getOwner(), false, message, false);
            }
        }
        for (Map.Entry<Player, Collection<Card>> e : lki.asMap().entrySet()) {
            final Map<AbilityKey, Object> runParams = AbilityKey.mapFromPlayer(e.getKey());
            runParams.put(AbilityKey.Cards, new CardCollection(e.getValue()));
            runParams.put(AbilityKey.Cause, source);
            game.getTriggerHandler().runTrigger(TriggerType.SacrificedOnce, runParams, false);
        }
        return result;
    }

    public final boolean destroy(final Card c, final SpellAbility sa, final boolean regenerate, Map<AbilityKey, Object> params) {
        if (!c.canBeDestroyed() || StaticAbilityCantDestroy.cantDestroy(c, sa)) {
            return false;
        }

        final Map<AbilityKey, Object> repRunParams = AbilityKey.mapFromAffected(c);
        repRunParams.put(AbilityKey.Cause, sa);
        repRunParams.put(AbilityKey.Regeneration, regenerate);
        if (params != null) {
            repRunParams.putAll(params);
        }
        if (game.getReplacementHandler().run(ReplacementType.Destroy, repRunParams) != ReplacementResult.NotReplaced) {
            return false;
        }

        Player activator = null;
        if (sa != null) {
            activator = sa.getActivatingPlayer();
        }

        // Play the Destroy sound
        game.fireEvent(new GameEventCardDestroyed());

        final Map<AbilityKey, Object> runParams = AbilityKey.mapFromCard(c);
        runParams.put(AbilityKey.Causer, activator);
        if (params != null) {
            runParams.putAll(params);
        }
        // triggers are tested after the card has moved
        Card destroyedLKI = null;
        if (params != null && params.get(AbilityKey.LastStateBattlefield) instanceof CardCollectionView lastState) {
            destroyedLKI = lastState.get(c);
        }
        runParams.put(AbilityKey.CardLKI, destroyedLKI != null ? destroyedLKI : CardCopyService.getLKICopy(c));
        game.getTriggerHandler().runTrigger(TriggerType.Destroyed, runParams, false);

        final Card sacrificed = sacrificeDestroy(c, sa, params);
        return sacrificed != null;
    }

    /**
     * @return the sacrificed Card in its new location, or {@code null} if the
     * sacrifice wasn't successful.
     */
    protected final Card sacrificeDestroy(final Card c, SpellAbility cause, Map<AbilityKey, Object> params) {
        if (!c.isInPlay()) {
            return null;
        }

        final Card newCard = moveToGraveyard(c, cause, params);

        return newCard;
    }

    public void revealTo(final Card card, final Player to) {
        revealTo(card, Collections.singleton(to));
    }
    public void revealTo(final CardCollectionView cards, final Player to) {
        revealTo(cards, to, null);
    }
    public void revealTo(final CardCollectionView cards, final Player to, String messagePrefix) {
        revealTo(cards, Collections.singleton(to), messagePrefix, true);
    }
    public void revealTo(final Card card, final Iterable<Player> to) {
        revealTo(new CardCollection(card), to);
    }
    public void revealTo(final CardCollectionView cards, final Iterable<Player> to) {
        revealTo(cards, to, null, true);
    }
    public void revealTo(final CardCollectionView cards, final Iterable<Player> to, String messagePrefix, boolean addSuffix) {
        if (cards.isEmpty()) {
            return;
        }

        final ZoneType zone = cards.getFirst().getZone().getZoneType();
        final Player owner = cards.getFirst().getOwner();
        for (final Player p : to) {
            p.getController().reveal(cards, zone, owner, messagePrefix, addSuffix);
        }
    }

    public void reveal(CardCollectionView cards, Player cardOwner) {
        reveal(cards, cardOwner, true);
    }
    public void reveal(CardCollectionView cards, Player cardOwner, boolean dontRevealToOwner) {
        reveal(cards, cardOwner, dontRevealToOwner, null);
    }
    public void reveal(CardCollectionView cards, Player cardOwner, boolean dontRevealToOwner, String messagePrefix) {
        reveal(cards, cardOwner, dontRevealToOwner, messagePrefix, true);
    }
    public void reveal(CardCollectionView cards, Player cardOwner, boolean dontRevealToOwner, String messagePrefix, boolean msgAddSuffix) {
        Card firstCard = cards.getFirst();
        if (firstCard == null) {
            return;
        }
        reveal(cards, game.getZoneOf(firstCard).getZoneType(), cardOwner, dontRevealToOwner, messagePrefix, msgAddSuffix);
    }

    public void reveal(CardCollectionView cards, ZoneType zt, Player cardOwner, boolean dontRevealToOwner, String messagePrefix) {
        reveal(cards, zt, cardOwner, dontRevealToOwner, messagePrefix, true);
    }
    public void reveal(CardCollectionView cards, ZoneType zt, Player cardOwner, boolean dontRevealToOwner, String messagePrefix, boolean msgAddSuffix) {
        // the keyword action (Infernius Spawnington III, Esq. counts these); showing cards for information goes
        // through revealForDisplay instead
        if (cardOwner != null) {
            cardOwner.addRevealedThisTurn(cards);
        }
        revealForDisplay(cards, zt, cardOwner, dontRevealToOwner, messagePrefix, msgAddSuffix);
    }

    /** Shows cards to the players without it being a reveal (booster openings, notices about what happened). */
    public void revealForDisplay(CardCollectionView cards, Player cardOwner, boolean dontRevealToOwner, String messagePrefix) {
        final Card firstCard = Iterables.getFirst(cards, null);
        if (firstCard != null) {
            revealForDisplay(cards, game.getZoneOf(firstCard).getZoneType(), cardOwner, dontRevealToOwner, messagePrefix, true);
        }
    }

    public void revealForDisplay(CardCollectionView cards, ZoneType zt, Player cardOwner, boolean dontRevealToOwner, String messagePrefix, boolean msgAddSuffix) {
        for (Player p : game.getPlayers()) {
            if (dontRevealToOwner && cardOwner == p) {
                continue;
            }
            p.getController().reveal(cards, zt, cardOwner, messagePrefix, msgAddSuffix);
        }
    }

    public void revealUnplayableByAI(String title, Map<Player, Map<DeckSection, List<? extends PaperCard>>> unplayableCards) {
        // Notify both players
        for (Player p : game.getPlayers()) {
            p.getController().revealAISkipCards(title, unplayableCards);
        }
    }

    public void revealAnte(String title, Multimap<Player, PaperCard> removedAnteCards) {
        // Notify both players
        for (Player p : game.getPlayers()) {
            p.getController().revealAnte(title, removedAnteCards);
        }
    }

    public void revealUnsupported(Map<Player, List<PaperCard>> unsupported) {
        // Notify players
        for (Player p : game.getPlayers()) {
            p.getController().revealUnsupported(unsupported);
        }
    }

    /** Delivers a message to all players. (use reveal to show Cards) */
    public void notifyOfValue(SpellAbility saSource, GameObject relatedTarget, String value, Player playerExcept) {
        if (saSource != null) {
            String name = saSource.getHostCard().getTranslatedName();
            value = TextUtil.fastReplace(value, "CARDNAME", name);
            value = TextUtil.fastReplace(value, "NICKNAME", Lang.getInstance().getNickName(name));
        }
        for (Player p : game.getPlayers()) {
            if (playerExcept == p) continue;
            p.getController().notifyOfValue(saSource, relatedTarget, value);
        }
    }

    private void drawStartingHand(Player p1) {
        //check initial hand
        List<Card> lib1 = Lists.newArrayList(p1.getZone(ZoneType.Library).getCards().threadSafeIterable());
        List<Card> hand1 = lib1.subList(0,p1.getMaxHandSize());

        //shuffle
        List<Card> shuffledCards = Lists.newArrayList(p1.getZone(ZoneType.Library).getCards().threadSafeIterable());
        Collections.shuffle(shuffledCards, MyRandom.getRandom());

        //check a second hand
        List<Card> hand2 = shuffledCards.subList(0,p1.getMaxHandSize());

        //choose better hand according to land count
        float averageLandRatio = getLandRatio(lib1);
        if (getHandScore(hand1, averageLandRatio) > getHandScore(hand2, averageLandRatio)) {
            p1.getZone(ZoneType.Library).setCards(shuffledCards);
        }
        p1.drawCards(p1.getMaxHandSize() - p1.getOpeningHandStartersInHand());
    }

    private float getLandRatio(List<Card> deck) {
        int landCount = 0;
        for (Card c:deck) {
            if (c.isLand()) {
                landCount++;
            }
        }
        if (landCount == 0) {
            return 0;
        }
        return ((float) landCount) / ((float) deck.size());
    }

    private float getHandScore(List<Card> hand, float landRatio) {
        int landCount = 0;
        for (Card c : hand) {
            if (c.isLand()) {
                landCount++;
            }
        }
        float averageCount = landRatio * hand.size();
        return Math.abs(averageCount-landCount);
    }

    public void startGame(GameOutcome lastGameOutcome) {
        startGame(lastGameOutcome, null);
    }
    public void startGame(GameOutcome lastGameOutcome, Runnable startGameHook) {
        Player first = determineFirstTurnPlayer(lastGameOutcome);

        GameType gameType = game.getRules().getGameType();
        do {
            if (game.isGameOver()) { break; } // conceded during "play or draw"

            // FControl should determine now if there are any human players.
            // Where there are none, it should bring up speed controls
            game.fireEvent(new GameEventGameStarted(gameType, first, game.getPlayers()));

            runPreOpeningHandActions(first);

            game.setAge(GameStage.Mulligan);
            final boolean paiGow = PaiGowMagic.isPlayed(game.getRules());
            final boolean dealt = game.isSharedZone(ZoneType.Library);
            for (final Player p1 : game.getPlayers()) {
                // anything already in hand started the game there (Rift)
                p1.setOpeningHandStarters(p1.getCardsIn(ZoneType.Hand));
                if (paiGow) {
                    continue; // the pile already in hand is the opening hand, with no library to draw from
                }
                if (dealt) {
                    continue;
                }
                // Choose starting hand for each player with multiple hands
                if (StaticData.instance().getFilteredHandsEnabled() ) {
                    drawStartingHand(p1);
                } else {
                    p1.drawCards(p1.getStartingHandSize() - p1.getOpeningHandStartersInHand());
                }

                BackupPlanService backupPlans = new BackupPlanService(p1);
                if (backupPlans.initializeExtraHands()) {
                    backupPlans.chooseHand();
                }
            }
            if (dealt) {
                final Map<Player, Integer> handSizes = Maps.newLinkedHashMap();
                for (final Player p1 : game.getPlayersInTurnOrder(first)) {
                    handSizes.put(p1, p1.getStartingHandSize() - p1.getOpeningHandStartersInHand());
                }
                dealCards(handSizes, null, null);
            }

            // Judge Tower: no hand, no mulligan
            final boolean noHands = game.getJudge() != null && game.getJudge().getOptions().startingHand == 0;
            if (game.getRules().getGameType() != GameType.Puzzle && !paiGow && !noHands) {
                new MulliganService(first).perform();
            }
            if (game.isGameOver()) { break; } // conceded during "mulligan" prompt

            // after the mulligans, which shuffle the hand away and redraw up to the maximum hand size
            for (final Player p1 : game.getPlayers()) {
                p1.runStartGameScripts();
            }

            game.setAge(GameStage.Play);

            //<THIS CODE WILL WORK WITH PHASE = NULL>
            if (game.getRules().hasAppliedVariant(GameType.Planechase)) {
                first.initPlane();
                for (final Player p1 : game.getPlayers()) {
                    p1.createPlanechaseEffects(game);
                }
            }

            first = runOpeningHandActions(first);
            if (game.getAfterMulligans() != null) {
                game.getAfterMulligans().accept(first);
            }
            createPrintedTokenHiding();
            checkStateEffects(true); // why?

            // Run Trigger beginning of the game
            game.getTriggerHandler().runTrigger(TriggerType.NewGame, AbilityKey.newMap(), true);
            //</THIS CODE WILL WORK WITH PHASE = NULL>

            game.setStartingPlayer(first);
            game.getPhaseHandler().startFirstTurn(first, startGameHook);
            //after game ends, ensure Auto-Pass canceled for all players so it doesn't apply to next game
            for (Player p : game.getRegisteredPlayers()) {
                p.setNumCardsInHandStartedThisTurnWith(p.getCardsIn(ZoneType.Hand).size());
                p.getController().autoPassCancel();
            }

            first = game.getPhaseHandler().getPlayerTurn(); // needed only for restart
        } while (game.getAge() == GameStage.RestartedByKarn);
    }

    private Player determineFirstTurnPlayer(final GameOutcome lastGameOutcome) {
        // Only cut/coin toss if it's the first game of the match
        Player goesFirst = null;

        if (game != null) {
            if (game.getRules().getGameType().equals(GameType.Puzzle)) {
                return game.getPlayers().get(0);
            }

            // the heroes go first against the Hydra and the Horde
            final Player hero = forge.game.herospath.HerosPath.firstPlayer(game);
            if (hero != null) {
                return hero;
            }

            // 904.6: in Archenemy games the Archenemy goes first
            if (game.getRules().hasAppliedVariant(GameType.Archenemy)) {
                for (Player p : game.getPlayers()) {
                    if (p.isArchenemy()) {
                        return p;
                    }
                }
            }
        }
        // Power Play - Each player with a Power Play in the CommandZone becomes the Starting Player
        Set<Player> powerPlayers = Sets.newHashSet();
        for (Card c : game.getCardsIn(ZoneType.Command)) {
            if (c.getName().equals("Power Play")) {
                powerPlayers.add(c.getOwner());
            }
        }

        if (!powerPlayers.isEmpty()) {
            List<Player> players = Lists.newArrayList(powerPlayers);
            Collections.shuffle(players, MyRandom.getRandom());
            return players.get(0);
        }

        if (PaiGowMagic.isPlayed(game.getRules())) {
            return determinePaiGowFirstPlayer(lastGameOutcome);
        }

        boolean isFirstGame = lastGameOutcome == null;
        if (isFirstGame) {
            goesFirst = Aggregates.random(game.getPlayers());
        } else {
            for (Player p : game.getPlayers()) {
                if (!lastGameOutcome.isWinner(p.getRegisteredPlayer())) {
                    goesFirst = p;
                    break;
                }
            }
        }

        if (goesFirst == null) {
            // This happens in hotseat matches when 2 equal lobbyplayers play.
            // No one of them has lost, so cannot decide who goes first .
            goesFirst = game.getPlayers().get(0); // does not really matter who plays first - it's controlled from the same computer.
        }

        if (isFirstGame) {
            game.fireEvent(new GameEventFlipCoin(goesFirst.getView(), true, true));
        }

        for (Player p : game.getPlayers()) {
            if (p != goesFirst) {
                p.getController().awaitNextInput(); //show "Waiting for opponent..." while first player chooses whether to go first or keep their hand
            }
        }
        goesFirst = goesFirst.getController().chooseStartingPlayer(isFirstGame);
        // CR 103.1a: with shared team turns there's a starting team, whose turn is its primary player's (805.2) -
        // that also puts the whole team first in seat order for mulligans and opening-hand actions (805.3)
        return goesFirst.getGiantTeam().get(0);
    }

    /**
     * Pai Gow: a coin flip for the first game (user ruling 2026-10-30, not "whoever made their piles first" - the AI
     * makes its piles at once), then the loser of the previous game, or after a draw whoever played first in it.
     * With no library there's nothing to gain from drawing first, so the chosen player isn't asked.
     */
    private Player determinePaiGowFirstPlayer(final GameOutcome lastGameOutcome) {
        if (lastGameOutcome == null || game.getMatch().getOutcomes().isEmpty()) {
            final Player flipped = Aggregates.random(game.getPlayers());
            game.fireEvent(new GameEventFlipCoin(flipped.getView(), true, true));
            return flipped;
        }
        if (lastGameOutcome.isDraw()) {
            for (final Player p : game.getPlayers()) {
                if (p.getRegisteredPlayer() == game.getMatch().getLastStartingPlayer()) {
                    return p;
                }
            }
        }
        for (final Player p : game.getPlayers()) {
            if (!lastGameOutcome.isWinner(p.getRegisteredPlayer())) {
                return p;
            }
        }
        return game.getPlayers().get(0);
    }

    private void runPreOpeningHandActions(final Player first) {
        Player takesAction = first;
        do {
            // Sovereign's Realm - your starting hand size is five
            for (Card c : takesAction.getCardsIn(ZoneType.Command)) {
                if (c.getName().equals("Sovereign's Realm")) {
                    takesAction.setStartingHandSize(5);
                    break;
                }
            }

            basicsBecomeLands(takesAction);
            List<Card> ploys = CardLists.filter(takesAction.getCardsIn(ZoneType.Command), input -> input.getName().equals("Emissary's Ploy"));
            CardCollectionView all = CardLists.filterControlledBy(game.getCardsInGame(), takesAction);
            // Cryptic Spires, Your Mana Rock: colors marked while building the deck (SETCOLORID)
            List<Card> spires = CardLists.filter(all, input -> input.getRules() != null && input.getRules().getSetColorID() > 0);

            int chosen = 1;
            List<Integer> cmc = Lists.newArrayList(1, 2, 3);

            for (Card c : ploys) {
                if (!cmc.isEmpty()) {
                    SpellAbility sa = new SpellAbility.EmptySa(ApiType.ChooseNumber, c, takesAction);
                    chosen = takesAction.getController().chooseNumber(sa, "Emissary's Ploy", cmc, c.getOwner());
                    cmc.remove((Object)chosen);
                }

                c.setChosenNumber(chosen);
            }
            for (Card c : spires) {
                // colors not marked in the deck editor are chosen now, as the game begins, and kept all game
                // (user ruling 2026-10-21); the AI picks its deck's most prominent ones
                if (!c.hasMarkedColor()) {
                    final int n = c.getRules().getSetColorID();
                    String prompt = c.getTranslatedName() + ": " +
                            Localizer.getInstance().getMessage("lblChooseNColors", Lang.getNumeral(n));
                    SpellAbility sa = new SpellAbility.EmptySa(ApiType.ChooseColor, c, takesAction);
                    sa.putParam("AILogic", n == 2 ? "MostProminentDualInComputerDeck" : "MostProminentInComputerDeck");
                    c.setMarkedColors(takesAction.getController().chooseColors(prompt, sa, n, n, ColorSet.WUBRG));
                }
            }
            // The Local Guides, A-Town: a person whose deck asks says which city they're in, once a match (honor system)
            if (!takesAction.getController().isAI() && takesAction.getMatchNote("City") == null) {
                for (Card c : all) {
                    if (c.hasSVar("AsksCity")) {
                        SpellAbility sa = new SpellAbility.EmptySa(ApiType.ChooseType, c, takesAction);
                        final String city = takesAction.getController().guessString(sa, "Which city are you in?");
                        if (city != null && !city.trim().isEmpty()) {
                            takesAction.setMatchNote("City", city.trim());
                        }
                        break;
                    }
                }
            }
            // Windy City Aven/Elemental: whether a person attended that MagicCon is asked once per match (honor
            // system); the AI attended at random, decided once per match (user ruling 2026-10-22)
            for (Card c : all) {
                if (!c.hasSVar("AsksMagicCon")) {
                    continue;
                }
                final String con = c.getSVar("AsksMagicCon");
                final String key = "AttendedMagicCon:" + con;
                if (takesAction.getMatchNote(key) == null) {
                    final boolean attended;
                    if (takesAction.getController().isAI()) {
                        attended = forge.util.MyRandom.getRandom().nextBoolean();
                    } else {
                        SpellAbility sa = new SpellAbility.EmptySa(ApiType.Pump, c, takesAction);
                        attended = takesAction.getController().confirmAction(sa, null, "Did you attend MagicCon: " + con + "?", null);
                    }
                    takesAction.setMatchNote(key, attended);
                }
            }
            // The Fifth Alias: if it's your commander or in your deck, secretly list that many nonland cards in your deck.
            // Offered sorted by name, so choosing doesn't show the library's order.
            for (Card c : all) {
                if (!c.hasSVar("AsksSecretList") || !(c.isInZone(ZoneType.Library) || c.isCommander() && c.isInZone(ZoneType.Command))) {
                    continue;
                }
                CardCollection deck = new CardCollection(takesAction.getCardsIn(ZoneType.Library));
                deck.addAll(CardLists.filter(takesAction.getCardsIn(ZoneType.Command), Card::isCommander));
                deck = CardLists.filter(deck, x -> !x.isLand());
                deck.sort(java.util.Comparator.comparing(Card::getName));
                final int n = Integer.parseInt(c.getSVar("AsksSecretList"));
                SpellAbility sa = new SpellAbility.EmptySa(ApiType.ChooseCard, c, takesAction);
                for (Card listed : takesAction.getController().chooseCardsForEffect(deck, sa,
                        "Secretly list " + n + " nonland cards in your deck for " + c, Math.min(n, deck.size()), n, false, null)) {
                    takesAction.addToSecretList(listed);
                }
            }
            // Syx, Robot Overlord: as your commander, secretly write down that many nonartifact creature cards in your deck
            // to be invaders (by name; the AI picks at random)
            for (Card c : takesAction.getCardsIn(ZoneType.Command)) {
                if (!c.isCommander() || !c.hasSVar("AsksInvaders")) {
                    continue;
                }
                final java.util.Map<String, Card> byName = new java.util.TreeMap<>();
                for (Card x : takesAction.getCardsIn(ZoneType.Library)) {
                    if (x.isCreature() && !x.isArtifact()) {
                        byName.putIfAbsent(x.getName(), x);
                    }
                }
                final int n = Math.min(Integer.parseInt(c.getSVar("AsksInvaders")), byName.size());
                final java.util.List<Card> picked = new java.util.ArrayList<>();
                if (takesAction.getController().isAI()) {
                    final java.util.List<Card> pool = new java.util.ArrayList<>(byName.values());
                    java.util.Collections.shuffle(pool, forge.util.MyRandom.getRandom());
                    picked.addAll(pool.subList(0, n));
                } else {
                    SpellAbility sa = new SpellAbility.EmptySa(ApiType.ChooseCard, c, takesAction);
                    picked.addAll(takesAction.getController().chooseCardsForEffect(new CardCollection(byName.values()), sa,
                            "Secretly write down " + n + " nonartifact creature cards in your deck to be invaders", n, n, false, null));
                }
                for (Card x : picked) {
                    takesAction.getInvaderNames().add(x.getName());
                }
            }
            // Mono Eminence (Theopholos): a commander's starting life bonus, if the deck's color identity is that one color
            for (Card c : takesAction.getCardsIn(ZoneType.Command)) {
                if (!c.isCommander() || !c.hasSVar("StartingLifeBonus")) {
                    continue;
                }
                if (c.hasSVar("StartingLifeIfMono") && AbilityUtils.calculateAmount(c,
                        "Count$DeckIdentityMono." + c.getSVar("StartingLifeIfMono"), null) != 1) {
                    continue;
                }
                final int bonus = Integer.parseInt(c.getSVar("StartingLifeBonus"));
                takesAction.setStartingLife(takesAction.getStartingLife() + bonus);
                takesAction.setLife(takesAction.getLife() + bonus, null);
            }
            // The Zonian Brawler: a commander that sets its player's starting life total (SVar StartingLifeSet)
            for (Card c : takesAction.getCardsIn(ZoneType.Command)) {
                if (c.isCommander() && c.hasSVar("StartingLifeSet")) {
                    final int life = Integer.parseInt(c.getSVar("StartingLifeSet"));
                    takesAction.setStartingLife(life);
                    takesAction.setLife(life, null);
                }
            }
            // Mono Eminence (Lorthos): a commander's starting hand size, which is also the maximum hand size (static
            // effects reset that to the starting hand size)
            for (Card c : takesAction.getCardsIn(ZoneType.Command)) {
                if (!c.isCommander() || !c.hasSVar("StartingHandSizeIfMono")) {
                    continue;
                }
                final String[] mono = c.getSVar("StartingHandSizeIfMono").split(":");
                if (AbilityUtils.calculateAmount(c, "Count$DeckIdentityMono." + mono[0], null) == 1) {
                    takesAction.setStartingHandSize(Integer.parseInt(mono[1]));
                    takesAction.setMaxHandSize(Integer.parseInt(mono[1]));
                }
            }
            // The Flavormancer: as your commander, the legendary creature and planeswalker cards in your deck that are
            // flavorfully Heroes or Villains perpetually gain that creature type. A person marks their own (honor
            // system, user ruling 2026-10-21); the AI goes by the commander's HeroNames/VillainNames lists
            for (Card c : takesAction.getCardsIn(ZoneType.Command)) {
                if (!c.isCommander() || !c.hasSVar("HeroNames")) {
                    continue;
                }
                final CardCollection deck = new CardCollection(takesAction.getCardsIn(ZoneType.Library));
                deck.addAll(CardLists.filter(takesAction.getCardsIn(ZoneType.Command), Card::isCommander));
                final CardCollection legends = CardLists.filter(deck, x -> x.getType().isLegendary()
                        && (x.isCreature() || x.isPlaneswalker()));
                legends.sort(java.util.Comparator.comparing(Card::getName));
                final CardCollection heroes = new CardCollection();
                final CardCollection villains = new CardCollection();
                if (takesAction.getController().isAI()) {
                    final java.util.Set<String> heroNames = java.util.Set.of(c.getSVar("HeroNames").split(";"));
                    final java.util.Set<String> villainNames = java.util.Set.of(c.getSVar("VillainNames").split(";"));
                    for (Card x : legends) {
                        if (faceNames(x).stream().anyMatch(heroNames::contains)) {
                            heroes.add(x);
                        } else if (faceNames(x).stream().anyMatch(villainNames::contains)) {
                            villains.add(x);
                        }
                    }
                } else if (!legends.isEmpty()) {
                    SpellAbility sa = new SpellAbility.EmptySa(ApiType.ChooseCard, c, takesAction);
                    heroes.addAll(takesAction.getController().chooseCardsForEffect(legends, sa,
                            "The Flavormancer: choose the cards in your deck that are flavorfully Heroes", 0, legends.size(), true, null));
                    final CardCollection rest = new CardCollection(legends);
                    rest.removeAll(heroes);
                    if (!rest.isEmpty()) {
                        villains.addAll(takesAction.getController().chooseCardsForEffect(rest, sa,
                                "The Flavormancer: choose the cards in your deck that are flavorfully Villains", 0, rest.size(), true, null));
                    }
                }
                for (Card x : heroes) {
                    final SpellAbility become = AbilityFactory.getAbility("DB$ Animate | Defined$ Self | Types$ Hero | Duration$ Perpetual", x);
                    become.setActivatingPlayer(takesAction);
                    AbilityUtils.resolve(become);
                }
                for (Card x : villains) {
                    final SpellAbility become = AbilityFactory.getAbility("DB$ Animate | Defined$ Self | Types$ Villain | Duration$ Perpetual", x);
                    become.setActivatingPlayer(takesAction);
                    AbilityUtils.resolve(become);
                }
            }
            // Command From the Shadows: while it's in a command zone, every commander starts face down and secret to
            // its controller's opponents, until cast for the first time (user ruling 2026-10-22)
            if (game.getCardsIn(ZoneType.Command).anyMatch(c -> c.hasSVar("SecretCommanders"))) {
                for (Card c : takesAction.getCardsIn(ZoneType.Command)) {
                    if (c.isCommander()) {
                        c.setSecretCommander(true);
                    }
                }
            }
            // The Rhystic Storyteller: as your commander, your deck can't use sleeves
            for (Card c : takesAction.getCardsIn(ZoneType.Command)) {
                if (c.isCommander() && c.hasSVar("CommanderUnsleeved")) {
                    takesAction.setForcedUnsleeved(true);
                }
            }
            // The Snapstone Wielder: as your commander, with no land cards in your deck, your starting hand size is
            // NoLandsHandSize and NoLandsCommanderEffect (its mana counters) applies for the rest of the game
            for (Card c : takesAction.getCardsIn(ZoneType.Command)) {
                if (!c.isCommander() || !c.hasSVar("NoLandsCommanderEffect")) {
                    continue;
                }
                final CardCollection deck = new CardCollection(takesAction.getCardsIn(ZoneType.Library));
                deck.addAll(CardLists.filter(takesAction.getCardsIn(ZoneType.Command), Card::isCommander));
                if (deck.anyMatch(Card::isLand)) {
                    continue;
                }
                if (c.hasSVar("NoLandsHandSize")) {
                    takesAction.setStartingHandSize(Integer.parseInt(c.getSVar("NoLandsHandSize")));
                }
                final SpellAbility effect = AbilityFactory.getAbility(c.getSVar("NoLandsCommanderEffect"), c);
                effect.setActivatingPlayer(takesAction);
                AbilityUtils.resolve(effect);
            }
            // Unknown Event: a deck with a card that cares about a team joins one now, if not already this match
            forge.game.ability.effects.ChooseTeamEffect.chooseForDeck(takesAction, all);
            // Common Curve Filler: a number written in during deckbuilding is chosen now and kept all game
            // (user ruling 2026-10-21); the AI fills the emptiest slot of its curve from two to five
            for (Card c : all) {
                if (!c.hasSVar("DeckbuildingNumber") || c.isInZone(ZoneType.Sideboard)) {
                    continue;
                }
                final String[] range = c.getSVar("DeckbuildingNumber").split("-");
                final int lo = Integer.parseInt(range[0]), hi = Integer.parseInt(range[1]);
                final int n;
                if (takesAction.isAI()) {
                    n = curveGap(takesAction, Math.max(lo, 2), Math.min(hi, 5));
                } else {
                    SpellAbility sa = new SpellAbility.EmptySa(ApiType.ChooseNumber, c, takesAction);
                    n = takesAction.getController().chooseNumber(sa, c.getTranslatedName()
                            + ": write a number from " + lo + " to " + hi + " in its mana cost, power, and toughness", lo, hi);
                }
                c.writeDeckbuildingNumber(n);
            }
            // Mark Ritual: whether each copy is signed by someone who has ever designed a Magic card is asked once,
            // as the match begins (honor system); the AI's copies are unsigned (user ruling 2026-10-21)
            final Map<String, Integer> copies = Maps.newHashMap();
            final List<Card> rituals = CardLists.filter(all, x -> x.hasSVar("SignedByDesignerSwap"));
            rituals.sort(java.util.Comparator.comparingInt(Card::getId));
            for (Card c : rituals) {
                final int copy = copies.merge(c.getName(), 1, Integer::sum);
                if (takesAction.isAI() || c.isInZone(ZoneType.Sideboard)) {
                    continue;
                }
                final String key = "SignedByDesigner:" + c.getName() + "#" + copy;
                Object signed = takesAction.getMatchNote(key);
                if (signed == null) {
                    SpellAbility sa = new SpellAbility.EmptySa(ApiType.Mana, c, takesAction);
                    signed = takesAction.getController().confirmAction(sa, null, "Is copy " + copy + " of "
                            + c.getTranslatedName() + " in your deck signed by someone who has ever designed a Magic card?", null);
                    takesAction.setMatchNote(key, signed);
                }
                if (Boolean.TRUE.equals(signed)) {
                    c.signByDesigner();
                }
            }
            // Mysterious Hero: a sleeved deck may cover it with another creature card before the game begins
            forge.game.ability.effects.SecretIdentityEffect.offerCovers(takesAction);
            // Artist Alley: the colors an illustrator signed in each copy's art box, asked the same way (honor
            // system, like Mark Ritual); the AI's copies are unsigned
            copies.clear();
            final List<Card> alleys = CardLists.filter(all, x -> x.hasSVar("AsksSignedColors"));
            alleys.sort(java.util.Comparator.comparingInt(Card::getId));
            for (Card c : alleys) {
                final int copy = copies.merge(c.getName(), 1, Integer::sum);
                if (takesAction.isAI() || c.isInZone(ZoneType.Sideboard)) {
                    continue;
                }
                final String key = "SignedColors:" + c.getName() + "#" + copy;
                Object colors = takesAction.getMatchNote(key);
                if (!(colors instanceof ColorSet)) {
                    SpellAbility sa = new SpellAbility.EmptySa(ApiType.ChooseColor, c, takesAction);
                    colors = takesAction.getController().chooseColors("Copy " + copy + " of " + c.getTranslatedName()
                            + ": choose each color signed in its art box by someone who has illustrated a printed Magic card",
                            sa, 0, 5, ColorSet.WUBRG);
                    takesAction.setMatchNote(key, colors);
                }
                c.setMarkedColors((ColorSet) colors);
            }
            // Awoken Nephilim (SVar BecomesCopyOf:<names>): the card named during deck construction, chosen now and kept
            // for the match, which it's a copy of in every zone except it's also legendary
            copies.clear();
            final List<Card> namedCopies = CardLists.filter(all, x -> x.hasSVar("BecomesCopyOf") && !x.isInZone(ZoneType.Sideboard));
            namedCopies.sort(java.util.Comparator.comparingInt(Card::getId));
            for (Card c : namedCopies) {
                final int copy = copies.merge(c.getName(), 1, Integer::sum);
                final String key = "NamedCopy:" + c.getName() + "#" + copy;
                String name = takesAction.getMatchNote(key) instanceof String noted ? noted : null;
                if (name == null) {
                    name = chooseNamedCopy(takesAction, c, all);
                    takesAction.setMatchNote(key, name);
                }
                final Card template = forge.game.staticability.StaticAbilityCastAs.template(game, name, takesAction);
                final SpellAbility cause = AbilityFactory.getAbility("DB$ Clone | AddTypes$ Legendary", c);
                cause.setActivatingPlayer(takesAction);
                final long ts = game.getNextTimestamp();
                c.addCloneState(CardFactory.getCloneStates(template, c, cause), ts);
                c.addPerpetual(new forge.game.card.perpetual.PerpetualClone(ts, template, cause));
                c.updateStateForView();
            }
            // Enolc, Perfect Clone (SVar CopiesOtherCommander): one of two partner commanders is a copy of the other, in
            // every zone, except it keeps its own name
            for (Card c : CardLists.filter(takesAction.getCommanders(), x -> x.hasSVar("CopiesOtherCommander"))) {
                final List<Card> others = CardLists.filter(takesAction.getCommanders(), x -> x != c);
                if (takesAction.getCommanders().size() != 2 || others.isEmpty() || others.get(0).hasSVar("CopiesOtherCommander")) {
                    continue;
                }
                final SpellAbility cause = AbilityFactory.getAbility("DB$ Clone | KeepName$ True", c);
                cause.setActivatingPlayer(takesAction);
                final long ts = game.getNextTimestamp();
                c.addCloneState(CardFactory.getCloneStates(others.get(0), c, cause), ts);
                c.addPerpetual(new forge.game.card.perpetual.PerpetualClone(ts, others.get(0), cause));
                c.updateStateForView();
            }
            // Your Favorite Missing Character: "during deckbuilding" choices are made now and kept for the match
            // (user ruling 2026-10-21); the AI picks to suit its deck
            copies.clear();
            final List<Card> missing = CardLists.filter(all, x -> x.hasSVar("AsksMissingCharacter") && !x.isInZone(ZoneType.Sideboard));
            missing.sort(java.util.Comparator.comparingInt(Card::getId));
            for (Card c : missing) {
                final int copy = copies.merge(c.getName(), 1, Integer::sum);
                final String key = "MissingCharacter:" + c.getName() + "#" + copy;
                List<?> choices = takesAction.getMatchNote(key) instanceof List<?> noted ? noted : null;
                if (choices == null) {
                    choices = chooseMissingCharacter(takesAction, c);
                    takesAction.setMatchNote(key, choices);
                }
                @SuppressWarnings("unchecked")
                final List<String> types = (List<String>) choices.get(1);
                c.writeMissingCharacter((ColorSet) choices.get(0), types, (String) choices.get(2), (String) choices.get(3));
            }
            for (Card c : all) {
                if (c.isInZone(ZoneType.Sideboard)) {
                    continue;
                }
                if (c.hasSVar("AsksCollege")) {
                    chooseCollegeAndKin(takesAction, c, all);
                }
                // Retto, Family Racer: five creature cards secretly written down as the family, each game. A person
                // picks them from card-name search (my call); the AI takes its five biggest creatures
                if (c.hasSVar("AsksFamily") && takesAction.getMatchNote("Family:" + game.getId()) == null) {
                    final List<String> family = Lists.newArrayList();
                    if (takesAction.isAI()) {
                        final List<Card> creatures = CardLists.filter(all, x -> x.isCreature() && !x.isToken() && x != c);
                        creatures.sort(java.util.Comparator.comparingInt((Card x) -> x.getCMC()).reversed());
                        for (final Card x : creatures) {
                            if (family.size() < 5 && !family.contains(x.getName())) {
                                family.add(x.getName());
                            }
                        }
                    } else {
                        final SpellAbility sa = new SpellAbility.EmptySa(ApiType.NameCard, c, takesAction);
                        for (int i = 1; i <= 5; i++) {
                            final String name = takesAction.getController().chooseCardName(sa,
                                    f -> f.getType().isCreature(), "Card.Creature", c.getTranslatedName()
                                            + ": secretly write down family member " + i + " of 5");
                            if (name != null && !name.isEmpty()) {
                                family.add(name);
                            }
                        }
                    }
                    takesAction.setMatchNote("Family:" + game.getId(), family);
                }
                if (c.hasSVar("AsksReleaseYear") && c.isCommander()) {
                    chooseReleaseYear(takesAction, c, all);
                }
                if (c.hasSVar("AsksFaction") && c.isCommander()) {
                    chooseFaction(takesAction, c, all);
                }
                if (c.hasSVar("SecretMissions") && c.isInZone(ZoneType.Command) && takesAction.equals(c.getOwner())) {
                    chooseSecretMission(takesAction, c);
                }
                // The Convincing General: "As the game begins, if this creature is your commander, ..."
                if (c.hasSVar("AtGameStartIfCommander") && c.isCommander()) {
                    final SpellAbility start = AbilityFactory.getAbility(c.getSVar("AtGameStartIfCommander"), c);
                    start.setActivatingPlayer(takesAction);
                    AbilityUtils.resolve(start);
                }
            }
            for (Card c : all) {
                if (c.hasKeyword(Keyword.LEGACY) && c.getLegacyWord() == null && !c.isInZone(ZoneType.Sideboard)) {
                    writeLegacyWord(takesAction, c, all);
                }
                if (c.hasSVar("BuildOptions") && takesAction.equals(c.getOwner())) {
                    buildCard(takesAction, c, all);
                }
                // Applejack: the toys its owner owns, listed once per match as the game begins (user ruling)
                if (c.hasSVar("ToyBox") && takesAction.equals(c.getOwner()) && !c.isInZone(ZoneType.Sideboard)) {
                    forge.game.ability.effects.ToyEffect.toyBox(takesAction, c);
                }
                if (c.hasSVar("DeckChoiceA") && takesAction.equals(c.getOwner())) {
                    chooseDeckOptions(takesAction, c, all);
                }
            }
            takesAction = game.getNextPlayerAfter(takesAction);
        } while (takesAction != first);
    }

    // The Strixhaven-Lorwyn Rover's colleges and Lorwyn creature types, as printed on it
    private static final Map<String, String> COLLEGES = new java.util.LinkedHashMap<>();
    static {
        COLLEGES.put("Lorehold", "red,white");
        COLLEGES.put("Prismari", "blue,red");
        COLLEGES.put("Quandrix", "green,blue");
        COLLEGES.put("Silverquill", "white,black");
        COLLEGES.put("Witherbloom", "black,green");
    }
    private static final List<String> LORWYN_TYPES = List.of("Elemental", "Elf", "Faerie", "Giant", "Goblin", "Kithkin",
            "Merfolk", "Treefolk");

    /**
     * The Strixhaven-Lorwyn Rover: before the game begins, a college whose colors the rest of the deck fits (user
     * ruling 2026-10-21; any college if none does) and a Lorwyn creature type. The AI takes the first college that
     * fits and the Lorwyn type most of its creatures have.
     */
    /** The card named for an Awoken Nephilim: one whose color identity holds the rest of the deck's, if any does. */
    /**
     * The Wondrous Architect (SVar BasicsBecome:<lands>), as the commander: for each of those lands that isn't in the deck,
     * the player may choose a basic land card, and every card of that name in the deck becomes the land. The AI chooses the
     * basics it has the most of.
     */
    private static void basicsBecomeLands(final Player p) {
        for (final Card commander : new CardCollection(p.getCommanders())) {
            if (!commander.hasSVar("BasicsBecome")) {
                continue;
            }
            for (final String land : commander.getSVar("BasicsBecome").split(";")) {
                final Zone library = p.getZone(ZoneType.Library);
                final forge.item.PaperCard paper = StaticData.instance().getCommonCards().getCard(land);
                if (paper == null || library.getCards().anyMatch(c -> c.getName().equals(land))) {
                    continue;
                }
                final Map<String, Integer> basics = new java.util.TreeMap<>();
                for (final Card c : library.getCards()) {
                    if (c.isBasicLand()) {
                        basics.merge(c.getName(), 1, Integer::sum);
                    }
                }
                if (basics.isEmpty()) {
                    return;
                }
                final String basic = p.isAI() ? java.util.Collections.max(basics.entrySet(), Map.Entry.comparingByValue()).getKey()
                        : p.getController().chooseSomeType("basic land card to become " + land,
                                new SpellAbility.EmptySa(ApiType.NameCard, commander, p), basics.keySet(), true);
                if (basic == null || !basics.containsKey(basic)) {
                    continue;
                }
                final List<Card> cards = Lists.newArrayList();
                for (final Card c : library.getCards()) {
                    if (!c.getName().equals(basic)) {
                        cards.add(c);
                        continue;
                    }
                    final Card become = Card.fromPaperCard(paper, p);
                    become.setStartingDeckCard(true);
                    cards.add(become);
                }
                library.setCards(cards);
                p.getGame().getGameLog().add(GameLogEntryType.INFORMATION, "Each " + basic + " in " + p + "'s deck becomes " + land + ".");
            }
        }
    }

    private static String chooseNamedCopy(final Player p, final Card c, final CardCollectionView all) {
        byte deck = 0;
        for (final Card each : all) {
            if (each != c && !each.isToken() && each.getRules() != null) {
                deck |= each.getRules().getColorIdentity().getColor();
            }
        }
        final List<String> names = Arrays.asList(c.getSVar("BecomesCopyOf").split(","));
        final List<String> fitting = Lists.newArrayList();
        for (final String name : names) {
            final forge.item.PaperCard pc = StaticData.instance().getCommonCards().getUniqueByName(name);
            if (pc != null && ColorSet.fromMask(deck).hasNoColorsExcept(pc.getRules().getColorIdentity())) {
                fitting.add(name);
            }
        }
        if (fitting.isEmpty()) {
            fitting.addAll(names);
        }
        if (p.isAI() || fitting.size() == 1) {
            return fitting.get(0);
        }
        final SpellAbility sa = new SpellAbility.EmptySa(ApiType.NameCard, c, p);
        final String chosen = p.getController().chooseSomeType("Card", sa, fitting);
        return chosen == null ? fitting.get(0) : chosen;
    }

    private static void chooseCollegeAndKin(final Player p, final Card c, final CardCollectionView all) {
        byte deck = 0;
        for (final Card each : all) {
            if (each != c && !each.isToken() && each.getRules() != null) {
                deck |= each.getRules().getColorIdentity().getColor();
            }
        }
        final List<String> fitting = Lists.newArrayList();
        for (final Map.Entry<String, String> e : COLLEGES.entrySet()) {
            if (ColorSet.fromMask(deck).hasNoColorsExcept(ColorSet.fromNames(e.getValue().split(",")))) {
                fitting.add(e.getKey());
            }
        }
        if (fitting.isEmpty()) {
            fitting.addAll(COLLEGES.keySet());
        }
        final SpellAbility sa = new SpellAbility.EmptySa(ApiType.ChooseType, c, p);
        final String college = p.isAI() || fitting.size() == 1 ? fitting.get(0)
                : p.getController().chooseSomeType("College", sa, fitting);
        String kin;
        if (p.isAI()) {
            kin = LORWYN_TYPES.get(0);
            int most = -1;
            for (final String type : LORWYN_TYPES) {
                final int n = CardLists.count(all, x -> x.isCreature() && x.getType().hasCreatureType(type));
                if (n > most) {
                    most = n;
                    kin = type;
                }
            }
        } else {
            kin = p.getController().chooseSomeType("Creature", sa, LORWYN_TYPES);
        }
        c.setChosenColors(Lists.newArrayList(COLLEGES.get(college).split(",")));
        c.setChosenType(kin);
        c.getGame().getGameLog().add(GameLogEntryType.INFORMATION, c + ": " + college + " and " + kin + ".");
    }

    // The Faction Dragon's factions: the watermarks that stand for a group of colors, checked against what Scryfall's
    // cards with each watermark share (2026-10-22): the guilds, Khans clans, dragonlord clans, colleges and families
    public static final Map<String, String> FACTIONS = new java.util.LinkedHashMap<>();
    static {
        for (final String[] f : new String[][] {
                {"azorius", "W U"}, {"dimir", "U B"}, {"rakdos", "B R"}, {"gruul", "R G"}, {"selesnya", "W G"},
                {"orzhov", "W B"}, {"izzet", "U R"}, {"golgari", "B G"}, {"boros", "W R"}, {"simic", "U G"},
                {"abzan", "W B G"}, {"jeskai", "W U R"}, {"sultai", "U B G"}, {"mardu", "W B R"}, {"temur", "U R G"},
                {"dromoka", "W G"}, {"ojutai", "W U"}, {"silumgar", "U B"}, {"kolaghan", "B R"}, {"atarka", "R G"},
                {"lorehold", "W R"}, {"prismari", "U R"}, {"quandrix", "U G"}, {"silverquill", "W B"}, {"witherbloom", "B G"},
                {"brokers", "W U G"}, {"obscura", "W U B"}, {"maestros", "U B R"}, {"riveteers", "B R G"}, {"cabaretti", "W R G"}}) {
            FACTIONS.put(f[0], f[1]);
        }
    }

    /**
     * The Faction Dragon: a faction chosen "during deck building", as the game begins (user ruling 2026-10-21): one
     * whose colors the rest of the deck fits, if any does. Its mana cost becomes the faction's symbols. The AI takes the
     * fitting faction whose watermark is on the most of its cards.
     */
    private static void chooseFaction(final Player p, final Card c, final CardCollectionView all) {
        byte deck = 0;
        for (final Card each : all) {
            if (each != c && !each.isToken() && each.getRules() != null) {
                deck |= each.getRules().getColorIdentity().getColor();
            }
        }
        final List<String> fitting = Lists.newArrayList();
        for (final Map.Entry<String, String> e : FACTIONS.entrySet()) {
            if (ColorSet.fromMask(deck).hasNoColorsExcept(ColorSet.fromNames(e.getValue().replace(" ", "").toCharArray()))) {
                fitting.add(e.getKey());
            }
        }
        if (fitting.isEmpty()) {
            fitting.addAll(FACTIONS.keySet());
        }
        String faction = fitting.get(0);
        if (p.isAI()) {
            int most = -1;
            for (final String f : fitting) {
                final int n = CardLists.count(all, x -> x.getWatermarks().stream().anyMatch(f::equalsIgnoreCase));
                if (n > most) {
                    most = n;
                    faction = f;
                }
            }
        } else if (fitting.size() > 1) {
            final Map<String, String> byName = new java.util.LinkedHashMap<>();
            for (final String f : fitting) {
                byName.put(forge.card.PrintingTraits.watermarkName(f), f);
            }
            final SpellAbility sa = new SpellAbility.EmptySa(ApiType.ChooseType, c, p);
            faction = byName.get(p.getController().chooseSomeType("Faction", sa, byName.keySet()));
        }
        final forge.card.mana.ManaCost cost = new forge.card.mana.ManaCost(new forge.card.mana.ManaCostParser(FACTIONS.get(faction)));
        for (final CardStateName name : c.getStates()) {
            c.getState(name).setManaCost(cost);
        }
        c.setChosenType(faction);
        final List<String> colors = Lists.newArrayList();
        for (final char sym : FACTIONS.get(faction).replace(" ", "").toCharArray()) {
            colors.add(forge.card.MagicColor.toLongString(forge.card.MagicColor.fromName(sym)));
        }
        c.setChosenColors(colors);
        c.updateStateForView();
    }

    /**
     * The Generational Historian: the year has to fit every printing in the deck, so with all of them from one year
     * that's it; otherwise (honor system) any year (user ruling 2026-10-21). The AI then takes its most common year.
     */
    private static void chooseReleaseYear(final Player p, final Card c, final CardCollectionView all) {
        final Map<Integer, Integer> years = Maps.newHashMap();
        for (final Card each : all) {
            if (!each.isToken()) {
                final int year = CardPrintings.releaseYear(each);
                if (year > 0) {
                    years.merge(year, 1, Integer::sum);
                }
            }
        }
        int year;
        if (years.size() == 1) {
            year = years.keySet().iterator().next();
        } else if (p.isAI()) {
            year = years.entrySet().stream().max(Map.Entry.comparingByValue()).map(Map.Entry::getKey).orElse(1993);
        } else {
            final SpellAbility sa = new SpellAbility.EmptySa(ApiType.ChooseNumber, c, p);
            year = p.getController().chooseNumber(sa, c.getTranslatedName() + ": choose a year", 1993,
                    java.time.LocalDate.now().getYear());
        }
        c.setChosenNumber(year);
    }

    /** Your Favorite Missing Character's choices: [two colors, up to three creature types, a name, an ability SVar]. */
    private static List<Object> chooseMissingCharacter(final Player p, final Card c) {
        final String label = c.getTranslatedName() + ": ";
        SpellAbility sa = new SpellAbility.EmptySa(ApiType.ChooseColor, c, p);
        sa.putParam("AILogic", "MostProminentDualInComputerDeck");
        final ColorSet colors = p.getController().chooseColors(label + "choose any two colors", sa, 2, 2, ColorSet.WUBRG);
        final List<String> types = Lists.newArrayList();
        final List<String> typeChoices = Lists.newArrayList(forge.card.CardType.getAllCreatureTypes());
        sa = new SpellAbility.EmptySa(ApiType.ChooseType, c, p);
        for (int i = 0; i < 3; i++) {
            final String type = p.getController().chooseSomeType("Creature", sa, typeChoices, !p.isAI() || i > 0);
            if (type == null) {
                break;
            }
            types.add(type);
            typeChoices.remove(type);
            if (p.isAI() && i >= 1) {
                break;
            }
        }
        final String name = p.getController().guessString(new SpellAbility.EmptySa(ApiType.NameIt, c, p), label + "give it a new name");
        final List<String> abilities = Arrays.asList(c.getSVar("AsksMissingCharacter").split(","));
        String ability;
        if (p.isAI()) {
            // the ability its deck uses most: noncreature spells, Equipment, Sagas, else surveil every upkeep
            final CardCollectionView deck = p.getAllCards();
            if (CardLists.count(deck, x -> x.isEquipment()) >= 3) {
                ability = abilities.get(2);
            } else if (CardLists.count(deck, x -> x.getType().hasSubtype("Saga")) >= 2) {
                ability = abilities.get(0);
            } else if (CardLists.count(deck, x -> !x.isLand() && !x.isCreature()) >= 15) {
                ability = abilities.get(3);
            } else {
                ability = abilities.get(1);
            }
        } else {
            final Map<String, String> byText = Maps.newLinkedHashMap();
            for (final String each : abilities) {
                final String text = c.getSVar(each);
                final int at = text.indexOf("Description$ ");
                byText.put(at < 0 ? each : text.substring(at + "Description$ ".length()).split("\\|")[0].trim(), each);
            }
            ability = byText.get(p.getController().chooseSomeType("MissingAbility", sa, byText.keySet()));
        }
        return Lists.newArrayList(colors, types, name == null ? "" : name.trim(), ability);
    }

    /** The mana value from lo to hi that the fewest of the player's nonland cards have, the lowest on a tie. */
    private static int curveGap(final Player p, final int lo, final int hi) {
        int best = lo, fewest = Integer.MAX_VALUE;
        for (int cmc = lo; cmc <= hi; cmc++) {
            final int value = cmc;
            final int count = CardLists.count(p.getAllCards(), x -> !x.isLand() && !x.hasSVar("DeckbuildingNumber") && x.getCMC() == value);
            if (count < fewest) {
                fewest = count;
                best = cmc;
            }
        }
        return best;
    }

    /** Every word a legacy blank takes: the rules' keyword abilities and ability words, and the engine's own keywords. */
    public static List<String> legacyWordChoices() {
        final Map<String, String> words = new java.util.LinkedHashMap<>();
        for (final String k : forge.card.LegacyWords.getKeywordAbilities()) {
            words.putIfAbsent(k.toLowerCase(java.util.Locale.ROOT), k);
        }
        for (final Keyword k : Keyword.values()) {
            if (k != Keyword.UNDEFINED) {
                words.putIfAbsent(k.toString().toLowerCase(java.util.Locale.ROOT), k.toString());
            }
        }
        final List<String> keywords = Lists.newArrayList(words.values());
        keywords.sort(String.CASE_INSENSITIVE_ORDER);
        final List<String> result = Lists.newArrayList(keywords);
        for (final String w : forge.card.LegacyWords.getAbilityWords()) {
            if (words.putIfAbsent(w.toLowerCase(java.util.Locale.ROOT), w) == null) {
                result.add(w);
            }
        }
        return result;
    }

    /**
     * Convention Maro: "As you create your deck, choose an [A] and a [B]". The owner picks each DeckChoice<letter> SVar's
     * option once per match, as the game begins (user ruling 2026-10-22), for every copy of that card name. The AI picks
     * the option whose DeckChoiceAIValid<letter> matches the most of its nonland cards, or the first one.
     */
    public void chooseDeckOptions(final Player owner, final Card c, final CardCollectionView theirs) {
        final String key = "DeckChoices:" + c.getName();
        if (owner.getMatchNote(key) != null) {
            return;
        }
        final List<String> chosen = Lists.newArrayList();
        for (char letter = 'A'; c.hasSVar("DeckChoice" + letter); letter++) {
            final List<String> options = Arrays.asList(c.getSVar("DeckChoice" + letter).split(";"));
            int pick = 0;
            if (owner.isAI()) {
                final String[] valid = c.getSVar("DeckChoiceAIValid" + letter).split(";");
                int best = -1;
                for (int i = 0; i < options.size() && i < valid.length; i++) {
                    final String v = valid[i];
                    final int n = v.equals("None") ? 0 : CardLists.count(theirs, x -> !x.isLand()
                            && x.getOwner().equals(owner) && x.isValid(v.split(","), owner, c, null));
                    if (n > best) {
                        best = n;
                        pick = i;
                    }
                }
            } else {
                final SpellAbility sa = new SpellAbility.EmptySa(ApiType.ChooseType, c, owner);
                final List<String> labels = Lists.newArrayList();
                for (int i = 0; i < options.size(); i++) {
                    labels.add("[" + letter + (i + 1) + "] " + options.get(i));
                }
                final String label = owner.getController().chooseSomeType(c.getTranslatedName() + ": choose an [" + letter + "]",
                        sa, labels);
                pick = Math.max(0, labels.indexOf(label));
            }
            chosen.add("" + letter + (pick + 1));
            game.getGameLog().add(GameLogEntryType.INFORMATION, owner + " chooses [" + letter + (pick + 1) + "] \""
                    + options.get(pick) + "\" for " + c + ".");
        }
        owner.setMatchNote(key, chosen);
    }

    /**
     * Marchesa's Surprise Party: "Before the game, secretly choose one of the following" - each game, kept from the
     * other players (the log only says a mission was chosen). The AI picks at random.
     */
    private void chooseSecretMission(final Player owner, final Card c) {
        final List<String> missions = Arrays.asList(c.getSVar("SecretMissions").split(";"));
        int pick;
        if (owner.isAI()) {
            pick = forge.util.MyRandom.getRandom().nextInt(missions.size());
        } else {
            final SpellAbility sa = new SpellAbility.EmptySa(ApiType.ChooseType, c, owner);
            final String label = owner.getController().chooseSomeType(c.getTranslatedName() + ": secretly choose a mission",
                    sa, missions, false);
            pick = Math.max(0, missions.indexOf(label));
        }
        owner.setGameNote("SecretMission:" + c.getId(), pick + 1);
        game.getGameLog().add(GameLogEntryType.INFORMATION, owner + " secretly chooses a mission for " + c + ".");
    }

    /**
     * Built Bear's legacy: options circled while building the deck - asked once per match as the game begins, one
     * set per copy (user ruling); the AI circles a fixed build. SVar:BuildOptions lists "points|label|kind|value" per
     * option (an Ability or Trigger value names an SVar; a Trigger's fifth part names its Execute SVar). One point is free; every two more raise the mana cost by {1}. What's circled is printed (copiable).
     */
    public void buildCard(final Player owner, final Card c, final CardCollectionView all) {
        final List<Card> copies = CardLists.filter(all, x -> x.getName().equals(c.getName()) && x.getOwner().equals(owner));
        copies.sort(java.util.Comparator.comparingInt(Card::getId));
        final String key = "Build:" + c.getName() + "#" + copies.indexOf(c);
        final List<String[]> options = Lists.newArrayList();
        for (final String o : c.getSVar("BuildOptions").split(";")) {
            options.add(o.split("\\|"));
        }
        @SuppressWarnings("unchecked")
        List<Integer> picked = owner.getMatchNote(key) instanceof List<?> l ? (List<Integer>) l : null;
        if (picked == null) {
            picked = Lists.newArrayList();
            if (owner.isAI()) {
                for (final String i : c.getSVar("BuildAIPicks").split(",")) {
                    picked.add(Integer.parseInt(i));
                }
            } else {
                final List<SpellAbility> labels = Lists.newArrayList();
                for (final String[] o : options) {
                    final SpellAbility label = new SpellAbility.EmptySa(c, owner);
                    label.setDescription(o[1] + " (" + o[0] + (o[0].equals("1") ? " point)" : " points)"));
                    labels.add(label);
                }
                final List<SpellAbility> chosen = owner.getController().chooseSpellAbilitiesForEffect(labels,
                        new SpellAbility.EmptySa(c, owner), c.getTranslatedName() + ": circle any number of options (1 point is free, then {1} per 2 points)",
                        labels.size(), java.util.Map.of("MinChoiceAmount", 0));
                for (final SpellAbility s : chosen) {
                    picked.add(labels.indexOf(s));
                }
            }
            owner.setMatchNote(key, picked);
        }
        applyBuild(c, picked);
        game.getGameLog().add(GameLogEntryType.INFORMATION, owner + " built " + c + ".");
    }

    /** Built Bear: the circled options, printed on this object (again after each zone change, see changeZone). */
    /**
     * Starting Town NPC: creature cards in a player's hand have the Adventure a permanent that player controls gives them
     * (SVar:HandAdventure), and lose it when no such permanent is left.
     */
    private void syncGrantedAdventures() {
        for (final Player p : game.getPlayers()) {
            String spec = null;
            for (final Card c : p.getCardsIn(ZoneType.Battlefield)) {
                if (c.hasSVar("HandAdventure")) {
                    spec = c.getSVar("HandAdventure");
                    break;
                }
            }
            for (final Card c : p.getCardsIn(ZoneType.Hand)) {
                if (c.getGrantedAdventure() != null && (spec == null || !c.isCreature())) {
                    Card.removeGrantedAdventure(c);
                } else if (spec != null && c.getGrantedAdventure() == null && c.isCreature()
                        && !c.hasState(CardStateName.Secondary) && !c.hasAnySplitState()) {
                    Card.applyGrantedAdventure(c, spec);
                }
            }
        }
    }

    public static void applyBuild(final Card c, final List<Integer> picked) {
        final List<String[]> options = Lists.newArrayList();
        for (final String o : c.getSVar("BuildOptions").split(";")) {
            options.add(o.split("\\|"));
        }
        c.setBuiltOptions(picked);
        final CardState state = c.getState(CardStateName.Original);
        int points = 0;
        for (final int i : picked) {
            final String[] o = options.get(i);
            points += Integer.parseInt(o[0]);
            switch (o[2]) {
                case "Keyword" -> state.addIntrinsicKeyword(o[3], true);
                case "Ability" -> state.addSpellAbility(AbilityFactory.getAbility(c.getSVar(o[3]), c));
                case "PT" -> {
                    final String[] pt = o[3].split("/");
                    state.setBasePower(state.getBasePower() + Integer.parseInt(pt[0]));
                    state.setBaseToughness(state.getBaseToughness() + Integer.parseInt(pt[1]));
                }
                case "Trigger" -> {
                    final forge.game.trigger.Trigger t = forge.game.trigger.TriggerHandler.parseTrigger(c.getSVar(o[3]), c, true);
                    t.setOverridingAbility(AbilityFactory.getAbility(c.getSVar(o[4]), c));
                    state.addTrigger(t);
                }
                default -> { }
            }
        }
        final int extra = points / 2;
        if (extra > 0) {
            final forge.card.mana.ManaCost cost = forge.card.mana.ManaCost.combine(state.getManaCost(), forge.card.mana.ManaCost.get(extra));
            state.setManaCost(cost);
            for (final SpellAbility sa : state.getSpellAbilities()) {
                if (sa.isSpell()) {
                    sa.setPayCosts(new forge.game.cost.Cost(cost, false));
                }
            }
        }
        c.updateKeywordsCache(state);
        c.updateStateForView();
    }

    /** The options chosen for this card's name by its owner (Convention Maro), or none. */
    @SuppressWarnings("unchecked")
    public static List<String> deckChoicesOf(final Card c) {
        if (c.getOwner() == null || !(c.getOwner().getMatchNote("DeckChoices:" + c.getName()) instanceof List<?> l)) {
            return List.of();
        }
        return (List<String>) l;
    }

    /**
     * Legacy, before the game starts: its owner writes a keyword or ability word in the blank, and it stays written on
     * the physical card (the deck copy), never to be changed. The AI writes whichever word the most of its cards have.
     */
    public void writeLegacyWord(final Player owner, final Card c, final CardCollectionView theirs) {
        final List<String> choices = legacyWordChoices();
        String word;
        if (owner.isAI()) {
            word = choices.get(0);
            int best = -1;
            for (final String w : choices) {
                final int n = CardLists.count(theirs, x -> !x.isLand() && x.hasKeywordOrAbilityWord(w));
                if (n > best) {
                    best = n;
                    word = w;
                }
            }
        } else {
            final SpellAbility sa = new SpellAbility.EmptySa(ApiType.ChooseType, c, owner);
            word = owner.getController().chooseSomeType(c.getTranslatedName() + ": write a keyword or ability word",
                    sa, choices);
        }
        if (word == null) {
            return;
        }
        c.setLegacyWord(word);
        game.getMatch().writeLegacyWord(c, word);
        game.getGameLog().add(GameLogEntryType.INFORMATION, owner + " writes \"" + word + "\" on " + c + ".");
    }

    /**
     * Surprise Party: printed tokens can be hidden on the table any time while the game is in progress, before the
     * card that uses them is even drawn (rulings). So a player whose deck has a card with a HidePrintedTokens SVar (the
     * token script) starts with a command-zone effect for hiding them, once per token kind (user, 2026-10-21).
     */
    public void createPrintedTokenHiding() {
        for (final Player p : game.getPlayers()) {
            final java.util.Set<String> scripts = new java.util.HashSet<>();
            for (final Card c : p.getCardsIn(ImmutableList.of(ZoneType.Library, ZoneType.Hand))) {
                if (!c.hasSVar("HidePrintedTokens") || !scripts.add(c.getSVar("HidePrintedTokens"))) {
                    continue;
                }
                final Card eff = SpellAbilityEffect.createEffect(null, c, p, "Printed Tokens", null, game.getNextTimestamp());
                eff.addSpellAbility(AbilityFactory.getAbility(c.getSVar("HidePrintedTokensAbility"), eff));
                eff.updateStateForView();
                moveToCommand(eff, null);
            }
        }
    }

    // Returns the new player to go first
    private Player runOpeningHandActions(final Player first) {
        Player takesAction = first;
        Player newFirst = first;
        do {
            List<SpellAbility> usableFromOpeningHand = Lists.newArrayList();

            // Select what can be activated from a given hand
            for (final Card c : takesAction.getCardsIn(ZoneType.Hand)) {
                for (KeywordInterface inst : c.getKeywords()) {
                    String kw = inst.getOriginal();
                    if (kw.startsWith("MayEffectFromOpeningHand")) {
                        String[] split = kw.split(":");
                        final String effName = split[1];
                        // CR 103.1a: on a starting Two-Headed Giant team, every head counts as the starting player
                        if (split.length > 2 && split[2].equalsIgnoreCase("!PlayFirst") && first.sharesTurnWith(takesAction)) {
                            continue;
                        }

                        final SpellAbility effect = AbilityFactory.getAbility(c.getSVar(effName), c);
                        effect.setActivatingPlayer(takesAction);

                        usableFromOpeningHand.add(effect);
                    }
                }
            }

            // Players are supposed to return the effects in an order they want those to be resolved (Rule 103.5)
            if (!usableFromOpeningHand.isEmpty()) {
                usableFromOpeningHand = takesAction.getController().chooseSaToActivateFromOpeningHand(usableFromOpeningHand);
            }

            for (final SpellAbility sa : usableFromOpeningHand) {
                if (!takesAction.getZone(ZoneType.Hand).contains(sa.getHostCard())) {
                    continue;
                }

                takesAction.getController().playSpellAbilityNoStack(sa, true);
                if (sa.hasParam("BecomeStartingPlayer")) {
                    newFirst = takesAction;
                }
            }
            takesAction = game.getNextPlayerAfter(takesAction);
        } while (takesAction != first);
        // state effects are checked only when someone gets priority
        return newFirst.getGiantTeam().get(0);
    }

    // Invokes given runnable in Game thread pool - used to start game and perform actions from UI (when game-0 waits for input)
    public void invoke(final Runnable proc) {
        if (ThreadUtil.isGameThread()) {
            proc.run();
        } else {
            ThreadUtil.invokeInGameThread(proc);
        }
    }

    public void becomeMonarch(final Player p, final String set) {
        final Player previous = game.getMonarch();
        if (p == null || p.equals(previous)) {
            return;
        }

        if (previous != null)
            previous.removeMonarchEffect();

        // by Monarch losing, its a way to make the game lose the monarch
        if (!p.canBecomeMonarch()) {
            return;
        }

        p.createMonarchEffect(set);
        game.setMonarch(p);

        final Map<AbilityKey, Object> runParams = AbilityKey.mapFromPlayer(p);
        game.getTriggerHandler().runTrigger(TriggerType.BecomeMonarch, runParams, false);
    }

    public void becomeHeadChef(final Player p, final String set) {
        final Player previous = game.getHeadChef();
        if (p == null || p.equals(previous)) {
            return;
        }
        if (previous != null) {
            previous.removeHeadChefEffect();
        }
        p.createHeadChefEffect(set);
        game.setHeadChef(p);
    }

    public void takeInitiative(final Player p, final String set) {
        final Player previous = game.getHasInitiative();
        if (p == null) {
            return;
        }

        if (!p.equals(previous)) {
            if (previous != null) {
                previous.removeInitiativeEffect();
            }

            if (p.hasLost()) { // the person who should take initiative is gone, it goes to next player
                takeInitiative(game.getNextPlayerAfter(p), set);
                return;
            }

            game.setHasInitiative(p);
            p.createInitiativeEffect(set);
        }

        // You can take the initiative even if you already have it
        final Map<AbilityKey, Object> runParams = AbilityKey.mapFromPlayer(p);
        game.getTriggerHandler().runTrigger(TriggerType.TakesInitiative, runParams, false);
    }

    /**
     * Scrycast (Biting Remark): "If you see this card while scrying, you may reveal it and cast it by paying [cost]." The
     * card is cast mid-scry; the rest of what was seen is scried as usual, and no further card is looked at (ruling).
     */
    private void scrycast(final Player p, final CardCollection seen) {
        for (final Card c : new CardCollection(seen)) {
            for (final KeywordInterface ki : c.getKeywords(Keyword.SCRYCAST)) {
                final String cost = ki.getOriginal().split(":", 2)[1];
                final SpellAbility play = AbilityFactory.getAbility("DB$ Play | Defined$ Self | Optional$ True | PlayCost$ "
                        + cost, c);
                play.setActivatingPlayer(p);
                AbilityUtils.resolve(play);
                final Card now = game.getCardState(c, null);
                if (now == null || !now.isInZone(ZoneType.Library)) {
                    game.getGameLog().add(GameLogEntryType.STACK_ADD, p + " revealed " + c + " while scrying and cast it (scrycast).");
                    seen.remove(c);
                    break;
                }
            }
        }
    }

    public void scry(final List<Player> players, int numScry, SpellAbility cause) {
        if (numScry <= 0) {
            // CR 701.22b If a player is instructed to scry 0, no scry event occurs.
            return;
        }

        // in case something alters the scry amount
        Map<Player, Integer> actualPlayers = Maps.newLinkedHashMap();

        for (final Player p : players) {
            int playerScry = numScry;
            final Map<AbilityKey, Object> repParams = AbilityKey.mapFromAffected(p);
            repParams.put(AbilityKey.Source, cause);
            repParams.put(AbilityKey.Num, playerScry);

            switch (game.getReplacementHandler().run(ReplacementType.Scry, repParams)) {
                case NotReplaced:
                    break;
                case Updated:
                    playerScry = (int) repParams.get(AbilityKey.Num);
                    break;
                default:
                    continue;
            }
            if (playerScry > 0) {
                actualPlayers.put(p, playerScry);

                // no real need to separate out the look if there is only one player scrying
                if (players.size() > 1) {
                    revealTo(p.getCardsIn(ZoneType.Library, playerScry), p);
                }
            }
        }

        // make the decisions
        Map<Player, ImmutablePair<CardCollection, CardCollection>> decisions = Maps.newLinkedHashMap();
        for (final Map.Entry<Player, Integer> e : actualPlayers.entrySet()) {
            final Player p = e.getKey();
            final CardCollection topN = new CardCollection(p.getCardsIn(ZoneType.Library, e.getValue()));
            scrycast(p, topN);
            if (topN.isEmpty()) {
                // everything seen was cast: nothing's left to finish scrying (Biting Remark ruling)
                continue;
            }
            ImmutablePair<CardCollection, CardCollection> decision = p.getController().arrangeForScry(topN);
            decisions.put(p, decision);
            int numToTop = decision.getLeft() == null ? 0 : decision.getLeft().size();
            int numToBottom = decision.getRight() == null ? 0 : decision.getRight().size();

            // publicize the decision
            game.fireEvent(new GameEventScry(PlayerView.get(p), numToTop, numToBottom));
        }
        // do the moves after all the decisions (maybe not necessary, but let's
        // do it the official way)
        for (Map.Entry<Player, ImmutablePair<CardCollection, CardCollection>> e : decisions.entrySet()) {
            // no good iterate simultaneously in Java
            final Player p = e.getKey();
            final CardCollection toTop = e.getValue().getLeft();
            final CardCollection toBottom = e.getValue().getRight();
            int numLookedAt = 0;
            if (toTop != null) {
                numLookedAt += toTop.size();
                Collections.reverse(toTop); // reverse to get the correct order
                for (Card c : toTop) {
                    moveToLibrary(c, cause, null);
                }
            }
            if (toBottom != null) {
                numLookedAt += toBottom.size();
                for (Card c : toBottom) {
                    moveToBottomOfLibrary(c, cause, null);
                }
            }

            if (cause != null) {
                final Map<AbilityKey, Object> runParams = AbilityKey.mapFromPlayer(p);
                runParams.put(AbilityKey.ScryNum, numLookedAt);
                runParams.put(AbilityKey.ScryBottom, toBottom == null ? 0 : toBottom.size());
                game.getTriggerHandler().runTrigger(TriggerType.Scry, runParams, false);
            }
            p.incScryThisTurn();
        }
    }

    public CardCollection mill(final PlayerCollection millers, final int numCards, final ZoneType destination, final SpellAbility sa, final Map<AbilityKey, Object> moveParams) {
        final boolean showRevealDialog = sa != null && sa.hasParam("ShowMilledCards");

        final CardCollection milled = new CardCollection();

        for (final Player p : millers) {
            if (!p.isInGame()) {
                continue;
            }

            final CardCollectionView milledPlayer = p.mill(numCards, destination, sa, moveParams);
            milled.addAll(milledPlayer);

            // Reveal the milled cards, so players don't have to manually inspect the
            // graveyard to figure out which ones were milled.
            String toZoneStr = destination.equals(ZoneType.Graveyard) ? "" : " (" +
                    Localizer.getInstance().getMessage("lblMilledToZone", destination.getTranslatedName()) + ")";
            if (showRevealDialog) {
                final String message = Localizer.getInstance().getMessage("lblMilledCards");
                final boolean addSuffix = !toZoneStr.isEmpty();
                reveal(milledPlayer, destination, p, false, message, addSuffix);
            }
            game.fireEvent(new GameEventAddLog(GameLogEntryType.ZONE_CHANGE, p + " milled " +
                    Lang.joinHomogenous(milledPlayer) + toZoneStr + "."));
        }

        if (!milled.isEmpty()) {
            final Map<AbilityKey, Object> runParams = AbilityKey.newMap();
            runParams.put(AbilityKey.Cards, milled);
            game.getTriggerHandler().runTrigger(TriggerType.MilledAll, runParams, false);
        }

        return milled;
    }

    public void dealDamage(final boolean isCombat, final CardDamageTable damageMap, final CardDamageTable preventMap,
                           final GameEntityCounterTable counterTable, final SpellAbility cause) {
        // Clear assigned damage if is combat
        if (isCombat) {
            for (Map.Entry<GameEntity, Map<Card, Integer>> et : damageMap.columnMap().entrySet()) {
                final GameEntity ge = et.getKey();
                if (ge instanceof Card c) {
                    c.clearAssignedDamage();
                }
            }
        }

        // Run replacement effect for each entity dealt damage
        game.getReplacementHandler().runReplaceDamage(isCombat, damageMap, preventMap, counterTable, cause);

        Map<Card, Integer> lethalDamage = Maps.newHashMap();
        Map<Integer, Card> lkiCache = Maps.newHashMap();

        // Actually deal damage according to replaced damage map
        for (Map.Entry<Card, Map<GameEntity, Integer>> et : damageMap.rowMap().entrySet()) {
            final Card sourceLKI = et.getKey();
            int sum = 0;
            for (Map.Entry<GameEntity, Integer> e : et.getValue().entrySet()) {
                // A leftover half shield (Save Life's 2 1/2) still has to bite into ordinary whole
                // damage: the whole part of the shield is an ordinary replacement, so 3 damage
                // arrives here as 1, and shaving the half off it leaves half damage dealt.
                if (e.getValue() > 0 && e.getKey().useHalfPreventShield()) {
                    e.setValue(e.getValue() - 1);
                    if (e.getKey() instanceof Card halfCard) {
                        halfCard.addHalfDamage();
                    } else if (e.getKey() instanceof Player halfPlayer) {
                        halfPlayer.addHalfDamage();
                    }
                }

                if (e.getValue() <= 0) {
                    continue;
                }

                if (e.getKey() instanceof Card c && !lethalDamage.containsKey(c)) {
                    lethalDamage.put(c, c.getExcessDamageValue(false));
                }

                e.setValue(e.getKey().addDamageAfterPrevention(e.getValue(), sourceLKI, cause, isCombat, counterTable));
                sum += e.getValue();

                sourceLKI.getDamageHistory().registerDamage(e.getValue(), isCombat, sourceLKI, e.getKey(), lkiCache);
            }

            // An Unhinged half-power creature deals its leftover 1/2 on top of the whole damage it
            // just assigned. Only combat is handled: that's where a creature's stats become a
            // damage amount implicitly, whereas a scripted amount is whatever the script computed.
            // With several damaged targets the half rides with the first one, since damage
            // assignment has no way to express splitting a half further.
            if (isCombat && sourceLKI.dealsHalfCombatDamage()) {
                GameEntity halfTarget = null;
                for (Map.Entry<GameEntity, Integer> e : et.getValue().entrySet()) {
                    // a 1/2 power creature assigns no whole damage at all, so fall back to any
                    // entry rather than losing its only damage
                    if (halfTarget == null || e.getValue() > 0) {
                        halfTarget = e.getKey();
                    }
                    if (e.getValue() > 0) {
                        break;
                    }
                }
                // a fractional prevention shield (Save Life) covers this leftover half
                if (halfTarget != null && halfTarget.useHalfPreventShield()) {
                    // prevented
                } else if (halfTarget instanceof Card c) {
                    c.addHalfDamage();
                } else if (halfTarget instanceof Player p) {
                    p.addHalfDamage();
                }
            }

            // Just Desserts' π damage (Pi$ True): the whole 3 went through above, and the π - 3 left over follows it to
            // wherever it actually landed - redirected to a player that's .14 more ("use 3.14", rulings). Doubled or
            // tripled damage doubles or triples the π; added or partly prevented damage keeps one; prevented, none.
            if (cause != null && cause.hasParam("Pi")) {
                final int base = AbilityUtils.calculateAmount(cause.getHostCard(), cause.getParam("NumDmg"), cause);
                for (Map.Entry<GameEntity, Integer> e : et.getValue().entrySet()) {
                    final int dealt = e.getValue();
                    if (dealt <= 0) {
                        continue;
                    }
                    final int times = base > 0 && dealt == 2 * base ? 2 : base > 0 && dealt == 3 * base ? 3 : 1;
                    if (e.getKey() instanceof Card c && c.isCreature()) {
                        c.addPiDamage(times);
                    } else if (e.getKey() instanceof Player p) {
                        p.addHundredthsDamage(14 * times);
                    }
                }
            }

            // CR 702.15e
            if (sum > 0 && (sourceLKI.hasKeyword(Keyword.LIFELINK) || StaticAbilityLifelinkDamage.isLifelinkDamage(sourceLKI))) {
                sourceLKI.getController().gainLife(sum, sourceLKI, cause);
            }
            // Phyrexian Seedling's proliferatelink: like lifelink, part of the damage event, so it's before lethal
            // damage is checked - once for each damage dealt
            if (sum > 0 && sourceLKI.hasKeyword(Keyword.PROLIFERATELINK)) {
                final SpellAbility proliferate = AbilityFactory.getAbility("DB$ Proliferate", game.getCardState(sourceLKI));
                proliferate.setActivatingPlayer(sourceLKI.getController());
                for (int i = 0; i < sum; i++) {
                    AbilityUtils.resolve(proliferate);
                }
            }
        }

        // for Zangief do this before runWaitingTriggers DamageDone
        damageMap.triggerExcessDamage(isCombat, lethalDamage, game, cause, lkiCache);

        // lose life simultaneously
        Map<Player, Integer> lifeLostAllDamageMap = Maps.newHashMap();
        for (Player p : game.getPlayers()) {
            int lost = p.processDamage();
            if (lost > 0) {
                lifeLostAllDamageMap.put(p, lost);
            }
        }

        if (isCombat) {
            game.getTriggerHandler().runWaitingTriggers();
        }

        if (!lifeLostAllDamageMap.isEmpty()) { // Run triggers if any player actually lost life
            final Map<AbilityKey, Object> runParams = AbilityKey.mapFromPIMap(lifeLostAllDamageMap);
            game.getTriggerHandler().runTrigger(TriggerType.LifeLostAll, runParams, false);
        }

        if (cause != null) {
            // Remember objects as needed
            final Card sourceLKI = game.getChangeZoneLKIInfo(cause.getHostCard());
            if (cause.hasParam("RememberDamaged")) {
                for (GameEntity e : damageMap.row(sourceLKI).keySet()) {
                    cause.getHostCard().addRemembered(e);
                }
            }
            if (cause.hasParam("RememberAmount")) {
                cause.getHostCard().addRemembered(damageMap.totalAmount());
            }
        }

        preventMap.triggerPreventDamage(isCombat);
        preventMap.clear();

        damageMap.triggerDamageDoneOnce(isCombat, game);
        damageMap.clear();

        counterTable.replaceCounterEffect(game, cause);
        counterTable.clear();
    }

    public void completeDungeon(Player player, Card dungeon) {
        player.addCompletedDungeon(dungeon);
        ceaseToExist(dungeon, true);

        final Map<AbilityKey, Object> runParams = AbilityKey.mapFromCard(dungeon);
        runParams.put(AbilityKey.Player, player);
        game.getTriggerHandler().runTrigger(TriggerType.DungeonCompleted, runParams, false);
    }

    /**
     * Attach aura on indirect enter battlefield.
     *
     * @param source
     *            the source
     * @return true, if successful
     */
    private boolean attachAuraOnIndirectETB(final Card source, Map<AbilityKey, Object> params) {
        // When an Aura ETB without being cast you can choose a valid card to attach it to
        if (!source.hasKeyword(Keyword.ENCHANT)) {
            return false;
        }

        SpellAbility aura = source.getCurrentState().getAuraSpell();
        if (aura == null) {
            return false;
        }
        aura.setActivatingPlayer(source.getController());

        Set<ZoneType> zones = EnumSet.noneOf(ZoneType.class);
        boolean canTargetPlayer = false;
        for (KeywordInterface ki : source.getKeywords(Keyword.ENCHANT)) {
            String o = ki.getOriginal();
            String m[] = o.split(":");
            String v = m[1];
            if (v.contains("inZone")) { // currently the only other zone is Graveyard
                zones.add(ZoneType.Graveyard);
            } else {
                zones.add(ZoneType.Battlefield);
            }
            if (v.startsWith("Player") || v.startsWith("Opponent")) {
                canTargetPlayer = true;
            }
        }
        Player p = source.getController();
        if (canTargetPlayer) {
            final FCollection<Player> players = game.getPlayers().filter(PlayerPredicates.canBeAttached(source, null));

            final Player pa = p.getController().chooseSingleEntityForEffect(players, aura,
                    Localizer.getInstance().getMessage("lblSelectAPlayerAttachSourceTo", source.getTranslatedName()), null);
            if (pa != null) {
                source.attachToEntity(pa, null, true);
                return true;
            }
        } else {
            CardCollection list = new CardCollection();
            if (params != null) {
                if (zones.contains(ZoneType.Battlefield)) {
                    list.addAll((CardCollectionView) params.get(AbilityKey.LastStateBattlefield));
                    zones.remove(ZoneType.Battlefield);
                }
                if (zones.contains(ZoneType.Graveyard)) {
                    list.addAll((CardCollectionView) params.get(AbilityKey.LastStateGraveyard));
                    zones.remove(ZoneType.Graveyard);
                }
            }
            list.addAll(game.getCardsIn(zones));

            list = CardLists.filter(list, CardPredicates.canBeAttached(source, null));
            if (list.isEmpty()) {
                return false;
            }

            final Card o = p.getController().chooseSingleEntityForEffect(list, aura,
                    Localizer.getInstance().getMessage("lblSelectACardAttachSourceTo", source.getTranslatedName()), null);
            if (o != null) {
                source.attachToEntity(game.getCardState(o), null, true);
                return true;
            }
        }
        return false;
    }

    public CardCollectionView getLastState(final AbilityKey key, final SpellAbility cause, final Map<AbilityKey, Object> params, final boolean refreshIfEmpty) {
        CardCollectionView lastState = null;
        if (params != null) {
            lastState = (CardCollectionView) params.get(key);
        }
        if (lastState == null && cause != null) {
            // inside RE
            if (key == AbilityKey.LastStateBattlefield) {
                lastState = cause.getLastStateBattlefield();
            }
            if (key == AbilityKey.LastStateGraveyard) {
                lastState = cause.getLastStateGraveyard();
            }
        }
        if (lastState == null) {
            // this fallback should be rare unless called when creating a new CardZoneTable
            if (key == AbilityKey.LastStateBattlefield) {
                if (refreshIfEmpty) {
                    lastState = game.copyLastStateBattlefield();
                } else {
                    lastState = game.getLastStateBattlefield();
                }
            }
            if (key == AbilityKey.LastStateGraveyard) {
                if (refreshIfEmpty) {
                    lastState = game.copyLastStateGraveyard();
                } else {
                    lastState = game.getLastStateGraveyard();
                }
            }
        }
        return lastState;
    }
}
