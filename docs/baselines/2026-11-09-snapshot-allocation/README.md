# Q-PERF-04: isolated snapshot allocation diagnostic

> 原始附件已完整校验归档；本页保留历史结论，文中的附件路径属于归档快照。恢复方法见[证据索引](../README.md)。

Compared exact prior before.java and current after.java from sized-snapshot evidence, each compiled separately with javac --release 21. SnapshotAllocation uses supported, already-enabled ThreadMXBean current-thread allocation accounting, volatile escaping results and canonical FIFO checks before/after each case. Fixed sizes 0/8/1024, 2,000 warmup + 5,000 measured calls, three rounds, capture and sequential stream.toArray. JVM: Microsoft 21.0.12, -Xms128m -Xmx128m; classpath old/classes then new/classes. No source transformation, third-party dependencies or production edits. Compile/run exit codes all zero.

All rounds retained in old/results.csv and new/results.csv. Median bytes/call (old -> new):

| Size | Capture | stream.toArray |
| --- | --- | --- |
| 0 | 120 -> 56 | 312 -> 152 |
| 8 | 216 -> 88 | 440 -> 216 |
| 1024 | 12408 -> 4152 | 20952 -> 8344 |

First-round small allocation noise is preserved, not discarded. These numbers support lower allocation for these fixed isolated paths. They do not establish throughput, concurrent workload performance, retained heap, GC pauses or >=95% LBQ acceptance. No LBQ comparator is needed for this local mechanism diagnostic; it must not be used as Reference evidence. The three-minute budget was met; no repeated run, Control or parameter search.

Reproduce compilation by copying old.java/new.java separately to a source filename DeduplicatingBlockingQueue.java, compiling each alongside SnapshotAllocation.java into separate class directories, then java -Xms128m -Xmx128m -cp <variant>/classes SnapshotAllocation <variant>. Preserved compiled classes bind the actual diagnostic; JAR hashes bind the separately verified project, not the diagnostic classpath.

Java/Maven explicit paths are in version logs. mvn -B -ntp -Dmaven.repo.local=work/m2 verify exit0: 75 tests, zero failures/errors/skips. Main core, original history tests and index hashes unchanged. Existing baselines untouched. Active related chat was read-only supervision, not a core writer. One bounded process inventory recorded an existing JVM; cumulative CPU is not a load assessment. Timing was not measured or interpreted.

Q-PERF-04 closed. Next Q-COR-12: inspect timed/untimed consumer interruption after condition-to-lock transfer, compare existing ConsumerProgressTest/TimedTest coverage and take/poll signal handoff. Only add a bounded regression if a distinct progress gap exists; otherwise close with source evidence and choose another supported item. No further snapshot allocation run without new evidence.
