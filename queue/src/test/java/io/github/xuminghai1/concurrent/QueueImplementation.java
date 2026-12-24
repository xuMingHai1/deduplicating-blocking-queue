package io.github.xuminghai1.concurrent;

import java.util.concurrent.BlockingQueue;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

/** Test adapters keep the production API independent of the reference implementation. */
enum QueueImplementation {
    ARRAY, LINKED_HASH_MAP, CONCURRENT_HASH_MAP;

    <E> Subject<E> create(int capacity) { return create(capacity, Function.identity()); }

    <E> Subject<E> create(int capacity, Function<? super E, ?> keyExtractor) {
        if (this == ARRAY) {
            var queue = new DeduplicatingBlockingQueue<E>(capacity, keyExtractor);
            return new Subject<>(queue, queue::offerOrGet, queue::offerOrGet,
                    queue::closeForInsertions, queue::isClosedForInsertions, queue::trimRetired);
        }
        if (this == CONCURRENT_HASH_MAP) {
            var queue = new ConcurrentHashMapDeduplicatingBlockingQueue<E>(capacity, keyExtractor);
            return new Subject<>(queue, queue::offerOrGet, queue::offerOrGet,
                    queue::closeForInsertions, queue::isClosedForInsertions, queue::trimRetired);
        }
        var queue = new LinkedHashMapDeduplicatingBlockingQueue<E>(capacity, keyExtractor);
        return new Subject<>(queue, queue::offerOrGet, queue::offerOrGet,
                queue::closeForInsertions, queue::isClosedForInsertions, queue::trimRetired);
    }

    @FunctionalInterface
    interface FactoryOffer<E> {
        <K> E apply(K key, Function<? super K, ? extends E> factory);
    }

    record Subject<E>(BlockingQueue<E> queue, Function<E, E> canonical,
                      FactoryOffer<E> factory, Runnable close,
                      BooleanSupplier closed, Runnable trim) {
        E offerOrGet(E element) { return canonical.apply(element); }
        <K> E offerOrGet(K key, Function<? super K, ? extends E> creator) {
            return factory.apply(key, creator);
        }
        void closeForInsertions() { close.run(); }
        boolean isClosedForInsertions() { return closed.getAsBoolean(); }
        void trimRetired() { trim.run(); }
    }
}
