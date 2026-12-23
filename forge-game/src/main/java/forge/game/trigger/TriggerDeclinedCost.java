package forge.game.trigger;

import java.util.Map;

import forge.game.Game;
import forge.game.GameActionUtil;
import forge.game.ability.AbilityKey;
import forge.game.card.Card;
import forge.game.cost.Cost;
import forge.game.keyword.KeywordInterface;
import forge.game.player.Player;
import forge.game.spellability.OptionalCostValue;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;
import forge.util.Localizer;

/**
 * The Rhystic Friends: a player was offered an optional mana cost and didn't pay it, whether they chose not to or
 * couldn't. Cost$ is the mana, e.g. 1. Covers "unless they pay" and "you may pay" costs, and the optional additional
 * costs of a spell (kicker, offspring...), counted once it has been cast without them.
 */
public class TriggerDeclinedCost extends Trigger {

    public TriggerDeclinedCost(final Map<String, String> params, final Card host, final boolean intrinsic) {
        super(params, host, intrinsic);
    }

    public static void run(final Player player, final Cost cost) {
        if (player == null || cost == null || !cost.hasManaCost() || !cost.isOnlyManaCost()) {
            return;
        }
        final Map<AbilityKey, Object> runParams = AbilityKey.mapFromPlayer(player);
        runParams.put(AbilityKey.Cost, cost.getTotalMana().getShortString());
        player.getGame().getTriggerHandler().runTrigger(TriggerType.DeclinedCost, runParams, false);
    }

    /** The optional additional costs a spell was just cast without. */
    public static void runForCast(final SpellAbility spell) {
        final Player player = spell.getActivatingPlayer();
        final Game game = player.getGame();
        if (!game.getCardsIn(ZoneType.Battlefield).anyMatch(c -> c.getTriggers().anyMatch(t -> t.getMode() == TriggerType.DeclinedCost))) {
            return;
        }
        for (final OptionalCostValue option : GameActionUtil.getOptionalCostValues(spell)) {
            if (!spell.isOptionalCostPaid(option.getType())) {
                run(player, option.getCost());
            }
        }
        for (final KeywordInterface ki : spell.getHostCard().getKeywords()) {
            final String kw = ki.getOriginal();
            if ((kw.startsWith("Multikicker:") || kw.startsWith("Offspring:") || kw.startsWith("Replicate:") || kw.startsWith("Squad:"))
                    && spell.getOptionalKeywordAmount(ki) == 0) {
                run(player, new Cost(kw.split(":")[1], false));
            }
        }
    }

    @Override
    public boolean performTest(final Map<AbilityKey, Object> runParams) {
        return matchesValidParam("ValidPlayer", runParams.get(AbilityKey.Player))
                && (!hasParam("Cost") || getParam("Cost").equals(runParams.get(AbilityKey.Cost)));
    }

    @Override
    public void setTriggeringObjects(final Map<AbilityKey, Object> objects, final Map<AbilityKey, Object> runParams) {
        AbilityKey.copyKeys(runParams, objects, AbilityKey.Player);
    }

    @Override
    public String getImportantStackObjects(final SpellAbility sa) {
        return Localizer.getInstance().getMessage("lblPlayer") + ": " + sa.getTriggeringObject(AbilityKey.Player);
    }
}
