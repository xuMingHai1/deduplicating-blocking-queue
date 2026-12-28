import io.github.xuminghai1.concurrent.DeduplicatingBlockingQueue;

public class QueueCheck {
    record Job(int id, String payload) {}

    public static void main(String[] args) {
        var queue = new DeduplicatingBlockingQueue<Job>(2, Job::id);
        var first = new Job(1, "first");
        var second = new Job(2, "second");
        var retry = new Job(1, "retry");
        if (queue.offerOrGet(first) != first || queue.offerOrGet(retry) != first
                || !queue.offer(second) || queue.poll() != first
                || queue.offerOrGet(retry) != retry || queue.poll() != second
                || queue.poll() != retry || !queue.isEmpty()) {
            throw new AssertionError("Queue contract failed");
        }
        System.out.println("PASS identity, FIFO and readmission");
    }
}
