package io.github.xuminghai1.concurrent;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

final class DeduplicatingBlockingQueueShortSideRemoveTest {
    private static final int CAPACITY = 11;

    private record Item(int key) {
        @Override public int hashCode() { return 24; }
    }

    @ParameterizedTest(name = "delete FIFO offset {0} at every ring origin")
    @ValueSource(ints = {0, 1, 2, 3, 4, 5, 6})
    void movesOnlyTheShorterSideAfterPriorRetirements(int offset) throws ReflectiveOperationException {
        for (int rotation = 0; rotation < CAPACITY; rotation++) {
            var queue = new DeduplicatingBlockingQueue<Item>(CAPACITY);
            for (int i = 0; i < rotation; i++) {
                var rotate = new Item(-1);
                assertTrue(queue.offer(rotate));
                assertSame(rotate, queue.poll());
            }
            var retired = List.of(new Item(-2), new Item(-3), new Item(-4));
            var live = new ArrayList<Item>();
            for (Item item : retired) assertTrue(queue.offer(item));
            for (int key = 0; key < 7; key++) {
                Item item = new Item(key);
                assertTrue(queue.offer(item));
                live.add(item);
            }
            for (Item item : retired) assertSame(item, queue.poll());

            Object[] elements = (Object[]) read(queue, "elements");
            Object[] before = elements.clone();
            for (Item item : retired) assertTrue(identitySlot(before, item) >= 0, "pending retirement");
            List<Iterator<Item>> tickets = new ArrayList<>();
            for (int i = 0; i < live.size(); i++) {
                Iterator<Item> ticket = queue.iterator();
                for (int j = 0; j <= i; j++) assertSame(live.get(j), ticket.next());
                tickets.add(ticket);
            }

            var removed = live.get(offset);
            assertTrue(queue.remove(new Item(removed.key())));
            int moved = 0;
            for (Item item : live) {
                if (item == removed) continue;
                int oldSlot = identitySlot(before, item);
                int newSlot = identitySlot(elements, item);
                assertTrue(oldSlot >= 0 && newSlot >= 0, "survivor missing");
                if (oldSlot != newSlot) moved++;
            }
            assertEquals(Math.min(offset, live.size() - offset - 1), moved,
                    "survivors that changed physical ring slot at rotation " + rotation);
            assertEquals(live.size() - 1, Arrays.stream(elements).filter(Objects::nonNull).count());

            var expected = new ArrayList<>(live);
            expected.remove(offset);
            assertFifo(queue, expected);
            for (Item item : expected) assertSame(item, queue.offerOrGet(new Item(item.key())));

            assertTrue(queue.offer(removed));
            expected.add(removed);
            tickets.get(offset).remove();
            assertFifo(queue, expected);
            for (int i = 0; i < live.size(); i++) {
                if (i == offset) continue;
                tickets.get(i).remove();
                expected.remove(live.get(i));
                assertFifo(queue, expected);
            }
            for (Item item : live) {
                if (item != removed) {
                    assertTrue(queue.offer(item));
                    expected.add(item);
                }
            }
            for (Item item : retired) {
                assertTrue(queue.offer(item));
                expected.add(item);
            }
            var last = new Item(100);
            assertTrue(queue.offer(last));
            expected.add(last);
            assertEquals(CAPACITY, expected.size());
            assertFalse(queue.offer(new Item(101)));
            assertFifo(queue, expected);
            for (Item item : expected) assertSame(item, queue.poll());
            assertNull(queue.poll());
        }
    }

    @ParameterizedTest(name = "prefix movement across dequeue sequence {0}")
    @ValueSource(ints = {Integer.MAX_VALUE, -1})
    void movingPrefixCrossesSequenceBoundaryWithMatchingReclaimCursor(int lastSequence)
            throws ReflectiveOperationException {
        var queue = new DeduplicatingBlockingQueue<Item>(5);
        AtomicLong state = (AtomicLong) read(queue, "state");
        Object producer = read(queue, "producer");
        Field reclaimed = field(producer, "reclaimedSequence");
        state.set(Integer.toUnsignedLong(lastSequence) << 32);
        reclaimed.setInt(producer, lastSequence);

        var items = List.of(new Item(0), new Item(1), new Item(2), new Item(3), new Item(4));
        for (Item item : items) assertTrue(queue.offer(item));
        assertTrue(queue.remove(new Item(1)));
        assertEquals(lastSequence + 1, (int) (state.get() >>> 32));
        assertEquals(lastSequence + 1, reclaimed.getInt(producer));
        assertEquals(read(read(queue, "consumer"), "index"), read(producer, "reclaimIndex"));
        assertSame(items.get(0), queue.poll());
        var replacement = new Item(0);
        assertSame(replacement, queue.offerOrGet(replacement));
        assertTrue(queue.offer(items.get(1)));
        assertFifo(queue, List.of(items.get(2), items.get(3), items.get(4), replacement, items.get(1)));
    }

    private static int identitySlot(Object[] ring, Item item) {
        for (int i = 0; i < ring.length; i++) {
            if (ring[i] == item) return i;
        }
        return -1;
    }

    private static void assertFifo(DeduplicatingBlockingQueue<Item> queue, List<Item> expected) {
        Object[] actual = queue.toArray();
        assertEquals(expected.size(), queue.size());
        assertEquals(expected.size(), actual.length);
        for (int i = 0; i < actual.length; i++) assertSame(expected.get(i), actual[i], "FIFO " + i);
    }

    private static Object read(Object owner, String name) throws ReflectiveOperationException {
        return field(owner, name).get(owner);
    }

    private static Field field(Object owner, String name) throws ReflectiveOperationException {
        Field member = owner.getClass().getDeclaredField(name);
        member.setAccessible(true);
        return member;
    }
}
