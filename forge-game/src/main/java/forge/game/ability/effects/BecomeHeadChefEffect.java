package forge.game.ability.effects;

import forge.game.ability.SpellAbilityEffect;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.util.Lang;

/** Ms. Bumbleflower, No Longer Kind: "It's like the monarch but you create a Food token rather than draw a card." */
public class BecomeHeadChefEffect extends SpellAbilityEffect {

    @Override
    protected String getStackDescription(final SpellAbility sa) {
        return Lang.joinHomogenous(getTargetPlayers(sa)) + " becomes the head chef.";
    }

    @Override
    public void resolve(final SpellAbility sa) {
        for (final Player p : getTargetPlayers(sa)) {
            if (p.isInGame()) {
                p.getGame().getAction().becomeHeadChef(p, sa.getOriginalHost().getSetCode());
            }
        }
    }
}
