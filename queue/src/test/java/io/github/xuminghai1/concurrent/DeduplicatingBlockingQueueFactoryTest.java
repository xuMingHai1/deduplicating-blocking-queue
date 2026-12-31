package io.github.xuminghai1.concurrent;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.locks.ReentrantLock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Factory failure histories with concurrent consumption and queued lock acquisition. */
final class DeduplicatingBlockingQueueFactoryTest {
    private static final long TIMEOUT_SECONDS = 5L;

    @Test
    void factoryIndexReusesCanonicalElementWhenItIsItsOwnKey() throws ReflectiveOperationException {
        Field keys = DeduplicatingBlockingQueue.class.getDeclaredField("keys");
        keys.setAccessible(true);
        for (boolean outside : new boolean[] {false, true}) {
            var queue = new DeduplicatingBlockingQueue<String>(1);
            String lookup = new String("same");
            String value = new String("same");
            String accepted = outside
                    ? queue.offerOrGetOutsideLock(lookup, ignored -> value)
                    : queue.offerOrGet(lookup, ignored -> value);

            assertSame(value, accepted);
            assertSame(value, ((Object[]) keys.get(queue))[0]);
            assertSame(value, queue.offerOrGet(lookup));
            assertSame(value, queue.remove());
            assertSame(lookup, queue.offerOrGet(lookup));
        }
    }

    private enum Failure {
        FACTORY, NULL_RESULT, NULL_KEY, WRONG_KEY, EXTRACTOR, EQUALITY;

        Class<? extends RuntimeException> exceptionType() {
            return switch (this) {
                case NULL_RESULT, NULL_KEY -> NullPointerException.class;
                case WRONG_KEY -> IllegalArgumentException.class;
                default -> IllegalStateException.class;
            };
        }

        Element result(Key requested, RuntimeException failure) {
            return switch (this) {
                case FACTORY -> throw failure;
                case NULL_RESULT -> null;
                case NULL_KEY -> new Element(null, null);
                case WRONG_KEY -> new Element(new Key(3, null), null);
                case EXTRACTOR -> new Element(requested, failure);
                case EQUALITY -> new Element(new Key(requested.value, failure), null);
            };
        }
    }

    // All keys collide to exercise live and retired entries in the same probe chain.
    // The failure field is an intentional callback fault, never a production key.
    private record Key(int value, RuntimeException comparisonFailure) {
        @Override public int hashCode() { return 0; }
        @Override public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof Key key)) {
                return false;
            }
            if (comparisonFailure != null) {
                throw comparisonFailure;
            }
            if (key.comparisonFailure != null) {
                throw key.comparisonFailure;
            }
            return value == key.value;
        }
    }

    private record Element(Key key, RuntimeException extractionFailure) {}

    @Test
    void factoryFailuresPreserveLiveTailAndReleaseBlockedPut() throws Exception {
        verifyFailureHistories(false);
    }

    @Test
    void factoryFailuresAfterEmptyDrainReleaseBlockedTimedOffer() throws Exception {
        verifyFailureHistories(true);
    }

    private static void verifyFailureHistories(boolean drainAll) throws Exception {
        for (Failure mode : Failure.values()) {
            var queue = new DeduplicatingBlockingQueue<Element>(3, element -> {
                if (element.extractionFailure() != null) {
                    throw element.extractionFailure();
                }
                return element.key();
            });
            Element head = new Element(new Key(0, null), null);
            Element tail = new Element(new Key(1, null), null);
            Key requested = new Key(2, null);
            Element healthy = new Element(requested, null);
            queue.add(head);
            queue.add(tail);
            ReentrantLock putLock = producerLock(queue);
            CountDownLatch entered = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            RuntimeException failure = new IllegalStateException("expected " + mode);
            List<Thread> threads = new ArrayList<>();
            var rejected = new FutureTask<RuntimeException>(() -> assertThrows(
                    mode.exceptionType(), () -> queue.offerOrGet(requested, key -> {
                        // Test-only barrier: consumers can progress while this
                        // callback holds putLock, leaving retired entries behind.
                        entered.countDown();
                        awaitRelease(release);
                        return mode.result(key, failure);
                    }), mode.name()));
            try {
                threads.add(Thread.ofVirtual().start(rejected));
                assertTrue(entered.await(TIMEOUT_SECONDS, TimeUnit.SECONDS),
                        "factory did not reach barrier: " + mode);
                var consume = new FutureTask<List<Element>>(() -> {
                    List<Element> drained = new ArrayList<>();
                    queue.drainTo(drained, drainAll ? 2 : 1);
                    return drained;
                });
                threads.add(Thread.ofVirtual().start(consume));
                List<Element> drained = consume.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
                assertEquals(drainAll ? 2 : 1, drained.size(), mode.name());
                assertSame(head, drained.getFirst());
                if (drainAll) {
                    assertSame(tail, drained.getLast());
                }
                var accepted = new FutureTask<Boolean>(() -> {
                    if (drainAll) {
                        // A one-day operation timeout cannot masquerade as
                        // successful progress within the five-second test bound.
                        return queue.offer(healthy, 1, TimeUnit.DAYS);
                    }
                    queue.put(healthy);
                    return true;
                });
                Thread producer = Thread.ofVirtual().start(accepted);
                threads.add(producer);
                awaitLockWaiter(putLock, producer);
                release.countDown();

                RuntimeException actual = rejected.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
                if (mode == Failure.FACTORY || mode == Failure.EXTRACTOR
                        || mode == Failure.EQUALITY) {
                    assertSame(failure, actual, "callback exception was replaced: " + mode);
                }
                // No extra dequeue, clear or notification may rescue the producer.
                assertTrue(accepted.get(TIMEOUT_SECONDS, TimeUnit.SECONDS), mode.name());
                assertEquals(drainAll ? 1 : 2, queue.size(), "failed factory published: " + mode);
                assertSame(healthy, queue.offerOrGet(new Key(2, null), key -> {
                    throw new AssertionError("canonical retry invoked the factory");
                }));
                // Reuse a retired colliding key before consuming any surviving item.
                Element reused = new Element(new Key(0, null), null);
                assertSame(reused, queue.offerOrGet(reused.key(), key -> reused));
                if (!drainAll) {
                    assertSame(tail, queue.poll(), "factory failure changed live FIFO tail");
                }
                assertSame(healthy, queue.poll(), "failed key was not reusable");
                assertSame(reused, queue.poll(), "retired key lost its new identity");
                assertTrue(queue.isEmpty());
            } finally {
                release.countDown();
                for (Thread thread : threads) {
                    thread.interrupt();
                }
                List<Thread> survivors = new ArrayList<>();
                for (Thread thread : threads) {
                    thread.join(TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS));
                    if (thread.isAlive()) {
                        survivors.add(thread);
                    }
                }
                assertTrue(survivors.isEmpty(), "factory history threads survived: " + survivors);
            }
        }
    }

    private static void awaitRelease(CountDownLatch release) {
        try {
            assertTrue(release.await(TIMEOUT_SECONDS, TimeUnit.SECONDS),
                    "factory barrier was not released");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError("factory barrier interrupted", interrupted);
        }
    }

    private static ReentrantLock producerLock(DeduplicatingBlockingQueue<?> queue)
            throws ReflectiveOperationException {
        Field field = DeduplicatingBlockingQueue.class.getDeclaredField("putLock");
        field.setAccessible(true);
        return (ReentrantLock) field.get(queue);
    }

    private static void awaitLockWaiter(ReentrantLock lock, Thread thread) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(TIMEOUT_SECONDS);
        while (!lock.hasQueuedThread(thread)) {
            assertTrue(System.nanoTime() < deadline,
                    "healthy producer did not queue for the factory's lock");
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1L));
        }
    }
}
