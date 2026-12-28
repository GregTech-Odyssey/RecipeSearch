# RecipeSearch

[简体中文](README.zh-CN.md)

RecipeSearch is a Java 17 library for finding recipes in Minecraft inventories. It indexes ingredient IDs and lets the caller check quantities and dynamic conditions.

## Getting started

```groovy
repositories {
    maven { url = 'https://gtodyssey.com/maven/releases' }
}

dependencies {
    implementation 'com.gto.recipesearch:RecipeSearch:26.12.1'
}
```

Extend `AbstractRecipeDB` to extract each recipe's ingredient counts and save its compiled ingredient table. ID zero is reserved.

```java
public class MyRecipeDB extends AbstractRecipeDB<MyRecipe> {

    @Override
    protected IntLongMap extractIngredientMap(MyRecipe recipe) {
        return recipe.ingredients;
    }

    @Override
    protected void setIngredientTable(MyRecipe recipe, IngredientTable table) {
        recipe.ingredientTable = table;
    }
}
```

Build the database once per recipe reload. Use the same inventory for lookup and quantity checks. Recipes without indexed ingredients are checked separately, so include their actual matching logic in your predicate.

```java
List<MyRecipe> recipes = ...;
MyRecipeDB db = MyRecipeDB.build(new MyRecipeDB(), recipes);

IntLongMap inventory = new IntLongMap();
inventory.add(11, 10);
inventory.add(22, 10);

Predicate<MyRecipe> predicate = r -> r.ingredientTable == null || r.ingredientTable.match(inventory);

db.search(inventory, inventory.toIntArray(), predicate).forEach(System.out::println);

MyRecipe any = db.findAnyMatch(inventory, inventory.toIntArray(), predicate);
```

## Single inputs and object identity

If each indexed recipe uses just one distinct ID, the database uses a flat index and `isSingleInput()` returns true. Repeated units of one ingredient still count as one ID. Empty and fallback-only databases return false. Single ingredients store the ID and amount directly even in mixed databases. For inventories with multiple keys, use the ordinary inventory API above.

For queries by one item, expand each item into its distinct group IDs once after building. Rebuild this index when recipes or tags reload.

```java
var groups = new Reference2ObjectOpenHashMap<Item, int[]>();
groups.put(item, new int[] { 11, 22 });
ReferenceIndex<Item, MyRecipe> index = db.indexByReference(groups);

Predicate<MyRecipe> matches = r -> r.ingredientTable == null || r.ingredientTable.matchSingle(count);
MyRecipe first = index.findAnyMatch(item, matches);
index.search(item, matches).forEach(System.out::println);
```

Keys use reference equality. One group shares its existing leaf. A single recipe uses `RecipeLeaf`, while multiple recipes use a fixed array in `RecipeListLeaf`. Multiple groups merge in the supplied order and require space proportional to the number of candidates. Lookups avoid ID conversion and temporary maps. Check NBT, quantities and fallback rules in the predicate.

## Multi-input search

The database sorts ingredients by increasing frequency and builds a trie. Small branches with fewer than five keys use linear arrays. Shared candidate arrays grow as needed and are trimmed after insertion.

The iterative search probes the shorter of the input and branch key sets. Reusable frames track consumed slots with a bit mask or a shared bitmap for wide inventories. A candidate still needs to pass the predicate. If no indexed candidate matches, first-match lookup tries fallback recipes. Full traversal appends matching fallback recipes. Fallback lists support serial and parallel searches.

## Minecraft integration

[Fast Recipe Search](https://github.com/nutant233/Fast-Recipe-Search) bundles the library.

## Build and benchmarks

```bash
./gradlew build
./gradlew test
./gradlew jmh
```

The multi-input JMH benchmark builds 100,000 random recipes outside the query measurement. Configure warmup, measurement and forks in `BenchmarkRunner` or pass arguments directly.

```bash
./gradlew jmh --args="-i 3 -wi 1 -f 1"
```

Run the single-input benchmark with `./gradlew jmh --args="SingleInputBenchmark -wi 3 -i 5 -w 300ms -r 300ms -f 1 -bm avgt -tu ns -prof gc"`.

Use `./gradlew jmh --args="SharedPathBenchmark -wi 3 -i 5 -w 250ms -r 300ms -f 1 -bm avgt -tu ns -prof gc"` to compare build time and allocation for 4,096 two-input recipes with 1, 64 or 1,024 recipes per path.

Default results are printed and saved to `build/reports/jmh/benchmark-result.txt`.

## Project structure

```
src/main/java/com/gto/recipesearch/
├── AbstractRecipeDB.java
├── SingleInputBranch.java
├── ReferenceIndex.java
├── Branch.java
├── Node.java
├── RecipeSearcher.java
├── SearchFrame.java
├── IngredientTable.java
├── IntLongMap.java
└── IteratorUtil.java

src/test/java/com/gto/recipesearch/
├── RecipeSearchBenchmark.java
├── SingleInputBenchmark.java
├── SharedPathBenchmark.java
└── BenchmarkRunner.java
```
