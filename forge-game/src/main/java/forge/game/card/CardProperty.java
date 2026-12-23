package forge.game.card;

import com.google.common.collect.Iterables;
import com.google.common.collect.Lists;
import forge.StaticData;
import forge.card.CardDb;
import forge.card.CardEdition;
import forge.card.CardRarity;
import forge.card.ColorSet;
import forge.card.MagicColor;
import forge.card.mana.ManaCost;
import forge.card.mana.ManaCostShard;
import forge.game.CardTraitBase;
import forge.game.card.sticker.AppliedSticker;
import forge.game.staticability.StaticAbilityShareAttachments;
import forge.game.card.sticker.StickerKind;
import forge.game.EvenOdd;
import forge.game.Game;
import forge.game.GameEntity;
import forge.game.ability.AbilityKey;
import forge.game.ability.AbilityUtils;
import forge.game.combat.AttackRequirement;
import forge.game.combat.AttackingBand;
import forge.game.combat.Combat;
import forge.game.combat.CombatUtil;
import forge.game.keyword.KeywordInterface;
import forge.game.mana.Mana;
import forge.game.player.Player;
import forge.game.staticability.StaticAbilityCantBeBeamedUp;
import forge.game.spellability.OptionalCost;
import forge.game.spellability.SpellAbility;
import forge.game.spellability.SpellAbilityStackInstance;
import forge.game.zone.SharedPlayerZone;
import forge.game.zone.Zone;
import forge.game.zone.ZoneType;
import forge.item.IPaperCard;
import forge.item.PaperCard;
import forge.util.Expressions;
import forge.util.IterableUtil;
import forge.util.TextUtil;
import forge.util.collect.FCollection;
import forge.util.collect.FCollectionView;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.tuple.Pair;

import java.util.*;

public class CardProperty {

    /**
     * Whose a card is in zone terms - scripts write "a card in your graveyard" as YouOwn. That's its owner,
     * except that with a Graveyard Busybody out every graveyard is its controller's.
     */
    /**
     * Dandan: the players sharing the zone the card is in - a card in the shared library or graveyard is in each of
     * their libraries or graveyards, so it's "yours" and "an opponent's" alike. Null for any other zone.
     */
    private static List<Player> sharersOf(final Card card) {
        return card.getZone() instanceof SharedPlayerZone shared ? shared.getSharers() : null;
    }

    private static boolean anySharerIsOpponentOf(final List<Player> sharers, final Player p) {
        for (final Player s : sharers) {
            if (s.getOpponents().contains(p)) {
                return true;
            }
        }
        return false;
    }

    private static Player whoseZone(final Card card) {
        if (card.isInZone(ZoneType.Graveyard) && card.getGame() != null && card.getGame().getGraveyardHolder() != null) {
            return card.getGame().getGraveyardHolder();
        }
        return card.getOwner();
    }

    private static final java.util.Set<forge.game.ability.ApiType> TOKEN_MAKERS = java.util.EnumSet.of(
            forge.game.ability.ApiType.Token, forge.game.ability.ApiType.CopyPermanent, forge.game.ability.ApiType.Amass,
            forge.game.ability.ApiType.Investigate, forge.game.ability.ApiType.Incubate);

    private static boolean createsToken(final Card card) {
        final java.util.List<SpellAbility> abilities = new java.util.ArrayList<>(card.getSpellAbilities());
        for (final forge.game.trigger.Trigger t : card.getTriggers()) {
            if (t.ensureAbility() != null) {
                abilities.add(t.ensureAbility());
            }
        }
        for (final forge.game.replacement.ReplacementEffect re : card.getReplacementEffects()) {
            if (re.getOverridingAbility() != null) {
                abilities.add(re.getOverridingAbility());
            }
        }
        while (!abilities.isEmpty()) {
            final SpellAbility sa = abilities.remove(abilities.size() - 1);
            if (sa == null) {
                continue;
            }
            if (TOKEN_MAKERS.contains(sa.getApi())) {
                return true;
            }
            if (sa.getSubAbility() != null) {
                abilities.add(sa.getSubAbility());
            }
            if (sa.getAdditionalAbilityList("Choices") != null) {
                abilities.addAll(sa.getAdditionalAbilityList("Choices"));
            }
        }
        return false;
    }

    public static boolean cardHasProperty(Card card, String property, Player sourceController, Card source, CardTraitBase spellAbility) {
        // Cleaver Blow: Cleave<i>_<property> holds unless bracket set i was removed when the spell was cast
        if (property.startsWith("Cleave") && property.contains("_")) {
            final int i = Integer.parseInt(property.substring(6, property.indexOf('_')));
            if (spellAbility instanceof SpellAbility sa && sa.getRootAbility().getCleaved().contains(i)) {
                return true;
            }
            return card.hasProperty(property.substring(property.indexOf('_') + 1), sourceController, source, spellAbility);
        }
        final Game game = card.getGame();
        final Combat combat = game.getCombat();
        // lki can't be null but it does return this
        final Card lki = game.getChangeZoneLKIInfo(card);
        final Player controller = lki.getController();

        // CR 702.25b if card is phased out it will not count unless specifically asked for
        if (card.isPhasedOut()) {
            if (property.startsWith("phasedOut")) {
                property = property.substring(9);
            } else {
                return false;
            }
        }

        if (property.equals("noName")) {
            if (!card.hasNoName()) {
                return false;
            }
        } else if (property.startsWith("named")) {
            // by name can also have color names, so needs to happen before colors.
            String name = TextUtil.fastReplace(property.substring(5), ";", ","); // workaround for card name with ","
            name = TextUtil.fastReplace(name, "_", " ");
            if (!card.sharesNameWith(name)) {
                return false;
            }
        } else if (property.equals("NamedCard")) {
            boolean found = false;
            for (String name : source.getNamedCards()) {
                if (card.sharesNameWith(name)) {
                    found = true;
                    break;
                }
            }
            return found;
        } else if (property.equals("powerEqualsToughness")) {
            // Zimone's Homework: "whose power and toughness are equal"
            if (card.getNetPower() != card.getNetToughness()) {
                return false;
            }
        } else if (property.equals("CreatesToken")) {
            // The Brewing Chef: a card with an ability that creates a token - copies included, keyword ones too
            if (!createsToken(card)) {
                return false;
            }
        } else if (property.equals("Invader")) {
            // Syx, Robot Overlord: named on the source's controller's invader list
            if (sourceController == null || !sourceController.isInvader(card)) {
                return false;
            }
        } else if (property.equals("OnYourSecretList")) {
            if (sourceController == null || !sourceController.isOnSecretList(card)) {
                return false;
            }
        } else if (property.equals("YourFavorite")) {
            // The Keeper of Favorite Cards: a name on the source's controller's favorites list
            if (sourceController == null || sourceController.getFavoriteCardNames().stream().noneMatch(card::sharesNameWith)) {
                return false;
            }
        } else if (property.equals("NamedByYou")) {
            // the name the source's controller chose last
            if (sourceController == null || sourceController.getNamedCard().isEmpty() || !card.sharesNameWith(sourceController.getNamedCard())) {
                return false;
            }
        } else if (property.equals("NamedByRememberedPlayer")) {
            for (final Object o : source.getRemembered()) {
                if (o instanceof Player p) {
                    if (!card.sharesNameWith(p.getNamedCard())) {
                        return false;
                    }
                }
            }
        } else if (property.startsWith("BorderColor")) {
            // Border Guardian: the printed border, so a borderless printing is none of black/silver/white - with
            // acorn cards silver, not black (Card.bordersAs)
            final CardEdition.BorderColor printed = card.bordersAs();
            if (printed == null || !property.toUpperCase().contains(printed.toString())) {
                return false;
            }
        } else if (property.equals("Permanent")) {
            if (!card.isPermanent()) {
                return false;
            }
        } else if (property.equals("DisplacedFromLibrary")) {
            // Present Arms pushed this out of the library; a card that was always in the sideboard
            // was never part of "your original deck" and Decorated Knight can't reach it.
            if (!card.isDisplacedFromLibrary()) {
                return false;
            }
        } else if (property.equals("Decorated")) {
            // Topdeck the Halls: "premiums, promos, and cards with alternate frames or art". Foil and
            // art index come straight off the printing; promo is the edition's own type. Forge has no
            // per-printing notion of frame, so an alternate frame only counts when it also came with
            // alternate art - which in practice is nearly always true.
            final forge.item.IPaperCard dpc = card.getPaperCard();
            if (dpc == null) {
                return false;
            }
            boolean decorated = card.hasPaperFoil() || dpc.getArtIndex() > 1;
            if (!decorated) {
                final StaticData sd = StaticData.instance();
                if (sd != null && sd.getEditions() != null) {
                    final CardEdition ed = sd.getEditions().get(dpc.getEdition());
                    decorated = ed != null && ed.getType() == CardEdition.Type.PROMO;
                }
            }
            if (!decorated) {
                return false;
            }
        } else if (property.equals("Premium")) {
            // Super Secret Tech. "Premium" is the card being physically foil, which Forge already
            // tracks per printing - a deck can hold the foil version of a card and the flag rides
            // along into the game.
            if (!card.hasPaperFoil()) {
                return false;
            }
        } else if (property.equals("UniversesBeyond")) {
            // Multiversal High Council: a printing with a Universes Beyond franchise
            final String universe = card.getUniverse();
            if (universe == null || universe.equals(forge.card.PrintingTraits.MAGIC_UNIVERSE)) {
                return false;
            }
        } else if (property.equals("HasSacSelfForColorless")) {
            // Oddric, Lunar Marquis: the activated ability "Sacrifice this creature: Add {C}."
            boolean has = false;
            for (final SpellAbility sa : card.getManaAbilities()) {
                if (sa.getPayCosts() != null && sa.getPayCosts().hasOnlySpecificCostType(forge.game.cost.CostSacrifice.class)
                        && sa.getManaPart() != null && "C".equals(sa.getManaPart().getOrigProduced())) {
                    has = true;
                    break;
                }
            }
            if (!has) {
                return false;
            }
        } else if (property.equals("SilverGoldOrangeOrPurpleSymbol")) {
            if (!CardPrintings.hasSilverGoldOrangeOrPurpleSymbol(card)) {
                return false;
            }
        } else if (property.equals("HasNonKeywordAbility")) {
            // TL;DR: an ability that isn't a keyword (its own spell ability doesn't count, it's how a card is cast)
            boolean found = card.getTriggers().anyMatch(t -> t.getKeyword() == null)
                    || card.getStaticAbilities().anyMatch(st -> st.getKeyword() == null)
                    || card.getReplacementEffects().anyMatch(r -> r.getKeyword() == null);
            if (!found) {
                for (final SpellAbility sa : card.getSpellAbilities()) {
                    if (!sa.isSpell() && sa.getKeyword() == null && !sa.isLandAbility()) {
                        found = true;
                        break;
                    }
                }
            }
            if (!found) {
                return false;
            }
        } else if (property.equals("SecondSpellThisTurn")) {
            // Second City: "your second spell in a turn" - while it's being paid for, one spell has been cast before it
            if (card.getController() == null || card.getController().getSpellsCastThisTurn() != 1) {
                return false;
            }
        } else if (property.equals("HasChosenWord")) {
            // Bicycle Elemental: the chosen word in the card's name, type line or rules text, as a whole word
            if (!source.hasChosenType() || !hasWord(card, source.getChosenType())) {
                return false;
            }
        } else if (property.equals("StandardLegal")) {
            // The Pro Tour: "Standard-legal cards" - legal in the current Standard, whatever format the game is
            final forge.game.GameFormat standard = forge.game.GameFormat.currentStandard();
            if (standard == null || card.getRules() == null
                    || !standard.getLegalFrontFaceNames().contains(card.getRules().getMainPart().getName())) {
                return false;
            }
        } else if (property.equals("CorePrinting")) {
            // New Player's Journey: "a card from Foundations or a core set (including Alpha!)"
            final forge.card.CardEdition ed = forge.StaticData.instance().getEditions().get(card.getSetCode());
            if (ed == null || ed.getType() != forge.card.CardEdition.Type.CORE) {
                return false;
            }
        } else if (property.startsWith("CreatureTypeListedIn_")) {
            // Welcome to Valley's animals, Sorin's Remastered Manor's horror movie monsters: a creature type from the
            // source's comma-separated SVar
            boolean listed = false;
            for (final String type : source.getSVar(property.substring("CreatureTypeListedIn_".length())).split(",")) {
                if (card.getType().hasCreatureType(type.trim())) {
                    listed = true;
                    break;
                }
            }
            if (!listed) {
                return false;
            }
        } else if (property.equals("Nostalgic")) {
            // Treizeci, Sun of Serra: "Retro frames, legends, and artifacts are nostalgic." Legends are legendary cards
            // (user ruling 2026-10-22)
            if (!card.getType().isLegendary() && !card.isArtifact() && !card.hasRetroFrame()) {
                return false;
            }
        } else if (property.equals("BoosterFun")) {
            if (!card.isBoosterFun()) {
                return false;
            }
        } else if (property.startsWith("originallyPrintedIn_")) {
            // Delphia, Undecided: originallyPrintedIn_MBS_NPH, the sets this card's name was first printed in
            if (!CardPrintings.originallyPrintedIn(card, java.util.List.of(property.substring(20).split("_")))) {
                return false;
            }
        } else if (property.startsWith("printingFrom_")) {
            // Must Be Knights, Across the Multiverse: this card's own printing is from one of these sets
            // (printingFrom_WOT); other printings of the same card don't count
            final String set = card.getSetCode();
            if (set == null || java.util.Arrays.stream(property.substring(13).split("_")).noneMatch(set::equalsIgnoreCase)) {
                return false;
            }
        } else if (property.startsWith("releasesGE")) {
            // Lona, Tracker of the Known: printed in at least N different English releases
            if (CardPrintings.releaseCount(card) < Integer.parseInt(property.substring("releasesGE".length()))) {
                return false;
            }
        } else if (property.startsWith("backFaceType")) {
            // Phyrexian Incubator: a double-faced card whose back face has the type (backFaceTypePhyrexian)
            final String type = property.substring("backFaceType".length());
            if (!card.hasState(forge.card.CardStateName.Backside) || !card.getState(forge.card.CardStateName.Backside).getType().hasStringType(type)) {
                return false;
            }
        } else if (property.equals("Playtest")) {
            if (!card.isPlaytestCard()) {
                return false;
            }
        } else if (property.equals("ChosenUniverse")) {
            // Byode, Inverse Sun: from the Universe the source chose
            if (!source.hasChosenType() || !source.getChosenType().equals(card.getUniverse())) {
                return false;
            }
        } else if (property.equals("SecretLair")) {
            if (!card.isSecretLair()) {
                return false;
            }
        } else if (property.equals("PrintedTextActive")) {
            // R&D's Secret Lair is out, so this card plays as printed rather than as errata'd
            if (!forge.game.staticability.StaticAbilityIgnoreErrata.isActive(game)) {
                return false;
            }
        } else if (property.startsWith("PrintedBefore ")) {
            // for cards whose later printings carry the corrected text - the old copy plays as
            // printed, a modern copy does not
            if (!forge.game.staticability.StaticAbilityIgnoreErrata.printedBefore(card,
                    property.split("PrintedBefore ", 2)[1])) {
                return false;
            }
        } else if (property.equals("GraveyardCombatant")) {
            // Over My Dead Bodies: a creature card attacking or blocking from its graveyard
            if (!forge.game.GameAction.isAlsoInGraveyard(card)) {
                return false;
            }
        } else if (property.equals("inOwnersOpponentsHand")) {
            // X (Unstable): in a hand, and that hand's player is one of the card's owner's opponents
            final Zone zone = card.getZone();
            if (zone == null || !zone.is(ZoneType.Hand) || zone.getPlayer() == null
                    || !zone.getPlayer().isOpponentOf(card.getOwner())) {
                return false;
            }
        } else if (property.equals("hasFlavorText")) {
            // My First Tome asks you to say a card's flavor text, so a card without any isn't a
            // legal choice - the guess it sets up would be impossible rather than merely hard.
            // Phoebe: a stolen text box takes its flavor text along
            if (card.getFlavorText().isEmpty()) {
                return false;
            }
        } else if (property.startsWith("PrintingIs ")) {
            // a specific printing, as "SET" or "SET:collectorNumber". Misprints are printing
            // specific in a way errata isn't - only the physical copy that carries the mistake plays
            // as written, so set alone isn't always enough to pick it out.
            final String wanted = property.split("PrintingIs ", 2)[1];
            final forge.item.IPaperCard pc = card.getPaperCard();
            if (pc == null) {
                return false;
            }
            final int colon = wanted.indexOf(':');
            if (colon < 0) {
                if (!wanted.equalsIgnoreCase(pc.getEdition())) {
                    return false;
                }
            } else if (!wanted.substring(0, colon).equalsIgnoreCase(pc.getEdition())
                    || !wanted.substring(colon + 1).equalsIgnoreCase(pc.getCollectorNumber())) {
                return false;
            }
        } else if (property.startsWith("SourcePrintedBefore ")) {
            // same question asked about the card doing the checking rather than the card being
            // checked - an Aura's Enchant restriction runs against the prospective target, but it is
            // the Aura's own printing that decides whether the printed restriction applies
            if (!forge.game.staticability.StaticAbilityIgnoreErrata.printedBefore(source,
                    property.split("SourcePrintedBefore ", 2)[1])) {
                return false;
            }
        } else if (property.equals("turnedOn")) {
            if (!card.isSwitchedOn()) {
                return false;
            }
        } else if (property.equals("turnedOff")) {
            // a card with no switch is not "turned off" - only one that has one and is set to off
            if (!card.hasOnOffSwitch() || card.isSwitchedOn()) {
                return false;
            }
        } else if (property.equals("ExpansionIsChosen")) {
            if (source.getChosenExpansion().isEmpty()
                    || !source.getChosenExpansion().equalsIgnoreCase(card.getSetCode())) {
                return false;
            }
        } else if (property.startsWith("sharesWordInNameWith ")) {
            // Urza's Hot Tub: "a complete word in its name", so whole words, case-insensitively
            final String restriction = property.split("sharesWordInNameWith ", 2)[1];
            boolean found = false;
            for (final Card other : AbilityUtils.getDefinedCards(source, restriction, spellAbility)) {
                if (sharesCompleteWord(card, other)) {
                    found = true;
                    break;
                }
            }
            if (!found) {
                return false;
            }
        } else if (property.startsWith("Rarity")) {
            // Rare-B-Gone. One rarity per property (RarityRare, RarityMythicRare, ...); "rare or
            // mythic" is expressed as two comma-separated alternatives in the valid string itself.
            CardRarity rarity = card.getRarity();
            // a basic land's expansion symbol is black, so it's a common (Ineffable Blessing ruling)
            if (rarity == CardRarity.BasicLand) {
                rarity = CardRarity.Common;
            }
            if (rarity == null || !rarity.name().equalsIgnoreCase(property.substring(6))) {
                return false;
            }
        } else if (property.equals("fewerLettersInNameThanSource")) {
            // Stone-Cold Basilisk: "(Punctuation and spaces aren't letters.)" - isLetter also drops
            // digits, which is right, and counts accented letters, which the Un-set FAQ agrees with.
            if (countLetters(card.getDisplayName()) >= countLetters(source.getDisplayName())) {
                return false;
            }
        } else if (property.equals("nameStartsWithChosenLetter")) {
            // Monkey Monkey Monkey, Katerina of Myra's Marvels. Matched on the displayed name so a flavor name counts
            // as printed, the same way ChosenLetterInName does.
            final String letter = source.hasChosenType() ? source.getChosenType() : "";
            // Glurg's first letters are each of its names' (rulings)
            final List<String> names = card.hasCopiedNames() ? card.getNames() : List.of(card.getDisplayName());
            boolean starts = false;
            for (final String name : names) {
                final int initial = NameLetters.initial(name);
                starts |= !letter.isEmpty() && initial != -1 && initial == Character.toUpperCase(letter.codePointAt(0));
            }
            if (!starts) {
                return false;
            }
        } else if (property.equals("paidBite")) {
            if (!card.isOptionalCostPaid(OptionalCost.Bite)) {
                return false;
            }
        } else if (property.equals("powerLessThanSource")) {
            // Jace's Bloomburrow, as a blocker of the source
            if (card.getNetPower() >= source.getNetPower()) {
                return false;
            }
        } else if (property.startsWith("nameHasLetter_")) {
            // Georgia Technical Institute
            if (!card.getDisplayName().toUpperCase().contains(property.substring("nameHasLetter_".length()))) {
                return false;
            }
        } else if (property.equals("nameHasChosenLetter")) {
            // Gray Merchant of Alphabet: the chosen letter anywhere in the name, however many times (rulings)
            final String letter = source.hasChosenType() ? source.getChosenType() : "";
            if (letter.isEmpty() || !card.getDisplayName().toUpperCase().contains(letter.toUpperCase())) {
                return false;
            }
        } else if (property.equals("Alliterative")) {
            // Treacherous Trapezist: two or more capitalized words in the name begin with the same letter - the same
            // word twice counts, and other words don't matter (rulings). Words are what spaces separate, as for Busted!
            final java.util.Set<Character> initials = new java.util.HashSet<>();
            boolean alliterative = false;
            for (final String word : card.getDisplayName().split("\\s+")) {
                for (int i = 0; i < word.length(); i++) {
                    final char ch = word.charAt(i);
                    if (Character.isLetter(ch)) {
                        alliterative |= Character.isUpperCase(ch) && !initials.add(ch);
                        break;
                    }
                }
            }
            if (!alliterative) {
                return false;
            }
        } else if (property.equals("firstWordHasChosenLetter")) {
            // Decisions, Decisions: the chosen letter anywhere in the first word of the name as printed, stickers and
            // all (rulings) - the displayed name, so a flavor name counts as printed too
            final String letter = source.hasChosenType() ? source.getChosenType() : "";
            final String[] words = card.getDisplayName().trim().split("\\s+");
            if (letter.isEmpty() || words.length == 0 || !words[0].toUpperCase().contains(letter.toUpperCase())) {
                return false;
            }
        } else if (property.equals("nameStartsWithEitherChosenLetter")) {
            // Leading Performance: either of two chosen letters, on any of its names (rulings: a creature with
            // several names gets one counter however many of them match)
            boolean match = false;
            for (final String n : card.isCombinedWhole() ? card.getNames() : Collections.singletonList(card.getDisplayName())) {
                final int initial = NameLetters.initial(n);
                for (final String letter : new String[] {source.getChosenType(), source.getChosenType2()}) {
                    match |= initial != -1 && letter != null && !letter.isEmpty()
                            && initial == Character.toUpperCase(letter.codePointAt(0));
                }
            }
            if (!match) {
                return false;
            }
        } else if (property.startsWith("nameInitialIn ")) {
            // Main Event Horizon: "nameInitialIn A-M". An accented letter counts as its base letter; one from an
            // alphabet without A through Z is in neither half (rulings)
            final String[] range = property.substring("nameInitialIn ".length()).split("-");
            final int initial = NameLetters.latinBase(NameLetters.initial(card.getDisplayName()));
            if (initial < range[0].charAt(0) || initial > range[1].charAt(0)) {
                return false;
            }
        } else if (property.equals("HasHalfSymbol")) {
            // Fraction Jackson: "a card with a 1/2 on it". In this pool that is one of three things -
            // a half in the printed power/toughness, a half shard in the mana cost, or a 1/2 written
            // into the rules text (Assquatch, Cheap Ass, Flaccify and friends).
            if (!hasHalfSymbol(card)) {
                return false;
            }
        } else if (property.equals("Historic")) {
            if (!card.isHistoric()) {
                return false;
            }
        } else if (property.startsWith("CardUID_")) {// Protection with "doesn't remove effect"
            if (card.getId() != Integer.parseInt(property.split("CardUID_")[1])) {
                return false;
            }
        } else if (property.startsWith("ChosenCard")) {
            CardCollectionView chosen = source.getChosenCards();
            int i = chosen.indexOf(card);
            if (i == -1) {
                return false;
            }
            if (property.contains("Strict") && !chosen.get(i).equalsWithGameTimestamp(card)) {
                return false;
            }
        } else if (property.equals("nonChosenCard")) {
            if (source.hasChosenCard(card)) {
                return false;
            }
        } else if (property.startsWith("ChosenMode")) {
            if (!card.getChosenMode().equals(property.substring(10))) {
                return false;
            }
        } else if (property.equals("ChosenSector")) {
            if (!source.getChosenSector().equals(card.getSector())) {
                return false;
            }
        } else if (property.equals("DifferentSector")) {
            if (source.getSector().equals(card.getSector())) {
                return false;
            }
        } else if (property.equals("DoubleFaced")) {
            if (!card.isDoubleFaced()) {
                return false;
            }
        } else if (property.equals("FrontSide")) {
            if (card.isBackSide()) {
                return false;
            }
        } else if (property.equals("BackSide")) {
            if (!card.isBackSide()) {
                return false;
            }
        } else if (property.equals("CanTransform")) {
            if (!card.isTransformable()) {
                return false;
            }
        } else if (property.equals("Transformed")) {
            if (!card.isTransformed()) {
                return false;
            }
        } else if (property.equals("Flip")) {
            if (!card.isFlipCard()) {
                return false;
            }
        } else if (property.equals("Split")) {
            if (!card.isSplitCard()) {
                return false;
            }
        } else if (property.equals("AdventureCard")) {
            if (!card.isAdventureCard()) {
                return false;
            }
        } else if (property.equals("IsRingbearer")) {
            if (!card.isRingBearer()) {
                return false;
            }
        } else if (property.equals("SilverBordered")) {
            // "silver-bordered or acorn" (Spatula of the Ages, Ass Whuppin'). Edition type isn't enough:
            // Heroes of the Realm and the playtest cards are Type=Funny but black-bordered, and every
            // acorn set also prints tournament-legal cards, so this goes by the printing.
            if (!card.isSilverBorderedOrAcorn()) {
                return false;
            }
        } else if (property.equals("AnimatedGraveyard")) {
            if (card.getGamePieceType() != forge.card.GamePieceType.GRAVEYARD) {
                return false;
            }
        } else if (property.equals("AnimatedLibrary")) {
            if (card.getGamePieceType() != forge.card.GamePieceType.LIBRARY) {
                return false;
            }
        } else if (property.equals("OtherSideOfVolcano")) {
            // Problematic Volcano, relative to the attacker (source); the static's host is the volcano. A creature
            // with no side is on neither, so it blocks and is blocked by either (its ruling)
            if (spellAbility == null || source == null) {
                return false;
            }
            final Boolean mine = card.getVolcanoSide(spellAbility.getHostCard());
            final Boolean theirs = source.getVolcanoSide(spellAbility.getHostCard());
            if (mine == null || theirs == null || mine.equals(theirs)) {
                return false;
            }
        } else if (property.equals("MotivatedByController")) {
            if (!card.isMotivatedBy(card.getController())) {
                return false;
            }
        } else if (property.equals("MotivatedByYou")) {
            if (!card.isMotivatedBy(sourceController)) {
                return false;
            }
        } else if (property.startsWith("NamePrintedIn ")) {
            // Heroes of Kamigawa: "with a name printed in a Kamigawa expansion" - the name, in any of the sets' card lists
            final java.util.Set<String> names = new java.util.HashSet<>();
            names.add(card.getName());
            if (card.getPaperCard() != null) {
                names.add(card.getPaperCard().getName());
            }
            boolean printed = false;
            for (final String code : property.substring("NamePrintedIn ".length()).split(" ")) {
                final forge.card.CardEdition ed = forge.StaticData.instance().getEditions().get(code);
                if (ed != null && names.stream().anyMatch(n -> !ed.getCardInSet(n).isEmpty())) {
                    printed = true;
                    break;
                }
            }
            if (!printed) {
                return false;
            }
        } else if (property.equals("ModifiedFromPrinted")) {
            // Louvaq, the Aberrant: different from its printed power, toughness or abilities
            if (!card.isModifiedFromPrinted()) {
                return false;
            }
        } else if (property.equals("Haunted")) {
            // Kaya, Ghost Haunter: haunted by anything (her ruling)
            if (card.getHauntedBy().isEmpty()) {
                return false;
            }
        } else if (property.equals("TypeShowingOnSource")) {
            // Bucket List: a spell of a type showing (not yet covered) on the source's tracker list
            if (!source.hasTypeShowingOnTracker(card)) {
                return false;
            }
        } else if (property.equals("HasLegacyWord")) {
            // Inspirational Antelope: has the keyword or ability word written in the source's legacy blank
            if (source.getLegacyWord() == null || !card.hasKeywordOrAbilityWord(source.getLegacyWord())) {
                return false;
            }
        } else if (property.equals("RollsDice")) {
            // Proper Laboratory Attire: protection from die rolls
            if (!card.rollsDice()) {
                return false;
            }
        } else if (property.equals("BlackBordered")) {
            // Knight of the Kitchen Sink. The printed border, so borderless printings don't count, and acorn cards
            // are silver (Card.bordersAs)
            if (card.bordersAs() != CardEdition.BorderColor.BLACK) {
                return false;
            }
        } else if (property.equals("WhiteBordered")) {
            // Ineffable Blessing. Printed border too: Unstable's FAQ asks about full-art cards and never answers,
            // so a borderless printing is neither white- nor silver-bordered
            if (card.printedBorderColor() != CardEdition.BorderColor.WHITE) {
                return false;
            }
        } else if (property.equals("CollectorNumberEven") || property.equals("CollectorNumberOdd")) {
            final int number = card.getCollectorNumberValue();
            if (number < 0 || (number % 2 == 0) != property.endsWith("Even")) {
                return false;
            }
        } else if (property.equals("Watermarked")) {
            if (card.getWatermarks().isEmpty()) {
                return false;
            }
        } else if (property.equals("Landscape")) {
            // Convention Maro: a card printed in landscape orientation - split cards (Rooms too) other than aftermath
            // ones, and battles
            final forge.card.CardStateName right = forge.card.CardStateName.RightSplit;
            final boolean split = card.isSplitCard() && !(card.hasState(right)
                    && card.hasKeyword(forge.game.keyword.Keyword.AFTERMATH, card.getState(right)));
            if (!split && !card.isBattle()) {
                return false;
            }
        } else if (property.startsWith("DeckChoice_")) {
            // Convention Maro: an option its owner chose "as you create your deck"
            if (!forge.game.GameAction.deckChoicesOf(card).contains(property.substring("DeckChoice_".length()))) {
                return false;
            }
        } else if (property.equals("sharesWatermarkWith")) {
            // Secret Base: "a spell that shares a watermark with this land"
            final List<String> theirs = source.getWatermarks();
            if (card.getWatermarks().stream().noneMatch(w -> theirs.stream().anyMatch(w::equalsIgnoreCase))) {
                return false;
            }
        } else if (property.equals("withChosenWatermark")) {
            // Stamp of Approval: the watermark chosen on the source, by name
            if (!source.hasChosenType()) {
                return false;
            }
            final String wanted = forge.card.PrintingTraits.watermarkId(source.getChosenType());
            if (card.getWatermarks().stream().noneMatch(w -> w.equalsIgnoreCase(wanted))) {
                return false;
            }
        } else if (property.startsWith("Watermark_")) {
            // Scryfall's watermark names, e.g. Watermark_orderofthewidget (Knight of the Widget)
            final String wanted = property.substring(10);
            if (card.getWatermarks().stream().noneMatch(w -> w.equalsIgnoreCase(wanted))) {
                return false;
            }
        } else if (property.equals("everBannedOrRestricted")) {
            // Spike, Tournament Grinder: banned or restricted in a Constructed format, now or by the Unstable FAQ
            final forge.item.IPaperCard pc = card.getPaperCard();
            if (!forge.card.BannedOrRestricted.contains(card.getName())
                    && (pc == null || !forge.card.BannedOrRestricted.contains(pc.getName()))) {
                return false;
            }
        } else if (property.equals("FacingLeft")) {
            if (!"left".equals(card.getArtFacing())) {
                return false;
            }
        } else if (property.equals("FacingRight")) {
            if (!"right".equals(card.getArtFacing())) {
                return false;
            }
        } else if (property.equals("FacingUnknown")) {
            if (card.getArtFacing() != null) {
                return false;
            }
        } else if (property.equals("longestNameInHand")) {
            // Sly Spy: characters in the name, ignoring spaces (ruling), compared with the rest of the hand it's in
            Player holder = null;
            for (final Player p : game.getPlayers()) {
                if (p.getZone(ZoneType.Hand).contains(card)) {
                    holder = p;
                }
            }
            if (holder == null) {
                return false;
            }
            final int length = card.getDisplayName().replace(" ", "").length();
            for (final Card other : holder.getZone(ZoneType.Hand).getCards()) {
                if (other.getDisplayName().replace(" ", "").length() > length) {
                    return false;
                }
            }
        } else if (property.equals("OpenMouthArt")) {
            if (!card.hasOpenMouthArt()) {
                return false;
            }
        } else if (property.equals("ArtFiguresSolo")) {
            if (card.getArtFigures() != 1) {
                return false;
            }
        } else if (property.equals("ArtFiguresMultiple")) {
            if (card.getArtFigures() != 2) {
                return false;
            }
        } else if (property.equals("Combined")) {
            // Grusilda's rulings: hers, a host with augment, a melded creature, or a merged permanent
            if (!card.isCombined()) {
                return false;
            }
        } else if (property.equals("HasHat")) {
            if (!card.hasHat()) {
                return false;
            }
        } else if (property.equals("HatInArt")) {
            if (!card.isWearingHatInArt()) {
                return false;
            }
        } else if (property.startsWith("hasNumeral_")) {
            // hasNumeral_<digit or SVar> (Baron Von Count's indicated numeral)
            final int n = AbilityUtils.calculateAmount(source, property.substring("hasNumeral_".length()), spellAbility);
            if (n < 0 || n > 9 || !CardFactoryUtil.hasNumeral(card, Character.forDigit(n, 10))) {
                return false;
            }
        } else if (property.equals("IsDie")) {
            if (!card.isDie()) {
                return false;
            }
        } else if (property.startsWith("NameInitialOf ")) {
            // Stet: its name begins with the same letter as the defined card's (nothing nameless does)
            boolean same = false;
            for (final Card r : AbilityUtils.getDefinedCards(source, property.substring("NameInitialOf ".length()), spellAbility)) {
                same |= NameLetters.sameInitial(card.getDisplayName(), game.getCardState(r).getDisplayName());
            }
            if (!same) {
                return false;
            }
        } else if (property.equals("NameInitialOfSourceNameSticker")) {
            // Knight in _____ Armor: its name starts with the same letter as a name sticker on the source
            final int initial = NameLetters.initial(card.getDisplayName());
            boolean same = false;
            for (final AppliedSticker s : source.getStickers()) {
                same |= initial != -1 && s.getKind() == StickerKind.NAME
                        && initial == NameLetters.initial(s.getSticker().getWord());
            }
            if (!same) {
                return false;
            }
        } else if (property.startsWith("KnownArtObject_")) {
            // Scryfall Tagger's tag of that name (or under it) on the art - Pinkie Pie's smile, Fluttershy's tail
            if (!card.hasKnownArtObject(property.substring("KnownArtObject_".length()))) {
                return false;
            }
        } else if (property.equals("ArtHasChosenObject")) {
            if (!source.hasChosenType() || !card.hasKnownArtObject(source.getChosenType())) {
                return false;
            }
        } else if (property.equals("HasChosenCharacter")) {
            if (!source.hasChosenType() || !card.hasKnownCharacter(source.getChosenType())) {
                return false;
            }
        } else if (property.equals("KnownFourLegs")) {
            if (!card.hasKnownFourLegs()) {
                return false;
            }
        } else if (property.equals("HotInArt")) {
            if (!card.hasKnownHotInArt()) {
                return false;
            }
        } else if (property.equals("KnownSquirrelInArt")) {
            if (!card.hasKnownSquirrelInArt()) {
                return false;
            }
        } else if (property.equals("YourselfAsACard")) {
            // Form of the Approach of the Second Sun: the card the source's controller has become
            if (card.getGamePieceType() != forge.card.GamePieceType.PERSON || !card.getOwner().equals(sourceController)) {
                return false;
            }
        } else if (property.equals("OnYourHead")) {
            // the cards above you in your library while you're a card in it
            final Card self = forge.game.HeadBalance.personCard(sourceController);
            if (self == null || !card.isInZone(ZoneType.Library) || !card.getOwner().equals(sourceController)) {
                return false;
            }
            final CardCollectionView lib = sourceController.getCardsIn(ZoneType.Library);
            if (lib.indexOf(card) >= lib.indexOf(self)) {
                return false;
            }
        } else if (property.equals("KnownArtifactCreatureInArt")) {
            if (!card.hasKnownArtifactCreatureInArt()) {
                return false;
            }
        } else if (property.equals("ArtUntagged")) {
            // Acornelia asks about these: no Tagger tags at all, so a missing squirrel tag proves nothing
            if (!card.isArtUntagged()) {
                return false;
            }
        } else if (property.equals("KnownTreeInArt")) {
            // tagged by Scryfall Tagger; an untagged art may still have one, so scripts ask about the rest
            if (!card.hasKnownTreeInArt()) {
                return false;
            }
        } else if (property.equals("InLatestWinningDeck")) {
            // Metagamer: shares a name with a card in the latest Pro Tour's winning deck
            if (!forge.card.WinningDeck.contains(card.getName())) {
                return false;
            }
        } else if (property.equals("KnownMoonInArt")) {
            if (!card.hasKnownMoonInArt()) {
                return false;
            }
        } else if (property.equals("ArtFiguresUnknown")) {
            if (card.getArtFigures() != 0) {
                return false;
            }
        } else if (property.equals("ControlledByAI")) {
            // for honor-system facts the AI can't check for itself (art menace)
            if (card.getController() == null || !card.getController().isAI()) {
                return false;
            }
        } else if (property.equals("alphabeticallyFirstNonLand")) {
            // Zzzyxas's Abyss. Ties are intentional - every permanent sharing that name qualifies.
            // Compared on the displayed name so a flavor name sorts as printed.
            String first = null;
            for (final Card p : game.getCardsIn(ZoneType.Battlefield)) {
                if (p.isLand()) {
                    continue;
                }
                final String n = p.getDisplayName();
                if (n == null || n.isEmpty()) {
                    continue;
                }
                if (first == null || n.compareToIgnoreCase(first) < 0) {
                    first = n;
                }
            }
            if (first == null || !first.equalsIgnoreCase(card.getDisplayName())) {
                return false;
            }
        } else if (property.equals("textHasChosenWord")) {
            // Tainted Monkey - the chosen word rides in ChosenType, and only whole words count, so
            // choosing "ape" doesn't hit "Shapeshifter"
            if (!source.hasChosenType()) {
                return false;
            }
            final String word = source.getChosenType().toLowerCase().trim();
            // read the text box as printed, not the stored Oracle field - that field lags behind
            // retemplating ("this creature" vs the card's own name) on plenty of cards. Flavor text
            // is part of the text box too, so a word printed only there still counts.
            final String text = (card.getAbilityText() + " " + card.getTextBoxContents()).toLowerCase();
            if (word.isEmpty() || !java.util.regex.Pattern.compile("\\b" + java.util.regex.Pattern.quote(word) + "\\b")
                    .matcher(text).find()) {
                return false;
            }
        } else if (property.equals("rulesTextHasChosenWord")) {
            // Nocturno of Myra's Marvels: the chosen word, exactly - "attacks" isn't "attack" (rulings) - in the rules
            // text, read as Kindly Cognician reads it below (no reminder text, name or flavor text)
            final String word = source.hasChosenType() ? source.getChosenType().trim() : "";
            String rules = card.getTextBoxOracle().replace("\\n", "\n").replaceAll("\\([^)]*\\)", " ");
            if (!card.getName().isEmpty()) {
                rules = rules.replace(card.getName(), " ");
            }
            if (word.isEmpty() || !java.util.regex.Pattern.compile("\\b" + java.util.regex.Pattern.quote(word) + "\\b",
                    java.util.regex.Pattern.CASE_INSENSITIVE).matcher(rules).find()) {
                return false;
            }
        } else if (property.equals("rulesTextOrTypeHasChosenWord")) {
            // Third Stage of Magic Design: the chosen word in its rules text or type line
            if (!source.hasChosenType() || !rulesTextOrTypeHasWord(card, source.getChosenType())) {
                return false;
            }
        } else if (property.startsWith("rulesTextHasWord_")) {
            // Kindly Cognician: the word or its plural in the rules text. Reminder text, the name, the type
            // line and flavor text don't count (Unstable ruling), and whole words only - "nonartifact" isn't it
            final String word = property.substring("rulesTextHasWord_".length());
            String rules = card.getTextBoxOracle().replace("\\n", "\n")
                    .replaceAll("\\([^)]*\\)", " ");
            if (!card.getName().isEmpty()) {
                rules = rules.replace(card.getName(), " ");
            }
            if (!java.util.regex.Pattern.compile("\\b" + java.util.regex.Pattern.quote(word) + "(?:e?s)?\\b",
                    java.util.regex.Pattern.CASE_INSENSITIVE).matcher(rules).find()) {
                return false;
            }
        } else if (property.startsWith("artIsBy ")) {
            // Very Cryptic Command: "If that card's art is by Wayne England" - one of the printing's credited artists
            if (!ArtistCredit.credits(card.getArtist(), property.substring("artIsBy ".length()).trim())) {
                return false;
            }
        } else if (property.equals("ArtistIsChosen")) {
            if (!source.hasChosenArtist()) {
                return false;
            }
            // a combined (augmented) creature has the artists of every card in it (augment ruling)
            boolean byThem = ArtistCredit.credits(card.getArtist(), source.getChosenArtist());
            if (card.hasMergedCard()) {
                for (final Card m : card.getMergedCards()) {
                    byThem |= ArtistCredit.credits(m.getArtist(), source.getChosenArtist());
                }
            }
            if (!byThem) {
                return false;
            }
        } else if (property.equals("IsTriggerRemembered")) {
            boolean found = false;
            for (Object o : spellAbility.getTriggerRemembered()) {
                if (o instanceof Card) {
                    Card trigRem = (Card) o;
                    if (trigRem.equalsWithGameTimestamp(card)) {
                        found = true;
                        break;
                    }
                }
            }
            if (!found) {
                return false;
            }
        } else if (property.startsWith("YouCtrl")) {
            final List<Player> sharers = sharersOf(card);
            if (sharers != null ? !sharers.contains(sourceController) : !controller.equals(sourceController)) {
                return false;
            }
        } else if (property.startsWith("YourTeamCtrl")) {
            if (controller.getTeam() != sourceController.getTeam()) {
                return false;
            }
        } else if (property.startsWith("YouDontCtrl")) {
            final List<Player> sharers = sharersOf(card);
            if (sharers != null ? sharers.contains(sourceController) : controller.equals(sourceController)) {
                return false;
            }
        } else if (property.startsWith("OppCtrl")) {
            final List<Player> sharers = sharersOf(card);
            if (sharers != null ? !anySharerIsOpponentOf(sharers, sourceController) : !controller.getOpponents().contains(sourceController)) {
                return false;
            }
        } else if (property.startsWith("ChosenCtrl")) {
            if (!controller.equals(source.getChosenPlayer())) {
                return false;
            }
        } else if (property.startsWith("DefenderCtrl")) {
            if (!game.getPhaseHandler().inCombat()) {
                return false;
            }
            if (property.endsWith("ForRemembered")) {
                if (!source.hasRemembered()) {
                    return false;
                }
                if (combat.getDefendingPlayerRelatedTo((Card) source.getFirstRemembered()) != controller) {
                    return false;
                }
            } else {
                if (combat.getDefendingPlayerRelatedTo(source) != controller) {
                    return false;
                }
            }
        } else if (property.startsWith("OppProtect")) {
            if (card.getProtectingPlayer() == null
                    || !sourceController.getOpponents().contains(card.getProtectingPlayer())) {
                return false;
            }
        } else if (property.startsWith("ProtectedBy")) {
            if (card.getProtectingPlayer() == null) {
                return false;
            }
            final List<Player> lp = AbilityUtils.getDefinedPlayers(source, property.substring(12), spellAbility);
            if (!lp.contains(card.getProtectingPlayer())) {
                return false;
            }
        } else if (property.equals("Defending")) {
            if (game.getCombat() == null || !game.getCombat().getAttackersAndDefenders().values().contains(card)) {
                return false;
            }
        } else if (property.startsWith("DefendingPlayer")) {
            Player p = property.endsWith("Ctrl") ? controller : card.getOwner();
            if (!game.getPhaseHandler().inCombat()) {
                return false;
            }
            if (!combat.isPlayerAttacked(p)) {
                return false;
            }
        } else if (property.startsWith("EnchantedPlayer")) {
            Player p = property.endsWith("Ctrl") ? controller : card.getOwner();
            final Object o = source.getEntityAttachedTo();
            if (o instanceof Player) {
                if (!p.equals(o)) {
                    return false;
                }
            } else { // source not enchanting a player
                return false;
            }
        } else if (property.startsWith("EnchantedController")) {
            Player p = property.endsWith("Ctrl") ? controller : card.getOwner();
            final Object o = source.getEntityAttachedTo();
            if (o instanceof Card) {
                if (!p.equals(((Card) o).getController())) {
                    return false;
                }
            } else { // source not enchanting a card
                return false;
            }
        } else if (property.startsWith("RememberedPlayer")) {
            Player p = property.endsWith("Ctrl") ? controller : card.getOwner();
            if (!source.hasRemembered()) {
                final Card newCard = game.getCardState(source);
                if (!newCard.isRemembered(p)) {
                    return false;
                }
            }

            if (!source.isRemembered(p)) {
                return false;
            }
        } else if (property.equals("targetedBy")) {
            if (!(spellAbility instanceof SpellAbility sa)) {
                return false;
            }
            if (!sa.getRootAbility().isTargeting(card)) {
                return false;
            }
        } else if (property.equals("TargetedPlayerCtrl")) {
            if (!AbilityUtils.getDefinedPlayers(source, "TargetedPlayer", spellAbility).contains(controller)) {
                return false;
            }
        } else if (property.equals("TargetedPlayerTeamCtrl")) {
            boolean onTeam = false;
            for (final Player p : AbilityUtils.getDefinedPlayers(source, "TargetedPlayer", spellAbility)) {
                if (controller.sameTeam(p)) {
                    onTeam = true;
                    break;
                }
            }
            if (!onTeam) {
                return false;
            }
        } else if (property.startsWith("ActivePlayerCtrl")) {
            if (!game.getPhaseHandler().isPlayerTurn(controller)) {
                return false;
            }
        } else if (property.startsWith("YouOwn")) {
            final List<Player> sharers = sharersOf(card);
            if (sharers != null ? !sharers.contains(sourceController) : !whoseZone(card).equals(sourceController)) {
                return false;
            }
        } else if (property.startsWith("YouDontOwn")) {
            final List<Player> sharers = sharersOf(card);
            if (sharers != null ? sharers.contains(sourceController) : whoseZone(card).equals(sourceController)) {
                return false;
            }
        } else if (property.startsWith("OppOwn")) {
            final List<Player> sharers = sharersOf(card);
            if (sharers != null ? !anySharerIsOpponentOf(sharers, sourceController) : !whoseZone(card).getOpponents().contains(sourceController)) {
                return false;
            }
        } else if (property.equals("TargetedPlayerOwn")) {
            final List<Player> owners = sharersOf(card) != null ? sharersOf(card) : List.of(whoseZone(card));
            if (Collections.disjoint(AbilityUtils.getDefinedPlayers(source, "TargetedPlayer", spellAbility), owners)) {
                return false;
            }
        } else if (property.startsWith("OwnedBy") && sharersOf(card) != null) {
            final String valid = property.substring(8);
            boolean any = false;
            for (final Player s : sharersOf(card)) {
                any |= s.isValid(valid, sourceController, source, spellAbility)
                        || AbilityUtils.getDefinedPlayers(source, valid, spellAbility).contains(s);
            }
            if (!any) {
                return false;
            }
        } else if (property.startsWith("OwnedBy")) {
            final String valid = property.substring(8);
            final Player owner = whoseZone(card);
            if (!owner.isValid(valid, sourceController, source, spellAbility)) {
                final List<Player> lp = AbilityUtils.getDefinedPlayers(source, valid, spellAbility);
                if (!lp.contains(owner)) {
                    return false;
                }
            }
        } else if (property.startsWith("ControlledBy")) {
            final String valid = property.substring(13);
            if (!controller.isValid(valid, sourceController, source, spellAbility)) {
                final List<Player> lp = AbilityUtils.getDefinedPlayers(source, valid, spellAbility);
                if (!lp.contains(controller)) {
                    return false;
                }
            }
        } else if (property.startsWith("OwnerDoesntControl")) {
            if (card.getOwner().equals(controller)) {
                return false;
            }
        } else if (property.startsWith("ControllerControls")) {
            final String type = property.substring(18);
            if (type.startsWith("More")) {
                String realType = type.split("More")[1];
                CardCollectionView cards = CardLists.getType(controller.getCardsIn(ZoneType.Battlefield), realType);
                CardCollectionView yours = CardLists.getType(sourceController.getCardsIn(ZoneType.Battlefield), realType);
                if (cards.size() <= yours.size()) {
                    return false;
                }
            } else if (type.startsWith("AtLeastAsMany")) {
                String realType = type.split("AtLeastAsMany")[1];
                CardCollectionView cards = CardLists.getType(controller.getCardsIn(ZoneType.Battlefield), realType);
                CardCollectionView yours = CardLists.getType(sourceController.getCardsIn(ZoneType.Battlefield), realType);
                if (cards.size() < yours.size()) {
                    return false;
                }
            } else {
                final CardCollectionView cards = controller.getCardsIn(ZoneType.Battlefield);
                if (type.contains("_")) {
                    final String[] parts = type.split("_", 2);
                    CardCollectionView found = CardLists.getType(cards, parts[0]);
                    final int num = AbilityUtils.calculateAmount(card, parts[1].substring(2), spellAbility);
                    if (!Expressions.compare(found.size(), parts[1].substring(0, 2), num)) {
                        return false;
                    }
                } else if (CardLists.getType(cards, type).isEmpty()) {
                    return false;
                }
            }
        } else if (property.startsWith("StrictlyOther")) {
            if (card.equalsWithGameTimestamp(source)) {
                return false;
            }
        } else if (property.startsWith("Other")) {
            if (card.equals(source)) {
                return false;
            }
        } else if (property.startsWith("StrictlySelf")) {
            if (!card.equalsWithGameTimestamp(source)) {
                return false;
            }
        } else if (property.startsWith("Self")) {
            if (!card.equals(source)) {
                return false;
            }
        } else if (property.startsWith("ExiledByYou")) {
            if (card.getExiledBy() == null) {
                return false;
            }
            if (!card.getExiledBy().equals(sourceController)) {
                return false;
            }
        } else if (property.startsWith("ExiledWithSourceLKI")) {
            List<Card> exiled = card.getZone().getCardsAddedThisTurn(null);
            exiled.sort(CardPredicates.compareByGameTimestamp());
            int idx = exiled.lastIndexOf(card);
            if (idx == -1) {
                return false;
            }
            Card lkiExiled = exiled.get(idx);

            if (lkiExiled.getExiledWith() == null) {
                return false;
            }

            Card host = source;
            //Static Abilities doesn't have spellAbility or OriginalHost
            if (spellAbility != null) {
                host = spellAbility.getOriginalHost();
                if (host == null) {
                    host = spellAbility.getHostCard();
                }
            }
            if (!lkiExiled.getExiledWith().equalsWithGameTimestamp(host)) {
                return false;
            }
        } else if (property.startsWith("ExiledWithSource")) {
            if (card.getExiledWith() == null) {
                return false;
            }

            Card host = source;
            //Static Abilities doesn't have spellAbility or OriginalHost
            if (spellAbility != null) {
                host = spellAbility.getOriginalHost();
                if (host == null) {
                    host = spellAbility.getHostCard();
                }
            }
            if (!source.hasExiledCard(card) || !card.getExiledWith().equalsWithGameTimestamp(host)) {
                return false;
            }
        } else if (property.equals("ExiledWithEffectSource")) {
            if (card.getExiledWith() == null) {
                return false;
            }
            if (!card.getExiledWith().equalsWithGameTimestamp(source.getEffectSource())) {
                return false;
            }
        } else if (property.equals("EncodedWithSource")) {
            if (!card.getEncodedCards().contains(source)) {
                return false;
            }
        } else if (property.equals("EffectSource")) {
            if (!source.isImmutable()) {
                return false;
            }

            if (!card.equals(source.getEffectSource())) {
                return false;
            }
        } else if (property.equals("CanBeSacrificedBy") && spellAbility instanceof SpellAbility) {
            // used for Emerge and Offering, these are SpellCost, not effect
            if (!card.canBeSacrificedBy((SpellAbility) spellAbility, false)) {
                return false;
            }
        } else if (property.equals("Attached")) {
            if (!source.hasCardAttachment(card)) {
                return false;
            }
        } else if (property.startsWith("AttachedTo")) {
            final String restriction = property.split("AttachedTo ")[1];

            if (!card.isAttachedToEntity()) {
                return false;
            }

            if (!card.getEntityAttachedTo().isValid(restriction, sourceController, source, spellAbility)) {
                // only few cases need players
                if (!(restriction.contains("Player") ? AbilityUtils.getDefinedPlayers(source, restriction, spellAbility) : AbilityUtils.getDefinedCards(source, restriction, spellAbility)).contains(card.getEntityAttachedTo())) {
                    return false;
                }
            }
        } else if (property.equals("NameNotEnchantingEnchantedPlayer")) {
            Player enchantedPlayer = source.getPlayerAttachedTo();
            if (enchantedPlayer == null || enchantedPlayer.isEnchantedBy(card.getName())) {
                return false;
            }
        } else if (property.startsWith("EnchantedBy")) {
            if (property.equals("EnchantedBy")) {
                if (!card.isEnchantedBy(source) && !card.equals(source.getEntityAttachedTo())
                        && !StaticAbilityShareAttachments.affectsAsAttached(card, source)) {
                    return false;
                }
            } else {
                final String restriction = property.split("EnchantedBy ")[1];
                switch (restriction) {
                    case "Imprinted":
                        for (final Card c : source.getImprintedCards()) {
                            if (!card.isEnchantedBy(c) && !card.equals(c.getEntityAttachedTo())) {
                                return false;
                            }
                        }
                        break;
                    case "Targeted":
                        for (final Card c : AbilityUtils.getDefinedCards(source, "Targeted", spellAbility)) {
                            if (!card.isEnchantedBy(c) && !card.equals(c.getEntityAttachedTo())) {
                                return false;
                            }
                        }
                        break;
                    default:  // EnchantedBy Aura.Other
                        for (final Card aura : card.getEnchantedBy()) {
                            if (aura.isValid(restriction, sourceController, source, spellAbility)) {
                                return true;
                            }
                        }
                        return false;
                }
            }
        } else if (property.startsWith("Enchanted")) {
            if (!source.equals(card.getEntityAttachedTo())) {
                return false;
            }
        } else if (property.startsWith("CanEnchant")) {
            final String restriction = property.substring(10);
            if (restriction.equals("EquippedBy")) {
                if (!source.isEquipping() || !source.getEquipping().canBeAttached(card, null)) return false;
            }
            if (restriction.equals("Remembered")) {
                for (final Object rem : source.getRemembered()) {
                    if (!(rem instanceof Card) || !((Card) rem).canBeAttached(card, null))
                        return false;
                }
            } else if (restriction.equals("Source")) {
                if (!source.canBeAttached(card, null)) return false;
            }
        } else if (property.startsWith("CanBeEnchantedBy")) {
            if (property.substring(16).equals("Targeted")) {
                for (final Card c : AbilityUtils.getDefinedCards(source, "Targeted", spellAbility)) {
                    if (!card.canBeAttached(c, null)) {
                        return false;
                    }
                }
            } else {
                if (!card.canBeAttached(source, null)) {
                    return false;
                }
            }
        } else if (property.startsWith("EquippedBy") || property.startsWith("AttachedBy")) {
            String prop = property.substring(10);
            if (!StringUtils.isBlank(prop)) {
                boolean found = false;
                for (final Card c : AbilityUtils.getDefinedCards(source, prop, spellAbility)) {
                    if (card.hasCardAttachment(c) || StaticAbilityShareAttachments.affectsAsAttached(card, c)) {
                        found = true;
                        break;
                    }
                }
                if (!found) {
                    return false;
                }
            } else if (!card.hasCardAttachment(source) && !StaticAbilityShareAttachments.affectsAsAttached(card, source)) {
                return false;
            }
        } else if (property.startsWith("FortifiedBy")) {
            if (!card.hasCardAttachment(source)) {
                return false;
            }
        } else if (property.startsWith("CanBeAttachedBy")) {
            if (!card.canBeAttached(source, null)) {
                return false;
            }
        } else if (property.startsWith("CanBeTargetedBy")) {
            final String def = property.substring(15);
            SpellAbility targetingSA = AbilityUtils.getDefinedSpellAbilities(source, def, spellAbility).get(0);
            while (targetingSA != null) {
                if (targetingSA.usesTargeting() && !targetingSA.canTarget(card)) {
                    return false;
                }
                targetingSA = targetingSA.getSubAbility();
            }
        } else if (property.startsWith("HauntedBy")) {
            if (!card.isHauntedBy(source)) {
                return false;
            }
        } else if (property.startsWith("notTributed")) {
            if (card.isTributed()) {
                return false;
            }
        } else if (property.startsWith("madness")) {
            if (!card.isMadness()) {
                return false;
            }
        } else if (property.startsWith("Paired")) {
            if (!card.isPaired()) {
                return false;
            }
            if (property.endsWith("With") && card.getPairedWith() != source) {
                return false;
            }
        } else if (property.startsWith("Above")) { // "Are Above" Source
            final CardCollectionView cards = card.getOwner().getZone(ZoneType.Graveyard).getCards();
            if (cards.indexOf(source) >= cards.indexOf(card)) {
                return false;
            }
        } else if (property.startsWith("DirectlyAbove")) { // "Are Directly Above" Source
            final CardCollectionView cards = card.getOwner().getZone(ZoneType.Graveyard).getCards();
            if (cards.indexOf(card) - cards.indexOf(source) != 1) {
                return false;
            }
        } else if (property.startsWith("TopGraveyardCreature")) {
            CardCollection cards = CardLists.filter(card.getOwner().getZone(ZoneType.Graveyard).getCards(), CardPredicates.CREATURES);
            Collections.reverse(cards);
            if (cards.isEmpty() || !card.equals(cards.get(0))) {
                return false;
            }
        } else if (property.startsWith("TopGraveyard")) {
            final CardCollection cards = new CardCollection(card.getOwner().getZone(ZoneType.Graveyard).getCards());
            Collections.reverse(cards);
            if (property.substring(12).matches("[0-9][0-9]?")) {
                int n = Integer.parseInt(property.substring(12));
                int num = Math.min(n, cards.size());
                final CardCollection newlist = new CardCollection();
                for (int i = 0; i < num; i++) {
                    newlist.add(cards.get(i));
                }
                if (cards.isEmpty() || !newlist.contains(card)) {
                    return false;
                }
            } else {
                if (cards.isEmpty() || !card.equals(cards.get(0))) {
                    return false;
                }
            }
        } else if (property.startsWith("BottomGraveyard")) {
            final CardCollectionView cards = card.getOwner().getZone(ZoneType.Graveyard).getCards();
            if (cards.isEmpty() || !card.equals(cards.get(0))) {
                return false;
            }
        } else if (property.equals("TopOfItsLibrary")) {
            // Split Screen: "your libraries' top cards" - the top of whichever library it's in
            final Zone z = card.getZone();
            if (z == null || !z.is(ZoneType.Library) || z.isEmpty() || z.get(0) != card) {
                return false;
            }
        } else if (property.startsWith("TopLibrary") || property.startsWith("BottomLibrary")) {
            // with several libraries (Split Screen), the one chosen for this
            CardCollectionView cards = forge.game.player.Libraries.cardsFor(card.getOwner(), source);
            if (!property.equals("TopLibrary")) {
                if (property.contains("_")) cards = CardLists.getValidCards(cards, property.split("_")[1],
                        sourceController, source, spellAbility);
                if (property.startsWith("Bottom")) {
                    cards = new CardCollection(cards);
                    Collections.reverse((CardCollection) cards);
                }
            }
            if (cards.isEmpty() || !card.equals(cards.get(0))) return false;
        } else if (property.startsWith("Cloned")) {
            if (card.getCloneOrigin() == null || !card.getCloneOrigin().equals(source)) {
                return false;
            }
        } else if (property.startsWith("SharesCMCWith")) {
            if (property.equals("SharesCMCWith")) {
                if (!card.sharesCMCWith(source)) {
                    return false;
                }
            } else {
                final String restriction = property.split("SharesCMCWith ")[1];
                CardCollection list = AbilityUtils.getDefinedCards(source, restriction, spellAbility);
                return list.anyMatch(CardPredicates.sharesCMCWith(card));
            }
        } else if (property.startsWith("SharesColorWith")) {
            // if card is colorless, it can't share colors
            if (card.isColorless()) {
                return false;
            }
            if (property.equals("SharesColorWith")) {
                if (!card.sharesColorWith(source)) {
                    return false;
                }
            } else {
                // Special case to prevent list from comparing with itself
                if (property.startsWith("SharesColorWithOther")) {
                    final String restriction = property.split("SharesColorWithOther ")[1];
                    CardCollection list = AbilityUtils.getDefinedCards(source, restriction, spellAbility);
                    list.remove(card);
                    return list.anyMatch(CardPredicates.sharesColorWith(card));
                }

                final String restriction = property.split("SharesColorWith ")[1];
                switch (restriction) {
                    case "MostProminentColor":
                        byte mask = CardFactoryUtil.getMostProminentColors(game.getCardsIn(ZoneType.Battlefield));
                        if (!card.getColor().hasAnyColor(mask))
                            return false;
                        break;
                    case "LastCastThisTurn":
                        final List<Card> c = game.getStack().getSpellCardsCastThisTurn();
                        if (c.isEmpty() || !card.sharesColorWith(c.get(c.size() - 1))) {
                            return false;
                        }
                        break;
                    case "ActivationColor":
                        SpellAbilityStackInstance castSA = game.getStack().getInstanceMatchingSpellAbilityID((SpellAbility) spellAbility);
                        if (castSA == null) {
                            return false;
                        }
                        List<Mana> payingMana = castSA.getSpellAbility().getPayingMana();
                        // even if the cost was raised, we only care about mana from activation part
                        // since this can only be 1 currently with Protective Sphere, let's just assume it's the first shard spent for easy handling
                        if (payingMana.isEmpty() || !card.getColor().hasAnyColor(payingMana.get(0).getColor())) {
                            return false;
                        }
                        break;
                    case "TriggeredProduced":
                        final SpellAbility root = ((SpellAbility) spellAbility).getRootAbility();
                        final Object prod = (Object) root.getTriggeringObject(AbilityKey.Produced);
                        if (!(prod instanceof String)) return false;
                        String produced = (String) prod;
                        ColorSet cs = ColorSet.fromNames(produced.split(" "));
                        if (!card.getColor().hasAnyColor(cs.getColor())) return false;
                        break;
                    default:
                        if (!AbilityUtils.getDefinedCards(source, restriction, spellAbility).anyMatch(CardPredicates.sharesColorWith(card))) {
                            return false;
                        }
                        break;
                }
            }
        } else if (property.startsWith("MostProminentColor")) {
            // MostProminentColor <color>
            // e.g. MostProminentColor black
            String[] props = property.split(" ");
            if (props.length == 1) {
                System.out.println("WARNING! Using MostProminentColor property without a color.");
                return false;
            }
            String color = props[1];

            byte mostProm = CardFactoryUtil.getMostProminentColors(game.getCardsIn(ZoneType.Battlefield));
            return ColorSet.fromMask(mostProm).hasAnyColor(MagicColor.fromName(color));
        } else if (property.startsWith("MostProminentCreatureTypeInLibrary")) {
            final CardCollectionView list = sourceController.getCardsIn(ZoneType.Library);
            for (String s : CardFactoryUtil.getMostProminentCreatureType(list)) {
                if (!card.getType().hasCreatureType(s)) {
                    return false;
                }
            }
        } else if (property.startsWith("sharesArtistWith")) {
            // Erase (Not the Urza's Legacy One): two white permanents "that share an artist". With
            // no restriction this compares against the source, otherwise against any other card
            // matching the restriction, which is how a card checks for a partner sharing its art.
            final String selfArtist = card.getArtist();
            if (selfArtist.isEmpty()) {
                return false;
            }
            if (property.equals("sharesArtistWith")) {
                if (!selfArtist.equalsIgnoreCase(source.getArtist())) {
                    return false;
                }
            } else {
                final String restriction = property.split(" ", 2)[1];
                // "Other" means another permanent of the same controller that also matches the
                // restriction, so two of them share an artist. It's spelled out this way because a
                // valid string splits on + at every level - a nested +YouCtrl would leak out of the
                // restriction and be applied to something else entirely
                final boolean sameController = property.startsWith("sharesArtistWithOther");
                if (sameController && !card.isValid(restriction, sourceController, source, spellAbility)) {
                    return false;
                }
                boolean found = false;
                for (final Card other : game.getCardsIn(ZoneType.Battlefield)) {
                    if (other.equals(card) || !other.isValid(restriction, sourceController, source, spellAbility)) {
                        continue;
                    }
                    if (sameController && !other.getController().equals(card.getController())) {
                        continue;
                    }
                    if (selfArtist.equalsIgnoreCase(other.getArtist())) {
                        found = true;
                        break;
                    }
                }
                if (!found) {
                    return false;
                }
            }
        } else if (property.startsWith("hasNewCreatureType_")) {
            // The Lorwyn Lizard: one of the listed types that no permanent you control has yet
            final CardCollectionView yours = sourceController.getCardsIn(ZoneType.Battlefield);
            for (final String type : property.substring("hasNewCreatureType_".length()).split("_")) {
                if (card.getType().hasCreatureType(type) && !yours.anyMatch(c -> c.getType().hasCreatureType(type))) {
                    return true;
                }
            }
            return false;
        } else if (property.startsWith("sharesCreatureTypeWith")) {
            if (property.equals("sharesCreatureTypeWith")) {
                if (!card.sharesCreatureTypeWith(source)) {
                    return false;
                }
            } else {
                final String restriction = property.split(" ", 2)[1];
                switch (restriction) {
                    case "Commander":
                        final List<Card> cmdrs = sourceController.getCommanders();
                        for (Card cmdr : cmdrs) {
                            cmdr = game.getCardState(cmdr);
                            // if your commander is in a hidden zone or phased out
                            // it's considered to have no creature types
                            if (cmdr.getZone().getZoneType().isHidden() || cmdr.isPhasedOut()) {
                                continue;
                            }
                            if (card.sharesCreatureTypeWith(cmdr)) {
                                return true;
                            }
                        }
                        return false;
                    default:
                        CardCollection def = AbilityUtils.getDefinedCards(source, restriction, spellAbility);
                        if (property.contains("WithAll")) {
                            if (!def.allMatch(CardPredicates.sharesCreatureTypeWith(card))) {
                                return false;
                            }  
                        } else if (!def.anyMatch(CardPredicates.sharesCreatureTypeWith(card))) {
                            return false;
                        }
                        break;
                }
            }
        } else if (property.startsWith("sharesCardTypeWith")) {
            if (property.equals("sharesCardTypeWith")) {
                if (!card.sharesCardTypeWith(source)) {
                    return false;
                }
            } else {
                // Special case to prevent list from comparing with itself
                if (property.startsWith("sharesCardTypeWithOther")) {
                    final String restriction = property.split("sharesCardTypeWithOther ")[1];
                    CardCollection list = AbilityUtils.getDefinedCards(source, restriction, spellAbility);
                    list.remove(card);
                    return IterableUtil.any(list, CardPredicates.sharesCardTypeWith(card));
                }

                final String restriction = property.split("sharesCardTypeWith ")[1];
                switch (restriction) {
                    case "Imprinted":
                        if (!source.hasImprintedCard() || !card.sharesCardTypeWith(Iterables.getFirst(source.getImprintedCards(), null))) {
                            return false;
                        }
                        break;
                    case "EachTopLibrary":
                        final CardCollection cards = new CardCollection();
                        for (Player p : game.getPlayers()) {
                            final Card top = p.getCardsIn(ZoneType.Library).get(0);
                            cards.add(top);
                        }
                        for (Card c : cards) {
                            if (card.sharesCardTypeWith(c)) {
                                return true;
                            }
                        }
                        return false;
                    default:
                        if (!AbilityUtils.getDefinedCards(source, restriction, spellAbility).anyMatch(CardPredicates.sharesCardTypeWith(card))) {
                            return false;
                        }
                }
            }
        } else if (property.startsWith("sharesAllCardTypesWithOther")) {
            final String restriction = property.split("sharesAllCardTypesWithOther ")[1];
            CardCollection list = AbilityUtils.getDefinedCards(source, restriction, spellAbility);
            list.remove(card);
            return list.anyMatch(CardPredicates.sharesAllCardTypesWith(card));
        } else if (property.startsWith("sharesLandTypeWith")) {
            final String restriction = property.split("sharesLandTypeWith ")[1];
            if (!AbilityUtils.getDefinedCards(source, restriction, spellAbility).anyMatch(CardPredicates.sharesLandTypeWith(card))) {
                return false;
            }
        } else if (property.equals("sharesPermanentTypeWith")) {
            if (!card.sharesPermanentTypeWith(source)) {
                return false;
            }
        } else if (property.equals("canProduceSameManaTypeWith")) {
            if (!card.canProduceSameManaTypeWith(source)) {
                return false;
            }
        } else if (property.startsWith("canProduceManaColor")) {
            return card.canProduceColorMana(Set.of(MagicColor.toLongString(MagicColor.fromName(property.split("canProduceManaColor ")[1]))));
        } else if (property.equals("canProduceMana")) {
            return !card.getManaAbilities().isEmpty();
        } else if (property.startsWith("sameName")) {
            if (!card.sharesNameWith(source)) {
                return false;
            }
        } else if (property.equals("sameArtAsPermanentYouCtrl")) {
            // Park Map: the same illustration as a permanent the searching player controls
            final String art = card.getKnownArt();
            if (art == null || !sourceController.getCardsIn(ZoneType.Battlefield).anyMatch(c -> art.equals(c.getKnownArt()))) {
                return false;
            }
        } else if (property.startsWith("sharesExpansionWith ")) {
            // Meet and Greet "Sisay": the same expansion symbol, whatever its rarity color (rulings)
            final String set = card.getSetCode();
            boolean shares = false;
            for (final Card other : AbilityUtils.getDefinedCards(source, property.substring("sharesExpansionWith ".length()), spellAbility)) {
                shares |= set != null && set.equalsIgnoreCase(other.getSetCode());
            }
            if (!shares) {
                return false;
            }
        } else if (property.startsWith("sharesNameWith")) {
            if (property.equals("sharesNameWith")) {
                if (!card.sharesNameWith(source)) {
                    return false;
                }
            } else {
                final String restriction = property.split("sharesNameWith ")[1];
                if (restriction.equals("YourGraveyard")) {
                    return sourceController.getCardsIn(ZoneType.Graveyard).anyMatch(CardPredicates.sharesNameWith(card));
                } else if (restriction.equals(ZoneType.Graveyard.toString())) {
                    return game.getCardsIn(ZoneType.Graveyard).anyMatch(CardPredicates.sharesNameWith(card));
                } else if (restriction.equals(ZoneType.Battlefield.toString())) {
                    return game.getCardsIn(ZoneType.Battlefield).anyMatch(CardPredicates.sharesNameWith(card));
                } else if (restriction.equals("ThisTurnCast")) {
                    return CardUtil.getThisTurnCast("Card", source, spellAbility, sourceController).stream().anyMatch(CardPredicates.sharesNameWith(card));
                } else if (restriction.equals("MovedToGrave")) {
                    if (!(spellAbility instanceof SpellAbility)) {
                        final SpellAbility root = ((SpellAbility) spellAbility).getRootAbility();
                        if (root != null && (root.getPaidList("MovedToGrave", true) != null)
                                && !root.getPaidList("MovedToGrave", true).isEmpty()) {
                            final CardCollectionView cards = root.getPaidList("MovedToGrave", true);
                            for (final Card c : cards) {
                                String name = c.getName();
                                if (StringUtils.isEmpty(name)) {
                                    name = c.getPaperCard().getName();
                                }
                                if (card.getName().equals(name)) {
                                    return true;
                                }
                            }
                        }
                    }
                    return false;
                } else if (restriction.equals("NonToken")) {
                    return !CardLists.filter(game.getCardsIn(ZoneType.Battlefield),
                            CardPredicates.NON_TOKEN, CardPredicates.sharesNameWith(card)).isEmpty();
                } else if (restriction.equals("TriggeredCard")) {
                    if (!(spellAbility instanceof SpellAbility)) {
                        System.out.println("Looking at TriggeredCard but no SA?");
                    } else {
                        Card triggeredCard = ((Card) ((SpellAbility) spellAbility).getRootAbility().getTriggeringObject(AbilityKey.Card));
                        if (triggeredCard != null && card.sharesNameWith(triggeredCard)) {
                            return true;
                        }
                    }
                    return false;
                } else {
                    CardCollection iterable = AbilityUtils.getDefinedCards(source, restriction, spellAbility);
                    if (!iterable.anyMatch(CardPredicates.sharesNameWith(card))) {
                        return false;
                    }
                }
            }
        } else if (property.startsWith("doesNotShareNameWith")) {
            if (property.equals("doesNotShareNameWith")) {
                if (card.sharesNameWith(source)) {
                    return false;
                }
            } else {
                final String restriction = property.split("doesNotShareNameWith ")[1];
                if (restriction.startsWith("Remembered") || restriction.startsWith("Imprinted")) {
                    CardCollection list = AbilityUtils.getDefinedCards(source, restriction, spellAbility);
                    return !list.anyMatch(CardPredicates.sharesNameWith(card));
                } else if (restriction.equals("YourGraveyard")) {
                    return !sourceController.getCardsIn(ZoneType.Graveyard).anyMatch(CardPredicates.sharesNameWith(card));
                } else if (restriction.equals("OtherYourBattlefield")) {
                    // Obviously it's going to share a name with itself, so consider that in the
                    CardCollection list = CardLists.filter(sourceController.getCardsIn(ZoneType.Battlefield), CardPredicates.sharesNameWith(card));

                    if (list.size() == 1) {
                        Card c = list.getFirst();
                        if (c.equalsWithGameTimestamp(card)) {
                            list.remove(card);
                        }
                    }
                    return list.isEmpty();
                } else if (restriction.equals("OtherYourCreatures")) {
                    // Naming Screen: any other creature you control
                    return !sourceController.getCreaturesInPlay().anyMatch(c -> !c.equals(card) && c.sharesNameWith(card));
                } else {
                    CardCollection list = CardLists.getValidCards(game.getCardsIn(ZoneType.Battlefield), restriction,
                            sourceController, source, spellAbility);
                    return !list.anyMatch(CardPredicates.sharesNameWith(card));
                }
            }
        } else if (property.startsWith("sharesControllerWith")) {
            if (property.equals("sharesControllerWith")) {
                if (!card.sharesControllerWith(source)) {
                    return false;
                }
            } else {
                final String restriction = property.split("sharesControllerWith ")[1];
                CardCollection list = AbilityUtils.getDefinedCards(source, restriction, spellAbility);
                if (!list.anyMatch(CardPredicates.sharesControllerWith(card))) {
                    return false;
                }
            }
        } else if (property.startsWith("sharesOwnerWith")) {
            if (property.equals("sharesOwnerWith")) {
                if (!card.getOwner().equals(source.getOwner())) {
                    return false;
                }
            } else {
                final String restriction = property.split("sharesOwnerWith ")[1];
                CardCollection def = AbilityUtils.getDefinedCards(source, restriction, spellAbility);
                if (!def.allMatch(CardPredicates.isOwner(card.getOwner()))) {
                    return false;
                }
            }
        } else if (property.startsWith("SecondSpellCastThisTurn")) {
            final List<Card> cards = CardUtil.getThisTurnCast("Card", source, spellAbility, sourceController);
            if (cards.size() < 2) {
                return false;
            }
            if (!cards.get(1).equalsWithGameTimestamp(card)) {
                return false;
            }
        } else if (property.equals("ThisTurnCast")) {
            for (final Card c : CardUtil.getThisTurnCast("Card", source, spellAbility, sourceController)) {
                if (card.equals(c)) {
                    return true;
                }
            }
            return false;
        } else if (property.startsWith("EnteredUnder")) {
            Player u = card.getTurnInController();
            if (u == null) {
                return false;
            }
            final String valid = property.substring(13);
            if (!u.isValid(valid, sourceController, source, spellAbility)) {
                final List<Player> lp = AbilityUtils.getDefinedPlayers(source, valid, spellAbility);
                if (!lp.contains(u)) {
                    return false;
                }
            }
        } else if (property.equals("EnteredSinceYourLastTurn")) {
            if (card.getTurnInZone() <= sourceController.getLastTurnNr()) {
                return false;
            }
        } else if (property.startsWith("ThisTurnEnteredFrom")) {
            final String restrictions = property.split("ThisTurnEnteredFrom_")[1];
            final String[] res = restrictions.split("_");
            final ZoneType origin = ZoneType.smartValueOf(res[0]);

            if (!card.enteredThisTurn()) {
                return false;
            }

            // an LKI copy has no current zone
            final Zone zone = card.getLastKnownZone();
            if (zone == null || !zone.isCardAddedThisTurn(card, origin)) {
                return false;
            }
        } else if (property.startsWith("ThisTurnEntered")) {
            // only check if it entered the Zone this turn
            if (!card.enteredThisTurn()) {
                return false;
            }
            if (!property.equals("ThisTurnEntered")) { // to confirm specific zones / player
                final boolean your = property.contains("Your");
                final ZoneType where = ZoneType.smartValueOf(property.substring(your ? 19 : 15));
                final Zone z = sourceController.getZone(where);
                if (!z.getCardsAddedThisTurn(null).contains(card)) {
                    return false;
                }
                if (your) { // for corner cases of controlling other player
                    if (!card.getOwner().equals(sourceController)) {
                        return false;
                    }
                }
            }
        } else if (property.equals("DiscardedThisTurn")) {
            if (!card.enteredThisTurn()) {
                return false;
            }
            if (!card.wasDiscarded()) {
                return false;
            }
        } else if (property.equals("surveilledThisTurn")) {
            if (!card.enteredThisTurn()) {
                return false;
            }
            if (!card.wasSurveilled()) {
                return false;
            }
        } else if (property.equals("milledThisTurn")) {
            if (!card.enteredThisTurn()) {
                return false;
            }
            if (!card.wasMilled()) {
                return false;
            }
        } else if (property.equals("hasABasicLandType")) {
            if (!card.hasABasicLandType()) {
                return false;
            }
        } else if (property.equals("hasANonBasicLandType")) {
            if (!card.hasANonBasicLandType()) {
                return false;
            }
        } else if (property.startsWith("hasKeyword")) {
            // "withFlash" would find Flashback cards, add this to fix Mystical Teachings
            if (!card.hasKeyword(property.substring(10))) {
                return false;
            }
        } else if (property.startsWith("with")) {
            // ... Card keywords
            if (property.startsWith("without") && card.hasStartOfUnHiddenKeyword(property.substring(7))) {
                return false;
            }
            if (!property.startsWith("without") && !card.hasStartOfUnHiddenKeyword(property.substring(4))) {
                return false;
            }
        } else if (property.startsWith("activated")) {
            if (!card.activatedThisTurn()) {
                return false;
            }
        } else if (property.startsWith("tapped")) {
            if (!card.isTapped()) {
                return false;
            }
        } else if (property.startsWith("untapped")) {
            if (!card.isUntapped()) {
                return false;
            }
        } else if (property.startsWith("isAbilitySick")) {
            if (!card.isAbilitySick()) {
                return false;
            }
        } else if (property.startsWith("faceDown")) {
            if (!card.isFaceDown()) {
                return false;
            }
        } else if (property.startsWith("faceUp")) {
            if (card.isFaceDown()) {
                return false;
            }
        } else if (property.startsWith("turnedFaceUpThisTurn")) {
            if (!card.wasTurnedFaceUpThisTurn()) return false;
        } else if (property.startsWith("phasedOut")) {
            if (!card.isPhasedOut()) {
                return false;
            }
        } else if (property.startsWith("phasedIn")) {
            if (card.isPhasedOut()) {
                return false;
            }
        } else if (property.equals("manifested")) {
            if (!card.isManifested()) {
                return false;
            }
        } else if (property.equals("cloaked")) {
            if (!card.isCloaked()) {
                return false;
            }
        } else if (property.startsWith("DrawnThisTurn")) {
            if (!card.getDrawnThisTurn()) {
                return false;
            }
        } else if (property.startsWith("FoughtThisTurn")) {
            if (!card.getFoughtThisTurn()) {
                return false;
            }
        } else if (property.startsWith("firstTurnControlled")) {
            if (!card.isFirstTurnControlled()) {
                return false;
            }
        } else if (property.startsWith("startedTheTurnUntapped")) {
            if (!card.hasStartedTheTurnUntapped()) {
                return false;
            }
        } else if (property.startsWith("cameUnderControlSinceLastUpkeep")) {
            if (!card.cameUnderControlSinceLastUpkeep()) {
                return false;
            }
        } else if (property.equals("attackedOrBlockedSinceYourLastUpkeep")) {
            if (!card.getDamageHistory().hasAttackedSinceLastUpkeepOf(sourceController)
                    && !card.getDamageHistory().hasBlockedSinceLastUpkeepOf(sourceController)) {
                return false;
            }
        } else if (property.equals("blockedOrBeenBlockedSinceYourLastUpkeep")) {
            if (!card.getDamageHistory().hasBeenBlockedSinceLastUpkeepOf(sourceController)
                    && !card.getDamageHistory().hasBlockedSinceLastUpkeepOf(sourceController)) {
                return false;
            }
        } else if (property.startsWith("DamagedBy")) {
            String prop = property.substring("DamagedBy".length());
            CardCollection def = null;
            if (prop.startsWith(" ")) {
                def = AbilityUtils.getDefinedCards(source, prop.substring(1), spellAbility);
            }
            boolean found = false;
            for (Pair<Integer, Boolean> p : card.getDamageReceivedThisTurn()) {
                Card dmgSource = game.getDamageLKI(p).getLeft();
                if (def != null) {
                    for (Card c : def) {
                        if (dmgSource.equalsWithGameTimestamp(c)) {
                            found = true;
                        }
                    }
                }
                else if (prop.isEmpty() && dmgSource.equalsWithGameTimestamp(source)) {
                    found = true;
                } else if (dmgSource.isValid(prop.split(";"), sourceController, source, spellAbility)) {
                    found = true;
                }
                if (found) {
                    break;
                }
            }
            if (!found) {
                return false;
            }
        } else if (property.equals("isDamaged")) { // with any damage
            if (card.getDamage() <= 0) {
                return false;
            }
        } else if (property.startsWith("Damaged ")) {
            // Autumn Willow and Baron Sengir: "Damaged TriggeredCardLKICopy" - cards that dealt damage this turn to the
            // defined card(s)
            boolean found = false;
            for (final Card damaged : AbilityUtils.getDefinedCards(source, property.substring("Damaged ".length()), spellAbility)) {
                for (Pair<Integer, Boolean> p : damaged.getDamageReceivedThisTurn()) {
                    if (game.getDamageLKI(p).getLeft().equalsWithGameTimestamp(card)) {
                        found = true;
                        break;
                    }
                }
            }
            if (!found) {
                return false;
            }
        } else if (property.startsWith("Damaged")) { // gets cards that Damaged source
            boolean found = false;
            for (Pair<Integer, Boolean> p : source.getDamageReceivedThisTurn()) {
                if (game.getDamageLKI(p).getLeft().equalsWithGameTimestamp(card)) {
                    found = true;
                    break;
                }
            }
            if (!found) {
                return false;
            }
        } else if (property.startsWith("dealtCombatDamageThisCombat")) {
            if (card.getDamageHistory().getThisCombatDamaged().isEmpty()) {
                return false;
            }
        } else if (property.startsWith("dealtDamageToYouThisTurn")) {
            if (card.getDamageHistory().getDamageDoneThisTurn(null, true, null, "You", card, sourceController, spellAbility) == 0) {
                return false;
            }
        } else if (property.startsWith("dealtDamageToOppThisTurn")) {
            if (!card.hasDealtDamageToOpponentThisTurn()) {
                return false;
            }
        } else if (property.startsWith("dealtCombatDamageThisTurn")) {
            if (card.getDamageHistory().getDamageDoneThisTurn(true, true, null, property.split(" ")[1], card, sourceController, spellAbility) == 0) {
                return false;
            }
        } else if (property.startsWith("wasDealtDamageThisTurn")) {
            if (card.getAssignedDamage() == 0) {
                return false;
            }
        } else if (property.equals("wasDealtNonCombatDamageThisTurn")) {
            if (card.getAssignedDamage(false, null) == 0) {
                return false;
            }
        } else if (property.startsWith("wasDealtExcessDamageThisTurn")) {
            if (!card.hasBeenDealtExcessDamageThisTurn()) {
                return false;
            }
        } else if (property.startsWith("wasDealtDamageByThisGame")) {
            int idx = source.getDamageHistory().getThisGameDamaged().indexOf(card);
            if (idx == -1) {
                return false;
            }
            Card c = (Card) source.getDamageHistory().getThisGameDamaged().get(idx);
            if (!c.equalsWithGameTimestamp(game.getCardState(card))) {
                return false;
            }
        } else if (property.startsWith("dealtDamageThisTurn")) {
            if (card.getTotalDamageDoneBy() == 0) {
                return false;
            }
        } else if (property.startsWith("dealtDamagetoAny")) {
            return card.getDamageHistory().getHasdealtDamagetoAny();
        } else if (property.startsWith("dealtCombatDamagetoAny")) {
            return card.getDamageHistory().getHasdealtCombatDamagetoAny();
        } else if (property.startsWith("attackedThisTurn")) {
            if (card.getDamageHistory().getCreatureAttacksThisTurn() == 0) {
                return false;
            }
        } else if (property.startsWith("attackedBattleThisTurn")) {
            if (!card.getDamageHistory().hasAttackedBattleThisTurn()) {
                return false;
            }
        } else if (property.startsWith("attackedYouThisTurn")) {
            if (!card.getDamageHistory().hasAttackedThisTurn(sourceController)) {
                return false;
            }
        } else if (property.startsWith("attackedLastTurn")) {
            return card.getDamageHistory().getCreatureAttackedLastTurnOf(controller);
        } else if (property.startsWith("blockedThisTurn")) {
            if (card.getBlockedThisTurn().isEmpty()) {
                return false;
            }
        } else if (property.startsWith("notExertedThisTurn")) {
            if (card.getExertedThisTurn() > 0) {
                return false;
            }
        } else if (property.startsWith("gotBlockedThisTurn")) {
            if (card.getBlockedByThisTurn().isEmpty()) {
                return false;
            }
        } else if (property.startsWith("greatestPower")) {
            CardCollectionView cards = CardLists.filter(game.getCardsIn(ZoneType.Battlefield), CardPredicates.CREATURES);
            if (property.contains("ControlledBy")) {
                FCollectionView<Player> p = AbilityUtils.getDefinedPlayers(source, property.split("ControlledBy")[1], spellAbility);
                cards = CardLists.filterControlledBy(cards, p);
                // Kraven the Hunter LTB trigger
                if (!card.isLKI() && !cards.contains(card)) {
                    return false;
                }
            }
            for (final Card crd : cards) {
                if (crd.getNetPower() > card.getNetPower()) {
                    return false;
                }
            }
        } else if (property.startsWith("yardGreatestPower")) {
            final CardCollectionView cards = CardLists.filter(sourceController.getCardsIn(ZoneType.Graveyard), CardPredicates.CREATURES);
            for (final Card crd : cards) {
                if (crd.getNetPower() > card.getNetPower()) {
                    return false;
                }
            }
        } else if (property.startsWith("leastPower")) {
            CardCollectionView cards = CardLists.filter(game.getCardsIn(ZoneType.Battlefield), CardPredicates.CREATURES);
            if (property.contains("ControlledBy")) {
                FCollectionView<Player> p = AbilityUtils.getDefinedPlayers(source, property.split("ControlledBy")[1], spellAbility);
                cards = CardLists.filterControlledBy(cards, p);
                if (!cards.contains(card)) {
                    return false;
                }
            }
            for (final Card crd : cards) {
                if (crd.getNetPower() < card.getNetPower()) {
                    return false;
                }
            }
        } else if (property.startsWith("leastToughness")) {
            CardCollectionView cards = CardLists.filter(game.getCardsIn(ZoneType.Battlefield), CardPredicates.CREATURES);
            if (property.contains("ControlledBy")) { // 4/25/2023 only used for adventure mode Death Ring
                FCollectionView<Player> p = AbilityUtils.getDefinedPlayers(source, property.split("ControlledBy")[1], spellAbility);
                cards = CardLists.filterControlledBy(cards, p);
                if (!cards.contains(card)) {
                    return false;
                }
            }
            for (final Card crd : cards) {
                if (crd.getNetToughness() < card.getNetToughness()) {
                    return false;
                }
            }
        } else if (property.startsWith("greatestCMC_")) {
            CardCollectionView cards = game.getCardsIn(ZoneType.Battlefield);
            String prop = property.substring("greatestCMC_".length());
            if (prop.contains("ControlledBy")) {
                prop = prop.split("ControlledBy")[0];
                FCollectionView<Player> p = AbilityUtils.getDefinedPlayers(source, property.split("ControlledBy")[1], null);
                cards = CardLists.filterControlledBy(cards, p);
            }

            if ("NonLandPermanent".equals(prop)) {
                cards = CardLists.filter(cards, CardPredicates.NONLAND_PERMANENTS);
            } else {
                cards = CardLists.getType(cards, prop);
            }
            cards = CardLists.getCardsWithHighestCMC(cards);
            if (!cards.contains(card)) {
                return false;
            }
        } else if (property.equals("mostLinesOfText")) {
            // Exclude the evaluating source itself from the comparison pool - "target permanent
            // OTHER than this creature with the most lines" should never compare a card against
            // its own text box (see Lexivore).
            CardCollection cards = new CardCollection(game.getCardsIn(ZoneType.Battlefield));
            cards.remove(source);
            // a permanent whose lines couldn't be read off its card is left to the players
            if (card.getPrintedTextLines() >= 0 && !CardLists.getCardsWithMostTextBoxLines(cards).contains(card)) {
                return false;
            }
        } else if (property.equals("wordy")) {
            // Frazzled Editor and Garbage Elemental: four or more printed lines of rules text
            if (!card.isWordy()) {
                return false;
            }
        } else if (property.startsWith("greatestRememberedCMC")) {
            CardCollection cards = new CardCollection();
            for (final Object o : source.getRemembered()) {
                if (o instanceof Card) {
                    cards.add(game.getCardState((Card) o));
                }
            }
            if (!cards.contains(card)) {
                return false;
            }
            cards = CardLists.getCardsWithHighestCMC(cards);
            if (!cards.contains(card)) {
                return false;
            }
        } else if (property.startsWith("lowestRememberedCMC")) {
            CardCollection cards = new CardCollection();
            for (final Object o : source.getRemembered()) {
                if (o instanceof Card) {
                    cards.add(game.getCardState((Card) o));
                }
            }
            if (!cards.contains(card)) {
                return false;
            }
            cards = CardLists.getCardsWithLowestCMC(cards);
            if (!cards.contains(card)) {
                return false;
            }
        } else if (property.startsWith("lowestCMC")) {
            final CardCollectionView cards = game.getCardsIn(ZoneType.Battlefield);
            for (final Card crd : cards) {
                if (!crd.isLand() && !crd.isImmutable()) {
                    // no check for SplitCard anymore
                    if (crd.getCMC() < card.getCMC()) {
                        return false;
                    }
                }
            }
        } else if (property.startsWith("enchanted")) {
            if (!card.isEnchanted()) {
                return false;
            }
        } else if (property.startsWith("enchanting")) {
            if (!card.isEnchanting()) {
                return false;
            }
        } else if (property.startsWith("equipped")) {
            if (!card.isEquipped()) {
                return false;
            }
        } else if (property.startsWith("equipping")) {
            if (!card.isEquipping()) {
                return false;
            }
        } else if (property.startsWith("modified")) {
            if (!card.isModified()) {
                return false;
            }
        } else if (property.equals("stickered")) {
            if (!card.isStickered()) {
                return false;
            }
        } else if (property.startsWith("stickeredWith ")) {
            StickerKind wanted = StickerKind.smartValueOf(property.substring("stickeredWith ".length()));
            if (card.getStickers().stream().noneMatch(s -> s.getKind() == wanted)) {
                return false;
            }
        } else if (property.startsWith("token")) {
            if (!card.isToken() && !card.isTokenCard()) {
                return false;
            }
            // copied spell don't count
            if (property.contains("Created") && card.getCastSA() != null) {
                return false;
            }
        } else if (property.equals("notFromStartingDeck")) {
            if (card.isStartingDeckCard()) {
                return false;
            }
        } else if (property.startsWith("copiedSpell")) {
            if (!card.isCopiedSpell()) {
                return false;
            }
        } else if (property.startsWith("hasXCost")) {
            ManaCost cost = card.getManaCost();
            if (cost == null || cost.countX() <= 0) {
                return false;
            }
        } else if (property.startsWith("suspended")) {
            if (!card.hasSuspend()) {
                return false;
            }
        } else if (property.startsWith("delved")) {
            if (!source.getDelved().contains(card)) {
                return false;
            }
        } else if (property.startsWith("convoked")) {
            if (!source.getConvoked().contains(card)) {
                return false;
            }
        } else if (property.startsWith("exploited")) {
            if (!source.getExploited().contains(card)) {
                return false;
            }
        } else if (property.startsWith("equalPT")) {
            if (card.getNetPower() != card.getNetToughness()) {
                return false;
            }
        } else if (property.equals("powerGTtoughness")) {
            if (card.getNetPower() <= card.getNetToughness()) {
                return false;
            }
        } else if (property.equals("powerGTbasePower")) {
            if (card.getNetPower() <= card.getCurrentPower()) {
                return false;
            }
        } else if (property.equals("powerNOTbasePower")) {
            if (card.getNetPower() == card.getCurrentPower()) {
                return false;
            }
        } else if (property.equals("powerLTtoughness")) {
            if (card.getNetPower() >= card.getNetToughness()) {
                return false;
            }
        } else if (property.equals("cmcEven")) {
            if (card.getCMC() % 2 != 0) {
                return false;
            }
        } else if (property.equals("cmcOdd")) {
            if (card.getCMC() % 2 != 1) {
                return false;
            }
        } else if (property.equals("powerEven")) {
            if (card.getNetPower() % 2 != 0) {
                return false;
            }
        } else if (property.equals("powerOdd")) {
            if (card.getNetPower() % 2 != 1) {
                return false;
            }
        } else if (property.equals("cmcChosenEvenOdd")) {
            if (!source.hasChosenEvenOdd()) {
                return false;
            }
            if ((card.getCMC() % 2 == 0) != (source.getChosenEvenOdd() == EvenOdd.Even)) {
                return false;
            }
        } else if (property.equals("cmcNotChosenEvenOdd")) {
            if (!source.hasChosenEvenOdd()) {
                return false;
            }
            if ((card.getCMC() % 2 == 0) == (source.getChosenEvenOdd() == EvenOdd.Even)) {
                return false;
            }
        } else if (property.equals("sophisticated")) {
            // Chic: a name with fifteen or more letters (spaces and punctuation aren't letters)
            final String name = card.getDisplayName();
            if (name.codePoints().filter(Character::isLetter).count() < 15) {
                return false;
            }
        } else if (property.startsWith("power") || property.startsWith("toughness") || property.startsWith("cmc")
                || property.startsWith("totalPT") || property.startsWith("numColors")
                || property.startsWith("basePower") || property.startsWith("baseToughness") || property.startsWith("numTypes")
                || property.startsWith("numCreatureTypes") || property.startsWith("baseLoyalty")
                || property.startsWith("flavorLines") || property.startsWith("wordsInName")
                || property.startsWith("flavorWords")) {
            int x;
            int y = 0;
            String rhs = "";

            if (property.startsWith("power")) {
                rhs = property.substring(7);
                y = card.getNetPower();
            } else if (property.startsWith("basePower")) {
                rhs = property.substring(11);
                y = card.getCurrentPower();
            } else if (property.startsWith("toughness")) {
                rhs = property.substring(11);
                y = card.getNetToughness();
            } else if (property.startsWith("baseToughness")) {
                rhs = property.substring(15);
                y = card.getCurrentToughness();
            } else if (property.startsWith("cmc")) {
                rhs = property.substring(5);
                y = card.getCMC();
            } else if (property.startsWith("totalPT")) {
                rhs = property.substring(10);
                y = card.getNetPower() + card.getNetToughness();
            } else if (property.startsWith("numColors")) {
                rhs = property.substring(11);
                y = card.getColor().countColors();
            } else if (property.startsWith("numTypes")) {
                rhs = property.substring(10);
                y = Iterables.size(card.getType().getCoreTypes());
            } else if (property.startsWith("numCreatureTypes")) {
                rhs = property.substring(18);
                y = card.getType().getCreatureTypes().size();
            } else if (property.startsWith("baseLoyalty")) {
                rhs = property.substring(13);
                y = AbilityUtils.calculateAmount(card, card.getBaseLoyalty(), card.getCastSA());
            } else if (property.startsWith("flavorLines")) {
                rhs = property.substring(13);
                y = card.getPrintedFlavorLines();
            } else if (property.startsWith("wordsInName")) {
                // Angelic Harold; a token's name ends in "Token" (CR 111.4)
                rhs = property.substring(13);
                y = AbilityUtils.wordsInName(card);
            } else if (property.startsWith("flavorWords")) {
                // The Rhystic Storyteller: words of its printing's flavor text (Scryfall's), a word being anything
                // with a letter or digit in it, so an attribution's dash isn't one
                rhs = property.substring(13);
                y = 0;
                for (final String w : card.getFlavorText().split("\\s+")) {
                    if (w.codePoints().anyMatch(Character::isLetterOrDigit)) {
                        y++;
                    }
                }
            }
            if (rhs.equals("Chosen")) {
                if (!source.hasChosenNumber()) {
                    return false;
                }
                x = source.getChosenNumber();
            } else {
                x = AbilityUtils.calculateAmount(source, rhs, spellAbility);
            }

            if (!Expressions.compare(y, property, x)) {
                return false;
            }
        } else if (property.startsWith("ManaCost")) {
            String cost = card.getManaCost().getShortString();
            if (property.contains("Partial") ? !cost.contains(MagicColor.toShortString(property.substring(15))) : !cost.equals(property.substring(8))) {
                return false;
            }
        } else if (property.equals("hasHybridManaCost")) {
            if (!card.getManaCost().hasHybrid()) {
                return false;
            }
        } else if (property.equals("hasReminderText")) {
            // Duh. On a real card the reminder text is the parenthesized italics, which Forge keeps
            // in the Oracle text. Token scripts drop it (a Thopter token just says "Flying"), but a
            // printed token does carry it, so for those the keyword's own reminder text is the test.
            boolean hasReminder = false;
            final forge.card.CardRules reminderRules = card.getRules();
            if (reminderRules != null) {
                String oracle = reminderRules.getOracleText();
                // a functional variant prints its own text (Knight of the Kitchen Sink's six protections
                // each carry reminder text the base face doesn't)
                final IPaperCard variantPc = card.getPaperCard();
                if (variantPc != null && !IPaperCard.NO_FUNCTIONAL_VARIANT.equals(variantPc.getFunctionalVariant())
                        && variantPc.getMainFace() != null) {
                    oracle = variantPc.getMainFace().getOracleText();
                }
                hasReminder = oracle != null && oracle.contains("(") && oracle.contains(")");
            } else {
                // a token, whose script omits the reminder text its printed counterpart carries
                for (final KeywordInterface inst : card.getKeywords()) {
                    final String reminder = inst.getReminderText();
                    if (reminder != null && !reminder.isEmpty()) {
                        hasReminder = true;
                        break;
                    }
                }
            }
            if (!hasReminder) {
                return false;
            }
        } else if (property.startsWith("nameBeginsWithWord_")) {
            // The Sabertooth Wizard: "whose name begins with 'The.'" - the word, so not Thelon of Havenwood
            final String word = java.util.regex.Pattern.quote(property.substring("nameBeginsWithWord_".length()));
            if (!java.util.regex.Pattern.compile("(?i)^" + word + "($|[^\\p{L}])").matcher(card.getName()).find()) {
                return false;
            }
        } else if (property.startsWith("nameHasWord_")) {
            // The Water Maro: nameHasWord_Maro - the word on its own, not inside another word
            final String word = java.util.regex.Pattern.quote(property.substring("nameHasWord_".length()));
            if (!java.util.regex.Pattern.compile("(?i)(^|[^\\p{L}])" + word + "($|[^\\p{L}])").matcher(card.getName()).find()) {
                return false;
            }
        } else if (property.startsWith("nameWords")) {
            // syntax: nameWords_EQ2 (Double Header). Counts whitespace-separated words of the
            // current name, so a renamed permanent counts as whatever it's called now, and
            // "Tovolar, Dire Overlord" is three rather than two. Uses the displayed name so a
            // flavor name counts as printed on the card the player is looking at.
            // nameWords_Odd / nameWords_Even for Oddly Uneven; a nameless card has zero words, which is even.
            final String comparator = property.split("_")[1];
            // a generated token name keeps its "Token": CR 111.4 makes it part of the name (a Dwarf
            // Berserker token is named "Dwarf Berserker Token"), superseding the older Unstable ruling
            final String name = card.getDisplayName().trim();
            final int words = name.isEmpty() ? 0 : name.split("\\s+").length;
            if (comparator.equals("Odd") || comparator.equals("Even")) {
                if ((words % 2 == 0) != comparator.equals("Even")) {
                    return false;
                }
            } else if (!Expressions.compare(words, comparator.substring(0, 2),
                    AbilityUtils.calculateAmount(source, comparator.substring(2), spellAbility))) {
                return false;
            }
        } else if (property.equals("HasCounters")) {
            if (!card.hasCounters()) {
                return false;
            }
        } else if (property.equals("entersWithCounters")) {
            // known before the spell resolves, so Ambiguity can look at a spell still on the stack.
            // etbCounter is the canonical way to script this; a card that instead grants itself
            // counters through a bespoke ETB replacement won't be recognized here.
            boolean etb = false;
            for (final KeywordInterface inst : card.getKeywords()) {
                if (inst.getOriginal().startsWith("etbCounter")) {
                    etb = true;
                    break;
                }
            }
            if (!etb) {
                return false;
            }
        } else if (property.startsWith("counters")) {
            // syntax example: counters_GE9_P1P1 or counters_LT12_TIME
            final String[] splitProperty = property.split("_");
            final String strNum = splitProperty[1].substring(2);
            final String comparator = splitProperty[1].substring(0, 2);
            final CounterType cType = CounterType.getType(splitProperty[2]);
            final int number = AbilityUtils.calculateAmount(source, strNum, spellAbility);

            final int actualNumber;
            if (splitProperty[0].endsWith("ReceivedThisTurn")) {
                actualNumber = game.getCounterAddedThisTurn(cType, splitProperty[3], "Card.StrictlySelf", card, controller, spellAbility);
            } else {
                actualNumber = card.getCounters(cType);
            }

            if (!Expressions.compare(actualNumber, comparator, number)) {
                return false;
            }
        }
        else if (property.equals("attackingOrBlocking")) {
            if (null == combat || (!card.isAttacking() && !combat.isBlocking(card))) {
                return false;
            }
        } else if (property.startsWith("LowestCollectorNumberAmong")) {
            // First Come, First Served. Tokens have collector numbers of their own and take part
            // normally; only something with no printed number is out of the running entirely.
            final int own = collectorNumberValue(card);
            if (own == Integer.MAX_VALUE) {
                return false;
            }
            final String restriction = property.split(" ", 2)[1];
            for (final Card other : game.getCardsIn(ZoneType.Battlefield)) {
                if (other.equals(card) || !other.isValid(restriction, sourceController, source, spellAbility)) {
                    continue;
                }
                if (collectorNumberValue(other) < own) {
                    return false;
                }
            }
        }
        // These predicated refer to ongoing combat. If no combat happens, they'll return false (meaning not attacking/blocking ATM)
        else if (property.startsWith("attacking")) {
            if (null == combat) return false;
            // check this always first to make sure lki is only used when the card provides it
            if (!(property.contains("LKI") ? lki : card).isAttacking()) return false;
            if (property.equals("attacking")) return true;
            if (property.endsWith("Alone")) {
                return CardLists.count(card.getGame().getLastStateBattlefield(), Card::isAttacking) == 1;
            }
            if (property.equals("attackingYou")) return combat.isAttacking(card, sourceController);
            if (property.equals("attackingSame")) {
                final GameEntity attacked = combat.getDefenderByAttacker(source);
                if (!combat.isAttacking(card, attacked)) {
                    return false;
                }
            }
            if (property.equals("attackingBattle")) {
                final GameEntity attacked = combat.getDefenderByAttacker(card);
                if (!(attacked instanceof Card)) {
                    return false;
                }
                if (!((Card) attacked).isBattle()) {
                    return false;
                }
            }
            if (property.startsWith("attackingYouOrYourPW")) {
                GameEntity defender = combat.getDefenderByAttacker(card);
                if (defender instanceof Card) {
                    // attack on a planeswalker that was removed from combat
                    if (!((Card) defender).isPlaneswalker()) {
                        return false;
                    }
                    defender = ((Card) defender).getController();
                }
                if (!sourceController.equals(defender)) {
                    return false;
                }
            }
            if (property.startsWith("attacking ")) { // generic "attacking [DefinedGameEntity]"
                FCollection<GameEntity> defined = AbilityUtils.getDefinedEntities(source, property.split(" ", 2)[1], spellAbility);
                final GameEntity defender = combat.getDefenderByAttacker(card);
                if (!defined.contains(defender)) {
                    return false;
                }
            }
        } else if (property.startsWith("enlistedThisCombat")) {
            if (card.getEnlistedThisCombat() == false) return false;
        } else if (property.startsWith("attackedThisCombat")) {
            if (null == combat || card.getDamageHistory().getCreatureAttackedThisCombat() == 0) {
                return false;
            }
            if (property.length() > 18) {
                int x = AbilityUtils.calculateAmount(source, property.substring(21), spellAbility);
                if (!Expressions.compare(card.getDamageHistory().getCreatureAttackedThisCombat(), property, x)) {
                    return false;
                }
            }
        } else if (property.equals("blockedThisCombat")) {
            if (null == combat || !card.getDamageHistory().getCreatureBlockedThisCombat()) {
                return false;
            }
        } else if (property.equals("attackedBySourceThisCombat")) {
            if (null == combat) return false;
            final GameEntity defender = combat.getDefenderByAttacker(source);
            if (defender instanceof Card && !card.equals(defender)) {
                return false;
            }
        } else if (property.startsWith("blocking")) {
            if (combat == null || !combat.isBlocking(card)) return false;
            String what = property.substring("blocking".length());
            if (what.endsWith("Alone")) {
                return CardLists.count(card.getGame().getLastStateBattlefield(), c -> c.getCombatLKI() != null && !c.getCombatLKI().isAttacker) == 1;
            }
            if (what.startsWith("Source")) return combat.isBlocking(card, source);
            if (what.startsWith("CreatureYouCtrl")) {
                for (final Card c : sourceController.getCreaturesInPlay())
                    if (combat.isBlocking(card, c))
                        return true;
                return false;
            } else if (!StringUtils.isEmpty(what)) {
                for (Card c : AbilityUtils.getDefinedCards(source, what, spellAbility)) {
                    if (combat.isBlocking(card, c)) {
                        return true;
                    }
                }
                return false;
            }
        } else if (property.startsWith("sharesBlockingAssignmentWith")) {
            if (null == combat) {
                return false;
            }
            if (null == combat.getAttackersBlockedBy(source) || null == combat.getAttackersBlockedBy(card)) {
                return false;
            }

            if (Collections.disjoint(combat.getAttackersBlockedBy(source), combat.getAttackersBlockedBy(card))) {
                return false;
            }
        }
        else if (property.equals("AlphaStrike")) {
            // Jetpack Janitor: compared on the displayed name like Zzzyxas's Abyss; a nameless creature comes after nothing
            if (null == combat) {
                return false;
            }
            final String name = card.getDisplayName();
            if (name == null || name.isEmpty()) {
                return false;
            }
            final CardCollection opposing = combat.getBlockers(card);
            opposing.addAll(combat.getAttackersBlockedBy(card));
            boolean after = false;
            for (final Card c : opposing) {
                final String other = c.getDisplayName();
                if (c.isCreature() && other != null && !other.isEmpty() && other.compareToIgnoreCase(name) > 0) {
                    after = true;
                    break;
                }
            }
            return after;
        }
        // Nex predicates refer to past combat and don't need a reference to actual combat
        else if (property.equals("blocked")) {
            return null != combat && combat.isBlocked(card);
        } else if (property.startsWith("blockedBySourceThisTurn")) {
            return card.getBlockedByThisTurn().contains(source);
        } else if (property.startsWith("blockedBySourceLKI")) {
            return null != combat && combat.isBlocking(game.getChangeZoneLKIInfo(source), card);
        } else if (property.startsWith("blockedBySource")) {
            return null != combat && combat.isBlocking(source, card);
        } else if (property.startsWith("blockedThisTurn")) {
            return !card.getBlockedThisTurn().isEmpty();
        } else if (property.startsWith("blockedByThisTurn")) {
            return !card.getBlockedByThisTurn().isEmpty();
        } else if (property.startsWith("blockedValidThisTurn ")) {
            List<Card> blocked = card.getBlockedThisTurn();
            if (blocked.isEmpty()) {
                return false;
            }
            String valid = property.split(" ")[1];
            if (blocked.stream().anyMatch(CardPredicates.restriction(valid, card.getController(), source, spellAbility))) {
                return true;
            }
            for (Card c : AbilityUtils.getDefinedCards(source, valid, spellAbility)) {
                if (blocked.contains(c)) {
                    return true;
                }
            }
            return false;
        } else if (property.startsWith("blockedByValidThisTurn ")) {
            List<Card> blocked = card.getBlockedByThisTurn();
            if (blocked.isEmpty()) {
                return false;
            }
            String valid = property.split(" ")[1];
            if (blocked.stream().anyMatch(CardPredicates.restriction(valid, card.getController(), source, spellAbility))) {
                return true;
            }
            for (Card c : AbilityUtils.getDefinedCards(source, valid, spellAbility)) {
                if (blocked.contains(c)) {
                    return true;
                }
            }
            return false;
        } else if (property.startsWith("isBlockedByRemembered")) {
            if (null == combat) return false;
            for (final Object o : source.getRemembered()) {
                if (o instanceof Card && combat.isBlocking((Card) o, card)) {
                    return true;
                }
            }
            return false;
        } else if (property.startsWith("blockedRemembered")) {
            Card rememberedcard;
            for (final Object o : source.getRemembered()) {
                if (o instanceof Card) {
                    rememberedcard = (Card) o;
                    if (card.getBlockedThisTurn().contains(rememberedcard)) {
                        return true;
                    }
                }
            }
            return false;
        } else if (property.startsWith("blockedByRemembered")) {
            Card rememberedcard;
            for (final Object o : source.getRemembered()) {
                if (o instanceof Card) {
                    rememberedcard = (Card) o;
                    if (card.getBlockedByThisTurn().contains(rememberedcard)) {
                        return true;
                    }
                }
            }
            return false;
        } else if (property.startsWith("unblocked")) {
            if (combat == null || !combat.isUnblocked(card)) {
                return false;
            }
        } else if (property.equals("attackersBandedWith")) {
            if (card.equals(source)) {
                // You don't band with yourself
                return false;
            }
            AttackingBand band = combat == null ? null : combat.getBandOfAttacker(source);
            if (band == null || !band.getAttackers().contains(card)) {
                return false;
            }
        } else if (property.equals("hadToAttackThisCombat")) {
            AttackRequirement e = combat == null ? null : combat.getAttackConstraints().getRequirements().get(card);
            if (e == null || !e.hasRequirement() || !e.getAttacker().equalsWithGameTimestamp(card)) {
                return false;
            }
        } else if (property.equals("couldAttackButNotAttacking")) {
            if (!game.getPhaseHandler().isPlayerTurn(controller)) return false;
            return CombatUtil.couldAttackButNotAttacking(combat, card);
        } else if (property.equals("linkedCastSA")) {
            if (card.getCastSA() == null) {
                return false;
            }
            if (AbilityUtils.isUnlinkedFromCastSA(spellAbility, card)) {
                return false;
            }
        } else if (property.startsWith("kicked")) {
            // CR 607.2i check cost is linked
            if (AbilityUtils.isUnlinkedFromCastSA(spellAbility, card)) {
                return false;
            }
            if (property.equals("kicked")) {
                if (card.getKickerMagnitude() == 0) {
                    return false;
                }
            } else {
                String s = property.split("kicked ")[1];
                if ("1".equals(s) && !card.isOptionalCostPaid(OptionalCost.Kicker1)) return false;
                if ("2".equals(s) && !card.isOptionalCostPaid(OptionalCost.Kicker2)) return false;
            }
        } else if (property.equals("bargained")) {
            if (card.getCastSA() == null) {
                return false;
            }
            if (AbilityUtils.isUnlinkedFromCastSA(spellAbility, card)) {
                return false;
            }
            return card.getCastSA().isBargained();
        } else if (property.equals("surged")) {
            if (card.getCastSA() == null) {
                return false;
            }
            if (AbilityUtils.isUnlinkedFromCastSA(spellAbility, card)) {
                return false;
            }
            return card.getCastSA().isSurged();
        } else if (property.equals("blitzed")) {
            if (card.getCastSA() == null) {
                return false;
            }
            if (AbilityUtils.isUnlinkedFromCastSA(spellAbility, card)) {
                return false;
            }
            return card.getCastSA().isBlitz();
        } else if (property.equals("dashed")) {
            if (card.getCastSA() == null) {
                return false;
            }
            if (AbilityUtils.isUnlinkedFromCastSA(spellAbility, card)) {
                return false;
            }
            return card.getCastSA().isDash();
        } else if (property.equals("escaped")) {
            if (card.getCastSA() == null) {
                return false;
            }
            return card.getCastSA().isEscape();
        } else if (property.equals("emerged")) {
            if (card.getCastSA() == null) {
                return false;
            }
            return card.getCastSA().isEmerge();
        } else if (property.equals("evoked")) {
            if (card.getCastSA() == null) {
                return false;
            }
            if (AbilityUtils.isUnlinkedFromCastSA(spellAbility, card)) {
                return false;
            }
            return card.getCastSA().isEvoke();
        } else if (property.equals("PromisedGift")) {
            // Do we need this isUnlinked thing like these others?
            if (card.getCastSA() == null) {
                return false;
            }
            return card.getCastSA().isGiftPromised();
        } else if (property.equals("Teamwork")) {
            if (card.getCastSA() == null) {
                return false;
            }
            return card.getCastSA().isTeamwork();
        } else if (property.equals("impended")) {
            if (card.getCastSA() == null) {
                return false;
            }
            if (AbilityUtils.isUnlinkedFromCastSA(spellAbility, card)) {
                return false;
            }
            return card.getCastSA().isImpending();
        } else if (property.equals("prowled")) {
            if (card.getCastSA() == null) {
                return false;
            }
            if (AbilityUtils.isUnlinkedFromCastSA(spellAbility, card)) {
                return false;
            }
            return card.getCastSA().isProwl();
        } else if (property.equals("spectacle")) {
            if (card.getCastSA() == null) {
                return false;
            }
            if (AbilityUtils.isUnlinkedFromCastSA(spellAbility, card)) {
                return false;
            }
            return card.getCastSA().isSpectacle();
        } else if (property.equals("sneaked")) {
            if (card.getCastSA() == null) {
                return false;
            }
            if (AbilityUtils.isUnlinkedFromCastSA(spellAbility, card)) {
                return false;
            }
            return card.getCastSA().isSneak();
        } else if (property.equals("foretold")) {
            if (!card.isForetold()) {
                return false;
            }
        } else if (property.equals("warped")) {
            if (!card.isWarped()) {
                return false;
            }
        } else if (property.equals("webSlinged")) {
            if (!card.isWebSlinged()) {
                return false;
            }
        } else if (property.equals("CrewedThisTurn")) {
            if (!hasTimestampMatch(card, source.getCrewedByThisTurn())) return false;
        } else if (property.equals("CrewedBySourceThisTurn")) {
            if (!hasTimestampMatch(source, card.getCrewedByThisTurn())) return false;
        } else if (property.equals("HasDevoured")) {
            if (card.getDevouredCards().isEmpty()) {
                return false;
            }
        } else if (property.equals("harnessed")) {
            if (!card.isHarnessed()) {
                return false;
            }
        } else if (property.equals("IsMonstrous")) {
            if (!card.isMonstrous()) {
                return false;
            }
        } else if (property.equals("IsUnearthed")) {
            if (!card.isUnearthed()) {
                return false;
            }
        } else if (property.equals("IsRenowned")) {
            if (!card.isRenowned()) {
                return false;
            }
        } else if (property.equals("IsSolved")) {
            if (!card.isSolved()) {
                return false;
            }
        } else if (property.equals("fromChosenPlane")) {
            // Minnea, Planar Tourist: its printing's set is on the chosen plane
            if (card.getPrintingPlane() == null || !card.getPrintingPlane().equalsIgnoreCase(source.getChosenType())) {
                return false;
            }
        } else if (property.equals("releasedInChosenYear")) {
            // The Generational Historian: this printing's set came out in the chosen year
            if (!source.hasChosenNumber() || CardPrintings.releaseYear(card) != source.getChosenNumber()) {
                return false;
            }
        } else if (property.equals("notOriginallyArtifactCreature")) {
            // Memnarchitect: its own characteristics, before any effect, don't make it an artifact creature
            final forge.card.CardTypeView base = card.getCurrentState().getType();
            if (base.isArtifact() && base.isCreature()) {
                return false;
            }
        } else if (property.equals("hasWrittenName")) {
            if (card.getWrittenName() == null) {
                return false;
            }
        } else if (property.equals("writtenNameAllows")) {
            // ______'s mana: a spell of the creature type or card type in its name ("Gavin's Dragon and Sorceries"),
            // or one whose name begins with the first letter of that first name
            final String written = source.getWrittenName();
            if (written == null || !written.contains("'s ") || !written.contains(" and ")) {
                return false;
            }
            final String first = written.substring(0, written.indexOf("'s "));
            final String creatureType = written.substring(written.indexOf("'s ") + 3, written.lastIndexOf(" and "));
            final String plural = written.substring(written.lastIndexOf(" and ") + 5);
            final String cardType = plural.endsWith("ies") ? plural.substring(0, plural.length() - 3) + "y"
                    : plural.endsWith("s") ? plural.substring(0, plural.length() - 1) : plural;
            final boolean typed = card.getType().hasCreatureType(creatureType) || card.getType().hasStringType(cardType);
            final boolean initial = !first.isEmpty() && card.getName().toUpperCase().startsWith(first.substring(0, 1).toUpperCase());
            if (!typed && !initial) {
                return false;
            }
        } else if (property.equals("addsMana")) {
            // The Salubrious Philosopher's mana base: cards that add mana, by a mana ability or as a spell
            if (!addsMana(card)) {
                return false;
            }
        } else if (property.equals("removalSpell")) {
            // The Salubrious Philosopher's removal: instants and sorceries that can damage, destroy, or exile opposing
            // permanents
            if (!(card.isInstant() || card.isSorcery()) || !isRemoval(card)) {
                return false;
            }
        } else if (property.equals("blackOrSilverSymbol")) {
            // Sixth Stage of Magic Design: its printing's expansion symbol is black or silver
            if (!CardPrintings.hasBlackOrSilverSymbol(card)) {
                return false;
            }
        } else if (property.equals("unsharedKeywordOrAbilityWord")) {
            // Second Stage of Magic Design: it has a keyword or ability word, and no permanent its controller
            // controls or card in their graveyard shares one with it
            final java.util.Set<String> own = AbilityUtils.keywordsAndAbilityWordsOf(card);
            if (own.isEmpty()) {
                return false;
            }
            final CardCollection others = new CardCollection(sourceController.getCardsIn(ZoneType.Battlefield));
            others.addAll(sourceController.getCardsIn(ZoneType.Graveyard));
            for (final Card other : others) {
                if (!other.equals(card) && !java.util.Collections.disjoint(own, AbilityUtils.keywordsAndAbilityWordsOf(other))) {
                    return false;
                }
            }
        } else if (property.equals("wouldCounterASpell")) {
            // The Countering Runner: a spell that would counter a spell
            boolean counters = false;
            for (final SpellAbility spell : card.getSpellAbilities()) {
                for (SpellAbility part = spell.isSpell() ? spell : null; part != null && !counters; part = part.getSubAbility()) {
                    counters = part.getApi() == forge.game.ability.ApiType.Counter;
                }
            }
            if (!counters) {
                return false;
            }
        } else if (property.equals("StartingDeck")) {
            // The Wheeling Runner: it started the game in its owner's deck
            if (!card.isStartingDeckCard()) {
                return false;
            }
        } else if (property.equals("InFamily")) {
            // Retto, Family Racer: one of the five names its controller wrote down this game
            if (!(sourceController.getMatchNote("Family:" + game.getId()) instanceof List<?> family)
                    || family.stream().noneMatch(n -> card.sharesNameWith(String.valueOf(n)))) {
                return false;
            }
        } else if (property.equals("notKnownUnsigned")) {
            // The Collector: signed, or not asked about yet (SignatureEffect asks when it resolves)
            final String signer = forge.game.ability.effects.SignatureEffect.knownSigner(card);
            if (signer != null && signer.isEmpty()) {
                return false;
            }
        } else if (property.equals("hasChosenWatermark")) {
            // The Faction Dragon: the chosen faction's watermark
            if (!source.hasChosenType() || card.getWatermarks().stream().noneMatch(source.getChosenType()::equalsIgnoreCase)) {
                return false;
            }
        } else if (property.equals("allChosenColors")) {
            // The Strixhaven-Lorwyn Rover: "both the chosen college's colors"
            for (final String color : source.getChosenColors()) {
                if (!card.getColor().hasAnyColor(forge.card.MagicColor.fromName(color))) {
                    return false;
                }
            }
            if (!source.hasChosenColor()) {
                return false;
            }
        } else if (property.equals("planeUnclear")) {
            // a printing from a set on several planes, or none, which only its caster can vouch for
            if (card.getPrintingPlane() != null) {
                return false;
            }
        } else if (property.equals("OnAdventure")) {
            // Adventurer Beguiler: an adventurer card exiled by its own adventure
            if (!card.isOnAdventure()) {
                return false;
            }
        } else if (property.equals("IsSaddled")) {
            if (!card.isSaddled()) {
                return false;
            }
        } else if (property.equals("SaddledThisTurn")) {
            if (!hasTimestampMatch(card, source.getSaddledByThisTurn())) return false;
        } else if (property.equals("VisitedThisTurn")) {
            if (!card.wasVisitedThisTurn()) {
                return false;
            }
        } else if (property.equals("IsSuspected")) {
            if (!card.isSuspected()) {
                return false;
            }
        } else if (property.equals("IsPrepared")) {
            if (!card.isPrepared()) {
                return false;
            }
        } else if (property.equals("IsRemembered")) {
            if (!source.isRemembered(card)) {
                return false;
            }
        } else if (property.equals("IsImprinted")) {
            if (!source.hasImprintedCard(card)) {
                return false;
            }
        } else if (property.equals("IsGoaded")) {
            if (!card.isGoaded()) {
                return false;
            }
        } else if (property.equals("FullyUnlocked")) {
            if (card.getUnlockedRooms().size() < 2) {
                return false;
            }
        } else if (property.startsWith("canReceiveCounters")) {
            if (!card.canReceiveCounters(CounterType.getType(property.split(" ")[1]))) {
                return false;
            }
        } else if (property.equals("canBeTurnedFaceUp")) {
            if (!card.canBeTurnedFaceUp()) {
                return false;
            }
        } else if (property.equals("canBeBeamedUp")) {
            if (StaticAbilityCantBeBeamedUp.cantBeBeamedUp(card, spellAbility)) {
                return false;
            }
        } else if (property.equals("NoAbilities")) {
            if (!card.hasNoAbilities()) {
                return false;
            }
        } else if (property.equals("castKeyword")) {
            SpellAbility castSA = card.getCastSA();
            if (castSA == null) {
                return false;
            }
            // intrinsic keyword might be a new one when the zone changes
            if (castSA.isIntrinsic()) {
                // so just check if the static is intrinsic too
                if (!spellAbility.isIntrinsic()) {
                    return false;
                }
            } else {
                // otherwise check for keyword object
                return Objects.equals(castSA.getKeyword(), spellAbility.getKeyword());
            }
        } else if (property.equals("CastSaSource")) {
            SpellAbility castSA = card.getCastSA();
            if (castSA == null) {
                return false;
            }
            if (!castSA.equals(source.getCastSA())) {
                return false;
            }
        } else if (property.startsWith("CastSa")) {
            SpellAbility castSA = card.getCastSA();
            if (castSA == null) {
                return false;
            }
            String v = property.substring(7);
            if (!castSA.isValid(v, sourceController, source, spellAbility)) {
                return false;
            }
        } else if (property.equals("Banked")) {
            if (card.getBank() == 0) {
                return false;
            }
        } else if (property.equals("BankedEarlier")) {
            if (card.getBank() != 2) {
                return false;
            }
        } else if (property.equals("AdjacentToSource")) {
            // Defender of the Queue: right next to the source in its controller's line
            if (!forge.game.player.Positioning.adjacent(card, source)) {
                return false;
            }
        } else if (property.startsWith("inBandGE")) {
            // Chatzuk, Mighty Guitarist: attacking in a band of at least N creatures
            final forge.game.combat.Combat bandCombat = card.getGame().getCombat();
            final forge.game.combat.AttackingBand band = bandCombat == null ? null : bandCombat.getBandOfAttacker(card);
            if (band == null || band.getAttackers().size() < Integer.parseInt(property.substring(8))) {
                return false;
            }
        } else if (property.equals("TaughtBySource")) {
            // Teach: the creature the source was taught to, while both stay where they are
            final Card taught = source.getTaughtTo();
            if (taught == null || !source.isInZone(ZoneType.Exile) || !taught.equalsWithGameTimestamp(card)) {
                return false;
            }
        } else if (property.startsWith("SecretMission_")) {
            // Marchesa's Surprise Party: the mission its owner secretly chose this game (GameAction)
            if (card.getOwner() == null || !Integer.valueOf(property.substring(14)).equals(card.getOwner().getGameNote("SecretMission:" + card.getId()))) {
                return false;
            }
        } else if (property.startsWith("wasCastFrom")) {
            boolean byYou = property.contains("ByYou");
            String strZone = property.substring(11);
            Player zoneOwner = null;
            if (property.contains("Your")) {
                strZone = strZone.substring(4);
                zoneOwner = sourceController;
            }
            if (property.contains("Their")) {
                strZone = strZone.substring(5);
                zoneOwner = controller;
            }
            if (byYou) {
                strZone = strZone.substring(0, strZone.indexOf("ByYou", 0));
            }
            final ZoneType realZone = ZoneType.smartValueOf(strZone);
            if (card.getCastFrom() == null || card.getCastSA() == null || (zoneOwner != null && !card.getCastFrom().getPlayer().equals(zoneOwner))
                    || (byYou && !sourceController.equals(card.getCastSA().getActivatingPlayer()))
                    || realZone != card.getCastFrom().getZoneType()) {
                return false;
            }
        } else if (property.startsWith("wasCast")) {
            if (!card.wasCast()) {
                return false;
            }
            if (property.contains("ByYou") && card.getCastSA() != null && !sourceController.equals(card.getCastSA().getActivatingPlayer())) {
                return false;
            }
        } else if (property.startsWith("set")) {
            final String setCode = property.substring(3, 6);
            if (card.getName().isEmpty()) {
                return false;
            }
            final PaperCard setCard = StaticData.instance().getCommonCards().getCardFromEditions(card.getName(),
                    CardDb.CardArtPreference.ORIGINAL_ART_ALL_EDITIONS);
            if (setCard != null && !setCard.getEdition().equals(setCode)) {
                return false;
            }
        } else if (property.startsWith("inZone")) {
            final String strZone = property.substring(6);
            final ZoneType realZone = ZoneType.smartValueOf(strZone);
            // lki last zone does fall back to this zone
            final Zone lkiZone = lki.getLastKnownZone();

            if (lkiZone == null || !lkiZone.is(realZone)) {
                return false;
            }
        } else if (property.startsWith("inRealZone")) {
            final String strZone = property.substring(10);
            final ZoneType realZone = ZoneType.smartValueOf(strZone);

            if (!card.isInZone(realZone)) {
                return false;
            }
        } else if (property.equals("IsCommander")) {
            if (!card.isCommander()) {
                return false;
            }
        } else if (property.equals("IsPartner")) {
            // "its partner" (Teamwork): the source's owner's other commander
            if (card.equals(source) || !card.isCommander() || !source.isCommander()
                    || !card.getOwner().equals(source.getOwner())) {
                return false;
            }
        } else if (property.equals("NoOtherCommanderCastFromCommandZone")) {
            if (card.getOwner().isCommanderLockedInCommandZone(card)) {
                return false;
            }
        } else if (property.startsWith("NotedFor")) {
            final String key = property.substring("NotedFor".length());
            for (String note : sourceController.getNotesForName(key)) {
                if (note.equals("Name:" + card.getName())) {
                    return true;
                }
                if (note.equals("Id:" + card.getId())) {
                    return true;
                }
            }
            return false;
        } else if (property.equals("NotedColor")) {
            // Should Regicide be hardcoded here or part of the property?
            String colors = sourceController.getDraftNotes().get("Regicide");
            if (colors == null) {
                return false;
            }
            return (colors.contains("white") && card.getColor().hasWhite()) ||
                    (colors.contains("blue") && card.getColor().hasBlue()) ||
                    (colors.contains("black") && card.getColor().hasBlack()) ||
                    (colors.contains("red") && card.getColor().hasRed()) ||
                    (colors.contains("green") && card.getColor().hasGreen());
        } else if (property.equals("NotedNameNobleBanneret")) {
            String names = sourceController.getDraftNotes().get("Noble Banneret");
            if (names == null || names.isEmpty()) {
                return false;
            }
            List<String> nameList = Lists.newArrayList(names.split(";"));

            return nameList.contains(card.getName());
        } else if (property.equals("NotedNameAetherSearcher")) {
            String names = sourceController.getDraftNotes().get("Aether Searcher");
            if (names == null || names.isEmpty()) {
                return false;
            }
            List<String> nameList = Lists.newArrayList(names.split(";"));

            return nameList.contains(card.getName());
        } else if (property.equals("NotedNameSmugglerCaptain")) {
            String names = sourceController.getDraftNotes().get("Smuggler Captain");
            if (names == null || names.isEmpty()) {
                return false;
            }
            List<String> nameList = Lists.newArrayList(names.split(";"));

            return nameList.contains(card.getName());
        } else if (property.equals("NotedGuessPhantasm")) {
            String names = sourceController.getDraftNotes().get("Spire Phantasm");
            return names != null && !names.isEmpty();
        } else if (property.equals("NotedTypes")) {
            // Should Paliano Vanguard be hardcoded here or part of the property?
            String types = sourceController.getDraftNotes().get("Paliano Vanguard");
            if (types == null || types.isEmpty()) {
                return false;
            }
            List<String> typeList = Lists.newArrayList(types.split(","));

            return card.getType().getCreatureTypes().stream().anyMatch(typeList::contains);
        } else if (property.startsWith("Triggered")) {
            if (spellAbility instanceof SpellAbility) {
                final String key = property.substring(9);
                SpellAbility sa = (SpellAbility) spellAbility;
                Object o = sa.getRootAbility().getTriggeringObject(AbilityKey.fromString(key));
                boolean found = false;
                if (o != null) {
                    if (o instanceof CardCollection) {
                        found = ((CardCollection) o).contains(card);
                    } else {
                        found = card.equals(o);
                    }
                }
                if (!found) {
                    return false;
                }
            } else {
                return false;
            }
        } else if (property.startsWith("NotDefined")) {
            final String key = property.substring("NotDefined".length());
            if (AbilityUtils.getDefinedCards(source, key, spellAbility).contains(card)) {
                return false;
            }
        } else if (property.equals("CanPayManaCost")) {
            if (!(spellAbility instanceof SpellAbility)) {
                return false;
            }
            final class CheckCanPayManaCost {
                private List<Mana> manaPaid;
                private List<ManaCostShard> manaCost;
                // check shards recursively
                boolean checkShard(int index) {
                    if (index >= manaCost.size()) {
                        return true;
                    }
                    ManaCostShard shard = manaCost.get(index);
                    // ignore X cost
                    if (shard == ManaCostShard.X) {
                        return checkShard(index + 1);
                    }
                    for (int i = 0; i < manaPaid.size(); i++) {
                        Mana mana = manaPaid.get(i);
                        if (shard.isColor(mana.getColor()) || (shard.isSnow() && mana.isSnow())) {
                            manaPaid.remove(i);
                            if (checkShard(index + 1)) {
                                return true;
                            }
                            manaPaid.add(i, mana);
                        }
                        if (shard.isGeneric() && !shard.isSnow()) {
                            // Handle 2 generic mana
                            if (shard.getCmc() == 2) {
                                manaCost.add(ManaCostShard.GENERIC);
                            }
                            manaPaid.remove(i);
                            if (checkShard(index + 1)) {
                                return true;
                            }
                            manaPaid.add(i, mana);
                            if (shard.getCmc() == 2) {
                                manaCost.remove(manaCost.size() - 1);
                            }
                        }
                    }
                    return false;
                }
                boolean check() {
                    manaPaid = Lists.newArrayList(((SpellAbility)spellAbility).getPayingMana());
                    manaCost = Lists.newArrayList(card.getManaCost());
                    Collections.sort(manaCost);
                    //It seems the above codes didn't add generic mana cost ?
                    //Add generic cost below to fix it.
                    int genericCost = card.getManaCost().getGenericCost();
                    while (genericCost-- > 0) {
                        manaCost.add(ManaCostShard.GENERIC);
                    }
                    return checkShard(0);
                }
            }
            return new CheckCanPayManaCost().check();
        } else if (!card.getCurrentState().hasProperty(property, sourceController, source, spellAbility)) {
            return false;
        }
        return true;
    }

    /**
     * A card's printed collector number as a number, for the Unhinged cards that care about it.
     * Numbers can carry decoration ("12a", "F13", "117*"), so only the digits count.
     * <p>
     * Tokens count too: they're printed with collector numbers of their own and Forge records them
     * (see the [tokens] section of an edition file), reached through the same getPaperCard call.
     * Since token sets number from 1, a token will usually be the lowest number on the battlefield.
     * Only something with no printed number at all sorts as no number rather than as zero.
     */
    private static int collectorNumberValue(final Card card) {
        final IPaperCard pc = card.getPaperCard();
        if (pc == null) {
            return Integer.MAX_VALUE;
        }
        final String digits = pc.getCollectorNumber().replaceAll("\\D", "");
        if (digits.isEmpty()) {
            return Integer.MAX_VALUE;
        }
        try {
            // a collector number is printed on the card too, so it's subject to a number change
            final int printed = Integer.parseInt(digits);
            return card.getGame() == null ? printed : card.getGame().changeNumber(printed);
        } catch (final NumberFormatException e) {
            return Integer.MAX_VALUE;
        }
    }

    private static boolean sharesCompleteWord(final Card a, final Card b) {
        final Set<String> words = completeWords(a.getDisplayName());
        for (final String w : completeWords(b.getDisplayName())) {
            if (words.contains(w)) {
                return true;
            }
        }
        return false;
    }

    // Words are split on spaces only: a hyphenated word is one complete word (Unstable FAQ,
    // Everythingamajig: Five-Finger Discount doesn't find Five-Alarm Fire), and so is a possessive -
    // splitting "Urza's" at the apostrophe made a word "s" that every other possessive shared.
    // Punctuation at the edges (the comma in "Ral, Izzet Viceroy", a split card's "//") isn't part
    // of a word.
    public static Set<String> completeWords(final String name) {
        final Set<String> words = new java.util.HashSet<>();
        for (final String token : name.toLowerCase().replace('’', '\'').split("\\s+")) {
            final String w = token.replaceAll("^[^\\p{L}\\p{N}]+|[^\\p{L}\\p{N}]+$", "");
            if (!w.isEmpty()) {
                words.add(w);
            }
        }
        return words;
    }

    private static int countLetters(final String name) {
        int letters = 0;
        for (int i = 0; i < name.length(); i++) {
            if (Character.isLetter(name.charAt(i))) {
                letters++;
            }
        }
        return letters;
    }

    private static boolean hasHalfSymbol(final Card card) {
        if (card.hasHalfPower() || card.hasHalfToughness()) {
            return true;
        }
        final ManaCost cost = card.getManaCost();
        if (cost != null) {
            for (final ManaCostShard shard : cost) {
                if (shard.isHalf()) {
                    return true;
                }
            }
        }
        final String text = card.getOracleText();
        return text != null && text.indexOf('½') >= 0;
    }

    private static boolean hasTimestampMatch(final Card card, final CardCollectionView coll) {
        if (coll == null) {
            return false;
        }
        boolean match = false;
        for (Card c : coll) {
            if (c.equalsWithGameTimestamp(card)) {
                match = true;
                break;
            }
        }
        return match;
    }

    /** The word, exactly and as a whole word, in the card's rules text (as for Nocturno) or type line. */
    public static boolean rulesTextOrTypeHasWord(final Card card, final String word) {
        final String w = word.trim();
        if (w.isEmpty()) {
            return false;
        }
        String rules = card.getTextBoxOracle().replace("\\n", "\n").replaceAll("\\([^)]*\\)", " ");
        if (!card.getName().isEmpty()) {
            rules = rules.replace(card.getName(), " ");
        }
        return java.util.regex.Pattern.compile("\\b" + java.util.regex.Pattern.quote(w) + "\\b",
                java.util.regex.Pattern.CASE_INSENSITIVE).matcher(rules + "\n" + card.getType().toString()).find();
    }

    private static boolean addsMana(final Card card) {
        if (!card.getManaAbilities().isEmpty()) {
            return true;
        }
        for (final SpellAbility spell : card.getSpellAbilities()) {
            for (SpellAbility part = spell; part != null; part = part.getSubAbility()) {
                if (part.getApi() == forge.game.ability.ApiType.Mana) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isRemoval(final Card card) {
        for (final SpellAbility spell : card.getSpellAbilities()) {
            if (!spell.isSpell()) {
                continue;
            }
            for (SpellAbility part = spell; part != null; part = part.getSubAbility()) {
                final forge.game.ability.ApiType api = part.getApi();
                if (api == null) {
                    continue;
                }
                final String tgts = part.getParamOrDefault("ValidTgts", "");
                switch (api) {
                    case DealDamage:
                        // a permanent among what it can be aimed at, not only players
                        if (tgts.matches(".*\\b(Any|Card|Permanent|Creature|Planeswalker|Battle|Artifact|Enchantment|Land)\\b.*")
                                || part.hasParam("Defined") && !part.getParam("Defined").contains("Player")) {
                            return true;
                        }
                        break;
                    case DamageAll:
                        if (part.hasParam("ValidCards")) {
                            return true;
                        }
                        break;
                    case Destroy:
                    case DestroyAll:
                        return true;
                    case ChangeZone:
                    case ChangeZoneAll:
                        if ("Exile".equals(part.getParam("Destination")) && part.getParamOrDefault("Origin", "Battlefield").contains("Battlefield")) {
                            return true;
                        }
                        break;
                    default:
                        break;
                }
            }
        }
        return false;
    }

    /** A whole word (case-insensitive) in the card's name, type line or rules text (Bicycle Elemental). */
    public static boolean hasWord(final Card card, final String word) {
        // getOracleText keeps its line breaks escaped
        final String text = (card.getName() + " " + card.getType() + " " + card.getOracleText()).replace("\\n", " ");
        return java.util.regex.Pattern.compile("(?<![\\p{L}'])" + java.util.regex.Pattern.quote(word.trim()) + "(?![\\p{L}'])",
                java.util.regex.Pattern.CASE_INSENSITIVE).matcher(text).find();
    }
}
