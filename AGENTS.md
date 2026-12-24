# Scope

Work only on the general-purpose Java deduplicating blocking queue, its correctness, benchmarks, and small integration examples. The user's current instructions take precedence.

# Required behavior

- Preserve bounded FIFO dequeue order and queued-only equals/hashCode deduplication.
- Preserve canonical object identity; the example pool must return the exact same queued Future.
- Keep the core independent of Runnable, Future, virtual-worker policy, and third-party runtime dependencies.
- Key extraction is optional; document the difference between key equality and Collection element equality.
- Do not silently change duplicate, cancellation, interruption, shutdown, or retention semantics for speed.

# Verification

- Run `mvn -B -ntp verify` after implementation or build changes.
- Concurrency changes need relevant regression coverage; retain the sequential-history model and progress tests.
- Compare with bare JDK LinkedBlockingQueue. Keep zero-duplicate cases and report completed work.
- Treat throughput >= 95% of LBQ in the documented reference matrix as an unmet target until justified by measurements.
- Bind performance results to source/commit/JAR, JVM, parameters, and raw measurements. Keep diagnostic runs separate from acceptance evidence.
- Keep raw evidence immutable. Under the user's approved repository cleanup, `docs/baselines/` contains concise summaries, indexes, and archive manifests only; store raw sources, JARs/classes, reports, logs, and measurements in ignored `work/` evidence archives. Verify archive contents before removing working copies. Do not restore raw attachments to Git or change historical measurements to match new code.
- Do not claim all-load performance guarantees or call functional tests performance acceptance.

# Delivery

Keep each change focused. Explain changed classes/methods, behavior, tests, limitations, and remaining performance gaps. Do not publish a release, change visibility, or select an open-source license without user authorization.
