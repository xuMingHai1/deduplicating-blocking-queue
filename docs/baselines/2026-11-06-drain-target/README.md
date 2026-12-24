# 2026-11-06：drain 目标返回与副作用边界

> 原始附件已完整校验归档；本页保留历史结论，文中的附件路径属于归档快照。恢复方法见[证据索引](../README.md)。

本次新增 `DeduplicatingBlockingQueueDrainTargetTest`，两个参数化方法分别对本队列和裸 JDK LinkedBlockingQueue 执行，共 4 个 JUnit invocation、6 个情景。核心实现未改；补齐目标集合边界的回归与文档，不是性能实验或核心缺陷修复。

## 实际覆盖

- `targetSetMayKeepItsRepresentativeWhileSourceRemovesAllDrainedKeys`：源队列含两个不同 key、但元素 equals 相等的对象；LinkedHashSet 预存另一相等代表。前两次 add 返回 false，第三项正常新增，第四项在 drain 限额外。验证返回数量为 3、目标仅增加 1 项且保留旧代表、源尾部 FIFO、释放的三个 key 可复用及完整对象身份。
- `targetWriteThenThrowLeavesFailingItemInBothCollections`：目标分别在首项或第二项写入后抛出同一指定异常。验证仅正常返回前缀从源移除，失败项以同一原对象留在两边，后缀未访问、容量正确；本队列仍返回失败项的规范代表，已释放 key 可复用。

这两种目标均不重入队列，不反射私有字段，不创建线程。公开文档改为以 add 正常返回为准（包括 false），并说明目标不提供事务回滚或恰好一次转移。源项的移除仍按现有批量发布时点生效。

## 消费者通知审查

承接上轮断点，检查 drain 正常/部分失败后仍非空的通知路径，未发现缺陷。空转非空时已有或待发的通知可以启动消费者，take/poll 在仍非空时继续传播；当前 JDK LinkedBlockingQueue.drainTo 本身也不发送额外消费者通知。不新增只绑定内部 signal 的测试；已有消费者进展及 drain 交错测试保留。子代理只读分析及复核参与，不作为完整并发证明。

JDK 对照来自本机 Microsoft OpenJDK 21.0.12+8-LTS 的 lib/src.zip：LinkedBlockingQueue.java 698–735 行正常返回后才推进，忽略 add 的布尔返回值；BlockingQueue.java 327–336 行明确异常时元素可能留在任一或两边集合。对应源码原文保存在 evidence.zip，保留其版权头。

## 验证与绑定

- `mvn -B -ntp -Dmaven.repo.local=work/m2 verify` 一次成功，exit 0；58 项测试（队列 47、示例 11），零失败、错误或跳过。新增 4 项耗时 0.009 秒；Maven 16.964 秒，外层 18.872 秒。构建后只有文档措辞微调，未再改测试或实现，未重复全量验证。
- Java：`JAVA_HOME/bin/java.exe`；Maven 3.9.16：`MAVEN_HOME/bin/mvn.cmd`。仅设置本进程 JAVA_HOME。
- main HEAD `06fdf99e46730b6c70000d0a0c9134b1e18a1c11` 加现有未提交工作；HEAD 本身不代表本轮测试源码。154 个 index 条目及起始 197 个旧归档文件逐项保持不变。除 docs/API.md、docs/CONCURRENCY.md 外，全部起始源码/工具保持原字节；新增测试如下。
- 核心 SHA256：`FDE0AB62AC0A20EC5CB501C34909894E58A9F5BA5AC2741D039CACFD36C88DA0`；基准 JAR SHA256：`AE45A1527F6951E1E83D02D95561960000196B3CB9819D1135FE1C5CADA5446C`，均未变化。
- 新测试 SHA256：`F13E1F9E7CDFAE5A6017295C693CDDB436F8FA8E97F827ECE99B753F37D9CE7B`。

source.zip 保存当前源码、测试、构建和工具；evidence.zip 保存原始 verify 日志、全部 Surefire 报告、执行环境、起始哈希/索引、增量文档差异及校验记录。两个 ZIP 均按 manifest 回读验证 SHA256，SHA256SUMS.json 覆盖本目录其他文件。工作目录为 work/maintenance-20261106-drain-target/。

## 限制与下一步

这些是有限的功能情景和源码审查，未覆盖任意有副作用目标，也未进行性能测量。CIM Win32_Process 命令行读取继续被拒绝；本轮 Get-Process 未观察到 java/javaw，但另有活动开发聊天，仍未确认无竞争重负载。该限制只阻塞受控测量与归因，不阻塞本地正确性开发；未停止任何已有进程。

下一轮先核对测量条件变化；确认可记录无竞争重负载后，预登记一次不超过 20 分钟的同 JAR Control。若条件仍未改善，审查 QueueTransferBenchmark 的已完成传输计数、后台消费者异常传播和与 LBQ 的等价工作量，仅有具体缺陷或有效缺口时修改。95% LBQ 目标尚未达成；80.73% 历史差异未归因；不重跑已停止的填充、桶链和 JIT 拆分实验。
