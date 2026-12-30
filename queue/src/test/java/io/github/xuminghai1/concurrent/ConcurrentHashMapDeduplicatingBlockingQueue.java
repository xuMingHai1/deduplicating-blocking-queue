package io.github.xuminghai1.concurrent;

import java.util.AbstractQueue;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Iterator;
import java.util.List;
import java.util.Objects;
import java.util.Spliterator;
import java.util.Spliterators;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Test-only CHM candidate. Live elements reside in map entries; FIFO links are
 * embedded in map values. Producers and consumers use separate locks. This is
 * not lock-free: same-end operations serialize and collection operations lock
 * both ends, always put then take. Callbacks must not reenter the queue.
 *
 * The packed state publishes occupancy and logical key retirement together.
 * Physical map deletion follows that publication and may overlap a producer.
 * Lookup retries if a dequeue changes state, and filters retired generations.
 * Non-Comparable internal keys prevent user compareTo during map treeification.
 */
final class ConcurrentHashMapDeduplicatingBlockingQueue<E> extends AbstractQueue<E>
        implements BlockingQueue<E> {
    private static final long DEQUEUE_DELTA = 0xffff_ffffL;
    private final int capacity;
    private final Function<? super E, ?> keyExtractor;
    private final ConcurrentHashMap<Key, Node<E>> entries = new ConcurrentHashMap<>();
    // Low word: count; high word: logical head sequence modulo 2^32.
    private final AtomicLong state = new AtomicLong();
    private final ReentrantLock putLock = new ReentrantLock();
    private final ReentrantLock takeLock = new ReentrantLock();
    private final Condition notEmpty = takeLock.newCondition();
    private final Condition notFull = putLock.newCondition();
    private int waitingProducers; // putLock
    private volatile boolean closed;
    private Node<E> head; // takeLock; dummy has no entry
    private Node<E> tail; // putLock
    private final RemovalKey removalKey = new RemovalKey(); // takeLock

    private static class Key {
        final Object raw;
        final int hash;
        Key(Object raw) { this(raw, raw.hashCode()); }
        Key(Object raw, int hash) { this.raw = raw; this.hash = hash; }
        @Override public final int hashCode() { return hash; }
        @Override public final boolean equals(Object other) {
            return other instanceof Key key && (raw == key.raw || raw.equals(key.raw));
        }
    }

    // A fresh entry is also the admission identity captured by iterators.
    private static final class Entry<E> extends Key {
        final E element;
        Entry(Key key, E element) { super(key.raw, key.hash); this.element = element; }
    }

    private static final class Node<E> {
        volatile Entry<E> entry;
        Node<E> next;
        int sequence;
        Node(Entry<E> entry, int sequence) { this.entry = entry; this.sequence = sequence; }
    }

    /**
     * Query-only identity probe, NEVER stored in the map or exposed to callers.
     * CHM get/remove match query.equals(storedKey). Retirement must not execute
     * business equality after its linearization point, including in tree bins.
     * Reusing this probe under takeLock avoids allocating on each dequeue.
     */
    private static final class RemovalKey {
        Key target;
        @Override public int hashCode() { return target.hash; }
        @Override public boolean equals(Object other) { return other == target; }
    }

    private record Lookup<E>(long state, Node<E> node, Entry<E> live) { }

    ConcurrentHashMapDeduplicatingBlockingQueue(int capacity) {
        this(capacity, Function.identity());
    }

    ConcurrentHashMapDeduplicatingBlockingQueue(int capacity, Function<? super E, ?> keyExtractor) {
        if (capacity <= 0 || capacity > (1 << 29)) {
            throw new IllegalArgumentException("capacity must be between 1 and 2^29");
        }
        this.capacity = capacity;
        this.keyExtractor = Objects.requireNonNull(keyExtractor, "keyExtractor");
        head = tail = new Node<>(null, 0);
    }

    private Object keyOf(E element) {
        return Objects.requireNonNull(keyExtractor.apply(
                Objects.requireNonNull(element, "element")), "key");
    }

    private void checkOpen() {
        if (closed) throw new RejectedExecutionException("Queue is closed for insertions");
    }

    // putLock prevents insertions/collection removals. At most capacity dequeues
    // can occur while it is held, so sequence wrap cannot produce snapshot ABA.
    private Lookup<E> lookup(Key key) {
        for (;;) {
            long before = state.get();
            Node<E> node = entries.get(key);
            Entry<E> entry = node == null ? null : node.entry;
            int distance = node == null ? -1 : node.sequence - (int) (before >>> 32);
            if (before != state.get()) continue;
            return new Lookup<>(before, node,
                    distance >= 0 && distance < (int) before ? entry : null);
        }
    }

    // putLock; successful lookup established absence and available capacity.
    private int insert(Key key, E element, Lookup<E> lookup) {
        Entry<E> entry = new Entry<>(key, element);
        int sequence = (int) (lookup.state >>> 32) + (int) lookup.state;
        Node<E> node = new Node<>(entry, sequence);
        // CHM replacement would retain the old map key/element and break
        // identity-based deletion. Remove any retired generation before put.
        if (lookup.node != null) entries.remove(key, lookup.node);
        // Business callbacks precede FIFO/state mutation. Treeification only
        // sees our non-Comparable keys, never business compareTo.
        entries.put(entry, node);
        tail.next = node;
        tail = node;
        int previous = (int) state.getAndIncrement();
        if (waitingProducers != 0) notFull.signalAll(); // duplicate waiters too
        return previous;
    }

    private void unlockProducer() {
        // Hand off capacity if a woken producer exits as duplicate or throws.
        if (waitingProducers != 0 && (int) state.get() < capacity) notFull.signal();
        putLock.unlock();
    }

    private void signalNotEmpty(int previousCount) {
        if (previousCount != 0) return;
        takeLock.lock();
        try { notEmpty.signal(); }
        finally { takeLock.unlock(); }
    }

    E offerOrGet(E element) {
        Key key = new Key(keyOf(element));
        int previous;
        putLock.lock();
        try {
            checkOpen();
            Lookup<E> found = lookup(key);
            if (found.live != null) return found.live.element;
            if ((int) found.state == capacity) return null;
            previous = insert(key, element, found);
        } finally { unlockProducer(); }
        signalNotEmpty(previous);
        return element;
    }

    <K> E offerOrGet(K rawKey, Function<? super K, ? extends E> factory) {
        Objects.requireNonNull(rawKey, "key");
        Objects.requireNonNull(factory, "factory");
        Key key = new Key(rawKey);
        E element;
        int previous;
        putLock.lock();
        try {
            checkOpen();
            Lookup<E> found = lookup(key);
            if (found.live != null) return found.live.element;
            if ((int) found.state == capacity) return null;
            element = Objects.requireNonNull(factory.apply(rawKey), "factory result");
            if (!Objects.equals(rawKey, keyOf(element))) {
                throw new IllegalArgumentException("Factory result has a different key");
            }
            previous = insert(key, element, found);
        } finally { unlockProducer(); }
        signalNotEmpty(previous);
        return element;
    }

    @Override public boolean offer(E element) {
        Key key = new Key(keyOf(element));
        int previous;
        putLock.lock();
        try {
            checkOpen();
            Lookup<E> found = lookup(key);
            if (found.live != null || (int) found.state == capacity) return false;
            previous = insert(key, element, found);
        } finally { unlockProducer(); }
        signalNotEmpty(previous);
        return true;
    }

    @Override public void put(E element) throws InterruptedException {
        insertWaiting(element, 0L, false);
    }

    @Override public boolean offer(E element, long timeout, TimeUnit unit) throws InterruptedException {
        return insertWaiting(element, unit.toNanos(timeout), true);
    }

    private boolean insertWaiting(E element, long nanos, boolean timed) throws InterruptedException {
        Key key = new Key(keyOf(element));
        int previous;
        putLock.lockInterruptibly();
        try {
            for (;;) {
                checkOpen();
                Lookup<E> found = lookup(key);
                if (found.live != null) return false;
                if ((int) found.state < capacity) {
                    previous = insert(key, element, found);
                    break;
                }
                if (timed && nanos <= 0L) return false;
                waitingProducers++;
                try {
                    if (timed) nanos = notFull.awaitNanos(nanos);
                    else notFull.await();
                } finally { waitingProducers--; }
            }
        } finally { unlockProducer(); }
        signalNotEmpty(previous);
        return true;
    }

    // takeLock; no business callbacks. Conditional value identity prevents an
    // old consumer from deleting a subsequently admitted equal key.
    private void deleteMapping(Node<E> node) {
        removalKey.target = node.entry;
        try { entries.remove(removalKey, node); }
        finally { removalKey.target = null; }
        node.entry = null;
    }

    private void unlinkPrefix(int count) {
        for (int i = 0; i < count; i++) {
            Node<E> first = head.next;
            head.next = null; // detached dummy must not retain the live chain
            head = first;
            deleteMapping(first);
        }
    }

    private void afterDequeue(int previous) {
        // Cross-end signalling happens only after releasing takeLock.
        if (previous != capacity) return;
        putLock.lock();
        try { notFull.signalAll(); }
        finally { putLock.unlock(); }
    }

    @Override public E poll() {
        E element;
        int previous;
        takeLock.lock();
        try {
            if ((int) state.get() == 0) return null;
            element = head.next.entry.element;
            previous = (int) state.getAndAdd(DEQUEUE_DELTA);
            unlinkPrefix(1);
            if (previous > 1) notEmpty.signal();
        } finally { takeLock.unlock(); }
        afterDequeue(previous);
        return element;
    }

    @Override public E take() throws InterruptedException { return removeWaiting(0L, false); }

    @Override public E poll(long timeout, TimeUnit unit) throws InterruptedException {
        return removeWaiting(unit.toNanos(timeout), true);
    }

    private E removeWaiting(long nanos, boolean timed) throws InterruptedException {
        E element;
        int previous;
        takeLock.lockInterruptibly();
        try {
            while ((int) state.get() == 0) {
                if (timed) {
                    if (nanos <= 0L) return null;
                    nanos = notEmpty.awaitNanos(nanos);
                } else notEmpty.await();
            }
            element = head.next.entry.element;
            previous = (int) state.getAndAdd(DEQUEUE_DELTA);
            unlinkPrefix(1);
            if (previous > 1) notEmpty.signal();
        } finally { takeLock.unlock(); }
        afterDequeue(previous);
        return element;
    }

    @Override public E peek() {
        takeLock.lock();
        try { return (int) state.get() == 0 ? null : head.next.entry.element; }
        finally { takeLock.unlock(); }
    }

    @Override public int size() { return (int) state.get(); }
    @Override public int remainingCapacity() { return capacity - size(); }

    void closeForInsertions() {
        putLock.lock();
        try { closed = true; notFull.signalAll(); }
        finally { putLock.unlock(); }
    }

    boolean isClosedForInsertions() { return closed; }
    void trimRetired() { /* Dequeues synchronously finish physical deletion. */ }

    private void fullyLock() { putLock.lock(); takeLock.lock(); }
    private void fullyUnlock() { takeLock.unlock(); putLock.unlock(); }

    @Override public boolean contains(Object element) {
        if (element == null) return false;
        fullyLock();
        try {
            for (Node<E> node = head.next; node != null; node = node.next) {
                if (element.equals(node.entry.element)) return true;
            }
            return false;
        } finally { fullyUnlock(); }
    }

    // Both locks: compact logical sequence numbers after arbitrary removal.
    private void removeAfter(Node<E> previous, Node<E> node) {
        previous.next = node.next;
        if (tail == node) tail = previous;
        for (Node<E> next = node.next; next != null; next = next.next) next.sequence--;
        node.next = null;
        deleteMapping(node);
        state.getAndDecrement();
        notFull.signalAll();
    }

    @Override public boolean remove(Object element) {
        if (element == null) return false;
        fullyLock();
        try {
            Node<E> previous = head;
            for (Node<E> node = head.next; node != null; node = node.next) {
                if (element.equals(node.entry.element)) {
                    removeAfter(previous, node);
                    return true;
                }
                previous = node;
            }
            return false;
        } finally { fullyUnlock(); }
    }

    @Override public void clear() {
        fullyLock();
        try {
            int count = (int) state.get();
            entries.clear();
            Node<E> node = head;
            while (node != null) {
                Node<E> next = node.next;
                node.entry = null;
                node.next = null;
                node = next;
            }
            head = tail = new Node<>(null, 0);
            state.getAndAdd(DEQUEUE_DELTA * count);
            notFull.signalAll();
        } finally { fullyUnlock(); }
    }

    @Override public int drainTo(Collection<? super E> target) {
        return drainTo(target, Integer.MAX_VALUE);
    }

    @Override public int drainTo(Collection<? super E> target, int maxElements) {
        Objects.requireNonNull(target, "target");
        if (target == this) throw new IllegalArgumentException("Cannot drain into self");
        if (maxElements <= 0) return 0;
        int removed = 0;
        int previous = 0;
        takeLock.lock();
        try {
            int limit = Math.min(maxElements, (int) state.get());
            Node<E> cursor = head;
            try {
                while (removed < limit) {
                    Node<E> next = cursor.next;
                    target.add(next.entry.element);
                    cursor = next;
                    removed++;
                }
            } finally {
                if (removed > 0) {
                    previous = (int) state.getAndAdd(DEQUEUE_DELTA * removed);
                    unlinkPrefix(removed);
                    if (previous > removed) notEmpty.signal();
                }
            }
        } finally {
            takeLock.unlock();
            if (removed > 0) afterDequeue(previous);
        }
        return removed;
    }

    private List<Entry<E>> snapshot() {
        fullyLock();
        try {
            List<Entry<E>> captured = new ArrayList<>((int) state.get());
            for (Node<E> node = head.next; node != null; node = node.next) captured.add(node.entry);
            return captured;
        } finally { fullyUnlock(); }
    }

    private boolean removeCaptured(Entry<E> captured) {
        fullyLock();
        try {
            removalKey.target = captured;
            Node<E> found;
            try { found = entries.get(removalKey); }
            finally { removalKey.target = null; }
            if (found == null) return false;
            Node<E> previous = head;
            for (Node<E> node = head.next; node != null; node = node.next) {
                if (node == found) { removeAfter(previous, node); return true; }
                previous = node;
            }
            return false;
        } finally { fullyUnlock(); }
    }

    // Iterator.remove cannot report that another thread already removed the entry.
    @Override public boolean removeIf(Predicate<? super E> filter) {
        Objects.requireNonNull(filter);
        boolean changed = false;
        for (Entry<E> entry : snapshot()) {
            if (filter.test(entry.element) && removeCaptured(entry)) {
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
        return ReferenceSnapshotIterator.of(snapshot(), entry -> entry.element, this::removeCaptured);
    }

    @Override public Spliterator<E> spliterator() {
        Object[] elements = snapshot().stream().map(entry -> entry.element).toArray();
        return Spliterators.spliterator(elements, Spliterator.ORDERED | Spliterator.NONNULL);
    }
}
