package com.gto.recipesearch;

import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * A node of the recipe trie. Nodes come in five shapes ({@link RecipeLeaf},
 * {@link RecipeListLeaf}, {@link BranchOnly}, {@link RecipeBranch}, {@link RecipeListBranch})
 * that encode whether the node also continues into a sub-branch and how many recipes it
 * holds directly, instead of using flags or boxed collections.
 *
 * <p>
 * {@link #createLeaf} and {@link #createBranch} are the shape transitions applied
 * while inserting: a leaf recipe becomes {@link RecipeLeaf}; adding another recipe to the
 * same node merges the lists into {@link RecipeListLeaf}; discovering a child branch
 * wraps the recipe into {@link RecipeBranch}/{@link RecipeListBranch} (or plain
 * {@link BranchOnly} when the node only branches). Branch optimizations are queued as
 * {@link Runnable}s and applied after all insertions.
 */
public interface Node<T> {

    @SuppressWarnings("unchecked")
    static <T> Node<T> createLeaf(List<Runnable> branchBuilder, Node<T> node, final T recipe) {
        if (node instanceof RecipeListLeaf<T> list) {
            list.append(branchBuilder, recipe);
            return list;
        }
        if (node instanceof RecipeLeaf<T> leaf) {
            T[] recipes = (T[]) new Object[] { leaf.recipe, recipe };
            return node instanceof RecipeBranch<T> parent ?
                    new RecipeListBranch<>(branchBuilder, parent.branch, recipes) :
                    new RecipeListLeaf<>(recipes);
        }
        if (node instanceof BranchOnly<T> parent) {
            return new RecipeBranch<>(branchBuilder, parent.branch, recipe);
        }
        return new RecipeLeaf<>(recipe);
    }

    static <T> Node<T> createBranch(List<Runnable> branchBuilder, Node<T> node) {
        if (node instanceof BranchOnly || node instanceof RecipeBranch || node instanceof RecipeListBranch) {
            return node;
        } else if (node instanceof RecipeLeaf<T> r) {
            return new RecipeBranch<>(branchBuilder, new Branch.HashBranch.ArrayBranch<>(), r.recipe);
        } else if (node instanceof RecipeListLeaf<T> rl) {
            rl.trim();
            return new RecipeListBranch<>(branchBuilder, new Branch.HashBranch.ArrayBranch<>(), rl.recipes);
        } else {
            return new BranchOnly<>();
        }
    }

    /** Promote only when the path forks. Preserve the original hash insertion order. */
    static <T> Branch<T> childBranch(List<Runnable> tasks, BranchNode<T> parent, int id) {
        var branch = parent.branch();
        if (!(branch instanceof Branch.HashBranch.ArrayBranch<T> single) || single.key()[0] == id || single.value()[0] == null) return branch;
        var hash = new Branch.HashBranch<T>();
        hash.put(single.key()[0], single.value()[0]);
        replaceBranch(parent, hash);
        tasks.add(() -> replaceBranch(parent, hash.optimize()));
        return hash;
    }

    private static <T> void replaceBranch(BranchNode<T> parent, Branch<T> branch) {
        if (parent instanceof BranchOnly<T> node) node.branch = branch;
        else if (parent instanceof RecipeBranch<T> node) node.branch = branch;
        else {
            ((RecipeListBranch<T>) parent).branch = branch;
        }
    }

    default T get(RecipeSearcher<T> context, SearchFrame<T> frame) {
        return null;
    }

    /**
     * @return whether to interrupt the traversal of this frame
     */
    default boolean forEach(RecipeSearcher<T> context, SearchFrame<T> frame, Consumer<? super T> action) {
        return false;
    }

    interface BranchNode<T> extends Node<T> {

        Branch<T> branch();

        @Override
        default T get(RecipeSearcher<T> context, SearchFrame<T> frame) {
            int depth = ++context.depth;
            if (depth == context.maxDepth) context.expansion();
            context.frames[depth].push(branch(), context.inputKeys.length - depth, frame);
            return null;
        }

        @Override
        default boolean forEach(RecipeSearcher<T> context, SearchFrame<T> frame, Consumer<? super T> action) {
            int depth = ++context.depth;
            if (depth == context.maxDepth) context.expansion();
            context.frames[depth].push(branch(), context.inputKeys.length - depth, frame);
            return true;
        }
    }

    interface Leaf<T> extends Node<T> {

        T findAny(Predicate<T> predicate);

        int size();

        void copyTo(T[] target, int offset);
    }

    /**
     * Node holding a single recipe with no child branch.
     */
    class RecipeLeaf<T> implements Leaf<T> {

        final T recipe;

        RecipeLeaf(final T recipe) {
            this.recipe = recipe;
        }

        @Override
        public int size() {
            return 1;
        }

        @Override
        public void copyTo(T[] target, int offset) {
            target[offset] = recipe;
        }

        @Override
        public T findAny(Predicate<T> predicate) {
            return predicate.test(recipe) ? recipe : null;
        }

        @Override
        public T get(RecipeSearcher<T> context, SearchFrame<T> frame) {
            return findAny(context.predicate);
        }

        @Override
        public boolean forEach(RecipeSearcher<T> context, SearchFrame<T> frame, Consumer<? super T> action) {
            if (context.predicate.test(recipe)) action.accept(recipe);
            return false;
        }
    }

    /**
     * Node holding multiple recipes (sharing the same ingredient prefix) with no child
     * branch. Recipes are drained one at a time via {@link #get}, keeping a cursor in
     * {@code context.recipeCursor}.
     */
    class RecipeListLeaf<T> implements Leaf<T> {

        T[] recipes;
        private int length;

        RecipeListLeaf(final T[] recipes) {
            this.recipes = recipes;
            this.length = recipes.length;
        }

        // Only trie construction appends. Flat indexes allocate the exact size up front.
        private void append(List<Runnable> tasks, T recipe) {
            if (length == recipes.length) {
                if (length == 2 && !(this instanceof RecipeListBranch)) tasks.add(this::trim);
                recipes = Arrays.copyOf(recipes, length * 2);
            }
            recipes[length++] = recipe;
        }

        final void trim() {
            if (length != recipes.length) recipes = Arrays.copyOf(recipes, length);
        }

        @Override
        public int size() {
            return length;
        }

        @Override
        public void copyTo(T[] target, int offset) {
            System.arraycopy(recipes, 0, target, offset, length);
        }

        @Override
        public T findAny(Predicate<T> predicate) {
            for (T recipe : recipes) {
                if (predicate.test(recipe)) return recipe;
            }
            return null;
        }

        @Override
        public T get(RecipeSearcher<T> context, SearchFrame<T> frame) {
            final Predicate<T> predicate = context.predicate;
            int index;
            while ((index = context.recipeCursor++) < length) {
                T recipe = recipes[index];
                if (predicate.test(recipe)) {
                    if (index < length - 1) {
                        context.drainingNode = this;
                    } else {
                        context.recipeCursor = 0;
                        context.drainingNode = null;
                    }
                    return recipe;
                }
            }
            context.recipeCursor = 0;
            context.drainingNode = null;
            return null;
        }

        @Override
        public boolean forEach(RecipeSearcher<T> context, SearchFrame<T> frame, Consumer<? super T> action) {
            final Predicate<T> predicate = context.predicate;
            for (T recipe : recipes) {
                if (predicate.test(recipe)) action.accept(recipe);
            }
            return false;
        }
    }

    /**
     * Node that only descends into a child branch; holds no recipe of its own.
     */
    final class BranchOnly<T> implements BranchNode<T> {

        private Branch<T> branch;

        private BranchOnly() {
            branch = new Branch.HashBranch.ArrayBranch<>();
        }

        @Override
        public Branch<T> branch() {
            return branch;
        }
    }

    /**
     * Node holding a single recipe and continuing into a child branch.
     */
    final class RecipeBranch<T> extends RecipeLeaf<T> implements BranchNode<T> {

        private Branch<T> branch;

        private RecipeBranch(List<Runnable> branchBuilder, Branch<T> branch, T recipe) {
            super(recipe);
            this.branch = branch;
            if (branch instanceof Branch.HashBranch) branchBuilder.add(() -> this.branch = branch.optimize());
        }

        @Override
        public Branch<T> branch() {
            return branch;
        }

        @Override
        public T get(RecipeSearcher<T> context, SearchFrame<T> frame) {
            BranchNode.super.get(context, frame);
            if (context.predicate.test(recipe)) return recipe;
            return null;
        }

        @Override
        public boolean forEach(RecipeSearcher<T> context, SearchFrame<T> frame, Consumer<? super T> action) {
            BranchNode.super.forEach(context, frame, action);
            if (context.predicate.test(recipe)) action.accept(recipe);
            return true;
        }
    }

    /**
     * Node holding multiple recipes and continuing into a child branch.
     */
    final class RecipeListBranch<T> extends RecipeListLeaf<T> implements BranchNode<T> {

        private Branch<T> branch;

        private RecipeListBranch(List<Runnable> branchBuilder, Branch<T> branch, T[] recipes) {
            super(recipes);
            this.branch = branch;
            branchBuilder.add(() -> {
                trim();
                this.branch = this.branch.optimize();
            });
        }

        @Override
        public Branch<T> branch() {
            return branch;
        }

        @Override
        public T get(RecipeSearcher<T> context, SearchFrame<T> frame) {
            if (frame != null) BranchNode.super.get(context, frame);
            return super.get(context, frame);
        }

        @Override
        public boolean forEach(RecipeSearcher<T> context, SearchFrame<T> frame, Consumer<? super T> action) {
            BranchNode.super.forEach(context, frame, action);
            super.forEach(context, frame, action);
            return true;
        }
    }
}
