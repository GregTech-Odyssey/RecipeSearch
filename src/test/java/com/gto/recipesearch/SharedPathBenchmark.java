package com.gto.recipesearch;

import org.openjdk.jmh.annotations.*;

import java.util.ArrayList;

@State(Scope.Thread)
public class SharedPathBenchmark {

    @Param({"1", "64", "1024"})
    public int recipesPerPath;

    private final ArrayList<TestRecipe> recipes = new ArrayList<>(4096);

    @Setup
    public void setup() {
        for (int i = 0; i < 4096; i++) {
            var ingredients = new IntLongMap(2);
            ingredients.add(1 + i / recipesPerPath, 1);
            ingredients.add(-1, 1 + i % recipesPerPath);
            recipes.add(new TestRecipe(ingredients));
        }
    }

    @Benchmark
    public TestRecipeDB build() {
        return AbstractRecipeDB.build(new TestRecipeDB(), recipes);
    }
}
