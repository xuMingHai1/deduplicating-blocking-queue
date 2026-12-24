package io.github.xuminghai1.concurrent;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Random;
import java.util.Spliterator;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;

/** Shared contracts plus reproducible, step-by-step comparisons of all three queues. */
final class DeduplicatingBlockingQueueReferenceTest {
    // Key equality deliberately differs from Collection element equality.
    private record Key(int id) {
        @Override public int hashCode() { return 0; }
    }

    private record Item(int key, int group, int submission) {
        @Override public boolean equals(Object other) {
            return other instanceof Item item && group == item.group;
        }
        @Override public int hashCode() { return group & 1; }
    }

    @ParameterizedTest
    @EnumSource(QueueImplementation.class)
    void collidingKeysKeepInsertionOrderAcrossLookupsAndMiddleRemoval(QueueImplementation implementation) {
        var subject = implementation.<Item>create(32, item -> new Key(item.key));
        var originals = new ArrayList<Item>();
        for (int i = 0; i < 24; i++) {
            Item item = new Item(i, i, i);
            originals.add(item);
            assertSame(item, subject.offerOrGet(item));
        }
        // Enough colliding entries to exercise LinkedHashMap's tree bins too.
        for (int i = 23; i >= 0; i--) {
            assertSame(originals.get(i), subject.offerOrGet(new Item(i, -1, -1)));
        }
        assertIdentities(originals, new ArrayList<>(subject.queue()), "lookup must not reorder");
        for (int i = 0; i < 24; i += 2) assertTrue(subject.queue().remove(originals.get(i)));
        for (int i = 1; i < 24; i += 2) assertSame(originals.get(i), subject.queue().poll());
        assertTrue(subject.queue().isEmpty());
        assertEquals(32, subject.queue().remainingCapacity());
    }

    @ParameterizedTest
    @EnumSource(QueueImplementation.class)
    void fifoCanonicalIdentityAndCollectionEquality(QueueImplementation implementation)
            throws Exception {
        var subject = implementation.<Item>create(2, item -> new Key(item.key));
        var queue = subject.queue();
        Item first = new Item(1, 7, 0), second = new Item(2, 7, 1);
        Item duplicateKey = new Item(1, 99, 2), newKey = new Item(3, 9, 3);
        assertSame(first, subject.offerOrGet(first));
        assertTrue(queue.offer(second));
        assertEquals(0, queue.remainingCapacity());
        assertSame(first, subject.offerOrGet(duplicateKey));
        assertFalse(queue.offer(duplicateKey));
        assertFalse(queue.offer(duplicateKey, 0, TimeUnit.NANOSECONDS));
        queue.put(duplicateKey);
        assertNull(subject.offerOrGet(newKey));
        assertFalse(queue.offer(newKey));
        assertFalse(queue.offer(newKey, 1, TimeUnit.MILLISECONDS));
        assertThrows(IllegalStateException.class, () -> queue.add(duplicateKey));
        assertFalse(queue.contains(duplicateKey));
        assertFalse(queue.remove(duplicateKey));
        assertTrue(queue.contains(new Item(99, 7, 4)));
        assertTrue(queue.remove(new Item(99, 7, 4)));
        assertSame(second, queue.peek());
        assertSame(duplicateKey, subject.offerOrGet(duplicateKey));
        assertSame(second, queue.take());
        assertSame(duplicateKey, queue.poll(0, TimeUnit.NANOSECONDS));
        assertNull(queue.poll(1, TimeUnit.MILLISECONDS));
        assertEquals(2, queue.remainingCapacity());
    }

    @ParameterizedTest
    @EnumSource(QueueImplementation.class)
    void lazyFactoryFailuresAndClosePreserveAcceptedObjects(QueueImplementation implementation) {
        var subject = implementation.<Item>create(1, Item::key);
        var queue = subject.queue();
        Item first = new Item(1, 0, 0);
        var failure = new IllegalStateException("factory failed");
        assertSame(failure, assertThrows(IllegalStateException.class,
                () -> subject.offerOrGet(1, key -> { throw failure; })));
        assertThrows(NullPointerException.class, () -> subject.offerOrGet(1, key -> null));
        assertThrows(IllegalArgumentException.class,
                () -> subject.offerOrGet(1, key -> new Item(2, 0, 0)));
        assertTrue(queue.isEmpty());
        assertSame(first, subject.offerOrGet(1, key -> first));
        Function<Integer, Item> forbidden = key -> { throw new AssertionError("eager factory"); };
        assertSame(first, subject.offerOrGet(1, forbidden));
        assertNull(subject.offerOrGet(2, forbidden));
        subject.closeForInsertions();
        subject.closeForInsertions();
        assertTrue(subject.isClosedForInsertions());
        assertThrows(RejectedExecutionException.class, () -> queue.offer(first));
        assertThrows(RejectedExecutionException.class, () -> queue.put(first));
        assertThrows(RejectedExecutionException.class,
                () -> queue.offer(first, 0, TimeUnit.NANOSECONDS));
        assertThrows(RejectedExecutionException.class, () -> subject.offerOrGet(first));
        assertThrows(RejectedExecutionException.class, () -> subject.offerOrGet(1, forbidden));
        assertSame(first, queue.poll());
        subject.trimRetired();
        queue.clear();
        assertNull(queue.poll());
        assertTrue(subject.isClosedForInsertions());
    }

    @ParameterizedTest
    @EnumSource(QueueImplementation.class)
    void cancelledFutureRemainsCanonicalUntilDequeued(QueueImplementation implementation) {
        var subject = implementation.<FutureTask<String>>create(1, task -> "same work");
        var first = new FutureTask<>(() -> "first");
        var duplicate = new FutureTask<>(() -> "duplicate");
        assertSame(first, subject.offerOrGet(first));
        assertTrue(first.cancel(false));
        assertSame(first, subject.offerOrGet(duplicate));
        assertSame(first, subject.queue().poll());
        assertSame(duplicate, subject.offerOrGet(duplicate));
        assertSame(duplicate, subject.queue().poll());
    }

    @ParameterizedTest
    @EnumSource(QueueImplementation.class)
    void snapshotsDoNotRemoveLaterAdmissionsAndKeepEqualElements(QueueImplementation implementation) {
        var subject = implementation.<Item>create(3, Item::key);
        var queue = subject.queue();
        Item first = new Item(1, 7, 0), second = new Item(2, 7, 1);
        queue.addAll(List.of(first, second));
        Iterator<Item> old = queue.iterator();
        assertThrows(IllegalStateException.class, old::remove);
        Spliterator<Item> split = queue.spliterator();
        var stream = queue.stream();
        assertTrue(split.hasCharacteristics(Spliterator.ORDERED | Spliterator.NONNULL
                | Spliterator.SIZED | Spliterator.SUBSIZED));
        assertFalse(split.hasCharacteristics(Spliterator.DISTINCT));
        assertEquals(2, split.getExactSizeIfKnown());
        assertSame(first, old.next());
        assertSame(first, queue.poll());
        queue.add(first);
        old.remove();
        assertThrows(IllegalStateException.class, old::remove);
        assertSame(second, old.next());
        queue.clear();
        queue.add(second);
        old.remove();
        assertThrows(NoSuchElementException.class, old::next);
        assertSame(second, queue.peek());
        var captured = new ArrayList<Item>();
        split.forEachRemaining(captured::add);
        assertIdentities(List.of(first, second), captured, "spliterator capture");
        assertIdentities(List.of(first, second), stream.toList(), "stream capture");
        Iterator<Item> current = queue.iterator();
        assertSame(second, current.next());
        current.remove();
        assertTrue(queue.isEmpty());
        queue.addAll(List.of(first, second));
        assertTrue(queue.removeAll(List.of(new Item(99, 7, 4))));
        assertTrue(queue.isEmpty());
        queue.addAll(List.of(first, second));
        var failure = new IllegalStateException("predicate failed");
        assertSame(failure, assertThrows(IllegalStateException.class, () -> queue.removeIf(item -> {
            if (item == second) throw failure;
            return true;
        })));
        assertSame(second, queue.poll());
        assertTrue(queue.isEmpty());
    }

    @ParameterizedTest
    @EnumSource(QueueImplementation.class)
    void invalidArgumentsLeaveQueueUsable(QueueImplementation implementation) {
        assertThrows(IllegalArgumentException.class, () -> implementation.create(0));
        assertThrows(IllegalArgumentException.class, () -> implementation.create(-1));
        assertThrows(IllegalArgumentException.class, () -> implementation.create((1 << 29) + 1));
        assertThrows(NullPointerException.class, () -> implementation.create(1, null));
        var subject = implementation.<Integer>create(1);
        var queue = subject.queue();
        assertThrows(NullPointerException.class, () -> queue.offer(null));
        assertThrows(NullPointerException.class, () -> queue.put(null));
        assertThrows(NullPointerException.class, () -> subject.offerOrGet(null));
        assertThrows(NullPointerException.class, () -> subject.offerOrGet(null, key -> 1));
        assertThrows(NullPointerException.class, () -> subject.offerOrGet(1, null));
        assertThrows(NullPointerException.class, () -> queue.offer(1, 0, null));
        assertThrows(NullPointerException.class, () -> queue.poll(0, null));
        assertThrows(NullPointerException.class, () -> queue.drainTo(null, 0));
        assertThrows(IllegalArgumentException.class, () -> queue.drainTo(queue, 0));
        assertFalse(queue.contains(null));
        assertFalse(queue.remove(null));
        var nullKey = implementation.<Integer>create(1, element -> null);
        assertThrows(NullPointerException.class, () -> nullKey.queue().offer(1));
        assertTrue(queue.offer(1));
        assertEquals(0, queue.drainTo(new ArrayList<>(), -1));
        assertEquals(1, queue.poll());
        assertTrue(queue.isEmpty());
    }

    private static final class Runner {
        final QueueImplementation implementation;
        final QueueImplementation.Subject<Item> subject;
        Iterator<Item> iterator;
        Runner(QueueImplementation implementation, int capacity, Function<Item, ?> keyExtractor) {
            this.implementation = implementation;
            subject = implementation.create(capacity, keyExtractor);
            iterator = subject.queue().iterator();
        }
    }

    private record Drain(int count, List<Item> items) { }
    private record Outcome(Object result, Class<? extends RuntimeException> failure, int calls) { }
    private record Operation(int kind, Item item, int limit, int factoryMode) { }

    @ParameterizedTest
    @ValueSource(longs = {0x5eed2026L, 0x1badb002L, 0x12345678L})
    void seededOperationsMatchReferenceAfterEveryStep(long seed) throws Exception {
        for (int capacity : new int[]{1, 2, 3, 17}) {
            for (boolean customKey : new boolean[]{false, true}) {
                Function<Item, ?> extractor = customKey ? item -> new Key(item.key) : Function.identity();
                Runner actual = new Runner(QueueImplementation.ARRAY, capacity, extractor);
                Runner concurrent = new Runner(QueueImplementation.CONCURRENT_HASH_MAP, capacity, extractor);
                Runner reference = new Runner(QueueImplementation.LINKED_HASH_MAP, capacity, extractor);
                Random random = new Random(seed + capacity);
                List<Operation> trace = new ArrayList<>();
                for (int step = 0; step < 512; step++) {
                    Item item = new Item(random.nextInt(capacity + 2), random.nextInt(capacity + 2), step);
                    Operation operation = new Operation(step == 500 ? 24 : random.nextInt(24),
                            item, random.nextInt(capacity + 3) - 1, random.nextInt(4));
                    trace.add(operation);
                    String label = "seed=" + seed + ", capacity=" + capacity + ", customKey="
                            + customKey + ", step=" + step + ", operation=" + operation;
                    try {
                        Outcome expected = apply(reference, operation, extractor);
                        for (Runner candidate : List.of(actual, concurrent)) {
                            String comparison = label + ", implementation=" + candidate.implementation;
                            Outcome observed = apply(candidate, operation, extractor);
                            assertEquals(expected.failure, observed.failure, comparison);
                            assertEquals(expected.calls, observed.calls, comparison);
                            assertResult(expected.result, observed.result, comparison);
                            assertIdentities(new ArrayList<>(reference.subject.queue()),
                                    new ArrayList<>(candidate.subject.queue()), comparison);
                            assertEquals(reference.subject.queue().size(), candidate.subject.queue().size(), comparison);
                            assertEquals(reference.subject.queue().remainingCapacity(),
                                    candidate.subject.queue().remainingCapacity(), comparison);
                            assertEquals(capacity - candidate.subject.queue().size(),
                                    candidate.subject.queue().remainingCapacity(), comparison);
                            assertEquals(reference.subject.isClosedForInsertions(),
                                    candidate.subject.isClosedForInsertions(), comparison);
                        }
                    } catch (AssertionError failure) {
                        throw new AssertionError(label + ", trace=" + trace, failure);
                    }
                }
            }
        }
    }

    private static Outcome apply(Runner runner, Operation operation, Function<Item, ?> extractor)
            throws InterruptedException {
        var subject = runner.subject;
        var queue = subject.queue();
        Item item = operation.item;
        int[] calls = {0};
        try {
            Object result = switch (operation.kind) {
                case 0, 1, 2, 3 -> queue.offer(item);
                case 4 -> subject.offerOrGet(item);
                case 5 -> subject.offerOrGet(extractor.apply(item), key -> {
                    calls[0]++;
                    return switch (operation.factoryMode) {
                        case 0 -> item;
                        case 1 -> null;
                        case 2 -> throw new IllegalStateException("factory failed");
                        default -> new Item(-1, -1, -1);
                    };
                });
                case 6 -> queue.poll();
                case 7 -> queue.peek();
                case 8 -> queue.offer(item, 0, TimeUnit.NANOSECONDS);
                case 9 -> queue.poll(0, TimeUnit.NANOSECONDS);
                case 10 -> queue.remove(item);
                case 11 -> queue.contains(item);
                case 12 -> {
                    var target = new ArrayList<Item>();
                    yield new Drain(queue.drainTo(target, operation.limit), target);
                }
                case 13 -> { queue.clear(); yield null; }
                case 14 -> { runner.iterator = queue.iterator(); yield null; }
                case 15 -> runner.iterator.next();
                case 16 -> { runner.iterator.remove(); yield null; }
                case 17 -> queue.removeIf(element -> element.key == item.key);
                case 18 -> queue.retainAll(List.of(item));
                case 19 -> queue.removeAll(List.of(item));
                case 20 -> { subject.trimRetired(); yield null; }
                case 21 -> queue.addAll(List.of(item, item));
                case 22 -> {
                    // Blocking paths have directed tests; this replay must always finish.
                    boolean duplicate = queue.stream().anyMatch(
                            existing -> extractor.apply(item).equals(extractor.apply(existing)));
                    if (subject.isClosedForInsertions() || queue.remainingCapacity() > 0 || duplicate) {
                        queue.put(item);
                    }
                    yield null;
                }
                case 23 -> queue.offer(null);
                case 24 -> { subject.closeForInsertions(); yield null; }
                default -> throw new AssertionError(operation);
            };
            return new Outcome(result, null, calls[0]);
        } catch (RuntimeException failure) {
            return new Outcome(null, failure.getClass(), calls[0]);
        }
    }

    private static void assertResult(Object expected, Object actual, String label) {
        if (expected instanceof Item) {
            assertSame(expected, actual, label);
        } else if (expected instanceof Drain drain) {
            Drain observed = assertInstanceOf(Drain.class, actual, label);
            assertEquals(drain.count, observed.count, label);
            assertIdentities(drain.items, observed.items, label);
        } else {
            assertEquals(expected, actual, label);
        }
    }

    private static void assertIdentities(List<?> expected, List<?> actual, String label) {
        assertEquals(expected.size(), actual.size(), label);
        for (int i = 0; i < expected.size(); i++) {
            assertSame(expected.get(i), actual.get(i), label + ", position=" + i);
        }
    }

    @Test
    void comparatorRejectsEqualButNoncanonicalObjectsAndWrongFifo() {
        Item first = new Item(1, 7, 0), equal = new Item(2, 7, 1);
        assertThrows(AssertionError.class, () -> assertResult(first, equal, "identity"));
        assertThrows(AssertionError.class,
                () -> assertIdentities(List.of(first, equal), List.of(equal, first), "FIFO"));
        assertThrows(AssertionError.class, () -> assertResult(
                new Drain(1, List.of(first)), new Drain(1, List.of(equal)), "drain identity"));
    }
}
