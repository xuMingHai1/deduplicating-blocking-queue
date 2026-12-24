# Q-COR-11 iterator ticket regression sensitivity

> 原始附件已完整校验归档；本页保留历史结论，文中的附件路径属于归档快照。恢复方法见[证据索引](../README.md)。
本次新增：有界隔离变异验证；主源码、测试、构建未改。
覆盖审查：DeduplicatingBlockingQueueTest 391-408已覆盖等值替换、同对象重入、clear重入；MembershipTest.middleRemovalPreservesSnapshotTicketsAcrossCompactionAndReinsertion覆盖压缩保留票据和重入；BulkSnapshotTest覆盖回调期间跨线程消费/clear与重入。因此不新增重复测试。
removeMatching同时比较对象身份和插入票据。隔离mutant唯一修改删除票据比较，保留身份比较；原版完整clean verify通过74项，0失败/错误/跳过。mutant单个MembershipTest在160行失败，expected 3 but was 2，准确捕获旧迭代器误删重新入队的同一对象；不是编译失败或超时。
Java21.0.12 / Maven3.9.16显式路径及本地work/m2仓库。原版完整命令见original-verify.log，变异选择器及参数见XML；exit分别0/1。原1500/900及drain900历史原样保留。before.json所有主源码/测试/index哈希逐项复核相同，git diff --check通过。mutation.diff为唯一源码差异，artifact-hashes.json绑定隔离原版JAR和变异class。
限制：只证明一个故障模型的测试敏感性，不是全交错证明、生产缺陷或吞吐改善；没有性能运行，95%LBQ未完成，H1/H2未采用。既有基线未改，无Git写操作。
下一项Q-PERF-03：当前spliterator为避免实时size与快照错配而使用unknown-size，已知可能增加stream收集分配。审查能否从同一次快照提供精确长度，保持创建时快照/ORDERED/NONNULL/非DISTINCT及迭代器票据契约；先明确分配路径与最小改法，有依据再实现，不以改变size采样或回退实时size解决。仅局部结构收益，不声称队列吞吐提升，不重跑Control。
