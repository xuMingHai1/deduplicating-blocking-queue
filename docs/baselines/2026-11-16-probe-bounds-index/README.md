# 主体架构与完整去重索引候选

本次新增修改，2026-11-16。用户请求“确定好主体架构并验证可行性”。主体确定为预分配环形 FIFO、生产者独占去重索引、双锁和 packed AtomicLong 发布协议。完整设计和线性化/内存发布/进展说明见 [ARCHITECTURE.md](../../ARCHITECTURE.md)。

后续新增：用户再次要求证明性能是否满足，已另行完成完整候选/LBQ的12格96JVM验证，见[性能结论](../2026-11-16-performance-verdict/README.md)。本页保留准备和原版Control阶段的原始结论；“候选未测”仅指本页所述Control阶段，不能用作整个任务的最新状态。

## 当前决定

保留主体并发结构。本次仅实现一个完整语义的索引候选：每个 home 桶记录探测范围和已登记计数，使非空退休批次逐项直接清除桶，不再后移修复探测链。与前轮取消去重的 NO_HASH 消融不同，本候选保留全部去重、FIFO、原对象/Future身份、中断、关闭和引用清理约束。当前尚未采用，主源码保持原索引。

**功能验证已通过；同JAR Control失败，新索引不采用，95% LBQ性能可行性仍未证实。** 用户已确认本机测量窗口，8/8 JVM完成，用时128.601秒；按预登记规则停止，不运行Reference。本轮尚未交付性能改善。

## 本次新增测量结果

2026-11-16用户回复“现在可以，继续测量”。测前655项准备证据哈希全部复核一致。Transfer8/1、容量4096、零重复、固定Java21/512MiB、5×1秒预热/5×2秒测量，实际参数及协议校验通过。所有DEDUP标签（包括名为candidate的标签）均使用同一原版JAR，**没有测量新索引候选**。

| 重复性指标 | 结果 | 门槛 | 判定 |
|---|---:|---:|---|
| 六个同JAR DEDUP fork spread | 61.84449% | ≤10% | 失败 |
| 原版A/B均值比 | 92.43009% | 95–105% | 失败 |
| 两个LBQ fork spread | 6.17605% | ≤10% | 通过 |

按运行顺序，六个原版fork为5.397951、5.397365、5.468981、4.026963、3.544398、3.379158百万完成元素/秒；中间两个LBQ fork为5.893414和5.550606百万。数据说明本次重复性不足，不能用于可靠的新旧索引比较。波动原因未知，不能直接归为后台负载、锁、JIT或机器问题；也不能判定未测候选无效。吞吐已经按完成元素归一化，不再乘64或线程数；没有独立精确完成总数。

本次准备1/1、Control1/1、Reference0/1，阶段NEEDS_DECISION。保留主体结构作为实现路线，但不能将其认定为满足95%目标的交付方案。停止本机重复尝试和新诊断链；若继续性能验收，推荐将已冻结输入带到独立测量环境，在记录新条件和新预算后先Control再Reference。更换环境只是下一步验证路径，不保证解决波动。

## 本次实现和验证

隔离候选的 `DeduplicatingBlockingQueue` 新增 `homeRanges` 和 `linkIndex`，调整 `find`、`unlinkIndex`、空队列 `reclaim`、`enqueue`、中间 `removeMatching` 重建及 `resetArrays`。查找跨越完整记录范围内的空洞，找到原代表后返回；插入维护范围和计数；删除只清自己的桶，最后一条删除时重置该 home 的范围。所有新字段仍只由 putLock 保护，消费者和原子发布路径没有新增操作。源码差异为 `work/architecture-decision-20261116/candidate.diff`。

新增三项 `DeduplicatingBlockingQueueIndexDeletionTest`，原版/候选使用同一份测试：

- 部分出队与 trim 后，碰撞链留下空洞；检查空洞后的重复身份、新键复用、索引和环形回绕，hash0/74各20轮。
- 容量3/7/16/65 × 4个固定种子 × 4,000步，共64,000步与 LinkedHashMap FIFO 身份模型对照，覆盖混合散列/全碰撞、满队列、poll、remove重建、trim和clear。
- 100轮，每轮4个生产者同时提交相等新键，须返回同一对象，且原有碰撞存活项保持FIFO。

两份独立快照均执行 Java21 的 `mvn -B -ntp -Dmaven.repo.local=.../work/m2 clean verify`，各 **88项测试、0失败、0错误、0跳过**。包含既有并发短历史模型、进展、中断、关闭、发布、drain和线程池身份/取消测试。新测试验证特定故障边界，不是完整并发证明。

两份真实 run.ps1 Smoke 均覆盖 Pool/Transfer × DEDUP/LBQ 四项，固定512MiB，exit0；只用于检查可运行性和冻结JAR绑定，不作性能证据。输入100个文件的哈希见 `frozen-inputs.json`。

## 性能与停止条件

测量前协议见 `work/architecture-decision-20261116/PLAN.md`。一次同JAR Control（Transfer8/1，8JVM），六个DEDUP fork spread≤10%、A/B为95–105%、LBQ两fork spread≤10%才进入一次完整 Reference：Pool/Transfer × 生产者1/8/32 × 消费者1/8，共12格/72JVM，固定原交错顺序与预热/测量参数。每阶段最多1200秒，无重试、删格或追逐最好结果。

Reference逐格报告原版、候选、LBQ均值、fork波动与观测配对范围；稳定性失败不作排名，观测范围不冒充置信区间。所有格子至少达到95%点估计只是必要条件；现有两fork不能证明一般5%非劣性。标准JSON提供完成工作吞吐，未提供独立精确整数完成总数，不用速率乘名义时长伪造计数。

**风险：**容量4096增加约64KiB索引元数据。长期碰撞组可能保留较大探测范围、增加查找成本；删除变快不保证整体变快，也不保证任意负载达到LBQ95%。

## 绑定和续办

HEAD `3b0e6d80e72de3fece3544536f474e31760bf698`，Microsoft JDK21.0.12+8-LTS，Maven3.9.16。所有源码、JAR、测试XML、原始构建/Smoke日志保留在 ignored `work/architecture-decision-20261116/`，未覆盖历史证据。

本次已停止：`control-gate.json`为pass=false，禁止从本轮进入Reference或重跑Control。候选尚未进入主模块，没有Git/远端写入，自动任务保持暂停；H10原有预算不重置。最新决定见原始目录内 `DECISION.md`；准备时的 `HANDOFF.md` 保持原文作为历史，不再是当前待执行状态。逐文件绑定见本目录 `archive-manifest.json`。
