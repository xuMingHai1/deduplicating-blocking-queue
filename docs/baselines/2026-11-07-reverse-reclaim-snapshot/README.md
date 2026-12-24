# H2 snapshot-boundary correctness follow-up

> 原始附件已完整校验归档；本页保留历史结论，文中的附件路径属于归档快照。恢复方法见[证据索引](../README.md)。

This run adds SnapshotReclaimTest.consumersAfterSnapshotRemainOutsideReclaimBoundary only to the isolated baseline and candidate under work/reverse-reclaim-20261107. Production source is unchanged; H2 is not adopted.

The test runs 18 combinations: three hash distributions (all equal, distinct, four buckets), two ring offsets, and 1/16/32 additional dequeues after a 32-dequeue snapshot. The consumed sequence crosses integer wrap. While the test thread holds putLock, separate consumer threads finish both phases; reflection invokes the actual private reclaim method with the earlier snapshot. Assertions cover exact cleared and retained key/element references, reclaim cursor/sequence, indexSlots consistency, fresh-snapshot cleanup, canonical identity, reinsertion and FIFO.

This is a deterministic boundary history, not a stress test of consumer overlap during each unlink instruction, a GC reachability timing test, or a proof of all interleavings. Existing history and progress regressions remain in both builds.

Source review: consumers update consumer index/state, while producers hold putLock for index and reference cleanup. The candidate deletes only the fixed consumedSequence minus reclaimedSequence batch; later dequeues cannot enlarge that batch. No producer can reuse a slot during the batch. Empty-snapshot O(k) clearing remains unchanged. Reverse deletion changes within-batch reference release order; final retained set and boundary match in the tested histories, but identical wall-clock GC retention is not claimed.

Microsoft Java 21.0.12.1, Maven 3.9.16; each isolated variant ran mvn -B -ntp -Dmaven.repo.local=work\m2 clean verify, exit 0, 60 tests (49 core, 11 examples), zero failures/errors. Existing shade MANIFEST.MF overlap warning persists. Rebuilt source and benchmark JAR hashes match the preceding H2 evidence exactly (bindings.json). Baseline HEAD: 06fdf99e46730b6c70000d0a0c9134b1e18a1c11.

No JMH, Control, Reference, throughput gain or performance acceptance this run. No adoption; dispersed-hash overhead remains unmeasured. Next: inspect current measurement conditions against the recorded failed Control; preregister one Control only if there is a concrete new basis, then require stability before any candidate Reference. Do not repeat this completed boundary test without changes or new concerns.
