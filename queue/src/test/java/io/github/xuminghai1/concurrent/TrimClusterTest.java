package io.github.xuminghai1.concurrent;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class TrimClusterTest {
    record Key(int id, int hash) {
        @Override public int hashCode() { return hash; }
    }

    @Test void closedPartialDrainReleasesPrefixWithoutExplicitTrim() throws Exception {
        record Item(Key key) {}
        for (boolean fail : new boolean[]{false, true}) {
            var queue = new DeduplicatingBlockingQueue<Item>(4, Item::key);
            var first = new Item(new Key(1, 0));
            var second = new Item(new Key(2, 0));
            var tail = new Item(new Key(3, 0));
            queue.addAll(List.of(first, second, tail));
            queue.closeForInsertions();
            var target = new ArrayList<Item>() {
                @Override public boolean add(Item item) {
                    if (item == tail) throw new IllegalStateException();
                    return super.add(item);
                }
            };
            if (fail) {
                assertThrows(IllegalStateException.class, () -> queue.drainTo(target));
            } else {
                assertEquals(2, queue.drainTo(target, 2));
            }
            assertEquals(List.of(first, second), target);
            for (String name : List.of("elements", "keys")) {
                var field = DeduplicatingBlockingQueue.class.getDeclaredField(name);
                field.setAccessible(true);
                for (Object slot : (Object[]) field.get(queue)) {
                    if (slot != null) assertSame(name.equals("keys") ? tail.key() : tail, slot);
                }
            }
            assertSame(tail, queue.remove());
            assertTrue(queue.isEmpty());
        }
    }

    @Test void trimAfterClosedDrainFailureReleasesOnlyTransferredEntries() throws Exception {
        record Item(Key key) {}
        // Leave spare capacity so a full-to-nonfull transition cannot mask a missed trim.
        var queue = new DeduplicatingBlockingQueue<Item>(5, Item::key);
        var first = new Item(new Key(1, 0));
        var second = new Item(new Key(2, 0));
        var failed = new Item(new Key(3, 0));
        var tail = new Item(new Key(4, 0));
        queue.addAll(List.of(first, second, failed, tail));
        queue.closeForInsertions();
        var failure = new IllegalStateException("target rejected third item");
        var target = new ArrayList<Item>() {
            @Override public boolean add(Item item) {
                if (item == failed) throw failure;
                return super.add(item);
            }
        };

        assertSame(failure, assertThrows(IllegalStateException.class, () -> queue.drainTo(target)));
        assertEquals(List.of(first, second), target);
        assertEquals(3, queue.remainingCapacity());
        queue.trimRetired();

        // Check both retention paths before further dequeues can reclaim the prefix.
        for (String name : List.of("elements", "keys")) {
            var field = DeduplicatingBlockingQueue.class.getDeclaredField(name);
            field.setAccessible(true);
            for (Object slot : (Object[]) field.get(queue)) {
                assertNotSame(first, slot, name);
                assertNotSame(second, slot, name);
                assertNotSame(first.key(), slot, name);
                assertNotSame(second.key(), slot, name);
            }
        }
        assertTrue(queue.isClosedForInsertions());
        assertSame(failed, queue.poll());
        assertSame(tail, queue.poll());
        assertNull(queue.poll());
    }

    @Test void wrappedClusterPreservesTicketsAndCanonicalObjects() {
        var q = new DeduplicatingBlockingQueue<Key>(11);
        for (int i = 0; i < 7; i++) {
            q.add(new Key(i, 0));
            q.remove();
        }
        var keys = new Key[11];
        for (int i = 0; i < keys.length; i++) q.add(keys[i] = new Key(i, 1));
        var it = q.iterator();
        for (int i = 0; i < 5; i++) assertSame(it.next(), q.remove());
        assertSame(keys[5], it.next());
        q.trimRetired();
        for (int i = 5; i < keys.length; i++) assertSame(keys[i], q.offerOrGet(new Key(i, 1)));
        it.remove();
        for (int i = 0; i < 6; i++) assertTrue(q.offer(keys[i]));
        for (int i = 6; i < 17; i++) assertSame(keys[i % 11], q.remove());
    }

    @Test void mixedHomesAndPartialRetirementKeepEverySurvivorReachable() {
        for (int hash = 0; hash < 64; hash++) {
            var q = new DeduplicatingBlockingQueue<Key>(16);
            var keys = new Key[16];
            for (int i = 0; i < 16; i++) q.add(keys[i] = new Key(i, i < 10 ? hash : 0));
            for (int i = 0; i < 4; i++) q.remove();
            q.trimRetired();
            for (int i = 4; i < 16; i++) assertSame(keys[i], q.offerOrGet(new Key(i, keys[i].hash)));
        }
    }
    @Test void repairedBucketMustBeScannedAgain() throws Exception {
        var field = DeduplicatingBlockingQueue.class.getDeclaredField("index");
        field.setAccessible(true);
        for (int hash = 0; hash < 128; hash++) {
            var batch = new DeduplicatingBlockingQueue<Key>(8);
            var single = new DeduplicatingBlockingQueue<Key>(8);
            for (int i = 0; i < 6; i++) {
                var key = new Key(i, i == 2 ? hash : 0);
                batch.add(key);
                single.add(key);
            }
            for (int i = 0; i < 2; i++) {
                assertSame(single.remove(), batch.remove());
                single.trimRetired();
            }
            batch.trimRetired();
            assertArrayEquals((long[]) field.get(single), (long[]) field.get(batch));
        }
    }

    @Test void partialShiftAcrossTwoHomesMatchesIndividualDeletes() throws Exception {
        var field = DeduplicatingBlockingQueue.class.getDeclaredField("index");
        field.setAccessible(true);
        for (int pending = 3; pending < 15; pending++) {
            var batch = new DeduplicatingBlockingQueue<Key>(16);
            var single = new DeduplicatingBlockingQueue<Key>(16);
            for (int i = 0; i < 16; i++) {
                // Hash 22985 spreads to bucket one, just inside the retired run.
                var key = new Key(i, i < pending || i == 13 ? 0 : 22985);
                batch.add(key);
                single.add(key);
            }
            for (int i = 0; i < pending; i++) {
                assertSame(single.remove(), batch.remove());
                single.trimRetired();
            }
            batch.trimRetired();
            assertArrayEquals((long[]) field.get(single), (long[]) field.get(batch));
            while (!single.isEmpty()) {
                var key = single.remove();
                assertSame(key, batch.offerOrGet(new Key(key.id(), key.hash())));
                assertSame(key, batch.remove());
            }
        }
    }
}
