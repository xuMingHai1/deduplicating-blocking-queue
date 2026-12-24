# Q-COR-06 timed producer exception handoff

> 原始附件已完整校验归档；本页保留历史结论，文中的附件路径属于归档快照。恢复方法见[证据索引](../README.md)。

Existing failingProducerHandsOffCapacity covers put; TimedTest covered expiration/reacquisition and initial-lock interruption, not equality failure after awaitNanos. InsertionCallbackTest covers immediate failures only.

Added timedOfferEqualityFailureAfterAwaitHandsOffCapacity and a waiter-count overload of lockAfterConditionWait. Two timed offers enter the actual notFull condition in known order. Under putLock, arm the first incoming key's equality failure and poll exactly one head. Assert only the first waiter transfers to the lock queue and the second remains on the condition. Release the lock, verify exact exception identity and successful second admission without another dequeue or test signal. Then verify FIFO identities, capacity, and retry of the rejected key. One-day offers avoid a timeout rescuing the waiter within the five-second assertion bound; cleanup interrupts only test-owned threads.

Source: afterDequeue signals one producer; insertWaiting finally hands free capacity onward after failure. No production change or defect found. Existing 1,500/900 histories and drain histories retained.

Validation: explicit Microsoft Java 21.0.12 / Maven 3.9.16; mvn -B -ntp -Dmaven.repo.local=work/m2 verify exit 0, 69 tests, zero failures/errors/skips. git diff --check passed. Index, core and original history source hashes unchanged versus before.json; original staged and other unstaged changes preserved. Related project chats were idle. Runtime, logs, reports, full new test and incremental diff are included.

Limits: bounded directed execution on this JVM, not exhaustive scheduling/JMM proof. No mutation test performed. No throughput measurement or acceptance; 95% LBQ target remains unmet, H1/H2 unadopted.

Next executable audit: Q-COR-07 compare closeForInsertions with waiting timed/untimed producer regressions. Inspect actual condition-wait and post-transfer close coverage, including rejection and preservation of queued canonical objects; only add a directed regression if a distinct gap exists. Do not repeat this handoff test or performance Control without new cause.
