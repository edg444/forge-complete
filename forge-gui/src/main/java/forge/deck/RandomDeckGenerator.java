package forge.deck;

import com.google.common.collect.Iterables;
import forge.game.GameFormat;
import forge.game.GameType;
import forge.game.IHasGameType;
import forge.gamemodes.quest.QuestController;
import forge.localinstance.properties.ForgePreferences;
import forge.model.FModel;
import forge.util.Aggregates;
import forge.util.IterableUtil;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

public class RandomDeckGenerator extends DeckProxy implements Comparable<RandomDeckGenerator> {
    private enum RandomDeckType {
        Generated,
        User,
        Favorite
    }

    /** @param format0 the format the decks must be legal in when they are picked, or null for none */
    public static List<DeckProxy> getRandomDecks(final IHasGameType lstDecks0, final Supplier<GameFormat> format0, final boolean isAi0) {
        final List<DeckProxy> decks = new ArrayList<>();

        decks.add(new RandomDeckGenerator("Random Generated Deck", RandomDeckType.Generated, lstDecks0, format0, isAi0));
        decks.add(new RandomDeckGenerator("Random User Deck", RandomDeckType.User, lstDecks0, format0, isAi0));
        decks.add(new RandomDeckGenerator("Random Favorite Deck", RandomDeckType.Favorite, lstDecks0, format0, isAi0));

        return decks;
    }

    public static Deck getRandomUserDeck(final IHasGameType lstDecks0, final boolean isAi0) {
        RandomDeckGenerator generator = new RandomDeckGenerator(null, RandomDeckType.User, lstDecks0, () -> null, isAi0);
        return generator.getDeck();
    }

    private final String name;
    private final RandomDeckType type;
    private final IHasGameType lstDecks;
    private final Supplier<GameFormat> format;
    private final boolean isAi;

    private RandomDeckGenerator(final String name0, final RandomDeckType type0, final IHasGameType lstDecks0, final Supplier<GameFormat> format0, final boolean isAi0) {
        super();
        name = name0;
        type = type0;
        lstDecks = lstDecks0;
        format = format0;
        isAi = isAi0;
    }

    @Override
    public String getName() {
        return name;
    }

    @Override
    public String toString() {
        return name;
    }

    @Override
    public int compareTo(final RandomDeckGenerator d) {
        return Integer.compare(type.ordinal(), d.type.ordinal());
    }

    @Override
    public Deck getDeck() {
        switch (type) {
            case Generated:
                return getGeneratedDeck();
            case User:
                return getUserDeck();
            default:
                return getFavoriteDeck();
        }
    }

    private Deck getGeneratedDeck() {
        switch (lstDecks.getGameType()) {
            case CommanderGauntlet:
            case Commander:
                return DeckgenUtil.generateCommanderDeck(isAi, GameType.Commander);
            case Oathbreaker:
                return DeckgenUtil.generateCommanderDeck(isAi, GameType.Oathbreaker);
            case TinyLeaders:
                return DeckgenUtil.generateCommanderDeck(isAi, GameType.TinyLeaders);
            case DuelCommander:
                return DeckgenUtil.generateCommanderDeck(isAi, GameType.DuelCommander);
            case Brawl:
                return DeckgenUtil.generateCommanderDeck(isAi, GameType.Brawl);
            case Archenemy:
                return DeckgenUtil.generateSchemeDeck();
            case Planechase:
                return DeckgenUtil.generatePlanarDeck();
            default:
                final GameFormat required = format.get();
                if (required != null) {
                    return generateRandomColorDeckOfFormat(required);
                }
                while (true) {
                    switch (Aggregates.random(DeckType.ConstructedOptions)) {
                        case PRECONSTRUCTED_DECK:
                            return Aggregates.random(DeckProxy.getAllPreconstructedDecks(QuestController.getPrecons())).getDeck();
                        case QUEST_OPPONENT_DECK:
                            return Aggregates.random(DeckProxy.getAllQuestEventAndChallenges()).getDeck();
                        case COLOR_DECK:
                            List<String> colors = new ArrayList<>();
                            int count = Aggregates.randomInt(1, 3);
                            for (int i = 1; i <= count; i++) {
                                colors.add("Random " + i);
                            }
                            return DeckgenUtil.buildColorDeck(colors, null, isAi);
                        case STANDARD_CARDGEN_DECK:
                            return DeckgenUtil.buildLDACArchetypeDeck(FModel.getFormats().getStandard(), isAi);
                        case PIONEER_CARDGEN_DECK:
                            return DeckgenUtil.buildLDACArchetypeDeck(FModel.getFormats().getPioneer(), isAi);
                        case HISTORIC_CARDGEN_DECK:
                            return DeckgenUtil.buildLDACArchetypeDeck(FModel.getFormats().getHistoric(), isAi);
                        case MODERN_CARDGEN_DECK:
                            return DeckgenUtil.buildLDACArchetypeDeck(FModel.getFormats().getModern(), isAi);
                        case LEGACY_CARDGEN_DECK:
                            return DeckgenUtil.buildLDACArchetypeDeck(FModel.getFormats().get("Legacy"), isAi);
                        case VINTAGE_CARDGEN_DECK:
                            return DeckgenUtil.buildLDACArchetypeDeck(FModel.getFormats().get("Vintage"), isAi);
                        case PAUPER_CARDGEN_DECK:
                            return DeckgenUtil.buildLDACArchetypeDeck(FModel.getFormats().getPauper(), isAi);
                        case THEME_DECK:
                            return Aggregates.random(DeckProxy.getAllThemeDecks()).getDeck();
                        default:
                            continue;
                    }
                }
        }
    }

    private Deck generateRandomColorDeckOfFormat(GameFormat required) {
        int count;
        List<String> colors;
        colors = new ArrayList<>();
        count = Aggregates.randomInt(1, 3);
        for (int i = 1; i <= count; i++) {
            colors.add("Random " + i);
        }
        return DeckgenUtil.buildFormatColorDeck(colors, required, isAi);
    }

    private Deck getUserDeck() {
        Iterable<DeckProxy> decks;
        final GameType gameType = lstDecks.getGameType();
        decks = switch (gameType) {
            case CommanderGauntlet, Commander -> DeckProxy.getAllCommanderDecks(DeckFormat.Commander.isLegalDeckPredicate());
            case Oathbreaker -> DeckProxy.getAllOathbreakerDecks(DeckFormat.Oathbreaker.isLegalDeckPredicate());
            case TinyLeaders -> DeckProxy.getAllTinyLeadersDecks(DeckFormat.TinyLeaders.isLegalDeckPredicate());
            case DuelCommander -> DeckProxy.getAllDuelCommanderDecks(DeckFormat.DuelCommander.isLegalDeckPredicate());
            case Brawl -> DeckProxy.getAllBrawlDecks(DeckFormat.Brawl.isLegalDeckPredicate());
            case Archenemy -> DeckProxy.getAllSchemeDecks(DeckFormat.Archenemy.isLegalDeckPredicate());
            case Planechase -> DeckProxy.getAllPlanarDecks(DeckFormat.Planechase.isLegalDeckPredicate());
            default -> DeckProxy.getAllConstructedDecks(gameType.getDeckFormat().isLegalDeckPredicate());
        };
        decks = legalInFormat(withinBracketCap(decks));
        if (Iterables.isEmpty(decks)) {
            return getGeneratedDeck(); //fall back to generated deck if no decks in filtered list
        }
        if (isAi && FModel.getPreferences().getPrefBoolean(ForgePreferences.FPref.UI_AUTO_AIDECK_SELECTION)) {
            Iterable<DeckProxy> AIDecks = IterableUtil.filter(decks, deckProxy -> deckProxy.getAI().inMainDeck == 0);
            if (Iterables.size(AIDecks) > 10)
                return Aggregates.random(AIDecks).getDeck();
        }
        return Aggregates.random(decks).getDeck();
    }

    private Deck getFavoriteDeck() {
        Iterable<DeckProxy> decks = switch (lstDecks.getGameType()) {
            case CommanderGauntlet, Commander -> DeckProxy.getAllCommanderDecks();
            case Oathbreaker -> DeckProxy.getAllOathbreakerDecks();
            case TinyLeaders -> DeckProxy.getAllTinyLeadersDecks();
            case DuelCommander -> DeckProxy.getAllDuelCommanderDecks();
            case Archenemy -> DeckProxy.getAllSchemeDecks();
            case Planechase -> DeckProxy.getAllPlanarDecks();
            default -> DeckProxy.getAllConstructedDecks();
        };
        decks = legalInFormat(withinBracketCap(IterableUtil.filter(decks, DeckProxy::isFavoriteDeck)));
        if (Iterables.isEmpty(decks)) {
            return getGeneratedDeck(); //fall back to generated deck if no favorite decks
        }
        return Aggregates.random(decks).getDeck();
    }

    private Iterable<DeckProxy> legalInFormat(final Iterable<DeckProxy> decks) {
        final GameFormat required = format.get();
        return required == null ? decks : IterableUtil.filter(decks, d -> required.isDeckLegal(d.getDeck()));
    }

    /** Under an enforced bracket cap, an AI seat's random Commander deck is one that fits, when any does. */
    private Iterable<DeckProxy> withinBracketCap(final Iterable<DeckProxy> decks) {
        final CommanderBracketEnforcement.Rule rule = CommanderBracketEnforcement.currentRule();
        if (!isAi || rule.mode() != CommanderBracketEnforcement.Mode.MAX) {
            return decks;
        }
        switch (lstDecks.getGameType()) {
            case CommanderGauntlet, Commander, Oathbreaker, TinyLeaders, Brawl -> { }
            default -> {
                return decks;
            }
        }
        final Iterable<DeckProxy> fit = IterableUtil.filter(decks,
                d -> CommanderBracketCalculator.getBracket(d.getDeck()) <= rule.maxBracket());
        return Iterables.isEmpty(fit) ? decks : fit;
    }

    @Override
    public boolean isGeneratedDeck() {
        return true;
    }
}
