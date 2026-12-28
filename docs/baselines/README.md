# 历史证据索引

公开仓库仅收录摘要与清单。历史提交号对应原始实验记录，原始附件未随源码分发。本机安装路径已用 JAVA_HOME 和 MAVEN_HOME 代替，项目路径相对于仓库根目录。历史测量值和归档校验值保持不变。

本目录收录实验摘要及校验清单。11 月 10 日及以前的 87 个主题共用一个历史归档。后续主题各自注明原始附件在本地的保存位置。

**截至 2026-11-29，完整 12 格参考矩阵中，最近的 FIFO 桶环候选有 6 格均值达到裸 LBQ 的 95%，0 格通过统计验收。** 其后的单生产者短时自旋候选在 Pool 8/1 达到 89.21%，两项实验均保留现有生产实现。[完整矩阵、单格对照与校验值](2026-11-29-reference-status/README.md)

## 归档与可用性

2026-11-19 的[高占用原地删除复验](2026-11-19-inplace-remove-followup/README.md)已归档。两项回绕回归通过，并发删除同 JAR 对照极差为 27.44%，候选暂缓采用。

2026-11-19 的[队列优化会话与正式回归](2026-11-19-queue-optimization/README.md)已归档。包括 16 个同 JAR Control JVM、候选源码和 JAR、批量比较、唤醒探针以及 146 项正式验证。归档位置和校验值见该主题清单。

本次新增修改（2026-11-18）：[CHM 修复后的四实现对照](2026-11-18-chm-queue-fix/README.md)包含 145 项功能验证、旧/新异常探针和完整 62 JVM 诊断。原始附件在独立 work 归档，绑定见该主题 archive-manifest.json；未通过性能验收，不属于下述历史 ZIP。

本次新增修改（2026-11-16）：[双端独立发布候选](2026-11-16-split-publication/README.md)已完成91项测试及完整96JVM受控性能比较，确认性FAIL，不采用。该新研究的源码/JAR/原始测量存放在独立ignored目录，按其archive-manifest.json复核；不属于下述历史ZIP。

- 文件：`baselines-20261110.zip`，共 2,295 个原始文件。
- 本地位置：`work/archives/baselines-20261110/baselines-20261110.zip`。
- SHA-256：`0EDE0D18E3C6A5B40FFA155D224AFEE0F3C24576DE54DC367CD9C910F29A3782`。
- 原始快照提交：`e30420c6654de54d515058019cdb0374c10d66e8`。逐文件路径、大小及 SHA-256 见 [archive-manifest.json](archive-manifest.json)。
- 恢复包不随 Git clone 下载，需要单独备份或拷贝给需要复核的人；仅有本仓库不能恢复尚未推送过的全部附件。
- 已推送的 Git 历史保留，因此此次精简减少当前工作目录和后续上传，不会清除历史对象占用。

## 恢复单个主题

先在仓库根目录运行 `mvn -B -ntp verify`。恢复工具先校验整个归档的 SHA-256，再逐文件校验。目标目录必须尚不存在。默认恢复到忽略目录 `work/restored-evidence/<主题>/`。

```text
java -jar benchmarks/tools/target/queue-tools.jar restore -Experiment 2026-11-10-head-removal
# 归档包位于其他目录时改用下方命令
java -jar benchmarks/tools/target/queue-tools.jar restore -Experiment 2026-11-10-head-removal -Archive ./backups/baselines-20261110.zip
```

恢复后的主题目录含原版 README 和全部原始相对路径。新主题将原始附件放在 `work/` 的独立目录，仓库只追加简洁 README 与归档绑定，不追加完整源码副本、编译输出或测试报告。

## 11 月 11 日至 19 日的实验

| 日期 | 主题 |
|---|---|
| 11-11 | [编译事件](2026-11-11-compilation-events/README.md) · [编译生命周期](2026-11-11-compilation-lifecycle/README.md) · [GC 与对照波动](2026-11-11-control-gc/README.md) |
| 11-11 | [空快照查找](2026-11-11-empty-find/README.md) · [传输中的适用比例](2026-11-11-empty-find-transfer/README.md) · [延迟启用票据](2026-11-11-lazy-tickets/README.md) · [票据路径的 JIT 诊断](2026-11-11-ticket-jit/README.md) |
| 11-11 | [局部回收游标](2026-11-11-local-reclaim-cursors/README.md) · [批量回收机会](2026-11-11-reclaim-batches/README.md) · [回收区间重叠](2026-11-11-reclaim-overlap/README.md) |
| 11-16 | [双锁环形架构](2026-11-16-architecture-feasibility/README.md) · [探测范围索引](2026-11-16-probe-bounds-index/README.md) · [完整矩阵](2026-11-16-performance-verdict/README.md) · [双端独立发布](2026-11-16-split-publication/README.md) |
| 11-17 | [四槽主桶与 FIFO 溢出](2026-11-17-dense-bucket-overflow/README.md) |
| 11-18 | [四种队列对照](2026-11-18-map-queue-comparison/README.md) · [CHM 修复后对照](2026-11-18-chm-queue-fix/README.md) · [有界生产者合并](2026-11-18-producer-combining/README.md) |
| 11-19 | [高占用原地删除](2026-11-19-inplace-remove-followup/README.md) · [队列优化与唤醒回归](2026-11-19-queue-optimization/README.md) |

## 11 月 10 日历史归档的主题目录

| 主题 | 原始文件数 | 原始 MiB |
|---|---:|---:|
| [2026-11-03-candidate](2026-11-03-candidate/README.md) | 16 | 0.39 |
| [2026-11-04-comparison-control](2026-11-04-comparison-control/README.md) | 24 | 8.22 |
| [2026-11-04-counter-padding](2026-11-04-counter-padding/README.md) | 17 | 11.58 |
| [2026-11-04-empty-reclaim](2026-11-04-empty-reclaim/README.md) | 19 | 6.13 |
| [2026-11-05-collection-contracts](2026-11-05-collection-contracts/README.md) | 5 | 0.08 |
| [2026-11-05-comparison-budget](2026-11-05-comparison-budget/README.md) | 13 | 5.2 |
| [2026-11-05-comparison-coverage](2026-11-05-comparison-coverage/README.md) | 25 | 6.57 |
| [2026-11-05-consumer-progress](2026-11-05-consumer-progress/README.md) | 8 | 0.13 |
| [2026-11-05-queue-progress](2026-11-05-queue-progress/README.md) | 8 | 0.22 |
| [2026-11-05-run-budget](2026-11-05-run-budget/README.md) | 5 | 2.71 |
| [2026-11-06-bulk-snapshot](2026-11-06-bulk-snapshot/README.md) | 7 | 0.2 |
| [2026-11-06-close-races](2026-11-06-close-races/README.md) | 5 | 0.19 |
| [2026-11-06-confidence-validation](2026-11-06-confidence-validation/README.md) | 7 | 3.25 |
| [2026-11-06-control-repeatability](2026-11-06-control-repeatability/README.md) | 6 | 5.26 |
| [2026-11-06-drain-overlap](2026-11-06-drain-overlap/README.md) | 7 | 0.2 |
| [2026-11-06-drain-target](2026-11-06-drain-target/README.md) | 7 | 0.2 |
| [2026-11-06-factory-failures](2026-11-06-factory-failures/README.md) | 5 | 0.19 |
| [2026-11-06-fork-aggregation](2026-11-06-fork-aggregation/README.md) | 11 | 0.07 |
| [2026-11-06-gc-hotpath](2026-11-06-gc-hotpath/README.md) | 9 | 0.04 |
| [2026-11-06-history-model](2026-11-06-history-model/README.md) | 7 | 0.21 |
| [2026-11-06-jvm-comparison](2026-11-06-jvm-comparison/README.md) | 7 | 2.56 |
| [2026-11-06-lazy-shutdown](2026-11-06-lazy-shutdown/README.md) | 7 | 0.19 |
| [2026-11-06-membership-contracts](2026-11-06-membership-contracts/README.md) | 5 | 0.21 |
| [2026-11-06-metric-validation](2026-11-06-metric-validation/README.md) | 7 | 4.26 |
| [2026-11-06-reclaim-mechanism](2026-11-06-reclaim-mechanism/README.md) | 16 | 3.06 |
| [2026-11-06-reclaim64-candidate](2026-11-06-reclaim64-candidate/README.md) | 12 | 5.83 |
| [2026-11-06-source-binding](2026-11-06-source-binding/README.md) | 13 | 0.17 |
| [2026-11-06-timed-waits](2026-11-06-timed-waits/README.md) | 7 | 0.21 |
| [2026-11-06-transfer-audit](2026-11-06-transfer-audit/README.md) | 7 | 0.02 |
| [2026-11-07-control-order](2026-11-07-control-order/README.md) | 6 | 0.01 |
| [2026-11-07-control-repeatability](2026-11-07-control-repeatability/README.md) | 7 | 5.18 |
| [2026-11-07-find-probe](2026-11-07-find-probe/README.md) | 7 | 0.04 |
| [2026-11-07-jfr-hotpath](2026-11-07-jfr-hotpath/README.md) | 8 | 2.85 |
| [2026-11-07-reverse-reclaim](2026-11-07-reverse-reclaim/README.md) | 8 | 5.8 |
| [2026-11-07-reverse-reclaim-snapshot](2026-11-07-reverse-reclaim-snapshot/README.md) | 10 | 0.15 |
| [2026-11-08-reverse-reclaim-mixed](2026-11-08-reverse-reclaim-mixed/README.md) | 13 | 0.07 |
| [2026-11-08-reverse-reclaim-reuse](2026-11-08-reverse-reclaim-reuse/README.md) | 10 | 0.15 |
| [2026-11-09-bulk-callback-audit](2026-11-09-bulk-callback-audit/README.md) | 10 | 0.07 |
| [2026-11-09-close-transferred](2026-11-09-close-transferred/README.md) | 44 | 0.21 |
| [2026-11-09-consumer-rewait](2026-11-09-consumer-rewait/README.md) | 34 | 0.24 |
| [2026-11-09-consumer-rewait-mutation](2026-11-09-consumer-rewait-mutation/README.md) | 66 | 0.44 |
| [2026-11-09-counts-fork](2026-11-09-counts-fork/README.md) | 29 | 0.05 |
| [2026-11-09-counts-inventory](2026-11-09-counts-inventory/README.md) | 10 | 0.05 |
| [2026-11-09-counts-schema](2026-11-09-counts-schema/README.md) | 15 | 0.07 |
| [2026-11-09-denominator-audit](2026-11-09-denominator-audit/README.md) | 6 | 0.04 |
| [2026-11-09-drain-history](2026-11-09-drain-history/README.md) | 22 | 0.16 |
| [2026-11-09-drain-metadata-boundary-835f](2026-11-09-drain-metadata-boundary-835f/README.md) | 7 | 0.04 |
| [2026-11-09-drain-publication](2026-11-09-drain-publication/README.md) | 39 | 0.18 |
| [2026-11-09-handoff-mutation-b056](2026-11-09-handoff-mutation-b056/README.md) | 54 | 0.31 |
| [2026-11-09-insertion-callbacks](2026-11-09-insertion-callbacks/README.md) | 41 | 0.19 |
| [2026-11-09-iteration-counts](2026-11-09-iteration-counts/README.md) | 10 | 0.07 |
| [2026-11-09-iterator-ticket-mutation](2026-11-09-iterator-ticket-mutation/README.md) | 88 | 0.64 |
| [2026-11-09-measuredops-boundary](2026-11-09-measuredops-boundary/README.md) | 9 | 0.03 |
| [2026-11-09-publication](2026-11-09-publication/README.md) | 26 | 0.18 |
| [2026-11-09-publication-mpmc](2026-11-09-publication-mpmc/README.md) | 27 | 0.2 |
| [2026-11-09-publication-mpsc](2026-11-09-publication-mpsc/README.md) | 38 | 0.18 |
| [2026-11-09-publication-reentry](2026-11-09-publication-reentry/README.md) | 39 | 0.18 |
| [2026-11-09-sized-snapshot](2026-11-09-sized-snapshot/README.md) | 34 | 0.29 |
| [2026-11-09-snapshot-allocation](2026-11-09-snapshot-allocation/README.md) | 53 | 0.34 |
| [2026-11-09-spliterator-snapshot](2026-11-09-spliterator-snapshot/README.md) | 30 | 0.23 |
| [2026-11-09-timed-handoff](2026-11-09-timed-handoff/README.md) | 44 | 0.21 |
| [2026-11-10-array-contracts](2026-11-10-array-contracts/README.md) | 31 | 0.22 |
| [2026-11-10-batch-metadata](2026-11-10-batch-metadata/README.md) | 18 | 4.53 |
| [2026-11-10-cancelled-reentry](2026-11-10-cancelled-reentry/README.md) | 33 | 0.31 |
| [2026-11-10-counts-arithmetic](2026-11-10-counts-arithmetic/README.md) | 341 | 0.18 |
| [2026-11-10-drain-rollover](2026-11-10-drain-rollover/README.md) | 34 | 0.25 |
| [2026-11-10-drain-rollover-mutation](2026-11-10-drain-rollover-mutation/README.md) | 64 | 0.41 |
| [2026-11-10-empty-handoff](2026-11-10-empty-handoff/README.md) | 24 | 3.01 |
| [2026-11-10-execution-numbers](2026-11-10-execution-numbers/README.md) | 16 | 5.22 |
| [2026-11-10-head-removal](2026-11-10-head-removal/README.md) | 42 | 0.3 |
| [2026-11-10-identity-storage](2026-11-10-identity-storage/README.md) | 31 | 0.24 |
| [2026-11-10-iterator-state](2026-11-10-iterator-state/README.md) | 30 | 0.25 |
| [2026-11-10-jmh-failure-fork](2026-11-10-jmh-failure-fork/README.md) | 65 | 3.21 |
| [2026-11-10-membership-lock-mutation](2026-11-10-membership-lock-mutation/README.md) | 41 | 0.33 |
| [2026-11-10-project-cleanup](2026-11-10-project-cleanup/README.md) | 18 | 0.4 |
| [2026-11-10-retired-equality](2026-11-10-retired-equality/README.md) | 35 | 0.26 |
| [2026-11-10-retired-equality-mutation](2026-11-10-retired-equality-mutation/README.md) | 67 | 3.46 |
| [2026-11-10-signal-fastpath-audit](2026-11-10-signal-fastpath-audit/README.md) | 9 | 0.07 |
| [2026-11-10-single-multiply](2026-11-10-single-multiply/README.md) | 21 | 0.23 |
| [2026-11-10-single-multiply-cycle](2026-11-10-single-multiply-cycle/README.md) | 18 | 0.57 |
| [2026-11-10-timeout-saturation](2026-11-10-timeout-saturation/README.md) | 37 | 0.33 |
| [2026-11-10-timeout-saturation-mutation](2026-11-10-timeout-saturation-mutation/README.md) | 56 | 0.54 |
| [2026-11-10-transfer-failure-propagation](2026-11-10-transfer-failure-propagation/README.md) | 8 | 0.01 |
| [2026-11-10-transfer-key-distribution](2026-11-10-transfer-key-distribution/README.md) | 48 | 0.42 |
| [2026-11-10-transfer-residual](2026-11-10-transfer-residual/README.md) | 10 | 0.09 |
| [2026-11-10-transfer-timeout](2026-11-10-transfer-timeout/README.md) | 24 | 0.09 |
| [2026-11-10-unlink-home-stop](2026-11-10-unlink-home-stop/README.md) | 38 | 0.38 |
