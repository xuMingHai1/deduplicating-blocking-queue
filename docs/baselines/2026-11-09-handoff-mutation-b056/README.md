# Q-COR-06 regression sensitivity verified

> 原始附件已完整校验归档；本页保留历史结论，文中的附件路径属于归档快照。恢复方法见[证据索引](../README.md)。

Control: frozen current reactor sources, Microsoft Java 21.0.12 / Maven 3.9.16. Full clean verify exit 0: core 59 plus examples 11 tests, zero failures/errors/skips. This includes concurrent Q-COR-07's already-written CloseTest; its implementation is not credited to this run.

Mutant: the sole source difference removes insertWaiting finally's waitingProducers/capacity guarded notFull.signal. Targeted clean verify exit 1 with exactly one test error: TimeoutException at TimedTest line 73, second.await(). First producer's exact equality exception assertion passed first (line 71). Thus the healthy waiter remained blocked despite free capacity, with no test rescue signal. Existing finally cleanup completed; no fork timeout or compilation failure.

Commands: explicit Maven path in runtime.txt, -f work/handoff-mutation-20261109-b056/{control,mutant}/pom.xml -B -ntp -Dmaven.repo.local=work/m2 clean verify. Mutant additionally used -Dtest=DeduplicatingBlockingQueueTimedTest#timedOfferEqualityFailureAfterAwaitHandsOffCapacity -Dsurefire.failIfNoSpecifiedTests=false. The expected mutant test failure stops its reactor before JAR packaging; no mutant JAR exists or is claimed.

Verified exactly one source difference between snapshots. Main index, core and TimedTest match before.json. Sources/poms remain in work/handoff-mutation-20261109-b056 and are SHA-bound in source-bindings.json; core/test copies, raw logs, XML reports, mutation diff and control JAR hashes are archived here. No existing baseline rewritten. No main code/build/test edits, Git mutations, performance runs or machine sampling.

Limit: one bounded fault model on this JVM validates detection of this missing handoff, not exhaustive correctness or JMM proof. No production defect found; H1/H2 unadopted and 95% LBQ throughput goal unmet.

Next: Q-MEAS-02, audit QueueTransferBenchmark completed-work counters and summary denominators using current source/raw schema, as recorded by concurrent Q-COR-07. Do not repeat this mutation or grow adjacent tests without a specific new gap.
