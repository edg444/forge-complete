package forge.game.ability.effects;

import forge.game.ability.AbilityUtils;
import forge.game.ability.SpellAbilityEffect;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;

import java.util.Collections;
import java.util.List;

import org.apache.commons.lang3.StringUtils;

import com.google.common.collect.Sets;

public class LifeGainEffect extends SpellAbilityEffect {

    /* (non-Javadoc)
     * @see forge.game.ability.SpellAbilityEffect#getStackDescription(forge.game.spellability.SpellAbility)
     */
    @Override
    protected String getStackDescription(SpellAbility sa) {
        final StringBuilder sb = new StringBuilder();
        final String amountStr = sa.getParam("LifeAmount");
        final String spellDesc = sa.getParam("SpellDescription");

        sb.append(playersOrDescribed(sa, getDefinedPlayersOrTargeted(sa), "Defined"));
        {
            sb.append(getDefinedPlayersOrTargeted(sa).size() > 1 ? " gain " : " gains ");
            if (!StringUtils.isNumeric(amountStr) && spellDesc != null && spellDesc.contains("life equal to")) {
                sb.append(spellDesc.substring(spellDesc.indexOf("life equal to")));
            } else if (isAmountDeferred(sa, amountStr) && amountTextFromCard(sa, "gains? (\\S+ life (?:for each|equal to)[^.]*\\.)") != null) {
                sb.append(amountTextFromCard(sa, "gains? (\\S+ life (?:for each|equal to)[^.]*\\.)"));
            } else if (!amountStr.equals("AFLifeLost") || sa.hasSVar(amountStr)) {
                final int amount = AbilityUtils.calculateAmount(sa.getHostCard(), amountStr, sa);

                sb.append(amount).append(" life.");
            } else {
                sb.append("life equal to the life lost this way.");
            }
        }

        return sb.toString();
    }

    /* (non-Javadoc)
     * @see forge.game.ability.SpellAbilityEffect#resolve(forge.game.spellability.SpellAbility)
     */
    @Override
    public void resolve(SpellAbility sa) {
        final int lifeAmount = AbilityUtils.calculateAmount(sa.getHostCard(), sa.getParam("LifeAmount"), sa);
        final List<Player> tgts = getTargetPlayersWithDuplicates(true, "Defined", sa);

        // Double Dip-style delayed gain: the game this resolves in ends before the gain applies,
        // so it can't be a normal card trigger - queue it on the Match instead (see Match.java).
        if (sa.hasParam("NextGameFirstUpkeep")) {
            for (final Player p : Sets.newHashSet(tgts)) {
                p.getGame().getMatch().queueFirstUpkeepLifeGain(p.getRegisteredPlayer(), lifeAmount * Collections.frequency(tgts, p));
            }
            return;
        }

        // Halves$ True means LifeAmount counts half-life, so 3 is "gain 1 1/2 life" (Bosom Buddy)
        final boolean halves = sa.hasParam("Halves");

        for (final Player p : Sets.newHashSet(tgts)) {
            if (!p.isInGame()) {
                continue;
            }
            final int amount = lifeAmount * Collections.frequency(tgts, p);
            if (halves) {
                p.changeLifeByHalves(amount, sa.getHostCard(), sa);
            } else {
                // Segante, Doing Crimes: "If a player other than you gains life this way"
                if (p.gainLife(amount, sa.getHostCard(), sa) && sa.hasParam("RememberGainers")
                        && p.isValid(sa.getParam("RememberGainers"), sa.getActivatingPlayer(), sa.getHostCard(), sa)) {
                    sa.getHostCard().addRemembered(p);
                }
            }
        }
    }

}
