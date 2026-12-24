package io.github.xuminghai1.concurrent;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SingletonContainsTest {
    @Test void comparesWrappedSingletonAfterUnlockingSource() {
        var source = new DeduplicatingBlockingQueue<Object>(2);
        var target = new DeduplicatingBlockingQueue<Object>(2);
        Object probe = new Object() {
            @Override public boolean equals(Object other) {
                source.clear();
                return other == this;
            }
            @Override public int hashCode() { return 7; }
        };
        source.add("old");
        source.remove();
        source.add(probe);
        target.add(probe);
        assertTrue(target.containsAll(source));
        assertTrue(source.isEmpty());
        Object[] array = { "element" };
        source.add(array);
        target.add(array);
        assertTrue(source.containsAll(source));
        assertTrue(target.containsAll(source));
    }
}
