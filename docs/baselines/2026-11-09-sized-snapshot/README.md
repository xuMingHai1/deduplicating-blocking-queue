# Q-PERF-03: sized element snapshot

> 原始附件已完整校验归档；本页保留历史结论，文中的附件路径属于归档快照。恢复方法见[证据索引](../README.md)。

本次新增修改：spliterator()在fullyLock区间读取state并复制同一FIFO数组，使用JDK数组spliterator得到SIZED/SUBSIZED。没有单独采样live size，创建时快照/原对象/ORDERED/NONNULL/非DISTINCT保留；iterator及删除票据算法不变。相比原实现去掉long[n]票据数组与迭代器对象；Nodes.builder(long,...)字节码显示已知非负长度进入FixedNodeBuilder，未知长度进入spined builder。这里只证实分配路径变化，未量化分配量或吞吐。

SpliteratorTest新增空/部分/满、环复用、先advance后递归split，核对每个分支准确剩余长度、长度守恒、FIFO和身份。原并发writer+stream.toArray 10,000次及不同key相等元素distinct回归保留。Java21.0.12/Maven3.9.16完整verify exit0，75项零失败/错误/跳过；原1500/900与drain900源码和index哈希保持，diff --check通过。相关同项目聊天无活动写入者。原版本和修改后核心、XML、日志、JDK字节码、HEAD及JAR哈希均随附。

风险/限制：SIZED允许JDK对count等终端操作省略遍历，因此不能依赖peek副作用执行；这是标准流优化行为。队列插入/删除热路径未改。本轮无JMH/Control/CPU采样/Git写操作，H1/H2未采用，95%LBQ未完成。已有基线逐字保留。

下一工作单元：Q-PERF-04，若继续评估本改动收益，预登记隔离旧/新同内容快照的分配诊断，优先用本地JDK ThreadMXBean线程分配字节，仅验证票据数组与流收集分配差异；固定空/小/大三个长度及调用预算，检查支持性和结果内容，明确不是吞吐验收。不重复Control或顺序历史。
