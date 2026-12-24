# Real fork counts diagnostic

> 原始附件已完整校验归档；本页保留历史结论，文中的附件路径属于归档快照。恢复方法见[证据索引](../README.md)。
HEAD: 06fdf99e46730b6c70000d0a0c9134b1e18a1c11. Microsoft Java 21.0.12, Maven 3.9.16. See PLAN.md for preregistered budget; one run, two forks, two threads, one warmup and two measurement iterations (100 ms each). No Control or acceptance run.

New standalone fixture uses a thread-local invocation counter and writes its count at iteration teardown. Six profiler rows match independent per-thread totals multiplied by OperationsPerInvocation=64 exactly. Twelve oracle files cover both threads. PID isolation, callback order, benchmark ID and warmup/measurement tags pass. A copied-output mutation adding 64 to allOps is rejected by the checker. The production profiler and benchmark JAR remained byte-identical.

measuredOps only passes positive/bounds/divisibility checks here; the oracle does NOT independently identify the precise timed region. No actual nanos are available, and these diagnostic scores have no queue performance meaning. >=95% LBQ remains unmet. Real fork lifecycle/allOps stage complete, timed-subset oracle remains a separate gap.

Verification: mvn -B -ntp '-Dmaven.repo.local=work/m2' verify exit 0, 70 tests passed. Fixture compiled with local JMH 1.37 annotation processor, then executed with JMH Main using -bm thrpt -t 2 -f 2 -wi 1 -i 2 -w 100ms -r 100ms -to 10s -foe true. Full raw log includes runtime and parameters. Validation: benchmarks/tests/validate-counts-fork.ps1 -Directory work/counts-fork-20261109/output. No core or build configuration changes. Existing staging and prior evidence preserved.

Next: inspect generated throughput stub boundaries to determine an independent measuredOps oracle with bounded instrumentation in an isolated diagnostic only; if impossible without changing what is measured, explicitly retain the limit and close exporter scope at exact JMH metadata rather than actual-time provenance. Do not repeat these allOps forks without a new question.
