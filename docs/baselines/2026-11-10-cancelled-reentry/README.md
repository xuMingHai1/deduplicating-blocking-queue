# Q-COR-21 取消 Future 出队后重入

> 原始附件已完整校验归档；本页保留历史结论，文中的附件路径属于归档快照。恢复方法见[证据索引](../README.md)。

本次新增修改：DeduplicatingThreadPoolCancellationTest.cancelledRepresentativeIsReleasedOnlyByDequeue。既有 cancellationAndFailures 只验证取消后排队共享及取消体不执行，ShutdownTest验证关闭清理；均未在取消项正常出队后检查同key新代表。新增两个门控worker阶段，覆盖初次submit/submitLazy × cancel(false/true)四组合，验证满队列取消不释放成员、两接口共享原Future、后继门控启动确定旧项已出队、同key新Future和规范共享、取消体/重复体零执行、后继恰好一次。所有等待有界，finally释放门控并关闭本测试线程池。核心/示例实现未修改，未发现生产缺陷。

Java21.0.12 / Maven3.9.16，完整 mvn -B -ntp -Dmaven.repo.local=work/m2 verify exit0：84项零失败/错误。原1500/900和drain900组保留。原始verify.log、工具版本、XML、源码快照及HEAD/JAR绑定在本目录；31个既有源码/测试/pom/index哈希保持，git diff --check通过。未运行性能实验、Git写操作或改写既有基线。

限制：门控指定交错验证，不是任意取消竞态证明；功能结果不是性能验收，95%LBQ仍未完成。Q-COR-21关闭，不追加相邻取消变异。

下一项Q-COR-22：审查继承removeIf在谓词处理前缀后抛异常时的队列状态与快照票据契约。先对照BulkSnapshotTest/CollectionTest及当前removeMatching，确认是否已有等价异常覆盖；只对API实际保证增加断言，不要求批量删除事务回滚。若缺口成立，用三个元素受控谓词验证已成功删除前缀、抛异常项及未访问后缀的FIFO/身份/容量和后续可用性；不扩充无依据负例，不依赖Control。
