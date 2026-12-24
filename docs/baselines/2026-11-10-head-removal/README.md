# 队头 Collection 删除消除重建分配

> 原始附件已完整校验归档；本页保留历史结论，文中的附件路径属于归档快照。恢复方法见[证据索引](../README.md)。

本次新增修改：DeduplicatingBlockingQueue.removeMatching 匹配队头后，持双锁推进 consumer.index、原子发布出队状态、回收该索引项并保持 notFull.signalAll。跳过四个临时数组、全容量 resetArrays 和所有存活项重建；中间删除保持原实现。既有前置 reclaim 已处理旧退役项；新分支回收一次新退役，保持即时释放引用、幸存者票据、canonical identity、关闭和通知语义。非空碰撞链修复仍可能 O(n)，不声称普遍 O(1)。空队列 O(k) 回收保持。

新增 HeadRemovalTest 检查容量1/3/7、多轮环回绕、同hash碰撞、按相等对象删头、同对象重入、旧快照删除不得误删重入和存活项规范身份；现有顺序历史/成员/进展回归一并运行。Java21.0.12、Maven3.9.16，mvn -B -ntp -Dmaven.repo.local=work/m2 verify exit0：85项，零失败/错误。原1500/900及drain900组保留。源码原版/新版、增量diff、XML、完整日志及HEAD/JAR绑定附后；其余保护源码/测试/pom/index保持。

独立原版/候选 javac 产物运行同一 HeadAllocation，ThreadMXBean 计当前线程分配，预热200轮后固定2000轮remove(head)+offer(head)。容量64：2,672,520 -> 1,864 bytes；容量4096：163,952,000 -> 0 bytes。容量64含初始化/JIT等剩余分配，不能精确归因；这是有界机制诊断而非JMH吞吐、Control或Reference。无计时优化结论。固定已存在对象，最终完整FIFO身份核查通过。

Q-COR-22暂缓：该异常边界测试候选不是已复现缺陷；本轮优先实现可验证的核心成本减少，避免继续以外围测试替代产品推进。未修改核心热入队/出队策略，95%LBQ目标仍未完成。未采用H1/H2，无Git写、旧基线覆盖或全局修改。

下一可执行阶段：针对实际参考矩阵的 offer/poll 热路径，先建立当前实现与裸LBQ的操作成本对照（共享原子更新、跨锁通知、索引查找/回收）；复用已有JFR/探测结果，只选择尚未排除且能单独消除的成本形成候选。不得把本次Collection删除优化表述为参考矩阵吞吐提升，也不追加本分支相邻变异或无缺陷异常测试。
