package com.gto.recipesearch;

/**
 * Required ingredient IDs and quantities. A single ingredient is stored inline.
 * Multiple ingredients are ordered by global rarity, rarest first.
 *
 * <p>
 * Serves both as the trie lookup key (the id array) and as the final quantity check
 * ({@link #match}) once a candidate recipe is reached.
 */
public sealed class IngredientTable {

    static final class Single extends IngredientTable {

        final int id;
        private final long amount;

        Single(int id, long amount) {
            super(null);
            this.id = id;
            this.amount = amount;
        }

        @Override
        public boolean matchSingle(long available) {
            return available >= amount;
        }

        @Override
        public boolean match(IntLongMap inventory) {
            return inventory.get(id) >= amount;
        }
    }

    final int[] ids;
    long[] amounts;

    public IngredientTable(int[] ids) {
        this.ids = ids;
    }

    /** Quantity check for a candidate returned by a single-input index. */
    public boolean matchSingle(long amount) {
        return amount >= amounts[0];
    }

    /**
     * @return whether the given inventory map satisfies every required amount of this
     *         recipe
     */
    public boolean match(IntLongMap inventory) {
        final int[] ids = this.ids;
        final long[] amounts = this.amounts;
        for (int i = ids.length - 1; i >= 0; i--) {
            if (inventory.get(ids[i]) < amounts[i]) {
                return false;
            }
        }
        return true;
    }
}
