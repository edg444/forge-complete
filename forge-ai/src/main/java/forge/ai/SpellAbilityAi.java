package forge.ai;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

import com.google.common.collect.Iterables;
import com.google.common.collect.Lists;

import forge.card.ICardFace;
import forge.card.mana.ManaCost;
import forge.game.Game;
import forge.game.GameEntity;
import forge.game.ability.ApiType;
import forge.game.ability.SpellAbilityEffect;
import forge.game.card.Card;
import forge.game.card.CardCollection;
import forge.game.card.CardCopyService;
import forge.game.card.CardState;
import forge.game.card.CounterType;
import forge.game.cost.Cost;
import forge.game.mana.ManaCostBeingPaid;
import forge.game.phase.PhaseHandler;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.player.PlayerActionConfirmMode;
import forge.game.player.PlayerController.BinaryChoiceType;
import forge.game.spellability.AbilitySub;
import forge.game.spellability.OptionalCost;
import forge.game.spellability.OptionalCostValue;
import forge.game.spellability.SpellAbility;
import forge.game.spellability.SpellAbilityCondition;
import forge.game.zone.ZoneType;
import forge.util.MyRandom;
import forge.util.collect.FCollectionView;

/**
 * Base class for API-specific AI logic
 * <p>
 * The three main methods are canPlayAI(), chkAIDrawback and doTriggerAINoCost.
 */
public abstract class SpellAbilityAi extends SpellAbilityEffect {
    public static final String[] OPTIONAL_PARAMS = {
        "AIActivator", "AILogic", "UnlessAI",
    };

    public Predicate<Card> CREATURE_OR_TAP_ABILITY = c -> {
        if (c.isCreature()) {
            return true;
        }

        for (final SpellAbility sa : c.getSpellAbilities()) {
            if (sa.isAbility() && sa.getPayCosts().hasTapCost()) {
                return true;
            }
        }
        return false;
    };

    public final AiAbilityDecision canPlayWithSubs(final Player aiPlayer, final SpellAbility sa) {
        // Chance.N is checked here rather than in checkAiLogic because most API classes override
        // canPlay outright and never reach it - Question Elemental? was grabbed back every single
        // time despite asking for 35%.
        if (!rollChanceLogic(aiPlayer, sa)) {
            return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
        }
        // Never, likewise: checkAiLogic is skipped by the same overrides (Skull Saucer's "my head came up" Sacrifice)
        if ("Never".equals(sa.getParam("AILogic"))) {
            return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
        }
        // An honor-system ability any player may call, that only some would ever have cause to: Hazmat Suit
        // (Used) is touched by whoever handles the enchanted creature, not by the player across the table.
        if (sa.hasParam("AIActivator") && sa.getHostCard() != null && !aiPlayer.isValid(sa.getParam("AIActivator"),
                sa.getHostCard().getController(), sa.getHostCard(), sa)) {
            return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
        }
        // a pact is only cast with next upkeep's payment in hand
        if (!forge.ai.ability.PactAi.canPayLater(aiPlayer, sa)) {
            return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
        }
        final AiAbilityDecision whole = wholeCardLogic(aiPlayer, sa, false);
        if (whole != null) {
            return whole;
        }
        AiAbilityDecision decision = canPlay(aiPlayer, sa);
        if (!decision.willingToPlay() && !"PlayForSub".equals(sa.getParam("AILogic"))) {
            return decision;
        }
        final AbilitySub subAb = sa.getSubAbility();
        if (subAb == null) {
            return decision;
        }

        return chkDrawbackWithSubs(aiPlayer, subAb);
    }

    /**
     * Handles the AI decision to play a "main" SpellAbility
     */
    protected AiAbilityDecision canPlay(final Player ai, final SpellAbility sa) {
        // TODO this is redundant when reached from canPlayAndPayForFace
        if (sa.getRestrictions() != null && !sa.getRestrictions().canPlay(sa.getHostCard(), sa)) {
            return new AiAbilityDecision(0, AiPlayDecision.CantPlaySa);
        }

        return canPlayWithoutRestrict(ai, sa);
    }

    /**
     * As canPlayWithSubs, for a spell cast from somewhere its own restrictions don't allow (Mizzix's Mastery casting a
     * copy from a graveyard).
     */
    public final AiAbilityDecision canPlayFromElsewhere(final Player ai, final SpellAbility sa) {
        AiAbilityDecision decision = canPlayWithSubs(ai, sa);
        if (decision.decision() != AiPlayDecision.CantPlaySa) {
            return decision;
        }
        decision = canPlayWithoutRestrict(ai, sa);
        if (!decision.willingToPlay() || sa.getSubAbility() == null) {
            return decision;
        }
        return chkDrawbackWithSubs(ai, sa.getSubAbility());
    }

    private AiAbilityDecision canPlayWithoutRestrict(final Player ai, final SpellAbility sa) {
        final Card source = sa.getHostCard();

        if (sa.hasParam("AILogic")) {
            final String logic = sa.getParam("AILogic");
            final boolean alwaysOnDiscard = "AlwaysOnDiscard".equals(logic) && ai.getGame().getPhaseHandler().is(PhaseType.END_OF_TURN, ai)
                    && !ai.isUnlimitedHandSize() && ai.getCardsIn(ZoneType.Hand).size() > ai.getMaxHandSize();
            if (!checkAiLogic(ai, sa, logic)) {
                return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
            }
            if (!alwaysOnDiscard && !checkPhaseRestrictions(ai, sa, ai.getGame().getPhaseHandler(), logic)) {
                return new AiAbilityDecision(0, AiPlayDecision.MissingPhaseRestrictions);
            }
        } else if (!checkPhaseRestrictions(ai, sa, ai.getGame().getPhaseHandler())) {
            return new AiAbilityDecision(0, AiPlayDecision.MissingPhaseRestrictions);
        } else if (ComputerUtil.preventRunAwayActivations(sa)) {
            return new AiAbilityDecision(0, AiPlayDecision.StopRunawayActivations);
        }

        AiAbilityDecision decision = checkApiLogic(ai, sa);
        if (!decision.willingToPlay()) {
            return decision;
        }

        // needs to be after API logic because needs to check possible X Cost
        final Cost cost = sa.getPayCosts();
        if (!sa.isTrigger() && cost != null && !willPayCosts(ai, sa, cost, source)) {
            return new AiAbilityDecision(0, AiPlayDecision.CostNotAcceptable);
        }

        // for cards like Figure of Destiny
        // (it's unlikely many valid effect would work like this -
        // and while in theory AI could turn some conditions true in response that's far too advanced as default)
        if (!checkConditions(ai, sa)) {
            SpellAbility sub = sa.getSubAbility();
            if (sub == null || !checkConditions(ai, sub)) {
                return new AiAbilityDecision(0, AiPlayDecision.ConditionsNotMet);
            }
        }
        return decision;
    }

    protected boolean checkConditions(final Player ai, final SpellAbility sa) {
        SpellAbilityCondition con = sa.getConditions();

        // if manaspent, check if AI can pay the colored mana as cost
        if (!con.getManaSpent().isEmpty()) {
            // need to use ManaCostBeingPaid check, can't use Cost#canPay
            ManaCostBeingPaid paid = new ManaCostBeingPaid(new ManaCost(con.getManaSpent()));
            if (ComputerUtilMana.canPayManaCost(paid, sa, ai, sa.isTrigger())) {
                // copy it to disable some checks that the AI need to check extra
                con = (SpellAbilityCondition) con.copy();
                con.setManaSpent("");
            }
        }

        return con.areMet(sa);
    }

    /**
     * Checks if the AI will play a SpellAbility based on its phase restrictions
     */
    protected boolean checkPhaseRestrictions(final Player ai, final SpellAbility sa, final PhaseHandler ph) {
        return true;
    }

    protected boolean checkPhaseRestrictions(final Player ai, final SpellAbility sa, final PhaseHandler ph,
            final String logic) {
         if (logic.equals("AtOppEOT")) {
            return ph.isPlayerNextTurn(ai) && ph.is(PhaseType.END_OF_TURN);
         }
        return checkPhaseRestrictions(ai, sa, ph);
    }

    /**
     * Checks if the AI will play a SpellAbility with the specified AiLogic
     */
    protected boolean checkAiLogic(final Player ai, final SpellAbility sa, final String aiLogic) {
        if ("Never".equals(aiLogic)) {
            return false;
        }
        if ("Once".equals(aiLogic)) {
            return !sa.getHostCard().getAbilityActivatedThisTurn().getActivators(sa).contains(ai);
        }
        // Chance. is deliberately not handled here - see rollChanceLogic, called from
        // canPlayWithSubs so it applies even to APIs that override canPlay
        return true;
    }

    /**
     * Honor-system abilities (see CostFlavorAction) have an outcome the AI can't really "know", so
     * Chance.N lets it attempt them N% of the time instead of never or always, keeping a few flavor
     * cards from being AI-dead. The percentage is a per-card flavor tuning knob, not a balance value.
     *
     * @return false only when the ability declares a Chance.N that this roll failed.
     */
    protected static boolean rollChanceLogic(final Player ai, final SpellAbility sa) {
        final String aiLogic = sa.getParam("AILogic");
        if (aiLogic != null && aiLogic.startsWith("GameChance.")) {
            // for GenericChoice it's the answer to the question, read when the choice is made
            return sa.getApi() == ApiType.GenericChoice || rollGameChanceLogic(ai, sa, aiLogic);
        }
        if (aiLogic == null || !aiLogic.startsWith("Chance.")) {
            return true;
        }
        // one attempt per turn - the roll below is stable within a turn, so without this the AI
        // re-takes Question Elemental? at every priority for the rest of the turn once it decides to
        if (sa.getHostCard() != null
                && sa.getHostCard().getAbilityActivatedThisTurn().getActivators(sa).contains(ai)) {
            return false;
        }
        // GenericChoice reads Chance.N as "how often to pick something other than the default"
        // when the choice is made, so gating the ability itself here would apply it twice
        if (sa.getApi() == ApiType.GenericChoice) {
            return true;
        }
        final int pct = Integer.parseInt(aiLogic.substring("Chance.".length()));
        final Card host = sa.getHostCard();
        if (host == null || host.getGame() == null) {
            return MyRandom.percentTrue(pct);
        }
        // The AI asks this at every single priority, so a fresh roll each time would fire almost
        // immediately no matter how low the percentage - Question Elemental? at 35% was still being
        // taken within a turn. Seeding by card and turn makes it one decision per turn instead.
        // The seed must be avalanche-mixed: java.util.Random is an LCG whose first nextInt barely
        // changes between nearby seeds, which made consecutive turns roll almost identically.
        long z = host.getId() * 2654435761L
                + host.getGame().getPhaseHandler().getTurn() * 40503L
                + sa.getDescription().hashCode()
                + 0x9E3779B97F4A7C15L;
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        z = z ^ (z >>> 31);
        return Math.floorMod(z, 100L) < pct;
    }

    /**
     * GameChance.N.Key - an honor-system fact about the AI's real-world situation (e.g. "owns a
     * Transformers toy") that holds for a whole game: rolled once per AI player per game, and shared
     * by every ability naming the same Key. Unlike Chance.N there's no per-turn cap - once the fact
     * is true, the API's own logic decides when the ability is worth using.
     */
    protected static boolean rollGameChanceLogic(final Player ai, final SpellAbility sa, final String aiLogic) {
        final String[] parts = aiLogic.split("\\.", 3);
        final int pct = Integer.parseInt(parts[1]);
        final String key = parts.length > 2 ? parts[2] : sa.getDescription();
        final Card host = sa.getHostCard();
        if (host == null || host.getGame() == null || host.getGame().getMatch() == null) {
            return MyRandom.percentTrue(pct);
        }
        return Math.floorMod(gameSeed(ai, host.getGame(), key), 100L) < pct;
    }

    /** A number fixed for this AI player, this game and this key - for facts about the AI that hold all game. */
    public static long gameSeed(final Player ai, final Game game, final String key) {
        // The match object's identity hash makes the roll differ between matches (plain ids restart
        // at 1 every launch, so every first game would roll the same), and the finished-game count
        // makes each game of a match its own roll. Both survive the AI's simulated game copies.
        final int games = game.getMatch() == null ? 0 : game.getMatch().getOutcomes().size();
        long z = System.identityHashCode(game.getMatch()) * 2654435761L
                + games * 40503L
                + ai.getName().hashCode() * 0x632BE59BD9B4E019L
                + key.hashCode()
                + 0x9E3779B97F4A7C15L;
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }

    /** One of an effect's labeled options (see PlayerController.chooseStringForEffect); the first by default. */
    public String chooseString(final Player ai, final SpellAbility sa, final List<String> options) {
        return options.isEmpty() ? null : options.get(0);
    }

    /**
     * The rest of the logic not covered by the canPlayAI template is defined here
     */
    protected AiAbilityDecision checkApiLogic(final Player ai, final SpellAbility sa) {
        if (sa.getActivationsThisTurn() == 0 || MyRandom.getRandom().nextFloat() < .8f) {
            // 80% chance to play the ability
            return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
        }

        return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
    }

    public final boolean doTrigger(final Player aiPlayer, final SpellAbility sa, final boolean mandatory) {
        // a spell cast by an effect is paid for like any other, cost reductions and taxes included
        if (!mandatory && !(sa instanceof AbilitySub) && !ComputerUtilCost.canPayCost(sa, aiPlayer, !(sa.isSpell() && sa.isCastFromPlayEffect()))) {
            return false;
        }

        // a mandatory SA without target candidates doesn't need to go any deeper
        if (mandatory && !ComputerUtilAbility.isFullyTargetable(sa)) {
            return false;
        }

        return doTriggerNoCostWithSubs(aiPlayer, sa, mandatory).willingToPlay();
    }

    // AILogics that judge the card as a whole, whatever API carries them (a prevention shield against the combat it
    // would change, a two-target exchange...)
    private static AiAbilityDecision wholeCardLogic(final Player ai, final SpellAbility sa, final boolean mandatory) {
        final String logic = sa.getParam("AILogic");
        if ("PreventCombat".equals(logic)) {
            return forge.ai.ability.CombatPreventionAi.decide(ai, sa);
        }
        if ("RedirectCombat".equals(logic)) {
            return forge.ai.ability.RedirectCombatAi.decide(ai, sa);
        }
        if (forge.ai.ability.ForcedCombatAi.handles(logic)) {
            return forge.ai.ability.ForcedCombatAi.decide(ai, sa);
        }
        if (forge.ai.ability.ExchangeTradeAi.handles(logic)) {
            return forge.ai.ability.ExchangeTradeAi.decide(ai, sa, mandatory);
        }
        if (forge.ai.ability.AttachmentMoveAi.handles(logic)) {
            return forge.ai.ability.AttachmentMoveAi.decide(ai, sa);
        }
        if (forge.ai.ability.SacrificePayoffAi.handles(logic)) {
            return forge.ai.ability.SacrificePayoffAi.decide(ai, sa);
        }
        if ("Blink".equals(logic)) {
            return forge.ai.ability.BlinkAi.decide(ai, sa);
        }
        if ("Radiance".equals(logic)) {
            return forge.ai.ability.RadianceAi.decide(ai, sa);
        }
        if ("HurtType".equals(logic)) {
            return forge.ai.ability.TypeHurtAi.decide(ai, sa);
        }
        if ("CastFromGraveyard".equals(logic)) {
            return forge.ai.ability.GraveCastAi.decide(ai, sa);
        }
        if ("Cantrip".equals(logic)) {
            return forge.ai.ability.CantripAi.decide(ai, sa);
        }
        if (forge.ai.ability.MiscLogicAi.handles(logic)) {
            return forge.ai.ability.MiscLogicAi.decide(ai, sa);
        }
        if (forge.ai.ability.XChoiceAi.handles(logic)) {
            return forge.ai.ability.XChoiceAi.decide(ai, sa);
        }
        if ("DiscardForX".equals(logic)) {
            return forge.ai.ability.DiscardForXAi.decide(ai, sa);
        }
        if ("Upgrade".equals(logic)) {
            return forge.ai.ability.AnimateUpgradeAi.decide(ai, sa);
        }
        if ("EndCombat".equals(logic)) {
            return forge.ai.ability.EndCombatAi.decide(ai, sa);
        }
        if (forge.ai.ability.ShrinkAi.handles(logic)) {
            return forge.ai.ability.ShrinkAi.decide(ai, sa);
        }
        if (forge.ai.ability.LandAlphaGiveBackAi.handles(logic)) {
            return forge.ai.ability.LandAlphaGiveBackAi.decide(ai, sa);
        }
        if (forge.ai.ability.UnCardAi.handles(logic)) {
            return forge.ai.ability.UnCardAi.decide(ai, sa);
        }
        if (forge.ai.ability.EndgameAi.handles(logic)) {
            return forge.ai.ability.EndgameAi.decide(ai, sa);
        }
        if (forge.ai.ability.FinalCardAi.handles(logic)) {
            return forge.ai.ability.FinalCardAi.decide(ai, sa);
        }
        if (forge.ai.ability.LastCardAi.handles(logic) || forge.ai.ability.LastCardAi.handlesSa(sa)) {
            return forge.ai.ability.LastCardAi.decide(ai, sa);
        }
        if (forge.ai.ability.ExtraCardAi.handles(logic)) {
            return forge.ai.ability.ExtraCardAi.decide(ai, sa);
        }
        if (forge.ai.ability.MiscCardAi.handles(sa)) {
            return forge.ai.ability.MiscCardAi.decide(ai, sa);
        }
        if (forge.ai.ability.HandAi.handles(logic)) {
            return forge.ai.ability.HandAi.decide(ai, sa);
        }
        if (forge.ai.ability.MiscSpellAi.handles(logic)) {
            return forge.ai.ability.MiscSpellAi.decide(ai, sa);
        }
        if (forge.ai.ability.RescueAi.handles(logic)) {
            return forge.ai.ability.RescueAi.decide(ai, sa);
        }
        if (forge.ai.ability.XAbilityAi.handles(logic)) {
            return forge.ai.ability.XAbilityAi.decide(ai, sa);
        }
        if (forge.ai.ability.MiscCombatAi.handles(logic)) {
            return forge.ai.ability.MiscCombatAi.decide(ai, sa);
        }
        if ("Sweep".equals(logic)) {
            return forge.ai.ability.SweepAi.decide(ai, sa);
        }
        if ("Polymorph".equals(logic)) {
            return forge.ai.ability.PolymorphAi.decide(ai, sa);
        }
        if ("CombatTrick".equals(logic)) {
            return forge.ai.ability.CombatTrickAi.decide(ai, sa);
        }
        if ("PreventX".equals(logic)) {
            return forge.ai.ability.PreventXAi.decide(ai, sa);
        }
        if (forge.ai.ability.NumberGuessAi.handles(logic)) {
            return forge.ai.ability.NumberGuessAi.decide(ai, sa);
        }
        if (forge.ai.ability.AlphaClearAi.handles(sa)) {
            return forge.ai.ability.AlphaClearAi.decide(ai, sa);
        }
        if ("TargetX".equals(logic)) {
            return forge.ai.ability.TargetXAi.decide(ai, sa);
        }
        if ("GrantAbility".equals(logic)) {
            return forge.ai.ability.GrantAbilityAi.decide(ai, sa);
        }
        if ("DiscardAny".equals(logic)) {
            return forge.ai.ability.DiscardAnyAi.decide(ai, sa);
        }
        if ("MoveCounterPair".equals(logic)) {
            return forge.ai.ability.CountersMoveAi.moveFromParentTarget(ai, sa);
        }
        if ("Untap".equals(logic)) {
            return forge.ai.ability.UntapSymbolAi.decide(ai, sa);
        }
        if ("Shoal".equals(logic)) {
            return forge.ai.ability.ShoalAi.decide(ai, sa);
        }
        if ("StackClear".equals(logic) || "StealSpell".equals(logic)) {
            return forge.ai.ability.StackClearAi.decide(ai, sa);
        }

        return null;
    }

    public final AiAbilityDecision doTriggerNoCostWithSubs(final Player aiPlayer, final SpellAbility sa, final boolean mandatory) {
        final AiAbilityDecision whole = wholeCardLogic(aiPlayer, sa, mandatory);
        // a mandatory trigger the logic turns down still needs its targets from the usual path
        if (whole != null && (whole.willingToPlay() || !mandatory)) {
            return whole;
        }
        AiAbilityDecision decision = doTriggerNoCost(aiPlayer, sa, mandatory);

        if (!decision.willingToPlay() && !"Always".equals(sa.getParam("AILogic"))) {
            return decision;
        }

        if (decision.willingToPlay() && !mandatory && sa.getPayCosts() != null &&
                !willPayCosts(aiPlayer, sa, sa.getPayCosts(), sa.getHostCard())) {
            return new AiAbilityDecision(0, AiPlayDecision.CostNotAcceptable);
        }

        final AbilitySub subAb = sa.getSubAbility();
        if (subAb == null) {
            if (decision.willingToPlay()) {
                return decision;
            }

            return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
        }

        decision = chkDrawbackWithSubs(aiPlayer, subAb);
        if (decision.willingToPlay()) {
            return decision;
        }

        if (mandatory) {
            return new AiAbilityDecision(50, AiPlayDecision.MandatoryPlay);
        }

        return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
     }

    /**
     * Handles the AI decision to play a triggered SpellAbility
     */
    protected AiAbilityDecision doTriggerNoCost(final Player aiPlayer, final SpellAbility sa, final boolean mandatory) {
        AiAbilityDecision decision = canPlayWithoutRestrict(aiPlayer, sa);
        if (decision.willingToPlay() && (!mandatory || sa.isTargetNumberValid())) {
            // This is a weird check. Why do we care if its not mandatory if we WANT to do it?
            return decision;
        }

        // not mandatory, short way out
        if (!mandatory) {
            return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
        }

        // invalid target might prevent it
        if (sa.usesTargeting()) {
            // make list of players it does try to target
            List<Player> players = Lists.newArrayList();
            players.addAll(aiPlayer.getOpponents());
            players.addAll(aiPlayer.getAllies());
            players.add(aiPlayer);

            // try to target opponent, then ally, then itself
            for (final Player p : players) {
                if (sa.canTarget(p)) {
                    sa.resetTargets();
                    sa.getTargets().add(p);
                    return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
                }
            }

            return new AiAbilityDecision(0, AiPlayDecision.TargetingFailed);
        }
        return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
    }

    /**
     * TODO: Write javadoc for this method.
     * @param aiPlayer
     * @param ab
     * @return
     */
    public AiAbilityDecision chkDrawbackWithSubs(Player aiPlayer, AbilitySub ab) {
        final AbilitySub subAb = ab.getSubAbility();
        AiAbilityDecision decision = SpellApiToAi.Converter.get(ab).chkDrawback(aiPlayer, ab);
        if (!decision.willingToPlay()) {
            return decision;
        }

        if (subAb == null) {
            // TODO this should result in the average rating of each decision
            return decision;
        }

        return chkDrawbackWithSubs(aiPlayer, subAb);
    }

    /**
     * Handles the AI decision to play a sub-SpellAbility
     */
    public AiAbilityDecision chkDrawback(final Player aiPlayer, final SpellAbility sa) {
        // sub-SpellAbility might use targets too
        if (sa.usesTargeting()) {
            // no Candidates, no adding to Stack
            if (!sa.getTargetRestrictions().hasCandidates(sa)) {
                return new AiAbilityDecision(0, AiPlayDecision.TargetingFailed);
            }
            // but if it does, it should override this function
            System.err.println("Warning: default (ie. inherited from base class) implementation of chkAIDrawback is used by " + sa.getHostCard().getName() + " for " + this.getClass().getName() + ". Consider declaring an overloaded method");
            return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
        }
        return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
    }

    public boolean confirmAction(Player player, SpellAbility sa, PlayerActionConfirmMode mode, String message, Map<String, Object> params) {
        System.err.println("Warning: default (ie. inherited from base class) implementation of confirmAction is used by " + sa.getHostCard().getName() + " for " + this.getClass().getName() + ". Consider declaring an overloaded method");
        return true;
    }

    @SuppressWarnings("unchecked")
    public <T extends GameEntity> T chooseSingleEntity(Player ai, SpellAbility sa, Collection<T> options, boolean isOptional, Player targetedPlayer, Map<String, Object> params) {
        boolean hasPlayer = false;
        boolean hasCard = false;
        boolean hasAttackableCard = false;

        for (T ent : options) {
            if (ent instanceof Player) {
                hasPlayer = true;
            } else if (ent instanceof Card card) {
                hasCard = true;
                if (card.isPlaneswalker() || card.isBattle()) {
                    hasAttackableCard = true;
                }
            }
        }

        if (hasPlayer && hasAttackableCard) {
            return (T) chooseSingleAttackableEntity(ai, sa, (Collection<GameEntity>) options, params);
        } else if (hasCard) {
            return (T) chooseSingleCard(ai, sa, (Collection<Card>) options, isOptional, targetedPlayer, params);
        } else if (hasPlayer) {
            return (T) chooseSinglePlayer(ai, sa, (Collection<Player>) options, params);
        }

        return null;
    }

    public SpellAbility chooseSingleSpellAbility(Player player, SpellAbility sa, List<SpellAbility> spells, Map<String, Object> params) {
        System.err.println("Warning: default (ie. inherited from base class) implementation of chooseSingleSpellAbility is used by " + sa.getHostCard().getName() + " for " + this.getClass().getName() + ". Consider declaring an overloaded method");
        return spells.get(0);
    }

    protected Card chooseSingleCard(Player ai, SpellAbility sa, Iterable<Card> options, boolean isOptional, Player targetedPlayer, Map<String, Object> params) {
        System.err.println("Warning: default (ie. inherited from base class) implementation of chooseSingleCard is used by " + sa.getHostCard().getName() + " for " + this.getClass().getName() + ". Consider declaring an overloaded method");
        return Iterables.getFirst(options, null);
    }

    protected Player chooseSinglePlayer(Player ai, SpellAbility sa, Iterable<Player> options, Map<String, Object> params) {
        System.err.println("Warning: default (ie. inherited from base class) implementation of chooseSinglePlayer is used by " + sa.getHostCard().getName() + " for " + this.getClass().getName() + ". Consider declaring an overloaded method");
        return Iterables.getFirst(options, null);
    }

    protected GameEntity chooseSingleAttackableEntity(Player ai, SpellAbility sa, Iterable<GameEntity> options, Map<String, Object> params) {
        System.err.println("Warning: default (ie. inherited from base class) implementation of chooseSinglePlayerOrPlaneswalker is used for " + this.getClass().getName() + ". Consider declaring an overloaded method");
        return Iterables.getFirst(options, null);
    }

    public String chooseCardName(Player ai, SpellAbility sa, List<ICardFace> faces) {
        System.err.println("Warning: default (ie. inherited from base class) implementation of chooseCardName is used for " + this.getClass().getName() + ". Consider declaring an overloaded method");

        final ICardFace face = Iterables.getFirst(faces, null);
        return face == null ? "" : face.getName();
    }

    public ICardFace chooseCardFace(Player ai, SpellAbility sa, List<ICardFace> faces) {
        System.err.println("Warning: default (ie. inherited from base class) implementation of chooseCardFace is used for " + this.getClass().getName() + ". Consider declaring an overloaded method");

        return Iterables.getFirst(faces, null);
    }

    public CardState chooseCardState(Player ai, SpellAbility sa, List<CardState> faces, Map<String, Object> params) {
        System.err.println("Warning: default (ie. inherited from base class) implementation of chooseCardState is used for " + this.getClass().getName() + ". Consider declaring an overloaded method");

        return Iterables.getFirst(faces, null);
    }

    public int chooseNumber(Player player, SpellAbility sa, int min, int max, Map<String, Object> params) {
        return max;
    }

    public CounterType chooseCounterType(List<CounterType> options, SpellAbility sa, Map<String, Object> params) {
        return Iterables.getFirst(options, null);
    }

    public boolean chooseBinary(BinaryChoiceType kindOfChoice, SpellAbility sa, Map<String, Object> params) {
        return MyRandom.getRandom().nextBoolean();
    }

    /**
     * Checks if the AI is willing to pay for additional costs
     * <p>
     * Evaluated costs are: life, discard, sacrifice and counter-removal
     */
    protected boolean willPayCosts(final Player payer, final SpellAbility sa, final Cost cost, final Card source) {
        if (!ComputerUtilCost.checkLifeCost(payer, cost, source, 4, sa)) {
            return false;
        }
        if (!ComputerUtilCost.checkDiscardCost(payer, cost, source, sa)) {
            return false;
        }
        if (!ComputerUtilCost.checkExileFromHandCost(payer, cost, source, sa)) {
            return false;
        }
        if (!ComputerUtilCost.checkSacrificeCost(payer, cost, source, sa)) {
            return false;
        }
        if (!ComputerUtilCost.checkRemoveCounterCost(cost, source, sa)) {
            return false;
        }
        return true;
    }

    public boolean willPayUnlessCost(Player payer, SpellAbility sa, Cost cost, boolean alreadyPaid, FCollectionView<Player> payers) {
        final Card source = sa.getHostCard();
        final String aiLogic = sa.getParam("UnlessAI");
        boolean payNever = "Never".equals(aiLogic);
        boolean isMine = sa.getActivatingPlayer().equals(payer);

        if (payNever) { return false; }
        // Shedding Snake: only worth paying when there's commander tax to take off
        if ("CommanderTax".equals(aiLogic) && !payer.hasCommanderTax()) {
            return false;
        }
        if (aiLogic != null && aiLogic.startsWith("Chance.")) {
            // Honor-system "unless" costs (see CostFlavorAction) - a real cost-affordability check
            // doesn't apply, so roll a flat percentage instead of the normal cost-based logic below.
            return MyRandom.percentTrue(Integer.parseInt(aiLogic.substring("Chance.".length())));
        }

        // AI will only pay when it's not already paid and only opponents abilities
        if (alreadyPaid || (payers.size() > 1 && isMine)) {
            return false;
        }
        // Knight of the Mists: paying would stop its own removal from hitting only their things
        if (isMine && !sa.hasParam("UnlessSwitched") && (sa.getApi() == ApiType.Destroy || sa.getApi() == ApiType.DealDamage) && sa.usesTargeting()
                && !sa.getTargets().isEmpty() && sa.getTargets().getTargetCards().allMatch(c -> c.getController().isOpponentOf(payer))
                && com.google.common.collect.Iterables.all(sa.getTargets().getTargetPlayers(), p -> p.isOpponentOf(payer))) {
            return false;
        }

        return ComputerUtilCost.checkLifeCost(payer, cost, source, 4, sa)
                && ComputerUtilCost.checkDamageCost(payer, cost, source, 4, sa)
                && (isMine || ComputerUtilCost.checkSacrificeCost(payer, cost, source, sa))
                && (isMine || ComputerUtilCost.checkDiscardCost(payer, cost, source, sa));
    }

    public List<OptionalCostValue> chooseOptionalCosts(Player payer, SpellAbility chosen, List<OptionalCostValue> optionalCostValues) {
        List<OptionalCostValue> chosenOptCosts = Lists.newArrayList();
        Cost costSoFar = chosen.getPayCosts().copy();

        for (OptionalCostValue opt : optionalCostValues) {
            // Choose the optional cost if it can be paid (to be improved later, check for playability and other conditions perhaps)
            Cost fullCost = opt.getCost().copy().add(costSoFar);
            SpellAbility fullCostSa = chosen.copyWithDefinedCost(fullCost);

            // buyback only returns a spell that would go to the graveyard as it resolves (CR 702.27a), and a
            // permanent spell enters the battlefield instead (Innocuous Insect)
            if (opt.getType() == OptionalCost.Buyback && chosen.getHostCard().isPermanent()) {
                continue;
            }

            if (opt.getType() == OptionalCost.Kicker1 || opt.getType() == OptionalCost.Kicker2) {
                SpellAbility kickedSaCopy = fullCostSa.copy();
                kickedSaCopy.addOptionalCost(opt.getType());
                Card copy = CardCopyService.getLKICopy(chosen.getHostCard());
                copy.setCastSA(kickedSaCopy);
                if (ComputerUtilCard.checkNeedsToPlayReqs(copy, kickedSaCopy) != AiPlayDecision.WillPlay) {
                    // don't choose kickers we don't want to play
                    continue;
                }
                // Bloodchief's Thirst: the kicker only widens the choice of target, so it is paid for when the plain
                // spell has nothing to hit (#4443), not to kill a 2-mana creature the plain spell kills too
                if (chosen.getHostCard().hasSVar("AIKickOnlyWithoutBaseTarget") && payer.getController() instanceof PlayerControllerAi) {
                    // asked of the targeting rules directly: the plain spell hits something the opponent controls
                    final SpellAbility plain = chosen.copy();
                    plain.setActivatingPlayer(payer);
                    boolean plainWorks = false;
                    if (plain.usesTargeting()) {
                        for (final Card c : payer.getOpponents().getCardsIn(ZoneType.Battlefield)) {
                            if (plain.canTarget(c)) {
                                plainWorks = true;
                                break;
                            }
                        }
                    }
                    plain.resetTargets();
                    if (plainWorks) {
                        continue;
                    }
                }
            }

            if (ComputerUtilCost.canPayCost(fullCostSa, payer, false)) {
                chosenOptCosts.add(opt);
                costSoFar.add(opt.getCost());
            }
        }

        return chosenOptCosts;
    }

    /**
     * <p>
     * isSorcerySpeed.
     * </p>
     *
     * @param sa
     *            a {@link forge.game.spellability.SpellAbility} object.
     * @return a boolean.
     */
    public static boolean isSorcerySpeed(SpellAbility sa, Player ai) {
        sa = sa.getRootAbility();
        if (sa.isLandAbility()) {
            return true;
        }
        if (sa.isSpell() || sa.isPwAbility()) {
            return !sa.withFlash(sa.getHostCard(), ai);
        }
        return sa.isActivatedAbility() && sa.getRestrictions().isSorcerySpeed();
    }

    /**
     * <p>
     * playReusable.
     * </p>
     *
     * @param sa
     *            a {@link forge.game.spellability.SpellAbility} object.
     * @return a boolean.
     */
    protected static boolean playReusable(final Player ai, final SpellAbility sa) {
        PhaseHandler phase = ai.getGame().getPhaseHandler();

        // TODO probably also consider if winter orb or similar are out

        if (sa instanceof AbilitySub) {
            return true; // This is only true for Drawbacks and triggers
        }

        if (!sa.getPayCosts().isReusuableResource()) {
            return false;
        }

        if (ComputerUtil.playImmediately(ai, sa)) {
            return true;
        }

        if (sa.isPwAbility() && phase.is(PhaseType.MAIN2)) {
            return true;
        }
        if (sa.isSpell() && !sa.isBuyback()) {
            return false;
        }

        return phase.is(PhaseType.END_OF_TURN) && phase.isPlayerNextTurn(ai);
    }

    protected boolean setAiEvaluationHost(final SpellAbility sa, final CardCollection remember) {
        if (sa.isTrigger() || sa.isCastFromPlayEffect()) {
            // reset not supported yet
            return false;
        }
        Card host = sa.getHostCard();
        if (!host.isLKI()) {
            host = CardCopyService.getLKICopy(host);
            sa.getRootAbility().setHostCard(host);
        }
        if (remember != null) {
            host.addRemembered(remember);
        }
        // TODO addChangedSVars if Remembered is simply used to substitute some other non-Card field
        return true;
    }
}
