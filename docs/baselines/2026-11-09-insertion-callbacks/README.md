# Q-COR-05: element insertion callback faults

> 原始附件已完整校验归档；本页保留历史结论，文中的附件路径属于归档快照。恢复方法见[证据索引](../README.md)。

Current source inspected: keyOf/spread run before producer locking; find calls incoming-key equality under putLock; all insertion methods release locks in finally. insertWaiting additionally hands available capacity to another waiter on exit.

Existing FactoryTest exercises lazy result validation and concurrent factory failures, not element hashCode failure. MembershipTest exercises probe equality for contains/remove. failingProducerHandsOffCapacity covers a put waiter failing equality after wakeup.

New InsertionCallbackTest verifies 4 element entry points (offer, offerOrGet, put, timed offer) x 3 faults (extractor, hash, equality) x 2 queue states = 24 cases. Non-full case has a consumed prefix; full case wraps insertion across the ring. It checks exact exception identity, FIFO/canonical identity, capacity, retry of rejected key and retired-key reuse. A separate thread performs bounded producer-lock acquisition before recovery, avoiding same-thread reentrant lock leakage masking. Faults are test-only; no queued key is mutated. No production behavior change or defect found.

Validation: Microsoft Java 21.0.12 and Maven 3.9.16, explicit paths in runtime.txt. mvn -B -ntp -Dmaven.repo.local=work/m2 verify, exit 0. Original core/history test and index hashes unchanged against before.json. Existing drain/publication work belongs to the previous session, not this delivery.

Limits: directed callback fault injection, not exhaustive concurrency or JMM proof. Does not add a condition-wait failure history; existing put handoff regression retained. No performance run or acceptance; 95% LBQ target unmet, H1/H2 unadopted.

Next: compare timed-offer post-await equality-failure handoff against existing TimedTest and put handoff; only add a directed history if uncovered, ensure another waiting producer progresses without an extra dequeue/notification.
