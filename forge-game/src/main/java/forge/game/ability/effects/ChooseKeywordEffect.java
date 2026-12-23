package forge.game.ability.effects;

import java.util.ArrayList;
import java.util.Map;
import java.util.TreeMap;

import forge.game.GameLogEntryType;
import forge.game.ability.SpellAbilityEffect;
import forge.game.card.Card;
import forge.game.card.CardLists;
import forge.game.keyword.Keyword;
import forge.game.keyword.KeywordInterface;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;
import forge.util.Localizer;

/**
 * Heroes of Bloomburrow: "choose a keyword on an animal creature on the battlefield." The keyword, with whatever it's
 * printed or granted with (Ward 2), becomes the host's chosen type, which its static ability adds as a keyword.
 */
public class ChooseKeywordEffect extends SpellAbilityEffect {
    public static final String[][] REQUIRED_PARAMS = {{"ValidCards"}};

    @Override
    protected String getStackDescription(final SpellAbility sa) {
        return sa.getActivatingPlayer() + " chooses a keyword.";
    }

    @Override
    public void resolve(final SpellAbility sa) {
        final Player you = sa.getActivatingPlayer();
        final Card host = sa.getHostCard();
        final Map<String, String> byTitle = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for (final Card c : CardLists.getValidCards(host.getGame().getCardsIn(ZoneType.Battlefield), sa.getParam("ValidCards"),
                you, host, sa)) {
            for (final KeywordInterface inst : c.getKeywords()) {
                if (inst.getKeyword() != Keyword.UNDEFINED && inst.getTitle() != null && !inst.getTitle().isEmpty()) {
                    byTitle.putIfAbsent(inst.getTitle(), inst.getOriginal());
                }
            }
        }
        if (byTitle.isEmpty() || !host.isInPlay()) {
            return;
        }
        final String title = you.getController().chooseKeywordForPump(new ArrayList<>(byTitle.keySet()), sa,
                Localizer.getInstance().getMessage("lblChooseKeyword"), host);
        final String chosen = title == null ? null : byTitle.get(title);
        if (chosen == null) {
            return;
        }
        host.setChosenType(chosen);
        host.getGame().getGameLog().add(GameLogEntryType.INFORMATION, you + " chose " + title + " for " + host + ".");
    }
}
