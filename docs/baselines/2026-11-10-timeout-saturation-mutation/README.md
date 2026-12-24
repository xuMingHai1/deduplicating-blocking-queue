# Q-COR-18 isolated timeout conversion mutation

> 原始附件已完整校验归档；本页保留历史结论，文中的附件路径属于归档快照。恢复方法见[证据索引](../README.md)。
Preregistered: original isolated clean verify (includes target control), then exactly one target run with timed offer unit.toNanos(timeout) replaced by timeout * unit.toNanos(1). Expect operation did not await its condition assertion, not process timeout. Two-minute test-run budget; no further mutations, no performance runs. Preserve source snapshot, raw logs/XML, JAR and protected main source/index hashes. Main source remains unchanged.

## 2026-11-10T06:00:47.4906891+08:00 Q-COR-18转换溢出敏感性完成（本次新增诊断）
隔离原版完整clean verify exit0：82 项零失败/错误；单点timed offer饱和换算改乘法后，现有TimedTest:110以operation did not await its condition明确失败，exit1，非进程超时。原版15.842秒、变异10.617秒，满足两分钟预算。Java21.0.12/Maven3.9.16；证据docs/baselines/2026-11-10-timeout-saturation-mutation含源码zip、单点diff、日志/XML和JAR绑定。
33 个主源码/测试/构建/index保护哈希保持，diff --check通过；原1500/900及drain900保留。无Git写/性能运行/旧基线覆盖。Q-COR-18关闭，不扩充相邻变异；有限故障模型，不是生产缺陷或性能验收，95%LBQ未完成。
下一项Q-MEAS-10：审查QueueTransferBenchmark正常teardown对未消费项/完成计数不一致的拒绝路径及已有failure/timeout证据。与已完成消费者异常传播区分，先确认正常退出仍可能漏报的具体条件；若已有覆盖则关闭，不机械新增测试。若有独立缺口，用固定小批次的隔离fixture验证，无JMH/Control、不改验收矩阵。
