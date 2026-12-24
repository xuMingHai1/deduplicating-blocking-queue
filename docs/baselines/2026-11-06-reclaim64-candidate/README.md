# H1 回收阈值隔离候选：正确性准备完成，未采用

> 原始附件已完整校验归档；本页保留历史结论，文中的附件路径属于归档快照。恢复方法见[证据索引](../README.md)。

本次新增修改只在 work/reclaim64-20261106 隔离副本及本证据目录。主工作区源码、暂存区与既有归档未改。
当前 main HEAD 06fdf99e46730b6c70000d0a0c9134b1e18a1c11。定向搜索既有 README 和 work 下 Queue.java 未发现历史64阈值实验/否决记录；这不是对所有压缩历史的穷尽搜索。

candidate 的唯一生产差异：DeduplicatingBlockingQueue.prepareIndex 中 pending >= 32 改为 >= 64。保留空队列 O(k) 回收、环复用强制回收和通知路径。两侧添加相同 RetirementBoundaryTest，覆盖延迟回收的 key 重入及规范身份、48/64边界、分散/全碰撞哈希、容量3/33/65/256共20000次轮转的FIFO与环复用、trimRetired及排空清理。

## 实际观察

| 时点 | size | 原版保留key数 | 候选保留key数 |
| --- | ---: | ---: | ---: |
| 消费48项并重新插入key0 | 53 | 53 | 101 |
| 再消费16项并插入key1 | 38 | 54 | 38 |

两种哈希情景结果相同。批次触发时点不同，因此不能宣称候选每个时刻都保留更多引用。明确风险是候选可能推迟退休引用清理；有限用例通过不证明全部并发历史，更不代表可静默采用这种权衡。该合成用例确认两阈值实际产生不同回收行为，但未测真实Transfer的分支频率或锁成本。

## 验证

显式 Java JAVA_HOME，Microsoft 21.0.12+8-LTS；Maven MAVEN_HOME/bin/mvn.cmd，3.9.16。仅本进程设置JAVA_HOME。
分别执行 mvn -B -ntp -Dmaven.repo.local=work/m2 -f work/reclaim64-20261106/{baseline,candidate}/pom.xml clean verify。两侧exit0、各60项JUnit通过（49核心、11示例），15.033秒/13.665秒，原有历史模型及进展回归均保留。新增2项只在隔离副本，不改变生产测试树。
原版JAR SHA256 AE45A1527F6951E1E83D02D95561960000196B3CB9819D1135FE1C5CADA5446C，与主工作区及上轮冻结JAR相同。
候选JAR SHA256 60463E8AC369561D85ED584B822F64975ED89597FC56A70C5D38D04956EA508E。
源码zip、逐文件哈希、完整构建日志、JAR均在本目录。未运行JMH、未作性能接受，也没有重新执行此前不稳定Control。95%LBQ目标仍未完成。
一次rg使用Windows通配路径报错，已以目录加-g重新执行成功；不影响构建结果。

## 下一项

用独立诊断副本在现有Transfer工作量记录prepareIndex的非空阈值/空队列/环复用触发次数和回收项数，先判断H1机制在真实协议下是否有足够机会。计数不进入本目录的无插桩候选JAR；诊断吞吐不得用于验收。若阈值路径稀少则停止H1，不扫参数；否则仍须新条件下稳定同JAR Control后才进行完整Reference。计数填充/FIFO桶链/JIT拆分仍停止。无需用户当前操作。
