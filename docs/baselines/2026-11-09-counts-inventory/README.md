# Q-MEAS-04: reject mixed diagnostic output directories

> 原始附件已完整校验归档；本页保留历史结论，文中的附件路径属于归档快照。恢复方法见[证据索引](../README.md)。

2026-11-09. This run reproduced an actual validator omission: the previous checker accepts the original two-fork output plus a foreign-PID oracle file (before-orphan-accepted.log). The added file is silently ignored because only per-count-file PID globs are read.

New changes: validate-counts-fork.ps1 now checks the complete immediate directory inventory, requires the producer's PID/UUID filename format, rejects nested directories/unknown entries, and rejects oracle PIDs without a matching counts file. Existing exact benchmark ID, thread count, operations-per-invocation and iteration checks remain. validate-counts-inventory.ps1 copies existing evidence into a new directory and exercises six independent negative cases, checking rejection reasons. Original six rows still pass; foreign PID, extra counts, extra oracle, unknown file, subdirectory and wrong benchmark ID are rejected.

Verification: Microsoft Java 21.0.12 / Maven 3.9.16, explicit paths in bindings.txt; mvn -B -ntp '-Dmaven.repo.local=work/m2' verify exit 0, 70 tests with no failures/errors. Standalone PowerShell regression passed; git diff --check passed. No core/profiler/hot-loop/build changes, Git writes, JMH runs or old-baseline modifications. Index hash unchanged. Raw logs, copied checker/fixture, case archive and source/JAR hashes included.

Scope: this is a fixed, parameter-free synthetic fixture checker, not a general acceptance importer. PID/UUID inventory checks do not authenticate provenance or detect replacement of a complete self-consistent run. measuredOps remains JMH metadata without an independent timed-region oracle; actual nanos are unavailable. >=95% LBQ remains unmet.

Next executable review: check TSV schema and per-file row cardinality against Files.writeString output; use copied-output malformed-header/extra-row cases to decide whether a separate parser-integrity gap exists. No need to rerun JMH or repeat this inventory diagnosis.
