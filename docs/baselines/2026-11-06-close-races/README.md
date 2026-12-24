# 2026-11-06：工厂入队与关闭竞争回归

> 原始附件已完整校验归档；本页保留历史结论，文中的附件路径属于归档快照。恢复方法见[证据索引](../README.md)。

本次新增四项 `DeduplicatingBlockingQueueCloseTest` 回归及 API/并发文档说明。未发现需要修复的生产实现缺陷；核心与线程池未改，没有吞吐收益结论。仅本地开发、测试与报告，无 Git 暂存、提交或远端写入。

## 本次新增修改

| 测试方法 | 定向历史与断言 |
|---|---|
| admittedFactoryCanReturnAfterCloseCompletes | 工厂持 putLock，关闭确认排入锁队列；释放工厂后，测试持有 takeLock 暂缓消费者通知，验证关闭已返回、已接受提交尚未返回，最终返回同一对象并可消费 |
| closeBeforeLockAdmissionRejectsQueuedFactoriesWithoutCallingThem | 新 key 与重复 key 的提交已调用并排队等 putLock，测试持锁重入关闭；释放锁后两者均拒绝、工厂零调用，原排队对象保留 |
| failedFactoryReleasesQueuedCloseAndPreservesAcceptedTail | 工厂持锁时关闭排队，工厂抛出原异常，关闭获得锁完成；没有失败发布，原两项 FIFO/身份保留 |
| closeRejectsAllConditionWaitersWithoutReleasingCapacity | 满队列上 put 与一天超时 offer 均已进入真实 notFull 等待；关闭必须使二者拒绝，测试不消费、不追加关闭/通知来救活等待者 |

另在满容量及仍有容量的关闭状态下，对新 key/重复 key 检查 offer、put、带超时 offer、两个 offerOrGet 入口。API/CONCURRENCY 明确锁内的接受/关闭顺序与方法返回顺序的区别；README 测试数由本轮开始时的 33 更新为 37。旧未提交测试、文档及 run.ps1 改动均保留。

## 实际验证

- Java `JAVA_HOME/bin/java.exe`，21.0.12+8-LTS；Maven 3.9.16，来自 IntelliJ IDEA 2026.1.2 的 Maven 插件目录。只设置命令进程的 JAVA_HOME。
- `mvn -B -ntp -Dmaven.repo.local=work/m2 verify` 一次成功，8.877 秒：队列 28 项、示例 9 项，共 37 项，零失败/错误/跳过。保留原始日志与全部八份 XML。此后仅改文档，无重复全量测试。
- 两个独立源码副本分别 `clean test`，每次只运行对应的新测试，均实际执行一项测试后失败（退出码 1、errors=1）：工厂方法删除 checkOpen 被“应抛 RejectedExecutionException 却正常返回”检出；仅把关闭的 signalAll 改为 signal 被 Future 完成超时检出。不是编译错误或测试未执行。脚本、变异源码、日志和 XML 均保存。
- 独立子代理只读复核最终测试 SHA256，无阻塞发现；未代跑构建。主代理执行上述实际验证。同步队列调用无独立截止时间，任意永久锁损坏仍可能依赖 Surefire 配置的 180 秒 fork 超时，不能声称任意故障均在五秒内结束。
- 完整差异自查及 `git diff --check` 通过。开始时的 150 个旧归档文件、154 个 index 条目均未变；38 个原有源码/配置/文档中只修改 README、API、CONCURRENCY，其余 35 个未变，另新增 CloseTest。

## 来源与证据

基于 main HEAD `06fdf99e46730b6c70000d0a0c9134b1e18a1c11` 加既有与本轮未提交工作；HEAD 不代表完整被测源码。

| 文件 | SHA256 |
|---|---|
| 核心 DeduplicatingBlockingQueue.java（未改） | FDE0AB62AC0A20EC5CB501C34909894E58A9F5BA5AC2741D039CACFD36C88DA0 |
| benchmarks/target/benchmarks.jar（未改） | AE45A1527F6951E1E83D02D95561960000196B3CB9819D1135FE1C5CADA5446C |
| 新增 DeduplicatingBlockingQueueCloseTest.java | B79D2F4D005BEA50ACC8A1B2380BF1401CF286F8C870FAAF22D9946873F083FC |

`source.zip` 保存当前项目源文件与文档，`source-manifest.json` 给出逐文件哈希。`evidence.zip` 保存原始验证日志、XML、故障脚本和副本、完整性快照及只读复核记录；不包含生成 class/JAR 或 Maven 缓存。`SHA256SUMS.json` 覆盖本目录除自身外文件；两个 ZIP 在封存时逐条与来源文件核对哈希。

## 限制与下一项

本轮未执行 JMH。CIM 进程查询仍“拒绝访问”；有限 Get-Process 信息不能证明无竞争重负载。此重复阻塞只影响受控测量和性能归因，不影响本轮正确性审查。需可记录的无竞争测量条件后，另轮预登记一次不超过 20 分钟的同 JAR Control；不先执行 Reference。

测试依赖私有锁/Condition 结构和测试屏障，只验证指定历史，未扩展顺序历史模型，也不是所有关闭调度的证明。回调仍须快速、无阻塞、不得重入队列。历史 80.73% 同 JAR 差异未归因；95% LBQ 目标未达成，计数填充/FIFO 桶链/JIT 拆分否决实验不重跑。

下轮先核对工作区/活动任务及哈希；没有新测量条件时，审查小型线程池示例 submitLazy 与 shutdown/shutdownNow 的接受、共享 Future 和取消边界。现有 shutdownRace 只覆盖 submit；先判断能否形成真实缺陷或有价值的最小回归，不重复本轮工厂关闭矩阵，不扩大为执行框架。
