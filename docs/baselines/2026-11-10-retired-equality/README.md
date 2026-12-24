# Q-COR-17 retired equality regression

> 原始附件已完整校验归档；本页保留历史结论，文中的附件路径属于归档快照。恢复方法见[证据索引](../README.md)。

New lookupSkipsRetainedRetiredKeyButComparesLiveCollision checks the find live-distance guard through offerOrGet. Existing InsertionCallbackTest throws for every comparison and does not distinguish retired versus live arguments. Capacity eight with two entries and one dequeue ensures nonempty, nonfull, below-threshold retirement and no ring reuse. Reflection verifies the retired reference is actually retained before and after lookup; this is an implementation fixture, not a new public retention guarantee. Keys keep stable hash/id; the probe only records calls and injects an exception for a selected identity.

A replacement with the retired key's id must be admitted without comparing the retired object; a live duplicate returns its canonical original. A probe rejecting the live object must propagate the same exception. Exact callback counts distinguish both cases. FIFO, capacity, empty state and key reuse are checked. No production defect found or core change made.

Microsoft Java 21.0.12, Maven 3.9.16: mvn -B -ntp -Dmaven.repo.local=work/m2 verify exit 0, 80 tests, zero failures/errors. Versions, full log, XML, source and HEAD/JAR bindings retained. Pre-existing source and index hashes unchanged; git diff --check passed. Q-COR-01 current drain 900 and original 1500/900 histories retained. No Git write, performance run, or existing evidence changes.

Limit: deterministic sequential regression of a deferred-reclamation state, not full concurrency proof or performance acceptance. 95% LBQ remains unmet. Next bounded sensitivity work: in an isolated snapshot only, evaluate equality before the live-distance guard while preserving the final boolean result. One original target-test control and one mutation must show the retired-argument exception, not timeout. This tests guard ordering specifically; do not broaden to adjacent mutations or change main source.
