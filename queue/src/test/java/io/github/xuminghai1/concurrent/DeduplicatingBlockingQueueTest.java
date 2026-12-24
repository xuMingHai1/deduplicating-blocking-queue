package io.github.xuminghai1.concurrent;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.lang.reflect.Field;
import java.util.AbstractCollection;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.LockSupport;

/** Contract tests, concurrency histories, and adversarial edge cases. */
public final class DeduplicatingBlockingQueueTest {
    private static final int TIMEOUT = 20;


    @Test
    void blockedDuplicatesFinishWithoutAnotherDequeue() throws Exception {
        var q = new DeduplicatingBlockingQueue<Integer>(1);
        q.put(0);
        List<Thread> threads = new ArrayList<>();
        List<FutureTask<Void>> results = new ArrayList<>();
        try {
            for (int i = 0; i < 3; i++) {
                boolean timed = i == 2;
                var result = new FutureTask<Void>(() -> {
                    if (timed) {
                        q.offer(7, 1, TimeUnit.DAYS);
                    } else {
                        q.put(7);
                    }
                    return null;
                });
                results.add(result);
                Thread thread = Thread.ofVirtual().start(result);
                threads.add(thread);
                awaitWaiting(thread);
            }
            check(q.take() == 0, "wrong original head");
            // Do not consume 7: all other puts can finish by deduplicating it.
            for (Future<?> result : results) {
                result.get(2, TimeUnit.SECONDS);
            }
            check(q.size() == 1 && q.take() == 7 && q.isEmpty(),
                    "blocked duplicates inserted extra values");
        } finally {
            for (Thread thread : threads) { thread.interrupt(); }
            for (Thread thread : threads) { join(thread); }
        }
    }

    private static final class ThrowingKey {
        private final int id;
        private final AtomicBoolean fail = new AtomicBoolean();
        private ThrowingKey(int id) { this.id = id; }
        @Override public int hashCode() { return 0; }
        @Override public boolean equals(Object other) {
            if (fail.get()) { throw new IllegalStateException("expected equality failure"); }
            return other instanceof ThrowingKey key && id == key.id;
        }
    }

    @Test
    void failingProducerHandsOffCapacity() throws Exception {
        var q = new DeduplicatingBlockingQueue<ThrowingKey>(2);
        q.put(new ThrowingKey(0));
        q.put(new ThrowingKey(1));
        ThrowingKey failing = new ThrowingKey(2);
        ThrowingKey healthy = new ThrowingKey(3);
        var first = new FutureTask<Void>(() -> { q.put(failing); return null; });
        var second = new FutureTask<Void>(() -> { q.put(healthy); return null; });
        Thread a = Thread.ofVirtual().start(first);
        Thread b = null;
        try {
            awaitWaiting(a);
            b = Thread.ofVirtual().start(second);
            awaitWaiting(b);
            failing.fail.set(true);
            check(q.take().id == 0, "wrong original head");
            try {
                first.get(2, TimeUnit.SECONDS);
                throw new AssertionError("equality failure not propagated");
            } catch (ExecutionException expected) {
                check(expected.getCause() instanceof IllegalStateException, "wrong cause");
            }
            second.get(2, TimeUnit.SECONDS);
            check(q.size() == 2 && q.take().id == 1 && q.take() == healthy,
                    "equality failure corrupted contents");
        } finally {
            a.interrupt();
            if (b != null) { b.interrupt(); join(b); }
            join(a);
        }
    }

    @Test
    void releaseKeyWithOtherWorkQueued() throws Exception {
        var q = new DeduplicatingBlockingQueue<Item>(128);
        List<Item> originals = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            Item item = new Item(i, i);
            originals.add(item);
            q.put(item);
        }
        for (int i = 0; i < 10; i++) {
            check(q.take() == originals.get(i), "initial prefix out of order");
        }
        Item replacement = new Item(0, 1000);
        check(q.offerOrGet(replacement) == replacement, "dequeued key still deduplicates");
        check(q.offerOrGet(new Item(0, 1001)) == replacement,
                "new queued occurrence must be canonical");
        for (int i = 10; i < 40; i++) {
            check(q.take() == originals.get(i), "middle prefix out of order");
        }
        Item another = new Item(1, 1002);
        check(q.offerOrGet(another) == another, "another dequeued key still deduplicates");
        for (int i = 40; i < 50; i++) {
            check(q.take() == originals.get(i), "remaining suffix out of order");
        }
        check(q.take() == replacement && q.take() == another && q.isEmpty(),
                "replacement order or stale index cleanup failed");
    }

    private record Item(int key, int identity) {
        @Override public int hashCode() { return key & 3; }
        @Override public boolean equals(Object other) {
            return other instanceof Item item && key == item.key;
        }
    }

    private record CollidingItem(int key, int identity) {
        @Override public int hashCode() { return 0; }
        @Override public boolean equals(Object other) {
            return other instanceof CollidingItem item && key == item.key;
        }
    }

    @Test
    void collisionsSurviveRetirementRingReuseAndRebuild() throws Exception {
        var q = new DeduplicatingBlockingQueue<CollidingItem>(65);
        List<CollidingItem> expected = new ArrayList<>();
        for (int key = 0; key < 65; key++) {
            var item = new CollidingItem(key, 0);
            expected.add(item);
            q.put(item);
        }
        for (int round = 1; round <= 100; round++) {
            List<CollidingItem> retired = new ArrayList<>();
            // Cross the reclamation threshold while leaving live colliding keys.
            for (int i = 0; i < 33; i++) {
                CollidingItem item = expected.removeFirst();
                check(q.take() == item, "collision prefix lost FIFO/identity");
                retired.add(item);
            }
            CollidingItem live = expected.getLast();
            check(q.offerOrGet(new CollidingItem(live.key, -round)) == live,
                    "retirement lost a live colliding key");
            for (CollidingItem old : retired) {
                var replacement = new CollidingItem(old.key, round);
                check(q.offerOrGet(replacement) == replacement, "retired key was not released");
                expected.add(replacement);
            }
            for (CollidingItem item : expected) {
                check(q.offerOrGet(new CollidingItem(item.key, -round)) == item,
                        "ring reuse changed the canonical colliding object");
            }
            if (round % 10 == 0) {
                CollidingItem middle = expected.remove(20);
                check(q.remove(new CollidingItem(middle.key, -1)), "middle removal failed");
                q.put(middle);
                expected.add(middle);
            }
            if (round % 7 == 0) { q.trimRetired(); }
        }
        for (CollidingItem item : expected) {
            check(q.take() == item, "collision suffix lost FIFO/identity");
        }
        check(q.isEmpty(), "collision test retained queued elements");
        q.clear();
        CollidingItem reused = expected.getFirst();
        check(q.offerOrGet(reused) == reused && q.take() == reused, "clear left stale links");
    }

    @Test
    void reclamationPreservesInsertionOverlappingAnEmptyDrain() throws Exception {
        var q = new DeduplicatingBlockingQueue<CollidingItem>(128);
        List<CollidingItem> original = new ArrayList<>();
        for (int key = 0; key < 65; key++) {
            CollidingItem item = new CollidingItem(key, 0);
            original.add(item);
            q.put(item);
        }
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        CollidingItem newest = new CollidingItem(65, 1);
        var insertion = new FutureTask<>(() -> q.offerOrGet(newest, key -> {
            // Test-only scheduling barrier: hold putLock across the drain so its
            // best-effort cleanup cannot run until this new entry is published.
            entered.countDown();
            try {
                await(release);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(interrupted);
            }
            return key;
        }));
        Thread producer = Thread.ofVirtual().start(insertion);
        try {
            await(entered);
            List<CollidingItem> drained = new ArrayList<>();
            check(q.drainTo(drained) == original.size(), "overlapping drain count changed");
            for (int i = 0; i < original.size(); i++) {
                check(drained.get(i) == original.get(i), "overlapping drain lost FIFO/identity");
            }
            check(q.isEmpty(), "drain did not empty the queue");
            release.countDown();
            check(insertion.get(TIMEOUT, TimeUnit.SECONDS) == newest, "insertion identity changed");
            q.trimRetired();
            check(q.offerOrGet(new CollidingItem(65, 2)) == newest,
                    "cleanup of a previously empty queue erased a newer live key");
            check(q.take() == newest && q.isEmpty(), "cleanup lost a newer queued value");
            check(q.offer(original.getFirst()), "retired colliding key was not released");
            check(q.take() == original.getFirst(), "reinserted key lost identity");
        } finally {
            release.countDown();
            producer.interrupt();
            join(producer);
        }
    }

    @Test
    void canonicalAndLazyFactory() throws Exception {
        for (int invalid : new int[]{0, -1, (1 << 29) + 1, Integer.MAX_VALUE}) {
            try {
                new DeduplicatingBlockingQueue<>(invalid);
                throw new AssertionError("invalid capacity accepted");
            } catch (IllegalArgumentException expected) {
                // Must reject before attempting an enormous allocation or using
                // an index that could fill completely and probe forever.
            }
        }
        var q = new DeduplicatingBlockingQueue<Item>(2, Item::key);
        AtomicInteger created = new AtomicInteger();
        Item a = q.offerOrGet(1, key -> { created.incrementAndGet(); return new Item(key, 1); });
        Item duplicate = q.offerOrGet(1, key -> { throw new AssertionError("eager factory"); });
        check(a == duplicate && created.get() == 1, "canonical identity changed");
        check(!q.offer(new Item(1, 2)), "offer duplicate must be false");
        q.put(new Item(1, 3));
        check(q.size() == 1, "put duplicate must be a no-op");
        check(!q.offer(new Item(1, 4), 1, TimeUnit.DAYS), "timed duplicate must be false");
        Item b = new Item(2, 5);
        check(q.offer(b), "second admission failed");
        check(q.remainingCapacity() == 0, "wrong remaining capacity");
        check(q.offerOrGet(3, key -> { throw new AssertionError("full factory ran"); }) == null,
                "full offerOrGet must return null");
        check(q.offerOrGet(new Item(1, 6)) == a, "full queue must reuse canonical");
        check(q.take() == a && q.poll() == b && q.poll() == null, "wrong FIFO values");
        try {
            q.offerOrGet(3, key -> { throw new IllegalStateException("expected"); });
            throw new AssertionError("factory exception missing");
        } catch (IllegalStateException expected) {
            check(q.isEmpty(), "failed factory changed queue");
        }
        try {
            q.offerOrGet(3, key -> new Item(4, 1));
            throw new AssertionError("wrong factory key accepted");
        } catch (IllegalArgumentException expected) {
            check(q.isEmpty(), "mismatched factory key changed queue");
        }
        Item replacement = q.offerOrGet(1, key -> new Item(key, 7));
        check(replacement != a && q.take() == replacement, "dequeue did not release key");
        try {
            q.offer(null);
            throw new AssertionError("null accepted");
        } catch (NullPointerException expected) {
            check(q.isEmpty(), "null changed queue");
        }
    }

    @Test
    void blockingInterruptsAndClose() throws Exception {
        var q = new DeduplicatingBlockingQueue<Integer>(1);
        q.put(1);
        AtomicInteger interrupted = new AtomicInteger();
        Thread blocked = Thread.ofVirtual().start(() -> {
            try {
                q.put(2);
                throw new AssertionError("interrupted put unexpectedly returned");
            } catch (InterruptedException expected) {
                interrupted.incrementAndGet();
            }
        });
        awaitWaiting(blocked);
        blocked.interrupt();
        join(blocked);
        check(interrupted.get() == 1 && q.take() == 1 && q.isEmpty(),
                "interrupted producer changed queue");
        q.put(2);
        check(!q.offer(3, 5, TimeUnit.MILLISECONDS), "full timed offer must time out");
        check(q.take() == 2 && q.poll(5, TimeUnit.MILLISECONDS) == null, "timed poll failed");

        Thread consumer = Thread.ofVirtual().start(() -> {
            try {
                q.take();
                throw new AssertionError("interrupted take unexpectedly returned");
            } catch (InterruptedException expected) {
                interrupted.incrementAndGet();
            }
        });
        awaitWaiting(consumer);
        consumer.interrupt();
        join(consumer);
        check(interrupted.get() == 2, "consumer was not interrupted");

        // Multiple blocked producers, including equal keys. A producer that wakes
        // and finds a duplicate must not strand another producer with free capacity.
        var two = new DeduplicatingBlockingQueue<Integer>(2);
        two.put(10);
        two.put(11);
        try (ExecutorService producers = Executors.newVirtualThreadPerTaskExecutor()) {
            CountDownLatch ready = new CountDownLatch(3);
            List<Future<?>> submissions = new ArrayList<>();
            for (int value : new int[]{1, 1, 2}) {
                submissions.add(producers.submit(() -> {
                    ready.countDown();
                    two.put(value);
                    return null;
                }));
            }
            await(ready);
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(TIMEOUT);
            while (submissions.stream().anyMatch(f -> !f.isDone()) || !two.isEmpty()) {
                two.poll(10, TimeUnit.MILLISECONDS);
                check(System.nanoTime() < deadline, "stranded blocked producer");
            }
            for (Future<?> future : submissions) {
                get(future);
            }
        }

        q.put(4);
        AtomicInteger rejected = new AtomicInteger();
        Thread closing = Thread.ofVirtual().start(() -> {
            try {
                q.put(5);
            } catch (RejectedExecutionException expected) {
                rejected.incrementAndGet();
            } catch (InterruptedException unexpected) {
                throw new AssertionError(unexpected);
            }
        });
        awaitWaiting(closing);
        q.closeForInsertions();
        join(closing);
        check(rejected.get() == 1 && q.take() == 4, "close did not reject/wake producer");
        try {
            q.offer(4);
            throw new AssertionError("closed queue accepted work");
        } catch (RejectedExecutionException expected) {
            check(q.isClosedForInsertions(), "closed flag missing");
        }
    }

    @Test
    void removalAndDrainFailure() throws Exception {
        var q = new DeduplicatingBlockingQueue<Item>(5);
        for (int round = 0; round < 50; round++) {
            Item a = new Item(1, round), b = new Item(2, round), c = new Item(3, round);
            q.put(a); q.put(b); q.put(c);
            check(q.contains(new Item(2, -1)), "contains ignores equality");
            check(q.remove(new Item(2, -1)), "middle removal failed");
            q.put(new Item(2, round + 1));
            check(q.take() == a && q.take() == c && q.take().key == 2,
                    "compaction broke FIFO/key release");
        }
        Item old = new Item(7, 1), replacement = new Item(7, 2);
        q.put(old);
        Iterator<Item> iterator = q.iterator();
        check(iterator.next() == old && q.take() == old, "snapshot mismatch");
        q.put(replacement);
        iterator.remove();
        check(q.take() == replacement, "snapshot iterator removed an equal replacement");
        q.put(old);
        iterator = q.iterator();
        iterator.next();
        check(q.take() == old, "identity test dequeue failed");
        q.put(old);
        iterator.remove();
        check(q.take() == old, "old iterator removed a reinsertion of the SAME object");
        q.put(old);
        iterator = q.iterator();
        iterator.next();
        q.clear(); q.put(old);
        iterator.remove();
        check(q.take() == old, "old iterator removed a post-clear insertion");
        q.put(old);
        iterator = q.iterator();
        iterator.next(); iterator.remove();
        check(q.isEmpty() && q.offer(replacement), "iterator removal failed");
        q.clear();

        q.put(new Item(1, 1)); q.put(new Item(2, 1)); q.put(new Item(3, 1));
        List<Item> transferred = new ArrayList<>();
        var failingTarget = new AbstractCollection<Item>() {
            @Override public Iterator<Item> iterator() { return transferred.iterator(); }
            @Override public int size() { return transferred.size(); }
            @Override public boolean add(Item item) {
                if (transferred.size() == 1) {
                    throw new IllegalStateException("expected target failure");
                }
                return transferred.add(item);
            }
        };
        try {
            q.drainTo(failingTarget);
            throw new AssertionError("drain target failure missing");
        } catch (IllegalStateException expected) {
            check(transferred.size() == 1 && q.size() == 2 && q.peek().key == 2,
                    "partial drain lost/corrupted elements");
        }
        check(q.offer(new Item(1, 2)), "partial drain did not release key");
        List<Item> remaining = new ArrayList<>();
        check(q.drainTo(remaining, 2) == 2, "limited drain count wrong");
        check(remaining.get(0).key == 2 && remaining.get(1).key == 3 && q.take().key == 1,
                "partial drain changed FIFO");
        for (int i = 0; i < 5; i++) { q.put(new Item(i, 1)); }
        q.removeIf(item -> (item.key & 1) == 0);
        check(q.size() == 2 && q.take().key == 1 && q.take().key == 3, "removeIf failed");
        q.put(old); q.clear(); q.put(replacement);
        check(q.take() == replacement, "clear did not release key");
    }

    @Test
    void counterRollover() throws Exception {
        var q = new DeduplicatingBlockingQueue<Integer>(7);
        // Reach the 2^32 boundary without spending billions of test operations.
        // The queue is empty and unpublished while this test-only state is seeded.
        Field stateField = DeduplicatingBlockingQueue.class.getDeclaredField("state");
        Field producerField = DeduplicatingBlockingQueue.class.getDeclaredField("producer");
        producerField.setAccessible(true);
        Object producer = producerField.get(q);
        Field reclaimed = producer.getClass().getDeclaredField("reclaimedSequence");
        Field nextTicket = producer.getClass().getDeclaredField("nextTicket");
        stateField.setAccessible(true);
        reclaimed.setAccessible(true);
        nextTicket.setAccessible(true);
        ((AtomicLong) stateField.get(q)).set(0xffff_fffe_0000_0000L);
        reclaimed.setInt(producer, -2);
        nextTicket.setLong(producer, Long.MAX_VALUE - 2);
        for (int round = 0; round < 20; round++) {
            for (int i = 0; i < 7; i++) { q.put(i); }
            for (int i = 0; i < 7; i++) { check(q.take() == i, "counter rollover corrupted FIFO"); }
        }
        check(q.size() == 0 && q.remainingCapacity() == 7, "counter rollover corrupted occupancy");
    }

    @Test
    void fifoAndExactlyOnceStress() throws Exception {
        var fifo = new DeduplicatingBlockingQueue<Integer>(31);
        ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
        try {
            Future<?> producer = executor.submit(() -> {
                for (int i = 0; i < 100000; i++) { fifo.put(i); }
                return null;
            });
            Future<?> consumer = executor.submit(() -> {
                for (int i = 0; i < 100000; i++) {
                    check(fifo.take() == i, "SPSC FIFO order lost at " + i);
                }
                return null;
            });
            get(producer); get(consumer);
        } finally {
            executor.shutdownNow();
        }
        var q = new DeduplicatingBlockingQueue<Item>(17);
        AtomicIntegerArray seen = new AtomicIntegerArray(40000);
        executor = Executors.newVirtualThreadPerTaskExecutor();
        try {
            List<Future<?>> consumers = new ArrayList<>(), producers = new ArrayList<>();
            for (int t = 0; t < 4; t++) {
                consumers.add(executor.submit(() -> {
                    for (;;) {
                        Item item = q.take();
                        if (item.key < 0) { return null; }
                        check(seen.incrementAndGet(item.key) == 1, "duplicate transfer");
                    }
                }));
                int offset = t * 10000;
                producers.add(executor.submit(() -> {
                    for (int i = 0; i < 10000; i++) { q.put(new Item(offset + i, i)); }
                    return null;
                }));
            }
            for (Future<?> future : producers) { get(future); }
            for (int i = 0; i < 4; i++) { q.put(new Item(-1 - i, i)); }
            for (Future<?> future : consumers) { get(future); }
        } finally {
            executor.shutdownNow();
        }
        for (int i = 0; i < 40000; i++) { check(seen.get(i) == 1, "lost transfer " + i); }
        check(q.isEmpty(), "MPMC queue did not drain");
    }

    private enum Kind {
        OFFER, POLL, PEEK, CLEAR, REMOVE, TRIM, FACTORY, FAILING_FACTORY, CLOSE, IS_CLOSED
    }

    private static final class Op {
        private final Kind kind;
        private final Item input;
        private final IllegalStateException failure = new IllegalStateException("factory failure");
        private long start;
        private long end;
        private Object output;
        private int factoryCalls;
        private Op(Kind kind, Item input) { this.kind = kind; this.input = input; }
        @Override public String toString() {
            return "Op(" + kind + "," + input + "," + output + ",calls=" + factoryCalls
                    + "," + start + "," + end + ")";
        }
    }

    private record Model(List<Item> queue, boolean closed) { }

    @ParameterizedTest
    @EnumSource(QueueImplementation.class)
    void linearizableHistories(QueueImplementation implementation) throws Exception {
        Random random = new Random(0x5eed2026L);
        ExecutorService executor = Executors.newFixedThreadPool(3, Thread.ofVirtual().factory());
        try {
            for (int trial = 0; trial < 1500; trial++) {
                var q = implementation.<Item>create(2);
                Op[] history = new Op[9];
                for (int i = 0; i < history.length; i++) {
                    int choice = random.nextInt(8);
                    int kind = choice < 3 ? 0 : choice - 2;
                    history[i] = new Op(Kind.values()[kind], new Item(random.nextInt(3), i));
                }
                checkHistory(executor, q, 2, List.of(), history,
                        implementation + " original trial=" + trial);
            }
        } finally {
            executor.shutdownNow();
        }
    }

    @ParameterizedTest
    @EnumSource(QueueImplementation.class)
    void factoryAndCloseHistories(QueueImplementation implementation) throws Exception {
        Random random = new Random(0xface2026L);
        ExecutorService executor = Executors.newFixedThreadPool(3, Thread.ofVirtual().factory());
        try {
            for (int trial = 0; trial < 900; trial++) {
                int capacity = 1 + trial % 3;
                var q = implementation.<Item>create(capacity, item -> item.key);
                List<Item> initial = new ArrayList<>();
                int initialSize = (trial / 3) % (capacity + 1);
                for (int key = 0; key < initialSize; key++) {
                    Item item = new Item(key, -1);
                    q.offerOrGet(item);
                    initial.add(item);
                }
                Op[] history = new Op[9];
                for (int i = 0; i < history.length; i++) {
                    Kind kind = Kind.values()[random.nextInt(8)];
                    history[i] = new Op(kind, new Item(random.nextInt(capacity + 1), i));
                }
                // Keep open histories as well: an early close must not suppress
                // most of the factory/consumer interactions in this sample.
                history[0] = new Op(Kind.FACTORY, history[0].input);
                history[3] = new Op(Kind.FAILING_FACTORY, history[3].input);
                history[6] = new Op(Kind.IS_CLOSED, history[6].input);
                if ((trial / 12) % 2 == 0) {
                    history[7] = new Op(Kind.CLOSE, history[7].input);
                }
                history[8] = new Op(Kind.IS_CLOSED, history[8].input);
                checkHistory(executor, q, capacity, initial, history,
                        implementation + " factory/close trial=" + trial);
            }
        } finally {
            executor.shutdownNow();
            check(executor.awaitTermination(TIMEOUT, TimeUnit.SECONDS), "history workers stuck");
        }
    }

    private static void checkHistory(ExecutorService executor, QueueImplementation.Subject<Item> q,
                                     int capacity, List<Item> initial, Op[] history, String label)
            throws Exception {
        AtomicLong clock = new AtomicLong();
        CountDownLatch ready = new CountDownLatch(3), start = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();
        for (int t = 0; t < 3; t++) {
            int offset = t * 3;
            futures.add(executor.submit(() -> {
                ready.countDown(); await(start);
                for (int i = offset; i < offset + 3; i++) {
                    Op op = history[i];
                    op.start = clock.incrementAndGet();
                    Thread.yield();
                    try {
                        op.output = switch (op.kind) {
                            case OFFER -> q.offerOrGet(op.input);
                            case POLL -> q.queue().poll();
                            case PEEK -> q.queue().peek();
                            case CLEAR -> { q.queue().clear(); yield null; }
                            case REMOVE -> q.queue().remove(op.input);
                            case TRIM -> { q.trimRetired(); yield null; }
                            case FACTORY, FAILING_FACTORY -> q.offerOrGet(op.input.key, key -> {
                                op.factoryCalls++;
                                if (op.kind == Kind.FAILING_FACTORY) { throw op.failure; }
                                return op.input;
                            });
                            case CLOSE -> { q.closeForInsertions(); yield null; }
                            case IS_CLOSED -> q.isClosedForInsertions();
                        };
                    } catch (RejectedExecutionException expected) {
                        op.output = RejectedExecutionException.class;
                    } catch (IllegalStateException failure) {
                        if (failure != op.failure) { throw failure; }
                        op.output = failure;
                    }
                    op.end = clock.incrementAndGet();
                }
                return null;
            }));
        }
        try {
            await(ready); start.countDown();
            for (Future<?> future : futures) { get(future); }
            Model terminal = new Model(new ArrayList<>(q.queue()), q.isClosedForInsertions());
            check(linearizes(history, 0, new Model(initial, false), capacity, terminal),
                    "nonlinearizable " + label + ", capacity=" + capacity + ", initial="
                            + initial + ", terminal=" + terminal + ": " + List.of(history));
            check(q.queue().size() == terminal.queue.size()
                            && q.queue().remainingCapacity() == capacity - terminal.queue.size(),
                    "terminal occupancy mismatch: " + label);
        } finally {
            start.countDown();
            for (Future<?> future : futures) { future.cancel(true); }
        }
    }

    private static boolean linearizes(Op[] history, int done, Model state, int capacity,
                                      Model terminal) {
        if (done == (1 << history.length) - 1) {
            if (state.closed != terminal.closed || state.queue.size() != terminal.queue.size()) {
                return false;
            }
            for (int i = 0; i < state.queue.size(); i++) {
                if (state.queue.get(i) != terminal.queue.get(i)) { return false; }
            }
            return true;
        }
        for (int i = 0; i < history.length; i++) {
            if ((done & (1 << i)) != 0) { continue; }
            Op op = history[i];
            boolean predecessorMissing = false;
            for (int j = 0; j < history.length; j++) {
                if ((done & (1 << j)) == 0 && history[j].end < op.start) {
                    predecessorMissing = true; break;
                }
            }
            if (predecessorMissing) { continue; }
            List<Item> next = new ArrayList<>(state.queue);
            boolean closed = state.closed;
            Object expected = null;
            int calls = 0;
            switch (op.kind) {
                case OFFER, FACTORY, FAILING_FACTORY -> {
                    if (closed) {
                        expected = RejectedExecutionException.class;
                    } else {
                        for (Item existing : next) {
                            if (existing.key == op.input.key) { expected = existing; break; }
                        }
                        if (expected == null && next.size() < capacity) {
                            calls = op.kind == Kind.OFFER ? 0 : 1;
                            if (op.kind == Kind.FAILING_FACTORY) {
                                expected = op.failure;
                            } else {
                                expected = op.input; next.add(op.input);
                            }
                        }
                    }
                }
                case CLEAR -> next.clear();
                case REMOVE -> expected = next.remove(op.input);
                case POLL -> { if (!next.isEmpty()) { expected = next.remove(0); } }
                case PEEK -> { if (!next.isEmpty()) { expected = next.getFirst(); } }
                case TRIM -> { }
                case CLOSE -> closed = true;
                case IS_CLOSED -> expected = closed;
            }
            if (expected == op.output && calls == op.factoryCalls
                    && linearizes(history, done | (1 << i), new Model(next, closed),
                    capacity, terminal)) {
                return true;
            }
        }
        return false;
    }

    @Test
    void historyCheckerRejectsForbiddenFactoryAndCloseOutcomes() {
        Item original = new Item(1, 1), equal = new Item(1, 2);
        Model empty = new Model(List.of(), false);
        Model full = new Model(List.of(original), false);
        Model closedFull = new Model(List.of(original), true);
        Op duplicate = observed(Kind.FACTORY, equal, original, 0, 1, 2);
        check(linearizes(new Op[]{duplicate}, 0, full, 1, full), "legal full duplicate rejected");
        duplicate.factoryCalls = 1;
        check(!linearizes(new Op[]{duplicate}, 0, full, 1, full), "eager duplicate factory allowed");
        duplicate.factoryCalls = 0;
        duplicate.output = equal;
        check(!linearizes(new Op[]{duplicate}, 0, full, 1, full), "noncanonical return allowed");
        duplicate.output = null;
        check(!linearizes(new Op[]{duplicate}, 0, full, 1, full), "full beats duplicate allowed");
        duplicate.output = RejectedExecutionException.class;
        check(linearizes(new Op[]{duplicate}, 0, closedFull, 1, closedFull),
                "legal closed rejection rejected");
        duplicate.output = original;
        check(!linearizes(new Op[]{duplicate}, 0, closedFull, 1, closedFull),
                "duplicate after close allowed");

        Op fullMiss = observed(Kind.FACTORY, new Item(2, 3), null, 0, 1, 2);
        check(linearizes(new Op[]{fullMiss}, 0, full, 1, full), "legal full miss rejected");
        fullMiss.factoryCalls = 1;
        check(!linearizes(new Op[]{fullMiss}, 0, full, 1, full), "factory on full miss allowed");

        Op failed = observed(Kind.FAILING_FACTORY, original, null, 1, 1, 2);
        failed.output = failed.failure;
        check(linearizes(new Op[]{failed}, 0, empty, 1, empty), "legal factory failure rejected");
        check(!linearizes(new Op[]{failed}, 0, empty, 1, full), "failure published an item");
        failed.output = new IllegalStateException("replacement");
        check(!linearizes(new Op[]{failed}, 0, empty, 1, empty), "exception identity ignored");

        Op accepted = observed(Kind.FACTORY, original, original, 1, 1, 4);
        Op close = observed(Kind.CLOSE, null, null, 0, 2, 3);
        Op[] overlap = {accepted, close};
        check(linearizes(overlap, 0, empty, 1, closedFull), "legal late return rejected");
        check(!linearizes(overlap, 0, empty, 1, new Model(List.of(equal), true)),
                "terminal identity ignored");
        check(!linearizes(overlap, 0, empty, 1, full), "terminal closed state ignored");
        Op second = observed(Kind.FACTORY, equal, original, 0, 2, 3);
        check(linearizes(new Op[]{accepted, second}, 0, empty, 1, full),
                "legal overlapping duplicate rejected");
        second.factoryCalls = 1;
        check(!linearizes(new Op[]{accepted, second}, 0, empty, 1, full),
                "two factories for one queued key allowed");
        accepted.start = 4;
        accepted.end = 5;
        check(!linearizes(overlap, 0, empty, 1, closedFull), "real-time close order ignored");
    }

    private static Op observed(Kind kind, Item input, Object output, int calls, long start, long end) {
        Op op = new Op(kind, input);
        op.output = output;
        op.factoryCalls = calls;
        op.start = start;
        op.end = end;
        return op;
    }

    private static void awaitWaiting(Thread thread) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(TIMEOUT);
        while (thread.getState() != Thread.State.WAITING
                && thread.getState() != Thread.State.TIMED_WAITING) {
            check(thread.isAlive() && System.nanoTime() < deadline, "thread did not block");
            LockSupport.parkNanos(100000L);
        }
    }

    private static void join(Thread thread) throws InterruptedException {
        thread.join(TimeUnit.SECONDS.toMillis(TIMEOUT));
        check(!thread.isAlive(), "thread failed to terminate");
    }

    private static void await(CountDownLatch latch) throws InterruptedException {
        check(latch.await(TIMEOUT, TimeUnit.SECONDS), "latch timed out");
    }

    private static <T> T get(Future<T> future) throws Exception {
        return future.get(TIMEOUT, TimeUnit.SECONDS);
    }

    private static void check(boolean condition, String message) {
        if (!condition) { throw new AssertionError(message); }
    }
}
