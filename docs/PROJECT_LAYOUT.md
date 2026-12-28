# 项目导航与文件用途

从仓库根目录运行 `mvn -B -ntp verify`，Maven 会构建 `queue`、`examples`、`benchmarks` 和 `benchmarks/tools`。业务项目只需依赖 `queue`。[构建与使用](../README.md)

| 目录或文件 | 用途 |
|---|---|
| [queue/src/main](../queue/src/main/java/io/github/xuminghai1/concurrent/DeduplicatingBlockingQueue.java) | 通用队列的公开 API 和实现 |
| [queue/src/test](../queue/src/test/java/io/github/xuminghai1/concurrent) | API、顺序历史、并发发布和等待线程的进展测试，含 Map 对照实现 |
| [examples](../examples) | 让相等排队任务共享同一个 `Future` 的线程池适配器及其测试 |
| [benchmarks/src](../benchmarks/src/main/java/io/github/xuminghai1/concurrent/benchmarks) | JMH 的队列传输、线程池任务完成吞吐及诊断负载 |
| [benchmarks/tools](../benchmarks/tools) | Java 21 命令行工具，负责运行、汇总、验证与归档恢复。Gson 仅用于该模块。见[跨平台命令](PERFORMANCE.md#跨平台命令) |
| [benchmarks/tests](../benchmarks/tests) | 在独立目录编译的故障、计数和 JFR 测试用例，不进入被测 JAR |
| [benchmarks/experiments](../benchmarks/experiments) | 可选的 Map 队列专项对照，独立于 Maven 构建和参考矩阵 |
| [根 POM](../pom.xml) 与 [GitHub Actions](../.github/workflows) | Java 21 多模块构建、Linux/Windows 正确性检查和手动性能测量 |
| [docs/baselines](baselines/README.md) | 版本对应的测量摘要、结论及原始材料的校验清单 |

## 阅读顺序

1. 接入前核对去重、对象身份、超时、集合操作和关闭约定。[API 契约](API.md)
2. 修改主实现前查看索引、双锁、状态发布和回收规则。[主体架构](ARCHITECTURE.md) · [并发结构](CONCURRENCY.md)
3. 校验行为时查看生产队列和测试用对照实现共用的回归测试，以及各自覆盖的并发边界。[正确性对照](CORRECTNESS_REFERENCE.md)
4. 查看裸 JDK `LinkedBlockingQueue` 对照、重复性要求、完成工作计数和候选采用结论。[性能协议](PERFORMANCE.md) · [路线图](../ROADMAP.md)

## 验证记录

日常修改运行 `mvn -B -ntp verify`。修改性能工具后，再运行 `java -jar benchmarks/tools/target/queue-tools.jar validate`。[分组检查和依赖配置](PERFORMANCE.md#性能工具回归)

研究测试用 Map 队列时，可从 [CHM 发布协议](CHM_QUEUE_DESIGN.md)、[异常回调审查](CHM_QUEUE_REVIEW.md) 和 [四实现对照](baselines/2026-11-18-map-queue-comparison/README.md) 开始。历史记录保留当时的文件名，当前命令见[性能工具回归](PERFORMANCE.md#性能工具回归)。

| 主题 | 结果与边界 |
|---|---|
| [11 月 29 日候选性能汇总](baselines/2026-11-29-reference-status/README.md) | 实验性桶环索引完成全部 12 组对照，其中 6 组均值达到门槛，0 组通过统计验收 |
| [主工作区功能验证](baselines/2026-11-19-queue-optimization/README.md) | 队列 134 项、示例 12 项全部通过，覆盖满队列中同 key 生产者的唤醒 |
| [双端独立发布候选](baselines/2026-11-16-split-publication/README.md) | 隔离候选完成 12 组对照，32 个生产者、1 个消费者的传输吞吐为裸 LBQ 的 66.52%，该方案已排除 |
| [批量 drain 顺序历史](baselines/2026-11-09-drain-history/README.md) | 在普通操作、工厂与关闭历史之外补充有限批量取出历史 |
| [独立遍历快照](baselines/2026-11-09-spliterator-snapshot/README.md)与[定长快照](baselines/2026-11-09-sized-snapshot/README.md) | 避免实时 size 与遍历内容不一致，保留 FIFO 和原对象身份 |
| [队头删除](baselines/2026-11-10-head-removal/README.md) | 主实现已采用队头专用路径，减少该路径的数组分配和索引重建 |
| [迭代计数边界](baselines/2026-11-09-measuredops-boundary/README.md) | 记录 JMH 迭代计数含义、独立核对过程及计时限制 |

每项性能报告绑定对应的源码、JAR、JVM 和负载。主实现仍待通过参考矩阵中每组达到裸 LBQ 95% 吞吐的验收。[历史证据索引](baselines/README.md)

## 本地文件与原始证据

在 IDEA 的父模块中将 `work/` 和 `benchmark-runs/` 标记为 Excluded，避免索引候选源码和编译产物。两者都由 Git 忽略。实验结束后按[贡献指南](../CONTRIBUTING.md)归档，保留活动断点、共享工具和可恢复的原始数据。

`target/` 保存各模块的构建输出，`.idea/` 保存本地 IDE 设置。`benchmark-runs/` 和 `work/` 保存本地原始测量、隔离实验和归档。克隆仓库即可构建和运行测试。复核历史原始日志或被测 JAR 时需要对应的独立归档包，可按清单和 SHA-256 校验后恢复。[证据索引](baselines/README.md) · [恢复命令](baselines/README.md#恢复单个主题)
