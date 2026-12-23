package forge.ai.ability;

import java.util.Map;

import forge.ai.ComputerUtilCard;
import forge.game.card.Card;
import forge.game.card.CardCollection;
import forge.game.card.CardLists;
import forge.game.card.CardPredicates;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;

/** The Charitable Kids: a card, 2 life and two counters for a free spell, so only a small one is given away. */
public class GiftCardAi extends AlwaysPlayAi {
    private static final int MAX_GIFT = 2;

    @Override
    protected Card chooseSingleCard(final Player ai, final SpellAbility sa, final Iterable<Card> options, final boolean isOptional,
            final Player targetedPlayer, final Map<String, Object> params) {
        final CardCollection small = CardLists.filter(options, c -> c.getCMC() <= MAX_GIFT);
        final CardCollection creatures = CardLists.filter(small, CardPredicates.CREATURES);
        if (!creatures.isEmpty()) {
            return ComputerUtilCard.getWorstCreatureAI(creatures);
        }
        return small.isEmpty() ? null : ComputerUtilCard.getCheapestPermanentAI(small, null, false);
    }

    @Override
    protected Player chooseSinglePlayer(final Player ai, final SpellAbility sa, final Iterable<Player> options, final Map<String, Object> params) {
        Player best = null;
        for (final Player p : options) {
            if (best == null || p.getCreaturesInPlay().size() < best.getCreaturesInPlay().size()) {
                best = p;
            }
        }
        return best;
    }
}
