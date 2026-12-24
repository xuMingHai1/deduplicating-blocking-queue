# H9 编译观测缺口：旧 JFR 离线核验

本次新增结论：既有 DEDUP 录制的8次Deoptimization均以JDK方法为目标，没有以DeduplicatingBlockingQueue方法为直接目标的事件。两次栈含队列take，但目标分别为ConditionNode.isReleasable与VirtualThread.getAndClearInterrupt，不能将栈包含关系算成队列去优化。LBQ侧也有8次JDK目标事件。此结果不支持用这些事件直接解释队列自身编译不稳定。

实际ActiveSetting确认DEDUP Compilation阈值100ms。DEDUP仅记录HashSet.add一次164.2251ms编译，LBQ无Compilation事件；短编译会被过滤，不能据零核心事件宣称编译稳定。CompilationFailure两侧10/11次，无method字段，不能归因到队列。未将事件计数或持续时间解释为吞吐损失。

## 阶段与适用范围

离线反汇编JMH1.37 JavaFlightRecorderProfiler确认首次MEASUREMENT的beforeIteration启动录制，末次afterIteration停止。因此录制覆盖测量阶段及其前后辅助操作，不能把整个JFR当精确计时区间。旧日志没有逐轮绝对时间戳；晚段中断/Attach Listener事件不能可靠绑定有效测量。按上一轮停止条件，停止该旧记录的精确阶段归因，不用估计时间补结论。

旧录制为2026-11-07主题，历史HEAD06fdf99、AE45 JAR、2x1s预热+3x1s测量；并非当前源码、H9候选或5x1s+5x2s参考协议。原始输入逐文件SHA256记录在work/h9-compilation-20261111/input-hashes.json。没有新性能运行、CPU采样、Control或Reference。

## 验证与修改

仅新增忽略目录中的CompilationAudit.java离线分析器、events.tsv、profiler-bytecode.txt及绑定文件和本摘要。Java21.0.12源模式执行exit0；JFR CLI与javap交叉核对DEDUP事件；Maven3.9.16路径确认。生产源码/index哈希与前轮相同，git diff --check通过。无实现/构建更改，不重复88项历史验证；它不算本轮成果。95%裸LBQ验收未完成，H9仍未采用。

## 下一项（明确观测缺口，不重复旧JFR）

旧记录可回答事件目标，但100ms过滤及缺少计时区间标记无法回答完整核心编译生命周期。下一轮直接补这一缺口：当前原版隔离clean verify并冻结JAR，单次Transfer8/1、DEDUP、零重复、默认编译策略、5x1s预热+5x2s测量、一个fork、120秒上限；LogCompilation保留无JFR持续时间过滤的事件。使用隔离InternalProfiler在fork内写RuntimeMXBean uptime和迭代类型/序号作为边界，与编译日志stamp同一JVM时间基准；边界外不作测量归因。无核心测量期事件则关闭此解释在样本中的支持；有则只登记固定对照，不直接重跑Control，不调预热或编译策略。编译/失效日志或边界不可用即停止，无第二次运行。该诊断服务H9准入，不派生通用字段验证器或外围测试。诊断不能单独解除Control门槛。
