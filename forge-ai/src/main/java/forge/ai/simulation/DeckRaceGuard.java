package forge.ai.simulation;

import java.util.List;

import forge.ai.ComputerUtil;
import forge.game.ability.AbilityUtils;
import forge.game.ability.ApiType;
import forge.game.phase.PhaseHandler;
import forge.game.phase.PhaseType;
import forge.game.player.GameLossReason;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;

/**
 * The race to an empty library. A 60-card deck drew every extra card it could and lost to decking against a 40-card
 * deck that had two cards left: drawing is good until the opponent is about to run out, and from then on every extra
 * card the AI draws is a turn it gives back. An optional draw is refused when it turns a race the AI wins into one it
 * loses, unless the AI is in danger on the board (finding an answer comes first then).
 */
public final class DeckRaceGuard {
    private DeckRaceGuard() {
    }

    /** The opponent's library must be this close to empty before the race is worth playing for. */
    static final int HORIZON = 10;

    /** Whether drawing {@code numCards} more makes the AI deck out before its opponents do, when it otherwise wouldn't. */
    public static boolean losesRace(final Player ai, final int numCards) {
        if (ai == null || numCards <= 0 || ai.cantLoseCheck(GameLossReason.Milled) || ai.isCardInPlay("Laboratory Maniac")) {
            return false;
        }
        // every opponent has to run out: one that can't be decked means there is no race
        int oppLibrary = -1;
        for (final Player opp : ai.getOpponents()) {
            if (!opp.canDraw() || opp.cantLoseCheck(GameLossReason.Milled) || opp.isCardInPlay("Laboratory Maniac")) {
                return false;
            }
            oppLibrary = Math.max(oppLibrary, opp.getCardsIn(ZoneType.Library).size());
        }
        if (oppLibrary < 0 || oppLibrary > HORIZON) {
            return false;
        }
        final int library = ai.getCardsIn(ZoneType.Library).size();
        if (!winsRace(ai, library, oppLibrary) || winsRace(ai, library - numCards, oppLibrary)) {
            return false;
        }
        return !ComputerUtil.aiLifeInDanger(ai, false, 0);
    }

    /** The cards a play makes the AI itself draw (its own Draw parts, defined as the AI or aimed at it). */
    public static int ownDraws(final Player ai, final SpellAbility sa) {
        int n = 0;
        for (SpellAbility a = sa; a != null; a = a.getSubAbility()) {
            if (a.getApi() != ApiType.Draw || a.hasParam("FromLibraryOf")) {
                continue;
            }
            final boolean self;
            if (a.usesTargeting()) {
                self = a.getTargets() != null && a.getTargets().contains(ai);
            } else {
                final List<Player> drawers = AbilityUtils.getDefinedPlayers(a.getHostCard(), a.getParamOrDefault("Defined", "You"), a);
                self = drawers.contains(ai);
            }
            if (self) {
                n += a.hasParam("NumCards") ? AbilityUtils.calculateAmount(a.getHostCard(), a.getParam("NumCards"), a) : 1;
            }
        }
        return n;
    }

    /**
     * A player loses at the draw after its library's last card. With the AI's next draw step first, the AI's k-th draw
     * comes before each opponent's k-th, so it outlasts them only with more cards; otherwise as many is enough.
     */
    static boolean winsRace(final Player ai, final int library, final int oppLibrary) {
        if (library < 0) {
            return false;
        }
        final PhaseHandler ph = ai.getGame().getPhaseHandler();
        final boolean beforeDraw = ph.getPhase() == null || ph.getPhase().isBefore(PhaseType.DRAW);
        final boolean aiDrawsNext = ph.isPlayerTurn(ai) == beforeDraw;
        return aiDrawsNext ? library > oppLibrary : library >= oppLibrary;
    }
}
