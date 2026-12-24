# 2026-11-06：lazy 提交与线程池关闭

> 原始附件已完整校验归档；本页保留历史结论，文中的附件路径属于归档快照。恢复方法见[证据索引](../README.md)。

本轮新增两项线程池适配器回归及 API 说明。未发现可确认的生产缺陷，未修改核心队列或线程池生产实现。仅本地开发、验证、报告；无 Git 提交、暂存或远端写入。

## 本次新增修改

- 新增 DeduplicatingThreadPoolShutdownTest.orderlyShutdownPreservesLazyAdmissionThatHasNotReturned：单 worker 由测试 Gate 占用；lazy 提交已入队，但消费者通知尚未取得 takeLock，所以方法尚未返回。此时 shutdown 可先返回，随后提交仍返回普通 submit/submitLazy 取得的同一个规范 Future；释放 worker 后，两个原任务按 FIFO 执行，重复任务体不执行。
- 新增 shutdownNowCancelsSharedLazyFutureBeforeAdmissionReturns：在相同发布边界立即关闭，返回的列表必须保留两个原 Runnable 的身份和 FIFO，其中尾项在关闭前已经被调用者取消。排出的两个 Future 均观察到取消，晚返回的 lazy 提交仍返回原规范 Future。运行任务收到中断后由 Gate 暂时继续等待，确认 shutdownNow 不会自动取消该任务的 Future，也不等于工作线程已终止。
- 两条历史均检查关闭后的普通/lazy 提交拒绝新 key 和重复 key。立即关闭历史还检查取消后的排队尾项在两种入口中继续共享同一 Future。
- docs/API.md 增补接受时刻、方法返回顺序、取消及原 Runnable 边界；README.md 将已验证测试数从 37 更新为 39。既有修改全部保留。

## 实际验证

Java：JAVA_HOME/bin/java.exe，Microsoft OpenJDK 21.0.12+8-LTS。
Maven：MAVEN_HOME/bin/mvn.cmd，3.9.16。
只为命令进程设置 JAVA_HOME，未修改全局配置。

实际执行一次 mvn -B -ntp -Dmaven.repo.local=work/m2 verify，退出码 0，耗时 8.305 秒：队列 28 项、示例 11 项，共 39 项，零失败/错误/跳过；JMH 模块构建成功。新增两项共 0.092 秒。原顺序历史模型和进展测试保留并运行。

随后在两个独立源码副本中，各执行一次 clean test -pl examples -am，只选新增的立即关闭测试，指定工作区绝对 Maven 缓存及 surefire.failIfNoSpecifiedTests=false。源码副本从未替换真实源码或产物：

| 注入故障 | 原生退出码与测试结果 | 实际检出位置 |
|---|---|---|
| lazy 接受后再检查关闭并错误拒绝 | 1；1 项、0 failure、1 error | 晚返回 Future.get 抛出含 injected late rejection 的 ExecutionException |
| shutdownNow 漏掉排队 Future.cancel(false) | 1；1 项、1 failure、0 error | 第一个排出 Future 的 isCancelled 断言失败 |

两者均实际完成编译并运行测试，不能把预期故障误记为真实工作区失败。脚本、改动后的副本生产类、原始日志和 XML 随证据保存。此验证只说明能检出这两类故障，不是完整变异覆盖。

独立子代理只读复核最终测试哈希，无阻塞发现；未由复核代理修改文件或运行构建。自查完整跟踪差异和新增测试，git diff --check 通过。相对本轮开始，155 个原有归档文件及 154 个 index 条目不变；39 个原有源码/配置/文档文件中，仅 README.md 和 docs/API.md 增量修改，另外 37 个保持原字节。

## 绑定与归档

分支 main，HEAD 06fdf99e46730b6c70000d0a0c9134b1e18a1c11 加保留的未提交工作，HEAD 本身不能代表全部被验证源码。

| 文件 | SHA256 |
|---|---|
| 新增 ShutdownTest | 25A3544BC9F9CFD058142913DEBC5D5E61621094371AD835CA9AF75006712CD7 |
| 核心 DeduplicatingBlockingQueue.java | FDE0AB62AC0A20EC5CB501C34909894E58A9F5BA5AC2741D039CACFD36C88DA0 |
| 适配器 DeduplicatingThreadPool.java | 8DCFDD07BA5AC8198B7472B1EFAD01C0389D61D3DEDA9D78ED41DD96BCE10BD8 |
| 构建后 benchmarks.jar | AE45A1527F6951E1E83D02D95561960000196B3CB9819D1135FE1C5CADA5446C |

后面三项与本轮开始一致。source.zip 保存本轮最终 40 个源码/配置/文档文件；evidence.zip 保存 38 个日志、XML、脚本、故障副本类、起止状态和独立复核记录。两个 manifest 记录逐文件 SHA256；archive-validation.json 记录 ZIP 逐条读取并核对哈希成功。SHA256SUMS.json 覆盖本目录其余文件。

## 限制与下一步

测试反射访问私有 takeLock，仅用于固定已发布但尚未返回的历史。调用关闭时，唯一提交者已释放 putLock，worker 被 Gate 占用，测试线程才可安全重入 takeLock；这不是推荐的生产锁用法。显式等待和线程清理有界；同步 shutdown 调用若发生永久锁损坏仍依赖 Surefire 的 180 秒 fork 超时。Gate 对整个历史有五秒期限，极慢环境可能触发超时。两项定向回归不是所有关闭调度的证明，未把工厂/关闭加入通用顺序历史模型。

无 JMH 运行或吞吐结论；LBQ 95% 目标仍未达成。CIM 进程详情继续拒绝访问，有限进程信息不足以确认无竞争重负载，这一重复阻塞只影响受控测量和归因。解除条件是可记录确认无竞争重负载；解除后另轮先预登记一次不超过 20 分钟的同 JAR Control，不能跳过到 Reference。

下一轮先核对活动任务、HEAD/index 和哈希；若测量条件未变化，审查顺序历史模型中工厂与关闭的建模缺口，先形成最小可验证扩展方案，再决定必要实现。不重复本轮关闭历史，不重跑计数填充、FIFO 桶链、JIT 拆分等已停止实验。
