package io.github.xuminghai1.concurrent;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.lang.reflect.Field;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

import static org.junit.jupiter.api.Assertions.*;

/** Fault injection on element insertion, distinct from lazy factory validation. */
final class DeduplicatingBlockingQueueInsertionCallbackTest {
    private enum Fault { EXTRACT, HASH, EQUALS }
    private enum Operation { OFFER, CANONICAL, PUT, TIMED }

    private record Key(int id, Fault fault, RuntimeException failure) {
        @Override public int hashCode() {
            if (fault == Fault.HASH) throw failure;
            return 0;
        }
        @Override public boolean equals(Object other) {
            if (fault == Fault.EQUALS) throw failure;
            return other instanceof Key key && id == key.id;
        }
    }
    private record Item(Key key) {}

    @ParameterizedTest
    @EnumSource(QueueImplementation.class)
    void elementInsertionFailuresPreserveWrappedQueueAndPermitRecovery(QueueImplementation implementation)
            throws Exception {
        for (Operation operation : Operation.values()) {
            for (Fault fault : Fault.values()) {
                for (boolean full : new boolean[]{false, true}) {
                    verify(implementation, operation, fault, full);
                }
            }
        }
    }

    private static Item healthy(int id) { return new Item(new Key(id, null, null)); }

    private static void verify(QueueImplementation implementation, Operation operation,
                               Fault fault, boolean full) throws Exception {
        var subject = implementation.<Item>create(3, item -> {
            if (item.key.fault == Fault.EXTRACT) throw item.key.failure;
            return item.key;
        });
        var queue = subject.queue();
        Item retired = healthy(0), first = healthy(1), second = healthy(2), wrapped = healthy(3);
        queue.add(retired);
        queue.add(first);
        queue.add(second);
        assertSame(retired, queue.poll());
        if (full) queue.add(wrapped);
        RuntimeException failure = new IllegalStateException(operation + "/" + fault + "/" + full);
        Item rejected = new Item(new Key(4, fault, failure));
        assertSame(failure, assertThrows(IllegalStateException.class, () -> {
            switch (operation) {
                case OFFER -> queue.offer(rejected);
                case CANONICAL -> subject.offerOrGet(rejected);
                case PUT -> queue.put(rejected);
                case TIMED -> queue.offer(rejected, 1, TimeUnit.DAYS);
            }
        }));

        // A different thread detects a leaked reentrant producer lock. Timed
        // lock acquisition bounds failure even if an insertion forgets unlock.
        Field field = queue.getClass().getDeclaredField(
                implementation == QueueImplementation.LINKED_HASH_MAP ? "lock" : "putLock");
        field.setAccessible(true);
        ReentrantLock lock = (ReentrantLock) field.get(queue);
        FutureTask<Void> recovery = new FutureTask<>(() -> {
            assertTrue(lock.tryLock(5, TimeUnit.SECONDS), "producer lock leaked");
            lock.unlock();
            assertEquals(full ? 3 : 2, queue.size());
            assertEquals(full ? 0 : 1, queue.remainingCapacity());
            assertSame(first, subject.offerOrGet(healthy(1)));
            assertSame(second, subject.offerOrGet(healthy(2)));
            assertSame(first, queue.poll());
            Item retry = healthy(4);
            assertSame(retry, subject.offerOrGet(retry));
            assertSame(second, queue.poll());
            if (full) assertSame(wrapped, queue.poll());
            assertSame(retry, queue.poll());
            assertNull(queue.poll());
            assertEquals(3, queue.remainingCapacity());
            assertSame(retired, subject.offerOrGet(retired));
            assertSame(retired, queue.poll());
            return null;
        });
        Thread worker = Thread.ofVirtual().start(recovery);
        try {
            recovery.get(10, TimeUnit.SECONDS);
        } finally {
            worker.interrupt();
            worker.join(5_000);
            assertFalse(worker.isAlive(), "recovery thread survived");
        }
    }
}
