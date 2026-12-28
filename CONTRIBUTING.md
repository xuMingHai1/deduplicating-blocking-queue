# Development

Use JDK 21+ and Maven 3.9+. Run `mvn -B -ntp verify` from the repository root. JUnit tests must run as part of the build; a successful compilation alone is insufficient.

Core code belongs in queue. Thread-pool integration belongs in examples; measurement code belongs in benchmarks. Keep the production queue free of JMH and JUnit dependencies.

The test-only LinkedHashMap and ConcurrentHashMap implementations run alongside the production queue during `verify`. LinkedHashMap uses one lock; ConcurrentHashMap uses separate producer/consumer locks and stores FIFO links inside its value nodes. Both isolate business keys from Map treeification ordering. Shared contracts, deterministic operation replay, and independent history checks are described in [CORRECTNESS_REFERENCE.md](docs/CORRECTNESS_REFERENCE.md); retain the production-specific publication and progress tests as well.

For a correctness fix, add a deterministic failing regression where feasible. For performance changes, record the relevant baseline and candidate under the protocol in [PERFORMANCE.md](docs/PERFORMANCE.md). Keep concise summaries and archive manifests in `docs/baselines/`; keep raw evidence in ignored `work/` archives. Do not edit archived measurements to match a new implementation.

Performance experiments may fail. Report those failures and retain the evidence; do not replace them with a favorable short run. CI checks correctness and packaging, while benchmark runs remain explicit.

After changing benchmark tooling, run `java -jar benchmarks/tools/target/queue-tools.jar validate` after Maven verification. See [validation suites](docs/PERFORMANCE.md#性能工具回归) for individual checks and custom Maven repositories. Keep optional Map comparisons in `benchmarks/experiments/`.

Use the same Maven and Java commands on Windows, Linux and macOS. Keep measurement rules, timeouts and evidence checks in the Java tools. Update the [command table](docs/PERFORMANCE.md#跨平台命令) when adding or renaming an entry point.

Keep temporary experiments in `work/`, raw local runs in `benchmark-runs/` and build outputs in module `target/` directories. Reuse shared runners and fixtures where isolation permits. Copy only the inputs needed to reproduce a trial, including frozen source and JARs. Avoid copying earlier outputs, unrelated tests or caches into each candidate.

At the end of a study, group completed runs by topic under `work/archives/`. Record original relative paths, sizes and SHA-256 hashes. Read back every archive entry and recheck the source before removing any verified working copy. Retain live checkpoints, referenced helpers, signed artifacts and nested Git working trees. Git ignore rules alone do not establish that a file is disposable.

See [project layout](docs/PROJECT_LAYOUT.md) for documentation and the [evidence index](docs/baselines/README.md) for archive availability. Use `java -jar benchmarks/tools/target/queue-tools.jar restore -Experiment ID` for the 87 topics in the original baseline archive. For later archives, follow the instructions in the corresponding manifest or local archive directory.
