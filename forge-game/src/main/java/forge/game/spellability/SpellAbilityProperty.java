package forge.game.spellability;

import forge.card.mana.ManaAtom;
import forge.game.CardTraitBase;
import forge.game.Game;
import forge.game.GameObject;
import forge.game.ability.AbilityUtils;
import forge.game.ability.ApiType;
import forge.game.card.Card;
import forge.game.card.CounterEnumType;
import forge.game.cost.Cost;
import forge.game.keyword.Keyword;
import forge.game.keyword.KeywordInterface;
import forge.game.mana.Mana;
import forge.game.mana.ManaCostBeingPaid;
import forge.game.player.Player;
import forge.game.player.PlayerCollection;
import forge.game.staticability.StaticAbility;
import forge.game.staticability.StaticAbilityCastWithFlash;
import forge.game.trigger.WrappedAbility;
import forge.game.zone.ZoneType;
import forge.util.Expressions;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

public class SpellAbilityProperty {
    /**
     * Ultimate Team-Up: whether a creature its caster controls helped to cast the spell - tapped or sacrificed to pay a
     * cost of it, tapped for it (convoke), or tapped or sacrificed for the mana spent on it.
     */
    private static boolean creatureHelpedCast(final SpellAbility sa) {
        final Player caster = sa.getActivatingPlayer();
        final java.util.function.Predicate<Card> helper = c -> c.isCreature() && c.getController().equals(caster);
        for (final String key : new String[] {"Tapped", "Sacrificed"}) {
            for (final Card c : sa.getPaidList(key)) {
                if (helper.test(c)) {
                    return true;
                }
            }
            for (final SpellAbility mana : sa.getPayingManaAbilities()) {
                for (final Card c : mana.getPaidList(key)) {
                    if (helper.test(c)) {
                        return true;
                    }
                }
            }
        }
        if (sa.getTappedForConvoke() != null && sa.getTappedForConvoke().anyMatch(helper)) {
            return true;
        }
        return sa.getPayingMana().stream().map(Mana::getSourceCard).anyMatch(c -> c != null && helper.test(c));
    }

    public static boolean hasProperty(SpellAbility sa, Player sourceController, Card source, String property, CardTraitBase spellAbility) {
        if (property.equals("MakesToken")) {
            return makesToken(sa);
        } else if (property.equals("CastSpell")) {
            // a spell that was cast, not a copy (Ral's Vanguard ruling: copies don't count)
            final SpellAbility root = sa.getRootAbility();
            return root.isSpell() && !root.isCopied() && !root.getHostCard().isCopiedSpell();
        } else if (property.equals("ManaAbility")) {
            return sa.isManaAbility();
        } else if (property.equals("withoutXCost")) {
            return !sa.costHasManaX();
        } else if (property.startsWith("XCost")) {
            String comparator = property.substring(5, 7);
            int y = AbilityUtils.calculateAmount(sa.getHostCard(), property.substring(7), sa);
            return Expressions.compare(sa.getXManaCostPaid() == null ? 0 : sa.getXManaCostPaid(), comparator, y);
        } else if (property.startsWith("CountersRemovedToPay")) {
            String comparator = property.substring(20, 22);
            int y = AbilityUtils.calculateAmount(sa.getHostCard(), property.substring(22), sa);
            Integer removed = sa.getSVarInt("CostCountersRemoved");
            return Expressions.compare(removed == null ? 0 : removed, comparator, y);
        } else if (property.equals("SacrificedToPay")) {
            return sa.getPaidList("Sacrificed").iterator().hasNext();
        } else if (property.equals("hasTapCost")) {
            Cost cost = sa.getPayCosts();
            return cost != null && cost.hasTapCost();
        } else if (property.equals("Bargain")) {
            return sa.isBargained();
        } else if (property.equals("Backup")) {
            return sa.isBackup();
        } else if (property.equals("Bestow")) {
            return sa.isBestow();
        } else if (property.equals("Blitz")) {
            return sa.isBlitz();
        } else if (property.equals("Buyback")) {
            return sa.isBuyback();
        } else if (property.equals("Craft")) {
            return sa.isCraft();
        } else if (property.equals("Crew")) {
            return sa.isCrew();
        } else if (property.equals("Saddle")) {
            return sa.isKeyword(Keyword.SADDLE);
        } else if (property.equals("Station")) {
            return sa.isKeyword(Keyword.STATION);
        } else if (property.equals("Cycling")) {
            return sa.isCycling();
        } else if (property.equals("Dash")) {
            return sa.isDash();
        } else if (property.equals("Spectacle")) {
            return sa.isSpectacle();
        } else if (property.equals("Disturb")) {
            return sa.isDisturb();
        } else if (property.equals("Embalm")) {
            return sa.isEmbalm();
        } else if (property.equals("Eternalize")) {
            return sa.isEternalize();
        } else if (property.equals("BeamMeUp")) {
            return sa.isBeamMeUp();
        } else if (property.equals("Flashback")) {
            return sa.isFlashback();
        } else if (property.equals("Flashforward")) {
            return sa.isAlternativeCost(AlternativeCost.Flashforward);
        } else if (property.equals("Harmonize")) {
            return sa.isHarmonize();
        } else if (property.equals("Jumpstart")) {
            return sa.isJumpstart();
        } else if (property.equals("WarpExile")) {
            return sa.hasParam("WarpExile");
        } else if (property.equals("JumpstartExiled")) {
            // jump-start's own exile, unless Jiffy, Vehicle Repairer says this caster's jump-start spells aren't exiled
            return sa.isJumpstart() && !forge.game.staticability.StaticAbilityJumpStartNotExiled.notExiled(sa.getActivatingPlayer());
        } else if (property.equals("Kicked")) {
            return sa.isKicked();
        } else if (property.equals("Loyalty")) {
            return sa.isPwAbility();
        } else if (property.equals("Aftermath")) {
            return sa.isAftermath();
        } else if (property.equals("PowerUp")) {
            return sa.isPowerUp();
        } else if (property.equals("MorphUp")) {
            return sa.isMorphUp();
        } else if (property.equals("ManifestUp")) {
            return sa.isManifestUp();
        } else if (property.equals("CreatureHelpedCast")) {
            return creatureHelpedCast(sa);
        } else if (property.equals("Teamwork")) {
            return sa.isTeamwork();
        } else if (property.equals("Unlock")) {
            return sa.isUnlock();
        } else if (property.equals("isTurnFaceUp")) {
            return sa.isTurnFaceUp();
        } else if (property.equals("isCastFaceDown")) {
            return sa.isCastFaceDown();
        } else if (property.equals("Unearth")) {
            return sa.isKeyword(Keyword.UNEARTH);
        } else if (property.equals("Modular")) {
            return sa.isKeyword(Keyword.MODULAR);
        } else if (property.equals("Equip")) {
            return sa.isEquip();
        } else if (property.equals("SorcerySpeed")) {
            // Terry Pin: an ability whose own text says "Activate only as a sorcery" - not a keyword's "equip only as a
            // sorcery" or a loyalty ability's timing
            return sa.isActivatedAbility() && sa.getRestrictions().isSorcerySpeed() && sa.getKeyword() == null && !sa.isPwAbility();
        } else if (property.equals("Augment")) {
            return sa.getApi() == ApiType.Augment;
        } else if (property.equals("Boast")) {
            return sa.isBoast();
        } else if (property.equals("Monstrosity")) {
            return sa.isMonstrosity();
        } else if (property.equals("Exhaust")) {
            return sa.isExhaust();
        } else if (property.equals("Mayhem")) {
            return sa.isMayhem();
        } else if (property.equals("Mutate")) {
            return sa.isMutate();
        } else if (property.equals("Ninjutsu")) {
            return sa.isNinjutsu();
        } else if (property.equals("Sneak")) {
            return sa.isSneak();
        } else if (property.equals("Foretelling")) {
            return sa.isForetelling();
        } else if (property.equals("Foretold")) {
            return sa.isForetold();
        } else if (property.equals("Plotting")) {
            return sa.isPlotting();
        } else if (property.equals("Outlast")) {
            return sa.isOutlast();
        } else if (property.equals("Modal")) {
            return sa.getApi() == ApiType.Charm;
        } else if (property.equals("ClassLevelUp")) {
            return sa.getApi() == ApiType.ClassLevelUp;
        } else if (property.equals("Daybound")) {
            return sa.isKeyword(Keyword.DAYBOUND);
        } else if (property.equals("Nightbound")) {
            return sa.isKeyword(Keyword.NIGHTBOUND);
        } else if (property.equals("Warp")) {
            return sa.isWarp();
        } else if (property.equals("Ward")) {
            return sa.isKeyword(Keyword.WARD);
        } else if (property.equals("CumulativeUpkeep")) {
            return sa.isCumulativeUpkeep();
        } else if (property.equals("SameKeyword")) {
            if (sa.getKeyword() == null || spellAbility == null) {
                return false;
            }
            return Objects.equals(sa.getKeyword(), spellAbility.getKeyword());
        } else if (property.equals("ChapterNotLore")) {
            if (!sa.isChapter()) {
                return false;
            }
            if (sa.getChapter() == sa.getHostCard().getCounters(CounterEnumType.LORE)) {
                return false;
            }
        } else if (property.equals("EffectSourceAbility")) {
            if (!source.isImmutable()) {
                return false;
            }
            if (source.getEffectSourceAbility() == null) {
                return false;
            }
            SpellAbility root = source.getEffectSourceAbility().getRootAbility();
            if (root instanceof WrappedAbility wa) {
                root = wa.getWrappedAbility();
            }
            sa = sa.getRootAbility();
            if (sa instanceof WrappedAbility wa) {
                sa = wa.getWrappedAbility();
            }
            if (!sa.equals(root)) {
                return false;
            }
        } else if (property.equals("LastChapter")) {
            return sa.isLastChapter();
        } else if (property.equals("AdditionalCostPaid")) {
            // Spare Changeling: kicker, buyback and the like, or a part of a spell's cost that isn't mana
            if (sa.getOptionalCosts().iterator().hasNext()) {
                return true;
            }
            return sa.isSpell() && sa.getPayCosts() != null
                    && sa.getPayCosts().getCostParts().stream().anyMatch(p -> !(p instanceof forge.game.cost.CostPartMana));
        } else if (property.equals("AlternativeOrFree")) {
            // Htbr, Racetrack Referee: cast for an alternative cost or without paying its mana cost
            if (sa.getAlternativeCost() == null && !sa.hasParam("WithoutManaCost")) {
                return false;
            }
        } else if (property.equals("paidPhyrexianMana")) {
            return sa.getSpendPhyrexianMana() > 0;
        } else if (property.startsWith("ManaSpentBy")) {
            String[] k = property.split(" ", 2);
            PlayerCollection spenders = AbilityUtils.getDefinedPlayers(source, k[1], spellAbility);
            return sa.getPayingMana().stream().anyMatch(m -> spenders.contains(m.getPlayer()));
        } else if (property.startsWith("ManaSpent")) {
            String[] k = property.split(" ", 2);
            String comparator = k[1].substring(0, 2);
            int y = AbilityUtils.calculateAmount(source, k[1].substring(2), spellAbility);
            return Expressions.compare(sa.getTotalManaSpent(), comparator, y);
        } else if (property.equals("HasReminderText")) {
            return hasReminderText(sa);
        } else if (property.equals("RainbowManaSpent")) {
            // {Z}, "one mana from any source that could add two or more colors of mana"
            return sa.getPayingMana().stream().anyMatch(Mana::isFromMultiColorSource);
        } else if (property.startsWith("ManaFrom")) {
            String fromWhat = property.substring(8);
            String[] parts = null;
            if (fromWhat.contains("_")) {
                parts = fromWhat.split("_");
                fromWhat = parts[0];
            }
            int toFind = parts != null ? AbilityUtils.calculateAmount(source, parts[1], spellAbility) : 1;
            int found = 0;
            for (Mana m : sa.getPayingMana()) {
                final Card manaSource = m.getSourceCard();
                if (manaSource != null) {
                    if (manaSource.isValid(fromWhat, sourceController, source, spellAbility)) {
                        found++;
                        if (found == toFind) {
                            break;
                        }
                    }
                }
            }
            return (found == toFind);
        } else if (property.equals("MayPlaySource")) {
            StaticAbility m = sa.getMayPlay();
            if (m == null) {
                return false;
            }
            return source.equals(m.getHostCard());
        } else if (property.equals("MayPlaySpendLoyalty")) {
            // Ashiok, Genderfear: cast with the permission that lets loyalty be spent as mana
            return sa.getMayPlay() != null && sa.getMayPlay().hasParam("MayPlaySpendLoyalty");
        } else if (property.equals("KeywordSource")) {
            if (sa.getKeyword() == null || sa.getKeyword().getStatic() == null) {
                return false;
            }
            return source.equals(sa.getKeyword().getStatic().getHostCard());
        } else if (property.startsWith("singleTarget")) {
            // this doesn't allow a second target, even if same object
            int num = 0;
            for (TargetChoices tc : sa.getAllTargetChoices()) {
                num += tc.size();
                if (num > 1) {
                    return false;
                }
            }
            if (num != 1) {
                return false;
            }
        } else if (property.startsWith("numTargets")) {
            Set<GameObject> targets = new HashSet<>();
            for (TargetChoices tc : sa.getAllTargetChoices()) {
                targets.addAll(tc);
            }
            String[] k = property.split(" ", 2);
            String comparator = k[1].substring(0, 2);
            int y = AbilityUtils.calculateAmount(sa.getHostCard(), k[1].substring(2), sa);
            return Expressions.compare(targets.size(), comparator, y);
        } else if (property.startsWith("IsTargeting")) {
            String[] k = property.split(" ", 2);
            String unescaped = k[1].replace("~", "+");
            boolean found = false;
            for (GameObject o : AbilityUtils.getDefinedObjects(source, unescaped, spellAbility)) {
                if (sa.getRootAbility().isTargeting(o)) {
                    found = true;
                    break;
                }
            }
            return found;
        } else if (property.equals("YouCtrl")) {
            return sa.getActivatingPlayer().equals(sourceController);
        } else if (property.equals("OppCtrl")) {
            return sa.getActivatingPlayer().isOpponentOf(sourceController);
        } else if (property.startsWith("cmc")) {
            int y;
            // spell was on the stack
            if (sa.getHostCard().isInZone(ZoneType.Stack)) {
                y = sa.getHostCard().getCMC();
            } else {
                y = sa.getPayCosts().getTotalMana().getCMC();
            }
            int x = AbilityUtils.calculateAmount(source, property.substring(5), spellAbility);
            if (!Expressions.compare(y, property, x)) {
                return false;
            }
        } else if (property.equals("ManaAbilityCantPaidFor")) {
            SpellAbility paidFor = sourceController.getPaidForSA();
            if (paidFor == null) {
                return false;
            }
            ManaCostBeingPaid manaCost = paidFor.getManaCostBeingPaid();
            // The following code is taken from InputPayMana.java, to determine if this mana ability can pay for SA currently being paid
            byte colorCanUse = 0;
            for (final byte color : ManaAtom.MANATYPES) {
                if (manaCost.isAnyPartPayableWith(color, sourceController.getManaPool())) {
                    colorCanUse |= color;
                }
            }
            if (manaCost.isAnyPartPayableWith((byte) ManaAtom.GENERIC, sourceController.getManaPool())) {
                colorCanUse |= ManaAtom.GENERIC;
            }
            if (sa.isManaAbilityFor(paidFor, colorCanUse)) {
                return false;
            }
        } else if (property.equals("NotOnceCopier")) {
            // The Cosplayzer: not its own copying ability (OnceCopier$), which would otherwise copy itself
            return !sa.getRootAbility().hasParam("OnceCopier");
        } else if (property.equals("LastNamedSpell")) {
            // Interrogation Robot: the half of a split card named last, not one named before
            return source.hasNamedCard() && sa.getCardState().getName().equals(source.getNamedCard());
        } else if (property.equals("NamedSpell")) {
            boolean found = false;
            for (String name : source.getNamedCards()) {
                if (sa.getCardState().getName().equals(name)) {
                    found = true;
                    break;
                }
            }
            return found;
        } else if (property.equals("otherAbility")) {
            if (sa.equals(spellAbility)) {
                return false;
            }
            if (spellAbility instanceof SpellAbility) {
                SpellAbility sourceSpell = (SpellAbility) spellAbility;
                if (sa.getRootAbility().equals(sourceSpell.getRootAbility())) {
                    return false;
                }
            }
        } else if (property.equals("CouldCastTiming")) {
            Card host = sa.getHostCard();
            Game game = host.getGame();
            if (game.getStack().isSplitSecondOnStack()) {
                return false;
            }
            // Adapted from SpellAbility.canCastTiming, to determine if the SA could be cast at the current timing (assuming the controller had priority).

            if (sourceController.canCastSorcery() || sa.getRestrictions().isInstantSpeed()) {
                return true;
            }
            if (sa.isSpell()) {
                return host.isInstant() || host.hasKeyword(Keyword.FLASH) || StaticAbilityCastWithFlash.anyWithFlash(sa, host, sourceController);
            }
            if (sa.isActivatedAbility()) {
                return !sa.isPwAbility() && !sa.getRestrictions().isSorcerySpeed();
            }
            return true;
        } else if (property.startsWith("NamedAbility")) {
            return sa.getName().equals(property.substring(12));
        } else if (sa.getHostCard() != null) {
            return sa.getHostCard().hasProperty(property, sourceController, source, spellAbility);
        }

        return true;
    }

    /**
     * Mishra's Toy Workshop - "spells and abilities that put tokens onto the battlefield".
     * <p>
     * Walks the whole sub-ability chain, since the token-making step is usually not the first one.
     * Recognizes the APIs that put a token onto the battlefield directly; a spell that makes tokens
     * only through a keyword or a later triggered ability isn't caught, which errs toward refusing
     * the mana rather than letting it pay for something it shouldn't.
     */
    private static boolean makesToken(SpellAbility sa) {
        return makesToken(sa, new HashSet<>());
    }

    /**
     * The Gaming Explainer: a spell with reminder text on its card, or an activated ability whose own line on the card has
     * some (Equip only if this card spells it out). An ability that something else granted isn't on the card, so it has none.
     */
    private static boolean hasReminderText(final SpellAbility sa) {
        final Card host = sa.getHostCard();
        if (sa.isSpell()) {
            return host.hasProperty("hasReminderText", host.getController(), host, sa);
        }
        final KeywordInterface keyword = sa.getKeyword();
        final String text = letters(sa.getParamOrDefault("SpellDescription", ""), host);
        for (final String line : host.getOracleText().split("\\\\n|\\n")) {
            if (!line.contains("(")) {
                continue;
            }
            if (keyword != null) {
                if (line.toLowerCase(java.util.Locale.ROOT).startsWith(keyword.getKeyword().toString().toLowerCase(java.util.Locale.ROOT))) {
                    return true;
                }
            } else if (!text.isEmpty() && line.contains(":") && letters(line, host).contains(text)) {
                return true;
            }
        }
        return false;
    }

    private static String letters(final String text, final Card host) {
        return text.replace("CARDNAME", host.getName()).replaceAll("\\([^)]*\\)", "").replaceAll("[^\\p{L}\\p{N}]", "")
                .toLowerCase(java.util.Locale.ROOT);
    }

    /**
     * Walks the whole ability tree, not just the sub-ability chain: a mode of a Charm, or anything
     * else hanging off additionalAbilities, makes tokens just as much as a straight sub-ability
     * does, and "choose one - create a token; or draw a card" would otherwise not count as a
     * token-maker at all.
     */
    private static boolean makesToken(SpellAbility sa, Set<SpellAbility> visited) {
        for (SpellAbility step = sa; step != null; step = step.getSubAbility()) {
            if (!visited.add(step)) {
                return false;
            }
            final ApiType api = step.getApi();
            if (api == ApiType.Token || api == ApiType.CopyPermanent || api == ApiType.Amass
                    || api == ApiType.Investigate || api == ApiType.Incubate) {
                return true;
            }
            for (SpellAbility extra : step.getAdditionalAbilities().values()) {
                if (makesToken(extra, visited)) {
                    return true;
                }
            }
            for (List<AbilitySub> list : step.getAdditionalAbilityLists().values()) {
                for (AbilitySub extra : list) {
                    if (makesToken(extra, visited)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }
}
