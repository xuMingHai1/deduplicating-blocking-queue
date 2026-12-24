# Q-PERF-05 duplicate-return signal audit

> 原始附件已完整校验归档；本页保留历史结论，文中的附件路径属于归档快照。恢复方法见[证据索引](../README.md)。

Scope: offerOrGet(E), offerOrGet(key,factory), and the existing producer waiter lifecycle. Q-COR-01 was already completed: current drain history has 900 trials and checker positive/negative cases; original 1500/900 loops remain. No duplicate test implementation.

Observed Microsoft Java 21.0.12 ConditionObject bytecode (condition-bytecode.txt): signal reads firstWaiter, checks isHeldExclusively, and returns when firstWaiter is null. doSignal is not called in this case. Therefore the proposed outer waitingProducers guard does not avoid queue traversal, unpark, or allocation on the no-waiter path: those operations already do not occur. It could avoid the method/ownership check; bytecode alone cannot quantify that cost or JIT inlining. No measured hotspot supports adding this branch. Close Q-PERF-05 as unsupported for adoption, not as proof of zero possible speedup.

waitingProducers is guarded by putLock and spans await/awaitNanos through reacquisition (decrement in finally). A positive count may include already-transferred waiters; it is not identical to the Condition queue length. Preserve enqueue signalAll for equal-key completion when full, duplicate-return capacity handoff, and exception-exit handoff. Existing Test blocked producer case covers multiple equal/different-key producers; no new concurrency semantics introduced.

Validation: explicit Java and Maven version commands and javap exit 0; versions saved. Main source and git index SHA256 unchanged. No implementation/build changes, so no repeated Maven verify. Historical 79-test pass is not reported as this run's verification. No performance run, CPU sampling, Git write or old-baseline modification. 95% LBQ target remains unmet; H1/H2 unadopted. Related chats were idle/notLoaded; only current automation active.

Next Q-COR-17: inspect find's live-distance check before user equals against existing MembershipTest and retirement coverage. The specific question is whether a same-hash retired key (pending <32, no ring reuse, queue nonempty) can be passed to a user equality callback during a new insertion. First check existing coverage. If absent, use a query whose equals throws only on the retired object, plus a live collision control that must call equals; assert canonical identity, FIFO and key reuse. Do not change key mutability contract or add duplicate tests; close if already covered. This local correctness action does not depend on Control.
