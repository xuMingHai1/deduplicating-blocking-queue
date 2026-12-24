# Q-MEAS-09 real JMH failure fork

> 原始附件已完整校验归档；本页保留历史结论，文中的附件路径属于归档快照。恢复方法见[证据索引](../README.md)。

Added benchmarks/tests/FailureQueueTransferBenchmark.java (producers1 throws a unique marker) and validate-jmh-failure.ps1 (compiles annotated fixture in an isolated JAR copy, runs unchanged launcher, validates failure and comparison rejection). No production code/build changes. Existing synthetic launcher regressions did not execute a real failing JMH fork.

PASS: one real fork, zero warmup, one 200ms iteration, -foe true, 30-second launcher budget. Actual launcher elapsed 1289 ms, native exit 1, failed status/jmh-failed reason; not timeout. Raw jmh.log identifies the generated JMH harness and intentional IllegalStateException. results.json exists but has zero bytes; this is not a partial valid JSON experiment. compare.ps1 rejected the failed manifest before creating comparison output. No Control was launched. Original benchmark JAR unchanged across the fixture.

Java Microsoft 21.0.12 at JAVA_HOME/bin/java.exe. Maven 3.9.16 at MAVEN_HOME/bin/mvn.cmd, process-local JAVA_HOME. Initial ambient Maven version probe failed due to JAVA_HOME, corrected locally without global changes. clean verify before isolated snapshot preparation and final verify after new test tools both succeeded; 79 JUnit tests, zero failures/errors/skips. Commands use -B -ntp -Dmaven.repo.local=work/m2. Standalone fixture compilation and runtime checks are additional to JUnit. Source/index protection: 47 existing files unchanged, diff --check passes. Original 1500/900 and drain900 histories retained. HEAD recorded in head.txt; hashes bind tools, logs, fixture classes and JARs.

Limitations: a deliberate fixture exception, not a real queue failure; no throughput measurement, no partial-valid-JSON case, no exhaustive launcher proof. 95% LBQ remains unmet; H1/H2 remain unadopted. Q-MEAS-09 closed; do not repeat adjacent failure injections without a new defect.

Next Q-PERF-05: inspect offerOrGet duplicate-success notFull.signal path and Java 21 ConditionObject.signal implementation to determine whether a proposed no-waiter fast path would eliminate work or merely duplicate JDK checks. First search existing evidence for this exact hypothesis. Preserve same-key waiter handoff semantics; bound analysis to this path and its existing progress regressions. Close without implementation if redundant/unsupported; only isolate a candidate if an actual removable cost and safe invariant are identified. No Control rerun or throughput claim from source inspection.
