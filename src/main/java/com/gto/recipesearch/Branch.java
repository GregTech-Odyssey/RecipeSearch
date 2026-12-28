package com.gto.recipesearch;

import it.unimi.dsi.fastutil.HashCommon;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;

/**
 * A branch of the recipe trie: maps an ingredient id to the node reachable from it.
 *
 * <p>
 * The default {@link HashBranch} is a hash table. After the trie is fully built,
 * {@link #optimize()} compresses small branches (fewer than 5 entries) into an
 * {@link HashBranch.ArrayBranch} that is cheaper to scan linearly.
 */
public interface Branch<R> {

    static <R> Branch<R> create() {
        return new HashBranch<>();
    }

    Node<R> get(int i);

    int size();

    int[] key();

    Node<R>[] value();

    /** Finalize after all insertions. The branch and its lookup data are read-only from here on. */
    default Branch<R> optimize() {
        return this;
    }

    class HashBranch<R> extends Int2ObjectOpenHashMap<Node<R>> implements Branch<R> {

        public HashBranch() {}

        HashBranch(int expected) {
            super(expected);
        }

        private ArrayBranch<R> snapshot;
        // The high six hash bits rule out misses before touching the key array.
        // All bits stay set during insertion and for large branches.
        private long keyMask = -1;

        @Override
        @SuppressWarnings("unchecked")
        public Node<R> get(int k) {
            int mixed = HashCommon.mix(k);
            if ((keyMask & (1L << (mixed >>> 26))) == 0) return null;
            final int[] key = this.key;
            final int mask = this.mask;
            int curr;
            int pos;
            if ((curr = key[pos = mixed & mask]) != 0) {
                do if (curr == k) {
                    Object[] value = super.value;
                    return (Node<R>) value[pos];
                }
                while ((curr = key[pos = (pos + 1) & mask]) != 0);
            }
            return null;
        }

        @Override
        public int[] key() {
            return snapshot().key;
        }

        @Override
        public Node<R>[] value() {
            return snapshot().value;
        }

        @SuppressWarnings("unchecked")
        private ArrayBranch<R> snapshot() {
            var cached = snapshot;
            if (cached != null) return cached;
            int[] ids = new int[size];
            Node<R>[] nodes = new Node[size];
            Object[] slots = super.value;
            // Keep fastutil's iteration order while copying both arrays in one pass.
            int offset = 0;
            if (containsNullKey) nodes[offset++] = (Node<R>) slots[n];
            for (int pos = n; offset < size;) {
                int id = key[--pos];
                if (id == 0) continue;
                ids[offset] = id;
                nodes[offset++] = (Node<R>) slots[pos];
            }
            return snapshot = new ArrayBranch<>(ids, nodes);
        }

        @Override
        public Branch<R> optimize() {
            if (size > 0 && size < 5) return snapshot();
            if (size < 128) {
                long present = 0;
                for (int id : key) if (id != 0) present |= 1L << (HashCommon.mix(id) >>> 26);
                keyMask = present;
            }
            return this;
        }

        record ArrayBranch<R>(int[] key, Node<R>[] value) implements Branch<R> {

            @SuppressWarnings("unchecked")
            ArrayBranch() {
                this(new int[1], new Node[1]);
            }

            @Override
            public Node<R> get(int i) {
                var key = this.key;
                int size = key.length;
                for (int j = 0; j < size; j++) {
                    if (i == key[j]) {
                        return value[j];
                    }
                }
                return null;
            }

            @Override
            public int size() {
                return key.length;
            }
        }
    }
}
