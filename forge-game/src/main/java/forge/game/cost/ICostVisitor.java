package forge.game.cost;

public interface ICostVisitor<T> {

    T visit(CostBehold cost);
    T visit(CostBeholdExile cost);
    T visit(CostGainControl cost);
    T visit(CostChooseColor cost);
    T visit(CostChooseCreatureType cost);
    T visit(CostCollectEvidence cost);
    T visit(CostDiscard cost);
    T visit(CostDamage cost);
    T visit(CostDraw cost);
    T visit(CostExile cost);
    T visit(CostExileFromStack cost);
    T visit(CostExiledMoveToGrave cost);
    T visit(CostExert cost);
    T visit(CostEnlist cost);
    T visit(CostFlavorAction cost);
    T visit(CostGobble cost);
    T visit(CostExileFromOutside cost);
    T visit(CostOpenBooster cost);
    T visit(CostUninstall cost);
    T visit(CostFlipCoin cost);
    T visit(CostForage cost);
    T visit(CostRollDice cost);
    T visit(CostRemoveStoredRoll cost);
    T visit(CostMill cost);
    T visit(CostAddMana cost);
    T visit(CostPayLife cost);
    T visit(CostPayEnergy cost);
    T visit(CostGiveUpLandDrop cost);
    T visit(CostChangeToughness cost);
    T visit(CostPaySpeed cost);
    T visit(CostGainLife cost);
    T visit(CostGiveFromCollection cost);
    T visit(CostPartMana cost);
    T visit(CostPromiseGift cost);
    T visit(CostPutCardToLib cost);
    T visit(CostTap cost);
    T visit(CostSacrifice cost);
    T visit(CostReturn cost);
    T visit(CostReveal cost);
    T visit(CostRevealChosen cost);
    T visit(CostRemoveAnyCounter cost);
    T visit(CostRemoveCounter cost);
    T visit(CostPutCounter cost);
    T visit(CostPutCounterYou cost);
    T visit(CostRemoveCounterYou cost);
    T visit(CostUntapType cost);
    T visit(CostUntap cost);
    T visit(CostUnattach cost);
    T visit(CostTapType cost);
    T visit(CostPayShards cost);
    T visit(CostBlight cost);

    class Base<T> implements ICostVisitor<T> {

        @Override
        public T visit(CostGiveFromCollection cost) {
            return null;
        }
        @Override
        public T visit(CostGainControl cost) {
            return null;
        }
        @Override
        public T visit(CostChooseColor cost) {
            return null;
        }
        @Override
        public T visit(CostChooseCreatureType cost) {
            return null;
        }
        @Override
        public T visit(CostCollectEvidence cost) {
            return null;
        }
        @Override
        public T visit(CostDiscard cost) {
            return null;
        }
        @Override
        public T visit(CostBehold cost) {
            return null;
        }
        @Override
        public T visit(CostBeholdExile cost) {
            return null;
        }
        @Override
        public T visit(CostDamage cost) {
            return null;
        }
        @Override
        public T visit(CostDraw cost) {
            return null;
        }
        @Override
        public T visit(CostExile cost) {
            return null;
        }
        @Override
        public T visit(CostExileFromStack cost) {
            return null;
        }
        @Override
        public T visit(CostExiledMoveToGrave cost) {
            return null;
        }
        @Override
        public T visit(CostExert cost) {
            return null;
        }
        @Override
        public T visit(CostEnlist cost) {
            return null;
        }
        @Override
        public T visit(CostFlavorAction cost) {
            return null;
        }
        @Override
        public T visit(CostGobble cost) {
            return null;
        }
        @Override
        public T visit(CostExileFromOutside cost) {
            return null;
        }
        @Override
        public T visit(CostOpenBooster cost) {
            return null;
        }
        @Override
        public T visit(CostUninstall cost) {
            return null;
        }
        @Override
        public T visit(CostFlipCoin cost) {
            return null;
        }
        @Override
        public T visit(CostForage cost) {
            return null;
        }
        @Override
        public T visit(CostRollDice cost) {
            return null;
        }
        public T visit(CostRemoveStoredRoll cost) {
            return null;
        }
        @Override
        public T visit(CostMill cost) {
            return null;
        }
        @Override
        public T visit(CostAddMana cost) {
            return null;
        }
        @Override
        public T visit(CostPayLife cost) {
            return null;
        }
        @Override
        public T visit(CostPayEnergy cost) {
            return null;
        }
        @Override
        public T visit(CostGiveUpLandDrop cost) {
            return null;
        }
        @Override
        public T visit(CostChangeToughness cost) {
            return null;
        }
        @Override
        public T visit(CostPaySpeed cost) {
            return null;
        }
        @Override
        public T visit(CostGainLife cost) {
            return null;
        }
        @Override
        public T visit(CostPartMana cost) {
            return null;
        }
        @Override
        public T visit(CostPromiseGift cost) {
            return null;
        }
        @Override
        public T visit(CostPutCardToLib cost) {
            return null;
        }
        @Override
        public T visit(CostTap cost) {
            return null;
        }
        @Override
        public T visit(CostSacrifice cost) {
            return null;
        }
        @Override
        public T visit(CostReturn cost) {
            return null;
        }
        @Override
        public T visit(CostReveal cost) {
            return null;
        }
        @Override
        public T visit(CostRevealChosen cost) {
            return null;
        }
        @Override
        public T visit(CostRemoveAnyCounter cost) {
            return null;
        }
        @Override
        public T visit(CostRemoveCounter cost) {
            return null;
        }
        @Override
        public T visit(CostPutCounter cost) {
            return null;
        }
        @Override
        public T visit(CostPutCounterYou cost) {
            return null;
        }
        @Override
        public T visit(CostRemoveCounterYou cost) {
            return null;
        }
        @Override
        public T visit(CostUntapType cost) {
            return null;
        }
        @Override
        public T visit(CostUntap cost) {
            return null;
        }
        @Override
        public T visit(CostUnattach cost) {
            return null;
        }
        @Override
        public T visit(CostTapType cost) {
            return null;
        }
        @Override
        public T visit(CostPayShards cost) {
            return null;
        }
        @Override
        public T visit(CostBlight cost) { return null; }
    }
}
