package io.github.xuminghai1.concurrent;

import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class QueueAddAllTest {
    @Test void preservesPrefixOnDuplicateAndFull() {
        var source = new DeduplicatingBlockingQueue<String>(3);
        assertThrows(IllegalArgumentException.class, () -> source.addAll(source));
        var target = new DeduplicatingBlockingQueue<String>(3, String::length);
        assertFalse(target.addAll(source));
        String first = new String("a");
        source.addAll(List.of(first, "b", "cc"));
        assertThrows(IllegalStateException.class, () -> target.addAll(source));
        assertSame(first, target.remove());
        assertTrue(target.isEmpty());
        var small = new DeduplicatingBlockingQueue<String>(1);
        assertThrows(IllegalStateException.class, () -> small.addAll(source));
        assertSame(first, small.remove());
        assertEquals(3, source.size());
    }

    @Test void snapshotsWrappedSourceBeforeCallbacks() {
        var source = new DeduplicatingBlockingQueue<Integer>(2);
        source.add(0);
        source.remove();
        source.addAll(List.of(1, 2));
        var target = new DeduplicatingBlockingQueue<Number>(2, value -> {
            source.clear();
            return value;
        });
        assertTrue(target.addAll(source));
        assertArrayEquals(new Object[]{1, 2}, target.toArray());
        assertTrue(source.isEmpty());
        source.addAll(List.of(1, 2));
        var failing = new DeduplicatingBlockingQueue<Integer>(2, value -> {
            if (value == 2) throw new ArithmeticException();
            return value;
        });
        assertThrows(ArithmeticException.class, () -> failing.addAll(source));
        assertArrayEquals(new Object[]{1}, failing.toArray());
    }
}
