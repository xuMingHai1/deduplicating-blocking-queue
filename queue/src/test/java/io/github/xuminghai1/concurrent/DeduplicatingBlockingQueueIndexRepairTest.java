package io.github.xuminghai1.concurrent;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class DeduplicatingBlockingQueueIndexRepairTest {
    private record Item(int id, int hash) {
        @Override public int hashCode() { return hash; }
    }

    @Test
    void wrappedRemovalRepairsBucketsAndMovesInsertionTickets() {
        for (int hashMask : new int[]{0, 3, -1}) {
            for (int position = 1; position < 7; position++) {
                var queue = new DeduplicatingBlockingQueue<Item>(7);
                var live = new ArrayList<Item>();
                for (int i = 0; i < 7; i++) live.add(new Item(i, i & hashMask));
                queue.addAll(live);
                for (int i = 0; i < 4; i++) {
                    Item first = live.removeFirst();
                    assertSame(first, queue.poll());
                    assertTrue(queue.offer(first));
                    live.add(first);
                }
                var snapshot = queue.iterator();
                for (int i = 0; i <= position; i++) assertSame(live.get(i), snapshot.next());
                Item removed = live.remove(position);
                assertTrue(queue.remove(new Item(removed.id, removed.hash)));
                assertSame(removed, queue.offerOrGet(removed));
                live.add(removed);
                snapshot.remove(); // The same object now has a different insertion ticket.
                assertEquals(7, queue.size());
                for (Item item : live) {
                    assertSame(item, queue.offerOrGet(new Item(item.id, item.hash)));
                }
                if (snapshot.hasNext()) {
                    assertSame(live.remove(position), snapshot.next());
                    snapshot.remove(); // A moved survivor still has its original ticket.
                }
                for (Item expected : live) assertSame(expected, queue.poll());
                assertNull(queue.poll());
            }
        }
    }

    @Test
    void oneSurvivorRemainsCanonicalAfterCollidingPrefixIsReclaimed() {
        for (int size : new int[]{3, 32, 33, 65}) {
            for (boolean full : new boolean[]{true, false}) {
                var queue = new DeduplicatingBlockingQueue<Item>(full ? size : size + 1);
                for (int round = 0; round < 4; round++) {
                    List<Item> items = new ArrayList<>();
                    for (int i = 0; i < size; i++) items.add(new Item(i, 1));
                    queue.addAll(items);
                    var drained = new ArrayList<Item>();
                    assertEquals(size - 1, queue.drainTo(drained, size - 1));
                    assertEquals(items.subList(0, size - 1), drained);
                    if (!full && round % 2 == 0) queue.trimRetired();
                    assertSame(items.getLast(), queue.offerOrGet(new Item(size - 1, 1)));
                    for (Item item : drained) assertTrue(queue.offer(item));
                    assertSame(items.getLast(), queue.poll());
                    // The old bucket of the survivor now belongs to the last
                    // reinserted item. FIFO alone cannot detect a lost index entry.
                    Item last = drained.getLast();
                    assertSame(last, queue.offerOrGet(new Item(last.id(), last.hash())));
                    for (Item item : drained) assertSame(item, queue.poll());
                    assertNull(queue.poll());
                }
            }
        }
    }
}
