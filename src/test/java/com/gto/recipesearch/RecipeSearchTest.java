package com.gto.recipesearch;

import it.unimi.dsi.fastutil.objects.Reference2ObjectOpenHashMap;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.*;

class RecipeSearchTest {

    // ---------- helpers ----------

    /** 交替的 id, amount 对构造配方 */
    private static TestRecipe recipe(int... pairs) {
        IntLongMap map = new IntLongMap();
        for (int i = 0; i < pairs.length; i += 2) {
            map.add(pairs[i], pairs[i + 1]);
        }
        return new TestRecipe(map);
    }

    /** 交替的 id, amount 对构造背包 */
    private static IntLongMap inventory(int... pairs) {
        IntLongMap map = new IntLongMap();
        for (int i = 0; i < pairs.length; i += 2) {
            map.add(pairs[i], pairs[i + 1]);
        }
        return map;
    }

    private static TestRecipeDB build(List<TestRecipe> recipes) {
        return TestRecipeDB.build(new TestRecipeDB(), recipes);
    }

    private static Set<TestRecipe> searchAll(TestRecipeDB db, IntLongMap inventory) {
        Set<TestRecipe> found = new HashSet<>();
        db.search(inventory, inventory.toIntArray(), TestRecipeDB.matches(inventory)).forEach(found::add);
        return found;
    }

    @Test
    void singleInputKeepsCountsAndAllInventoryKeys() {
        var a = recipe(4, 1, 4, 2);
        var b = recipe(4, 1);
        var c = recipe(-7, 1);
        var d = recipe(-7, 2);
        var db = build(List.of(a, b, c, d, a));
        assertTrue(db.isSingleInput());
        var hit = inventory(4, 1);
        assertSame(b, db.findAnyMatch(hit, hit.toIntArray(), TestRecipeDB.matches(hit)));
        assertEquals(List.of(b), db.search(hit, hit.toIntArray(), TestRecipeDB.matches(hit)).stream().toList());
        for (var inv : List.of(inventory(4, 3, -7, 2), inventory(4, 3, -7, 2, 99, 1))) {
            var results = db.search(inv, inv.toIntArray(), TestRecipeDB.matches(inv)).stream().toList();
            assertEquals(4, results.size());
            assertEquals(Set.of(a, b, c, d), Set.copyOf(results));
        }
    }

    @Test
    void referenceIndexCombinesGroupsByIdentityAndHonorsFallback() {
        var a = recipe(1, 1);
        var b = recipe(2, 4);
        var fallback = recipe();
        var db = build(List.of(a, b, fallback));
        var first = new String("item");
        var second = new String("item");
        var ids = new Reference2ObjectOpenHashMap<String, int[]>();
        ids.put(first, new int[]{1, 99, 2});
        ids.put(second, new int[]{2});
        var index = db.indexByReference(ids);
        ids.clear();
        Predicate<TestRecipe> enough = r -> r.ingredientTable == null || r.ingredientTable.matchSingle(2);
        assertSame(a, index.findAnyMatch(first, enough));
        assertSame(fallback, index.findAnyMatch(second, enough));
        assertSame(b, index.findAnyMatch(second, r -> true));
        assertSame(fallback, index.findAnyMatch(new String("item"), r -> true));
        assertNull(index.findAnyMatch(first, r -> false));
        assertEquals(List.of(a, b, fallback), index.search(first, r -> true).stream().toList());
        var results = new ArrayList<TestRecipe>();
        index.search(first, enough).forEach(results::add);
        assertEquals(List.of(a, fallback), results);
        assertEquals(List.of(fallback), db.search(IntLongMap.EMPTY, new int[0], enough).stream().toList());
    }

    @Test
    void flatIndexSharesSingleLeavesAndMergesMixedGroups() {
        var a = recipe(1, 1);
        var b = recipe(2, 1);
        var c = recipe(2, 2);
        var db = build(List.of(a, b, c));
        assertInstanceOf(Node.RecipeLeaf.class, db.rootBranch.get(1));
        assertInstanceOf(Node.RecipeListLeaf.class, db.rootBranch.get(2));
        var ids = new Reference2ObjectOpenHashMap<Object, int[]>();
        ids.put(a, new int[]{1});
        ids.put(b, new int[]{1, 2});
        var references = db.indexByReference(ids);
        var one = references.search(a, r -> true);
        assertSame(db.rootBranch.get(1), one.drainingNode);
        assertSame(a, one.findAny());
        assertFalse(one.hasNext());
        var all = new ArrayList<TestRecipe>();
        references.search(a, r -> true).forEach(all::add);
        assertEquals(List.of(a), all);
        var mixed = references.search(b, r -> true);
        assertSame(a, mixed.findAny());
        mixed.forEach(all::add);
        assertEquals(3, all.size());
        assertEquals(Set.of(a, b, c), Set.copyOf(all));
        assertSame(c, references.findAnyMatch(b, r -> r == c));
        for (int[] keys : List.of(new int[]{2, 1}, new int[]{2, 1, 3})) {
            var inv = inventory(1, 1, 2, 2, 3, 1);
            assertSame(db.search(inv, keys, r -> true).findAny(), db.findAnyMatch(inv, keys, r -> true));
            assertSame(a, db.findAnyMatch(inv, keys, r -> r == a));
            assertNull(db.findAnyMatch(inv, keys, r -> false));
        }
    }

    @Test
    void pooledSearcherSwitchesBetweenDirectAndTreeQueries() {
        var a = recipe(1, 1);
        var b = recipe(1, 2);
        var db = build(List.of(a, b));
        var inv = inventory(1, 2);
        var searcher = db.search(inv, inv.toIntArray(), r -> true);
        assertNotNull(searcher.findAny());
        var both = recipe(1, 1, 2, 1);
        AbstractRecipeDB.build(db, List.of(a, both));
        assertFalse(db.isSingleInput());
        assertThrows(IllegalStateException.class, () -> db.indexByReference(new Reference2ObjectOpenHashMap<>()));
        inv.add(2, 1);
        searcher.reset(db.maxSearchDepth, db.rootBranch, inv, inv.toIntArray(), r -> true, null);
        assertEquals(Set.of(a, both), Set.copyOf(searcher.stream().toList()));
        AbstractRecipeDB.build(db, List.of(b));
        searcher.reset(db.maxSearchDepth, db.rootBranch, inv, new int[]{1}, r -> true, null);
        assertSame(b, searcher.findAny());
        assertNull(searcher.findAny());
        searcher.reset(db.maxSearchDepth, db.rootBranch, inv, new int[]{2}, r -> true, null);
        assertFalse(searcher.hasNext());
        AbstractRecipeDB.build(db, List.of());
        assertFalse(db.isSingleInput());
    }

    @Test
    void scalarIngredientPreservesLongAmountsInFlatAndMixedDatabases() {
        var ingredients = new IntLongMap();
        ingredients.set(-17, Long.MAX_VALUE);
        var target = new TestRecipe(ingredients);
        var db = build(List.of(target));
        for (int round = 0; round < 2; round++) {
            var inv = new IntLongMap();
            inv.set(-17, Long.MAX_VALUE - 1);
            assertFalse(target.ingredientTable.matchSingle(Long.MAX_VALUE - 1));
            assertTrue(searchAll(db, inv).isEmpty());
            inv.set(-17, Long.MAX_VALUE);
            assertTrue(target.ingredientTable.matchSingle(Long.MAX_VALUE));
            assertEquals(Set.of(target), searchAll(db, inv));
            if (round == 0) AbstractRecipeDB.build(db, List.of(target, recipe(-17, 1, 2, 1)));
        }
    }

    @Test
    void sharedPathsKeepEveryCandidateAndRejectInsufficientAmounts() {
        var recipes = new ArrayList<TestRecipe>();
        for (int i = 1; i <= 513; i++) recipes.add(recipe(1, i, 2, 1));
        var db = build(recipes);
        var inv = inventory(1, 513, 2, 1);
        var found = db.search(inv, inv.toIntArray(), TestRecipeDB.matches(inv)).stream().toList();
        assertEquals(recipes.size(), found.size());
        assertEquals(Set.copyOf(recipes), Set.copyOf(found));
        assertEquals(Set.copyOf(recipes.subList(0, 17)), searchAll(db, inventory(1, 17, 2, 1)));
    }

    @Test
    void singleChildLookupResumesAfterHitAndAfterRejectedCandidates() {
        var a = recipe(1, 1, 2, 1);
        var b = recipe(1, 2, 2, 1);
        var db = build(List.of(a, b));
        var parent = (Node.BranchNode<TestRecipe>) db.rootBranch.value()[0];
        var child = parent.branch();
        assertEquals(1, child.size());
        assertSame(child.value()[0], child.get(child.key()[0]));
        var inv = inventory(1, 1, 2, 1, 3, 1, 4, 1);
        var keys = inv.toIntArray();
        assertEquals(List.of(a), db.search(inv, keys, TestRecipeDB.matches(inv)).stream().toList());
        assertNull(db.findAnyMatch(inv, keys, r -> false));
        assertEquals(Set.of(a), searchAll(db, inv));
        inv.set(1, 2);
        assertEquals(Set.of(a, b), searchAll(db, inv));
        assertEquals(2, db.search(inv, keys, r -> true).stream().count());
        var miss = inventory(3, 1, 4, 1, 5, 1);
        miss.add(db.rootBranch.key()[0], 1);
        assertNull(db.findAnyMatch(miss, miss.toIntArray(), r -> true));
    }

    @Test
    void forkRetainsAllChildrenAtTheSmallBranchThreshold() {
        for (int count : new int[]{2, 4, 5, 32}) {
            var recipes = new ArrayList<TestRecipe>();
            var inv = inventory(-1, 1);
            for (int i = 1; i <= count; i++) {
                recipes.add(recipe(-1, 1, i, 1));
                inv.add(i, 1);
                // Make the shared prefix strictly rarer than each child.
                for (int j = 0; j < count; j++) recipes.add(recipe(i, 2));
            }
            var db = build(recipes);
            var parent = (Node.BranchNode<TestRecipe>) db.rootBranch.get(-1);
            assertEquals(count, parent.branch().size());
            assertEquals(count >= 5, parent.branch() instanceof Branch.HashBranch);
            assertEquals(count, searchAll(db, inv).size());
            assertEquals(count, db.search(inv, inv.toIntArray(), TestRecipeDB.matches(inv)).stream().count());
        }
    }

    @Test
    void wideBitmapIsRestoredOnBacktrackAndResetAfterEarlyReturn() {
        var recipes = new ArrayList<TestRecipe>();
        for (int i = 1; i <= 130; i++) {
            for (int j = 131; j <= 259; j++) recipes.add(recipe(i, 1, j, 1));
        }
        var db = build(recipes);
        var inv = new IntLongMap();
        int[] keys = new int[130];
        for (int i = 0; i < keys.length; i++) {
            keys[i] = i == 0 ? 1 : i == 64 ? 2 : i == 129 ? 131 : 300 + i;
            inv.add(keys[i], 1);
        }
        var searcher = new RecipeSearcher<TestRecipe>();
        searcher.reset(db.maxSearchDepth, db.rootBranch, inv, keys, r -> true, null);
        assertSame(recipes.get(0), searcher.findAny());
        searcher.reset(db.maxSearchDepth, db.rootBranch, inv, keys, r -> true, null);
        assertEquals(List.of(recipes.get(0), recipes.get(129)), searcher.stream().toList());
        var found = new ArrayList<TestRecipe>();
        searcher.reset(db.maxSearchDepth, db.rootBranch, inv, keys, r -> true, null);
        searcher.forEach(found::add);
        assertEquals(List.of(recipes.get(0), recipes.get(129)), found);
    }

    // ---------- basic matching ----------

    @Test
    void exactMatchIsFound() {
        TestRecipe target = recipe(11, 4, 22, 2);
        TestRecipeDB db = build(List.of(target));
        assertTrue(searchAll(db, inventory(11, 4, 22, 2)).contains(target));
    }

    @Test
    void surplusInventoryStillMatches() {
        TestRecipe target = recipe(11, 4, 22, 2);
        TestRecipeDB db = build(List.of(target));
        assertTrue(searchAll(db, inventory(11, 10, 22, 10)).contains(target));
    }

    @Test
    void insufficientQuantityMisses() {
        TestRecipe target = recipe(11, 4, 22, 2);
        TestRecipeDB db = build(List.of(target));
        assertFalse(searchAll(db, inventory(11, 3, 22, 2)).contains(target));
    }

    @Test
    void missingIngredientMisses() {
        TestRecipe target = recipe(11, 4, 22, 2);
        TestRecipeDB db = build(List.of(target));
        assertFalse(searchAll(db, inventory(11, 100)).contains(target));
    }

    @Test
    void unrelatedInventoryMisses() {
        TestRecipe target = recipe(11, 4);
        TestRecipeDB db = build(List.of(target));
        assertTrue(searchAll(db, inventory(99, 1)).isEmpty());
    }

    // ---------- shared prefixes ----------

    @Test
    void recipesSharingPrefixAreAllFound() {
        TestRecipe a = recipe(11, 1);
        TestRecipe b = recipe(11, 1, 22, 1);
        TestRecipe c = recipe(11, 1, 22, 1, 33, 1);
        TestRecipeDB db = build(List.of(a, b, c));
        Set<TestRecipe> found = searchAll(db, inventory(11, 1, 22, 1, 33, 1));
        assertTrue(found.contains(a));
        assertTrue(found.contains(b));
        assertTrue(found.contains(c));
    }

    @Test
    void partialPrefixOnlyFindsSubset() {
        TestRecipe only11 = recipe(11, 1);
        TestRecipe needs22 = recipe(11, 1, 22, 1);
        TestRecipeDB db = build(List.of(only11, needs22));
        Set<TestRecipe> found = searchAll(db, inventory(11, 1));
        assertTrue(found.contains(only11));
        assertFalse(found.contains(needs22));
    }

    // ---------- findAny ----------

    @Test
    void findAnyMatchReturnsRecipeOrNull() {
        TestRecipe target = recipe(11, 4);
        TestRecipeDB db = build(List.of(target));
        IntLongMap hit = inventory(11, 4);
        assertSame(target, db.findAnyMatch(hit, hit.toIntArray(), TestRecipeDB.matches(hit)));
        IntLongMap miss = inventory(99, 1);
        assertNull(db.findAnyMatch(miss, miss.toIntArray(), TestRecipeDB.matches(miss)));
    }

    // ---------- unindexed (empty) recipes ----------

    @Test
    void emptyRecipeIsMatchedByAnyInventory() {
        TestRecipe empty = recipe();
        TestRecipeDB db = build(List.of(empty));
        assertTrue(searchAll(db, inventory()).contains(empty));
        assertTrue(searchAll(db, inventory(1, 1, 2, 2)).contains(empty));
    }

    @Test
    void emptyRecipeIsFoundViaFallback() {
        TestRecipe empty = recipe();
        TestRecipe normal = recipe(1, 1);
        TestRecipeDB db = build(List.of(empty, normal));
        Predicate<TestRecipe> predicate = TestRecipeDB.matches(inventory());
        List<TestRecipe> viaFallback = new ArrayList<>();
        db.searchFallback(predicate).forEach(viaFallback::add);
        assertTrue(viaFallback.contains(empty));
        assertFalse(viaFallback.contains(normal));
    }

    @Test
    void emptyRecipeLibrarySearchDoesNotCrash() {
        // 回归：全空配方库 + 空背包搜索不应 NPE / 越界；空配方应被命中
        TestRecipe empty = recipe();
        TestRecipeDB db = build(List.of(empty));
        Set<TestRecipe> found = searchAll(db, inventory());
        assertTrue(found.contains(empty));
    }

    // ---------- deep recipes (multi-word skip set) ----------

    @Test
    void shallowTreeKeepsPositionsZeroAnd64DistinctAcrossResets() {
        // 65 roots, each with 64 children, force both levels to probe by input.
        var recipes = new ArrayList<TestRecipe>(65 * 64);
        for (int i = 1; i <= 65; i++) {
            for (int j = 66; j <= 129; j++) recipes.add(recipe(i, 1, j, 1));
        }
        var db = build(recipes);
        var inv = new IntLongMap(65);
        int[] keys = new int[65];
        for (int i = 1; i < 64; i++) {
            keys[i] = 200 + i;
            inv.add(keys[i], 1);
        }
        inv.add(1, 1);
        inv.add(66, 1);
        var searcher = new RecipeSearcher<TestRecipe>();
        for (int pos : new int[]{64, 0, 64}) {
            keys[pos] = 1;
            keys[64 - pos] = 66;
            searcher.reset(db.maxSearchDepth, db.rootBranch, inv, keys, r -> true, null);
            assertSame(recipes.get(0), searcher.findAny());
            assertNull(searcher.findAny());
            assertEquals(Set.of(recipes.get(0)), searchAll(db, inv));
        }
    }

    @Test
    void deepRecipeBeyondSingleWordSkipIsFound() {
        int depth = 70; // > 64：触发 SearchFrame 多字位图与帧栈扩容
        IntLongMap ingredients = new IntLongMap();
        IntLongMap inventory = new IntLongMap();
        for (int id = 0; id < depth; id++) {
            ingredients.add(id, 1);
            inventory.add(id, 1);
        }
        TestRecipe target = new TestRecipe(ingredients);
        TestRecipeDB db = build(List.of(target));
        assertTrue(searchAll(db, inventory).contains(target));
    }

    @Test
    void deepRecipeMissesWhenOneIngredientMissing() {
        int depth = 70;
        IntLongMap ingredients = new IntLongMap();
        IntLongMap inventory = new IntLongMap();
        for (int id = 0; id < depth; id++) {
            ingredients.add(id, 1);
            if (id != 40) inventory.add(id, 1); // 缺 id=40
        }
        TestRecipe target = new TestRecipe(ingredients);
        TestRecipeDB db = build(List.of(target));
        assertTrue(searchAll(db, inventory).isEmpty());
    }

    // ---------- consumption styles ----------

    @Test
    void streamReturnsSameMatches() {
        TestRecipe a = recipe(1, 1);
        TestRecipe b = recipe(1, 1, 2, 1);
        TestRecipeDB db = build(List.of(a, b));
        IntLongMap inventory = inventory(1, 1, 2, 1);
        long count = db.search(inventory, inventory.toIntArray(), TestRecipeDB.matches(inventory)).stream().count();
        assertEquals(2, count);
    }

    @Test
    void iteratorProtocolYieldsSameMatches() {
        TestRecipe a = recipe(1, 1);
        TestRecipe b = recipe(1, 1, 2, 1);
        TestRecipeDB db = build(List.of(a, b));
        IntLongMap inventory = inventory(1, 1, 2, 1);
        List<TestRecipe> found = new ArrayList<>();
        for (TestRecipe recipe : db.search(inventory, inventory.toIntArray(), TestRecipeDB.matches(inventory))) {
            found.add(recipe);
        }
        assertEquals(2, found.size());
        assertTrue(found.contains(a));
        assertTrue(found.contains(b));
    }

    @Test
    void searcherIsSingleUse() {
        TestRecipeDB db = build(List.of(recipe(1, 1)));
        IntLongMap inventory = inventory(1, 1);
        RecipeSearcher<TestRecipe> searcher = db.search(inventory, inventory.toIntArray(), TestRecipeDB.matches(inventory));
        List<TestRecipe> first = new ArrayList<>();
        searcher.forEach(first::add);
        assertEquals(1, first.size());
        assertFalse(searcher.hasNext());
    }

    // ---------- build robustness ----------

    @Test
    void buildRejectsNullRecipesSilently() {
        TestRecipe a = recipe(1, 1);
        TestRecipeDB db = TestRecipeDB.build(new TestRecipeDB(), Arrays.asList(a, null, recipe(2, 2)));
        IntLongMap inventory = inventory(1, 1, 2, 2);
        assertEquals(2, searchAll(db, inventory).size());
    }
}
