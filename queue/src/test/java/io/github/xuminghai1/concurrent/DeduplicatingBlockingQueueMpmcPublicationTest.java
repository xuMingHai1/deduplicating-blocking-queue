package io.github.xuminghai1.concurrent;

import org.junit.jupiter.api.Test;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;

/** Finite publication probe; neither a JMM proof nor a throughput benchmark. */
final class DeduplicatingBlockingQueueMpmcPublicationTest {
    private static final int COUNT = 20_000;

    private static final class Payload {
        final int key;
        int value;
        long checksum;
        Payload(int key) { this.key = key; }
        @Override public int hashCode() { return key; }
        @Override public boolean equals(Object other) {
            return other instanceof Payload p && key == p.key;
        }
    }

    private static Payload payload(int key) {
        Payload p = new Payload(key);
        // Writes after construction must be published by the queue.
        p.value = key ^ 0x5a5aa5a5;
        p.checksum = ((long) key << 32) ^ Integer.toUnsignedLong(p.value);
        return p;
    }

    private static void checkPayload(Payload p, int total) {
        assertTrue(p.key >= 0 && p.key < total, "unknown key");
        assertEquals(p.key ^ 0x5a5aa5a5, p.value, "unpublished value");
        assertEquals(((long) p.key << 32) ^ Integer.toUnsignedLong(p.value),
                p.checksum, "unpublished checksum");
    }

    private static void checkRecords(Payload[] sent, Payload[][] received) {
        boolean[] seen = new boolean[sent.length];
        int count = 0;
        for (Payload[] consumer : received) {
            for (Payload p : consumer) {
                assertNotNull(p, "missing record");
                checkPayload(p, sent.length);
                assertFalse(seen[p.key], "duplicate delivery");
                seen[p.key] = true;
                assertSame(sent[p.key], p, "canonical identity");
                count++;
            }
        }
        assertEquals(sent.length, count, "missing delivery");
    }

    @Test
    void checkerAcceptsPartitionedRecordsAndRejectsForbiddenOutcomes() {
        Payload a = payload(0), b = payload(1);
        Payload[] sent = {a, b};
        checkRecords(sent, new Payload[][]{{b}, {a}});
        assertThrows(AssertionError.class, () -> checkRecords(sent, new Payload[][]{{a}, {a}}));
        assertThrows(AssertionError.class, () -> checkRecords(sent, new Payload[][]{{a}}));
        assertThrows(AssertionError.class, () -> checkRecords(sent, new Payload[][]{{a}, {payload(1)}}));
        assertThrows(AssertionError.class, () -> checkPayload(new Payload(0), 2));
        assertThrows(AssertionError.class, () -> checkPayload(payload(2), 2));
        b.checksum++;
        assertThrows(AssertionError.class, () -> checkPayload(b, 2));
    }

    @Test
    void multipleConsumersObserveOrdinaryFieldsAcrossSlotReuse() throws InterruptedException {
        for (int capacity : new int[]{1, 2, 3}) transfer(capacity);
    }

    private static void transfer(int capacity) throws InterruptedException {
        var queue = new DeduplicatingBlockingQueue<Payload>(capacity);
        Payload[] sent = new Payload[2 * COUNT];
        Payload[][] received = new Payload[2][COUNT];
        Throwable[] failures = new Throwable[4];
        Thread[] actors = new Thread[4];
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        for (int actor = 0; actor < actors.length; actor++) {
            int id = actor;
            actors[id] = new Thread(() -> {
                try {
                    for (int i = 0; i < COUNT; i++) {
                        guard(deadline);
                        if (id < 2) {
                            Payload p = payload(id * COUNT + i);
                            while (!queue.offer(p)) { guard(deadline); Thread.onSpinWait(); }
                            sent[p.key] = p;
                        } else {
                            Payload p;
                            while ((p = queue.poll()) == null) { guard(deadline); Thread.onSpinWait(); }
                            // Check now: joining producers later must not mask stale reads.
                            checkPayload(p, 2 * COUNT);
                            received[id - 2][i] = p;
                        }
                    }
                } catch (Throwable t) { failures[id] = t; }
            }, "mpmc-publication-" + capacity + "-" + id);
            actors[id].setDaemon(true);
        }
        // No actor reads another actor's results or uses a per-item external barrier.
        for (Thread actor : actors) actor.start();
        try {
            for (Thread actor : actors) {
                long remaining = deadline - System.nanoTime();
                actor.join(Math.max(1, TimeUnit.NANOSECONDS.toMillis(remaining) + 1_000));
                assertFalse(actor.isAlive(), "progress timeout: " + actor.getName());
            }
            for (Throwable failure : failures) assertNull(failure, () -> "actor failure: " + failure);
            // Consumer return order is not a global dequeue order.
            checkRecords(sent, received);
            assertNull(queue.poll());
            assertEquals(0, queue.size());
            assertEquals(capacity, queue.remainingCapacity());
        } finally {
            for (Thread actor : actors) actor.interrupt();
            for (Thread actor : actors) actor.join(1_000);
        }
    }

    private static void guard(long deadline) {
        if (Thread.currentThread().isInterrupted() || System.nanoTime() - deadline >= 0) {
            throw new AssertionError("publication probe timeout/interruption");
        }
    }
}
