package io.github.xuminghai1.concurrent;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

final class DeduplicatingBlockingQueueDrainRolloverTest {
    private record Item(int key, int generation) {
        @Override public boolean equals(Object other) {
            return other instanceof Item item && key == item.key;
        }
        @Override public int hashCode() { return 1; }
    }

    @Test
    void batchRolloverPreservesRetirementAndCanonicalReentry() throws Exception {
        for (int sequence : new int[] {Integer.MAX_VALUE - 1, -2}) {
            for (boolean full : new boolean[] {false, true}) {
                for (boolean trim : new boolean[] {false, true}) {
                    var queue = new DeduplicatingBlockingQueue<Item>(7);
                    seedEmptySequence(queue, sequence);
                    List<Item> expected = new ArrayList<>();
                    int count = full ? 7 : 5;
                    for (int key = 0; key < count; key++) {
                        Item item = new Item(key, 0);
                        assertSame(item, queue.offerOrGet(item));
                        expected.add(item);
                    }
                    // Three removals cross both signed and unsigned boundaries.
                    // Partial occupancy leaves retirement to trim or ring reuse;
                    // full occupancy exercises afterDequeue's eager reclamation.
                    List<Item> drained = new ArrayList<>();
                    assertEquals(3, queue.drainTo(drained, 3));
                    for (int i = 0; i < 3; i++) assertSame(expected.get(i), drained.get(i));
                    expected.subList(0, 3).clear();
                    assertEquals(count - 3, queue.size());
                    assertEquals(10 - count, queue.remainingCapacity());
                    if (trim) queue.trimRetired();
                    for (Item retained : expected) {
                        assertSame(retained, queue.offerOrGet(new Item(retained.key, 1)));
                    }
                    for (int key = 0; key < 3; key++) {
                        Item replacement = new Item(key, 1);
                        assertSame(replacement, queue.offerOrGet(replacement));
                        assertSame(replacement, queue.offerOrGet(new Item(key, 2)));
                        expected.add(replacement);
                    }
                    drained.clear();
                    assertEquals(count, queue.drainTo(drained));
                    for (int i = 0; i < count; i++) assertSame(expected.get(i), drained.get(i));
                    queue.trimRetired();
                    assertEquals(0, queue.size());
                    assertEquals(7, queue.remainingCapacity());
                    // Fill and reuse every slot after the empty-queue cleanup.
                    for (int key = 0; key < 7; key++) {
                        assertTrue(queue.offer(new Item(key, 3)));
                    }
                    for (int key = 0; key < 7; key++) {
                        assertEquals(new Item(key, 3), queue.poll());
                    }
                    assertNull(queue.poll());
                }
            }
        }
    }

    @Test
    void fullLapAtWrappedOffsetPreservesReinsertedIdentity() throws Exception {
        for (int capacity : new int[] {31, 32, 33, 256}) {
            var queue = new DeduplicatingBlockingQueue<Item>(capacity);
            seedEmptySequence(queue, -16);
            queue.add(new Item(-1, 0));
            queue.remove(); // Start the full lap at a nonzero ring offset.
            var items = new ArrayList<Item>();
            for (int i = 0; i < capacity; i++) {
                var item = new Item(i, 0);
                items.add(item);
                queue.add(item);
            }
            var stale = queue.iterator();
            assertSame(items.getFirst(), stale.next());
            var drained = new ArrayList<Item>();
            assertEquals(capacity, queue.drainTo(drained));
            for (int i = 0; i < capacity; i++) {
                assertSame(items.get(i), drained.get(i));
                assertTrue(queue.offer(items.get(i)));
            }
            stale.remove();
            for (var item : items) {
                assertSame(item, queue.offerOrGet(new Item(item.key(), 1)));
                assertSame(item, queue.poll());
            }
            assertTrue(queue.isEmpty());
        }
    }

    private static void seedEmptySequence(DeduplicatingBlockingQueue<?> queue,
                                          int sequence) throws Exception {
        // Only seed an empty, unpublished queue; both sequence coordinates must
        // agree. No ring cursor or live membership is fabricated by this setup.
        Field state = DeduplicatingBlockingQueue.class.getDeclaredField("state");
        Field producer = DeduplicatingBlockingQueue.class.getDeclaredField("producer");
        state.setAccessible(true);
        producer.setAccessible(true);
        Object cursor = producer.get(queue);
        Field reclaimed = cursor.getClass().getDeclaredField("reclaimedSequence");
        reclaimed.setAccessible(true);
        ((AtomicLong) state.get(queue)).set(Integer.toUnsignedLong(sequence) << 32);
        reclaimed.setInt(cursor, sequence);
    }
}
