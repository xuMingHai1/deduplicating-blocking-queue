# 2026-11-05：Collection 批量操作契约回归

> 原始附件已完整校验归档；本页保留历史结论，文中的附件路径属于归档快照。恢复方法见[证据索引](../README.md)。

本轮审查没有发现必须修改核心的缺陷。交付是 3 个有针对性的测试方法及 API 说明，核心与线程池行为未修改；不是性能优化或验收。

## 本次新增修改

- `DeduplicatingBlockingQueueCollectionTest.bulkMembershipUsesElementEqualityInsteadOfAdmissionKeys`：分别验证 removeAll、retainAll。不同 key 的相等元素均匹配 List 成员；同 key 但不相等的探针不匹配。核对代表对象身份、剩余 FIFO 及删除后的 key 复用。
- `addAllFailurePreservesOnlyTheSuccessfullyInsertedPrefix`：重复 key、满容量、null 元素、key 提取异常四种部分失败，保留已成功前缀，不提交后缀。重复场景留有空余容量，避免与满队列混淆。
- `partialBulkRemovalFailurePreservesFifoAndUnblocksProducer`：removeAll、retainAll、removeIf 各一条历史；先确认 put 生产者真实等待 notFull，首项删除后第二次成员/predicate 回调抛原异常，测试线程不再消费或通知，生产者必须有界完成。核对异常身份、剩余原队尾先于新对象、规范对象及后续 key 复用。
- `docs/API.md` 说明参数集合 contains 语义、比较器例外和非原子部分成功；`docs/CONCURRENCY.md` 记录覆盖边界；README 从上轮本地的 25 项更新为 28 项。

本轮保留上轮消费者测试及未提交文档。工作区开始时 HEAD 已由另一个聊天推进到 `06fdf99e46730b6c70000d0a0c9134b1e18a1c11`，暂存区为空；本轮没有 add、commit、push 或远端写入。

## 实际验证

使用 Microsoft OpenJDK 21.0.12+8-LTS、Maven 3.9.16 的绝对路径，仅为子进程设置 JAVA_HOME：

```text
mvn -B -ntp -Dmaven.repo.local=work/m2 verify
```

最终一次验证成功：28 个 JUnit 方法，0 失败、0 错误、0 跳过（基础队列 11、生产者进展 2、消费者进展 3、本次 Collection 3、线程池示例 9）。最终 Maven 日志报告总计 8.216 秒。首次验证也通过，但独立审查随后修正了测试夹具，最终结果以 `verify-final.log` 及归档 XML 为准。

独立子代理只读复核指出异常集合夹具最初的 contains 与空 size/iterator 不一致。修复为真实成员列表后再次复核无阻塞项；记录在 `evidence.zip/review.txt`。复核者未代跑测试，不把自查称为独立评审。

本机 JDK src.zip 中 `AbstractQueue.addAll` 第 180 行、`AbstractCollection.removeAll` 第 365 行和 `retainAll` 第 400 行、`Collection.removeIf` 第 578 行确认继承路径：逐项 add 或通过 iterator.remove 删除。未重写批量核心方法。

`git diff --check` 通过；本轮开始时的 130 个既有归档文件 SHA256 全部不变；index 条目保持不变。验证脚本一次手工命令有解析笔误，修正后实际执行完整校验，不影响此前 Maven 结果。

## 绑定与局限

| 文件 | SHA256 |
|---|---|
| 本次 CollectionTest.java | `12A777CF91E1F7E8E1C621483791C1B747B8D60EBCB65AFBF6C41816CCC3AD0B` |
| 未改核心 DeduplicatingBlockingQueue.java | `FDE0AB62AC0A20EC5CB501C34909894E58A9F5BA5AC2741D039CACFD36C88DA0` |
| 未改基准 JAR | `AE45A1527F6951E1E83D02D95561960000196B3CB9819D1135FE1C5CADA5446C` |

`source.zip` 与 `source-files.json` 保存当前 Java/POM、API 文档和约束快照；HEAD 不包含本轮未提交变更。`evidence.zip` 保存两次验证完整日志、最终 XML、汇总、环境、独立复核和完整性记录。SHA256SUMS.json 覆盖本目录除自身外的文件。

三条并发历史仅覆盖一个等待的 put 生产者；没有额外故障注入。key 复用断言在另一次 poll 后执行，未单独证明该次消费清理前 key 的即时缺席。批量操作未纳入完整顺序历史模型，有限回归不证明所有调度或平台。

本轮无 JMH。先前无法核实完整竞争负载来源的条件没有取得新的解除依据，本轮仅用 Get-Process 观察有限进程信息；不把它解释为已证明过载。LBQ 95% 目标仍未达成，同 JAR 80.73% 的历史差异仍未归因。

下一项：为 `benchmarks/run.ps1` 接入已有的局部进程时间预算及失败证据机制，使用隔离故障测试验证，不为此重跑性能矩阵。具备可记录的受控测量条件后，另轮预登记一次最多 20 分钟的同 JAR Control。
