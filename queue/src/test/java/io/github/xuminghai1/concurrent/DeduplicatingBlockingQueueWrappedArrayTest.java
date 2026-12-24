package io.github.xuminghai1.concurrent;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntFunction;

import static org.junit.jupiter.api.Assertions.*;

final class DeduplicatingBlockingQueueWrappedArrayTest {
    private record Keyed(int key, String value) {
        @Override
        public boolean equals(Object other) {
            return other instanceof Keyed element && value.equals(element.value);
        }

        @Override
        public int hashCode() {
            return value.hashCode();
        }
    }

    private record Token(int sequence) {}

    @Test
    void wrappedSnapshotKeepsTheSameOrderAcrossCopySizes() {
        var queue = new DeduplicatingBlockingQueue<Token>(19);
        for (int i = 0; i < 13; i++) {
            queue.add(new Token(-1));
            queue.remove();
        }
        Token[] tokens = new Token[19];
        for (int i = 0; i < tokens.length; i++) {
            tokens[i] = new Token(i);
            queue.add(tokens[i]);
            Object[] snapshot = queue.toArray();
            assertEquals(i + 1, snapshot.length);
            for (int j = 0; j <= i; j++) assertSame(tokens[j], snapshot[j]);
        }
    }

    @Test
    void wrappedFullSnapshotPreservesEqualElementsAndCanonicalIdentity() {
        var keyCalls = new AtomicInteger();
        var queue = new DeduplicatingBlockingQueue<Keyed>(3, element -> {
            keyCalls.incrementAndGet();
            return element.key();
        });
        var retired = new Keyed(-1, "retired");
        for (int i = 0; i < 2; i++) {
            queue.add(retired);
            assertSame(retired, queue.poll());
        }
        var first = new Keyed(1, "equal");
        var second = new Keyed(2, "equal");
        var third = new Keyed(3, "equal");
        assertEquals(first, second);
        queue.addAll(List.of(first, second, third));
        assertEquals(0, queue.remainingCapacity());

        int callsBeforeSnapshots = keyCalls.get();
        Object[] untyped = queue.toArray();
        assertEquals(Object[].class, untyped.getClass());
        assertFifoIdentity(untyped, first, second, third);
        assertNotSame(untyped, queue.toArray());

        var shortInput = new Keyed[]{retired};
        Keyed[] allocated = queue.toArray(shortInput);
        assertNotSame(shortInput, allocated);
        assertEquals(Keyed[].class, allocated.getClass());
        assertFifoIdentity(allocated, first, second, third);

        var exact = new Keyed[3];
        assertSame(exact, queue.toArray(exact));
        assertFifoIdentity(exact, first, second, third);

        var oversized = new Keyed[]{retired, retired, retired, retired, retired};
        assertSame(oversized, queue.toArray(oversized));
        assertFifoIdentity(Arrays.copyOf(oversized, 3), first, second, third);
        assertNull(oversized[3]);
        assertSame(retired, oversized[4]);
        assertEquals(callsBeforeSnapshots, keyCalls.get());

        untyped[0] = retired;
        exact[1] = retired;
        assertEquals(3, queue.size());
        assertSame(second, queue.offerOrGet(new Keyed(second.key(), "duplicate key")));
        assertSame(first, queue.poll());
        assertSame(second, queue.poll());
        assertSame(third, queue.poll());
        assertFifoIdentity(allocated, first, second, third);
        assertEquals(0, queue.toArray().length);
        var empty = new Keyed[0];
        assertSame(empty, queue.toArray(empty));
    }

    @Test
    void incompatibleElementInSecondSegmentThrowsAndBothLocksAreReleased() throws Exception {
        var queue = new DeduplicatingBlockingQueue<Object>(3);
        for (int i = 0; i < 2; i++) {
            queue.add("retired");
            assertEquals("retired", queue.poll());
        }
        Object incompatible = new Object();
        queue.addAll(List.of("first", incompatible, "last"));

        assertThrows(ArrayStoreException.class, () -> queue.toArray(new String[0]));
        assertThrows(ArrayStoreException.class, () -> queue.toArray(new String[3]));

        var checkProgress = new FutureTask<Void>(() -> {
            assertFifoIdentity(queue.toArray(), "first", incompatible, "last");
            assertEquals(0, queue.remainingCapacity());
            assertEquals("first", queue.poll());
            assertTrue(queue.offer("new"));
            assertFifoIdentity(queue.toArray(), incompatible, "last", "new");
            return null;
        });
        Thread.ofPlatform().daemon().start(checkProgress);
        checkProgress.get(5, TimeUnit.SECONDS);
    }

    @Test
    void generatorRunsOnceBeforeSnapshotAndCanSupplyReusableTypedArray() {
        var queue = new DeduplicatingBlockingQueue<Token>(3);
        Collection<Token> collection = queue;
        var first = new Token(1);
        var second = new Token(2);
        var sentinel = new Token(-1);
        queue.add(first);
        var supplied = new Token[]{sentinel, sentinel, sentinel, sentinel};
        var invocations = new AtomicInteger();
        var insertWhileGenerating = new FutureTask<Void>(() -> {
            queue.add(second);
            return null;
        });

        Token[] result = collection.toArray(length -> {
            assertEquals(0, length);
            invocations.incrementAndGet();
            Thread.ofPlatform().daemon().start(insertWhileGenerating);
            assertDoesNotThrow(() -> insertWhileGenerating.get(5, TimeUnit.SECONDS));
            return supplied;
        });

        assertEquals(1, invocations.get());
        assertSame(supplied, result);
        assertSame(first, result[0]);
        assertSame(second, result[1]);
        assertNull(result[2]);
        assertSame(sentinel, result[3]);
        assertThrows(NullPointerException.class, () -> collection.toArray((IntFunction<Token[]>) null));
        assertThrows(NullPointerException.class, () -> collection.toArray(length -> null));
        assertFifoIdentity(collection.toArray(Token[]::new), first, second);
    }

    @Test
    void concurrentRotationSnapshotsContainOneContiguousFifoWindow() throws Exception {
        int capacity = 7;
        int trials = 5_000;
        var queue = new DeduplicatingBlockingQueue<Token>(capacity);
        var tokens = new Token[capacity + trials];
        Arrays.setAll(tokens, Token::new);
        for (int index = 0; index < capacity; index++) {
            queue.add(tokens[index]);
        }
        var started = new CountDownLatch(1);
        var reading = new CountDownLatch(1);
        var stopped = new AtomicBoolean();
        var writerTask = new FutureTask<Void>(() -> {
            for (int index = capacity; index < tokens.length && !stopped.get(); index++) {
                assertSame(tokens[index - capacity], queue.poll());
                queue.add(tokens[index]);
                if (index == capacity) {
                    started.countDown();
                    assertTrue(reading.await(5, TimeUnit.SECONDS));
                }
            }
            return null;
        });
        Thread.ofPlatform().daemon().start(writerTask);
        var oversized = new Token[capacity + 2];
        var sentinel = new Token(-1);
        try {
            assertTrue(started.await(5, TimeUnit.SECONDS));
            reading.countDown();
            for (int trial = 0; trial < trials; trial++) {
                Object[] untyped = queue.toArray();
                assertWindow(untyped, untyped.length, capacity, tokens);
                Token[] allocated = queue.toArray(new Token[0]);
                assertWindow(allocated, allocated.length, capacity, tokens);
                Token[] generated = queue.toArray(Token[]::new);
                assertWindow(generated, generated.length, capacity, tokens);

                Arrays.fill(oversized, sentinel);
                assertSame(oversized, queue.toArray(oversized));
                int length = oversized[capacity - 1] == null ? capacity - 1 : capacity;
                assertWindow(oversized, length, capacity, tokens);
                assertNull(oversized[length]);
                for (int index = length + 1; index < oversized.length; index++) {
                    assertSame(sentinel, oversized[index]);
                }
            }
            writerTask.get(5, TimeUnit.SECONDS);
        } finally {
            stopped.set(true);
            reading.countDown();
        }
        Object[] finalWindow = Arrays.copyOfRange(tokens, trials, tokens.length);
        assertFifoIdentity(queue.toArray(), finalWindow);
    }

    private static void assertFifoIdentity(Object[] actual, Object... expected) {
        assertEquals(expected.length, actual.length);
        for (int index = 0; index < actual.length; index++) {
            assertSame(expected[index], actual[index]);
        }
    }

    private static void assertWindow(Object[] actual, int length, int capacity, Token[] tokens) {
        assertTrue(length == capacity - 1 || length == capacity);
        int head = assertInstanceOf(Token.class, actual[0]).sequence();
        assertTrue(head >= 0 && head + length <= tokens.length);
        for (int index = 0; index < length; index++) {
            assertSame(tokens[head + index], actual[index]);
        }
    }
}
