package io.github.xuminghai1.concurrent;

import org.junit.jupiter.api.Test;

import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** Bounded publication probe, not a JMM proof or throughput benchmark. */
final class DeduplicatingBlockingQueueDrainPublicationTest {
    private static final int COUNT = 20_000;

    private static final class Payload {
        final int key;
        int sequence;
        int value;
        long checksum;

        Payload(int key) { this.key = key; }
        @Override public int hashCode() { return key; }
        @Override public boolean equals(Object other) {
            return other instanceof Payload p && key == p.key;
        }
    }

    private static int value(int sequence) { return sequence ^ 0x5a5aa5a5; }
    private static long checksum(int sequence) {
        return ((long) sequence << 32) ^ Integer.toUnsignedLong(value(sequence));
    }

    private static void check(Payload p, int expected) {
        assertEquals(expected, p.sequence, "default, stale or out-of-order sequence");
        assertEquals(value(expected), p.value, "unpublished/inconsistent value");
        assertEquals(checksum(expected), p.checksum, "unpublished/inconsistent checksum");
    }

    @Test
    void outcomeCheckerRejectsDefaultStaleAndInconsistentPayloads() {
        Payload p = new Payload(1);
        assertThrows(AssertionError.class, () -> check(p, 1));
        p.sequence = 1;
        p.value = value(1);
        p.checksum = checksum(1);
        assertDoesNotThrow(() -> check(p, 1));
        assertThrows(AssertionError.class, () -> check(p, 2));
        p.value++;
        assertThrows(AssertionError.class, () -> check(p, 1));
        p.value = value(1);
        p.checksum++;
        assertThrows(AssertionError.class, () -> check(p, 1));
    }

    @Test
    void ordinaryFieldsAreVisibleInsideDrainCallbackDuringSlotReuse() throws InterruptedException {
        for (int capacity : new int[]{1, 2, 3}) {
            transfer(capacity, 1);
            transfer(capacity, capacity + 1);
        }
    }

    private static void transfer(int capacity, int batchLimit) throws InterruptedException {
        var queue = new DeduplicatingBlockingQueue<Payload>(capacity);
        // Each array has one writer. Neither actor reads the other actor's
        // results; join publishes them only to the test thread afterwards.
        Payload[] sent = new Payload[COUNT];
        Payload[] received = new Payload[COUNT];
        Throwable[] failures = new Throwable[2];
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        Thread producer = new Thread(() -> {
            try {
                for (int i = 0; i < COUNT; i++) {
                    guard(deadline);
                    Payload p = new Payload(i + 1);
                    // Ordinary writes after construction, before queue publication.
                    p.sequence = i + 1;
                    p.value = value(i + 1);
                    p.checksum = checksum(i + 1);
                    while (!queue.offer(p)) { guard(deadline); Thread.onSpinWait(); }
                    sent[i] = p;
                }
            } catch (Throwable t) { failures[0] = t; }
        }, "publication-producer-" + capacity);
        Thread consumer = new Thread(() -> {
            try {
                // The callback reads payload before drain publishes removal and
                // before joins. It never reads the producer's sent array.
                var target = new java.util.ArrayList<Payload>() {
                    @Override public boolean add(Payload p) {
                        check(p, size() + 1);
                        received[size()] = p;
                        return super.add(p);
                    }
                };
                // Queue state itself supplies the initial full batch; no external barrier.
                while (queue.size() < capacity) { guard(deadline); Thread.onSpinWait(); }
                assertEquals(Math.min(capacity, batchLimit), queue.drainTo(target, batchLimit));
                while (target.size() < COUNT) {
                    guard(deadline);
                    int before = target.size();
                    int drained = queue.drainTo(target, batchLimit);
                    assertEquals(target.size() - before, drained);
                    assertTrue(drained >= 0 && drained <= Math.min(capacity, batchLimit));
                    if (drained == 0) Thread.onSpinWait();
                }
            } catch (Throwable t) { failures[1] = t; }
        }, "publication-consumer-" + capacity);
        producer.setDaemon(true);
        consumer.setDaemon(true);
        producer.start();
        consumer.start();
        try {
            producer.join(21_000);
            consumer.join(1_000);
            assertFalse(producer.isAlive(), "producer progress timeout, capacity=" + capacity);
            assertFalse(consumer.isAlive(), "consumer progress timeout, capacity=" + capacity);
            assertNull(failures[0], () -> "producer failure: " + failures[0]);
            assertNull(failures[1], () -> "consumer failure: " + failures[1]);
            for (int i = 0; i < COUNT; i++) {
                assertNotNull(received[i]);
                assertSame(sent[i], received[i], "canonical identity at " + i);
            }
            assertEquals(0, queue.size());
            assertNull(queue.poll());
            assertEquals(capacity, queue.remainingCapacity());
        } finally {
            producer.interrupt();
            consumer.interrupt();
            producer.join(1_000);
            consumer.join(1_000);
        }
    }

    private static void guard(long deadline) {
        if (Thread.currentThread().isInterrupted() || System.nanoTime() - deadline >= 0) {
            throw new AssertionError("publication probe progress timeout/interruption");
        }
    }

}
