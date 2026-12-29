package com.gto.recipesearch;

import java.util.Arrays;
import java.util.function.Consumer;

/**
 * One trie traversal frame. Small inventories keep a skip mask per frame.
 * Wider inventories share a bitmap within the query. Each frame undoes its
 * own consumed input on backtracking, including when a child misses.
 */
public final class SearchFrame<R> {

    boolean probeByBranch;
    int cursor;

    // inline skip bit-set
    boolean multiWord;
    long skipWord;
    long[] skipWords;
    private int consumed;

    private Branch<R> branch;

    /**
     * Prepare this frame for the branch reached after consuming one more input.
     *
     * @param branch the next branch to descend into
     * @param size   remaining input count at this depth
     * @param prev   the frame one level up; its skip set (plus the index it just consumed
     *               when it did not probe as a branch) becomes this frame's skip set
     */
    void push(Branch<R> branch, int size, SearchFrame<R> prev) {
        this.probeByBranch = size > branch.size();
        this.cursor = 0;
        multiWord = prev.multiWord;
        if (multiWord) {
            skipWords = prev.skipWords;
            consumed = prev.probeByBranch ? -1 : prev.cursor;
            if (consumed >= 0) skipWords[consumed >>> 6] |= 1L << consumed;
        } else {
            skipWord = prev.probeByBranch ? prev.skipWord : prev.skipWord | (1L << prev.cursor);
        }
        this.branch = branch;
    }

    void releaseBranch() {
        branch = null;
    }

    private void pop(RecipeSearcher<R> searcher) {
        releaseBranch();
        if (multiWord && consumed >= 0) skipWords[consumed >>> 6] &= ~(1L << consumed);
        searcher.depth--;
    }

    void push(Branch<R> branch, int size) {
        probeByBranch = size > branch.size();
        cursor = 0;
        // The bitmap addresses inventory slots, independently of recipe depth.
        multiWord = size > 64;
        skipWord = 0;
        if (multiWord) {
            consumed = -1;
            int words = ((size - 1) >>> 6) + 1;
            // A previous findAny may have returned before the stack unwound.
            if (skipWords == null || skipWords.length < words) skipWords = new long[words];
            else Arrays.fill(skipWords, 0, words, 0L);
        }
        this.branch = branch;
    }

    /**
     * Search this frame by walking the input indices in {@code searcher.inputKeys}.
     * <p>
     * The skip mode is resolved <em>once</em> up front, then a dedicated single-word or
     * multi-word loop runs inline — the per-index check is a plain bit test (no helper
     * method call, no per-iteration branch on the storage mode).
     *
     * @return the first matched result, or {@code null} when this frame is exhausted
     */
    R searchByInput(RecipeSearcher<R> searcher) {
        final int[] ints = searcher.inputKeys;
        final int inputLength = ints.length;
        final Branch<R> branch = this.branch;
        final int depth = searcher.depth;
        int index = this.cursor;
        if (this.multiWord) {
            // multi-word path
            final long[] arr = this.skipWords;
            while (index < inputLength) {
                int w = index >>> 6;
                if ((arr[w] & (1L << index)) == 0) {
                    Node<R> node = branch.get(ints[index]);
                    if (node != null) {
                        this.cursor = index;
                        R result = node.get(searcher, this);
                        if (result != null || searcher.depth != depth) {
                            this.cursor = index + 1;
                            return result;
                        }
                    }
                }
                index++;
            }
        } else {
            // single-word fast path: all representable indices are < 64
            final long word = this.skipWord;
            while (index < inputLength) {
                if ((word & (1L << index)) == 0) {
                    Node<R> node = branch.get(ints[index]);
                    if (node != null) {
                        this.cursor = index;
                        R result = node.get(searcher, this);
                        if (result != null || searcher.depth != depth) {
                            this.cursor = index + 1;
                            return result;
                        }
                    }
                }
                index++;
            }
        }
        pop(searcher);
        return null;
    }

    R searchByBranch(RecipeSearcher<R> searcher) {
        final IntLongMap map = searcher.available;
        final Branch<R> branch = this.branch;
        final int[] key = branch.key();
        final Node<R>[] value = branch.value();
        final int size = key.length;
        final int depth = searcher.depth;
        int index = this.cursor;
        while (index < size) {
            if (map.containsKey(key[index])) {
                R result = value[index].get(searcher, this);
                if (result != null || searcher.depth != depth) {
                    this.cursor = index + 1;
                    return result;
                }
            }
            index++;
        }
        pop(searcher);
        return null;
    }

    /**
     * Visit every match of this frame by walking the input indices, delivering each to
     * {@code action}. Mirrors {@link #searchByInput} save for reporting every hit (and
     * frame-aware short-circuit when a {@link Node} reports traversal interruption).
     */
    void forEachByInput(RecipeSearcher<R> searcher, Consumer<? super R> action) {
        final int[] ints = searcher.inputKeys;
        final int inputLength = ints.length;
        final Branch<R> branch = this.branch;
        int index = this.cursor;
        if (this.multiWord) {
            // multi-word path
            final long[] arr = this.skipWords;
            while (index < inputLength) {
                int w = index >>> 6;
                if ((arr[w] & (1L << index)) == 0) {
                    Node<R> node = branch.get(ints[index]);
                    if (node != null) {
                        this.cursor = index;
                        if (node.forEach(searcher, this, action)) {
                            this.cursor = index + 1;
                            return;
                        }
                    }
                }
                index++;
            }
        } else {
            // single-word fast path: all representable indices are < 64
            final long word = this.skipWord;
            while (index < inputLength) {
                if ((word & (1L << index)) == 0) {
                    Node<R> node = branch.get(ints[index]);
                    if (node != null) {
                        this.cursor = index;
                        if (node.forEach(searcher, this, action)) {
                            this.cursor = index + 1;
                            return;
                        }
                    }
                }
                index++;
            }
        }
        pop(searcher);
    }

    void forEachByBranch(RecipeSearcher<R> searcher, Consumer<? super R> action) {
        final IntLongMap map = searcher.available;
        final Branch<R> branch = this.branch;
        final int[] key = branch.key();
        final Node<R>[] value = branch.value();
        final int size = key.length;
        int index = this.cursor;
        while (index < size) {
            if (map.containsKey(key[index])) {
                if (value[index].forEach(searcher, this, action)) {
                    this.cursor = index + 1;
                    return;
                }
            }
            index++;
        }
        pop(searcher);
    }
}
