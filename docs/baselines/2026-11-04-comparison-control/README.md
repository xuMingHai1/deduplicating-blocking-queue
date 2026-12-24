# 2026-11-04：同 JAR 对照与可复用比较工具

> 原始附件已完整校验归档；本页保留历史结论，文中的附件路径属于归档快照。恢复方法见[证据索引](../README.md)。

本次交付是基准比较与校验工具。JIT 拆分实验未证明吞吐收益，已撤回；队列继续保留上一轮空队列 O(k) 索引回收路径。完整参考矩阵的 LBQ 95% 目标仍未达到，本次没有重新执行完整矩阵。

## 同一产物对照的实际结果

Transfer 8 个平台生产者、1 个虚拟消费者，零重复，容量 4096，每生产者 64 项在途；统计完成的元素传输。每个独立 JVM 使用 512 MiB 堆、JMH 1.37、5×1 秒预热和 5×2 秒测量，开启 GC profiler。

运行顺序为 `priorA → dispatch → priorB → LBQ → LBQ → priorB → dispatch → priorA`。`priorA`、`priorB` 使用字节完全相同的上一轮 JAR，`dispatch` 为本次未采用的拆分实验，LBQ 来自上一轮 JAR。

| 标签 | 两个独立 JVM 的均值（完成元素/秒） | 合并均值（完成元素/秒） |
|---|---|---:|
| priorA | 4,351,349；3,793,210 | 4,072,280 |
| priorB | 4,719,527；5,368,906 | 5,044,217 |
| dispatch | 4,756,556；3,911,317 | 4,333,936 |
| LBQ | 5,600,659；5,443,168 | 5,521,914 |

- 同一 JAR 的 A/B 均值比 **80.73%**，即 A 比 B 低约 19.27%。
- 拆分候选/合并 priorA、priorB 为 **95.08%**，候选/LBQ 为 **78.49%**；合并 prior/LBQ 为 **82.55%**。
- 这些是本次点估计。只有每标签两个 JVM，未建立比值的置信下界；约 19% 的差异也不是通用噪声上限或下限。
- 当前数据不足以判断 5% 左右的改动收益，更不能把历史 9–13% 的下降仅归因于代码。CPU 调度、JIT 和其他环境因素的贡献尚未分离，不声称已定位根因。

原始 JSON、每 fork 的 JMH 区间、日志和源码绑定在 `raw-measurements.zip` 的 `benchmark-runs/reclaim-dispatch-control/`。`control-summary.json` 是当时诊断脚本的汇总；其中合并采样计算的 `error999` 不是独立 fork 比值区间，不用于验收。

运行环境为 Microsoft OpenJDK 21.0.12+8-LTS、Windows NT 10.0.26300.0，16 个逻辑处理器，`Intel64 Family 6 Model 154 Stepping 3, GenuineIntel`。本次没有改变系统电源/亲和性/全局 Java 设置；这些条件不构成受控专用性能环境。

## JIT 假设及处理

检查了 `reclaim(long)` 的内联：原始导入版为 63 字节，上一轮含空队列路径版本为 147 字节，相关调用点都有 `too big` 记录。实验拆成 25 字节入口，以及 74 字节 `reclaimEmpty`、57 字节 `reclaimNonEmpty`；日志显示入口和后续热编译的辅助方法确实内联。

内联变化未转化为本次可以确认的吞吐收益，因此未采用。三个 `PrintInlining` 诊断目录及字节码转储随归档保留；开启诊断输出的吞吐不与正常测量拼接。实验代码保留在 `ReclaimDispatchDeduplicatingBlockingQueue.java`，仅供复查。

源码恢复后发现普通 `verify` 仍复用了实验版 JAR，原因是恢复的源码时间戳早于增量构建产物。最终使用 `clean verify` 重新编译，20 个测试成功，最终 JAR 哈希恢复到上一轮保留版本。`incremental-verify-stale-artifact.log` 只保存该次增量构建过程，不能作为恢复后代码的验证；最终有效日志为 `final-clean-verify.log`。

## 本次新增修改

- `benchmarks/compare.ps1`：验证两份 JAR 与各自成功的 `run.ps1` 清单，复制固定产物后交错运行；提供 Reference、Control、Drain 三种模式，保存每次运行参数、原始输出哈希、成功/失败状态。各模式均支持明确标为非性能证据的 Smoke。
- `benchmarks/summarize-comparison.ps1`：拒绝不完整运行、绑定不一致、被修改的结果和不匹配的线程/时长/工作量；逐 fork 保留均值、区间与采样，支持目录移动后校验，拒绝覆盖既有汇总。`performanceAcceptance` 始终为 `not-assessed`。
- `README.md`、`ROADMAP.md`、`docs/PERFORMANCE.md`：加入复现命令、实验结论和下一步条件。此前归档未改写。
- 本次最终没有新增核心类、方法或线程池行为变化。上一轮空队列回收及其正确性测试仍保留，不能把本次工具交付说成新的队列吞吐提升。

新工具完整 Reference 计划为 12 组合 × 6 次运行（每实现两个独立 JVM）；Control 为单个 8/1 组合 × 8 次；Drain 为两种哈希 × 6 次。此次实际使用新入口完成的是 **三种 Smoke 模式，共 20 次短运行**，用于工具验证，不是完整参考测量。上文较长的 8 次对照来自归档的 `run-dispatch-study.ps1`，发生在可复用入口开发之前。

## 验证

- `mvn -B -ntp clean verify`（指定本地工作区 Maven 缓存）成功：11 个队列测试、9 个线程池测试，零失败/错误/跳过；各模块及 JMH 打包成功。
- 三种 Smoke 的最终汇总均通过，见各目录 `summary-final.json`；Smoke 期间部分操作与构建重叠，数值不得用于性能判断。
- `validation.json`：8 项失败处理检查通过，涵盖拒绝覆盖、原始结果修改、部分运行、缺失结果哈希、快照 JAR 修改、输入绑定错误、真实 JMH 启动失败及失败运行不能汇总。
- `settings-validation.json`：迁移目录及逐 fork 分组通过；错误线程数、测量时长、基准名、消费者参数均被拒绝。修改只发生在测试副本，并重算其结果哈希以单独验证参数检查。
- SHA256 检查确认最终核心源码与保留版本一致、最终 JAR 与保留 JAR 一致，已有两个 SHA256SUMS 归档的全部 34 项内容未变。

没有实测强制杀进程或运行期间替换输入 JAR；中断场景使用 `running`/未完成清单检查，固定副本通过调用路径及哈希验证。源码清单只是构建时的绑定记录，不是可抵御整套清单同时伪造的签名证明。

## 产物与源码绑定

所有实验基于 Git HEAD `0d79829b3ef6e8cdb0066e7469261feb7dec97df` 加本地未提交改动；HEAD 本身不能代表被测源码。

| 产物 | SHA256 |
|---|---|
| 保留核心源码 | `FDE0AB62AC0A20EC5CB501C34909894E58A9F5BA5AC2741D039CACFD36C88DA0` |
| 保留/最终 JAR（empty-reclaim） | `AE45A1527F6951E1E83D02D95561960000196B3CB9819D1135FE1C5CADA5446C` |
| 实验核心源码（dispatch） | `6E71B2C29EB5F1D6B90853C9DB3873F6A9AA31E8B36E4A4E07E40F24E02BF5B4` |
| 实验 JAR（dispatch） | `0616CF8EA5AAEDB1E25067966EA9ED880C3C46AC8214D9E136C57DE1D5785134` |
| 导入版 JAR（original，JIT 对照） | `E40672B87DE8078C204F28829DA1C786B4F5F541BB446D4C3C7BFB6BB52BEF30` |

`source.zip` 保存最终源码和工具；将其中核心文件替换为实验快照即可检查 dispatch 版本。两版本 Java/POM 哈希均与各自测量清单核对。`original-source.zip` 是上一归档的原样副本。所有三个被测 JAR 只各保存一份于 `tested-jars.zip`，由 `artifact-bindings.json` 记录哈希。

`raw-measurements.zip` 包含 JIT、长对照、三种 Smoke 的原始文件以及真实失败运行；不含临时锁文件或重复 JAR。解压后若需对 Smoke 重新汇总，应按其 `comparison.json` 的输入哈希，把 `tested-jars.zip` 中相应产物复制回该目录的 `artifacts/baseline.jar` 和 `artifacts/candidate.jar`，保留已归档的两个源清单，再使用新 `OutputFile` 调用汇总器。清单内历史绝对路径原样保留，汇总器读取本地相对布局。

SHA256SUMS.json 覆盖本目录除自身外的全部文件。下一步是在空闲且记录条件的机器上检查同 JAR 控制组；确认测量能支持目标精度后再复核完整矩阵。现有数据仍不支持通用吞吐保证或发布性能结论。
