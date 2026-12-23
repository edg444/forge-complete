package forge.game.ability.effects;

import java.util.*;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import com.google.common.collect.Lists;
import forge.StaticData;
import forge.card.CardFacePredicates;
import forge.card.CardRules;
import forge.card.CardSplitType;
import forge.card.ICardFace;
import forge.game.GameFormat;
import forge.game.ability.AbilityUtils;
import forge.game.GameLogEntryType;
import forge.game.ability.SpellAbilityEffect;
import forge.game.card.Card;
import forge.game.card.CardCollection;
import forge.game.card.CardLists;
import forge.game.event.GameEventAddLog;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.util.*;
import org.apache.commons.lang3.StringUtils;

public class ChooseCardNameEffect extends SpellAbilityEffect {

    @Override
    protected String getStackDescription(SpellAbility sa) {
        return Lang.joinHomogenous(getTargetPlayers(sa)) + " names a card.";
    }

    @Override
    public void resolve(SpellAbility sa) {
        final Card host = sa.getHostCard();

        String valid = "Card";
        String validDesc = null;
        String message = null;

        if (sa.hasParam("ValidCards")) {
            valid = sa.getParam("ValidCards");
            validDesc = sa.getParam("ValidDescription");
        }

        boolean randomChoice = sa.hasParam("AtRandom");
        boolean chooseFromDefined = sa.hasParam("ChooseFromDefinedCards");
        boolean chooseFromList = sa.hasParam("ChooseFromList");

        if (!randomChoice) {
            if (sa.hasParam("SelectPrompt")) {
                message = sa.getParam("SelectPrompt");
            } else if (null == validDesc) {
                message = Localizer.getInstance().getMessage("lblChooseACardName");
            } else {
                message = Localizer.getInstance().getMessage("lblChooseASpecificCard", validDesc);
            }
        }

        nextPlayer:
        for (final Player p : getTargetPlayers(sa)) {
            if (!p.isInGame()) {
                continue;
            }
            String chosen;
            if (chooseFromDefined) {
                CardCollection choices = AbilityUtils.getDefinedCards(host, sa.getParam("ChooseFromDefinedCards"), sa);
                choices = CardLists.getValidCards(choices, valid, host.getController(), host, sa);
                List<ICardFace> faces = new ArrayList<>();
                // get Card
                for (final Card c : choices) {
                    final CardRules rules = c.getRules();
                    if (faces.contains(rules.getMainPart()))
                        continue;
                    faces.add(rules.getMainPart());
                    // Alhammarret only allows Split for other faces
                    if (rules.getSplitType() == CardSplitType.Split) {
                        faces.add(rules.getOtherPart());
                    }
                }
                Collections.sort(faces);
                chosen = p.getController().chooseCardName(sa, faces, message);
            } else if (chooseFromList) {
                String [] names = sa.getParam("ChooseFromList").split(",");
                List<ICardFace> faces = new ArrayList<>();
                for (String name : names) {
                    // Cardnames that include "," must use ";" instead in ChooseFromList$ (i.e. Tovolar; Dire Overlord)
                    name = name.replace(";", ",");
                    if (sa.hasParam("ExcludeChosen") && host.getNamedCards().contains(name)) {
                        continue;
                    }
                    // The Mox Painter: a Mox you don't control
                    final String listed = name;
                    if (sa.hasParam("ExcludeControlled") && p.getCardsIn(forge.game.zone.ZoneType.Battlefield).anyMatch(x -> x.sharesNameWith(listed))) {
                        continue;
                    }
                    faces.add(StaticData.instance().getCommonCards().getFaceByName(name));
                }
                if (faces.isEmpty()) {
                    continue;
                }
                if (randomChoice) {
                    chosen = Aggregates.random(faces).getName();
                } else {
                    chosen = p.getController().chooseCardName(sa, faces, message);
                }
            } else {
                // use CardFace because you might name a alternate names
                Predicate<ICardFace> cpp = x -> true;
                if (sa.hasParam("ValidCards")) {
                    List<String> newValid = Lists.newArrayList();
                    for (String v : valid.split(",")) {
                        //Calculating/replacing this must happen before running valid in CardFacePredicates
                        if (v.contains("cmcEQ") && !StringUtils.isNumeric(v.split("cmcEQ")[1])) {
                            String s = v.split("cmcEQ")[1];
                            v = v.replace(s, String.valueOf(AbilityUtils.calculateAmount(host, s, sa)));
                        }
                        if (v.contains("ManaCost=")) {
                            if (v.contains("ManaCost=Equipped")) {
                                String s = host.getEquipping().getManaCost().getShortString();
                                v = v.replace("=Equipped", s);
                            } else if (v.contains("ManaCost=Imprinted")) {
                                String s = host.getImprintedCards().getFirst().getManaCost().getShortString();
                                v = v.replace("=Imprinted", s);
                            } else if (v.contains("ManaCost=Chosen")) {
                                // Richard Garfield, Ph.D. - the cost to match comes from the card just
                                // chosen out of hand, and color matters, so it's the full cost string.
                                // Asked via hasChosenCard because getChosenCard throws on an empty
                                // collection rather than returning null, which canceling leaves behind.
                                // Nothing chosen means nothing to name, so skip this player outright -
                                // labeled because a plain continue would only skip this one alternative.
                                if (!host.hasChosenCard()) {
                                    continue nextPlayer;
                                }
                                String s = host.getChosenCard().getManaCost().getShortString();
                                v = v.replace("=Chosen", s);
                            }
                        }
                        newValid.add(v);
                    }
                    valid = String.join(",", newValid);
                    cpp = IterableUtil.or(newValid.stream().map(v -> CardFacePredicates.valid(v)).collect(Collectors.toList()));
                    if (sa.hasParam("ExcludeChosen")) {
                        final Predicate<ICardFace> innerCpp = cpp;
                        cpp = face -> innerCpp.test(face) && !host.getNamedCards().contains(face.getName());
                    }
                }
                if (sa.hasParam("LegalIn")) {
                    // Standard Procedure: "currently legal in the Standard format", whatever format the game is
                    // The Wizardly Barge: "tournament-legal" is LegalIn$ Vintage, the format every other sanctioned one sits inside
                    final GameFormat format = "Standard".equals(sa.getParam("LegalIn")) ? GameFormat.currentStandard() : GameFormat.named(sa.getParam("LegalIn"));
                    final Set<String> legal = format == null ? Set.of() : format.getLegalFrontFaceNames();
                    cpp = cpp.and(f -> legal.contains(f.getName()));
                }
                if (sa.hasParam("ExcludeChosen")) {
                    // each Richard tracks its own list, which is what the named cards already are
                    final Predicate<ICardFace> notNamed = f -> !host.getNamedCards().contains(f.getName());
                    cpp = cpp.and(notNamed);
                }
                // Glimpse, the Unthinkable: its name can't be chosen
                final forge.game.Game theGame = host.getGame();
                cpp = cpp.and(f -> !forge.game.staticability.StaticAbilityCantBeChosen.nameCantBeChosen(theGame, f.getName()));
                if (randomChoice) {
                    StaticData.instance().ensureAllCardsLoaded();
                    chosen = StaticData.instance().getCommonCards().streamAllFaces()
                            .filter(cpp).collect(StreamUtil.random()).map(ICardFace::getName).orElse("");
                } else {
                    chosen = p.getController().chooseCardName(sa, cpp, valid, message);
                }
            }

            if (!chosen.isEmpty()) {
                // Xantcha, Contains Multitudes: her activated ability's name isn't the name she entered with
                if (!sa.hasParam("ForPlayerOnly")) {
                    host.addNamedCard(chosen);
                }
                if (sa.hasParam("AddToFavorites")) {
                    p.addFavoriteCardName(chosen);
                }
                // the name is public information (Cabal Therapy, Pithing Needle): the log must say which card it was.
                p.getGame().fireEvent(new GameEventAddLog(GameLogEntryType.STACK_RESOLVE,
                        p + " names " + chosen + " (" + host + ").", host));
            }
            if (!randomChoice) {
                p.setNamedCard(chosen);
            }
        }
    }

}
