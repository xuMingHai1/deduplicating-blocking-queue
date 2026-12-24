# 2026-11-06：单项成员查找、删除与快照身份回归

> 原始附件已完整校验归档；本页保留历史结论，文中的附件路径属于归档快照。恢复方法见[证据索引](../README.md)。

本轮未发现需要修改核心实现的缺陷。交付是针对既有验证缺口的 3 个测试方法、契约说明及故障敏感性证据。核心、线程池和基准入口没有本轮新增修改；没有性能运行或吞吐收益结论。

## 本次新增修改

- `DeduplicatingBlockingQueueMembershipTest.singleRemovalUsesElementEqualityAndRemovesOnlyTheFirstMatch`：环形槽位回绕后排除已消费项；同 key 不相等时不匹配，不同 key 但相等时只删除 FIFO 第一项。检查剩余对象身份、再次消费前的 key 复用及实际出队顺序。
- `throwingEqualityPreservesWorkAndReleasesBothLocks`：contains 与 remove(Object) 各在第二次探针 equals 比较抛出原异常，保持内容。另一线程有界获取两把锁，避免同线程重入掩盖锁泄漏，然后继续出入队并验证代表对象。故障探针仅用于主动抛异常，不是生产用元素类型。
- `middleRemovalPreservesSnapshotTicketsAcrossCompactionAndReinsertion`：中间删除重建后，旧迭代器仍可删除捕获的原插入；同对象重新入队后，另一旧快照不能误删它。
- `docs/API.md` 说明单项查找的探针 equals、首项匹配与异常边界；`docs/CONCURRENCY.md` 说明定向验证限制；README 的本地方法数从上轮 28 更新为 31。保留已有未提交文档、测试、基准工具和归档。

## 实际验证

Microsoft OpenJDK 21.0.12+8-LTS、Maven 3.9.16，均使用本机已验证的绝对路径。仅设置进程 JAVA_HOME，未改全局环境。

```text
mvn -B -ntp -Dmaven.repo.local=work/m2 verify
```

最终 verify 成功：31 个测试方法，0 失败、0 错误、0 跳过；Maven 日志总计 8.635 秒。基础队列 11、生产者进展 2、消费者进展 3、批量 Collection 3、本次 Membership 3、线程池示例 9。首次 verify 也通过；随后采纳独立复核对故障探针自反性的建议，最终结果见 `evidence.zip/verify-final.log` 和 `final-surefire/`。

在新建的隔离副本中执行定向故障验证，各副本仅包含 queue 模块及最终 MembershipTest，不替换真实核心或基准 JAR。每个变体独立 clean test，并检查原生非零退出码、实际执行一个测试、恰有一个失败或错误及预期断言文本：

| 人为故障 | 实际检出 |
|---|---|
| remove 改按入队 key 匹配 | 同 key 但元素不相等时错误删除，被 false 断言检出 |
| contains 遗漏释放 takeLock | 另一线程 5 秒内未能获取消费者锁 |
| remove 遗漏释放 putLock | 另一线程 5 秒内未能获取生产者锁 |
| 重建不复制入队 ticket | 旧迭代器不能删除原插入，数量断言检出 |

四个故障全部检出。锁故障由 FutureTask 包装为 ExecutionException，Surefire 计为 errors；这是隔离变体的预期结果，不是最终源码验证失败。首版 key 变体因未检查转换触发 `-Werror` 而编译失败，未计分；保留原日志，再在全新目录中仅为该故障副本标注 SuppressWarnings 后完成有效检查。未增加产品编译豁免。

独立子代理只读复核最终测试、文档、故障脚本和四份 XML，无阻塞项；结论绑定下表最终测试 SHA256。复核者没有执行测试。主任务执行全部验证；完整复核记录位于 `evidence.zip/review.txt`。

## 绑定与限制

Git main，HEAD `06fdf99e46730b6c70000d0a0c9134b1e18a1c11`。HEAD 不包含本轮或既有未提交内容；本轮无 Git 写入和远端写入。140 个既有归档文件 SHA256、154 个 index 条目均保持不变；自查完整差异并通过 git diff --check。

| 文件 | SHA256 |
|---|---|
| 最终 MembershipTest.java | `AC11C5E45A1B3196271F41BAECA96A473C935A37583F4219AF0542C587133994` |
| 未改核心 DeduplicatingBlockingQueue.java | `FDE0AB62AC0A20EC5CB501C34909894E58A9F5BA5AC2741D039CACFD36C88DA0` |
| 未改基准 JAR | `AE45A1527F6951E1E83D02D95561960000196B3CB9819D1135FE1C5CADA5446C` |

`source.zip` 和 `source-files.json` 保存当前受检源码、构建、脚本和文档；`evidence.zip` 保存完整 Maven 日志、最终 XML、故障变体源码/构建/日志/XML、汇总、开始时差异和完整性清单。SHA256SUMS.json 覆盖本目录除自身外的文件。JAR 未重复归档，其字节仍与既有 comparison-control/empty-reclaim 证据一致。

锁验证依赖当前私有 ReentrantLock 结构；三项测试未扩充完整顺序历史模型，不构成所有调度、异常或硬件平台的证明。普通 toArray 继承 JDK AbstractCollection，审查未见具体缺陷，本轮不另增泛化测试。故障验证只覆盖列出的四种变体，不是全面变异测试。

本轮没有 JMH。Win32_Process 查询仍返回拒绝访问，Get-Process 的有限信息不足以确认无竞争重负载；这只阻塞受控性能测量及归因，不代表已经证明过载。LBQ 95% 目标仍未达成，历史同 JAR 80.73% 差异未归因；已否决的计数填充、FIFO 桶链、JIT 拆分实验不重跑。

下一项：先核对活动、HEAD 和工作区变化；若没有新的测量条件，审查工厂重载的 null/错误 key/回调异常在并发消费下的失败边界及生产者进展，只对可复现缺陷或实质缺口补充验证。可记录确认无竞争重负载后，另轮预登记一次最多 20 分钟的同 JAR Control。
