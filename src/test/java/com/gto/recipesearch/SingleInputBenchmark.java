package com.gto.recipesearch;

import it.unimi.dsi.fastutil.objects.Reference2ObjectOpenHashMap;
import org.openjdk.jmh.annotations.*;

import java.util.ArrayList;
import java.util.function.Predicate;

@State(Scope.Thread)
public class SingleInputBenchmark {

    @Param({"1", "4"})
    public int recipesPerKey;

    private final int[] multiple = {1, 2, 3, 4};
    private final IntLongMap inventory = new IntLongMap(4);
    private final Predicate<TestRecipe> matches = TestRecipeDB.matches(inventory);
    private final ArrayList<TestRecipe> recipes = new ArrayList<>(4096);
    private final Reference2ObjectOpenHashMap<Object, int[]> ids = new Reference2ObjectOpenHashMap<>();
    private final Object[] items = new Object[1024];
    private final IntLongMap available = new IntLongMap(1);
    private final Predicate<TestRecipe> predicate = TestRecipeDB.matches(available);
    private final Predicate<TestRecipe> matchesSingle = recipe -> recipe.ingredientTable.matchSingle(recipesPerKey);
    private TestRecipeDB db;
    private ReferenceIndex<Object, TestRecipe> references;
    private int cursor;

    @Setup
    public void setup() {
        for (int id : multiple) inventory.add(id, 1);
        for (int i = 0; i < items.length; i++) {
            items[i] = new Object();
            ids.put(items[i], new int[]{i + 1});
            for (int n = 1; n <= recipesPerKey; n++) {
                var map = new IntLongMap(1);
                map.add(i + 1, n);
                recipes.add(new TestRecipe(map));
            }
        }
        db = build();
        references = db.indexByReference(ids);
    }

    @Benchmark
    public TestRecipeDB build() {
        return AbstractRecipeDB.build(new TestRecipeDB(), recipes);
    }

    @Benchmark
    public Object viaReference() {
        return references.findAnyMatch(items[cursor++ & 1023], matchesSingle);
    }

    @Benchmark
    public Object severalKeys() {
        return db.findAnyMatch(inventory, multiple, matches);
    }

    @Benchmark
    public Object viaId() {
        int[] keys = ids.get(items[cursor++ & 1023]);
        available.clear();
        available.add(keys[0], recipesPerKey);
        return db.findAnyMatch(available, keys, predicate);
    }
}
