package io.github.xuminghai1.concurrent;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.lang.reflect.Field;
import java.util.AbstractCollection;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;

final class ConcurrentHashMapQueueRegressionTest {
    private static final class UnorderedKey implements Comparable<UnorderedKey> {
        final int id;
        UnorderedKey(int id) { this.id = id; }
        @Override public int hashCode() { return 0; }
        @Override public boolean equals(Object other) {
            return other instanceof UnorderedKey key && id == key.id;
        }
        @Override public int compareTo(UnorderedKey other) {
            throw new IllegalArgumentException("ordering unavailable");
        }
    }

    @ParameterizedTest
    @EnumSource(value = QueueImplementation.class, names = {"LINKED_HASH_MAP", "CONCURRENT_HASH_MAP"})
    void failedMapPutAfterFactoryLeavesNoFifoEntry(QueueImplementation implementation) {
        class Key {
            final int id;
            RuntimeException failure;

            Key(int id) { this.id = id; }
            @Override public int hashCode() { return 0; }
            @Override public boolean equals(Object other) {
                if (failure != null) throw failure;
                return other instanceof Key key && id == key.id;
            }
        }

        // Exercise short collision chains and tree bins without counting comparisons.
        for (int count : new int[]{2, 32}) {
            var subject = implementation.<Key>create(count + 1);
            var queue = subject.queue();
            var originals = new ArrayList<Key>();
            for (int i = 0; i < count; i++) {
                var original = new Key(i);
                queue.add(original);
                originals.add(original);
            }

            var candidate = new Key(count);
            var failure = new IllegalStateException("collision during Map.put");
            assertSame(failure, assertThrows(IllegalStateException.class,
                    () -> subject.offerOrGet(candidate, key -> {
                        // Lookup succeeded. Returning the same key bypasses validation
                        // equality, so the next comparison is inside the map write.
                        key.failure = failure;
                        return key;
                    })));
            assertEquals(count, queue.size());
            assertEquals(1, queue.remainingCapacity());
            var snapshot = queue.iterator();
            for (Key original : originals) {
                assertSame(original, snapshot.next());
                assertSame(original, subject.offerOrGet(new Key(original.id)));
            }
            assertFalse(snapshot.hasNext(), "failed insertion leaked into FIFO");

            var retry = new Key(count);
            assertSame(retry, subject.offerOrGet(retry));
            assertSame(retry, subject.offerOrGet(new Key(count)));
            for (Key original : originals) assertSame(original, queue.poll());
            assertSame(retry, queue.poll());
            assertTrue(queue.isEmpty());
            assertEquals(count + 1, queue.remainingCapacity());
        }
    }

    @ParameterizedTest
    @EnumSource(QueueImplementation.class)
    void collidingComparableKeysNeverInvokeNaturalOrderingOrLeaveGhosts(QueueImplementation implementation) {
        var subject = implementation.<UnorderedKey>create(64);
        var queue = subject.queue();
        var originals = new ArrayList<UnorderedKey>();
        for (int i = 0; i < 32; i++) {
            var key = new UnorderedKey(i);
            originals.add(key);
            assertTrue(queue.offer(key));
            assertSame(key, subject.offerOrGet(new UnorderedKey(i)));
            assertEquals(i + 1, queue.size());
        }
        Iterator<UnorderedKey> stale = queue.iterator();
        assertSame(originals.getFirst(), stale.next());
        for (UnorderedKey key : originals) assertSame(key, queue.poll());
        assertEquals(0, queue.size());
        assertEquals(64, queue.remainingCapacity());
        assertNull(queue.peek());
        var replacement = new UnorderedKey(0);
        assertSame(replacement, subject.offerOrGet(replacement));
        stale.remove();
        assertSame(replacement, queue.poll());
        assertTrue(queue.isEmpty());
    }

    @ParameterizedTest
    @EnumSource(value = QueueImplementation.class, names = {"ARRAY", "CONCURRENT_HASH_MAP"})
    void consumersCompleteWhileFactoryIsPaused(QueueImplementation implementation) throws Exception {
        var subject = implementation.<Integer>create(3);
        var queue = subject.queue();
        queue.addAll(List.of(1, 2));
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var workers = new Workers();
        try {
            var producer = workers.start(() -> subject.offerOrGet(3, key -> {
                entered.countDown();
                await(release);
                return key;
            }));
            await(entered);
            var consumer = workers.start(() -> List.of(queue.take(), queue.take()));
            assertEquals(List.of(1, 2), consumer.get(5, TimeUnit.SECONDS));
            assertEquals(0, queue.size());
            release.countDown();
            assertEquals(3, producer.get(5, TimeUnit.SECONDS));
            assertEquals(3, queue.poll());
        } finally { release.countDown(); workers.close(); }
    }

    @ParameterizedTest
    @EnumSource(value = QueueImplementation.class, names = {"ARRAY", "CONCURRENT_HASH_MAP"})
    void producerAndCloseCompleteWhileDrainTargetIsPaused(QueueImplementation implementation) throws Exception {
        var subject = implementation.<Integer>create(3);
        var queue = subject.queue();
        queue.addAll(List.of(1, 2));
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var target = new AbstractCollection<Integer>() {
            @Override public Iterator<Integer> iterator() { return List.<Integer>of().iterator(); }
            @Override public int size() { return 0; }
            @Override public boolean add(Integer element) {
                entered.countDown();
                await(release);
                return false;
            }
        };
        var workers = new Workers();
        try {
            var drain = workers.start(() -> queue.drainTo(target, 1));
            await(entered);
            var producer = workers.start(() -> {
                assertTrue(queue.offer(3));
                subject.closeForInsertions();
                return null;
            });
            producer.get(5, TimeUnit.SECONDS);
            assertTrue(subject.isClosedForInsertions());
            assertEquals(3, queue.size()); // drain has not published its prefix
            release.countDown();
            assertEquals(1, drain.get(5, TimeUnit.SECONDS));
            assertEquals(List.of(2, 3), new ArrayList<>(queue));
        } finally { release.countDown(); workers.close(); }
    }

    private static final class PausingKey {
        final int id;
        final CountDownLatch entered, release;
        boolean paused;
        PausingKey(int id) { this(id, null, null); }
        PausingKey(int id, CountDownLatch entered, CountDownLatch release) {
            this.id = id; this.entered = entered; this.release = release;
        }
        @Override public int hashCode() { return 0; }
        @Override public boolean equals(Object other) {
            if (entered != null && !paused) {
                paused = true;
                entered.countDown();
                await(release);
            }
            return other instanceof PausingKey key && id == key.id;
        }
    }

    @Test
    void lookupRetriesWhenConsumerRemovesItsObservedGeneration() throws Exception {
        // Pause a lock-free CHM get inside equality; poll must finish independently.
        // On resume the producer must see freed capacity, not phantom full/stale canonical.
        for (boolean sameKey : new boolean[]{false, true}) {
            var queue = new ConcurrentHashMapDeduplicatingBlockingQueue<PausingKey>(2);
            var original = new PausingKey(1);
            queue.add(original);
            var entered = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            var replacement = new PausingKey(sameKey ? 1 : 2, entered, release);
            var workers = new Workers();
            try {
                var producer = workers.start(() -> queue.offerOrGet(replacement));
                await(entered);
                var consumer = workers.start(queue::poll);
                assertSame(original, consumer.get(5, TimeUnit.SECONDS));
                assertEquals(0, queue.size());
                assertEquals(0, map(queue).size());
                release.countDown();
                assertSame(replacement, producer.get(5, TimeUnit.SECONDS));
                assertSame(replacement, queue.poll());
                assertEquals(0, map(queue).size());
            } finally { release.countDown(); workers.close(); }
        }
    }

    @Test
    void fullSnapshotIsRetriedAfterConcurrentKeyRelease() throws Exception {
        var queue = new ConcurrentHashMapDeduplicatingBlockingQueue<PausingKey>(1);
        var original = new PausingKey(1);
        queue.add(original);
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var replacement = new PausingKey(1, entered, release);
        var workers = new Workers();
        try {
            var producer = workers.start(() -> queue.offerOrGet(replacement));
            await(entered);
            var consumer = workers.start(queue::poll);
            // A full-queue consumer publishes removal before acquiring putLock
            // for signalling. Observe publication without waiting for its return.
            awaitTrue(() -> queue.size() == 0);
            release.countDown();
            assertSame(replacement, producer.get(5, TimeUnit.SECONDS));
            assertSame(original, consumer.get(5, TimeUnit.SECONDS));
            assertSame(replacement, queue.poll());
            assertEquals(0, map(queue).size());
        } finally { release.countDown(); workers.close(); }
    }

    @Test
    void delayedPhysicalDeletionCannotReturnRetiredCanonicalOrEraseReplacement() throws Exception {
        var queue = new ConcurrentHashMapDeduplicatingBlockingQueue<UnorderedKey>(2);
        var original = new UnorderedKey(1);
        var replacement = new UnorderedKey(1);
        queue.add(original);
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var workers = new Workers();
        try {
            Map<?, ?> entries = map(queue);
            var holder = workers.startPlatform(() -> {
                holdFirstBin(entries, entered, release);
                return null;
            });
            await(entered);
            var consumer = workers.startPlatform(queue::poll);
            awaitTrue(() -> queue.size() == 0);
            assertEquals(1, entries.size(), "physical map deletion should still be pending");
            var producer = workers.startPlatform(() -> queue.offerOrGet(replacement));
            Thread producerThread = workers.threads.getLast();
            awaitTrue(() -> producerThread.getState() == Thread.State.BLOCKED || producer.isDone());
            assertFalse(producer.isDone(), "retired canonical escaped before re-admission");
            release.countDown();
            holder.get(5, TimeUnit.SECONDS);
            assertSame(original, consumer.get(5, TimeUnit.SECONDS));
            assertSame(replacement, producer.get(5, TimeUnit.SECONDS));
            assertSame(replacement, queue.offerOrGet(new UnorderedKey(1)));
            assertSame(replacement, queue.poll());
            assertEquals(0, entries.size());
        } finally { release.countDown(); workers.close(); }
    }

    private static <K, V> void holdFirstBin(Map<K, V> map, CountDownLatch entered, CountDownLatch release) {
        K key = map.keySet().iterator().next();
        map.computeIfPresent(key, (ignored, value) -> {
            entered.countDown();
            await(release);
            return value;
        });
    }

    @Test
    void sequenceWrapAndInteriorRemovalKeepMembershipAligned() throws Exception {
        var queue = new ConcurrentHashMapDeduplicatingBlockingQueue<UnorderedKey>(4);
        ((AtomicLong) field(queue, "state")).set(0xffff_fffe_0000_0000L);
        var first = new UnorderedKey(0);
        var middle = new UnorderedKey(1);
        var last = new UnorderedKey(2);
        queue.addAll(List.of(first, middle, last));
        Iterator<UnorderedKey> stale = queue.iterator();
        assertSame(first, stale.next());
        assertSame(first, queue.poll());
        assertTrue(queue.remove(middle));
        queue.add(first);
        stale.remove();
        assertSame(last, queue.offerOrGet(new UnorderedKey(2)));
        assertSame(last, queue.poll());
        assertSame(first, queue.poll());
        assertEquals(0, map(queue).size());
        assertEquals(0, queue.size());
        assertNull(field(field(queue, "head"), "entry"), "dummy retains consumed payload");
        queue.addAll(List.of(first, middle, last));
        queue.clear();
        assertEquals(0, map(queue).size());
        assertTrue(queue.offer(first));
        assertSame(first, queue.poll());
    }

    @Test
    void collidingTreeBinRetirementDoesNotCallBusinessCallbacks() {
        final class GuardedKey {
            final int id;
            boolean retired;
            GuardedKey(int id) { this.id = id; }
            @Override public int hashCode() {
                if (retired) fail("dequeue called hashCode");
                return 0;
            }
            @Override public boolean equals(Object other) {
                if (retired) fail("dequeue called equals");
                return other instanceof GuardedKey key && id == key.id;
            }
        }
        var queue = new ConcurrentHashMapDeduplicatingBlockingQueue<GuardedKey>(64);
        var keys = new ArrayList<GuardedKey>();
        for (int i = 0; i < 32; i++) {
            var key = new GuardedKey(i);
            keys.add(key);
            queue.add(key);
        }
        for (var key : keys) key.retired = true;
        for (var key : keys) assertSame(key, queue.poll());
        assertTrue(queue.isEmpty());
    }

    private static Map<?, ?> map(Object queue) throws Exception { return (Map<?, ?>) field(queue, "entries"); }
    private static Object field(Object owner, String name) throws Exception {
        Field field = owner.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(owner);
    }
    private static void await(CountDownLatch latch) {
        try { assertTrue(latch.await(5, TimeUnit.SECONDS), "latch timed out"); }
        catch (InterruptedException failure) { Thread.currentThread().interrupt(); throw new AssertionError(failure); }
    }
    private static void awaitTrue(BooleanSupplier predicate) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!predicate.getAsBoolean()) {
            assertTrue(System.nanoTime() < deadline, "condition timed out");
            LockSupport.parkNanos(100_000);
        }
    }
    private static final class Workers {
        final List<Thread> threads = new ArrayList<>();
        <T> FutureTask<T> start(Callable<T> callable) {
            var task = new FutureTask<>(callable);
            threads.add(Thread.ofVirtual().start(task));
            return task;
        }
        <T> FutureTask<T> startPlatform(Callable<T> callable) {
            var task = new FutureTask<>(callable);
            threads.add(Thread.ofPlatform().daemon().start(task));
            return task;
        }
        void close() throws InterruptedException {
            for (Thread thread : threads) thread.interrupt();
            for (Thread thread : threads) {
                thread.join(5_000);
                assertFalse(thread.isAlive(), "worker survived cleanup");
            }
        }
    }
}
