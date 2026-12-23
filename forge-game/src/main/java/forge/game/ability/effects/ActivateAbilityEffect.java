package forge.game.ability.effects;

import java.util.List;
import java.util.Map;

import org.apache.commons.lang3.StringUtils;

import com.google.common.collect.ImmutableMap;
import com.google.common.collect.Maps;

import forge.game.ability.SpellAbilityEffect;
import forge.game.card.Card;
import forge.game.card.CardLists;
import forge.game.cost.Cost;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;
import forge.util.Lang;
import forge.util.Localizer;

public class ActivateAbilityEffect extends SpellAbilityEffect {
    public static final String[] OPTIONAL_PARAMS = {
        "AbilityCost", "Defined", "ManaAbility", "Type", "ValidCards",
    };

    @Override
    protected String getStackDescription(SpellAbility sa) {
        if (sa.hasParam("AbilityCost")) {
            return sa.getDescription();
        }
        final StringBuilder sb = new StringBuilder();

        final List<Player> tgtPlayers = getTargetPlayers(sa);

        sb.append(StringUtils.join(tgtPlayers, ", "));
        sb.append(" activates ");
        sb.append(Lang.nounWithAmount(1, sa.hasParam("ManaAbility") ? "mana ability" : "ability"));
        sb.append(" of each ").append(sa.getParamOrDefault("Type", "Card"));
        sb.append(" they control.");

        return sb.toString();
    }

    /** The Kinnan Hirer: the permanents with an ability of exactly that cost, each with that ability. */
    public static Map<Card, SpellAbility> abilitiesWithCost(final SpellAbility sa) {
        final Card host = sa.getHostCard();
        final String cost = new Cost(sa.getParam("AbilityCost"), true).toSimpleString();
        final Map<Card, SpellAbility> result = Maps.newLinkedHashMap();
        for (final Card c : CardLists.getValidCards(host.getGame().getCardsIn(ZoneType.Battlefield), sa.getParam("ValidCards"),
                sa.getActivatingPlayer(), host, sa)) {
            for (final SpellAbility ab : c.getSpellAbilities()) {
                if (ab.isActivatedAbility() && ab.getPayCosts() != null && ab.getPayCosts().toSimpleString().equals(cost)) {
                    result.put(c, ab);
                    break;
                }
            }
        }
        return result;
    }

    @Override
    public void resolve(SpellAbility sa) {
        if (sa.hasParam("AbilityCost")) {
            // the card asks for the abilities, not for their costs: they're activated without paying
            final Player you = sa.getActivatingPlayer();
            for (final SpellAbility ab : abilitiesWithCost(sa).values()) {
                ab.setActivatingPlayer(you);
                you.getController().playChosenSpellAbility(ab.copyWithNoManaCost(you));
            }
            return;
        }
        final boolean isManaAb = sa.hasParam("ManaAbility");
        // TODO: improve ai and fix corner cases

        for (final Player p : getTargetPlayers(sa)) {
            if (!p.isInGame()) {
                continue;
            }

            List<Card> list = CardLists.getType(p.getCardsIn(ZoneType.Battlefield), sa.getParamOrDefault("Type", "Card"));
            for (Card c : list) {
                List<SpellAbility> possibleAb = c.getAllPossibleAbilities(p, true);
                if (isManaAb) {
                    possibleAb.retainAll(c.getManaAbilities());
                }
                if (possibleAb.isEmpty()) {
                    continue;
                }
                SpellAbility manaAb = p.getController().chooseSingleSpellForEffect(
                        possibleAb, sa, Localizer.getInstance().getMessage("lblChooseManaAbility"), ImmutableMap.of());
                p.getController().playChosenSpellAbility(manaAb);
            }
        }
    }

}
