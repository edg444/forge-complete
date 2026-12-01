package forge.game.ability.effects;

import forge.game.player.PlayerController;
import java.util.Collections;
import forge.card.CardStateName;
import forge.game.Game;
import forge.game.GameLogEntryType;
import forge.game.ability.AbilityKey;
import forge.game.ability.AbilityUtils;
import forge.game.ability.SpellAbilityEffect;
import forge.game.card.*;
import forge.game.event.GameEventAddLog;
import forge.game.event.GameEventCardStatsChanged;
import forge.game.keyword.Keyword;
import forge.game.player.Player;
import forge.game.player.PlayerActionConfirmMode;
import forge.game.trigger.TriggerHandler;
import forge.game.trigger.TriggerType;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;
import forge.util.Lang;
import forge.util.Localizer;
import forge.util.TextUtil;

import java.util.Map;

public class SetStateEffect extends SpellAbilityEffect {

    @Override
    protected String getStackDescription(final SpellAbility sa) {
        final Card host = sa.getHostCard();
        final StringBuilder sb = new StringBuilder();
        boolean specialize = "Specialize".equals(sa.getParam("Mode"));

        if ("OtherFace".equals(sa.getParam("Mode"))) {
            sb.append("Turn ").append(Lang.joinHomogenous(getTargetCards(sa))).append(" to its other face.");
            return sb.toString();
        } else if ("TurnOver".equals(sa.getParam("Mode"))) {
            sb.append("Turn over ");
        } else if (sa.hasParam("Flip")) {
            sb.append("Flip ");
        } else if (specialize) { // verb will come later
        } else {
            sb.append("Transform ");
        }

        sb.append(Lang.joinHomogenous(getTargetCards(sa)));
        if (specialize) {
            sb.append(" perpetually specializes into ");
            sb.append(host.hasChosenColor() ? host.getChosenColor() : "the chosen color");
        }
        sb.append(".");
        return sb.toString();
    }

    @Override
    public void resolve(final SpellAbility sa) {
        final Player p = sa.getActivatingPlayer();
        final String mode = sa.getParam("Mode");
        final Card host = sa.getHostCard();
        final Game game = host.getGame();

        final boolean remChanged = sa.hasParam("RememberChanged");
        final boolean optional = sa.hasParam("Optional");
        final CardCollection transformedCards = new CardCollection();

        CardCollectionView cardsToTransform;
        if (sa.hasParam("Choices")) {
            CardCollectionView choices = CardLists.getValidCards(game.getCardsIn(ZoneType.Battlefield), sa.getParam("Choices"), p, host, sa);

            final int validAmount = AbilityUtils.calculateAmount(host, sa.getParamOrDefault("Amount", "1"), sa);
            final int minAmount = sa.hasParam("MinAmount") ? Integer.parseInt(sa.getParam("MinAmount")) : validAmount;

            if (validAmount <= 0) {
                return;
            }

            String title = sa.hasParam("ChoiceTitle") ? sa.getParam("ChoiceTitle") :
                    Localizer.getInstance().getMessage("lblChooseaCard") + " ";
            cardsToTransform = p.getController().chooseCardsForEffect(choices, sa, title, minAmount, validAmount,
                    !sa.hasParam("Mandatory"), null);
        } else {
            cardsToTransform = getTargetCards(sa);
        }

        for (final Card tgtCard : cardsToTransform) {
            // check if the object is still in game or if it was moved
            Card gameCard = game.getCardState(tgtCard, null);
            // gameCard is LKI in that case, the card is not in game anymore
            // or the timestamp did change
            // this should check Self too
            if (gameCard == null || !tgtCard.equalsWithGameTimestamp(gameCard)) {
                continue;
            }

            // Very Cryptic Command's "turn over": a face-down card turns face up, a double-faced card transforms,
            // and anything else turns face down as a 2/2 (Unstable ruling)
            // Optimus Prime, Inspiring Leader's "turn to its other face": a face-down permanent turns face up
            // (user ruling), anything else converts (701.28a), which does nothing to a single-faced card
            final String cardMode;
            if ("OtherFace".equals(mode)) {
                if (gameCard.isFaceDown()) {
                    cardMode = "TurnFaceUp";
                } else if (gameCard.isTransformable() || gameCard.hasMergedCard()) {
                    cardMode = "Transform";
                } else {
                    continue;
                }
            } else {
                cardMode = !"TurnOver".equals(mode) ? mode : gameCard.isFaceDown() ? "TurnFaceUp"
                        : gameCard.isTransformable() ? "Transform" : "TurnFaceDown";
            }

            // Cards which are not on the battlefield should not be able to transform.
            // TurnFace should be allowed in other zones like Exile too
            // Specialize and Unspecialize are allowed in other zones
            if (!"TurnFaceUp".equals(cardMode) && !"TurnFaceDown".equals(cardMode) && !"Unspecialize".equals(cardMode) && !"Specialize".equals(cardMode)
                    && !gameCard.isInPlay() && !sa.hasParam("ETB")) {
                continue;
            }

            if (sa.hasParam("RevealFirst")) {
                Card lki = CardCopyService.getLKICopy(tgtCard);
                lki.forceTurnFaceUp();
                game.getAction().reveal(new CardCollection(lki), lki.getOwner(), true, Localizer.getInstance().getMessage("lblRevealFaceDownCards"));
                if (sa.hasParam("ValidNewFace") && !lki.isValid(sa.getParam("ValidNewFace").split(","), p, host, sa)) {
                    continue;
                }
            }

            // facedown cards that are not Permanent, can't turn faceup there
            if ("TurnFaceUp".equals(cardMode) && gameCard.isFaceDown() && gameCard.isInPlay()) {
                if (gameCard.hasMergedCard()) {
                    boolean hasNonPermanent = false;
                    Card nonPermanentCard = null;
                    for (final Card c : gameCard.getMergedCards()) {
                        if (!c.getState(CardStateName.Original).getType().isPermanent()) {
                            hasNonPermanent = true;
                            nonPermanentCard = c;
                            break;
                        }
                    }
                    if (hasNonPermanent) {
                        Card lki = CardCopyService.getLKICopy(nonPermanentCard);
                        lki.forceTurnFaceUp();
                        game.getAction().reveal(new CardCollection(lki), lki.getOwner(), true, Localizer.getInstance().getMessage("lblFaceDownCardCantTurnFaceUp"));
                        continue;
                    }
                } else if (!gameCard.getRules().getType().isPermanent()) {
                    Card lki = CardCopyService.getLKICopy(gameCard);
                    lki.forceTurnFaceUp();
                    game.getAction().reveal(new CardCollection(lki), lki.getOwner(), true, Localizer.getInstance().getMessage("lblFaceDownCardCantTurnFaceUp"));
                    continue;
                }
            }

            // Merged faceup permanent that have double faced cards can't turn face down
            if ("TurnFaceDown".equals(cardMode) && !gameCard.isFaceDown() && gameCard.isInPlay()
                    && gameCard.hasMergedCard()) {
                boolean hasBackSide = false;
                for (final Card c : gameCard.getMergedCards()) {
                    if (c.isDoubleFaced()) {
                        hasBackSide = true;
                        break;
                    }
                }
                if (hasBackSide) {
                    continue;
                }
            }

            // CR 712.13a: a double-faced spell that would enter transformed with an instant or sorcery back face
            // goes to its owner's graveyard instead; GameAction moves it once the replacements are done
            if ("Transform".equals(cardMode) && sa.hasParam("ETB") && gameCard.isInZone(ZoneType.Stack)
                    && entersWithNonPermanentBackFace(gameCard)) {
                gameCard.setTransformedEntryFailed(true);
                continue;
            }

            // for reasons it can't transform, skip
            if ("Transform".equals(cardMode) && !gameCard.canTransform(sa)) {
                continue;
            }

            if ("Transform".equals(cardMode) && gameCard.equals(host) && sa.hasSVar("StoredTransform")) {
                // If want to Transform, and host is trying to transform self, skip if not in alignment
                boolean skip = gameCard.getTransformedTimestamp() != Long.parseLong(sa.getSVar("StoredTransform"));
                // Clear SVar from SA so it doesn't get reused accidentally
                sa.removeSVar("StoredTransform");
                if (skip) {
                    continue;
                }
            }

            if (optional) {
                String message = TextUtil.concatWithSpace("Transform", gameCard.getDisplayName(), "?");
                if (!p.getController().confirmAction(sa, PlayerActionConfirmMode.Random, message, gameCard,
                        PlayerController.affectedCardsParams(Collections.singletonList(gameCard)))) {
                    return;
                }
            }

            boolean hasTransformed;
            if (sa.isTurnFaceUp()) {
                hasTransformed = gameCard.turnFaceUp(sa);
            } else if ("Specialize".equals(cardMode)) {
                hasTransformed = gameCard.changeCardState(cardMode, host.getChosenColor(), sa);
                host.setChosenColors(null);
            } else {
                hasTransformed = gameCard.changeCardState(cardMode, sa.getParam("NewState"), sa);
                if (hasTransformed && (sa.hasParam("FaceDownPower") || sa.hasParam("FaceDownToughness")
                        || sa.hasParam("FaceDownSetType"))) {
                    CardFactoryUtil.setFaceDownState(gameCard, sa);
                }
            }
            if (hasTransformed) {
                if (sa.isMorphUp()) {
                    String sb = p + " has unmorphed " + gameCard.getDisplayName();
                    game.fireEvent(new GameEventAddLog(GameLogEntryType.STACK_RESOLVE, sb));
                } else if (sa.isManifestUp()) {
                    String sb = p + " has unmanifested " + gameCard.getDisplayName();
                    game.fireEvent(new GameEventAddLog(GameLogEntryType.STACK_RESOLVE, sb));
                } else if (sa.isDisguiseUp()) {
                    String sb = p + " has undisguised " + gameCard.getDisplayName();
                    game.fireEvent(new GameEventAddLog(GameLogEntryType.STACK_RESOLVE, sb));
                } else if (sa.isCloakUp()) {
                    String sb = p + " has uncloaked " + gameCard.getDisplayName();
                    game.fireEvent(new GameEventAddLog(GameLogEntryType.STACK_RESOLVE, sb));
                } else if (sa.isKeyword(Keyword.DOUBLE_AGENDA)) {
                    String sb = p + " has revealed " + gameCard.getDisplayName() + " with the chosen names: " + gameCard.getNamedCards();
                    game.fireEvent(new GameEventAddLog(GameLogEntryType.STACK_RESOLVE, sb));
                } else if (sa.isKeyword(Keyword.HIDDEN_AGENDA)) {
                    String sb = p + " has revealed " + gameCard.getDisplayName() + " with the chosen name " + gameCard.getNamedCard();
                    game.fireEvent(new GameEventAddLog(GameLogEntryType.STACK_RESOLVE, sb));
                }
                game.fireEvent(new GameEventCardStatsChanged(gameCard));
                if (remChanged) {
                    host.addRemembered(gameCard);
                }
                if (!gameCard.isTransformable())
                    transformedCards.add(gameCard);
                if ("Specialize".equals(cardMode)) {
                    gameCard.setSpecialized(true);
                    //run Specializes trigger
                    final TriggerHandler th = game.getTriggerHandler();
                    th.clearActiveTriggers(gameCard, null);
                    th.registerActiveTrigger(gameCard, false);
                    final Map<AbilityKey, Object> runParams = AbilityKey.mapFromCard(gameCard);
                    th.runTrigger(TriggerType.Specializes, runParams, false);
                } else if ("Unspecialize".equals(cardMode)) {
                    gameCard.setSpecialized(false);
                }
            }
        }
        if (!transformedCards.isEmpty()) {
            game.getAction().revealForDisplay(transformedCards, p, true, "Transformed cards in ");
        }
    }

    private static boolean entersWithNonPermanentBackFace(final Card card) {
        if (!card.isTransformable() || card.hasMergedCard()) {
            return false;
        }
        // the card's own back face, not a copy effect's: Invasion of Kylem as a copy of Bird Admirer still has a sorcery back
        final CardState back = card.getOriginalState(CardStateName.Backside);
        return back != null && !back.getType().isPermanent();
    }
}
