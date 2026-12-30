package io.github.xuminghai1.concurrent;

import java.util.List;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ContainsAllTest {
    @Test void checksElementsEvenWithEqualKeys() {
        var target = new DeduplicatingBlockingQueue<String>(2, String::length);
        var source = new DeduplicatingBlockingQueue<String>(2);
        target.add("a");
        assertTrue(target.containsAll(source));
        source.add("b");
        assertFalse(target.containsAll(source));
        assertTrue(target.containsAll(target));
        assertTrue(target.containsAll(List.of("a", "a")));
        assertThrows(NullPointerException.class, () -> target.containsAll(null));
    }

    @Test void retainsWrappedSourceAcrossCallback() {
        var source = new DeduplicatingBlockingQueue<Object>(2);
        var target = new DeduplicatingBlockingQueue<Object>(2);
        Object first = new Object() {
            @Override public boolean equals(Object other) {
                // A same-thread clear could reenter both source locks.
                var clear = new FutureTask<Void>(source::clear, null);
                Thread.startVirtualThread(clear);
                assertDoesNotThrow(() -> { clear.get(5, TimeUnit.SECONDS); });
                return this == other;
            }
            @Override public int hashCode() { return 1; }
        };
        source.add("removed");
        source.remove();
        source.add(first);
        source.add("missing");
        target.add(first);
        assertFalse(target.containsAll(source));
        assertTrue(source.isEmpty());
    }
}
