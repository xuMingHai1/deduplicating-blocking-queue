# Q-COR-20 Iterator 状态转换回归

> 原始附件已完整校验归档；本页保留历史结论，文中的附件路径属于归档快照。恢复方法见[证据索引](../README.md)。

本次新增修改：DeduplicatingBlockingQueueIteratorStateTest.onlySuccessfulNextGrantsOneRemovalEvenAfterExhaustion。使用容量1/3的空和满快照，检查next前remove拒绝、成功next仅授予一次remove、耗尽next抛NoSuchElementException后仍允许删除最后返回项，以及重入不复活旧快照。逐项核对FIFO、原身份、容量、规范对象和键重用。全部通过；核心未改，未发现生产缺陷。

Q-COR-19已有BulkSnapshotTest三操作×poll/clear六交错，并有2026-11-09-bulk-callback-audit等价审查，关闭重复项。原1500/900组及drain900仍保留。不对forEachRemaining回调异常后的未指定行为新增保证。

Java21.0.12/Maven3.9.16，mvn -B -ntp -Dmaven.repo.local=work/m2 verify exit0，83项零失败/错误。verify.log、XML、源码、bindings.json与保护清单保存；30个既有源码/测试/pom/index哈希保持，git diff --check通过。无Git写、旧基线覆盖或性能运行。

限制：公共Iterator契约的有限顺序回归，不是全交错证明或性能验收；95%LBQ仍未完成。关闭Q-COR-20，不继续相邻状态或变异扩充。

下一可执行项Q-COR-21：核对线程池示例取消已排队Future后，在出队前/后的同key提交身份与执行次数契约。先读examples当前实现和既有取消测试；只在有独立缺口时用门控worker建立有限交错回归，不改变取消/关闭策略、不扩展核心。若已有等价覆盖直接关闭并选真实未完成项，不重复本轮Iterator审查。
