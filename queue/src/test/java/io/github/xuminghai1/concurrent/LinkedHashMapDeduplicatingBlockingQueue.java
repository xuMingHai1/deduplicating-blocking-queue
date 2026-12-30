package io.github.xuminghai1.concurrent;

import java.util.AbstractQueue;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Spliterator;
import java.util.Spliterators;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Test-only correctness reference: insertion-ordered map, one lock, two conditions.
 * All live elements reside in the map; a fresh Entry identifies each admission.
 * Callbacks must obey the same non-reentry and stable-key rules as the core queue.
 * Unlike the core's two locks, this lock also serializes consumers with factories
 * and producers with drain targets. It is not an oracle for those overlap schedules,
 * callback invocation counts, reference retention, or performance.
 */
final class LinkedHashMapDeduplicatingBlockingQueue<E> extends AbstractQueue<E>
        implements BlockingQueue<E> {
    private final int capacity;
    private final Function<? super E, ?> keyExtractor;
    private final LinkedHashMap<Key, Entry<E>> entries = new LinkedHashMap<>();
    private final ReentrantLock lock = new ReentrantLock();
    private final Condition notEmpty = lock.newCondition();
    private final Condition notFull = lock.newCondition();
    private boolean closed;

    // Map treeification must not invoke a business key's optional compareTo.
    private static final class Key {
        final Object raw;
        final int hash;
        boolean admitted; // guarded by the queue lock
        Key(Object raw) { this.raw = raw; this.hash = raw.hashCode(); }
        @Override public int hashCode() { return hash; }
        @Override public boolean equals(Object other) {
            if (!(other instanceof Key key)) return false;
            // LinkedHashMap deletion compares the stored key against bucket neighbors.
            // Two distinct live wrappers already passed the uniqueness check.
            if (admitted && key.admitted) return this == key;
            return raw == key.raw || raw.equals(key.raw);
        }
    }

    // Identity, not record equality, distinguishes removal followed by re-insertion.
    private static final class Entry<E> {
        final E element;
        Entry(E element) { this.element = element; }
    }

    LinkedHashMapDeduplicatingBlockingQueue(int capacity) {
        this(capacity, Function.identity());
    }

    LinkedHashMapDeduplicatingBlockingQueue(int capacity, Function<? super E, ?> keyExtractor) {
        if (capacity <= 0 || capacity > (1 << 29)) {
            throw new IllegalArgumentException("capacity must be between 1 and 2^29");
        }
        this.capacity = capacity;
        this.keyExtractor = Objects.requireNonNull(keyExtractor, "keyExtractor");
    }

    private Object keyOf(E element) {
        return Objects.requireNonNull(keyExtractor.apply(
                Objects.requireNonNull(element, "element")), "key");
    }

    private void checkOpen() {
        if (closed) throw new RejectedExecutionException("Queue is closed for insertions");
    }

    private void insert(Key key, E element) {
        entries.put(key, new Entry<>(element));
        key.admitted = true;
        notEmpty.signal();
        // A same-key producer can now finish even when this insertion fills the map.
        notFull.signalAll();
    }

    E offerOrGet(E element) {
        Key key = new Key(keyOf(element));
        lock.lock();
        try {
            checkOpen();
            Entry<E> existing = entries.get(key);
            if (existing != null) return existing.element;
            if (entries.size() == capacity) return null;
            insert(key, element);
            return element;
        } finally {
            lock.unlock();
        }
    }

    <K> E offerOrGet(K key, Function<? super K, ? extends E> factory) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(factory, "factory");
        Key lookupKey = new Key(key);
        lock.lock();
        try {
            checkOpen();
            Entry<E> existing = entries.get(lookupKey);
            if (existing != null) return existing.element;
            if (entries.size() == capacity) return null;
            E element = Objects.requireNonNull(factory.apply(key), "factory result");
            if (!Objects.equals(key, keyOf(element))) {
                throw new IllegalArgumentException("Factory result has a different key");
            }
            insert(lookupKey, element);
            return element;
        } finally {
            lock.unlock();
        }
    }

    @Override public boolean offer(E element) {
        Key key = new Key(keyOf(element));
        lock.lock();
        try {
            checkOpen();
            if (entries.containsKey(key) || entries.size() == capacity) return false;
            insert(key, element);
            return true;
        } finally {
            lock.unlock();
        }
    }

    @Override public void put(E element) throws InterruptedException {
        insertWaiting(element, 0L, false);
    }

    @Override public boolean offer(E element, long timeout, TimeUnit unit)
            throws InterruptedException {
        return insertWaiting(element, unit.toNanos(timeout), true);
    }

    private boolean insertWaiting(E element, long nanos, boolean timed)
            throws InterruptedException {
        Key key = new Key(keyOf(element));
        lock.lockInterruptibly();
        try {
            for (;;) {
                checkOpen();
                if (entries.containsKey(key)) return false;
                if (entries.size() < capacity) {
                    insert(key, element);
                    return true;
                }
                if (timed) {
                    if (nanos <= 0L) return false;
                    nanos = notFull.awaitNanos(nanos);
                } else {
                    notFull.await();
                }
            }
        } finally {
            lock.unlock();
        }
    }

    private E removeFirst() {
        var first = entries.pollFirstEntry();
        if (first == null) return null;
        notFull.signalAll();
        return first.getValue().element;
    }

    @Override public E poll() {
        lock.lock();
        try {
            return removeFirst();
        } finally {
            lock.unlock();
        }
    }

    @Override public E take() throws InterruptedException {
        lock.lockInterruptibly();
        try {
            while (entries.isEmpty()) notEmpty.await();
            return removeFirst();
        } finally {
            lock.unlock();
        }
    }

    @Override public E poll(long timeout, TimeUnit unit) throws InterruptedException {
        long nanos = unit.toNanos(timeout);
        lock.lockInterruptibly();
        try {
            while (entries.isEmpty()) {
                if (nanos <= 0L) return null;
                nanos = notEmpty.awaitNanos(nanos);
            }
            return removeFirst();
        } finally {
            lock.unlock();
        }
    }

    @Override public E peek() {
        lock.lock();
        try {
            var first = entries.firstEntry();
            return first == null ? null : first.getValue().element;
        } finally {
            lock.unlock();
        }
    }

    @Override public int size() {
        lock.lock();
        try {
            return entries.size();
        } finally {
            lock.unlock();
        }
    }

    @Override public int remainingCapacity() { return capacity - size(); }

    void closeForInsertions() {
        lock.lock();
        try {
            closed = true;
            notFull.signalAll();
        } finally {
            lock.unlock();
        }
    }

    boolean isClosedForInsertions() {
        lock.lock();
        try {
            return closed;
        } finally {
            lock.unlock();
        }
    }

    // Removal releases the map's references immediately; there is no retired index.
    void trimRetired() { }

    @Override public boolean contains(Object element) {
        if (element == null) return false;
        lock.lock();
        try {
            for (Entry<E> entry : entries.values()) {
                if (element.equals(entry.element)) return true;
            }
            return false;
        } finally {
            lock.unlock();
        }
    }

    @Override public boolean remove(Object element) {
        if (element == null) return false;
        lock.lock();
        try {
            Iterator<Entry<E>> iterator = entries.values().iterator();
            while (iterator.hasNext()) {
                if (element.equals(iterator.next().element)) {
                    iterator.remove();
                    notFull.signalAll();
                    return true;
                }
            }
            return false;
        } finally {
            lock.unlock();
        }
    }

    @Override public void clear() {
        lock.lock();
        try {
            entries.clear();
            notFull.signalAll();
        } finally {
            lock.unlock();
        }
    }

    @Override public int drainTo(Collection<? super E> target) {
        return drainTo(target, Integer.MAX_VALUE);
    }

    @Override public int drainTo(Collection<? super E> target, int maxElements) {
        Objects.requireNonNull(target, "target");
        if (target == this) throw new IllegalArgumentException("Cannot drain into self");
        if (maxElements <= 0) return 0;
        lock.lock();
        int removed = 0;
        try {
            int limit = Math.min(maxElements, entries.size());
            Iterator<Entry<E>> iterator = entries.values().iterator();
            while (removed < limit) {
                target.add(iterator.next().element);
                iterator.remove();
                removed++;
            }
            return removed;
        } finally {
            if (removed > 0) notFull.signalAll();
            lock.unlock();
        }
    }

    private List<Entry<E>> snapshot() {
        lock.lock();
        try {
            return new ArrayList<>(entries.values());
        } finally {
            lock.unlock();
        }
    }

    private boolean removeEntry(Entry<E> captured) {
        lock.lock();
        try {
            Iterator<Entry<E>> iterator = entries.values().iterator();
            while (iterator.hasNext()) {
                if (iterator.next() == captured) {
                    iterator.remove();
                    notFull.signalAll();
                    return true;
                }
            }
            return false;
        } finally {
            lock.unlock();
        }
    }

    // Iterator.remove cannot report that another thread already removed the entry.
    @Override public boolean removeIf(Predicate<? super E> filter) {
        Objects.requireNonNull(filter);
        boolean changed = false;
        for (Entry<E> entry : snapshot()) {
            if (filter.test(entry.element) && removeEntry(entry)) {
                changed = true;
            }
        }
        return changed;
    }

    @Override public boolean removeAll(Collection<?> source) {
        return removeIf(source::contains);
    }

    @Override public boolean retainAll(Collection<?> source) {
        Objects.requireNonNull(source);
        return removeIf(element -> !source.contains(element));
    }

    @Override public Iterator<E> iterator() {
        return ReferenceSnapshotIterator.of(snapshot(), entry -> entry.element, this::removeEntry);
    }

    @Override public Spliterator<E> spliterator() {
        Object[] elements = snapshot().stream().map(entry -> entry.element).toArray();
        return Spliterators.spliterator(elements, Spliterator.ORDERED | Spliterator.NONNULL);
    }
}
