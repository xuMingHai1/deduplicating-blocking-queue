# 2026-11-05：比较入口的总预算与失败记录

> 原始附件已完整校验归档；本页保留历史结论，文中的附件路径属于归档快照。恢复方法见[证据索引](../README.md)。

本轮交付是基准工具的等待上限与故障处理，不是队列优化或性能验收。没有运行新的完整 Control 或 Reference；历史同 JAR A/B 80.73% 的原因仍未定位，完整参考矩阵的 LBQ 95% 目标仍未完成。

## 本次新增修改

- `benchmarks/compare.ps1`：新增 `MaxDurationSeconds`，默认且最大 1200 秒；从入口开始共用 Stopwatch，最后 5 秒留给清理，Java 版本探测与各 fork 不重置预算。超时/版本失败保留清单和日志，停止后续运行；完成前再次校验预算。
- `benchmarks/tools/Invoke-BoundedProcess.ps1`：使用 ArgumentList、无窗口子进程和同时排空的双输出流；拒绝覆盖日志；有界等待、终止本次启动的进程树、记录退出码/PID/停止原因/清理结果。预算已耗尽时不启动。
- `benchmarks/tests/validate-budget.ps1`、`BoundedProcessFixture.java`：增加真实本地进程故障验证。伪造的测试 JAR 只用于挂起和退出故障，不能当作 JMH 结果。
- `docs/PERFORMANCE.md`：说明预算、日志布局与清理限制。队列、线程池类及其语义没有本轮改动。

## 实际验证

使用 Microsoft OpenJDK 21.0.12+8-LTS、Maven 3.9.16、PowerShell 7.6.5；具体可执行文件和源码哈希见 `bindings.json`。

```powershell
# 使用本机 JDK 21 设置 JAVA_HOME
mvn -B -ntp '-Dmaven.repo.local=work/m2' verify
./benchmarks/tests/validate-budget.ps1 -JavaExecutable "$env:JAVA_HOME/bin/java.exe" -ResultDirectory <新目录>
```

- 最终 Maven verify 成功，队列 11、线程池 9 个测试，零失败/错误/跳过。没有恢复或替换 Java 源码；构建后核心源码及 JAR 与历史归档哈希一致。
- 10 项故障检查全部通过：正常退出与大量双流输出、非零退出、拒绝覆盖、启动失败、预算耗尽前不启动、超时父子进程清理且独立测试进程存活、多个调用共用预算、比较失败记录/后续 fork 不启动、拒绝汇总、版本探测非零退出记录。
- 比较超时集成用例的总参数为 10 秒（其中 5 秒预留清理），实际约 5128 ms，`status=failed`、`stopReason=process-timeout`、`completedRuns=0`，已核实两个测试进程退出。
- 最终 `Control -Smoke -MaxDurationSeconds 180` 的 8 次运行全部完成，可被现有汇总器汇总；`kind=smoke-not-performance-evidence`、`performanceAcceptance=not-assessed`。100 ms Smoke 不支持吞吐判断，不在此报告比值。
- PowerShell 语法检查、工作区差异检查通过。独立子代理静态复核指出的截止时间顺序问题已修复并复核；静态复核不是性能验收。
- 旧的三个 SHA256 清单覆盖的 57 个文件校验通过，未改写旧归档。

## 绑定与保存内容

本轮开始时 HEAD 为 `0d79829b3ef6e8cdb0066e7469261feb7dec97df`，已有 71 个暂存文件。另一个用户授权聊天在本轮期间完成历史提交，HEAD 变为 `f821ec7f8ea5f5ea1abc602581e2a3a760e9c451`；本自动任务没有 add、commit、push 或远端写入。本轮改动保留为未暂存/未跟踪文件。

- 核心源码 SHA256：`FDE0AB62AC0A20EC5CB501C34909894E58A9F5BA5AC2741D039CACFD36C88DA0`。
- 基准 JAR SHA256：`AE45A1527F6951E1E83D02D95561960000196B3CB9819D1135FE1C5CADA5446C`。
- `source.zip`：最终 Java/POM/PowerShell 文件及适用约束、性能说明，共 20 项，路径相对仓库根目录。
- `fault-validation.zip`：最终故障测试的完整原始输出、测试 JAR、失败比较清单、PID 和测试记录；`validation.json` 便于直接检查。
- `control-smoke.zip`：最终 Smoke 的冻结 JAR、源清单、各 fork 原始结果/日志、比较清单与汇总；仅工具验证。
- `maven-final-verify.log` 和其他 `.log`：最终命令结果；先前开发迭代留在 `work/maintenance-20261105-budget/`，不拼接入最终验证。
- `SHA256SUMS.json` 覆盖本目录除自身外所有文件。

## 限制与下一步

预算不是硬实时保证：文件系统、启动和系统终止调用本身不能被 Stopwatch 抢占。已验证的是父进程仍存活时的超时进程树清理；父进程提前退出后不能保证找到或终止遗留后代，尤其是已关闭继承管道的后代。清理失败和输出不完整不得算作成功；没有测试强杀 PowerShell、系统断电或所有平台。`run.ps1` 尚未接入此预算。

下一轮先审查并复现汇总器对固定 Reference/Control/Drain 矩阵覆盖的校验缺口：当前覆盖数量来自清单本身，尚未按固定协议核对。解决证据完整性问题后，再在无并行负载且记录运行条件的环境中执行一次受控同 JAR Control；不要重复已否决的 JIT 拆分、计数填充或 FIFO 桶链实验。
