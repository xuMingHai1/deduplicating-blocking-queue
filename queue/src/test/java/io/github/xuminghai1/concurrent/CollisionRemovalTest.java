package io.github.xuminghai1.concurrent;

import java.util.ArrayList;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import static org.junit.jupiter.api.Assertions.*;

class CollisionRemovalTest {
    private static final class Key {
        final int id;
        boolean guarded;

        Key(int id) { this.id = id; }

        @Override public int hashCode() {
            if (guarded) fail("removal called key.hashCode");
            return 0;
        }

        @Override public boolean equals(Object other) {
            if (guarded) fail("removal called key.equals");
            return other instanceof Key key && key.id == id;
        }
    }

    private static final class Item {
        final Key key;
        Item(Key key) { this.key = key; }
    }

    @ParameterizedTest
    @EnumSource(QueueImplementation.class)
    void removeCollidingItemsWithoutKeyCallbacks(QueueImplementation implementation) {
        var subject = implementation.create(2, (Item item) -> item.key);
        var queue = subject.queue();
        var first = new Item(new Key(1));
        var second = new Item(new Key(2));
        queue.add(first);
        queue.add(second);
        first.key.guarded = second.key.guarded = true;
        assertTrue(queue.remove(second));
        first.key.guarded = second.key.guarded = false;
        assertTrue(queue.offer(second));
        first.key.guarded = second.key.guarded = true;
        assertTrue(queue.removeIf(item -> item == second));
        first.key.guarded = second.key.guarded = false;
        assertSame(first, subject.offerOrGet(new Item(new Key(1))));
        assertTrue(queue.offer(second));
        assertSame(first, queue.poll());
        assertSame(second, queue.poll());
    }

    @ParameterizedTest
    @EnumSource(QueueImplementation.class)
    void drainAndPollCollidingKeysWithoutBusinessCallbacks(QueueImplementation implementation) {
        var queue = implementation.create(32, (Item item) -> item.key).queue();
        var items = new ArrayList<Item>();
        for (int i = 0; i < 32; i++) {
            var item = new Item(new Key(i));
            items.add(item);
            queue.add(item);
        }
        for (var item : items) item.key.guarded = true;
        var target = new ArrayList<Item>();
        assertEquals(16, queue.drainTo(target, 16));
        for (int i = 0; i < 16; i++) assertSame(items.get(i), target.get(i));
        for (int i = 16; i < 32; i++) assertSame(items.get(i), queue.poll());
        assertEquals(32, queue.remainingCapacity());
    }
}
