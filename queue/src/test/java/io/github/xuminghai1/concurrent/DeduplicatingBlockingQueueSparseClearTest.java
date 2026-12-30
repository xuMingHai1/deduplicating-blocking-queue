package io.github.xuminghai1.concurrent;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Objects;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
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

    private static void assertStorageCleared(DeduplicatingBlockingQueue<?> queue) throws Exception {
        for (String name : new String[]{"keys", "elements"}) {
            assertTrue(Arrays.stream((Object[]) field(queue, name)).allMatch(Objects::isNull),
                    name + " retained references at capacity " + queue.remainingCapacity());
        }
        assertTrue(Arrays.stream((long[]) field(queue, "index")).allMatch(x -> x == 0));
    }

    @Test
    void closeReleasesDrainedPrefixBeforeConsumersResume() throws Exception {
        record Item(Key key) {}
        var queue = new DeduplicatingBlockingQueue<Item>(8, Item::key);
        var items = new ArrayList<Item>();
        // Leave spare capacity so draining a prefix does not force reclamation.
        for (int i = 0; i < 6; i++) {
            var item = new Item(new Key(i));
            items.add(item);
            queue.add(item);
        }
        assertEquals(4, queue.drainTo(new ArrayList<>(), 4));
        queue.closeForInsertions();

        // A later dequeue could mask references left behind by close.
        var keys = (Object[]) field(queue, "keys");
        var elements = (Object[]) field(queue, "elements");
        for (int i = 0; i < 4; i++) {
            assertNull(keys[i], "retired key " + i);
            assertNull(elements[i], "retired element " + i);
        }
        assertSame(items.get(4), queue.remove());
        assertSame(items.get(5), queue.remove());
        assertStorageCleared(queue);
    }

    @Test
    void lastDrainUnderProducerContentionDefersCleanupOnlyWhileOpen() throws Exception {
        for (boolean closed : new boolean[]{false, true}) {
            var queue = new DeduplicatingBlockingQueue<Integer>(4, Key::new);
            queue.add(1);
            queue.add(2);
            if (closed) queue.closeForInsertions();

            // Spare capacity excludes the independent full-to-nonfull wakeup path.
            var lock = (ReentrantLock) field(queue, "putLock");
            var target = new ArrayList<Integer>();
            var drain = new FutureTask<>(() -> queue.drainTo(target));
            var consumer = Thread.ofPlatform().daemon().unstarted(drain);
            lock.lock();
            try {
                consumer.start();
                if (closed) {
                    long start = System.nanoTime();
                    while (!lock.hasQueuedThread(consumer)) {
                        assertFalse(drain.isDone(), "closed drain returned without cleanup");
                        assertTrue(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(5));
                        Thread.sleep(1);
                    }
                } else {
                    assertEquals(2, drain.get(5, TimeUnit.SECONDS));
                }
                assertTrue(queue.isEmpty());
            } finally {
                lock.unlock();
            }
            assertEquals(2, drain.get(5, TimeUnit.SECONDS));
            assertEquals(Arrays.asList(1, 2), target);
            if (!closed) queue.closeForInsertions();
            assertStorageCleared(queue);
        }
    }

    @Test
    void trimAfterFailedDrainReleasesOnlyTheSuccessfulPrefix() throws Exception {
        record Item(int id) {}
        var queue = new DeduplicatingBlockingQueue<Item>(8, item -> new Key(item.id()));
        for (int i = 0; i < 6; i++) {
            queue.add(new Item(i));
            queue.remove();
        }
        // Wrap the prefix, leaving spare capacity so drain does not force reclamation.
        for (int i = 0; i < 6; i++) {
            queue.add(new Item(i));
        }
        var failure = new IllegalStateException();
        var target = new ArrayList<Item>() {
            @Override public boolean add(Item value) {
                if (size() == 4) throw failure;
                return super.add(value);
            }
        };
        assertSame(failure, assertThrows(IllegalStateException.class, () -> queue.drainTo(target)));
        assertEquals(Arrays.asList(0, 1, 2, 3), target.stream().map(Item::id).toList());
        queue.trimRetired();

        // Check before an insertion can reclaim or overwrite stale slots.
        for (String name : new String[]{"keys", "elements"}) {
            Object[] slots = (Object[]) field(queue, name);
            assertEquals(2, Arrays.stream(slots).filter(Objects::nonNull).count(), name);
        }
        var survivors = queue.toArray();
        assertEquals(2, survivors.length);
        assertSame(survivors[0], queue.offerOrGet(new Item(4)));
        assertSame(survivors[1], queue.offerOrGet(new Item(5)));
        assertTrue(queue.offer(new Item(0)));
        assertEquals(Arrays.asList(4, 5, 0), queue.stream().map(Item::id).toList());
    }

    @Test
    void fullDrainReleasesElementsAndExtractedKeysBeforeReuse() throws Exception {
        for (int capacity : new int[]{31, 32, 33}) {
            var queue = new DeduplicatingBlockingQueue<Integer>(capacity, Key::new);
            queue.add(-1);
            queue.remove(); // Start the lap away from slot zero.
            for (int i = 0; i < capacity; i++) {
                queue.add(i);
            }
            // A full queue forces synchronous reclamation in afterDequeue.
            assertEquals(capacity, queue.drainTo(new ArrayList<>()));
            assertTrue(queue.isEmpty());
            assertStorageCleared(queue);
        }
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
            assertStorageCleared(queue);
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
