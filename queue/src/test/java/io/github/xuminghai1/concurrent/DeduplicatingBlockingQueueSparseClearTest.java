package io.github.xuminghai1.concurrent;

import java.util.Arrays;
import java.util.Objects;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class DeduplicatingBlockingQueueSparseClearTest {
    private record Key(int value) {
        public int hashCode() {
            return -1;
        }
    }

    private static Object field(Object queue, String name) throws Exception {
        var field = queue.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(queue);
    }

    @Test
    void releasesWrappedAndRetiredCollisionsWithoutReusingTickets() throws Exception {
        for (int removed : new int[]{0, 3, 8}) {
            var queue = new DeduplicatingBlockingQueue<Key>(128);
            for (int i = 0; i < 124; i++) {
                queue.add(new Key(i));
                queue.remove();
            }
            for (int i = 0; i < 8; i++) {
                queue.add(new Key(i));
            }
            var iterator = queue.iterator();
            var first = iterator.next();
            for (int i = 0; i < removed; i++) {
                queue.remove();
            }
            queue.clear();
            for (String name : new String[]{"keys", "elements"}) {
                assertTrue(Arrays.stream((Object[]) field(queue, name)).allMatch(Objects::isNull));
            }
            assertTrue(Arrays.stream((long[]) field(queue, "index")).allMatch(x -> x == 0));
            queue.add(first);
            iterator.remove();
            assertSame(first, queue.remove());
            queue.clear();
            queue.clear();
        }
    }

    @Test
    void fullRingClearWakesBlockedWriter() throws Exception {
        var queue = new DeduplicatingBlockingQueue<Integer>(64);
        for (int i = 0; i < 64; i++) {
            queue.add(i);
        }
        var task = new FutureTask<Void>(() -> {
            queue.put(99);
            return null;
        });
        var writer = Thread.ofPlatform().daemon().start(task);
        try {
            long start = System.nanoTime();
            while (writer.getState() != Thread.State.WAITING) {
                assertTrue(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(5));
                Thread.sleep(1);
            }
            queue.clear();
            task.get(5, TimeUnit.SECONDS);
            assertEquals(99, queue.remove());
            assertTrue(queue.isEmpty());
        } finally {
            writer.interrupt();
        }
    }
}
