package io.github.xuminghai1.concurrent;

import org.junit.jupiter.api.Test;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;

final class DeduplicatingBlockingQueueArrayTest {
    @Test
    void arraySizesIdentityAndTypeFailuresPreserveQueue() {
        var queue = new DeduplicatingBlockingQueue<Object>(3);
        Object first = new Object();
        Object second = new Object();
        Object sentinel = new Object();
        queue.add(first);
        queue.add(second);
        for (int size : new int[]{0, 1, 2, 4}) {
            Object[] supplied = new Object[size];
            Arrays.fill(supplied, sentinel);
            Object[] result = queue.toArray(supplied);
            assertSame(first, result[0]);
            assertSame(second, result[1]);
            if (size >= 2) assertSame(supplied, result);
            else assertNotSame(supplied, result);
            if (size > 2) {
                assertNull(result[2]);
                assertSame(sentinel, result[3]);
            } else assertEquals(2, result.length);
        }
        Object[] detached = queue.toArray();
        detached[0] = sentinel;
        assertThrows(ArrayStoreException.class, () -> queue.toArray(new String[0]));
        assertThrows(NullPointerException.class, () -> queue.toArray((Object[]) null));
        assertSame(first, queue.poll());
        assertSame(second, queue.poll());
        Object[] empty = {sentinel, sentinel};
        assertSame(empty, queue.toArray(empty));
        assertNull(empty[0]);
        assertSame(sentinel, empty[1]);
    }

    @Test
    void concurrentArrayConversionsContainOneCanonicalFifoPrefix() throws Exception {
        var queue = new DeduplicatingBlockingQueue<Object>(8);
        Object[] originals = new Object[8];
        Arrays.setAll(originals, i -> new Object());
        var start = new CountDownLatch(1);
        var writer = new FutureTask<Void>(() -> {
            start.await();
            for (int round = 0; round < 10_000; round++) {
                queue.clear();
                for (Object original : originals) queue.add(original);
            }
            return null;
        });
        Thread thread = new Thread(writer, "array-prefix-writer");
        thread.setDaemon(true);
        thread.start();
        start.countDown();
        try {
            for (int round = 0; round < 10_000; round++) {
                checkPrefix(queue.toArray(), originals);
                checkPrefix(queue.toArray(new Object[0]), originals);
                checkPrefix(queue.toArray(Object[]::new), originals);
                Object[] oversized = new Object[10];
                Object sentinel = new Object();
                Arrays.fill(oversized, sentinel);
                assertSame(oversized, queue.toArray(oversized));
                int length = 0;
                while (oversized[length] != null) length++;
                checkPrefix(Arrays.copyOf(oversized, length), originals);
                for (int i = length + 1; i < oversized.length; i++)
                    assertSame(sentinel, oversized[i]);
            }
        } finally {
            writer.get(15, TimeUnit.SECONDS);
            thread.join(1_000);
        }
        assertEquals(8, queue.size());
    }

    private static void checkPrefix(Object[] actual, Object[] originals) {
        assertTrue(actual.length <= originals.length);
        for (int i = 0; i < actual.length; i++) assertSame(originals[i], actual[i]);
    }
}
