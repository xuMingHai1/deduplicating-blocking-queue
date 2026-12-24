# 2026-11-06：工厂与关闭的顺序历史模型

> 原始附件已完整校验归档；本页保留历史结论，文中的附件路径属于归档快照。恢复方法见[证据索引](../README.md)。

本轮补强正确性验证：原检查器仅核对操作返回值，没有将合法顺序的最终 FIFO 与真实队列绑定，也未建模工厂回调和关闭。未发现可确认的生产缺陷，核心队列及线程池实现未修改。仅本地开发、测试和报告，无 Git 暂存、提交或远端写入。

## 本次新增修改

- `DeduplicatingBlockingQueueTest.linearizableHistories` 保留原 1,500 组历史的种子、操作分布、容量及三线程安排，改用共享的 `checkHistory` 和扩展后的 `linearizes`，增加最终对象顺序、关闭标志和静止后容量核对。
- 新增 `factoryAndCloseHistories`：900 组三线程、每线程三操作的历史，容量 1/2/3，从空、部分占用或满队列开始。成功/失败工厂、普通入队、消费、查找、删除、clear、trim、关闭与关闭查询组合；每十二轮切换是否关闭，避免只在固定占用状态关闭。使用 key 提取器，检查原对象返回及工厂调用次数、原异常身份。
- 模型按公开语义执行：关闭先于重复/容量检查，重复先于满容量检查；仅开放、key 缺失且有容量时调用一次工厂。失败不发布；关闭不清空 FIFO，clear 不重新开放。递归终点按对象身份逐项核对真实快照及 closed。
- 新增 `historyCheckerRejectsForbiddenFactoryAndCloseOutcomes`，用合法及非法人工历史验证检查器。允许提交与关闭重叠且晚返回；拒绝错误回调、同 key 重复创建、失败发布、替换代表对象、错误终态以及违反真实先后顺序等观测。
- README 将已验证测试数从 39 更新为 41；CONCURRENCY 更新模型范围及限制。保留所有既有工作区修改。

## 实际验证

Java：`JAVA_HOME/bin/java.exe`，Microsoft OpenJDK 21.0.12+8-LTS。
Maven：`MAVEN_HOME/bin/mvn.cmd`，3.9.16。仅为命令进程设置 JAVA_HOME，未改全局配置。

执行一次 `mvn -B -ntp -Dmaven.repo.local=work/m2 verify`，原生退出码 0、BUILD SUCCESS、9.347 秒。队列 30 项、示例 11 项，共 41 项，零失败/错误/跳过；保留的进展测试和原 1,500 组历史均运行。新增 900 组历史和检查器正反例通过。测试此后未修改，不重复全量验证。

在两个独立源码副本分别执行一次 `clean test -pl queue -am`，仅选择新增的 `factoryAndCloseHistories`，使用工作区绝对 Maven 缓存。副本未替换真实源码或产物：

| 注入故障 | 实际结果 | 检出证据 |
|---|---|---|
| 成功工厂被调用两次 | exit 1；1 项、1 failure、0 error | trial 1，成功入队的 calls=2，模型拒绝 |
| clear 错误写 closed=false | exit 1；1 项、1 failure、0 error | trial 7，close 及后续查询已返回 true，随后 clear 使终态 closed=false，模型拒绝 |

两项均编译成功并实际运行测试，失败来自 `nonlinearizable factory/close trial=...` 断言，不是构建或环境失败。这只是对两类指定故障的检出，不是全面变异覆盖，也不表示真实源码存在这些故障。完整失败历史、原始日志/XML、改动后的副本核心类和复现脚本均在 evidence.zip。

独立子代理对最终测试哈希作只读复核，未发现阻塞问题；复核者未编辑或构建。自查本次完整差异，git diff --check 通过。162 个原有归档文件的 SHA256 和 154 个 index 条目保持不变。起始清单的 36 个非隐藏源文件中，仅本测试、README 和 CONCURRENCY 发生本次修改。

## 来源绑定

main，HEAD `06fdf99e46730b6c70000d0a0c9134b1e18a1c11` 加已保留的未提交修改；HEAD 不能单独代表被验证源码。

| 文件 | SHA256 |
|---|---|
| 修改后的 DeduplicatingBlockingQueueTest.java | D72E9605D08BE9E2A71CD2CD231DB41475105304DB15334C6B102F5FFE654E6F |
| 核心 DeduplicatingBlockingQueue.java | FDE0AB62AC0A20EC5CB501C34909894E58A9F5BA5AC2741D039CACFD36C88DA0 |
| 线程池 DeduplicatingThreadPool.java | 8DCFDD07BA5AC8198B7472B1EFAD01C0389D61D3DEDA9D78ED41DD96BCE10BD8 |
| 构建后 benchmarks.jar | AE45A1527F6951E1E83D02D95561960000196B3CB9819D1135FE1C5CADA5446C |

后面三项与本轮开始一致。source.zip 保存最终 40 个源码/配置/文档文件；evidence.zip 保存 42 个日志、测试报告、脚本、故障源码、差异和复核/状态记录。manifest 记录每项 SHA256；archive-validation.json 记录逐条读取 ZIP 核对成功。SHA256SUMS.json 覆盖本目录其余文件。

## 限制和下一步

固定种子仅固定操作序列，不固定线程调度。此模型覆盖有限短历史，不证明所有交错、进展或 Java 内存模型正确性；未包括阻塞/超时入口、全部工厂校验异常和批量 API。人工正反例只校验检查器，不能替代真实队列历史。Future 等待有界；不可中断的锁内停滞仍可能依赖 Surefire 的 180 秒 fork 超时。

未运行 JMH，无吞吐收益或性能验收结论。95% LBQ 目标仍未达成；80.73% 历史同 JAR 差异仍未归因。CIM 查询继续拒绝访问，现有有限进程信息不能确认无竞争重负载；这一重复阻塞只影响受控测量/归因，不阻止本地正确性开发。解除后另轮先预登记一次不超过 20 分钟的同 JAR Control，再决定是否适合 Reference。

下一轮先核对状态；测量条件未变时，回到优先级最高的测量差异问题，审查 compare.ps1 的运行环境记录和同 JAR 差异诊断是否存在可复现的工具缺口。有证据才作局部修复，不重复新增关闭历史，不重跑已否决的计数填充/FIFO 桶链/JIT 拆分实验。
