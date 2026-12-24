# Consumer re-wait after invalidated notification

> 原始附件已完整校验归档；本页保留历史结论，文中的附件路径属于归档快照。恢复方法见[证据索引](../README.md)。

Q-COR-12 closed by source audit: ConsumerProgressTest already covers interruption before/after condition transfer for take and timed poll. Existing 2026-11-05-consumer-progress evidence also contains signal-deletion mutations; no repetition needed.

Q-COR-13 adds clearedSignalRecipientWaitsAgainForLaterInsertion. Under putLock then takeLock, insert one element, observe consumer transfer, then clear before reacquisition. After release, observe the consumer actually re-enter notEmpty, then insert a distinct equal-key object. Require exact replacement identity, no interrupt, empty final queue, restored capacity and reuse of the removed key. Both take and timed poll use bounded test completion and finally cleanup. No production changes; no defect found.

This differs from nonblocking sequential histories and interruption handoff: a delivered notification loses its predicate before lock reacquisition. Existing tests lacked this directed re-wait history. The regression checks observable waiting and outcomes, not an assumed wakeup delay.

Java 21.0.12 and Maven 3.9.16 explicit paths are recorded in version logs. mvn -B -ntp -Dmaven.repo.local=work/m2 verify: exit 0, 76 tests, zero failures/errors/skips. Original 1500/900 histories and drain900 retained. Core/index/history hashes unchanged. change.diff is the entire current-turn test change; before.java/after.java preserve exact inputs. Existing staged/unstaged work retained. No Git mutation, JMH, environment sampling or old baseline rewrite.

Limits: two directed histories, not formal proof or performance acceptance. No new mutation run. LBQ 95% remains unmet; H1/H2 unadopted.

Next Q-COR-13 sensitivity: in isolated sources only, replace the empty predicate while with if separately in take and timed poll, run this exact regression and require failure to observe re-wait; preserve raw failures and check no main files changed. Bound to two mutants and one original targeted control, no performance experiment or adjacent test expansion.
