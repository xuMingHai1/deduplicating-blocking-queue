# Q-COR-16 drain batch counter rollover

> 原始附件已完整校验归档；本页保留历史结论，文中的附件路径属于归档快照。恢复方法见[证据索引](../README.md)。

本次新增修改：DeduplicatingBlockingQueueDrainRolloverTest.batchRolloverPreservesRetirementAndCanonicalReentry。原counterRollover只用take；本测试在空且未发布的队列中一致初始化state/reclaimedSequence，在Integer.MAX_VALUE-1与unsigned 0xfffffffe位置执行三项批量drain，分别跨有符号/无符号边界。容量7，初始5/7项，各自显式trim/不trim，共8组合；同哈希元素检验FIFO原身份、剩余容量、保留key规范身份、已移除key新代表、环复用及空队列清理后全部槽再使用。生产代码未改。

Q-COR-01的900组drain历史及检查器正反例已从源码和2026-11-09-drain-history/README.md确认；原1500/900历史保留。无其他活动代码写入者，另一个活动聊天是只读监督。

显式Java21.0.12/Maven3.9.16执行mvn -B -ntp -Dmaven.repo.local=work/m2 verify exit0：79项零失败/错误/跳过，完整日志及XML保留。git diff --check exit0；before.json中所有既有源码、测试及index哈希复核保持。初次PATH未找到java/mvn后使用上述显式安装路径，未修改全局配置。无Git写、性能运行或既有基线改写。

限制：受控内部计数初始化后的有限顺序回归，不能证明数十亿次真实运行或全部并发交错；未发现生产缺陷，不是性能验收。95%LBQ仍未完成，H1/H2未采用。

下一步：针对本测试做单一批量发布故障模型敏感性检查：仅在隔离副本将drainTo的DEQUEUE_DELTA * removed改为DEQUEUE_DELTA（漏记批量），运行原版目标测试及该变异，固定一次、不加相邻测试。要求以FIFO/身份/容量断言检出，保存准确失败而非把超时当通过；主源码不变。验证后关闭Q-COR-16。
