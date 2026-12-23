package forge.game.ability.effects;

import forge.game.ability.AbilityKey;
import forge.game.ability.SpellAbilityEffect;
import forge.game.card.Card;
import forge.game.card.CardCollection;
import forge.game.card.CardLists;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.trigger.TriggerType;
import forge.game.zone.ZoneType;

/**
 * The Charitable Kids: "you may gift a nonland card you own from outside the game to an opponent." The card changes owners
 * and joins that player's cards outside the game; the host remembers both. Like other ownership changes without an ante,
 * it lasts for the game, and nobody's saved deck changes.
 */
public class GiftCardEffect extends SpellAbilityEffect {
    public static final String[][] REQUIRED_PARAMS = {{"ValidCards"}};

    @Override
    protected String getStackDescription(final SpellAbility sa) {
        return sa.getActivatingPlayer() + " may gift a card they own from outside the game to an opponent.";
    }

    @Override
    public void resolve(final SpellAbility sa) {
        final Player you = sa.getActivatingPlayer();
        final Card host = sa.getHostCard();
        final CardCollection cards = CardLists.getValidCards(you.getCardsIn(ZoneType.Sideboard), sa.getParam("ValidCards"), you, host, sa);
        if (cards.isEmpty() || you.getOpponents().isEmpty()) {
            return;
        }
        final Card gift = you.getController().chooseSingleEntityForEffect(cards, sa, "Choose a card to gift to an opponent", true, null);
        if (gift == null) {
            return;
        }
        final Player opponent = you.getController().chooseSingleEntityForEffect(you.getOpponents(), sa,
                "Choose an opponent to gift " + gift.getTranslatedName() + " to", null);
        opponent.changeOwnership(gift);
        final Card given = you.getGame().getAction().moveTo(opponent.getZone(ZoneType.Sideboard), gift, sa, AbilityKey.newMap());
        given.setController(opponent, 0);
        host.addRemembered(given);
        host.addRemembered(opponent);
        you.getGame().getTriggerHandler().runTrigger(TriggerType.GiveGift, AbilityKey.mapFromPlayer(you), false);
    }
}
