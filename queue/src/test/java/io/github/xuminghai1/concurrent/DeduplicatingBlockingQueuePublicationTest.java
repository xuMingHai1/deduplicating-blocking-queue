package io.github.xuminghai1.concurrent;

import org.junit.jupiter.api.Test;

import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** Bounded publication probe, not a JMM proof or throughput benchmark. */
final class DeduplicatingBlockingQueuePublicationTest {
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
    void ordinaryFieldsSurvivePublicationAndRepeatedSlotReuse() throws InterruptedException {
        for (int capacity : new int[]{1, 2, 3}) transfer(capacity);
    }

    private static void transfer(int capacity) throws InterruptedException {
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
                for (int i = 0; i < COUNT; i++) {
                    guard(deadline);
                    Payload p;
                    while ((p = queue.poll()) == null) { guard(deadline); Thread.onSpinWait(); }
                    // Read payload here, before joins can add a publication edge.
                    check(p, i + 1);
                    received[i] = p;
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

    @Test
    void sameKeyReentryPublishesNewRepresentativeAfterAcknowledgedRemoval() throws InterruptedException {
        var queue = new DeduplicatingBlockingQueue<Payload>(1);
        Payload[] sent = new Payload[COUNT];
        Payload[] received = new Payload[COUNT];
        Throwable[] failures = new Throwable[2];
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        Thread producer = new Thread(() -> {
            try {
                for (int i = 0; i < COUNT; i++) {
                    guard(deadline);
                    // Construct only after the previous ack was removed. No external
                    // per-item barrier can publish these ordinary writes to the reader.
                    Payload p = payload(1, i + 1);
                    assertSame(p, queue.offerOrGet(p), "retired representative returned at " + i);
                    sent[i] = p;
                    Payload ack = receiveKind(queue, 2, deadline);
                    check(ack, i + 1);
                }
            } catch (Throwable t) { failures[0] = t; }
        }, "reentry-producer");
        Thread consumer = new Thread(() -> {
            try {
                for (int i = 0; i < COUNT; i++) {
                    Payload p = receiveKind(queue, 1, deadline);
                    check(p, i + 1);
                    received[i] = p;
                    Payload ack = payload(2, i + 1);
                    assertSame(ack, queue.offerOrGet(ack));
                }
            } catch (Throwable t) { failures[1] = t; }
        }, "reentry-consumer");
        producer.setDaemon(true);
        consumer.setDaemon(true);
        producer.start();
        consumer.start();
        try {
            producer.join(21_000);
            consumer.join(1_000);
            assertFalse(producer.isAlive(), "reentry producer progress timeout");
            assertFalse(consumer.isAlive(), "reentry consumer progress timeout");
            assertNull(failures[0], () -> "producer failure: " + failures[0]);
            assertNull(failures[1], () -> "consumer failure: " + failures[1]);
            for (int i = 0; i < COUNT; i++) assertSame(sent[i], received[i]);
            assertNull(queue.poll());
            assertEquals(0, queue.size());
            assertEquals(1, queue.remainingCapacity());
        } finally {
            producer.interrupt();
            consumer.interrupt();
            producer.join(1_000);
            consumer.join(1_000);
        }
    }

    private static Payload payload(int key, int sequence) {
        Payload p = new Payload(key);
        p.sequence = sequence;
        p.value = value(sequence);
        p.checksum = checksum(sequence);
        return p;
    }

    // Keys partition producers; only the consumer owns next/received. Checking
    // before recording rejects duplicates as well as per-producer reordering.
    private static void record(Payload p, int[] next, Payload[][] received) {
        int producer = (p.key - 1) / COUNT;
        assertTrue(p.key > 0 && producer < next.length, "unknown producer/key");
        int sequence = (p.key - 1) % COUNT + 1;
        assertEquals(next[producer], sequence, "duplicate, missing or reordered item");
        check(p, sequence);
        received[producer][sequence - 1] = p;
        next[producer]++;
    }

    @Test
    void multiProducerCheckerAcceptsInterleavingAndRejectsForbiddenOutcomes() {
        int[] next = {1, 1};
        Payload[][] received = new Payload[2][COUNT];
        Payload first = payload(1, 1);
        record(payload(COUNT + 1, 1), next, received);
        record(first, next, received);
        assertSame(first, received[0][0]);
        assertThrows(AssertionError.class, () -> record(first, next, received));
        assertThrows(AssertionError.class, () -> record(payload(3, 3), next, received));
        assertThrows(AssertionError.class, () -> record(new Payload(2), next, received));
        assertThrows(AssertionError.class, () -> record(payload(2 * COUNT + 1, 1), next, received));
        record(payload(2, 2), next, received);
        record(payload(COUNT + 2, 2), next, received);
        assertArrayEquals(new int[]{3, 3}, next);
    }

    @Test
    void multipleProducersPublishOrdinaryFieldsAcrossSlotReuse() throws InterruptedException {
        for (int capacity : new int[]{1, 2, 3}) transferMultipleProducers(capacity);
    }

    private static void transferMultipleProducers(int capacity) throws InterruptedException {
        var queue = new DeduplicatingBlockingQueue<Payload>(capacity);
        Payload[][] sent = new Payload[2][COUNT];
        Payload[][] received = new Payload[2][COUNT];
        int[] next = {1, 1};
        Throwable[] failures = new Throwable[3];
        Thread[] actors = new Thread[3];
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        for (int producer = 0; producer < 2; producer++) {
            int id = producer;
            actors[id] = new Thread(() -> {
                try {
                    for (int i = 0; i < COUNT; i++) {
                        guard(deadline);
                        // Construct and write ordinary fields in the publishing
                        // actor. No per-item latch/array read publishes to consumer.
                        Payload p = payload(id * COUNT + i + 1, i + 1);
                        while (!queue.offer(p)) { guard(deadline); Thread.onSpinWait(); }
                        sent[id][i] = p;
                    }
                } catch (Throwable t) { failures[id] = t; }
            }, "mpsc-publication-producer-" + id + "-" + capacity);
        }
        actors[2] = new Thread(() -> {
            try {
                for (int i = 0; i < 2 * COUNT; i++) {
                    guard(deadline);
                    Payload p;
                    while ((p = queue.poll()) == null) { guard(deadline); Thread.onSpinWait(); }
                    record(p, next, received);
                }
            } catch (Throwable t) { failures[2] = t; }
        }, "mpsc-publication-consumer-" + capacity);
        for (Thread actor : actors) actor.setDaemon(true);
        for (Thread actor : actors) actor.start();
        try {
            for (Thread actor : actors) {
                long remaining = deadline - System.nanoTime();
                actor.join(Math.max(1, TimeUnit.NANOSECONDS.toMillis(remaining) + 1_000));
                assertFalse(actor.isAlive(), "progress timeout: " + actor.getName());
            }
            for (Throwable failure : failures) assertNull(failure, () -> "actor failure: " + failure);
            assertArrayEquals(new int[]{COUNT + 1, COUNT + 1}, next);
            // Joins publish actor result arrays only to this test thread.
            for (int id = 0; id < 2; id++) {
                for (int i = 0; i < COUNT; i++) {
                    assertNotNull(sent[id][i]);
                    assertSame(sent[id][i], received[id][i]);
                }
            }
            assertNull(queue.poll());
            assertEquals(0, queue.size());
            assertEquals(capacity, queue.remainingCapacity());
        } finally {
            for (Thread actor : actors) actor.interrupt();
            for (Thread actor : actors) actor.join(1_000);
        }
    }

    private static Payload receiveKind(DeduplicatingBlockingQueue<Payload> queue,
                                       int key, long deadline) {
        for (;;) {
            guard(deadline);
            Payload head = queue.peek();
            if (head != null && head.key == key) {
                // Only this actor removes this kind; the other actor waits for
                // the opposite kind, so peek/poll is safe in this protocol.
                Payload result = queue.poll();
                assertSame(head, result);
                return result;
            }
            Thread.onSpinWait();
        }
    }
}
