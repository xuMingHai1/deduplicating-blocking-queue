package io.github.xuminghai1.concurrent;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.lang.reflect.Modifier;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;

import static org.junit.jupiter.api.Assertions.*;

final class IteratorRetentionTest {
    @ParameterizedTest
    @EnumSource(QueueImplementation.class)
    void advancingAndRemovingReleaseConsumedPayloads(QueueImplementation implementation)
            throws IllegalAccessException {
        var queue = implementation.create(2).queue();
        Object first = new Object();
        Object second = new Object();
        queue.add(first);
        queue.add(second);
        var iterator = queue.iterator();
        queue.clear();

        assertSame(first, iterator.next());
        assertConsumedSlotCleared(iterator);
        assertSame(second, iterator.next());
        assertSnapshotReleased(iterator, first);
        assertThrows(NoSuchElementException.class, iterator::next);
        iterator.remove(); // Even a stale ticket consumes the removal grant.
        assertSpent(iterator);
        assertThrows(IllegalStateException.class, iterator::remove);

        queue.add(first);
        var live = queue.iterator();
        assertSame(first, live.next());
        live.remove();
        assertTrue(queue.isEmpty());
        assertSpent(live);
    }

    @Test
    void exhaustedIteratorDropsSnapshotStorageBeforeFinalRemoval() throws IllegalAccessException {
        var queue = new DeduplicatingBlockingQueue<Integer>(2);
        queue.add(1);
        queue.add(2);
        var iterator = queue.iterator();
        assertEquals(1, iterator.next());
        iterator.remove();
        assertEquals(2, iterator.next());
        assertFalse(iterator.hasNext());
        assertSnapshotReleased(iterator, 1);
        assertThrows(NoSuchElementException.class, iterator::next);
        iterator.remove();
        assertTrue(queue.isEmpty());
    }

    @ParameterizedTest
    @EnumSource(QueueImplementation.class)
    void finalRemovalReleasesQueueEvenForStaleTicket(QueueImplementation implementation) throws IllegalAccessException {
        for (boolean stale : new boolean[] {false, true}) {
            var queue = implementation.create(1).queue();
            Object item = new Object();
            queue.add(item);
            var iterator = queue.iterator();
            assertSame(item, iterator.next());
            if (stale) queue.add(queue.remove());
            iterator.remove();
            assertSpent(iterator);
            assertFalse(iterator.hasNext());
            assertThrows(IllegalStateException.class, iterator::remove);
            assertSame(stale ? item : null, queue.peek());
        }
    }

    @ParameterizedTest
    @EnumSource(QueueImplementation.class)
    void emptyIteratorNeverRetainsQueue(QueueImplementation implementation) throws IllegalAccessException {
        var iterator = implementation.create(1).queue().iterator();
        assertFalse(iterator.hasNext());
        assertThrows(NoSuchElementException.class, iterator::next);
        assertThrows(IllegalStateException.class, iterator::remove);
        assertSpent(iterator);
    }

    private static void assertConsumedSlotCleared(Iterator<?> iterator) throws IllegalAccessException {
        boolean inspected = false;
        for (Object value : references(iterator).values()) {
            if (value instanceof Object[] snapshot) {
                assertNull(snapshot[0]);
                inspected = true;
            } else if (value instanceof List<?> snapshot) {
                assertNull(snapshot.getFirst());
                inspected = true;
            }
        }
        assertTrue(inspected, "No snapshot storage inspected");
    }

    private static void assertSnapshotReleased(Iterator<?> iterator, Object previous) throws IllegalAccessException {
        references(iterator).forEach((name, value) -> {
            assertNotSame(previous, value, name);
            if (value != null && (value.getClass().isArray() || value instanceof List<?>)) {
                fail("Exhausted iterator retained snapshot in " + name);
            }
        });
    }

    private static void assertSpent(Iterator<?> iterator) throws IllegalAccessException {
        references(iterator).forEach((name, value) -> assertNull(value, name));
    }

    // Inspect references without relying on GC timing or compiler-generated names.
    private static Map<String, Object> references(Iterator<?> iterator) throws IllegalAccessException {
        var result = new HashMap<String, Object>();
        for (var field : iterator.getClass().getDeclaredFields()) {
            if (Modifier.isStatic(field.getModifiers()) || field.getType().isPrimitive()) continue;
            field.setAccessible(true);
            result.put(field.getName(), field.get(iterator));
        }
        return result;
    }
}
