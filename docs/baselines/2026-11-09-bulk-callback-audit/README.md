# Q-COR-08 bulk callback audit — closed, no new test needed

> 原始附件已完整校验归档；本页保留历史结论，文中的附件路径属于归档快照。恢复方法见[证据索引](../README.md)。
Current Java 21 bytecode confirms AbstractCollection.removeAll/retainAll and Collection.removeIf call the queue snapshot iterator, invoke the user callback, then iterator.remove. There is no exception-catching/rollback path. The callback runs after iterator() releases both locks. A callback failure therefore cannot begin removal of that item. Earlier removals remain committed.
Queue iterator.remove calls removeMatching(identity,ticket); this path does not call element equality and rebuilds using cached keys/hashes. notFull.signalAll follows state publication, and finally releases both locks. Captured insertion tickets survive compaction and prevent removal of reinserted identical objects.
Coverage inspected (current source copies included):
- CollectionTest.partialBulkRemovalFailurePreservesFifoAndUnblocksProducer: all three operations, second callback throws original exception, prior head removed, waiting put completes without extra dequeue/notification, FIFO, representative identity and removed key reuse.
- BulkSnapshotTest: all three operations, callback suspended during poll or clear plus identical-object reinsertion; external change completes before callback release; stale insertion remains protected and newly appended elements are outside the snapshot.
- MembershipTest: identity tickets through middle-compaction; equals exception lock release for non-bulk paths.
Conclusion: the proposed exception/state/identity/progress gap is already covered. Do not add duplicate first-callback or adjacent exception tests merely for count. This is a source/bytecode coverage audit, not newly executed regression evidence or full interleaving proof.
Q-COR-01 current Test retains 1500/900 loops and separate DrainHistoryTest exists, matching the completed drain-history evidence. General historical memory was only a lookup lead; current source is authoritative.
Independent finding during JDK audit: inherited Collection.spliterator pairs iterator snapshot with separately sampled collection.size and declares SIZED. See sibling 2026-11-09-spliterator-snapshot for actual reproduction, fix and new full verification.
