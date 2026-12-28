package com.gto.recipesearch;

import it.unimi.dsi.fastutil.Pair;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntArrays;
import it.unimi.dsi.fastutil.objects.Reference2ObjectMap;
import it.unimi.dsi.fastutil.objects.Reference2ReferenceMaps;
import it.unimi.dsi.fastutil.objects.Reference2ReferenceOpenHashMap;

import java.util.*;
import java.util.function.Predicate;

/**
 * Base class for a recipe database: builds the search index from a collection of recipes
 * and exposes the query entry points.
 *
 * <p>
 * Single-key recipes share a flat index. If any recipe needs multiple distinct
 * keys, the database builds a rarity-ordered trie instead. Unindexed recipes
 * are searched after indexed candidates in both modes.
 */
@SuppressWarnings("unused")
public abstract class AbstractRecipeDB<R> {

    public static <R, DB extends AbstractRecipeDB<R>> DB build(DB database, Collection<R> recipes) {
        database.clear();
        var ingredientTables = new Reference2ReferenceOpenHashMap<R, Pair<IntLongMap, IngredientTable>>(recipes.size());
        Int2IntOpenHashMap frequencyMap = new Int2IntOpenHashMap();
        recipes.forEach(recipe -> database.collectRecipeData(frequencyMap, ingredientTables, recipe));
        finishBuild(database, frequencyMap, ingredientTables);
        database.finishBuild();
        return database;
    }

    private static <R> void finishBuild(AbstractRecipeDB<R> db, Int2IntOpenHashMap frequencies, Reference2ReferenceOpenHashMap<R, Pair<IntLongMap, IngredientTable>> tables) {
        if (db.maxSearchDepth == 1) {
            var index = new SingleInputBranch<R>(frequencies.size());
            Reference2ReferenceMaps.fastForEach(tables, entry -> {
                var table = (IngredientTable.Single) entry.getValue().right();
                index.add(table.id, entry.getKey(), frequencies);
            });
            db.rootBranch = index;
        } else {
            var tasks = new ArrayList<Runnable>();
            Reference2ReferenceMaps.fastForEach(tables, entry -> {
                var pair = entry.getValue();
                if (!(pair.right() instanceof IngredientTable.Single)) db.reorderByFrequency(frequencies, pair);
                db.addToBranch(tasks, entry.getKey(), pair.right());
            });
            db.rootBranch = db.rootBranch.optimize();
            tasks.forEach(Runnable::run);
        }
    }

    public boolean isSingleInput() {
        return rootBranch instanceof SingleInputBranch;
    }

    /** Build once after loading. Each identity key maps to distinct alternative ingredient ids. */
    public <K> ReferenceIndex<K, R> indexByReference(Reference2ObjectMap<K, int[]> ids) {
        if (!(rootBranch instanceof SingleInputBranch<R> index)) throw new IllegalStateException("Requires a single-input database");
        return new ReferenceIndex<>(this, index, ids);
    }

    protected Branch<R> rootBranch;
    protected List<R> unindexedSerial;
    protected List<R> unindexedParallel;
    protected int maxSearchDepth;
    protected int minParallelThreshold = 1000;

    protected abstract IntLongMap extractIngredientMap(R recipe);

    protected abstract void setIngredientTable(R recipe, IngredientTable table);

    protected boolean supportsParallel(R recipe) {
        return true;
    }

    public R findAnyMatch(IntLongMap available, int[] searchKeys, Predicate<R> predicate) {
        R foundRecipe = rootBranch instanceof SingleInputBranch<R> index ?
                index.findAny(available, searchKeys, predicate) :
                new RecipeSearcher<>(maxSearchDepth, rootBranch, available, searchKeys, predicate, null).findAny();
        return foundRecipe != null ? foundRecipe : findFallback(predicate);
    }

    R findFallback(Predicate<R> predicate) {
        R foundRecipe;
        if (!unindexedParallel.isEmpty()) {
            foundRecipe = findInParallel(unindexedParallel, predicate);
            if (foundRecipe != null) return foundRecipe;
        }
        if (!unindexedSerial.isEmpty()) {
            return findInSerial(unindexedSerial, predicate);
        }
        return null;
    }

    protected static <R> R findInParallel(List<R> recipes, Predicate<R> predicate) {
        return recipes.parallelStream().filter(predicate).findAny().orElse(null);
    }

    protected static <R> R findInSerial(List<R> recipes, Predicate<R> predicate) {
        for (R recipe : recipes) {
            if (predicate.test(recipe)) return recipe;
        }
        return null;
    }

    public Iterator<R> createFallbackIterator(Predicate<R> predicate) {
        Iterator<R> parallelIterator = unindexedParallel.isEmpty() ? null : unindexedParallel.parallelStream().filter(predicate).iterator();
        Iterator<R> serialIterator = unindexedSerial.isEmpty() ? null : IteratorUtil.filter(unindexedSerial.iterator(), predicate);
        if (parallelIterator == null) return serialIterator;
        if (serialIterator == null) return parallelIterator;
        return IteratorUtil.concat(parallelIterator, serialIterator);
    }

    public Iterable<R> searchFallback(Predicate<R> predicate) {
        Iterator<R> iterator = createFallbackIterator(predicate);
        return iterator == null ? Collections.emptyList() : IteratorUtil.asIterable(iterator);
    }

    public RecipeSearcher<R> search(IntLongMap available, int[] searchKeys, Predicate<R> predicate) {
        return new RecipeSearcher<>(maxSearchDepth, rootBranch, available, searchKeys, predicate, createFallbackIterator(predicate));
    }

    protected void finishBuild() {
        if (unindexedParallel.size() < minParallelThreshold) {
            unindexedSerial.addAll(unindexedParallel);
            unindexedParallel = Collections.emptyList();
        }
        if (unindexedSerial.isEmpty()) {
            unindexedSerial = Collections.emptyList();
        }
    }

    protected void addToBranch(List<Runnable> branchBuildTasks, R recipe, IngredientTable table) {
        if (table instanceof IngredientTable.Single single) {
            addLeaf(branchBuildTasks, recipe, single.id, rootBranch);
        } else {
            addToBranch(branchBuildTasks, recipe, table.ids.length, table.ids, rootBranch);
        }
    }

    protected void addToBranch(List<Runnable> branchBuildTasks, R recipe, int depth, int[] keys, Branch<R> branch) {
        var current = branch;
        for (int i = 0; i < depth - 1; i++) {
            int id = keys[i];
            var existing = current.get(id);
            var node = Node.createBranch(branchBuildTasks, existing);
            if (node != existing) putNode(current, id, node);
            current = Node.childBranch(branchBuildTasks, (Node.BranchNode<R>) node, keys[i + 1]);
        }
        addLeaf(branchBuildTasks, recipe, keys[depth - 1], current);
    }

    private static <R> void addLeaf(List<Runnable> tasks, R recipe, int id, Branch<R> branch) {
        var existing = branch.get(id);
        var leaf = Node.createLeaf(tasks, existing, recipe);
        if (leaf != existing) putNode(branch, id, leaf);
    }

    private static <R> void putNode(Branch<R> branch, int id, Node<R> node) {
        if (branch instanceof Branch.HashBranch.ArrayBranch<R> single) {
            single.key()[0] = id;
            single.value()[0] = node;
        } else {
            ((Branch.HashBranch<R>) branch).put(id, node);
        }
    }

    protected void collectRecipeData(Int2IntOpenHashMap frequencyMap, Reference2ReferenceOpenHashMap<R, Pair<IntLongMap, IngredientTable>> ingredientTables, R recipe) {
        if (recipe == null) return;
        IntLongMap ingredientMap = extractIngredientMap(recipe);
        int size = ingredientMap.size();
        if (size == 0) {
            if (supportsParallel(recipe)) {
                unindexedParallel.add(recipe);
            } else {
                unindexedSerial.add(recipe);
            }
            return;
        }
        maxSearchDepth = Math.max(maxSearchDepth, size);
        IngredientTable table = size == 1 ? ingredientMap.singleIngredient() : new IngredientTable(ingredientMap.toIntArray());
        setIngredientTable(recipe, table);
        if (ingredientTables.put(recipe, Pair.of(ingredientMap, table)) != null) return;
        if (table instanceof IngredientTable.Single single) {
            frequencyMap.addTo(single.id, 1);
        } else {
            for (int key : table.ids) frequencyMap.addTo(key, 1);
        }
    }

    protected void reorderByFrequency(Int2IntOpenHashMap frequencyMap, Pair<IntLongMap, IngredientTable> pair) {
        IntLongMap ingredientMap = pair.left();
        IngredientTable table = pair.right();
        int[] keys = table.ids;
        IntArrays.stableSort(keys, (a, b) -> Integer.compare(frequencyMap.get(a), frequencyMap.get(b)));
        int keyCount = keys.length;
        long[] amounts = new long[keyCount];
        for (int i = 0; i < keyCount; i++) {
            amounts[i] = ingredientMap.get(keys[i]);
        }
        table.amounts = amounts;
    }

    public void clear() {
        rootBranch = Branch.create();
        unindexedSerial = new ArrayList<>();
        unindexedParallel = new ArrayList<>();
        maxSearchDepth = 0;
    }
}
