# Q-COR-14: array conversion contracts

> 原始附件已完整校验归档；本页保留历史结论，文中的附件路径属于归档快照。恢复方法见[证据索引](../README.md)。

本次仅新增 DeduplicatingBlockingQueueArrayTest 的两个契约回归。见测试副本和 results.json：完整 verify 78项通过。无生产修复。

AbstractCollection 字节码显示：初始 size 只是分配估计；iterator 提前结束时缩短/写null，超出估计时 finishToArray 扩容。当前队列 iterator 加锁捕获单一元素快照，故输出应为某个捕获时刻的 FIFO 原对象序列。

并发oracle由唯一写者重复 clear 和按固定顺序插入8个原对象构造：每个可见状态均是相同原对象序列的前缀，不依赖私有实现。四种转换各10,000次；未强制或统计size/iterator间隙命中，不能宣称全交错覆盖。顺序回归还验证数组复用、隔离、尾null和类型失败不消费队列。

Java/Maven显式路径见版本文件，verify.log保留完整输出。before.json中的index、核心及两历史测试哈希在完成后逐一复核保持。HEAD为06fdf99e46730b6c70000d0a0c9134b1e18a1c11，工作树既有改动保留。没有性能实验，95%LBQ目标未完成。
