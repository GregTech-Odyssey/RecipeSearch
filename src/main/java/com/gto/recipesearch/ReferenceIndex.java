package com.gto.recipesearch;

import it.unimi.dsi.fastutil.objects.Reference2ObjectMap;
import it.unimi.dsi.fastutil.objects.Reference2ObjectMaps;
import it.unimi.dsi.fastutil.objects.Reference2ObjectOpenHashMap;

import java.util.function.Predicate;

/**
 * Object-identity lookup for one build of a single-input database. Rebuild this
 * index with the database. Predicates still decide quantities and dynamic rules.
 */
public final class ReferenceIndex<K, R> {

    private final AbstractRecipeDB<R> database;
    private final Reference2ObjectOpenHashMap<K, Node.Leaf<R>> leaves;

    ReferenceIndex(AbstractRecipeDB<R> database, SingleInputBranch<R> index, Reference2ObjectMap<K, int[]> ids) {
        this.database = database;
        leaves = new Reference2ObjectOpenHashMap<>(ids.size());
        Reference2ObjectMaps.fastForEach(ids, entry -> {
            var leaf = merge(index, entry.getValue());
            if (leaf != null) leaves.put(entry.getKey(), leaf);
        });
    }

    @SuppressWarnings("unchecked")
    private static <R> Node.Leaf<R> merge(SingleInputBranch<R> index, int[] ids) {
        Node.Leaf<R> last = null;
        int size = 0;
        for (int id : ids) {
            var leaf = index.leaf(id);
            if (leaf == null) continue;
            last = leaf;
            size += leaf.size();
        }
        if (last == null || size == last.size()) return last;
        R[] recipes = (R[]) new Object[size];
        int offset = 0;
        for (int id : ids) {
            var leaf = index.leaf(id);
            if (leaf == null) continue;
            leaf.copyTo(recipes, offset);
            offset += leaf.size();
        }
        return new Node.RecipeListLeaf<>(recipes);
    }

    public R findAnyMatch(K key, Predicate<R> predicate) {
        var leaf = leaves.get(key);
        R found = leaf == null ? null : leaf.findAny(predicate);
        return found != null ? found : database.findFallback(predicate);
    }

    public RecipeSearcher<R> search(K key, Predicate<R> predicate) {
        return new RecipeSearcher<>(leaves.get(key), predicate, database.createFallbackIterator(predicate));
    }
}
