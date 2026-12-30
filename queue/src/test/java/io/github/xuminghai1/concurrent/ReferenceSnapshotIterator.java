package io.github.xuminghai1.concurrent;

import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.function.Consumer;
import java.util.function.Function;

/** Owns a mutable FIFO snapshot. Only the last returned entry remains removable. */
final class ReferenceSnapshotIterator<T, E> implements Iterator<E> {
    private List<T> entries;
    private Function<T, E> element;
    private Consumer<T> removeEntry;
    private int cursor;
    private T last;

    static <T, E> Iterator<E> of(List<T> entries, Function<T, E> element, Consumer<T> removeEntry) {
        return entries.isEmpty() ? Collections.emptyIterator()
                : new ReferenceSnapshotIterator<>(entries, element, removeEntry);
    }

    private ReferenceSnapshotIterator(List<T> entries, Function<T, E> element, Consumer<T> removeEntry) {
        this.entries = entries;
        this.element = element;
        this.removeEntry = removeEntry;
    }

    @Override public boolean hasNext() { return entries != null; }

    @Override public E next() {
        if (!hasNext()) throw new NoSuchElementException();
        last = entries.set(cursor++, null);
        E value = element.apply(last);
        if (cursor == entries.size()) {
            entries = null;
            element = null;
        }
        return value;
    }

    @Override public void remove() {
        if (last == null) throw new IllegalStateException();
        removeEntry.accept(last);
        last = null;
        if (!hasNext()) removeEntry = null; // Bound method keeps the queue alive.
    }
}
