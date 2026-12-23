package forge.game.ability.effects;

import java.util.Map;

import com.google.common.collect.Maps;
import forge.game.GameAction;
import forge.game.GameLogEntryType;
import forge.game.ability.AbilityKey;
import forge.game.event.GameEventAddLog;
import forge.game.ability.AbilityUtils;
import forge.game.ability.SpellAbilityEffect;
import forge.game.card.Card;
import forge.game.card.CardCollection;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.trigger.TriggerType;
import forge.game.zone.PlayerZone;
import forge.game.zone.ZoneType;
import forge.util.Localizer;

public class ClashEffect extends SpellAbilityEffect {

    /* (non-Javadoc)
     * @see forge.card.abilityfactory.SpellEffect#getStackDescription(java.util.Map, forge.card.spellability.SpellAbility)
     */
    @Override
    protected String getStackDescription(final SpellAbility sa) {
        return sa.getHostCard().getDisplayName() + " - Clash with an opponent.";
    }

    /* (non-Javadoc)
     * @see forge.card.abilityfactory.SpellEffect#resolve(java.util.Map, forge.card.spellability.SpellAbility)
     */
    @Override
    public void resolve(final SpellAbility sa) {
        final Card source = sa.getHostCard();
        final Player player = clasher(sa);
        Player opponent = null;
        if (sa.hasParam("FirstToSay")) {
            // High Noon At Thunder Junction: the clasher's opponents may say it, the first to do so (in turn order
            // after the clasher) clashes
            for (final Player p : source.getGame().getPlayersInTurnOrder(player)) {
                if (p.isOpponentOf(player) && p.getController().confirmAction(sa, null,
                        "Say \"" + sa.getParam("FirstToSay") + "\" and clash with " + player + "?", null)) {
                    source.getGame().getGameLog().add(GameLogEntryType.INFORMATION, p + " says \"" + sa.getParam("FirstToSay") + "\"");
                    opponent = p;
                    break;
                }
            }
            if (opponent == null) {
                return;
            }
        } else {
            opponent = sa.hasParam("Defined") ?
                AbilityUtils.getDefinedPlayers(source, sa.getParam("Defined"), sa).getFirst() :
                sa.getActivatingPlayer().getController().chooseSingleEntityForEffect(player.getOpponents(), sa,
                        Localizer.getInstance().getMessage("lblChooseOpponent"), null);
        }
        final Map<Player, Card> revealed = Maps.newHashMap();
        final Player winner = clashWithOpponent(sa, opponent, revealed);
        if (winner != null && sa.hasParam("RememberWinner")) {
            source.addRemembered(winner);
        }

        // Clash Me Outside: whoever won, with the card they won with as it left the clash
        if (winner != null && sa.hasAdditionalAbility("WinnerSubAbility")) {
            sa.getRootAbility().setTriggeringObject(AbilityKey.ClashWinner, winner);
            sa.getRootAbility().setTriggeringObject(AbilityKey.ClashWinnerCard, revealed.get(winner));
            AbilityUtils.resolve(sa.getAdditionalAbility("WinnerSubAbility"));
        }

        if (player.equals(winner)) {
            SpellAbility sub = sa.getAdditionalAbility("WinSubAbility");
            if (sub != null) {
                AbilityUtils.resolve(sub);
            }
        } else {
            SpellAbility sub = sa.getAdditionalAbility("OtherwiseSubAbility");
            if (sub != null) {
                AbilityUtils.resolve(sub);
            }
        }

        final Map<AbilityKey, Object> runParams = AbilityKey.mapFromPlayer(player);
        runParams.put(AbilityKey.Won, player.equals(winner) ? "True" : "False");
        source.getGame().getTriggerHandler().runTrigger(TriggerType.Clashed, runParams, false);
        final Map<AbilityKey, Object> runParams2 = AbilityKey.mapFromPlayer(opponent);
        runParams2.put(AbilityKey.Won, opponent.equals(winner) ? "True" : "False");
        source.getGame().getTriggerHandler().runTrigger(TriggerType.Clashed, runParams2, false);
    }

    /**
     * <p>
     * clashWithOpponent.
     * </p>
     *
     * @return a boolean.
     */
    /** Who clashes: the source's controller, or Clasher$ (a player the card doesn't belong to). */
    private static Player clasher(final SpellAbility sa) {
        if (sa.hasParam("Clasher")) {
            final Player p = AbilityUtils.getDefinedPlayers(sa.getHostCard(), sa.getParam("Clasher"), sa).getFirst();
            if (p != null) {
                return p;
            }
        }
        return sa.getHostCard().getController();
    }

    private static Player clashWithOpponent(final SpellAbility sa, Player opponent, final Map<Player, Card> revealed) {
        /*
         * Each clashing player reveals the top card of his or her library, then
         * puts that card on the top or bottom. A player wins if his or her card
         * had a higher mana cost.
         *
         * Clash you win or win you don't. There is no tie.
         */
        final Card source = sa.getHostCard();
        final Player player = clasher(sa);
        final ZoneType lib = ZoneType.Library;

        if (sa.hasParam("RememberClasher")) {
            source.addRemembered(opponent);
        }

        final PlayerZone pLib = player.getZone(lib);
        final PlayerZone oLib = opponent.getZone(lib);

        if (pLib.isEmpty() && oLib.isEmpty()) {
            return null;
        }

        final StringBuilder reveal = new StringBuilder();
        Card pCard = null;
        Card oCard = null;
        final CardCollection toReveal = new CardCollection();
        int pCMC = -1;
        int oCMC = -1;

        if (!pLib.isEmpty()) {
            pCard = pLib.get(0);
            pCMC = pCard.getCMC();
            revealed.put(player, pCard);
            toReveal.add(pCard);

            reveal.append(player).append(" " + Localizer.getInstance().getMessage("lblReveals") + ": ").append(pCard.getDisplayName()).append(". " + Localizer.getInstance().getMessage("lblCMC") + "= ").append(pCMC);
            reveal.append("\n");
        }
        if (!oLib.isEmpty()) {
            oCard = oLib.get(0);
            oCMC = oCard.getCMC();
            revealed.put(opponent, oCard);
            toReveal.add(oCard);

            reveal.append(opponent).append(" " + Localizer.getInstance().getMessage("lblReveals") + ": ").append(oCard.getDisplayName()).append(". " + Localizer.getInstance().getMessage("lblCMC") + "= ").append(oCMC);
            reveal.append("\n");
        }

        Player winner = null;

        // no winner, still show the revealed cards rather than do nothing
        if (pCMC == oCMC) {
            reveal.append(Localizer.getInstance().getMessage("lblNoWinner"));
        } else {
            winner = pCMC > oCMC ? player : opponent;
            reveal.append(winner + " " + Localizer.getInstance().getMessage("lblWinsClash") + ".");
        }

        player.getGame().getAction().revealTo(toReveal, player.getGame().getPlayers(), reveal.toString(), false);

        clashMoveToTopOrBottom(player, pCard, sa);
        clashMoveToTopOrBottom(opponent, oCard, sa);

        return winner;
    }

    private static void clashMoveToTopOrBottom(final Player p, final Card c, final SpellAbility sa) {
        if (c == null) {
            return;
        }
        final GameAction action = p.getGame().getAction();
        final boolean putOnTop = p.getController().willPutCardOnTop(c);
        final String location = putOnTop ? "top" : "bottom";
        final String clashOutcome = p.getName() + " clashed and put " + c.getDisplayName() + " to the " + location + " of library.";

        if (putOnTop) {
            action.moveToLibrary(c, sa);
        } else {
            action.moveToBottomOfLibrary(c, sa);
        }
        p.getGame().fireEvent(new GameEventAddLog(GameLogEntryType.STACK_RESOLVE, clashOutcome));
    }
}
