# Q-COR-10 ordinary-field MPMC publication

> 原始附件已完整校验归档；本页保留历史结论，文中的附件路径属于归档快照。恢复方法见[证据索引](../README.md)。
本次新增修改：独立 MpmcPublicationTest.transfer，2 producers / 2 consumers，capacities 1/2/3，每场40,000对象，总120,000。生产线程构造后写普通value/checksum；消费线程poll后立即检查，join后验证私有记录的恰好一次、原对象身份及空队列/容量。不使用逐项外部屏障，不以跨消费者返回顺序推断FIFO。固定每消费者20,000次，20秒场景deadline及中断清理。
源码依据：poll以takeLock串行取出并读取state；旧PublicationTest仅SPSC/MPSC普通字段，旧MPMC压力Item为record。新增探针针对多消费者读者间锁传递及环复用，不修改核心。
检查器接受合法消费者分区；拒绝重复、缺失、等值不同对象、默认字段、越界key和不一致checksum。完整verify exit0：74 tests，0 failures/errors/skips；Java21.0.12/Maven3.9.16路径见versions.log。原1500/900及drain900历史保留，before.json对应index/core/history哈希复核不变。git diff --check通过。完整日志、XML及源码/JAR绑定见本目录。
限制：调度非确定，未保证每次经历所有竞争，不是JMM证明；无生产缺陷发现，不是吞吐证据或95%LBQ验收。无Control/Reference、Git写入或旧基线修改。H1/H2未采用。
下一项Q-COR-11：审查iterator.remove的票据匹配与同key删除后重入场景，对照CollectionTest/BulkSnapshotTest已有覆盖；只在明确缺口时新增有限指定交错，不重复发布压力探针。
