# 2026-11-05：比较矩阵完整性校验

> 原始附件已完整校验归档；本页保留历史结论，文中的附件路径属于归档快照。恢复方法见[证据索引](../README.md)。

本轮修复比较汇总器信任输入清单自报矩阵的问题。旧版可把仅含 Pool-1-1、6 次运行的 Reference 合成数据汇总为完整结果；固定 Reference 应有 12 个组合、72 次独立 JVM 运行。复现输出仍为 not-assessed，并不是旧工具已授予性能验收。

## 本次新增修改

- `benchmarks/tools/Get-ComparisonProtocol.ps1`：提供固定 Reference/Control/Drain 及 Smoke 的矩阵、顺序、参数和迭代配置。
- `compare.ps1`：使用共享协议生成原有工作量，记录协议 SHA256，规范化 CLI 的 Study 大小写；本轮未改变测量时长或预算。
- `summarize-comparison.ps1`：先匹配固定协议，再按固定协议遍历。拒绝删减、重复、调序、改名、未知模式或参数漂移；校验每次运行模式、完整 JMH 基准名和实际参数集合。兼容旧版小写 study，输出标准名称；继续保留逐 fork 数据且永远不自动判定性能验收。
- `tests/validate-comparison.ps1`：独立合成 fixture，不导入生产协议；覆盖正常完整/Smoke、错误矩阵、模式和 JMH 配置、旧大小写以及输出保护。
- `docs/PERFORMANCE.md`：说明固定协议与测试入口。

队列和线程池源码没有修改。上一轮的总预算 helper/tests 保持原样；本目录 diff 相对 HEAD，因此含上轮尚未提交的预算改动，不能全部归为本次新增。完整当前源码在 source.zip，逐文件哈希见 source-hashes.json。

## 实际验证

环境：Microsoft OpenJDK 21.0.12+8-LTS、Maven 3.9.16、PowerShell 7.6.5、Windows；精确工具路径见 bindings.json。

1. 旧版复现：仅一组/6 run 的 Reference fixture 被旧汇总器接受；reproduce-legacy.zip 和 legacy-reproduction.json 保留原始输入、输出及旧脚本 SHA256。全部明确标记 synthetic，未运行 JMH。
2. 最终协议回归：`benchmarks/tests/validate-comparison.ps1 -ResultDirectory work/maintenance-20261105-coverage/validation-final`，35 项 PASS（7 个接受、28 个拒绝）。Control Smoke 即使同步修改所有 kind 标记也因真实采样覆盖不足被拒绝。validation-final.zip 保留所有输入及逐项结果/异常日志；protocol-validation.json 绑定最终汇总器哈希。
3. `mvn -B -ntp -Dmaven.repo.local=work/m2 verify`：20 项 JUnit 测试通过，构建成功；没有 Java/构建源码改动，JAR 哈希与既有 clean 构建保持一致。
4. `benchmarks/tests/validate-budget.ps1 -JavaExecutable <上述Java路径> -ResultDirectory work/maintenance-20261105-coverage/budget-regression`：10 项真实子进程故障回归通过；原始输出和失败清单在 budget-regression.zip。
5. 一次真实 `compare.ps1 -Study reference -Smoke -MaxDurationSeconds 180`：6 run 全部完成，输出 Study=Reference，kind=smoke-not-performance-evidence，performanceAcceptance=not-assessed。基线与候选均使用历史保留 JAR及其成功绑定，运行前后哈希一致。完整冻结 JAR、输入清单、JMH结果/日志及summary在 reference-smoke.zip。
6. 三个历史 comparison-{control,reference,drain}-smoke 重新汇总成功；读取原始文件，输出到新路径。没有修改历史结果。PS 语法、git diff --check、独立只读子代理最终哈希复核通过。
7. 开始时已有 docs/baselines 的89个文件最终逐一核验未变；清单与结果见 archives-before.json、archive-verification.json。

工具验证计划及停止条件见 validation-plan.txt。本轮没有执行非 Smoke 的 Control、Drain 或 Reference 性能测量。不能用合成数据或 Smoke 比值推断吞吐收益；没有新增性能验收结论。

## 绑定、限制和下一步

HEAD 为 f821ec7f8ea5f5ea1abc602581e2a3a760e9c451（main）。本任务未暂存、提交、推送或写远端；本轮和上轮未提交修改均保留。独立复核仅针对本地最终脚本，不等同发布/性能验收。

- 核心源码 SHA256：FDE0AB62AC0A20EC5CB501C34909894E58A9F5BA5AC2741D039CACFD36C88DA0。
- 基准 JAR SHA256：AE45A1527F6951E1E83D02D95561960000196B3CB9819D1135FE1C5CADA5446C。
- SHA256SUMS.json 覆盖本目录除自身外所有文件；source-hashes.json 绑定源码。哈希只检测意外修改，不抵御数据与清单一起伪造。

固定矩阵校验不能证明不同 JAR 的工作量语义相同，不能定位历史同 JAR A/B 80.73% 差异的根因，也不能建立比值置信界。完整参考矩阵 >=95% LBQ 仍未达成。

下一步先核对并记录并行负载/运行条件，预登记一次同 JAR Control 的假设、稳定性判断和20分钟停止预算；条件不适合时推进 BlockingQueue API 异常/中断进展审查。run.ps1 单独入口的预算尚待后续处理；已否决的计数填充、FIFO桶链和JIT拆分不重跑。
