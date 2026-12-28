# 性能目标和验证协议

各主题摘要给出结论和证据位置。复核时，持有原始附件的读者可按摘要中的 SHA-256 核对源码、被测 JAR 和测量结果。历史归档和后续本地测量目录的覆盖范围见[证据索引](baselines/README.md)。

目标是“性能接近裸 LinkedBlockingQueue”。目前保留会话中已约定的 **吞吐至少为 LBQ 的 95%** 作为优化目标。它针对固定参考矩阵，不是对任意 hashCode/equals、队列容量、线程数或业务代码的无条件承诺。

## 当前状态

截至 2026-11-29，生产实现仍待通过 12 种参考负载逐项达到裸 JDK `LinkedBlockingQueue` 完成吞吐 95% 的验收。最近一次完整矩阵测量的是实验性 FIFO 桶环索引。96 个独立 JVM 跑完全部负载，6 格均值达到门槛，0 格通过统计验收。最低的线程池 8 生产者 / 1 工作者场景达到裸 LBQ 的 78.49%。后续在同一场景试验的单生产者短时自旋达到 89.21%，两种改动均未纳入生产实现。[逐格数据、判定方法与制品校验值](baselines/2026-11-29-reference-status/README.md)

现有结果主要覆盖固定容量、零重复、短任务的吞吐。真实重复率、阻塞业务任务、从提交到完成的 P99 延迟和长时间运行仍待验证。

## 历史结果

2026-11-19 优化会话结论。延迟票据和紧凑索引暂缓采用。两轮同 JAR Control 原版 fork 极差分别为 32.94% 和 22.26%，均超过 10% 门槛。批量操作沿用当前 API，`A、B、A` 生产者唤醒场景已加入正式回归，完整验证通过 146 项。95% LBQ 目标仍未验收。见 [优化结论与证据](baselines/2026-11-19-queue-optimization/README.md)。

本次新增修改（2026-11-18，CHM 修复对照）：测试用 CHM 完成树化异常修复并改为双锁，LHM 对照同步隔离业务 Comparable。145 项 verify 通过；同参数四实现 62 JVM 诊断完成，CHM 六格传输均值均低于现有 ARRAY，部分格波动明显，不能认定总体性能提升或 95% 目标达成。CHM 单线程往返约 104 B/对，LHM 约 80 B/对；生产实现未更换。见[修复后完整结果](baselines/2026-11-18-chm-queue-fix/README.md)。

本次新增修改（2026-11-16，自主查找后续方案）：双端独立发布完整候选通过91项clean verify，在限定CPU0–7且双方ActiveProcessorCount=8的受控条件下完成12格96JVM、874.020秒对照。Transfer32/1的重复性合格，候选/LBQ66.52%，同时95%差值区间完全低于目标，整体确认性FAIL；候选不采用，尚未交付性能改善。8格重复性不足、3格区间跨门槛、0格PASS。该新条件不与历史默认CPU实验混算；默认条件确认只在受控全PASS后执行，本次未启动。见[完整结果、代价与证据](baselines/2026-11-16-split-publication/README.md)。

本次新增（2026-11-16）：完整探测范围索引候选完成同一12格参考负载矩阵的96JVM直接候选/LBQ对照，9格均值低于95%，0格满足预登记的完整通过条件，候选不采用。11格重复性不足，1格区间跨过门槛，确认性统计状态为INCONCLUSIVE，不能据此证明整个架构族不可能。此协议增加候选/LBQ重复次数、没有原版臂，明确不同于下述标准72JVM Reference，不混合历史结果。见[完整性能验证](baselines/2026-11-16-performance-verdict/README.md)。

2026-11-04 的空队列回收优化完成了原版、候选、裸 LBQ 的 72 次独立 JVM 交错测量。候选在线程池 3/6 组、独立传输 2/6 组的均值达到 95%，同轮原版分别为 2/6、2/6。候选在 Pool 8/1 和 Transfer 8/1 的均值分别低于原版约 9.2% 和 13.0%。项目保留该局部改动是为了将全空索引的回收工作量降为 O(k)。各组波动和区间见[空队列回收报告](baselines/2026-11-04-empty-reclaim/README.md)。

后续 Transfer 8/1 同一 JAR 对照中，A/B 均值比为 80.73%。JIT 拆分候选/合并基线为 95.08%，候选/LBQ 为 78.49%；这些点估计不足以证明收益，拆分未采用。本次没有重跑完整参考矩阵，也不能用新对照抹去历史结果；它表明应先排查运行差异，而不是仅凭此前 9–13% 的均值差异认定代码退化。原始数据及限制见[同 JAR 对照报告](baselines/2026-11-04-comparison-control/README.md)。

[此前计数填充实验](baselines/2026-11-04-counter-padding/README.md)已撤回，本轮 FIFO 桶链实验也未采用。不同轮次的绝对吞吐和 LBQ 比例不能拼接或直接归因为代码变化。

以下保留导入候选的历史基线，不能与新一轮数据拼接为同一次测量：

| 生产者/消费者 | 线程池完成吞吐 / LBQ | 独立队列传输 / LBQ |
|---|---:|---:|
| 1/1 | 103.97% | 107.05% |
| 1/8 | 89.18% | 97.18% |
| 8/1 | 67.87% | 82.67% |
| 8/8 | 82.91% | 88.44% |
| 32/1 | 58.59% | 91.06% |
| 32/8 | 96.21% | 84.44% |

[导入候选摘要](baselines/2026-11-03-candidate/README.md)对应的归档内 `benchmark/RESULTS.md` 包含区间、每次采样、源码及结果哈希。旧报告的本机绝对路径作为原始证据保留；回放源码也随报告归档。本次包名/构建迁移不构成新的性能验收。

## 参考矩阵

- 裸 JDK LinkedBlockingQueue，不附加去重成本作为基线。
- 容量 4096；1/8/32 个平台生产者；固定 1/8 个虚拟消费者；每生产者最多 64 项在途。
- 零重复是必须覆盖的退化路径；不得用去重减少的执行量证明速度更快。
- 独立队列测完成的 put/take 传输，线程池测完成的任务/Future；不能只统计成功提交或空轮询。
- Java 21；512 MiB 堆；JMH 1.37；每组 2 forks，每 fork 3×1 秒预热、5×1 秒测量；GC profiler。
- 完整参考比较包含两套基准；通用队列的直接传输结果与线程池结果分别报告。

点估计达到 95% 只说明本次均值达标。发布性能结论还需要稳定机器、足够样本、交错的基线/候选测量和置信区间，不能挑选最好的一次结果。历史数据中的宽区间必须明确展示。

## 跨平台命令

先在仓库根目录用 JDK 21 和 Maven 3.9+ 执行 `mvn -B -ntp verify`。构建会生成被测的 `benchmarks/target/benchmarks.jar` 和单独的 `benchmarks/tools/target/queue-tools.jar`。后者包含 Gson，负责读取和校验结果。队列和被测 JAR 均不依赖该工具。记录源码版本需要 Git。

Windows、Linux 和 macOS 都从仓库根目录直接运行以下命令。

| 用途 | 命令 |
|---|---|
| 构建 | `mvn -B -ntp verify` |
| 查看子命令 | `java -jar benchmarks/tools/target/queue-tools.jar --help` |
| 验证工具 | `java -jar benchmarks/tools/target/queue-tools.jar validate` |
| 快速试跑 | `java -jar benchmarks/tools/target/queue-tools.jar run -Smoke` |
| 汇总 JFR | `java -Xmx128m benchmarks/tools/SummarizeJfr.java DIR REPORT.md` |

工具 JAR 还提供 `compare`、`summarize`、`map-run`、`map-summarize` 和 [`restore`](baselines/README.md#恢复单个主题)。历史报告保留当时的文件名。可用 `validate -Suite` 选择单组回归。

工具按 JAR 的位置定位仓库，请将它保留在构建目录。显式传入的输入、输出路径相对于调用目录，含空格的路径须加引号。参数可用 `-ResultDirectory` 或 `--result-directory`。多组生产者或消费者可用逗号连接，或分成多个参数。

```text
java -jar benchmarks/tools/target/queue-tools.jar validate -Suite Run
java -jar benchmarks/tools/target/queue-tools.jar run -Smoke -ResultDirectory "benchmark-runs/first smoke"
java -jar benchmarks/tools/target/queue-tools.jar run -Diagnostic -Producers 8,32 -Workers 1,8
```

传入 `-Smoke` 时，Pool 和 Transfer 固定为单生产者、单消费者。工具遇到未知命令或无效参数会以非零状态退出。已有输出不会被自动清理。

## 性能工具回归

每次验证写入全新的目录，默认位于 `benchmark-runs/`。构建后运行以下命令。

```text
java -jar benchmarks/tools/target/queue-tools.jar validate
```

默认运行全部检查。单独复查时可传入 `-Suite Counts` 等分组名。验证工具使用根 POM 中的 JMH 版本，从用户目录的 `.m2/repository` 读取注解处理器。若构建时指定了 `-Dmaven.repo.local=work/m2`，验证时相应传入 `-MavenRepository work/m2`。可用 `-JavaExecutable` 指定 JDK 的 java 路径。

| 分组 | 核对内容 |
|---|---|
| `Comparison` | 158 个合成用例，检查数值、置信区间、逐 fork 聚合、运行环境与矩阵完整性 |
| `Run` 和 `Budget` | 运行清单、超时、进程清理和失败传播 |
| `Failure` | 真实 JMH fork 抛错后拒绝失败清单 |
| `Counts` | 两个真实 fork 的计数与独立调用次数比对，覆盖算术、文件清单及 TSV 格式 |
| `Jfr` | 录制测试负载并核对线程归属、栈汇总和截断统计。有被测 JAR 时还会在带空格的路径中检查真实 JMH 录制 |

这些检查只验证工具行为。吞吐验收仍须执行独立测量。

### Map 专项诊断

复现[四实现对照](baselines/2026-11-18-map-queue-comparison/README.md)时，使用 [MapQueueComparisonBenchmark.java](../benchmarks/experiments/MapQueueComparisonBenchmark.java) 和两种测试用 Map 队列单独编译实验 JAR。两端都可用以下命令运行和汇总。短测可给 `map-run` 加 `-Smoke`，此时只启动 11 个 JVM。汇总只接受完整的 62 次运行，并核对原始数据、完成计数和制品哈希。

```text
java -jar benchmarks/tools/target/queue-tools.jar map-run -BenchmarkJar work/map.jar -RuntimeJar benchmarks/target/benchmarks.jar -ResultDirectory benchmark-runs/map-new
java -jar benchmarks/tools/target/queue-tools.jar map-summarize -ResultDirectory benchmark-runs/map-new
```

## 复现

直接启动 JMH 可用以下命令。

```text
java -jar benchmarks/target/benchmarks.jar "Queue(Pool|Transfer)Benchmark" -p tokens=0 -prof gc -foe true -rf json -rff results.json
```

需要同时记录 Git HEAD、工作区状态、源码和被测 JAR 哈希、Java 和系统信息、参数、原始 JSON、日志及退出码时，请用以下命令。工具会创建全新的输出目录，并将 JMH 临时目录限定在其中。

```text
java -jar benchmarks/tools/target/queue-tools.jar run
```

GitHub Actions 的 Manual benchmark 工作流只用于手动诊断。共享托管 runner 的结果不能单独作为 5% 非劣门槛的发布证据。

## 冻结产物的交错比较

先分别构建基线和候选，用 `run -Smoke` 生成各自的绑定清单，并在下一次构建前保存对应 JAR。清单记录当时的源码哈希。调用者仍需保证 JAR 确实由该源码构建，恢复旧时间戳的源码后应使用 `mvn -B -ntp clean verify` 避免增量构建残留。Smoke 只提供产物绑定和可执行性检查。

以下假定已保存两份 JAR 及对应清单。先运行 Control，确认运行条件稳定后再把 `-Study Control` 换成 `-Study Reference`，并为比较和汇总指定相同的新目录。

```text
java -jar benchmarks/tools/target/queue-tools.jar compare -Study Control -BaselineJar work/baseline.jar -BaselineManifest benchmark-runs/baseline-binding/manifest.json -CandidateJar work/candidate.jar -CandidateManifest benchmark-runs/candidate-binding/manifest.json -ResultDirectory benchmark-runs/control-new
java -jar benchmarks/tools/target/queue-tools.jar summarize -ResultDirectory benchmark-runs/control-new
```

| 模式 | 覆盖与执行顺序 | 预热 / 测量 | 用途 |
|---|---|---|---|
| `Reference`（默认） | Pool/Transfer × 1/8/32 生产者 × 1/8 消费者；每组 baseline、candidate、LBQ、LBQ、candidate、baseline，共 72 个独立 JVM | 每 JVM 3×1s / 5×1s，GC profiler | 完整参考测量，汇总仍不自动判定验收 |
| `Control` | Transfer 8/1；baselineA、candidate、baselineB、LBQ、LBQ、baselineB、candidate、baselineA，共 8 个独立 JVM | 每 JVM 5×1s / 5×2s，GC profiler | A/B 使用完全相同的基线 JAR，检查运行差异；诊断用途 |
| `Drain` | 分散哈希/全碰撞；顺序同 Reference，共 12 个独立 JVM | 每 JVM 3×1s / 5×1s，不启用 GC profiler | 隔离排空成本；诊断用途，要求两个 JAR 均含该基准 |

添加 `-Smoke` 会只运行首个组合，保留该组完整顺序，改为无预热、单次 100ms 测量；所有输出明确标为非性能证据。各模式的 LBQ 都来自基线 JAR。比较前还需确认两版本基准的工作量、计数方式和线程模型一致；工具校验参数及 JMH 配置，不能证明不同源码的语义相同。

入口先验证 JAR 与成功清单的哈希，再复制到新结果目录的 `artifacts/`；之后各 JVM 只使用这些固定副本，运行前后核验哈希。`comparison.json` 记录模式、顺序、JVM/系统、源码清单和完成状态，每次运行另存清单、原始 JSON 和日志。输出目录或汇总文件已存在时拒绝覆盖；失败或中断留下未完成状态，不能汇总成有效比较。

汇总器除校验冻结清单文件的哈希，还核对其内部 JAR 哈希与冻结产物一致、退出码为数值零；含 `status` 字段时必须为 `complete`，仍兼容仅记录退出码的旧清单。这是证据内部一致性检查，不证明源码与 JAR 的构建来源，也不能抵御整套证据同时伪造。`run` 的源码哈希是在运行入口采集的，不是编译器生成的构建证明；比较历史产物时不应将其源码哈希强制匹配当前工作区。

汇总器要求所有运行的 JMH `jdkVersion`、`vmName`、`vmVersion` 非空且完全一致，并要求 Java 21。JVM 参数按原顺序、区分大小写比较，仅将每次运行唯一的非空 `-Djava.io.tmpdir=` 路径归一化，因此移动证据目录后仍可校验；其他参数差异会拒绝汇总。固定堆参数 `-Xms512m`、`-Xmx512m` 必须各出现一次，额外的堆大小覆盖或 `InitialHeapSize` / `MinHeapSize` / `MaxHeapSize` 别名也会拒绝。共同的额外选项保留在汇总的 `runtime.normalizedJvmArgs`，JVM 身份保留在 `runtime`。这只检查已记录设置的一致性，不能证明所有生效 VM flags 相同、CPU 无竞争或机器稳定，也不能解释历史 80.73% 的差异。缺失身份字段的旧数据须保留原样，不能补造字段后作为有效比较；已有真实 JMH 数据可输出到新文件重新校验。

汇总器拒绝非数值或非有限的 score / iteration 样本（包括字符串、布尔值和 null），要求 score 为正、样本非负。固定单 fork 吞吐协议还要求 score 与 iteration 算术均值一致，允许 1e-10 的相对浮点舍入差异；这不是性能容差或验收门槛。零吞吐 iteration 可以保留，但整体 score 必须为正才能计算比值。

scoreConfidence 必须是两个包围 score 的有限数值边界，允许负下界和零宽度；仅单样本 Smoke 允许 JMH 的 `["NaN","NaN"]` 未定义区间并原样保留。此检查只验证区间结构和基本一致性，不重新计算或证明置信水平。

`validate -Suite Comparison -ResultDirectory <新目录>` 包含数值与区间完整性、逐 fork 聚合、JVM 设置差异、堆覆盖和历史矩阵校验的合成回归；这些数据不启动 JMH，也不属于性能证据。

`compare` 的 `-MaxDurationSeconds` 默认为 1200 秒，允许 6–1200 秒；整个比较共用同一计时器，Java 版本探测和所有 fork 不会分别重置预算。最后 5 秒预留给进程与输出清理，测量参数不因剩余预算自动缩短。超时后只终止入口启动的进程树，记录 PID、退出码、停止原因、清理状态和实际耗时，保持失败状态并停止后续 fork。标准输出与标准错误分别保存在 `launcher.log`、`launcher-stderr.log`；版本探测也留存日志。

`run` 的独立绑定/诊断入口也使用上述参数和共享预算，版本探测失败后不会启动 JMH。清单新增 `status`、`stopReason`、进程/清理记录、耗时与工具哈希；只有进程正常退出、结果 JSON 非空且可解析、JAR 前后哈希一致且预算未耗尽时，顶层 `exitCode` 才记为 0。失败时保留非零 JMH 退出码或 null，实际原生退出码保存在 `process.ExitCode` / `versionProcess.ExitCode`，防止原生 0 掩盖输出超时或验证失败并被当作成功绑定。此入口仅检查结果基本完整性，不校验固定参考矩阵，也不替代比较器冻结 JAR 的流程。隔离故障回归入口为 `validate -Suite Run -JavaExecutable <Java21路径> -ResultDirectory <新目录>`；测试只在独立副本使用故障夹具 JAR，不替换工作区被测 JAR。

该预算约束进程与输出等待，不是操作系统级硬实时保证：文件系统卡顿、进程启动或系统终止调用本身不受 Java 计时器抢占。已验证的是父进程存活时的超时进程树清理；父进程提前退出后，不能保证终止遗留后代。若后代仍持有管道，会记录输出超时或清理失败；若其已关闭管道，无法据此检测其存活。`CleanupSucceeded` 仅表示父进程、已观测到的子进程和输出资源的清理结果，不能证明所有后代退出；`ProcessTreeTerminationRequested` 记录是否调用过进程树终止。故障验证入口为 `validate -Suite Budget -JavaExecutable <Java21路径> -ResultDirectory <新目录>`；其测试进程、伪造 JAR 和短 Smoke 均不提供吞吐证据。

汇总核验产物、原始输出哈希、运行覆盖、基准参数和执行配置，逐 fork 保留均值、JMH 区间及原始采样；结果目录移动后仍可汇总。`performanceAcceptance` 始终为 `not-assessed`，比值只是点估计，不会把每 fork 区间冒充比值的置信下界。哈希用于检测意外修改，不是抵御同时伪造数据和清单的签名机制。归档时还应保存被测源码与 JAR，并为整个目录生成校验清单。

入口与汇总器共用 `Comparison.protocol` 中的固定协议。汇总器要求上表定义的组合、顺序、参数及运行数完全匹配，不能只按输入清单自报的组合数判断完整性；Smoke 只允许首个组合并校验短迭代配置。还会核验每次运行的模式、完整 JMH 基准名称及参数集合。新清单与汇总记录工具 JAR 的 SHA-256，覆盖协议与执行代码，旧清单仍按相同固定协议验证。回归入口 `validate -Suite Comparison -ResultDirectory <新目录>` 使用合成数据验证接受/拒绝行为，不运行 JMH，也不构成性能证据。

## 定向诊断

`run` 支持用 `-Producers 8,32 -Workers 1` 选择组合，`-Diagnostic` 缩短为每组 1 fork、2 次预热和 3 次测量。`-FlightRecording` 同时保存 JFR。采样运行不能用于性能验收。为避免同名 `profile.jfr` 被覆盖，开启 JFR 时限定为 1 fork。

工具会核对每个结果都有可读的录制。JMH 1.37 调用 `jcmd` 时可能丢失路径含空格的录制。工具会向上查找最近的无空格上级目录，在同卷且可写时用它暂存录制，再移到结果目录的 `jfr/`。若该目录不适用，工具会尝试系统临时目录。也可在 `java -jar` 的 `-jar` 前设置 `-Djava.io.tmpdir=目录`，指定与结果目录同卷、可写且无空格的临时目录。

```text
jfr configure --input profile.jfc --output locks.jfc "jdk.ThreadPark#threshold=100 us" "jdk.ExecutionSample#period=1 ms"
java -jar benchmarks/tools/target/queue-tools.jar run -Suite QueuePoolBenchmark -Producers 8,32 -Workers 1 -Diagnostic -FlightRecording -RecordingConfiguration locks.jfc -ResultDirectory benchmark-runs/locks
java -Xmx128m benchmarks/tools/SummarizeJfr.java benchmark-runs/locks benchmark-runs/locks-summary.md
```

低阈值会显著增加采样开销，使用者应按需调整。`SummarizeJfr` 使用 JDK 自带读取器逐条处理事件，汇总 CPU 栈与 park 调用位置；避免将深栈事件展开成庞大的 JSON。汇总文件要求新路径，不覆盖已有结果。累计等待时间可能跨线程重叠，不能当作墙钟时间占比；CPU 样本也不足以单独证明某一处代码是根因。

本次新增 `QueueCollisionDrainBenchmark`：分别用分散哈希和全部相同哈希填满 256 项，计时 `drainTo` 完成的元素转移，逐次验证 FIFO 与对象身份。填充和验证使用 Invocation fixture，排除在计时外；它只诊断排空成本，不属于端到端参考门槛。因为 GC profiler 会包含 fixture 分配，专用入口不启用 GC profiler，且始终标记为诊断证据：

`OperationsPerInvocation(256)` 按每次成功调用的固定批量换算元素数，不读取 `drainTo` 返回值作为计数；Invocation teardown 检查源队列为空、目标恰有 256 项且逐项身份/FIFO 正确，失败的运行不能作为有效结果。所有 Item 在 Trial 初始化时创建并复用，目标 ArrayList 预留 256 项容量；每次填充仍会产生队列节点/索引等分配。全碰撞参数只改变 hashCode，256 个 id 仍互不相等，因此这是零重复的碰撞诊断。

JMH 生成的 Throughput 循环在 fill 后开始累计 drain 调用及结果消费的时间，在 validate 前停止累计；按该计时区间换算的元素/秒不是包含填充和校验的墙钟完成吞吐。fixture 仍会影响缓存、堆状态、GC 触发和每轮实际完成的批次数；停用 GC profiler 不会消除这些影响，也不能据此声称 drain 零分配。线程私有队列不覆盖共享队列的锁竞争，短调用还受逐次计时开销影响。上述边界来自源码及生成 harness 的静态核对，不是新增实测结果。

```text
java -jar benchmarks/tools/target/queue-tools.jar run -Suite QueueCollisionDrainBenchmark -ResultDirectory benchmark-runs/collision-drain
```

## 后续测量

### 原始速率与完成总数的区别（2026-11-09 补充）

Transfer 的一次正常返回对应 64 次已完成出队，Pool 对应 64 个成功完成的任务。JMH throughput harness 在调用返回后增加调用数，再按 `OperationsPerInvocation(64)` 和 `measurementBatchSize=1` 换算；计时结束前开始、结束后返回的最后一批也由实际计时覆盖。汇总使用已归一化的 `ops/s`，不应再乘 64 或生产者数。

现有 JMH JSON 的 `primaryMetric.rawData` 是各迭代的速率，不是整数完成数；`measurementTime` 是配置时长，不是各线程实际测量纳秒。当前 Control 的八份 JSON 没有精确完成总数、成功入队/出队计数或重复/超时计数，GC secondary metrics 不能补足这些字段。因此不能以速率乘配置秒数还原精确工作量。零重复来自固定工作负载协议，超时/异常使运行失败，并非报告了独立的零计数。精确总数导出仍是测量追溯缺口；已有吞吐口径不因此变成尝试次数，也不构成性能验收。字段审计及生成 harness 证据见 [分母审计](baselines/2026-11-09-denominator-audit/README.md)。

### Pool 完成计数与比较边界

`QueuePoolBenchmark.submitAndJoin` 每次提交 64 个新 `Work`，逐个成功返回 `Future.get()` 后才完成一次调用；`OperationsPerInvocation(64)` 将其换算为完成任务数，而非提交次数。任务异常或等待中断会使调用失败，不能作为成功的完整批次。生产者使用线程编号左移 48 位作为序列起点；固定 1/8/32 线程矩阵在每线程序列未跨越 2^48 个任务时保持 key 唯一，哈希碰撞不代表重复 key。

两侧均预启动固定数量的虚拟工作线程、分配 Future、执行相同 tokens 负载并等待整批完成；最多 2048 项在途，小于 4096 容量。但 DEDUP 使用示例的 `submit`/`offerOrGet` 路径，LBQ 使用 `ThreadPoolExecutor.submit`/`execute`，因此结果包含提交策略、Future 包装及工作线程循环的成本，不能将吞吐差异全部归因于队列锁或去重索引。`Future.get()` 返回也不保证工作线程已完成包装器 finally 和执行器收尾逻辑。

批次等待没有自身超时；Trial teardown 的 30 秒终止等待不能约束卡在 get 中的调用。需要由有总预算的 `run` 或 `compare` 管理运行，超时应记录为不完整/失败，不产出有效性能结论。以上是源码审查边界，不是新增运行时验证、死锁排除证明或性能验收。

先在空闲机器上运行同一 JAR 对照，记录运行条件并检查各 fork 差异；只有测量足够稳定，才复核 8/1、32/1 的端到端吞吐及锁内成本，进而决定结构优化。一次 A/B 接近不能证明环境永久稳定。碰撞排空诊断已经加入，但真实重复率、小/大容量、平台消费者、虚拟生产者、p99 延迟、阻塞业务任务和长时间运行等扩展矩阵仍未完成，不能写成已支持的性能保证。

### 可选迭代计数导出的验证范围（2026-11-09 本次新增修改）

`IterationCountsProfiler` 可选导出 JMH 1.37 Throughput、batchSize=1 的 `measuredOps`/`allOps` long 元数据，已按每调用操作数归一化，不再乘批量或线程数。真实 fork 已用线程私有计数核对 allOps；measuredOps 尚无独立运行时计时区间 oracle，只核对了生成 stub 的计数路径。InternalProfiler 没有逐线程 stub 边界回调；不能用迭代 teardown 总数或共享 Control 标志声称独立验证 measuredOps。

“精确导出”仅指无损保存 JMH 提供的 long：JMH RawResults 中间字段为 double，因此超过整数精确范围时，最终 long 不能恢复此前丢失的精度。合成大整数序列化测试不证明 JMH 全链路任意计数精确。导出不提供实际纳秒，也未接入固定验收协议；历史 JSON 不补填。Q-MEAS-03 按此范围关闭，详见 [计时计数边界](baselines/2026-11-09-measuredops-boundary/README.md)。

## 批量提交诊断

`QueueBatchBenchmark` 对比逐项 `put` 与 `offerAll` / `addAll` 的 64 项批量提交，等待对应消费者全部完成后才计为一次完整传输。它是独立诊断基准，不属于既有 12 格参考矩阵，不可替代原始 Transfer/Pool 验收，也不能据此声称单项提交或 8P/1C 核心锁竞争已改善。批量 API 的适用性取决于调用方是否本来就拥有可合并的工作集合。

## JFR park 线程归因

`benchmarks/tools/SummarizeJfr.java` 除原有 CPU 栈和按方法汇总的 park 数据外，还输出 CPU 样本的线程分布，以及按 Java 线程名、队列调用位置和前 12 层栈签名聚合的 park 事件（最多 40 行）。这有助于区分 JMH 生产者、虚拟消费者和执行器工作线程的等待来源，避免仅看全局方法总数而混淆不同角色。

CPU 样本读取 `sampledThread`，park 读取事件线程。同名线程合并统计。每份录制中，CPU 线程和 park 明细分别保留先遇到的最多 1024 组，每个分组键最多 4096 个 UTF-16 代码单元。达到上限后继续累加已保留组，单独报告未纳入分组的样本数、park 次数和时长。CPU 前 30、park 前 40 只在保留组内排名，后出现的热点可能未入榜。总样本数和按位置汇总的 park 仍覆盖所有相关事件。

park 时长跨线程可能重叠，阈值以下等待不会出现，未记录事件不表示没有竞争。CPU 样本也不是精确 CPU 时间。该工具不增加队列插桩、不改变基准工作量，也不构成锁等待总量或吞吐验收。运行方式保持不变：

```text
java -Xmx128m benchmarks/tools/SummarizeJfr.java benchmark-runs/locks benchmark-runs/locks-summary.md
```

用 Java 21 在新目录生成真实录制并校验 CPU 线程、无栈 park、明细上限和溢出统计：

```text
java -jar benchmarks/tools/target/queue-tools.jar validate -Suite Jfr -ResultDirectory benchmark-runs/jfr-test-new
```
