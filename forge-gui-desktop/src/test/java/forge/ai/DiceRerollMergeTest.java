package forge.ai;

import forge.game.Game;
import forge.game.PlanarDice;
import forge.game.ability.effects.RollDiceEffect;
import forge.game.player.Player;
import org.testng.AssertJUnit;
import org.testng.annotations.Test;

import java.util.List;

/** Upstream's dice modification statics working together with this fork's own dice cards. */
public class DiceRerollMergeTest extends AITest {

    @Test
    public void clamIAmNeverSettlesForAThree() {
        Game game = initAndCreateGame();
        Player ai = game.getPlayers().get(1);
        addCard("Clam-I-Am", ai);
        for (int i = 0; i < 100; i++) {
            AssertJUnit.assertTrue(RollDiceEffect.rollDiceForPlayer(null, ai, 1, 6) != 3);
        }
    }

    @Test
    public void clamsRerollCountsTheSchemeAfterwards() {
        Game game = initAndCreateGame();
        Player ai = game.getPlayers().get(1);
        addCard("Clam-I-Am", ai);
        addCard("Squirrel-Powered Scheme", ai);
        for (int i = 0; i < 100; i++) {
            int result = RollDiceEffect.rollDiceForPlayer(null, ai, 1, 6);
            AssertJUnit.assertTrue("" + result, result >= 3 && result <= 8 && result != 5);
        }
    }

    @Test
    public void centaurKeepsItsBiggestSet() {
        Game game = initAndCreateGame();
        Player ai = game.getPlayers().get(1);
        List<RollDiceEffect.DieRollResult> stored = RollDiceEffect.getResultsList(List.of(2, 5, 2, 6, 1), 6, ai);
        List<RollDiceEffect.DieRollResult> again = ai.getController().chooseDiceToReroll(stored, 0, 5);
        AssertJUnit.assertEquals(List.of(5, 6, 1), RollDiceEffect.getFinalResults(again));
    }

    @Test
    public void planarDieIgnoresOneWithTheElixir() {
        Game game = initAndCreateGame();
        Player ai = game.getPlayers().get(1);
        addCard("Ichor Elixir", ai);
        addCard("Monitor Monitor", ai);
        int before = ai.getNumRollsThisTurn();
        AssertJUnit.assertEquals(PlanarDice.Blank, PlanarDice.roll(ai, PlanarDice.Blank));
        AssertJUnit.assertEquals(before + 2, ai.getNumRollsThisTurn());
    }
}
