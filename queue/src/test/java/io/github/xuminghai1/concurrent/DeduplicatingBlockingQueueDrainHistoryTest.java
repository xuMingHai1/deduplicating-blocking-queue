package io.github.xuminghai1.concurrent;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

/** Finite API model: drain selects a prefix, then publishes its removal.
 * Targets are private ArrayLists, never observed until the call returns.
 * This deliberately does not assert whole-call linearizability of drainTo.
 */
final class DeduplicatingBlockingQueueDrainHistoryTest {
    private record Item(int key, int identity) {
        @Override public boolean equals(Object other) {
            return other instanceof Item item && key == item.key;
        }
        @Override public int hashCode() { return key % 2; }
    }
    private enum Kind { OFFER, POLL, CLEAR, CLOSE, TRIM, DRAIN }
    private record Batch(int count, List<Item> items) { }
    private record State(List<Item> items, boolean closed) { }
    private static final class Op {
        final Kind kind;
        final Item input;
        final int limit;
        long start, end;
        Object result;
        Op(Kind kind, Item input, int limit) {
            this.kind = kind; this.input = input; this.limit = limit;
        }
        @Override public String toString() {
            return kind + "(" + input + ",limit=" + limit + ")=" + result
                    + "@[" + start + "," + end + "]";
        }
    }

    @ParameterizedTest
    @EnumSource(value = QueueImplementation.class, names = {"ARRAY", "CONCURRENT_HASH_MAP"})
    void mixedDrainHistories(QueueImplementation implementation) throws Exception {
        Random random = new Random(0xd4a12026L);
        try (var executor = Executors.newFixedThreadPool(3, Thread.ofVirtual().factory())) {
            for (int trial = 0; trial < 900; trial++) {
                int capacity = 1 + trial % 3;
                var subject = implementation.<Item>create(capacity);
                var queue = subject.queue();
                // Move the ring through empty reuse before publishing the queue.
                for (int i = 0; i < trial % (2 * capacity + 1); i++) {
                    Item item = new Item(99, -100 - i);
                    assertSame(item, subject.offerOrGet(item));
                    assertSame(item, queue.poll());
                }
                List<Item> initial = new ArrayList<>();
                for (int i = 0; i < (trial / 3) % (capacity + 1); i++) {
                    Item item = new Item(i, -1 - i);
                    initial.add(item);
                    assertSame(item, subject.offerOrGet(item));
                }
                Op[] history = new Op[9];
                for (int i = 0; i < history.length; i++) {
                    Kind kind = Kind.values()[random.nextInt(Kind.values().length)];
                    // Half the histories stay open to preserve insertion coverage.
                    if (trial % 2 == 0 && kind == Kind.CLOSE) { kind = Kind.OFFER; }
                    history[i] = new Op(kind, new Item(random.nextInt(capacity + 1), i),
                            random.nextInt(capacity + 3) - 1);
                }
                history[0] = new Op(Kind.DRAIN, null, trial % (capacity + 2));
                history[3] = new Op(Kind.OFFER, new Item(0, 30), 0);
                history[6] = new Op(Kind.DRAIN, null, Integer.MAX_VALUE);
                AtomicLong clock = new AtomicLong();
                CountDownLatch ready = new CountDownLatch(3), go = new CountDownLatch(1);
                List<Future<?>> futures = new ArrayList<>();
                for (int worker = 0; worker < 3; worker++) {
                    int offset = worker * 3;
                    futures.add(executor.submit(() -> {
                        ready.countDown();
                        assertTrue(go.await(5, TimeUnit.SECONDS));
                        for (int i = offset; i < offset + 3; i++) {
                            Op op = history[i];
                            op.start = clock.incrementAndGet();
                            Thread.yield();
                            try {
                                op.result = switch (op.kind) {
                                    case OFFER -> subject.offerOrGet(op.input);
                                    case POLL -> queue.poll();
                                    case CLEAR -> { queue.clear(); yield null; }
                                    case CLOSE -> { subject.closeForInsertions(); yield null; }
                                    case TRIM -> { subject.trimRetired(); yield null; }
                                    case DRAIN -> {
                                        List<Item> target = new ArrayList<>();
                                        int count = op.limit == Integer.MAX_VALUE
                                                ? queue.drainTo(target) : queue.drainTo(target, op.limit);
                                        yield new Batch(count, target);
                                    }
                                };
                            } catch (RejectedExecutionException closed) {
                                op.result = RejectedExecutionException.class;
                            }
                            op.end = clock.incrementAndGet();
                        }
                        return null;
                    }));
                }
                try {
                    assertTrue(ready.await(5, TimeUnit.SECONDS));
                    go.countDown();
                    for (Future<?> future : futures) { future.get(10, TimeUnit.SECONDS); }
                    State terminal = new State(new ArrayList<>(queue), subject.isClosedForInsertions());
                    assertTrue(accepts(history, new State(initial, false), capacity, terminal),
                            "trial=" + trial + ", capacity=" + capacity + ", initial=" + initial
                                    + ", terminal=" + terminal + ", history=" + Arrays.toString(history));
                    assertEquals(terminal.items.size(), queue.size());
                    assertEquals(capacity - terminal.items.size(), queue.remainingCapacity());
                } finally {
                    go.countDown();
                    for (Future<?> future : futures) { future.cancel(true); }
                }
            }
        }
    }

    private static boolean sameItems(List<Item> a, List<Item> b) {
        if (a.size() != b.size()) { return false; }
        for (int i = 0; i < a.size(); i++) { if (a.get(i) != b.get(i)) { return false; } }
        return true;
    }

    private static boolean accepts(Op[] history, State initial, int capacity, State terminal) {
        return search(history, 0, initial, capacity, terminal, -1, List.of(), 0);
    }

    // Event time is nondecreasing and lies inside each invocation interval.
    // A pending drain excludes other consumers/clear, but not insertion/close/trim.
    // Its selected prefix remains queued (including dedup membership) until publication.
    private static boolean search(Op[] history, int done, State state, int capacity,
                                  State terminal, int pending, List<Item> prefix, long time) {
        if (done == (1 << history.length) - 1) {
            return state.closed == terminal.closed && sameItems(state.items, terminal.items);
        }
        for (int i = 0; i < history.length; i++) {
            if ((done & (1 << i)) != 0) { continue; }
            Op op = history[i];
            long at = Math.max(time, op.start);
            if (at > op.end) { continue; }
            boolean overdue = false;
            for (int j = 0; j < history.length; j++) {
                if ((done & (1 << j)) == 0 && history[j].end < at) { overdue = true; break; }
            }
            if (overdue) { continue; }
            if (op.kind == Kind.DRAIN && op.limit > 0 && pending != i) {
                if (pending >= 0) { continue; }
                List<Item> selected = List.copyOf(state.items.subList(0,
                        Math.min(op.limit, state.items.size())));
                if (search(history, done, state, capacity, terminal, i, selected, at)) { return true; }
                continue;
            }
            if (pending >= 0 && (op.kind == Kind.POLL || op.kind == Kind.CLEAR)) { continue; }
            List<Item> next = new ArrayList<>(state.items);
            boolean closed = state.closed;
            Object expected = null;
            int nextPending = pending;
            boolean matches;
            switch (op.kind) {
                case OFFER -> {
                    if (closed) { expected = RejectedExecutionException.class; }
                    else {
                        for (Item item : next) {
                            if (item.equals(op.input)) { expected = item; break; }
                        }
                        if (expected == null && next.size() < capacity) {
                            expected = op.input; next.add(op.input);
                        }
                    }
                }
                case POLL -> { if (!next.isEmpty()) { expected = next.removeFirst(); } }
                case CLEAR -> next.clear();
                case CLOSE -> closed = true;
                case TRIM -> { }
                case DRAIN -> {
                    List<Item> removed = op.limit <= 0 ? List.of() : prefix;
                    if (!(op.result instanceof Batch batch) || batch.count != removed.size()
                            || !sameItems(removed, batch.items)) { continue; }
                    next.subList(0, removed.size()).clear();
                    if (pending == i) { nextPending = -1; }
                }
            }
            matches = op.kind == Kind.DRAIN || expected == op.result;
            if (matches && search(history, done | (1 << i), new State(next, closed), capacity,
                    terminal, nextPending, nextPending < 0 ? List.of() : prefix, at)) { return true; }
        }
        return false;
    }

    private static Op observed(Kind kind, Item input, int limit, Object result, long start, long end) {
        Op op = new Op(kind, input, limit);
        op.result = result; op.start = start; op.end = end;
        return op;
    }

    @Test
    void checkerAcceptsLegalAndRejectsForbiddenOutcomes() {
        Item a = new Item(0, 1), equal = new Item(0, 2), b = new Item(1, 3);
        State initial = new State(List.of(a), false), tail = new State(List.of(b), false);
        Op drain = observed(Kind.DRAIN, null, 3, new Batch(1, List.of(a)), 1, 8);
        Op insert = observed(Kind.OFFER, b, 0, b, 2, 3);
        Op duplicate = observed(Kind.OFFER, equal, 0, a, 4, 5);
        Op[] overlap = {drain, insert, duplicate};
        // No single atomic drain position explains this legal two-phase history.
        assertTrue(accepts(overlap, initial, 3, tail));
        drain.result = new Batch(2, List.of(a));
        assertFalse(accepts(overlap, initial, 3, tail), "wrong returned count");
        drain.result = new Batch(1, List.of(equal));
        assertFalse(accepts(overlap, initial, 3, tail), "equal but noncanonical target");
        drain.result = new Batch(1, List.of(a));
        assertFalse(accepts(overlap, initial, 3, new State(List.of(), false)), "lost appended item");
        duplicate.result = equal;
        assertFalse(accepts(overlap, initial, 3, tail), "unaccounted replacement");
        duplicate.result = a;
        drain.start = 6;
        assertFalse(accepts(overlap, initial, 3, tail), "ignored real-time order");
        drain.start = 1; drain.end = 2;
        Op replacement = observed(Kind.OFFER, equal, 0, equal, 3, 4);
        assertTrue(accepts(new Op[]{drain, replacement}, initial, 1,
                new State(List.of(equal), false)), "drained key reusable");
        replacement.result = a;
        assertFalse(accepts(new Op[]{drain, replacement}, initial, 1,
                new State(List.of(equal), false)), "stale canonical representative");
        Op all = observed(Kind.DRAIN, null, 3, new Batch(2, List.of(b, a)), 1, 2);
        State pair = new State(List.of(a, b), true), emptyClosed = new State(List.of(), true);
        assertFalse(accepts(new Op[]{all}, pair, 2, emptyClosed), "FIFO reversal");
        all.result = new Batch(2, List.of(a, b));
        assertTrue(accepts(new Op[]{all}, pair, 2, emptyClosed), "drain after close");
        assertFalse(accepts(new Op[]{all}, pair, 2, new State(List.of(), false)), "lost close");
        Op limited = observed(Kind.DRAIN, null, 1, new Batch(2, List.of(a, b)), 1, 2);
        assertFalse(accepts(new Op[]{limited}, pair, 2, emptyClosed), "batch limit exceeded");
        limited.result = new Batch(1, List.of(a));
        assertTrue(accepts(new Op[]{limited}, pair, 2, new State(List.of(b), true)));
        Op fullOffer = observed(Kind.OFFER, b, 0, b, 1, 2);
        assertFalse(accepts(new Op[]{fullOffer}, initial, 1,
                new State(List.of(a, b), false)), "capacity exceeded");
        Op clear = observed(Kind.CLEAR, null, 0, null, 1, 2);
        Op trim = observed(Kind.TRIM, null, 0, null, 3, 4);
        Op emptyDrain = observed(Kind.DRAIN, null, 2, new Batch(0, List.of()), 5, 6);
        assertTrue(accepts(new Op[]{clear, trim, emptyDrain}, pair, 2, emptyClosed));
        emptyDrain.result = new Batch(1, List.of(a));
        assertFalse(accepts(new Op[]{clear, trim, emptyDrain}, pair, 2, emptyClosed),
                "drain resurrected cleared item");
    }
}
