package io.github.xuminghai1.concurrent;

import java.lang.reflect.Array;
import java.util.AbstractQueue;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Iterator;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Spliterator;
import java.util.StringJoiner;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntFunction;
import java.util.function.Predicate;

/**
 * Java 21 bounded FIFO queue with queued-only equals/hashCode deduplication.
 *
 * offer returns false for a duplicate or a full queue. put ignores duplicates.
 * offerOrGet returns the exact existing element for a duplicate, the inserted
 * element for a new key, or null if full. These semantics require an explicit
 * submission adapter when used with ThreadPoolExecutor; see the companion pool.
 *
 * Keys must have stable equals/hashCode while queued and until overlapping key
 * operations finish; immutable keys are recommended. Key extractors, equality
 * methods, locked factories and drain targets must not reenter this queue. The key factory
 * overload runs under the producer lock; offerOrGetOutsideLock runs its factory
 * outside the lock, at most once per call. Racing calls may discard results.
 *
 * Producers and consumers use separate locks. A packed atomic state publishes
 * both occupancy and the dequeue sequence in one operation: the dequeue that
 * frees capacity also logically releases the key. Producers retire consumed
 * index slots in batches, and ignore retired keys during lookup. No queue/index
 * node is allocated per item. Under contention, up to capacity retired references
 * may remain until a subsequent insertion, trimRetired(), clear(), or shutdown.
 * Snapshot iterators are weakly consistent; remove targets the captured insertion,
 * never a later insertion of the same object.
 */
public final class DeduplicatingBlockingQueue<E> extends AbstractQueue<E>
        implements BlockingQueue<E> {
    // low 32 bits: occupancy; high 32 bits: dequeue sequence modulo 2^32.
    // Increment count for enqueue. Add 2^32 - 1 for simultaneous head++/count--.
    private static final long DEQUEUE_DELTA = 0xffff_ffffL;
    private static final Function<Object, Object> IDENTITY = Function.identity();
    private final AtomicLong state = new AtomicLong();
    private final ReentrantLock putLock = new ReentrantLock();
    private final Condition notFull = putLock.newCondition();
    private int waitingProducers; // guarded by putLock
    private final ReentrantLock takeLock = new ReentrantLock();
    private final Condition notEmpty = takeLock.newCondition();
    private final Function<? super E, ?> keyExtractor;
    private final Object[] elements;
    private final Object[] keys;
    private final int[] indexSlots;
    private final long[] tickets;
    private final long[] index; // packed hash / (ring slot + 1); zero means empty
    private final ProducerCursor producer = new ProducerCursor();
    private final ConsumerCursor consumer = new ConsumerCursor();
    private volatile boolean closed;

    // Keep independently written cursors off the queue object's shared cache line.
    // Padding uses ordinary Java fields, with no VM flags or internal annotations.
    private abstract static class CursorPadding {
        long p0, p1, p2, p3, p4, p5, p6, p7;
    }

    private static final class ProducerCursor extends CursorPadding {
        int putIndex;
        int reclaimIndex;
        int reclaimedSequence;
        long nextTicket;
        long q0, q1, q2, q3, q4, q5, q6, q7;
    }

    private static final class ConsumerCursor extends CursorPadding {
        int index;
        long q0, q1, q2, q3, q4, q5, q6, q7;
    }

    public DeduplicatingBlockingQueue(int capacity) {
        this(capacity, IDENTITY);
    }

    public DeduplicatingBlockingQueue(int capacity, Function<? super E, ?> keyExtractor) {
        if (capacity <= 0 || capacity > (1 << 29)) {
            throw new IllegalArgumentException("capacity must be between 1 and 2^29");
        }
        this.keyExtractor = Objects.requireNonNull(keyExtractor, "keyExtractor");
        elements = new Object[capacity];
        keys = new Object[capacity];
        indexSlots = new int[capacity];
        tickets = new long[capacity];
        int needed = capacity << 1;
        int bucketCount = 1;
        while (bucketCount < needed) {
            bucketCount <<= 1;
        }
        index = new long[bucketCount];
    }

    // Let AQS handle contention; extra tryLock spin loops compete with the
    // current owner and bypass already queued producers on every acquisition.
    private static void acquireLock(ReentrantLock lock) {
        lock.lock();
    }

    private static void acquireInterruptibly(ReentrantLock lock) throws InterruptedException {
        lock.lockInterruptibly();
    }

    private int next(int index) {
        return index + 1 == elements.length ? 0 : index + 1;
    }

    private static int spread(Object key) {
        int hash = key.hashCode();
        // Mix high-bit key namespaces as well as low-bit counters. A simple
        // xor-shift clusters concurrent producers with structured integer hashes.
        hash ^= hash >>> 16;
        hash *= 0x85ebca6b;
        hash ^= hash >>> 13;
        hash *= 0xc2b2ae35;
        return hash ^ (hash >>> 16);
    }

    private Object validatedFactoryKey(Object key, E value) {
        Object extracted = keyOf(value);
        if (!Objects.equals(key, extracted)) {
            throw new IllegalArgumentException("Factory result has a different key");
        }
        // The ring already retains the value. Avoid pinning a second equal
        // object when the value itself is the admission key.
        return extracted == value ? value : key;
    }

    private Object keyOf(E element) {
        return Objects.requireNonNull(keyExtractor.apply(
                Objects.requireNonNull(element, "element")), "key");
    }

    @SuppressWarnings("unchecked")
    private E elementAt(int index) {
        return (E) elements[index];
    }

    // All index accesses, including reclamation, are protected by putLock.
    // Return a canonical ring slot, or -(free index bucket + 1).
    private int find(Object key, int hash, int count) {
        int mask = index.length - 1;
        for (int bucket = hash & mask; ; bucket = (bucket + 1) & mask) {
            long entry = index[bucket];
            if (entry == 0L) {
                return -bucket - 1;
            }
            if ((int) (entry >>> 32) == hash) {
                int slot = (int) entry - 1;
                int distanceFromTail = producer.putIndex - slot - 1;
                if (distanceFromTail < 0) {
                    distanceFromTail += elements.length;
                }
                if (distanceFromTail < count
                        && (key == keys[slot] || key.equals(keys[slot]))) {
                    return slot;
                }
            }
        }
    }

    private static long indexEntry(int hash, int slot) {
        return ((long) hash << 32) | (slot + 1L);
    }

    private void unlinkIndex(int slot) {
        int mask = index.length - 1;
        int hole = indexSlots[slot];
        int scan = (hole + 1) & mask;
        for (long entry; (entry = index[scan]) != 0L; scan = (scan + 1) & mask) {
            int home = (int) (entry >>> 32) & mask;
            if (((hole - home) & mask) < ((scan - home) & mask)) {
                index[hole] = entry;
                indexSlots[(int) entry - 1] = hole;
                hole = scan;
            }
        }
        index[hole] = 0L;
        keys[slot] = null;
        elements[slot] = null;
    }

    private void reclaim(long snapshot) {
        int consumedSequence = (int) (snapshot >>> 32);
        int count = (int) snapshot;
        if (count == 0 && elements.length >= 32
                && consumedSequence - producer.reclaimedSequence == elements.length) {
            // A full lap leaves reclaimIndex unchanged. Each reverse position
            // is overwritten on insertion before it can be used again.
            Arrays.fill(elements, null);
            Arrays.fill(keys, null);
            Arrays.fill(index, 0L);
            producer.reclaimedSequence = consumedSequence;
            return;
        }
        if (count == 0 || (count == 1 && consumedSequence - producer.reclaimedSequence > 1)) {
            // With at most one survivor we can discard a whole retired prefix
            // without repeatedly shifting the same collision chain.
            while (producer.reclaimedSequence != consumedSequence) {
                int slot = producer.reclaimIndex;
                index[indexSlots[slot]] = 0L;
                keys[slot] = null;
                elements[slot] = null;
                producer.reclaimIndex = next(slot);
                producer.reclaimedSequence++;
            }
            if (count == 1) {
                // The snapshot fixes the survivor even if it has since been taken.
                // Its cached hash is still valid and no other bucket is occupied.
                int slot = producer.reclaimIndex;
                int bucket = indexSlots[slot];
                long entry = index[bucket];
                int home = (int) (entry >>> 32) & (index.length - 1);
                index[bucket] = 0L;
                index[home] = entry;
                indexSlots[slot] = home;
            }
            return;
        }
        while (producer.reclaimedSequence != consumedSequence) {
            unlinkIndex(producer.reclaimIndex);
            producer.reclaimIndex = next(producer.reclaimIndex);
            producer.reclaimedSequence++;
        }
    }

    private void prepareIndex(long snapshot) {
        int pending = (int) (snapshot >>> 32) - producer.reclaimedSequence;
        // Reclaim a cache-line-sized group rather than repeatedly clearing a slot
        // beside the consumer's current slot. Always reclaim before ring reuse.
        // find() ignores retired entries using the same atomic occupancy snapshot.
        if ((int) snapshot == 0 || pending >= 32 || keys[producer.putIndex] != null) {
            reclaim(snapshot);
        }
    }

    private void checkOpen() {
        if (closed) {
            throw new RejectedExecutionException("Queue is closed for insertions");
        }
    }

    // Requires putLock, prepareIndex(snapshot), and snapshot occupancy < capacity.
    private int enqueue(E element, Object key, int hash, int bucket) {
        return enqueue(element, key, hash, bucket, true);
    }

    // Batch admission defers the broadcast until all keys have been published.
    private int enqueue(E element, Object key, int hash, int bucket, boolean signalWaiters) {
        int slot = producer.putIndex;
        elements[slot] = element;
        tickets[slot] = ++producer.nextTicket;
        keys[slot] = key;
        index[bucket] = indexEntry(hash, slot);
        indexSlots[slot] = bucket;
        producer.putIndex = next(slot);
        int previousCount = (int) state.getAndIncrement();
        if (signalWaiters && waitingProducers != 0) {
            // Admission changes two predicates: capacity AND key presence.
            // Equal-key waiters may now finish even if this insertion fills the
            // queue. A single signal could wake only a different-key waiter.
            notFull.signalAll();
        }
        return previousCount;
    }

    // A consumer may already have drained and reclaimed the insertion while
    // we wait for takeLock. Drop unused payload and key locals before waiting.
    private void signalNotEmpty() {
        acquireLock(takeLock);
        try {
            notEmpty.signal();
        } finally {
            takeLock.unlock();
        }
    }

    // Called only after releasing takeLock: never reverse the lock order.
    private void afterDequeue(int previousCount, int removed) {
        if (previousCount == elements.length || previousCount == removed) {
            // Capacity waiters and shutdown need guaranteed progress. Otherwise
            // do not delay a completed dequeue behind a producer just to retire
            // references. A later producer or trimRetired() finishes that cleanup.
            if (previousCount == elements.length || closed) {
                acquireLock(putLock);
            } else if (!putLock.tryLock()) {
                return;
            }
            try {
                reclaim(state.get());
                if (previousCount == elements.length) {
                    notFull.signal();
                }
            } finally {
                putLock.unlock();
            }
        }
    }

    /** Existing canonical element, newly inserted element, or null when full. */
    public E offerOrGet(E element) {
        Object key = keyOf(element);
        int hash = spread(key);
        int previousCount;
        acquireLock(putLock);
        try {
            checkOpen();
            long snapshot = state.get();
            prepareIndex(snapshot);
            int slot = find(key, hash, (int) snapshot);
            if (slot >= 0) {
                if ((int) snapshot < elements.length) {
                    notFull.signal();
                }
                return elementAt(slot);
            }
            if ((int) snapshot == elements.length) {
                return null;
            }
            previousCount = enqueue(element, key, hash, -slot - 1);
        } finally {
            putLock.unlock();
        }
        if (previousCount == 0) {
            key = null;
            signalNotEmpty();
        }
        return element;
    }

    /**
     * Avoids constructing a new value on a duplicate/full path. A newly created
     * value must extract to the supplied key, or insertion fails without change.
     */
    public <K> E offerOrGet(K key, Function<? super K, ? extends E> factory) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(factory, "factory");
        int hash = spread(key);
        int previousCount = -1;
        E result;
        acquireLock(putLock);
        try {
            checkOpen();
            long snapshot = state.get();
            prepareIndex(snapshot);
            int slot = find(key, hash, (int) snapshot);
            if (slot >= 0) {
                if ((int) snapshot < elements.length) {
                    notFull.signal();
                }
                return elementAt(slot);
            }
            if ((int) snapshot == elements.length) {
                return null;
            }
            result = Objects.requireNonNull(factory.apply(key), "factory result");
            factory = null; // Release captured inputs before key validation.
            previousCount = enqueue(result, validatedFactoryKey(key, result), hash, -slot - 1);
        } finally {
            putLock.unlock();
        }
        if (previousCount == 0) {
            key = null; // A compact result may have replaced a large equal lookup key.
            signalNotEmpty();
        }
        return result;
    }

    /**
     * Like {@link #offerOrGet(Object, Function)}, but invokes the factory without
     * holding the producer lock.
     *
     * <p>Duplicates and full-queue misses skip construction. Otherwise this call
     * invokes the factory once, validates its result and rechecks admission.
     * Racing calls may each construct a value. A matching element still queued
     * at recheck wins even when full. After its dequeue the same key can be
     * admitted again. Use only factories whose results can be discarded.</p>
     *
     * @return the queued representative, or null for a new key with no space
     * @throws RejectedExecutionException if closed at either check
     * @throws IllegalArgumentException if the result has a different key
     * @throws NullPointerException if the key, factory, result or extracted key is null
     */
    public <K> E offerOrGetOutsideLock(K key, Function<? super K, ? extends E> factory) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(factory, "factory");
        int hash = spread(key);

        // Fast decision before doing potentially expensive factory work.
        acquireLock(putLock);
        try {
            checkOpen();
            long snapshot = state.get();
            prepareIndex(snapshot);
            int slot = find(key, hash, (int) snapshot);
            if (slot >= 0) {
                if ((int) snapshot < elements.length) {
                    notFull.signal();
                }
                return elementAt(slot);
            }
            if ((int) snapshot == elements.length) {
                return null;
            }
        } finally {
            putLock.unlock();
        }

        // Deliberately outside putLock: racing callers may create discarded values.
        E candidate = Objects.requireNonNull(factory.apply(key), "factory result");
        factory = null; // Release captured inputs before key validation.
        Object admissionKey = validatedFactoryKey(key, candidate);

        int previousCount;
        acquireLock(putLock);
        try {
            checkOpen();
            long snapshot = state.get();
            prepareIndex(snapshot);
            int slot = find(key, hash, (int) snapshot);
            if (slot >= 0) {
                if ((int) snapshot < elements.length) {
                    notFull.signal();
                }
                return elementAt(slot);
            }
            if ((int) snapshot == elements.length) {
                return null;
            }
            previousCount = enqueue(candidate, admissionKey, hash, -slot - 1);
        } finally {
            putLock.unlock();
        }
        if (previousCount == 0) {
            key = null;
            admissionKey = null;
            signalNotEmpty();
        }
        return candidate;
    }

    // AbstractQueue.add would retain its argument while offer waits to signal.
    @Override
    public boolean add(E element) {
        int previousCount = tryInsert(element);
        if (previousCount < 0) {
            throw new IllegalStateException("Queue full");
        }
        if (previousCount == 0) {
            element = null;
            signalNotEmpty();
        }
        return true;
    }

    @Override
    public boolean offer(E element) {
        int previousCount = tryInsert(element);
        if (previousCount == 0) {
            element = null;
            signalNotEmpty();
        }
        return previousCount >= 0;
    }

    // Return the previous count on insertion, or -1 for a duplicate or full queue.
    private int tryInsert(E element) {
        Object key = keyOf(element);
        int hash = spread(key);
        acquireLock(putLock);
        try {
            checkOpen();
            long snapshot = state.get();
            prepareIndex(snapshot);
            int slot = find(key, hash, (int) snapshot);
            if (slot >= 0 || (int) snapshot == elements.length) {
                if ((int) snapshot < elements.length) {
                    notFull.signal();
                }
                return -1;
            }
            return enqueue(element, key, hash, -slot - 1);
        } finally {
            putLock.unlock();
        }
    }

    /**
     * Attempts to admit a collection while acquiring the producer lock once.
     *
     * <p>Elements are snapshotted and their keys/hashes are computed before the
     * lock is acquired. Under the lock, elements are considered in source order:
     * keys still queued are skipped. A concurrent dequeue allows the same key
     * to be admitted again within this batch. Processing stops at the first
     * new key that cannot fit. The count is not a source offset for retries.
     * Earlier successful insertions are not rolled back if a later equality
     * check throws.</p>
     *
     * <p>This method does not wait for capacity. It can reduce producer lock
     * acquisitions and waiter notifications for callers that naturally submit
     * batches, at the cost of holding the producer lock for the whole admission
     * pass. It does not improve the single-element submission path.</p>
     *
     * @param source elements to consider in iteration order
     * @return number of elements newly enqueued
     * @throws NullPointerException if the collection, an element, or a key is null
     * @throws RejectedExecutionException if insertions have been closed
     */
    public int offerAll(Collection<? extends E> source) {
        Objects.requireNonNull(source, "source");
        Object[] batch = source.toArray();
        source = null; // A temporary source can otherwise pin every skipped or drained element.
        // With identity keys the private snapshot already holds every key.
        Object[] batchKeys = keyExtractor == IDENTITY ? batch : new Object[batch.length];
        int[] hashes = new int[batch.length];
        for (int i = 0; i < batch.length; i++) {
            @SuppressWarnings("unchecked")
            E element = (E) batch[i];
            Object key = keyOf(element);
            batchKeys[i] = key;
            hashes[i] = spread(key);
        }

        int inserted = 0;
        boolean notifyConsumers = false;
        acquireLock(putLock);
        try {
            checkOpen();
            for (int i = 0; i < batch.length; i++) {
                long snapshot = state.get();
                prepareIndex(snapshot);
                int slot = find(batchKeys[i], hashes[i], (int) snapshot);
                if (slot >= 0) {
                    // Later comparisons need neither the skipped value nor its extracted key.
                    batch[i] = null;
                    batchKeys[i] = null;
                    if ((int) snapshot < elements.length) {
                        notFull.signal();
                    }
                    continue;
                }
                if ((int) snapshot == elements.length) {
                    break;
                }
                @SuppressWarnings("unchecked")
                E element = (E) batch[i];
                int previousCount = enqueue(element, batchKeys[i], hashes[i], -slot - 1, false);
                // Consumers may drain this prefix while later keys are still being compared.
                batch[i] = null;
                batchKeys[i] = null;
                inserted++;
                if (previousCount == 0) {
                    notifyConsumers = true;
                }
            }
        } finally {
            if (inserted > 0 && waitingProducers != 0) {
                // Recheck key presence even if the batch filled the queue.
                notFull.signalAll();
            }
            putLock.unlock();
            if (notifyConsumers) {
                // Waiting for takeLock must not pin an unaccepted suffix or its keys.
                batch = null;
                batchKeys = null;
                hashes = null;
                signalNotEmpty();
            }
        }
        return inserted;
    }

    @Override
    public void put(E element) throws InterruptedException {
        if (insertWaiting(element, 0L, false) == 0) {
            element = null;
            signalNotEmpty();
        }
    }

    @Override
    public boolean offer(E element, long timeout, TimeUnit unit) throws InterruptedException {
        int previousCount = insertWaiting(element, unit.toNanos(timeout), true);
        if (previousCount == 0) {
            element = null;
            signalNotEmpty();
        }
        return previousCount >= 0;
    }

    // Return the pre-insertion count, or -1 for a duplicate or timeout.
    // Signal in the caller so neither frame retains a drained element while waiting for takeLock.
    private int insertWaiting(E element, long nanos, boolean timed)
            throws InterruptedException {
        Object key = keyOf(element);
        int hash = spread(key);
        acquireInterruptibly(putLock);
        try {
            for (;;) {
                checkOpen();
                long snapshot = state.get();
                prepareIndex(snapshot);
                int slot = find(key, hash, (int) snapshot);
                if (slot >= 0) {
                    if ((int) snapshot < elements.length) {
                        notFull.signal();
                    }
                    return -1;
                }
                if ((int) snapshot < elements.length) {
                    return enqueue(element, key, hash, -slot - 1);
                }
                if (timed) {
                    if (nanos <= 0L) {
                        return -1;
                    }
                }
                waitingProducers++;
                try {
                    if (timed) {
                        nanos = notFull.awaitNanos(nanos);
                    } else {
                        notFull.await();
                    }
                } finally {
                    waitingProducers--;
                }
            }
        } finally {
            // A signalled producer can exit via an equality exception. Hand off
            // its available capacity so other producers cannot remain stranded.
            if (waitingProducers != 0 && (int) state.get() < elements.length) {
                notFull.signal();
            }
            putLock.unlock();
        }
    }

    @Override
    public E take() throws InterruptedException {
        E element;
        int previousCount;
        acquireInterruptibly(takeLock);
        try {
            while ((int) state.get() == 0) {
                notEmpty.await();
            }
            element = elementAt(consumer.index);
            consumer.index = next(consumer.index);
            previousCount = (int) state.getAndAdd(DEQUEUE_DELTA);
            if (previousCount > 1) {
                notEmpty.signal();
            }
        } finally {
            takeLock.unlock();
        }
        afterDequeue(previousCount, 1);
        return element;
    }

    @Override
    public E poll(long timeout, TimeUnit unit) throws InterruptedException {
        long nanos = unit.toNanos(timeout);
        E element;
        int previousCount;
        acquireInterruptibly(takeLock);
        try {
            while ((int) state.get() == 0) {
                if (nanos <= 0L) {
                    return null;
                }
                nanos = notEmpty.awaitNanos(nanos);
            }
            element = elementAt(consumer.index);
            consumer.index = next(consumer.index);
            previousCount = (int) state.getAndAdd(DEQUEUE_DELTA);
            if (previousCount > 1) {
                notEmpty.signal();
            }
        } finally {
            takeLock.unlock();
        }
        afterDequeue(previousCount, 1);
        return element;
    }

    @Override
    public E poll() {
        E element;
        int previousCount;
        acquireLock(takeLock);
        try {
            if ((int) state.get() == 0) {
                return null;
            }
            element = elementAt(consumer.index);
            consumer.index = next(consumer.index);
            previousCount = (int) state.getAndAdd(DEQUEUE_DELTA);
            if (previousCount > 1) {
                notEmpty.signal();
            }
        } finally {
            takeLock.unlock();
        }
        afterDequeue(previousCount, 1);
        return element;
    }

    @Override
    public E peek() {
        acquireLock(takeLock);
        try {
            return (int) state.get() == 0 ? null : elementAt(consumer.index);
        } finally {
            takeLock.unlock();
        }
    }

    @Override public int size() { return (int) state.get(); }
    @Override public int remainingCapacity() { return elements.length - size(); }

    /** Reject future insertions and wake blocked producers; consumers may drain. */
    public void closeForInsertions() {
        acquireLock(putLock);
        try {
            closed = true;
            trimRetiredLocked(state.get());
            notFull.signalAll();
        } finally {
            putLock.unlock();
        }
    }

    public boolean isClosedForInsertions() { return closed; }

    /** Release references to already-dequeued values without removing queued work. */
    public void trimRetired() {
        acquireLock(putLock);
        try {
            trimRetiredLocked(state.get());
        } finally {
            putLock.unlock();
        }
    }

    private void trimRetiredLocked(long snapshot) {
        int consumed = (int) (snapshot >>> 32);
        if ((int) snapshot > 1) {
            while (consumed - producer.reclaimedSequence > 1) {
                trimCluster(consumed);
            }
        }
        reclaim(snapshot);
    }

    // Under putLock, fuse consecutive backward deletions only while every
    // intervening entry can move all the way to the leftmost hole.
    private void trimCluster(int consumed) {
        int mask = index.length - 1;
        int slot = producer.reclaimIndex;
        int hole = indexSlots[slot];
        int scan = hole;
        long entry;
        do {
            keys[slot] = null;
            elements[slot] = null;
            producer.reclaimIndex = slot = next(slot);
            producer.reclaimedSequence++;
            scan = (scan + 1) & mask;
            entry = index[scan];
        } while (producer.reclaimedSequence != consumed && (int) entry == slot + 1
                && canShift(entry, hole, scan, mask));

        while (entry != 0L && canShift(entry, hole, scan, mask)) {
            index[hole] = entry;
            indexSlots[(int) entry - 1] = hole;
            hole = (hole + 1) & mask;
            scan = (scan + 1) & mask;
            entry = index[scan];
        }

        // If the next key can only reach a suffix of the holes, finish
        // those rightmost deletions together before repairing the prefix.
        if (entry != 0L && ((scan - hole) & mask) > 2) {
            int home = (int) (entry >>> 32) & mask;
            if (((scan - home) & mask) > 1) {
                repairSuffix(home, scan, entry, mask);
                scan = home;
                entry = index[scan];
            }
        }
        repairHoles(hole, scan, entry, mask);
    }

    private void repairSuffix(int hole, int scan, long entry, int mask) {
        do {
            index[hole] = entry;
            indexSlots[(int) entry - 1] = hole;
            hole = (hole + 1) & mask;
            scan = (scan + 1) & mask;
            entry = index[scan];
        } while (entry != 0L && canShift(entry, hole, scan, mask));
        repairHoles(hole, scan, entry, mask);
    }

    private void repairHoles(int hole, int scan, long entry, int mask) {
        // Complete the earliest deletion first. Each later deletion must
        // recheck the bucket just repaired, which may now hold a new key.
        for (;;) {
            int right = (scan - 1) & mask;
            int gap = right;
            while (entry != 0L) {
                if (canShift(entry, gap, scan, mask)) {
                    index[gap] = entry;
                    indexSlots[(int) entry - 1] = gap;
                    gap = scan;
                }
                scan = (scan + 1) & mask;
                entry = index[scan];
            }
            index[gap] = 0L;
            if (right == hole) return;
            scan = right;
            if (gap != right) entry = index[scan];
            // A later key may have filled the rightmost hole. If it reaches
            // the left edge, shift it across all remaining holes at once.
            if (((scan - hole) & mask) > 1) {
                while (entry != 0L && canShift(entry, hole, scan, mask)) {
                    index[hole] = entry;
                    indexSlots[(int) entry - 1] = hole;
                    hole = (hole + 1) & mask;
                    scan = (scan + 1) & mask;
                    entry = index[scan];
                }
            }
        }
    }

    private static boolean canShift(long entry, int hole, int scan, int mask) {
        int home = (int) (entry >>> 32) & mask;
        return ((hole - home) & mask) < ((scan - home) & mask);
    }

    // Each overload must drop its own target reference before finishDrain
    // can block on a producer. Delegation would keep the caller's copy live.
    @Override
    public int drainTo(Collection<? super E> target) {
        checkDrainTarget(target);
        int removed = 0;
        acquireLock(takeLock);
        try {
            int limit = prepareDrain(target, Integer.MAX_VALUE);
            for (; removed < limit; removed++) {
                drainOne(target);
            }
            return removed;
        } finally {
            target = null;
            finishDrain(removed);
        }
    }

    @Override
    public int drainTo(Collection<? super E> target, int maxElements) {
        checkDrainTarget(target);
        if (maxElements <= 0) {
            return 0;
        }
        int removed = 0;
        acquireLock(takeLock);
        try {
            int limit = prepareDrain(target, maxElements);
            for (; removed < limit; removed++) {
                drainOne(target);
            }
            return removed;
        } finally {
            target = null;
            finishDrain(removed);
        }
    }

    private void checkDrainTarget(Collection<?> target) {
        Objects.requireNonNull(target, "target");
        if (target == this) {
            throw new IllegalArgumentException("Cannot drain into self");
        }
    }

    private int prepareDrain(Collection<?> target, int maxElements) {
        int limit = Math.min(maxElements, (int) state.get());
        // Reserve before removing anything. Subclasses may override add
        // or ensureCapacity with user callbacks.
        if (target.getClass() == ArrayList.class) {
            int size = target.size();
            if (limit > Integer.MAX_VALUE - size) {
                throw new OutOfMemoryError("Required array length too large");
            }
            ((ArrayList<?>) target).ensureCapacity(size + limit);
        }
        return limit;
    }

    private void drainOne(Collection<? super E> target) {
        target.add(elementAt(consumer.index));
        consumer.index = next(consumer.index);
    }

    // Publish only the completed prefix, including on target failure.
    private void finishDrain(int removed) {
        int previousCount = 0;
        try {
            if (removed > 0) {
                previousCount = (int) state.getAndAdd(DEQUEUE_DELTA * removed);
                if (previousCount > removed) {
                    notEmpty.signal();
                }
            }
        } finally {
            takeLock.unlock();
            if (removed > 0) {
                afterDequeue(previousCount, removed);
                // A closed queue has no future insertions to clean a partial drain.
                // Full and empty transitions already reclaim in afterDequeue.
                if (previousCount < elements.length && previousCount > removed
                        && closed && putLock.tryLock()) {
                    try {
                        trimRetiredLocked(state.get());
                    } finally {
                        putLock.unlock();
                    }
                }
            }
        }
    }

    private void fullyLock() {
        acquireLock(putLock);
        acquireLock(takeLock);
    }

    private void fullyUnlock() {
        takeLock.unlock();
        putLock.unlock();
    }

    @Override
    public boolean addAll(Collection<? extends E> source) {
        if (source == this || !(source instanceof DeduplicatingBlockingQueue<?>)) {
            return super.addAll(source);
        }
        // Release source locks before callbacks. Keep partial failures in add().
        Object[] snapshot = ((DeduplicatingBlockingQueue<?>) source).snapshotElements(true);
        source = null; // A temporary queue would otherwise retain the entire snapshot prefix.
        for (int i = 0; i < snapshot.length; i++) {
            // Do not keep a drained value in this frame while add waits to notify.
            add(takeSnapshotElement(snapshot, i));
        }
        return snapshot.length != 0;
    }

    @SuppressWarnings("unchecked")
    private E takeSnapshotElement(Object[] snapshot, int index) {
        E value = (E) snapshot[index];
        snapshot[index] = null;
        return value;
    }

    @Override
    public boolean containsAll(Collection<?> source) {
        if (!(source instanceof DeduplicatingBlockingQueue<?>)) {
            return super.containsAll(source);
        }
        // Capture the same FIFO snapshot as iterator(), without removal tickets.
        // Release the source locks before checking each element in this queue.
        Object[] snapshot = ((DeduplicatingBlockingQueue<?>) source).snapshotElements(true);
        source = null; // A temporary queue would otherwise retain the entire snapshot prefix.
        for (int i = 0; i < snapshot.length; i++) {
            if (!contains(snapshot[i])) {
                return false;
            }
            // Later comparisons need only the unvisited part of the source.
            snapshot[i] = null;
        }
        return true;
    }

    @Override
    public boolean contains(Object element) {
        if (element == null) {
            return false;
        }
        fullyLock();
        try {
            int count = (int) state.get();
            int slot = consumer.index;
            for (int i = 0; i < count; i++, slot = next(slot)) {
                if (element.equals(elements[slot])) {
                    return true;
                }
            }
            return false;
        } finally {
            fullyUnlock();
        }
    }

    @Override public boolean remove(Object element) {
        return removeMatching(element, false, 0L, 0) >= 0;
    }

    // Return the removed FIFO rank, or -1 if the insertion was absent.
    private int removeMatching(Object element, boolean identity, long ticket, int rank) {
        if (element == null) {
            return -1;
        }
        fullyLock();
        try {
            long snapshot = state.get();
            int count = (int) snapshot;
            // Iterator matching has no callbacks. A live head can be reclaimed
            // together with prior retirements without changing equals visibility.
            boolean fuse = identity && rank == 0 && count > 2 && element == elements[consumer.index]
                    && tickets[consumer.index] == ticket;
            if (!fuse) {
                trimRetiredLocked(snapshot);
            }
            int slot = consumer.index;
            int prefix = 0;
            // Other mutations can invalidate the iterator's predicted FIFO rank.
            // Trust it only for the same live insertion, otherwise scan as usual.
            if (identity && rank > 0 && rank < count) {
                int predicted = slot + rank;
                if (predicted >= elements.length) {
                    predicted -= elements.length;
                }
                if (element == elements[predicted] && tickets[predicted] == ticket) {
                    slot = predicted;
                    prefix = rank;
                }
            }
            if (!fuse && prefix == 0) {
                for (; prefix < count; prefix++, slot = next(slot)) {
                    if (identity ? element == elements[slot] && tickets[slot] == ticket
                            : element.equals(elements[slot])) {
                        break;
                    }
                }
            }
            if (prefix == count) {
                return -1;
            }
            if (prefix == 0) {
                // Both locks are held.
                // Preserve the ring and survivor tickets instead of rebuilding it.
                consumer.index = next(consumer.index);
                state.getAndAdd(DEQUEUE_DELTA);
                if (fuse) {
                    trimRetiredLocked(state.get());
                } else {
                    reclaim(state.get());
                }
                notFull.signalAll();
                return prefix;
            }
            // Repair the probe chain before moving the shorter side of the ring.
            unlinkIndex(slot);
            int hole = slot;
            long updated;
            if (prefix < count - prefix - 1) {
                while (hole != consumer.index) {
                    int src = hole == 0 ? elements.length - 1 : hole - 1;
                    moveSlot(src, hole);
                    hole = src;
                }
                // Earlier retirements were reclaimed above. The vacated head
                // needs no further cleanup, so advance both cursors together.
                consumer.index = next(hole);
                producer.reclaimIndex = consumer.index;
                producer.reclaimedSequence++;
                updated = snapshot + DEQUEUE_DELTA;
            } else {
                for (int src = next(hole); src != producer.putIndex; src = next(src)) {
                    moveSlot(src, hole);
                    hole = src;
                }
                producer.putIndex = hole;
                updated = snapshot - 1;
            }
            elements[hole] = null;
            keys[hole] = null;
            state.set(updated);
            notFull.signalAll();
            return prefix;
        } finally {
            fullyUnlock();
        }
    }

    // Both locks held. Preserve the insertion's ticket and cached hash.
    private void moveSlot(int src, int hole) {
        elements[hole] = elements[src];
        keys[hole] = keys[src];
        tickets[hole] = tickets[src];
        int bucket = indexSlots[src];
        indexSlots[hole] = bucket;
        index[bucket] = indexEntry((int) (index[bucket] >>> 32), hole);
    }

    private void resetArrays() {
        // With both locks held, retired and live slots form one ring segment.
        // The sequence difference wraps modulo 2^32, even for a full ring.
        long snapshot = state.get();
        int retired = (int) (snapshot >>> 32) - producer.reclaimedSequence;
        int retained = retired + (int) snapshot;
        if (retained <= elements.length / 16) {
            int slot = producer.reclaimIndex;
            for (int i = 0; i < retained; i++, slot = next(slot)) {
                index[indexSlots[slot]] = 0L;
                indexSlots[slot] = 0;
                keys[slot] = null;
                elements[slot] = null;
            }
        } else {
            Arrays.fill(elements, null);
            Arrays.fill(keys, null);
            Arrays.fill(index, 0L);
            Arrays.fill(indexSlots, 0);
        }
        producer.putIndex = 0;
        consumer.index = 0;
        producer.reclaimIndex = 0;
        producer.reclaimedSequence = 0;
    }

    @Override
    public boolean removeAll(Collection<?> c) {
        // Only skip the snapshot for known empty instances. Arbitrary collections
        // can implement contains with callbacks or change during traversal.
        if (c == Collections.emptyList() || c == Collections.emptySet()
                || c == java.util.List.of() || c == java.util.Set.of()) {
            return false;
        }
        return removeIf(c::contains);
    }

    @Override
    public boolean retainAll(Collection<?> c) {
        Objects.requireNonNull(c);
        return removeIf(element -> !c.contains(element));
    }

    @Override
    public boolean removeIf(Predicate<? super E> filter) {
        Objects.requireNonNull(filter);
        RemovalIterator<E> it = snapshotIteratorOrNull();
        if (it == null) {
            return false;
        }
        // A concurrent consumer may have removed every matching insertion.
        boolean changed = false;
        while (it.hasNext()) {
            if (filter.test(it.next()) && it.removeIfPresent()) {
                changed = true;
            }
        }
        return changed;
    }

    @Override
    public void clear() {
        fullyLock();
        try {
            resetArrays();
            state.set(0L);
            notFull.signalAll();
        } finally {
            fullyUnlock();
        }
    }

    @Override
    public Object[] toArray() {
        return snapshotElements(false);
    }

    private static final Object[] EMPTY_SNAPSHOT = new Object[0];

    @Override
    public String toString() {
        Object[] snapshot = snapshotElements(true);
        if (snapshot.length == 0) {
            return "[]";
        }
        // Reuse the private snapshot so each element is formatted exactly once.
        long length = 2L * snapshot.length; // brackets and separators
        for (int i = 0; i < snapshot.length; i++) {
            Object element = snapshot[i];
            String text = element == this ? "(this Collection)" : element.toString();
            snapshot[i] = text;
            length += text == null ? 4 : text.length();
        }
        if (length > Integer.MAX_VALUE) {
            throw new OutOfMemoryError("Queue string too large");
        }
        if (snapshot.length == 1) {
            // Avoid a second full-sized buffer for a single formatted value.
            return "[" + (String) snapshot[0] + "]";
        }
        // For long text, StringJoiner's reference array costs less than a
        // second full text buffer. Keep short entries on the compact path.
        if (length >= 4096 && length >= 64L * snapshot.length) {
            StringJoiner result = new StringJoiner(", ", "[", "]");
            for (Object text : snapshot) {
                result.add((String) text);
            }
            return result.toString();
        }
        StringBuilder result = new StringBuilder((int) length).append('[');
        for (int i = 0; i < snapshot.length; i++) {
            if (i != 0) {
                result.append(", ");
            }
            result.append((String) snapshot[i]);
            snapshot[i] = null; // Release formatted text before the final String copy.
        }
        return result.append(']').toString();
    }

    @Override
    public void forEach(Consumer<? super E> action) {
        Objects.requireNonNull(action);
        // A slow later callback should not keep earlier payloads alive after dequeue.
        Object[] snapshot = snapshotElements(true);
        for (int i = 0; i < snapshot.length; i++) {
            @SuppressWarnings("unchecked")
            E value = (E) snapshot[i];
            snapshot[i] = null;
            action.accept(value);
        }
    }

    private Object[] snapshotElements(boolean reuseEmpty) {
        fullyLock();
        try {
            int size = (int) state.get();
            if (reuseEmpty && size == 0) return EMPTY_SNAPSHOT;
            Object[] snapshot = new Object[size];
            // Avoid bulk-copy overhead on small untyped snapshots.
            if (snapshot.length <= 16) {
                int slot = consumer.index;
                for (int i = 0; i < snapshot.length; i++, slot = next(slot)) {
                    snapshot[i] = elements[slot];
                }
            } else {
                copyElements(snapshot, snapshot.length);
            }
            return snapshot;
        } finally {
            fullyUnlock();
        }
    }

    @Override
    public <T> T[] toArray(IntFunction<T[]> generator) {
        // Match Collection's single generator call before acquiring either lock.
        T[] array = generator.apply(0);
        generator = null; // Release captured inputs before allocating the snapshot.
        return toArray(array);
    }

    @Override
    public <T> T[] toArray(T[] array) {
        Objects.requireNonNull(array, "array");
        fullyLock();
        try {
            int count = (int) state.get();
            if (array.length < count) {
                Class<?> component = array.getClass().getComponentType();
                array = null; // Release a temporary array and its contents before allocating.
                @SuppressWarnings("unchecked") // Preserve the caller's runtime component type.
                T[] allocated = (T[]) Array.newInstance(component, count);
                array = allocated;
            }
            copyElements(array, count);
            if (array.length > count) array[count] = null;
            return array;
        } finally {
            fullyUnlock();
        }
    }

    // Both locks held. Only the removable iterator needs insertion tickets.
    private void copyElements(Object[] destination, int count) {
        int first = Math.min(count, elements.length - consumer.index);
        System.arraycopy(elements, consumer.index, destination, 0, first);
        if (first < count) {
            System.arraycopy(elements, 0, destination, first, count - first);
        }
    }

    @Override
    public Spliterator<E> spliterator() {
        // Do not advertise DISTINCT: admission keys may differ for equal elements.
        Object[] snapshot = snapshotElements(true);
        return new SnapshotSpliterator<>(snapshot, 0, snapshot.length);
    }

    // Splits own disjoint ranges. A retained split must not pin values already
    // visited by another split, or the whole array once its own range is spent.
    private static final class SnapshotSpliterator<T> implements Spliterator<T> {
        private Object[] array;
        private int cursor;
        private final int fence;

        private SnapshotSpliterator(Object[] array, int cursor, int fence) {
            this.array = array;
            this.cursor = cursor;
            this.fence = fence;
        }

        @Override public int characteristics() {
            return ORDERED | NONNULL | SIZED | SUBSIZED;
        }

        @Override public long estimateSize() { return fence - cursor; }

        @Override public Spliterator<T> trySplit() {
            int mid = (cursor + fence) >>> 1;
            if (mid == cursor) return null;
            var prefix = new SnapshotSpliterator<T>(array, cursor, mid);
            cursor = mid;
            return prefix;
        }

        @Override @SuppressWarnings("unchecked")
        public boolean tryAdvance(Consumer<? super T> action) {
            Objects.requireNonNull(action);
            if (cursor == fence) return false;
            T value = (T) array[cursor];
            array[cursor++] = null;
            if (cursor == fence) array = null;
            action.accept(value);
            return true;
        }

        @Override @SuppressWarnings("unchecked")
        public void forEachRemaining(Consumer<? super T> action) {
            Objects.requireNonNull(action);
            if (cursor == fence) return;
            // Match the JDK array traversal: claim the range before callbacks,
            // even if an action throws or reenters this traversal.
            Object[] values = array;
            int i = cursor;
            cursor = fence;
            array = null;
            try {
                while (i < fence) {
                    T value = (T) values[i];
                    values[i++] = null;
                    action.accept(value);
                }
            } finally {
                if (i < fence) Arrays.fill(values, i, fence, null);
            }
        }
    }

    @Override
    public Iterator<E> iterator() {
        RemovalIterator<E> it = snapshotIteratorOrNull();
        return it == null ? Collections.emptyIterator() : it;
    }

    private RemovalIterator<E> snapshotIteratorOrNull() {
        Object[] snapshot;
        long[] snapshotTickets;
        fullyLock();
        try {
            int size = (int) state.get();
            if (size == 0) {
                return null;
            }
            snapshot = new Object[size];
            snapshotTickets = new long[snapshot.length];
            int slot = consumer.index;
            for (int i = 0; i < snapshot.length; i++, slot = next(slot)) {
                snapshot[i] = elements[slot];
                snapshotTickets[i] = tickets[slot];
            }
        } finally {
            fullyUnlock();
        }
        return new RemovalIterator<>(this, snapshot, snapshotTickets);
    }

    // Static so a spent iterator need not retain the queue or its future contents.
    private static final class RemovalIterator<T> implements Iterator<T> {
        private DeduplicatingBlockingQueue<T> queue;
        private Object[] snapshot;
        private long[] snapshotTickets;
        private int cursor;
        private int rankOffset;
        private T last;
        private long lastTicket;

        private RemovalIterator(DeduplicatingBlockingQueue<T> queue, Object[] snapshot, long[] tickets) {
            this.queue = queue;
            this.snapshot = snapshot;
            this.snapshotTickets = tickets;
        }

        @Override public boolean hasNext() { return snapshot != null; }

        @SuppressWarnings("unchecked")
        @Override public T next() {
            if (!hasNext()) {
                throw new NoSuchElementException();
            }
            last = (T) snapshot[cursor];
            lastTicket = snapshotTickets[cursor];
            snapshot[cursor++] = null;
            if (cursor == snapshot.length) {
                // The final remove still needs the queue, last element and ticket.
                snapshot = null;
                snapshotTickets = null;
            }
            return last;
        }

        @Override public void remove() {
            removeIfPresent();
        }

        private boolean removeIfPresent() {
            if (last == null) {
                throw new IllegalStateException();
            }
            int rank = queue.removeMatching(last, true, lastTicket, cursor - 1 - rankOffset);
            if (rank >= 0) {
                // The next snapshot element now occupies this rank unless others intervene.
                rankOffset = cursor - rank;
            }
            last = null;
            if (!hasNext()) {
                queue = null;
            }
            return rank >= 0;
        }
    }
}
