package com.gto.recipesearch;

import java.util.Arrays;
import java.util.Iterator;
import java.util.Spliterator;
import java.util.Spliterators;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

/**
 * Iterative (non-recursive) searcher over the recipe trie.
 *
 * <p>
 * The search keeps an explicit frame stack ({@link SearchFrame}) instead of using the
 * JVM call stack, so deep tries never overflow and frames can be pooled and reused across
 * searches. Each frame records which input indices have already been explored in a skip
 * bit-set, so backtracking never re-visits the same input while exploring an alternative
 * subtree.
 *
 * <p>
 * This class implements {@link Iterator} and {@link Iterable} ({@link #iterator()}
 * returns itself), so a search result can be consumed via a for-each loop, a plain
 * {@code hasNext()/next()} loop, {@link #forEach} or {@link #stream()}. A searcher holds
 * mutable traversal state, so one instance can only be used for a single traversal.
 */
@SuppressWarnings("unused")
public final class RecipeSearcher<R> implements Iterator<R>, Iterable<R> {

    Predicate<R> predicate;

    Node<R> drainingNode;
    int recipeCursor;

    private R next;
    private boolean hasNext;
    int maxDepth;
    int depth = -1;
    IntLongMap available;
    int[] inputKeys;
    SearchFrame<R>[] frames;
    private Iterator<R> fallback;

    public RecipeSearcher() {
        this(1);
    }

    public RecipeSearcher(int expectedDepth) {
        allocateFrames(Math.max(1, expectedDepth));
    }

    @SuppressWarnings("unchecked")
    private void allocateFrames(int expectedDepth) {
        this.maxDepth = expectedDepth;
        frames = new SearchFrame[expectedDepth];
        for (int i = 0; i < expectedDepth; i++) {
            frames[i] = new SearchFrame<>();
        }
    }

    RecipeSearcher(Node.Leaf<R> leaf, Predicate<R> predicate, Iterator<R> fallback) {
        this.predicate = predicate;
        this.fallback = fallback;
        drainingNode = leaf;
        depth = -1;
        hasNext = leaf != null || fallback != null;
    }

    public RecipeSearcher(int expectedDepth, Branch<R> branch, IntLongMap available, int[] inputKeys, Predicate<R> predicate, Iterator<R> fallback) {
        reset(expectedDepth, branch, available, inputKeys, predicate, fallback);
    }

    /**
     * Doubles the frame stack capacity when a search descends deeper than expected.
     */
    void expansion() {
        this.maxDepth *= 2;
        this.frames = Arrays.copyOf(this.frames, this.maxDepth);
        for (int i = this.depth; i < this.maxDepth; i++) {
            this.frames[i] = new SearchFrame<>();
        }
    }

    /**
     * Re-point this pooled searcher at a new query so the instance can be reused.
     */
    public void reset(int expectedDepth, Branch<R> branch, IntLongMap available, int[] inputKeys, Predicate<R> predicate, Iterator<R> fallback) {
        // An early return leaves the active path on the stack. Keep the frames for reuse, not the old trie.
        for (int i = depth; i >= 0; i--) frames[i].releaseBranch();
        next = null;
        this.available = available;
        this.inputKeys = inputKeys;
        this.predicate = predicate;
        this.fallback = fallback;
        recipeCursor = 0;
        int length = inputKeys.length;
        hasNext = length > 0 || fallback != null;
        if (length == 1 && branch instanceof SingleInputBranch<R> index) {
            drainingNode = index.leaf(inputKeys[0]);
            depth = -1;
            return;
        }
        drainingNode = null;
        depth = 0;
        // One-shot queries usually stop near the root. Explicitly sized pools keep their capacity.
        if (frames == null) allocateFrames(expectedDepth > 1 ? 2 : 1);
        frames[0].push(branch, length);
    }

    /**
     * Returns the first trie match without collecting the rest, or {@code null} when the
     * query misses the trie. Does not consult the fallback iterator (see
     * {@link AbstractRecipeDB#findAnyMatch} for the full fallback chain).
     */
    public R findAny() {
        R r;
        if (drainingNode != null) {
            var node = drainingNode;
            drainingNode = null;
            r = node.get(this, null);
            if (r != null) return r;
        }
        while (depth >= 0) {
            SearchFrame<R> frame = this.frames[depth];
            if (frame.probeByBranch) {
                r = frame.searchByBranch(this);
            } else {
                r = frame.searchByInput(this);
            }
            if (r != null) return r;
        }
        return null;
    }

    /**
     * Advances to the next match: first drains the current multi-recipe node, then walks
     * the frame stack (each frame probes its branch for the remaining inputs), and finally
     * falls back to the linear serial/parallel iterator once the trie is exhausted.
     */
    @Override
    public boolean hasNext() {
        if (hasNext) {
            next = findAny();
            if (next != null) return true;
            if (fallback != null && fallback.hasNext()) {
                next = fallback.next();
                return true;
            }
            hasNext = false;
        }
        return false;
    }

    @Override
    public R next() {
        return next;
    }

    @Override
    public Iterator<R> iterator() {
        return this;
    }

    @Override
    public void forEach(Consumer<? super R> action) {
        if (drainingNode != null && recipeCursor == 0) {
            var leaf = drainingNode;
            drainingNode = null;
            leaf.forEach(this, null, action);
        }
        while (drainingNode != null) {
            R recipe = drainingNode.get(this, null);
            if (recipe != null) action.accept(recipe);
        }
        while (depth >= 0) {
            SearchFrame<R> frame = this.frames[depth];
            if (frame.probeByBranch) {
                frame.forEachByBranch(this, action);
            } else {
                frame.forEachByInput(this, action);
            }
        }
        if (fallback != null) while (fallback.hasNext()) action.accept(fallback.next());
    }

    @Override
    public Spliterator<R> spliterator() {
        return Spliterators.spliteratorUnknownSize(this, 0);
    }

    @Override
    public void forEachRemaining(Consumer<? super R> action) {
        while (hasNext()) action.accept(next);
    }

    public Stream<R> stream() {
        return StreamSupport.stream(spliterator(), false);
    }
}
