package io.github.xuminghai1.concurrent;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TrimClusterTest {
    record Key(int id, int hash) {
        @Override public int hashCode() { return hash; }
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
