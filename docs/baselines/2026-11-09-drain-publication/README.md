# Q-COR-04: drainTo ordinary-field publication

> 原始附件已完整校验归档；本页保留历史结论，文中的附件路径属于归档快照。恢复方法见[证据索引](../README.md)。

Current-source gap: drainTo reads its prefix at state.get (line 550), calls target.add before the batched state.getAndAdd removal (559), then runs afterDequeue. Existing DrainTest and BulkSnapshotTest use record payloads and do not inspect ordinary fields in this callback. Q-COR-01 history evidence and Q-COR-02/03 publication evidence were checked; none executes this observation point.

Publication chain: producer ordinary payload/slot writes precede enqueue state.getAndIncrement; drain's state.get acquires the published prefix before elementAt/add. Batched removal publishes consumed capacity before producer reclamation/reuse. takeLock serializes consumers. Queue locks and atomic state may both convey visibility; this probe does not isolate a single synchronization mechanism.

Added independent DeduplicatingBlockingQueueDrainPublicationTest. transfer runs capacity 1/2/3 with batch limits 1 and capacity+1, 20,000 objects each (120,000 total). Initial fullness is observed through queue.size, ensuring an actual multi-element first batch at capacities 2/3. Subsequent draining overlaps publication/reuse. Callback checks ordinary sequence/value/checksum before removal publication and before joins; result arrays are private to each actor until join. Checks count, bounds, FIFO, canonical identity, final emptiness/capacity. Checker accepts valid values and rejects default, stale, inconsistent value/checksum. Twenty-second deadline per case; cleanup interrupts only its own actors. No external per-item barrier or producer result-array reads by consumer.

Explicit Microsoft Java 21.0.12 and Maven 3.9.16: mvn -B -ntp -Dmaven.repo.local=work/m2 verify, exit 0. 67 tests, zero failures/errors/skips (XML totals). Raw logs, XML, test source and HEAD/JAR/source bindings retained. Core, original 1,500/900 histories, drain history, previous PublicationTest and Git index hashes match before.json. Existing MANIFEST shade overlap warning only.

No core defect found; no production/build changes. Finite execution on this JVM/hardware, not a JMM proof, universal scheduling coverage or performance acceptance. Initial full-batch observation is an extra queue acquire and cannot establish visibility independently of that acquire. Other iterations have no such fullness gate. No JMH/Control, load sampling, Git mutation, remote work, or changes to previous baseline evidence. H1/H2 unadopted; 95% LBQ target remains unmet.

Implementation preparation initially used CRLF-specific slicing on LF source; corrected the new file before compilation. Existing source was untouched. Full new file reviewed; only the focused drain probe and checker remain.

Next executable audit: callback exception boundaries in offer/offerOrGet/insertWaiting (key extraction, hash and equality), compare FactoryTest/MembershipTest/failingProducerHandsOffCapacity to current source. Identify a concrete missing state-integrity or waiter-handoff case before adding tests; close covered cases rather than duplicating them. This does not depend on Control.
