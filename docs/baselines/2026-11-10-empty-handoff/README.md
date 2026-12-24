# Q-PERF-06 H3：排空跨锁回收是否多数无工作

> 原始附件已完整校验归档；本页保留历史结论，文中的附件路径属于归档快照。恢复方法见[证据索引](../README.md)。

本轮新增机制证据，不修改生产核心，不声称吞吐改善。H3的“多数拿锁后无工作”解释在本次轨迹中被否定，关闭该优化方向；不等于证明每个负载下都无优化空间。

选取历史完整参考 Transfer 8/1：2026-11-04-empty-reclaim 中候选/LBQ=82.24%，冻结核心 FDE0AB62AC0A20EC5CB501C34909894E58A9F5BA5AC2741D039CACFD36C88DA0、JAR AE45A1527F6951E1E83D02D95561960000196B3CB9819D1135FE1C5CADA5446C。当前核心已不同，因此旧比率仅用于选场景，不是当前性能。

## 本次实际结果

实际 QueueTransferBenchmark.setup/producers8/transfer/teardown，8个平台生产者、1个虚拟消费者，capacity4096，64个可复用独立key/生产者，100批/生产者。DEDUP和裸LBQ均实际完成51,200项并正常清空/停止。无吞吐计时、无JMH、无Control/Reference。

| afterDequeue事件 | 次数 |
|---|---:|
| 调用/实际完成出队 | 51200 |
| 排空转换 | 537 |
| 满队列转换 | 0 |
| tryLock失败 | 217 |
| 成功获取putLock | 320 |
| 获取后pending为0 | 4 |
| 获取后已再次非空 | 20 |
| 在此处实际回收的项 | 8893 |

537=217+320；拿锁后无工作仅4/320=1.25%，而此处回收8893/51200=17.37%的出队项。refilled与zeroPending分类允许重叠。插桩只有一个消费者写这些普通long字段，teardown join后读取；reclaimedSequence差值在putLock内取自同一个state快照。插桩改变布局/调度；这些比例仅描述这次有限轨迹，不能推断生产环境频率或CPU占比。

## 源码约束与优化选择

- 当前enqueue和take分别一次共享原子RMW，LBQ的count入/出队也各一次；不能仅凭“AtomicLong”指认多余原子次数。打包state还一起发布逻辑退役序号，不能直接用普通写替代RMW。
- LBQ的空转非空通知也需要消费者锁，故signalNotEmpty并非本实现独有。当前额外成本是排空后tryLock+索引回收；本轨迹多数成功获取确实有工作，直接删除会改变引用释放，不采用。
- 8*64=512<4096，包含各批完成前最多在途量，因此固定Transfer8/1不可能走满容量交接。优化full分支不能解释或改善这一矩阵格；本次零full与此一致。
- offerOrGet/insertWaiting均经prepareIndex/find；本基准真实调用put->insertWaiting。不能把针对offerOrGet重复返回的优化当作此零重复场景收益。unlinkIndex为非空回收链修复，排空快照继续保持已有O(k)清理。
- 此诊断与2026-11-06-reclaim-mechanism不同：旧计数仅prepareIndex，本次观测消费者afterDequeue拿锁及实际pending，未重跑H1/H2或阈值扫描。

下一可执行项H4：默认identity-key队列在enqueue和unlink/reclaim中分别写elements与keys两个引用数组。隔离评估默认构造器共用存储是否可以消除重复引用写入（自定义key构造器保持分离），检查resetArrays、removeMatching重建、find退役保护和槽复用不变量；先确认HotSpot是否已消除重复存储/候选是否新增热分支，再决定候选。保留即时/延迟引用释放边界、快照ticket和空队列O(k)。只交付可评审隔离候选与完整功能验证或实证关闭，不转去相邻测试链。未授权按计数采用优化；性能仍须稳定Control后Reference。

## 验证与重放

Java JAVA_HOME/bin/java.exe，Microsoft21.0.12+8；Maven MAVEN_HOME/bin/mvn.cmd，3.9.16。主工作区 mvn -B -ntp '-Dmaven.repo.local=work/m2' verify exit0，85项零失败/错误。首次未给PowerShell的-D参数加引号，被拆为未知生命周期而失败（未运行测试），保留verify.log；修正调用后的成功日志verify-quoted.log。

输入JAR在verify之前冻结；隔离javac编译当前核心加诊断字段，classpath以classes优先、input-benchmarks.jar其次，因此基准来自冻结JAR、核心来自本次源码。instrumentation.diff明确全部插桩。重放用Java21 javac -cp input-benchmarks.jar -d 新classes目录 DeduplicatingBlockingQueue.java EmptyHandoff.java，再以新classes目录优先运行EmptyHandoff。原始counts.log不覆盖；如重放请选新输出目录。没有修改生产源码或构建配置；Git index/核心保护哈希保持，git diff --check通过。完整JUnit报告及绑定保留；95%LBQ验收仍未完成。
