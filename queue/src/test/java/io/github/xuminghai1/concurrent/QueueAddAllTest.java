package io.github.xuminghai1.concurrent;

import java.util.AbstractList;
import java.util.List;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class QueueAddAllTest {
    @Test void sourceReadFailureKeepsOnlyTheAddAllPrefix() {
        var target = new DeduplicatingBlockingQueue<String>(3, String::length);
        String existing = "old";
        String first = new String("a");
        target.add(existing);
        var failure = new IllegalArgumentException("second element unavailable");
        var source = new AbstractList<String>() {
            @Override public int size() { return 2; }
            @Override public String get(int index) {
                if (index == 0) return first;
                throw failure;
            }
        };

        assertSame(failure, assertThrows(IllegalArgumentException.class, () -> target.offerAll(source)));
        assertEquals(2, target.remainingCapacity());
        assertSame(existing, target.peek());

        assertSame(failure, assertThrows(IllegalArgumentException.class, () -> target.addAll(source)));
        assertEquals(1, target.remainingCapacity());
        assertSame(first, target.offerOrGet("b"));
        assertSame(existing, target.remove());
        assertSame(first, target.remove());
        assertTrue(target.isEmpty());
    }

    @Test void closedTargetDistinguishesEmptyAddAllFromOfferAll() {
        var target = new DeduplicatingBlockingQueue<String>(2);
        target.add("first");
        target.closeForInsertions();
        var source = new DeduplicatingBlockingQueue<String>(1);
        assertFalse(target.addAll(source));
        assertFalse(target.addAll(List.of()));
        assertThrows(RejectedExecutionException.class, () -> target.offerAll(source));
        assertThrows(RejectedExecutionException.class, () -> target.offerAll(List.of()));

        source.add("first");
        assertThrows(RejectedExecutionException.class, () -> target.addAll(source));
        assertThrows(RejectedExecutionException.class, () -> target.addAll(List.of("second")));
        assertArrayEquals(new Object[]{"first"}, target.toArray());
    }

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
            // A same-thread clear could reenter both source locks.
            var clear = new FutureTask<Void>(source::clear, null);
            Thread.startVirtualThread(clear);
            assertDoesNotThrow(() -> { clear.get(5, TimeUnit.SECONDS); },
                    "source must be unlocked during target key extraction");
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
