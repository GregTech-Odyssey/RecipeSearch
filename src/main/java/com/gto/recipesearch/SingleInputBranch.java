package com.gto.recipesearch;

import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;

import java.util.function.Predicate;

/** Flat ID index. Retains the Branch API for inventories with several keys. */
final class SingleInputBranch<R> extends Branch.HashBranch<R> {

    SingleInputBranch(int size) {
        super(size);
    }

    Node.Leaf<R> leaf(int id) {
        return (Node.Leaf<R>) get(id);
    }

    @SuppressWarnings("unchecked")
    void add(int id, R recipe, Int2IntOpenHashMap counts) {
        var leaf = leaf(id);
        if (leaf == null) {
            // After the first insert the count becomes the next write position.
            int count = counts.put(id, 1);
            if (count == 1) {
                put(id, new Node.RecipeLeaf<>(recipe));
            } else {
                R[] recipes = (R[]) new Object[count];
                recipes[0] = recipe;
                put(id, new Node.RecipeListLeaf<>(recipes));
            }
        } else {
            ((Node.RecipeListLeaf<R>) leaf).recipes[counts.addTo(id, 1)] = recipe;
        }
    }

    R findAny(IntLongMap available, int[] inputs, Predicate<R> predicate) {
        // Match SearchFrame's probe order, without allocating a frame for a flat index.
        if (inputs.length <= size()) {
            for (int id : inputs) {
                var leaf = leaf(id);
                if (leaf == null) continue;
                R result = leaf.findAny(predicate);
                if (result != null) return result;
            }
        } else {
            int[] ids = key();
            var leaves = value();
            for (int i = 0; i < ids.length; i++) {
                if (!available.containsKey(ids[i])) continue;
                R result = ((Node.Leaf<R>) leaves[i]).findAny(predicate);
                if (result != null) return result;
            }
        }
        return null;
    }
}
