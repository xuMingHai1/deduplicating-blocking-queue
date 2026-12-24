# 定时等待与初始锁中断回归

> 原始附件已完整校验归档；本页保留历史结论，文中的附件路径属于归档快照。恢复方法见[证据索引](../README.md)。

本轮未发现需修复的核心缺陷。新增 `DeduplicatingBlockingQueueTimedTest` 的三项测试、六条定向历史，补齐有限超时后重新获锁及初始锁排队中断的覆盖；更新 `docs/API.md` 和 `docs/CONCURRENCY.md`。队列核心、线程池示例、基准工具和历史测试均未改。

## 当前行为与本次新增修改

- timed offer：满队列进入 notFull；测试持 putLock 等待有限超时者转入锁队列，再保持满容量或释放一个位置。重新获锁后分别返回 false 或成功，保留规范对象身份，失败不预留 key。
- timed poll：空队列进入 notEmpty；测试按 putLock、takeLock 次序持锁，等超时转移后保持空队列或插入原对象。重新获锁后分别返回 null 或原对象，后续 key 可正常复用。
- 初始锁中断：分别让 timed offer/poll 排入对应端锁队列，再中断。在测试仍持锁时操作必须完成 InterruptedException，清除标记且不改变队列。

timeout 不是方法调用耗时的硬上限。当前核心与本机 Java 21.0.12 的 LinkedBlockingQueue 都先可中断地获取端锁，条件等待返回并重新获锁后先检查队列谓词，仍不满足时才判断剩余预算。已超时但尚未重新获锁时条件改善，允许成功。未把 signal/interrupt 竞争强制解释为一律抛异常。

本机 JDK `lib/src.zip` SHA256：`3D4B3668E8125B5CF7C129AA96E5DF8E083F8639C9AC05EC47DAEE1DBDA2EA65`。检查的源码片段、入口与行号保存在 `evidence.zip/jdk-source-review.txt`；这是源码对照，不是另一次 LBQ 实测。

## 实际验证

Java：`JAVA_HOME/bin/java.exe`，21.0.12+8-LTS。Maven：`MAVEN_HOME/bin/mvn.cmd`，3.9.16。只设置进程 JAVA_HOME。

```powershell
mvn -B -ntp '-Dmaven.repo.local=work/m2' verify
```

全量 verify 成功，exit 0、13.364 秒；44 项测试（队列 33、示例 11），零失败、错误、跳过。新增三项测试用时 4.135 秒；原顺序历史模型和进展回归保留。最终日志及两模块 Surefire 原始报告已归档。

首次命令未给 `-Dmaven.repo.local=work/m2` 加引号，PowerShell 拆分为无效生命周期参数 `.repo.local=work/m2`，Maven 在测试前 exit 1。原失败日志 `verify.log` 保留；有效结果来自修正参数后的 `final-verify.log`，没有覆盖失败输出。

隔离副本在新的工作目录编译，只运行同一份新增测试，未切换或还原主工作区源码/产物：

| 注入的错误 | 实际检出 |
|---|---|
| awaitNanos 返回后立即按 nanos<=0 退出，不重新检查谓词 | offer 期望 true 却得到 false；poll 期望原对象却得到 null；两项断言失败 |
| acquireInterruptibly 内误用 lock() | 初始锁中断测试在锁仍被占用时发生 Future.get TimeoutException |

两份构建均 exit 1 且生成了预期 Surefire 失败报告；不是编译或环境错误。共享锁故障首先在生产者分支失败，后续消费者分支未执行，不能称两个中断分支分别故障检出。主工作区消费者分支正常通过。

原 `mutation-results.json` 的 XML 节点经 JSON 序列化后不含可读异常详情，保留原输出；`mutation-failures.json` 从原始 XML 提取明确类型、消息和堆栈。原始 XML/日志、故障源码、测试快照及执行脚本一并保存，没有重跑来生成更好结果。

独立子代理只读复核最终测试与两份文档，无阻塞发现；其未运行构建或测量。审查绑定及限制见 `evidence.zip/review.md`。git diff --check 通过。

## 绑定、保全与限制

HEAD：`06fdf99e46730b6c70000d0a0c9134b1e18a1c11`，main 加既有本地修改；HEAD 本身不是本轮全部源码。154 个 index 条目、176 个旧归档文件及所有无关修改保持。原 40 个源文件仅两份文档新增上述段落，另加一个测试文件。

| 文件 | SHA256 |
|---|---|
| 新测试 | `63BD15169F8836A85EB23AB0D67BB20E4D22DECFA9349CE14D885FA8EFF8233D` |
| 核心（未变） | `FDE0AB62AC0A20EC5CB501C34909894E58A9F5BA5AC2741D039CACFD36C88DA0` |
| 示例适配器（未变） | `8DCFDD07BA5AC8198B7472B1EFAD01C0389D61D3DEDA9D78ED41DD96BCE10BD8` |
| 基准 JAR（未变） | `AE45A1527F6951E1E83D02D95561960000196B3CB9819D1135FE1C5CADA5446C` |

source.zip 保存最终源码和工具；evidence.zip 保存本轮日志、原始报告、故障源码与校验记录。各 ZIP 条目均按清单回读验证 SHA256；SHA256SUMS.json 覆盖本目录除自身外的文件。未重复打包未变的历史 JAR；其归档位置仍为 2026-11-04-comparison-control/tested-jars.zip。

测试依赖当前私有 ReentrantLock/Condition 结构及 Java 21 行为，控制锁仅用于安排测试。1 秒条件等待要求调度及时进入观察阶段，长时间系统暂停可能使搭建失败；显式等待有 5 秒界限，同步 API 仍由 Maven 180 秒 fork 超时兜底。有限历史与故障检出不是完整并发证明，也不验证精确延迟。

没有新 JMH、Control 或 Reference。CIM 进程查询仍拒绝访问，尚不能记录确认无竞争重负载，只阻塞受控性能测量与归因；95% LBQ 目标仍未达成，历史 80.73% 差异未归因。解除后下一次性能动作仍为预登记的一次同 JAR Control（不超过 20 分钟），不能直接跳至 Reference。

下一轮先核对状态与测量前提；若未变化，审查快照迭代器/批量删除与并发 clear、消费及同对象再次入队的交错，仅在存在具体缺口时补充验证。不重复本轮已通过的全量测试或已停止的性能假设。
