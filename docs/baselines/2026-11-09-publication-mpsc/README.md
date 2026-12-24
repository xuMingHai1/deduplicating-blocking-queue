# Q-COR-03: MPSC ordinary payload publication

> 原始附件已完整校验归档；本页保留历史结论，文中的附件路径属于归档快照。恢复方法见[证据索引](../README.md)。

New coverage: PublicationTest.transferMultipleProducers uses two producer actors and one consumer, capacities 1/2/3, 20,000 unique objects per producer per capacity (120,000 total). Ordinary sequence/value/checksum fields are written after construction in the publishing actor. Consumer checks values and per-producer order before joining; sent/received arrays are inspected by the parent only after joins. No per-item external publication barrier. Keys partition producers, so there is no legal duplicate suppression to confuse exactly-once expectations. No fixed global producer order is assumed.

record checker accepts an interleaving and rejects repeated items, skipped/reordered sequence, default payload and unknown producer. Existing checksum/value negative cases remain. Canonical identity, final empty state and full remaining capacity are checked. Each capacity has a 20-second actor deadline; cleanup interrupts only actors created here.

Validation: Microsoft Java 21.0.12, Maven 3.9.16; mvn -B -ntp -Dmaven.repo.local=work/m2 verify exit 0, 54 core + 11 example tests, no failures/errors/skips. Original 1,500/900 histories and drain 900 retained. Core, original history tests and Git index hashes unchanged from before.json. change.diff is this run's complete test delta. Existing staged/unstaged changes preserved.

Limitations: bounded execution on one Windows/JVM; not a JMM proof, scheduler fairness guarantee, global ordering proof or performance acceptance. Queue locks/notifications can also transmit visibility, so results cannot isolate state as the sole publication edge. H1/H2 unadopted; 95% LBQ target unmet. No performance run or CPU sampling.

Next actionable review: drainTo has a separate batch read/removal path; existing DrainTest uses record Element. Compare its publication edge and bulk snapshot tests with ordinary-payload coverage, then add a bounded bulk-consumer probe only if the gap remains. Do not repeat completed offer/poll probes or Control.
