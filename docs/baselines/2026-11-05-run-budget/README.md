# 2026-11-05：独立基准入口的预算和失败记录

> 原始附件已完整校验归档；本页保留历史结论，文中的附件路径属于归档快照。恢复方法见[证据索引](../README.md)。

本轮仅本地开发、测试、报告。基于 `main@06fdf99e46730b6c70000d0a0c9134b1e18a1c11` 加未提交修改；无 Git 写操作或远端写入。历史消费者/Collection 测试及文档修改保留，不计为本轮新增交付。

## 本次新增修改

- `benchmarks/run.ps1`：复用现有 `Invoke-BoundedProcess`，新增默认 1200 秒、范围 6–1200 秒的共享预算，最后 5 秒预留清理。Java 版本探测与 JMH 共用截止时间，测量参数不因剩余时间缩短。
- 清单新增运行状态、停止原因、原生进程记录、耗时、工具哈希及标准输出/错误日志。版本失败不启动 JMH；进程失败、输出超时、无有效基本结果或 JAR 哈希变化均不产生成功绑定。失败时顶层 `exitCode` 保留非零值或 null；真实退出码见 `process.ExitCode` / `versionProcess.ExitCode`，解决原生 0 可能掩盖失败的问题。
- 目录创建不再使用 `-Force`；清单写入使用 `-LiteralPath`，支持含 `[]` 的路径。源码/Git 状态读取失败不会被后续 Java 成功掩盖。
- 新增 `benchmarks/tests/validate-run.ps1` 和 `RunBudgetFixture.java`：隔离副本中的故障回归，真实基准 JAR 不被夹具替换。`docs/PERFORMANCE.md` 说明新入口和限制。

核心队列、线程池、比较器、共享进程 helper 均未修改。

## 实际验证

Microsoft OpenJDK 21.0.12+8-LTS、Maven 3.9.16、PowerShell 7.6.5；仅设置验证进程的 JAVA_HOME，未修改全局配置。默认 PATH 无 java/mvn，使用已核对的绝对路径。

- 最终 `mvn -B -ntp -Dmaven.repo.local=work/m2 verify` 成功：28 项 JUnit，0 失败/错误/跳过，日志耗时 5.524 秒。新增夹具通过独立 javac 编译；它不属于 Maven 的 28 项测试。
- 最终入口故障套件 14/14 通过：特殊路径、双流输出与哈希、拒覆盖、原生退出 23、五类无效结果、超时清理自有父子且旁路哨兵存活、原生 0 但输出管道超时、版本失败、预算上下界、真实 JAR 不变。失败清单实际交给现有比较器，均在创建比较目录前被拒绝。
- 对父进程先退出而子进程仍占管道的夹具，入口记录 `output-timeout`、顶层 `exitCode=null` 及清理未完成；测试 finally 随后清理其自建子进程。不能将此项说成入口已解决孤儿后代清理。
- 一次真实 Transfer Smoke 成功：1 生产者/1 消费者、tokens=0、无预热、1×200ms、1 fork，DEDUP/LBQ 两条结果，入口记录耗时 1966ms。预登记工具兼容性假设和 60 秒预算在 `run/smoke-plan.json`，原始 JSON/日志/清单在 `run/jmh-smoke/`。这是可执行性验证，不是性能实验或验收；未执行 Control/Reference。
- 初次工具验证和 Maven 也通过；独立复核建议清单改用 LiteralPath 后，故障套件及 Maven 均在最终版本重新验证。最终独立只读复核无阻塞，绑定下表文件哈希；复核者未自行运行测试。
- 最终核验：135 个既有归档文件字节未变、154 个 index 条目未变、7 个预存源码/文档/JAR 文件哈希未变；`git diff --check` 通过，源码 ZIP 的 31 项逐项哈希通过。

## 证据及边界

`source.zip` 与 `source-files.json` 保存源码/工具/文档快照；`evidence.zip` 保存最终故障输出、两次 Maven 日志、JUnit XML、真实 Smoke 的计划/输出/绑定、被运行 JAR、独立复核记录及前后完整性检查。原始绝对路径保留。`SHA256SUMS.json` 覆盖本目录除自身外的文件。

| 文件 | SHA256 |
|---|---|
| run.ps1 | D0F21638E7C4DE62C14941F942C2E0B58BCE08E46CDF9F14F27007F1760F1294 |
| validate-run.ps1 | 97EF0D5987CAD8EC7ECD159C5E9BEF8E7E2E77375293B89E32A6B0C32B8899FF |
| RunBudgetFixture.java | 141D00ABCF2AA1DA2EFD7FBDB89C619E3BC20F0275AC34B4A3CA336B9E3C8DEE |
| 真实 JAR（未变） | AE45A1527F6951E1E83D02D95561960000196B3CB9819D1135FE1C5CADA5446C |
| 最终 fault-validation/validation.json | EB6FA62B3D163378147AB25AC7D95CEF06ABC1414544F831BCCF4BBAB0EE9298 |

结果基本完整性检查不证明固定矩阵齐全；`run.ps1` 也没有比较器的固定 JAR 副本流程。预算不是硬实时保证，初始化、文件系统或清单落盘失败可能仅留下目录/running 状态。父进程先退出后的任意遗留后代清理仍无保证。未新增慢版本探测的入口级累计预算故障测试；共享截止时间由当前调用路径和既有 helper 回归支持。

进程 CIM 查询仍拒绝访问；Get-Process 仅提供有限 Java 进程信息，不能据此证明过载或环境独占。这只阻塞受控性能测量与归因，不阻塞本地开发。解除条件是能记录并确认无竞争重负载，解除后先预登记一次最多 20 分钟的同 JAR Control。LBQ 95% 目标仍未达到，历史 80.73% 差异未归因，已否决的计数填充/FIFO 桶链/JIT 拆分实验不重跑。

下一轮先核对活动聊天、HEAD、index 及断点；没有新的测量条件时，审查 `contains/remove(Object)` 与 key/元素相等、快照迭代器/数组转换的契约，仅针对实际缺口或可复现问题补验证，避免重复已完成的进展和集合批量回归。
