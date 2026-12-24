# Development

Use JDK 21+ and Maven 3.9+. Run `mvn -B -ntp verify` from the repository root. JUnit tests must run as part of the build; a successful compilation alone is insufficient.

Core code belongs in queue. Thread-pool integration belongs in examples; measurement code belongs in benchmarks. Keep the production queue free of JMH and JUnit dependencies.

The test-only LinkedHashMap and ConcurrentHashMap implementations run alongside the production queue during `verify`. LinkedHashMap uses one lock; ConcurrentHashMap uses separate producer/consumer locks and stores FIFO links inside its value nodes. Both isolate business keys from Map treeification ordering. Shared contracts, deterministic operation replay, and independent history checks are described in [CORRECTNESS_REFERENCE.md](docs/CORRECTNESS_REFERENCE.md); retain the production-specific publication and progress tests as well.

For a correctness fix, add a deterministic failing regression where feasible. For performance changes, record the relevant baseline and candidate under the protocol in [PERFORMANCE.md](docs/PERFORMANCE.md). Keep concise summaries and archive manifests in `docs/baselines/`; keep raw evidence in ignored `work/` archives. Do not edit archived measurements to match a new implementation.

Performance experiments may fail. Report those failures and retain the evidence; do not replace them with a favorable short run. CI checks correctness and packaging, while benchmark runs remain explicit.

See [project layout](docs/PROJECT_LAYOUT.md) for documentation and evidence entry points. Keep temporary experiments in ignored `work/`, raw local benchmark runs in `benchmark-runs/`, and build outputs in module `target/` directories. Preserve active checkpoints and frozen evidence. Before removing completed experiments, create a recovery archive and verify its contents against the original files; do not infer that an ignored file is disposable. The [evidence index](docs/baselines/README.md) documents archive recovery and availability. Avoid committing repeated source snapshots, generated classes, test XML, or whole fixture trees. Reusable validation code belongs in `benchmarks/tests/`; archived inputs can be restored with `scripts/restore-evidence.ps1`.
