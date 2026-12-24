# 2026-11-06：工厂失败与并发消费边界

> 原始附件已完整校验归档；本页保留历史结论，文中的附件路径属于归档快照。恢复方法见[证据索引](../README.md)。

本轮未发现需要修复的核心缺陷。新增两项测试方法（十二条定向历史），补充工厂失败与并发消费、后续生产者锁获取交错的验证。核心、线程池和基准工具未改；没有 JMH 运行或性能收益结论。

## 本次新增修改

- `DeduplicatingBlockingQueueFactoryTest.factoryFailuresPreserveLiveTailAndReleaseBlockedPut`：容量为三、已有两项；工厂持锁暂停时消费首项，健康 put 确认进入生产者锁队列后放行工厂失败。失败须保留仍排队的原队尾，健康生产者在没有额外消费或通知时完成。
- `factoryFailuresAfterEmptyDrainReleaseBlockedTimedOffer`：同样安排工厂持锁，但先排空两项，消费者跳过竞争中的退休清理；健康带超时 offer 须完成。操作超时为一天，测试有界等待五秒，超时返回 false 不能冒充成功。
- 两组各覆盖工厂抛异常、null 产物、null 提取 key、错误 key、提取器异常、key 相等性异常。所有 key 同哈希；检查原回调异常身份、失败不发布元素、失败 key 和退休 key 的再次使用、FIFO 与规范对象身份。生产者进入锁队列由 `hasQueuedThread` 确认，不从等待时长推断。
- `docs/API.md` 明确失败不新增本次元素、释放锁且原样传播回调异常，但不回滚并发消费或已清理引用。`docs/CONCURRENCY.md` 说明覆盖和限制；README 从上轮 31 项更新至 33 项。原有未提交修改和暂存状态保留。

## 实际验证

Microsoft OpenJDK 21.0.12+8-LTS，Maven 3.9.16；使用已验证绝对路径，仅设置进程 JAVA_HOME。

```text
mvn -B -ntp -Dmaven.repo.local=work/m2 verify
```

完整 verify 一次通过：33 项测试，0 失败、0 错误、0 跳过，Maven 总计 8.567 秒。队列基础 11、生产者进展 2、消费者进展 3、Collection 3、Membership 3、本轮 Factory 2、线程池示例 9。保留完整日志及七份 XML。核心与基准 JAR 哈希仍与本轮开始相同；本轮未恢复或替换真实源码/产物，无需重复 clean 构建。

另在三个全新隔离副本中分别执行 `clean test`，仅运行本轮 live-tail 测试方法。每次均检查原生非零退出码、实际执行一项测试、恰好一个失败/错误和指定文本：

| 人为故障 | 检出证据 |
|---|---|
| 删除工厂结果 key 校验块 | NULL_KEY 分支未抛预期 NullPointerException，被断言检出；不把此结果说成错误 key 分支的单独变异验证 |
| 替换工厂原异常对象 | FACTORY 分支的原异常身份断言失败 |
| 工厂 finally 不释放 putLock | 健康生产者 Future 五秒内未完成，TimeoutException；清理后线程退出 |

三项均被测试检出；第一/第三项由 Future 或测试超时形成 Surefire errors，第二项计 failures。没有编译失败冒充检出，没有替换真实核心或真实基准 JAR。故障脚本、各副本源码/POM、原始日志和 XML 均在 evidence.zip。

独立子代理只读审查绑定下表测试 SHA256，无阻塞发现；没有代跑验证。审查结论与主任务执行的实际验证分开保存。

## 绑定与限制

main，HEAD `06fdf99e46730b6c70000d0a0c9134b1e18a1c11`，HEAD 不代表未提交源码。本轮没有 Git 写入和远端写入。145 个既有归档文件哈希、154 个 index 条目不变；原有 37 个源文件中仅 README/API/CONCURRENCY 发生本轮增量修改，其余 34 个不变。完整差异自查及 git diff --check 通过。

| 文件 | SHA256 |
|---|---|
| FactoryTest.java | `81C698BB985BFE939534506C9F0F22A1E3D6B5C1C9845650D8895580D2A976FB` |
| 未改核心源码 | `FDE0AB62AC0A20EC5CB501C34909894E58A9F5BA5AC2741D039CACFD36C88DA0` |
| 未改基准 JAR | `AE45A1527F6951E1E83D02D95561960000196B3CB9819D1135FE1C5CADA5446C` |

source.zip 与 source-files.json 包含当前 38 个源码、测试、构建、脚本和文档文件。evidence.zip 保存本轮原始日志、XML、隔离故障、只读审查和开始/结束完整性记录；SHA256SUMS.json 覆盖本目录除自身外的全部文件。旧基准 JAR 已在之前的不可变归档内，本轮不重复保存。

测试验证的是锁获取进展，不是 notFull 条件等待者通知；测试通过反射观察当前私有 ReentrantLock，回调屏障只用于安排交错。生产回调仍应快速、不阻塞、不重入。定向历史和三种故障不能证明所有调度或全面异常安全；未扩展顺序历史模型。

进程命令行查询仍被拒绝，有限 Get-Process 信息不能确认无竞争重负载，因此本轮继续独立本地 API 验证。此阻塞仅影响受控性能测量与归因，不代表已证实过载。解除条件是可记录确认无竞争重负载；解除后另轮预登记一次最多二十分钟的同 JAR Control，再根据稳定性决定 Reference。95% LBQ 目标仍未达成，历史 80.73% 同 JAR 差异未归因，已否决实验不重跑。

下一项先审查工厂入队与 closeForInsertions 竞争的线性化边界及既有关闭测试；只对真实缺陷或实质覆盖缺口推进，不重复本轮异常矩阵。
